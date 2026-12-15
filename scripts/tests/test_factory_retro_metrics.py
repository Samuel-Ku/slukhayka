import contextlib
import importlib.util
import io
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
import unittest.mock


SCRIPT = Path(__file__).resolve().parents[1] / "factory" / "factory-retro-metrics.py"
SPEC = importlib.util.spec_from_file_location("factory_retro_metrics", SCRIPT)
metrics = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(metrics)

SCHEMA = """
CREATE TABLE runs (
    id TEXT PRIMARY KEY, task_id TEXT, action_id TEXT, stage TEXT NOT NULL, role TEXT NOT NULL,
    model TEXT NOT NULL, session_id TEXT, started_at INTEGER NOT NULL, finished_at INTEGER,
    exit_code INTEGER, status TEXT NOT NULL DEFAULT 'running', input_tokens INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0, cost_usd REAL NOT NULL DEFAULT 0,
    wall_seconds INTEGER NOT NULL DEFAULT 0, log_path TEXT, result_text TEXT, error TEXT
);
CREATE TABLE events (
    id TEXT PRIMARY KEY, ts INTEGER NOT NULL, actor TEXT NOT NULL, kind TEXT NOT NULL,
    task_id TEXT, payload_json TEXT NOT NULL
);
"""

# id, action, model, status, exit_code, error, started_at, finished_at, cost_usd
RUNS = [
    ("r1", "A", "m1", "failed", 1, "HTTP 429 Retry-After: 300", 100, 110, 0.25),
    ("r2", "A", "m1", "failed", 1, "HTTP 429", 400, 410, 0.25),
    ("r3", "A", "m2", "completed", 0, None, 1000, 1010, 1.0),
    ("r4", "B", "m2", "completed", 0, None, 200, 210, 0.25),
    ("r5", "C", "m3", "failed", 1, "HTTP 410 model retired", 500, 505, 0.1),
]
EVENTS = ["rate-limited", "rate-limited", "rate-limited", "started"]


class RetroMetricsTest(unittest.TestCase):
    def registry(self, directory):
        path = Path(directory, "registry.db")
        db = sqlite3.connect(path)
        db.executescript(SCHEMA)
        db.executemany(
            "INSERT INTO runs (id, task_id, action_id, stage, role, model, started_at, finished_at, "
            "exit_code, status, cost_usd, error) VALUES (?, 'T', ?, 'impl', 'swe', ?, ?, ?, ?, ?, ?, ?)",
            [(rid, action, model, started, finished, code, status, cost, error)
             for rid, action, model, status, code, error, started, finished, cost in RUNS],
        )
        db.executemany(
            "INSERT INTO events (id, ts, actor, kind, task_id, payload_json) VALUES (?, ?, 'dispatcher', ?, 'T', '{}')",
            [(f"e{index}", index, kind) for index, kind in enumerate(EVENTS)],
        )
        db.commit()
        db.close()
        return path

    def test_counts_failures_recovery_repeats_and_cost(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = self.registry(tmp)
            db = sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)
            try:
                summary = metrics.summarize(db)
            finally:
                db.close()
        self.assertEqual((summary["runs"], summary["failed_runs"]), (5, 3))
        self.assertEqual(summary["rate_limited_events"], 3)
        self.assertEqual(summary["repeat_failures"], 1)
        self.assertAlmostEqual(summary["repeat_share"], round(1 / 3, 4))
        self.assertEqual(summary["recovery_seconds"], {"actions": 1, "median": 910})
        self.assertAlmostEqual(summary["cost_usd"], 1.85)
        self.assertAlmostEqual(summary["cost_usd_failed"], 0.6)
        self.assertEqual(summary["routes"]["m1"]["errors"], {"rate-limited": 2})
        self.assertEqual(summary["routes"]["m3"]["errors"], {"route-gone": 1})
        self.assertEqual(summary["routes"]["m2"]["errors"], {})

    def test_error_text_maps_to_classes(self):
        self.assertEqual(metrics.error_class("Model gpt-x not found"), "model-missing")
        self.assertEqual(metrics.error_class("boom"), "other")

    def test_the_command_runs_with_no_argument_on_the_default_registry(self):
        """Реєстр має типовий шлях: команда з документа запускається без аргументу.

        До цього `registry` був обов'язковим, і `dsh-role.md` (шлях `<registry.db>`
        — плейсхолдер) давав «the following arguments are required: registry».
        """
        with tempfile.TemporaryDirectory() as tmp:
            path = self.registry(tmp)
            out = io.StringIO()
            with unittest.mock.patch.object(metrics, "DEFAULT_REGISTRY", path), \
                    contextlib.redirect_stdout(out):
                code = metrics.main([])
        self.assertEqual(0, code)
        self.assertEqual(5, json.loads(out.getvalue())["runs"])

    def test_the_default_registry_is_the_one_sdlc_reads(self):
        self.assertEqual(metrics.sdlc.ROOT / "state.sqlite3", metrics.DEFAULT_REGISTRY)

    def test_the_reader_door_creates_no_schema_and_keeps_the_file_mode(self):
        """Читання через sdlc.connect(readonly=True) нічого не створює й не міняє.

        Порожній файл лишається порожнім (жодної таблиці), а права файла не
        змінюються: метрики лише рахують, вони не досхемують реєстр.
        """
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "empty.sqlite3")
            sqlite3.connect(path).close()
            path.chmod(0o644)
            db = metrics.sdlc.connect(readonly=True, path=path)
            try:
                tables = db.execute("SELECT name FROM sqlite_master").fetchall()
            finally:
                db.close()
            self.assertEqual([], tables)
            self.assertEqual(0o644, path.stat().st_mode & 0o777)

    def test_no_failures_means_no_recovery_or_share(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "registry.db")
            db = sqlite3.connect(path)
            db.executescript(SCHEMA)
            db.execute("INSERT INTO runs (id, action_id, stage, role, model, started_at, finished_at, exit_code, status) "
                       "VALUES ('r', 'A', 'impl', 'swe', 'm', 1, 2, 0, 'completed')")
            db.commit()
            db.close()
            db = sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)
            try:
                summary = metrics.summarize(db)
            finally:
                db.close()
        self.assertIsNone(summary["repeat_share"])
        self.assertEqual(summary["recovery_seconds"], {"actions": 0, "median": None})


if __name__ == "__main__":
    unittest.main()
