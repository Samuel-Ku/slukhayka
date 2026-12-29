"""Offline tests for scripts/factory_token_audit.py.

The seam is the machine-readable JSON the command prints: a fixture copy of the
factory registry (no live DB) is fed in, and the output is checked for
part-sum-equals-total, as-of filtering, loss classification and >=3 sources.
"""
import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
MECHANISM = REPO_ROOT / "scripts" / "factory_token_audit.py"


def make_db(path, rows):
    conn = sqlite3.connect(path)
    conn.execute(
        """CREATE TABLE runs (
            id TEXT PRIMARY KEY,
            task_id TEXT,
            action_id TEXT,
            stage TEXT NOT NULL,
            role TEXT NOT NULL,
            model TEXT NOT NULL,
            session_id TEXT,
            started_at INTEGER NOT NULL,
            finished_at INTEGER,
            exit_code INTEGER,
            status TEXT NOT NULL DEFAULT 'completed',
            input_tokens INTEGER NOT NULL DEFAULT 0,
            output_tokens INTEGER NOT NULL DEFAULT 0,
            cost_usd REAL NOT NULL DEFAULT 0,
            wall_seconds INTEGER NOT NULL DEFAULT 0,
            log_path TEXT,
            result_text TEXT,
            error TEXT
        )"""
    )
    for r in rows:
        conn.execute(
            "INSERT INTO runs (id,task_id,stage,role,model,started_at,status,"
            "input_tokens,output_tokens,cost_usd) VALUES (?,?,?,?,?,?,?,?,?,?)",
            (r["id"], r.get("task_id"), r["stage"], r["role"], r.get("model", "m"),
             r["started_at"], r.get("status", "completed"),
             r.get("input_tokens", 0), r.get("output_tokens", 0), r.get("cost_usd", 0.0)),
        )
    conn.commit()
    conn.close()


def run_audit(db, as_of=None, no_write=True):
    cmd = [sys.executable, str(MECHANISM), "--db", str(db)]
    if as_of is not None:
        cmd += ["--as-of", str(as_of)]
    if no_write:
        cmd += ["--no-write"]
    proc = subprocess.run(cmd, capture_output=True, text=True)
    return proc


