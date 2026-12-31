"""Offline checks for public-compatible SDK 36 shard-zero fixtures."""

from io import BytesIO
from pathlib import Path
import re
import stat
import xml.etree.ElementTree as ET
from zipfile import BadZipFile, ZIP_DEFLATED, ZIP_STORED, ZipFile
import zlib

from ci_router_receipt import JvmReceiptScope


_GROUP = "room-native-sdk36"
_PROBE_CLASS = "com.slukhayka.audiobooks.data.metadata.StoredMetadataScrubRoomTest"
_FIXTURE_BYTES = 16 * 1024 * 1024


def validate_sdk36_fixture(scope: JvmReceiptScope, reports: dict[str, Path]) -> dict[str, bytes]:
    """Raise ValueError for invalid evidence from already public-compatible fixtures.

    The JUnit ZIP contains only testDebugUnitTest/TEST-<class>.xml files.
    The other ZIPs each contain one root member, native-sdk36.ic or
    test-worker-identities.tsv. The opaque IC member is checked for container
    integrity and presence. Readability by Kover and report provenance require
    separate evidence.
    """
    classes = sdk36_classes(scope)

    junit, kover, worker = (f"{kind}-{_GROUP}" for kind in ("test-results", "kover", "worker-ids"))
    if reports.keys() != {junit, kover, worker}:
        raise ValueError("fixture requires exactly the three SDK 36 artifacts")

    expected = {f"testDebugUnitTest/TEST-{name}.xml": name for name in classes}
    suites = _read_fixture_zip(reports[junit], set(expected))
    for path, content in suites.items():
        _check_suite(content, expected[path])

    binary = _read_fixture_zip(reports[kover], {"native-sdk36.ic"})
    probe = _read_fixture_zip(reports[worker], {"test-worker-identities.tsv"})
    if not re.fullmatch(rb"[1-9][0-9]{0,18}\tsdk=36;sqlite=framework\n", probe["test-worker-identities.tsv"]):
        raise ValueError("fixture requires one SDK 36 framework SQLite worker row")
    return {
        **{f"test-results/{path}": content for path, content in suites.items()},
        "kover/partition/native-sdk36.ic": binary["native-sdk36.ic"],
        **probe,
    }


def sdk36_classes(scope: JvmReceiptScope) -> set[str]:
    if scope.group != _GROUP or not scope.needs_worker_ids:
        raise ValueError("fixture validation only covers Room native SDK 36 shard zero")
    classes = set(scope.classes)
    if _PROBE_CLASS not in classes or len(classes) != len(scope.classes):
        raise ValueError("invalid frozen inventory for SDK 36 shard zero")
    if any(not re.fullmatch(r"(?:[\w$]+\.)+[\w$]+", name) for name in classes):
        raise ValueError("invalid class name in frozen inventory")

    return classes


def _read_fixture_zip(path: Path, expected: set[str]) -> dict[str, bytes]:
    try:
        with path.open("rb") as source:
            return read_report_zip(source.read(_FIXTURE_BYTES + 1), expected)
    except OSError as error:
        raise ValueError("unreadable fixture ZIP") from error


def read_report_zip(
    data: bytes, expected: set[str], limit: int = _FIXTURE_BYTES,
) -> dict[str, bytes]:
    """Read only the expected regular files without extracting private paths."""
    try:
        if len(data) > limit:
            raise ValueError("ZIP exceeds the fixture size limit")
        with ZipFile(BytesIO(data)) as archive:
            members = archive.infolist()
            names = {member.orig_filename for member in members}
            if names != expected or len(members) != len(expected):
                raise ValueError("ZIP members differ from the fixture inventory")
            if sum(member.file_size for member in members) > limit:
                raise ValueError("ZIP exceeds the expanded fixture size limit")
            contents = {}
            for member in members:
                mode = stat.S_IFMT(member.external_attr >> 16)
                if (
                    not member.file_size or member.is_dir() or mode not in (0, stat.S_IFREG)
                    or member.flag_bits & 1 or member.compress_type not in (ZIP_STORED, ZIP_DEFLATED)
                ):
                    raise ValueError("ZIP fixture requires nonempty regular file members")
                with archive.open(member) as entry:
                    content = entry.read(member.file_size + 1)
                if len(content) != member.file_size:
                    raise ValueError("ZIP member differs from its declared size")
                contents[member.filename] = content
            return contents
    except (OSError, EOFError, BadZipFile, NotImplementedError, zlib.error) as error:
        raise ValueError("unreadable fixture ZIP") from error


class _JUnitTreeBuilder(ET.TreeBuilder):
    def doctype(self, name, pubid, system):
        raise ValueError("JUnit fixture must not declare a document type")


_DECORATIONS = {"properties", "system-out", "system-err"}
_CHILDREN = {
    "testsuite": _DECORATIONS | {"testcase"},
    "testcase": _DECORATIONS | {"skipped"},
    "properties": {"property"},
}


def _check_suite(content: bytes, class_name: str) -> ET.Element:
    try:
        suite = ET.fromstring(content, parser=ET.XMLParser(target=_JUnitTreeBuilder()))
    except (ET.ParseError, LookupError) as error:
        raise ValueError("malformed JUnit XML") from error

    cases = suite.findall("testcase")
    # Gradle uses the suite display name here. The filename and testcase
    # classname attributes identify the class.
    if suite.tag != "testsuite" or not suite.get("name", "").strip() or not cases:
        raise ValueError("JUnit suite does not identify an executed class")
    # Gradle can emit logs and metadata at suite and testcase level. Failure,
    # error and rerun elements are incompatible with this successful fixture.
    for element in suite.iter():
        if any(child.tag not in _CHILDREN.get(element.tag, ()) for child in element):
            raise ValueError("unexpected or failing JUnit element")

    skipped = 0
    for case in cases:
        if case.get("classname") != class_name or not case.get("name", "").strip():
            raise ValueError("JUnit testcase does not identify a test in its class report")
        markers = case.findall("skipped")
        if len(markers) > 1:
            raise ValueError("JUnit testcase contains duplicate skip markers")
        skipped += len(markers)

    totals = {"tests": len(cases), "skipped": skipped, "failures": 0, "errors": 0}
    if skipped == len(cases) or any(suite.get(key) != str(value) for key, value in totals.items()):
        raise ValueError("JUnit totals do not establish a successful class execution")
    return suite


def sanitize_junit(content: bytes, class_name: str) -> bytes:
    """Keep class identity, successful test and skip counts."""
    raw = _check_suite(content, class_name)
    suite = ET.Element("testsuite", name=class_name, time="0", **{
        key: raw.attrib[key] for key in ("tests", "skipped", "failures", "errors")
    })
    for index, case in enumerate(raw.findall("testcase"), start=1):
        test = ET.SubElement(suite, "testcase", classname=class_name, name=f"test-{index}", time="0")
        if case.find("skipped") is not None:
            ET.SubElement(test, "skipped")
    return ET.tostring(suite, encoding="utf-8", xml_declaration=True)
