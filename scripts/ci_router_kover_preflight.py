"""Read the verified SDK 36 candidate with Gradle before making it available to uploads."""

import hashlib
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET


WITNESS = "com/slukhayka/audiobooks/data/metadata/StoredMetadataScrub"
PREFLIGHT_SECONDS = 300


def run_gradle(root, binary_dir, report):
    with subprocess.Popen([
        "./gradlew", ":app:koverXmlReportDebug", "-x", ":app:testDebugUnitTest",
        f"-Pkover.additionalBinaryReportsDir={binary_dir}", f"-Prouter.sdk36PreflightXml={report}",
        "--max-workers=1", "--no-daemon", "--no-configuration-cache", "--no-build-cache",
    ], cwd=root, start_new_session=True) as gradle:
        try:
            if gradle.wait(timeout=PREFLIGHT_SECONDS):
                raise ValueError("Gradle could not generate the candidate XML")
        except subprocess.TimeoutExpired:
            os.killpg(gradle.pid, signal.SIGKILL)
            raise


def checkout_matches(root, merge):
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True, timeout=5).strip()
    dirty = subprocess.check_output(["git", "diff", "--name-only", "HEAD", "--"],
                                    cwd=root, text=True, timeout=5)
    return head == merge and not dirty


def report_digests(candidate):
    paths = list(candidate.rglob("*"))
    if any(path.is_symlink() for path in paths):
        raise ValueError("the candidate contains a symbolic link")
    return {path: hashlib.sha256(path.read_bytes()).digest() for path in paths if path.is_file()}


def adopt(root, candidate, destination, merge):
    if not checkout_matches(root, merge):
        raise ValueError("preflight requires the exact merge checkout")
    if os.path.lexists(destination):
        raise ValueError("an adopted report directory already exists")
    binary_dir = candidate / "kover" / "partition"
    binary = binary_dir / "native-sdk36.ic"
    if set(binary_dir.iterdir()) != {binary} or not binary.is_file() or binary.is_symlink():
        raise ValueError("preflight requires exactly one SDK 36 binary report")
    digests = report_digests(candidate)
    if not ((candidate / "test-worker-identities.tsv") in digests
            and any((candidate / "test-results" / "testDebugUnitTest").glob("TEST-*.xml"))):
        raise ValueError("the candidate is missing JUnit or worker evidence")

    with TemporaryDirectory(prefix="router-sdk36-kover-", dir=destination.parent) as temp:
        report = Path(temp) / "report.xml"
        run_gradle(root, binary_dir, report)
        xml = ET.parse(report).getroot()
        counters = xml.findall(
            f"./package/class[@name='{WITNESS}']/method[@name='scrubOnce']/counter[@type='INSTRUCTION']"
        )
        covered = sum(int(counter.attrib["covered"]) for counter in counters)
        if xml.tag != "report" or covered <= 0:
            raise ValueError("candidate did not cover StoredMetadataScrub.scrubOnce")
        if not checkout_matches(root, merge) or digests != report_digests(candidate):
            raise ValueError("checkout or candidate changed during preflight")

    candidate.rename(destination)
    return covered


def main():
    try:
        merge = os.environ["GITHUB_SHA"]
        if (os.environ.get("ROUTER_JVM_PILOT_MODE") != "accept"
                or os.environ.get("ROUTER_JVM_PILOT_MERGE") != merge
                or not re.fullmatch(r"[a-f0-9]{40}", merge)):
            raise ValueError("accept mode requires the exact merge opt-in")
        runner_temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
        candidate = Path(os.environ["ROUTER_JVM_CANDIDATE"]).resolve(strict=True)
        if candidate.parent != runner_temp:
            raise ValueError("candidate must be staged inside the runner's temporary directory")
        destination = runner_temp / "router-sdk36-adopted"
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            covered = adopt(Path.cwd(), candidate, destination, merge)
            print(f"reports={destination}", file=output)
        print(f"Adopted verified SDK 36 reports. Kover covered {covered} instructions in StoredMetadataScrub.scrubOnce.")
        return 0
    except (OSError, KeyError, ValueError, ET.ParseError, subprocess.SubprocessError) as error:
        print(f"SDK 36 Kover preflight unavailable. Running hosted tests. ({error})", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
