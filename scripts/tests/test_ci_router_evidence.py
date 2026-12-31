from dataclasses import replace
from pathlib import Path
import stat
import struct
import sys
import tempfile
import unittest
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ci_router_evidence import validate_sdk36_fixture
from ci_router_receipt import JvmReceiptScope


PROBE = "com.slukhayka.audiobooks.data.metadata.StoredMetadataScrubRoomTest"
TEST_RESULTS = "test-results-room-native-sdk36"
KOVER = "kover-room-native-sdk36"
WORKER = "worker-ids-room-native-sdk36"
PROBE_XML = f"testDebugUnitTest/TEST-{PROBE}.xml"
OTHER_XML = "testDebugUnitTest/TEST-fixture.InventoryTest.xml"
OTHER_SUITE = """<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="fixture.InventoryTest" tests="2" skipped="1" failures="0" errors="0"
           timestamp="2026-12-31T00:00:00Z" hostname="fixture" time="0.5">
  <properties><property name="key" value="public fixture"/></properties>
  <testcase name="reads inventory[36]" classname="fixture.InventoryTest" time="0.5">
    <properties><property name="case" value="36"/></properties>
    <system-out><![CDATA[fixture stdout]]></system-out>
  </testcase>
  <testcase name="optional test" classname="fixture.InventoryTest" time="0.0">
    <skipped message="fixture assumption">fixture trace</skipped>
  </testcase>
  <system-out/>
  <system-err><![CDATA[fixture stderr]]></system-err>
</testsuite>
"""


