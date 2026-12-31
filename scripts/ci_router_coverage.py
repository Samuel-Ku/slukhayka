"""Public projection of the IntelliJ coverage format emitted by Kover 0.9.9."""

from io import BytesIO
import re


# Kotlin backtick names appear in method names and synthetic class names.
_NAME = r"[\w$ '()+,\-]+"
_CLASS = rf"{_NAME}(?:\.{_NAME})*"
_INTERNAL = rf"{_NAME}(?:[/.]{_NAME})*"
_TYPE = rf"\[*(?:[BCDFIJSZ]|L(?:{_INTERNAL}|[0-9]+);)"
_SIGNATURE = rf"(?:{_NAME}|<init>|<clinit>)\((?:{_TYPE})*\)(?:V|{_TYPE})"
_MAX_COUNT = 100_000


class _Coverage:
    def __init__(self, content):
        self.content = BytesIO(content)
        self.public = BytesIO()

    def read(self, size):
        value = self.content.read(size)
        if len(value) != size:
            raise ValueError("truncated Kover report")
        return value

    def integer(self):
        first = self.read(1)
        encoded = bytearray(first)
        value = first[0]
        if value >= 192:
            value -= 192
            for shift in range(6, 32, 7):
                byte = self.read(1)[0]
                encoded.append(byte)
                value |= (byte & 127) << shift
                if byte < 128:
                    break
            else:
                raise ValueError("invalid Kover integer")
        if value > 0xFFFFFFFF or (len(encoded) > 1 and (value < 192 or (len(encoded) > 2 and encoded[-1] == 0))):
            raise ValueError("noncanonical Kover integer")
        self.public.write(encoded)
        return value

    def count(self, limit=_MAX_COUNT):
        value = self.integer()
        if value > limit:
            raise ValueError("Kover count exceeds the limit")
        return value

    def string(self, pattern=None):
        prefix = self.read(1)
        if prefix == b"\xff":
            prefix += self.read(2)
            size = int.from_bytes(prefix[1:], "big")
        else:
            size = prefix[0]
        value = self.read(size)
        if value == b"LONGER_THAN_64K":
            raise ValueError("unsupported Kover string encoding")
        if pattern is None:
            self.public.write(b"\0")
        elif size <= 4096 and re.fullmatch(pattern, value.decode("utf-8")):
            if (size >= 255 or not value.isascii()) != (prefix[0] == 255):
                raise ValueError("noncanonical Kover string")
            self.public.write(prefix)
            self.public.write(value)
        else:
            raise ValueError("unexpected Kover identifier")
        return value

    def lines(self, class_count):
        lines = {}
        for _ in range(self.count()):
            signature = self.string(_SIGNATURE)
            if any(int(ref) >= class_count for ref in re.findall(rb"L([0-9]+);", signature)):
                raise ValueError("invalid Kover signature reference")
            for _ in range(self.count()):
                line = self.count()
                if line in lines:
                    raise ValueError("duplicate Kover line")
                self.string()  # Per-test names are free text.
                hits = self.count(0x7FFFFFFF)
                lines[line] = (hits, self.branches() if hits else None)
        return lines

    def branches(self):
        jumps = self.count()
        for _ in range(jumps * 2):
            self.count(0x7FFFFFFF)
        switches = []
        for _ in range(self.count()):
            self.count(0x7FFFFFFF)  # Default hits
            keys = self.count()
            for _ in range(keys):
                self.integer()  # Switch keys are signed.
                self.count(0x7FFFFFFF)
            switches.append(keys)
        return jumps, switches

    def class_section(self, section, classes):
        seen = set()
        while (class_id := self.integer()) != 0xFFFFFFFF:
            if class_id not in classes or class_id in seen:
                raise ValueError("invalid Kover class section")
            seen.add(class_id)
            if section == 3:
                continue
            lines = classes[class_id]
            for line, (hits, branches) in sorted(lines.items()):
                if section == 1 and not hits:
                    jumps = self.count()
                    switches = [self.count() for _ in range(self.count())]
                    lines[line] = (hits, (jumps, switches))
                elif section == 2:
                    jumps, switches = branches or (0, [])
                    for _ in range(1 + jumps * 2 + sum(keys + 1 for keys in switches)):
                        self.count(0x7FFFFFFF)

    def sections(self, classes):
        seen = set()
        for _ in range(self.count(4)):
            section = self.integer()
            if section not in (1, 2, 3, 4) or section in seen or section == 1 and 2 in seen:
                raise ValueError("unexpected Kover section")
            seen.add(section)
            size = self.count(len(self.content.getbuffer()))
            if self.integer() != 0:
                raise ValueError("unsupported Kover section version")
            end = self.content.tell() + size
            if section == 4:
                # This agent writes these built-in exclusions for the SDK 36 run.
                self.count(0)
                exclusions = tuple(self.string(r"(?:android|com\\\.android|jdk\\\.internal)\\\.\.\*")
                                   for _ in range(self.count(3)))
                if exclusions != (rb"android\..*", rb"com\.android\..*", rb"jdk\.internal\..*"):
                    raise ValueError("unexpected Kover exclusions")
                self.count(0)
            else:
                self.class_section(section, classes)
            if self.content.tell() != end:
                raise ValueError("Kover section size mismatch")


def sanitize_kover(content: bytes) -> bytes:
    """Keep coverage records, remove private free text and reject unknown fields."""
    report = _Coverage(content)
    class_count = report.count()
    if not class_count:
        raise ValueError("Kover report has no classes")
    names = {report.string(_CLASS) for _ in range(class_count)}
    if len(names) != class_count:
        raise ValueError("duplicate Kover class name")
    classes = {}
    for _ in range(class_count):
        class_id = report.count(class_count - 1)
        if class_id in classes:
            raise ValueError("duplicate Kover class ID")
        classes[class_id] = report.lines(class_count)
    if report.integer() != 1:
        raise ValueError("unsupported Kover report version")
    report.string()  # IntelliJ's loader ignores the producer version string.
    report.sections(classes)
    if report.content.read(1):
        raise ValueError("trailing bytes in Kover report")
    return report.public.getvalue()
