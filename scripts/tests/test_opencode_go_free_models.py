import importlib.util
import json
import tempfile
import unittest
from contextlib import redirect_stdout, redirect_stderr
import io
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "opencode_go_free_models.py"

spec = importlib.util.spec_from_file_location("opencode_go_free_models", SCRIPT)
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)


class FilterTests(unittest.TestCase):
    def test_filters_only_opencode_go_free_models(self):
        ids = [
            "opencode-go/deepseek-v4.1-flash",
            "opencode-go/iceman-contributor-free",
            "opencode-go/subq-savant-1.4-free",
            "opencode/hy4-flash-free",
            "openrouter/foo:free",
        ]
        out = mod.filter_free_models(ids)
        self.assertEqual(
            sorted(out),
            sorted(["opencode-go/iceman-contributor-free", "opencode-go/subq-savant-1.4-free"]),
        )

    def test_filter_empty(self):
        self.assertEqual(mod.filter_free_models([]), [])


class DiffTests(unittest.TestCase):
    def test_diff_new_removed_unchanged(self):
        catalogue = ["opencode-go/a-free", "opencode-go/b-free", "opencode-go/c-free"]
        connected = ["opencode-go/b-free", "opencode-go/d-free"]
        d = mod.diff_models(catalogue, connected)
        self.assertEqual(sorted(d["new"]), ["opencode-go/a-free", "opencode-go/c-free"])
        self.assertEqual(d["removed"], ["opencode-go/d-free"])
        self.assertEqual(d["unchanged"], ["opencode-go/b-free"])

    def test_diff_no_changes(self):
        d = mod.diff_models(["opencode-go/x-free"], ["opencode-go/x-free"])
        self.assertEqual(d["new"], [])
        self.assertEqual(d["removed"], [])
        self.assertEqual(d["unchanged"], ["opencode-go/x-free"])


class MainTests(unittest.TestCase):
    def test_offline_run_exit_zero_and_report(self):
        with tempfile.TemporaryDirectory() as raw:
            models_file = Path(raw) / "models.txt"
            models_file.write_text(
                "opencode-go/deepseek-v4.1-flash\n"
                "opencode-go/iceman-contributor-free\n"
                "opencode-go/subq-savant-1.4-free\n",
                encoding="utf-8",
            )
            connected_file = Path(raw) / "connected.json"
            connected_file.write_text(json.dumps(["opencode-go/iceman-contributor-free"]), encoding="utf-8")
            before = connected_file.read_text(encoding="utf-8")
            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = mod.main(["--models-file", str(models_file),
                               "--connected-file", str(connected_file)])
            self.assertEqual(rc, 0)
            report = json.loads(buf.getvalue())
            self.assertFalse(report["auto_connected"])
            self.assertEqual(sorted(report["new"]), ["opencode-go/subq-savant-1.4-free"])
            self.assertEqual(report["removed"], [])
            # connected file must not be modified by the check
            self.assertEqual(connected_file.read_text(encoding="utf-8"), before)

    def test_report_written_when_path_given(self):
        with tempfile.TemporaryDirectory() as raw:
            models_file = Path(raw) / "models.txt"
            models_file.write_text("opencode-go/x-free\n", encoding="utf-8")
            connected_file = Path(raw) / "connected.json"
            connected_file.write_text(json.dumps([]), encoding="utf-8")
            report_file = Path(raw) / "report.json"
            buf = io.StringIO()
            with redirect_stdout(buf):
                rc = mod.main(["--models-file", str(models_file),
                               "--connected-file", str(connected_file),
                               "--report", str(report_file)])
            self.assertEqual(rc, 0)
            self.assertTrue(report_file.exists())
            r = json.loads(report_file.read_text(encoding="utf-8"))
            self.assertEqual(r["new"], ["opencode-go/x-free"])

    def test_load_models_from_file(self):
        with tempfile.TemporaryDirectory() as raw:
            p = Path(raw) / "m.txt"
            p.write_text("a\n\nb\n", encoding="utf-8")
            self.assertEqual(mod.load_models_from_file(p), ["a", "b"])


if __name__ == "__main__":
    unittest.main()