class Sdk36Fixture(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.scope = JvmReceiptScope(
            "a" * 40, 123, 1, "room-native-sdk36",
            ("fixture.InventoryTest", PROBE), needs_worker_ids=True,
        )
        self.junit = {
            PROBE_XML: f"""<testsuite name="{PROBE}" tests="1" skipped="0" failures="0" errors="0">
              <testcase name="scrubs metadata" classname="{PROBE}"/>
            </testsuite>""",
            OTHER_XML: OTHER_SUITE,
        }
        self.reports = {}
        self.write_zip(TEST_RESULTS, self.junit)
        self.write_zip(KOVER, {"native-sdk36.ic": b"opaque fixture bytes"})
        self.write_zip(WORKER, {"test-worker-identities.tsv": b"123\tsdk=36;sqlite=framework\n"})

    def write_zip(self, artifact, members):
        path = self.root / f"{artifact}.zip"
        with ZipFile(path, "w", compression=ZIP_DEFLATED) as archive:
            for name, value in members.items():
                archive.writestr(name, value)
        self.reports[artifact] = path

    def test_accepts_gradle_decorations_and_partial_skips(self):
        validate_sdk36_fixture(self.scope, self.reports)

    def test_accepts_a_gradle_suite_display_name(self):
        display_name = OTHER_SUITE.replace('name="fixture.InventoryTest"', 'name="Inventory checks"', 1)
        self.write_zip(TEST_RESULTS, {**self.junit, OTHER_XML: display_name})
        validate_sdk36_fixture(self.scope, self.reports)

    def test_rejects_other_shards_and_incomplete_inventories(self):
        for scope in (
            replace(self.scope, group="room-native-sdk36-2"),
            replace(self.scope, needs_worker_ids=False),
            replace(self.scope, classes=()),
            replace(self.scope, classes=("fixture.InventoryTest",)),
            replace(self.scope, classes=(PROBE, PROBE)),
            replace(self.scope, classes=(*self.scope.classes, "fixture.MissingTest")),
        ):
            with self.subTest(scope=scope), self.assertRaises(ValueError):
                validate_sdk36_fixture(scope, self.reports)

    def test_rejects_failed_empty_inconsistent_or_malformed_junit(self):
        for xml in (
            OTHER_SUITE.replace('failures="0"', 'failures="1"'),
            OTHER_SUITE.replace('errors="0"', 'errors="1"'),
            OTHER_SUITE.replace("<skipped", "<error").replace("</skipped>", "</error>"),
            OTHER_SUITE.replace("<skipped", "<failure").replace("</skipped>", "</failure>"),
            OTHER_SUITE.replace("<skipped", "<flakyFailure").replace("</skipped>", "</flakyFailure>"),
            OTHER_SUITE.replace("<skipped", "<rerunFailure").replace("</skipped>", "</rerunFailure>"),
            OTHER_SUITE.replace('tests="2"', 'tests="3"'),
            OTHER_SUITE.replace('skipped="1"', 'skipped="0"'),
            OTHER_SUITE.replace('failures="0"', ''),
            OTHER_SUITE.replace('tests="2"', 'tests="two"'),
            OTHER_SUITE.replace('name="optional test"', 'name=""'),
            OTHER_SUITE.replace('name="fixture.InventoryTest"', 'name=""', 1),
            OTHER_SUITE.replace('<skipped message=', '<skipped/><skipped message='),
            OTHER_SUITE.replace('classname="fixture.InventoryTest"', 'classname="fixture.WrongTest"', 1),
            OTHER_SUITE.replace('skipped="1"', 'skipped="2"').replace(
                '<system-out><![CDATA[fixture stdout]]></system-out>', '<skipped/>'
            ),
            '<testsuite name="fixture.InventoryTest" tests="0" skipped="0" failures="0" errors="0"/>',
            OTHER_SUITE.replace('</testsuite>', ''),
            OTHER_SUITE.replace('<system-out/>', '<system-out><failure/></system-out>'),
            OTHER_SUITE.replace('<testsuite', '<!DOCTYPE testsuite><testsuite', 1),
            OTHER_SUITE.replace('encoding="UTF-8"', 'encoding="unknown"'),
        ):
            with self.subTest(xml=xml), self.assertRaises(ValueError):
                self.write_zip(TEST_RESULTS, {**self.junit, OTHER_XML: xml})
                validate_sdk36_fixture(self.scope, self.reports)

    def test_rejects_missing_or_unexpected_class_reports(self):
        for members in (
            {},
            {PROBE_XML: self.junit[PROBE_XML]},
            {**self.junit, "testDebugUnitTest/TEST-fixture.ExtraTest.xml": OTHER_SUITE},
        ):
            with self.subTest(members=tuple(members)), self.assertRaises(ValueError):
                self.write_zip(TEST_RESULTS, members)
                validate_sdk36_fixture(self.scope, self.reports)

    def test_requires_exactly_one_nonempty_kover_member(self):
        for members in (
            {},
            {"native-sdk36.ic": b""},
            {"native-sdk36-2.ic": b"fixture"},
            {"native-sdk36.ic": b"fixture", "native-sdk36-2.ic": b"fixture"},
        ):
            with self.subTest(members=members), self.assertRaises(ValueError):
                self.write_zip(KOVER, members)
                validate_sdk36_fixture(self.scope, self.reports)

    def test_requires_one_framework_sqlite_sdk36_probe(self):
        for payload in (
            b"",
            b"123\tsdk=35;sqlite=framework\n",
            b"123\tsdk=36;sqlite=legacy\n",
            b"0\tsdk=36;sqlite=framework\n",
            b"host:123\tsdk=36;sqlite=framework\n",
            b"123\tsdk=36;sqlite=framework",
            b"123\tsdk=36;sqlite=framework\n124\tsdk=36;sqlite=framework\n",
        ):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                self.write_zip(WORKER, {"test-worker-identities.tsv": payload})
                validate_sdk36_fixture(self.scope, self.reports)
        self.write_zip(WORKER, {"worker-identities.tsv": b"123\tsdk=36;sqlite=framework\n"})
        with self.assertRaises(ValueError):
            validate_sdk36_fixture(self.scope, self.reports)

    def test_requires_all_three_readable_artifacts(self):
        for artifact, path in self.reports.items():
            with self.subTest(artifact=artifact):
                with self.assertRaises(ValueError):
                    validate_sdk36_fixture(self.scope, {k: v for k, v in self.reports.items() if k != artifact})
                saved = path.read_bytes()
                path.write_bytes(b"not a zip")
                with self.assertRaises(ValueError):
                    validate_sdk36_fixture(self.scope, self.reports)
                path.unlink()
                with self.assertRaises(ValueError):
                    validate_sdk36_fixture(self.scope, self.reports)
                path.write_bytes(saved)
        with self.assertRaises(ValueError):
            validate_sdk36_fixture(self.scope, {**self.reports, "other": path})

    def test_rejects_duplicate_unsafe_or_oversized_zip_members(self):
        ic = "native-sdk36.ic"
        link = ZipInfo(ic)
        link.create_system = 3  # Unix file mode
        link.external_attr = (stat.S_IFLNK | 0o777) << 16
        for members in (
            {ic: b"fixture", "../unexpected": b"fixture"},
            {link: b"target"},
            {ic: b"x" * (16 * 1024 * 1024 + 1)},
        ):
            with self.subTest(members=list(members)), self.assertRaises(ValueError):
                self.write_zip(KOVER, members)
                validate_sdk36_fixture(self.scope, self.reports)
        with ZipFile(self.reports[KOVER], "w") as archive:
            archive.writestr(ic, b"fixture")
            with self.assertWarns(UserWarning):
                archive.writestr(ic, b"second fixture")
        with self.assertRaises(ValueError):
            validate_sdk36_fixture(self.scope, self.reports)

    def test_rejects_a_zip_member_with_corrupt_data(self):
        path = self.reports[KOVER]
        with ZipFile(path, "w") as archive:
            archive.writestr("native-sdk36.ic", b"fixture")
        path.write_bytes(path.read_bytes().replace(b"fixture", b"corrupt"))
        with self.assertRaises(ValueError):
            validate_sdk36_fixture(self.scope, self.reports)

    def test_rejects_zip_data_shorter_than_its_declared_size(self):
        path = self.reports[KOVER]
        with ZipFile(path, "w") as archive:
            archive.writestr("native-sdk36.ic", b"fixture")
        data = bytearray(path.read_bytes())
        struct.pack_into("<I", data, 22, 8)  # Local file header uncompressed size.
        directory = data.index(b"PK\x01\x02")
        struct.pack_into("<I", data, directory + 24, 8)
        path.write_bytes(data)
        with self.assertRaises(ValueError):
            validate_sdk36_fixture(self.scope, self.reports)