class FixtureTests(unittest.TestCase):
    def setUp(self):
        self.td = tempfile.TemporaryDirectory()
        self.db = Path(self.td.name) / "state.sqlite3"
        # base timestamp
        self.t0 = 1000
        rows = []
        # role A two runs (retry on same task/stage)
        rows.append({"id": "r1", "task_id": "t1", "stage": "spec", "role": "product",
                     "started_at": self.t0, "status": "completed",
                     "input_tokens": 100, "output_tokens": 10, "cost_usd": 1.0})
        rows.append({"id": "r2", "task_id": "t1", "stage": "spec", "role": "product",
                     "started_at": self.t0 + 1, "status": "completed",
                     "input_tokens": 100, "output_tokens": 10, "cost_usd": 0.5})  # retry
        # failed run
        rows.append({"id": "r3", "task_id": "t2", "stage": "implement", "role": "core",
                     "started_at": self.t0 + 2, "status": "failed",
                     "input_tokens": 50, "output_tokens": 0, "cost_usd": 0.3})
        # timeout run
        rows.append({"id": "r4", "task_id": "t3", "stage": "qa", "role": "qa",
                     "started_at": self.t0 + 3, "status": "timeout",
                     "input_tokens": 200000, "output_tokens": 0, "cost_usd": 0.8})  # heavy
        # normal run different role
        rows.append({"id": "r5", "task_id": "t4", "stage": "review", "role": "reviewer",
                     "started_at": self.t0 + 4, "status": "completed",
                     "input_tokens": 80, "output_tokens": 8, "cost_usd": 0.2})
        # a later run to test as-of
        rows.append({"id": "r6", "task_id": "t5", "stage": "spec", "role": "product",
                     "started_at": self.t0 + 100, "status": "completed",
                     "input_tokens": 90, "output_tokens": 9, "cost_usd": 0.1})
        make_db(self.db, rows)
        self.as_of_all = self.t0 + 100
        self.as_of_before_late = self.t0 + 5

    def tearDown(self):
        self.td.cleanup()

    def _parse(self, proc):
        self.assertEqual(proc.returncode, 0, msg=proc.stderr)
        return json.loads(proc.stdout)

    def test_output_cannot_alias_registry_or_sidecars(self):
        original = self.db.read_bytes()
        link = self.db.with_name("link")
        link.symlink_to(self.db)
        hard = self.db.with_name("hard")
        os.link(self.db, hard)
        wal = Path(str(self.db) + "-wal")
        wal.write_bytes(b"fixture")
        alias = self.db.with_name("alias")
        alias.symlink_to(wal)
        for out in (self.db, link, hard, wal, alias, str(self.db) + "-journal", str(link) + "-shm"):
            result = subprocess.run([sys.executable, MECHANISM, "--db", link, "--out", out],
                                    capture_output=True, text=True)
            self.assertEqual(result.returncode, 2, out)
            self.assertIn("must not alias", result.stderr)
        self.assertEqual(self.db.read_bytes(), original)
        self.assertEqual(wal.read_bytes(), b"fixture")

    def test_distinct_report_path(self):
        out = self.db.parent / "reports" / "audit.json"
        result = subprocess.run([sys.executable, MECHANISM, "--db", self.db, "--out", out],
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(out.read_text()), json.loads(result.stdout))

    def test_sums(self):
        rep = self._parse(run_audit(self.db, as_of=self.as_of_all))
        tot = rep["totals"]["cost_usd"]
        self.assertAlmostEqual(sum(x["cost_usd"] for x in rep["by_role"]), tot, places=6)
        self.assertAlmostEqual(sum(x["cost_usd"] for x in rep["by_stage"]), tot, places=6)
        self.assertAlmostEqual(sum(x["cost_usd"] for x in rep["by_task"]), tot, places=6)
        self.assertEqual(rep["totals"]["runs"], 6)

    def test_as_of_filter(self):
        rep_all = self._parse(run_audit(self.db, as_of=self.as_of_all))
        rep_early = self._parse(run_audit(self.db, as_of=self.as_of_before_late))
        self.assertEqual(rep_all["totals"]["runs"], 6)
        self.assertEqual(rep_early["totals"]["runs"], 5)
        # later run must not affect early totals
        self.assertNotEqual(rep_all["totals"]["cost_usd"], rep_early["totals"]["cost_usd"])
        # re-running early gives identical
        rep_early2 = self._parse(run_audit(self.db, as_of=self.as_of_before_late))
        self.assertEqual(rep_early["totals"], rep_early2["totals"])

    def test_losses_classified(self):
        rep = self._parse(run_audit(self.db, as_of=self.as_of_all))
        losses = rep["losses"]
        self.assertGreater(losses["failed_timeout_runs"]["runs"], 0)
        self.assertGreater(losses["retry_storms"]["runs"], 0)
        self.assertGreater(losses["heavy_briefs"]["runs"], 0)
        self.assertGreaterEqual(len(rep["top3_cuts"]), 3)

    def test_double_run_identical(self):
        r1 = self._parse(run_audit(self.db, as_of=self.as_of_all))
        r2 = self._parse(run_audit(self.db, as_of=self.as_of_all))
        self.assertEqual(r1["totals"], r2["totals"])
        self.assertEqual(r1["losses"], r2["losses"])

    def test_loss_share_present(self):
        rep = self._parse(run_audit(self.db, as_of=self.as_of_all))
        for k, v in rep["losses"].items():
            self.assertIn("share_pct", v)
            self.assertIn("cost_usd", v)


if __name__ == "__main__":
    unittest.main()
