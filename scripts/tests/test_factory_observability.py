"""Factory observability through its read-only command-line entry point."""

from contextlib import closing
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from urllib.error import HTTPError
from urllib.request import urlopen

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import sdlc

CLI = SCRIPTS / "factory_observability.py"
NOW = 1_800_000_000
TASK = "slk-20261129-aaaaaa"
OLD_HEAD = "a" * 40
NEW_HEAD = "b" * 40


class FactoryObservabilityTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.database = self.root / "state.sqlite3"
        self.connection = sqlite3.connect(self.database)
        self.addCleanup(self.connection.close)
        self.connection.executescript(sdlc.SCHEMA)
        self.connection.execute(
            "INSERT INTO tasks (id,title,state,pr_number,head_sha,created_at,updated_at) "
            "VALUES (?,?,?,?,?,?,?)",
            (TASK, "Internal title credential=secret-marker", "qa-passed", 1924, OLD_HEAD, NOW-100, NOW-20),
        )
        self.connection.execute(
            "INSERT INTO actions (id,task_id,stage,role,state,created_at,updated_at) "
            "VALUES (?,?,?,?,?,?,?)",
            ("check-a", TASK, "review-spec", "spec-reviewer", "running", NOW-90, NOW-30),
        )
        self.connection.execute(
            "INSERT INTO runs (id,task_id,action_id,stage,role,model,session_id,started_at,finished_at,"
            "status,error,result_text,log_path) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
            ("run-a", TASK, "check-a", "review-spec", "spec-reviewer", "beam-contributor",
             "session-a", NOW-80, NOW-40, "completed", "secret-marker", "secret-marker", "/secret-marker"),
        )
        self.connection.execute(
            "INSERT INTO reviews (id,task_id,pr_number,head_sha,axis,verdict,artifact_sha256,reviewer_run,"
            "created_at) VALUES (?,?,?,?,?,?,?,?,?)",
            ("review-a", TASK, 1924, OLD_HEAD, "spec", "PASS", "c"*64, "run-a", NOW-40),
        )
        self.connection.commit()

    def invoke(self, mode, *args, now=NOW, success=True):
        result = subprocess.run(
            [sys.executable, str(CLI), mode, "--database", str(self.database), "--as-of", str(now), *map(str, args)],
            capture_output=True, text=True, check=False,
        )
        if success:
            self.assertEqual(result.returncode, 0, result.stderr)
        return result

    def test_snapshot_matches_reviews_to_current_pr_head_and_omits_raw_text(self):
        github = self.root / "github.json"
        github.write_text(json.dumps({
            "repo": "Samuel-Ku/slukhayka",
            "capturedAt": "2027-01-15T08:00:00Z",
            "pullRequests": [{
                "number": 1924, "headRefOid": NEW_HEAD, "mergeStateStatus": "BLOCKED",
                "statusCheckRollup": [{"status": "COMPLETED", "conclusion": "FAILURE"}],
            }],
        }))
        stdout = self.invoke("snapshot", "--github-snapshot", github).stdout
        self.assertNotIn("secret-marker", stdout)
        task = json.loads(stdout)["tasks"][0]
        self.assertEqual(task["current_roles"], ["spec-reviewer"])
        self.assertEqual(task["pull"]["head"], NEW_HEAD)
        self.assertEqual(task["pull"]["checks"]["failed"], 1)
        self.assertEqual(task["reviews"][0]["head_status"], "historical")
        self.assertEqual(task["attempts"][0]["queue_seconds"], 10)
        self.assertEqual(task["attempts"][0]["run_seconds"], 40)
        self.assertEqual(task["attempts"][0]["session"], "session-a")


    def event(self, identity, kind, when, **payload):
        self.connection.execute(
            "INSERT INTO events VALUES (?,?,?,?,?,?)",
            (identity, when, "dispatcher", kind, TASK, json.dumps(payload)),
        )
        self.connection.commit()

    def test_dashboard_and_retro_share_incident_and_recovery_evidence(self):
        self.event("open-a", "route-incident-opened", NOW-180,
                   incident="incident-a", route="opencode/beam", reason="rate-limit",
                   scope="account", key_alias="primary", raw_error="secret-marker")
        self.event("update-a", "route-incident-updated", NOW-160,
                   incident="incident-a", route="opencode/beam", next_at=NOW-50)
        self.event("probe-a", "route-probe-finished", NOW-120,
                   incident="incident-a", route="opencode/beam", result="passed")
        self.event("recovered-a", "route-incident-recovered", NOW-110,
                   incident="incident-a", route="opencode/beam", result="completed")
        self.event("diagnostic-a", "route-incident-opened", NOW-90,
                   incident="diagnostic-incident", route="opencode/beam", diagnostic=True)
        self.event("finished-a", "run-finished", NOW-55, route="opencode/beam",
                   status="failed", reason="provider-not-registered", error="secret-marker")
        page = self.invoke("dashboard").stdout
        self.assertIn("incident-a", page)
        self.assertIn("opencode/beam", page)
        self.assertIn("recovered-a", page)
        self.assertIn("diagnostic-incident", page)
        self.assertNotIn("secret-marker", page)
        retro = self.invoke("retro").stdout
        self.assertIn("Інциденти: 1", retro)
        self.assertIn("70 с", retro)
        self.assertIn("provider-not-registered", retro)
        self.assertIn("recovered-a", retro)
        self.assertNotIn("diagnostic-incident", retro)

    def test_dashboard_keeps_verified_go_route_alias_but_hides_other_at_identifiers(self):
        secondary = "opencode-go/beam-contributor@secondary"
        self.event("secondary-run", "run-finished", NOW-55, route=secondary,
                   status="completed", run="run-a")
        self.event("private-run", "run-finished", NOW-51, route="provider/operator@private",
                   status="failed")
        page = self.invoke("dashboard").stdout
        self.assertIn(secondary, page)
        self.assertNotIn("operator@private", page)

    def test_dashboard_reports_measured_http_counts_separately_from_dsh_runs(self):
        primary = "opencode-go/iceman-contributor-free"
        secondary = primary + "@secondary"
        self.event(
            "primary-finished", "run-finished", NOW-55, run="run-a", route=primary,
            key_alias="primary", quota_group="go-primary", requested_model="iceman-contributor-free",
            served_model="iceman", http_requests=2, http_429=1,
        )
        self.event(
            "same-run-recorded-later", "run-finished", NOW-54, run="run-a", route=primary,
            key_alias="primary", quota_group="go-primary", requested_model="iceman-contributor-free",
        )
        self.event(
            "secondary-finished", "run-finished", NOW-53, run="run-b", route=secondary,
            key_alias="secondary", quota_group="go-secondary", http_requests=1, http_429=0,
        )
        self.event(
            "secondary-unmeasured", "run-finished", NOW-52, run="run-c", route=secondary,
            key_alias="secondary", quota_group="go-secondary", http_requests=True, http_429=-3,
        )
        self.event(
            "diagnostic", "run-finished", NOW-51, run="run-d", route=primary, diagnostic=True,
            http_requests=50, http_429=49,
        )
        self.event(
            "future", "run-finished", NOW+1, run="run-e", route=primary,
            http_requests=20, http_429=20,
        )

        snapshot = json.loads(self.invoke("snapshot").stdout)
        self.assertEqual(len(snapshot["provider_metrics"]), 2)
        metrics = {row["route"]: row for row in snapshot["provider_metrics"]}
        self.assertEqual(len(metrics), 2)
        self.assertEqual(metrics[primary]["dsh_runs"], 1)
        self.assertEqual(metrics[primary]["http_requests"], {"total": 2, "measured_runs": 1})
        self.assertEqual(metrics[primary]["http_429"], {"total": 1, "measured_runs": 1})
        self.assertEqual(metrics[primary]["requested_models"], ["iceman-contributor-free"])
        self.assertEqual(metrics[primary]["served_models"], ["iceman"])
        self.assertEqual(metrics[secondary]["quota_group"], "go-secondary")
        self.assertEqual(metrics[secondary]["dsh_runs"], 2)
        self.assertEqual(metrics[secondary]["http_requests"], {"total": 1, "measured_runs": 1})
        self.assertEqual(metrics[secondary]["http_429"], {"total": 0, "measured_runs": 1})

        page = self.invoke("dashboard").stdout
        self.assertIn("Запуски DSH", page)
        self.assertIn("HTTP-запити", page)
        self.assertIn("Невідомо для 1 із 2 запусків", page)

    def test_dashboard_preserves_http_429_when_request_counter_is_unknown(self):
        route = "openrouter/recursive/flint-v1.0:free"
        self.event(
            "partial", "run-finished", NOW-55, run="run-a", route=route, http_429=1,
        )
        snapshot = json.loads(self.invoke("snapshot").stdout)
        row, = snapshot["provider_metrics"]
        self.assertEqual(row["http_requests"], {"total": None, "measured_runs": 0})
        self.assertEqual(row["http_429"], {"total": 1, "measured_runs": 1})


    def test_last_successful_sources_are_visible_after_independent_outages(self):
        cache = self.root / "private-cache.json"
        github = self.root / "github.json"
        github.write_text(json.dumps({
            "repo": "Samuel-Ku/slukhayka",
            "capturedAt": "2027-01-15T08:00:00Z",
            "pullRequests": [{"number": 1924, "headRefOid": NEW_HEAD}],
        }))
        flags = ("--cache", cache, "--github-snapshot", github)
        self.invoke("snapshot", *flags)
        self.assertEqual(cache.stat().st_mode & 0o777, 0o600)
        github.unlink()
        current = json.loads(self.invoke("snapshot", *flags, now=NOW+20).stdout)
        self.assertFalse(current["stale"])
        self.assertEqual(current["sources"]["github"]["status"], "stale")
        self.assertEqual(current["tasks"][0]["pull"]["head"], NEW_HEAD)
        self.connection.close()
        self.database.unlink()
        earlier = json.loads(self.invoke("snapshot", *flags, now=NOW+80).stdout)
        self.assertTrue(earlier["stale"])
        self.assertEqual(earlier["age_seconds"], 60)
        self.assertEqual(earlier["tasks"][0]["id"], TASK)
        dashboard = self.invoke("dashboard", *flags, now=NOW+80).stdout
        self.assertIn("збережений зріз, вік 60 с", dashboard)

    def test_refuses_to_write_output_over_the_journal(self):
        original = self.database.read_bytes()
        result = self.invoke("dashboard", "--output", self.database, success=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.database.read_bytes(), original)


    def test_running_dashboard_serves_html_on_loopback_only(self):
        cache = self.root / "private-cache.json"
        self.invoke("snapshot", "--cache", cache)
        self.connection.close()
        self.database.unlink()
        with subprocess.Popen(
            [sys.executable, str(CLI), "serve", "--database", str(self.database), "--cache", str(cache), "--port", "0"],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        ) as process:
            try:
                url = process.stdout.readline().strip()
                self.assertRegex(url, r"^http://127[.]0[.]0[.]1:[0-9]+/$")
                with urlopen(url, timeout=3) as response:
                    self.assertEqual(response.headers["Cache-Control"], "no-store")
                    self.assertIn(TASK, response.read().decode())
                with self.assertRaises(HTTPError) as error:
                    urlopen(url + "private-cache.json", timeout=3)
                self.assertEqual(error.exception.code, 404)
                error.exception.close()
            finally:
                process.terminate()
                process.wait(timeout=3)

    def test_legacy_journal_reports_coverage_instead_of_inventing_history(self):
        self.connection.close()
        self.database.unlink()
        with closing(sqlite3.connect(self.database)) as legacy, legacy:
            legacy.execute("CREATE TABLE tasks (id TEXT PRIMARY KEY, state TEXT)")
            legacy.execute("INSERT INTO tasks VALUES (?, ?)", (TASK, "blocked"))
        snapshot = json.loads(self.invoke("snapshot").stdout)
        self.assertEqual(snapshot["tasks"][0]["state"], "blocked")
        self.assertFalse(snapshot["sources"]["journal"]["reviews"]["available"])
        retro = self.invoke("retro").stdout
        self.assertIn("Покриття неповне", retro)
        self.assertIn("Інциденти: невідомо", retro)


    def test_weekly_compares_scoped_repeats_and_recovery_with_recorded_decisions(self):
        day = 86400
        scope = {"route": "opencode/beam", "reason": "rate-limit", "scope": "account"}
        self.event("pre-window", "route-probe-started", NOW-15*day, incident="old-probe", **scope)
        for label, opened, repeated, seconds in (
            ("previous", NOW-9*day, 1, 120), ("current", NOW-day, 2, 60),
        ):
            self.event(f"open-{label}", "route-incident-opened", opened,
                       incident=label, attempt=f"attempt-{label}-start", **scope)
            for index in range(repeated):
                self.event(f"repeat-{label}-{index}", "route-incident-updated", opened+index+1,
                           incident=label, attempt=f"attempt-{label}-{index}", result="refused", **scope)
            self.event(f"recheck-{label}", "route-incident-updated", opened+30,
                       incident=label, attempt=f"attempt-{label}-schedule", result="recheck-scheduled", **scope)
            self.event(f"recovered-{label}", "route-incident-recovered", opened+seconds,
                       incident=label, result="completed", **scope)
        self.event("probe-without-opening", "route-probe-started", NOW-day,
                   incident="partial-probe", **scope)
        self.event("round-previous", "round-recorded", NOW-9*day, round=4, verdict="kept", note="secret-marker")
        self.event("round-current", "round-recorded", NOW-day, round=5, verdict="watch")
        self.event("unknown-decision", "round-recorded", NOW-day, round=6, verdict="secret-marker")
        retro = self.invoke("retro").stdout
        self.assertIn("Інциденти: 1.", retro)
        self.assertIn("120 с → 60 с", retro)
        self.assertIn("Повторні відмови в тій самій області, попереднє → поточне · 1 → 2.", retro)
        self.assertIn("round-previous", retro)
        self.assertIn("round-current", retro)
        self.assertIn("kept", retro)
        self.assertIn("watch", retro)
        self.assertNotIn("secret-marker", retro)
        self.assertNotIn("unknown-decision", retro)

    def test_weekly_zero_incidents_does_not_hide_uninstrumented_failures(self):
        self.event("some-historical-429", "rate-limited", NOW-50, error="secret-marker")
        retro = self.invoke("retro").stdout
        self.assertIn("Покриття структурованими інцидентами не підтверджене", retro)
        self.assertIn("Історичні сигнали 429: 1", retro)
        self.assertNotIn("secret-marker", retro)


    def test_dashboard_shows_current_recovery_evidence_and_safe_route(self):
        self.connection.execute("UPDATE actions SET state='queued', next_at=?, updated_at=?", (NOW+65, NOW-25))
        self.connection.commit()
        self.event("finish-with-route", "run-finished", NOW-40, run="run-a", route="opencode/beam")
        self.event("exhausted", "route-exhausted", NOW-25, action="check-a", stage="review-spec", retry_in=90, blocked=[
            {"route": "opencode/beam", "why": "secret-marker"},
            {"route": "other/free", "why": "unsupported-role"},
        ])
        first = json.loads(self.invoke("snapshot").stdout)["tasks"][0]
        self.assertEqual(first["recovery"]["reason"], "no-eligible-route")
        self.assertEqual(first["recovery"]["next_at"], NOW+65)
        self.assertEqual(first["recovery"]["stage"], "review-spec")
        self.assertEqual(first["attempts"][0]["route"], "opencode/beam")
        self.assertNotIn("secret-marker", json.dumps(first))
        page = self.invoke("dashboard").stdout
        self.assertIn("Немає доступного маршруту", page)
        self.assertIn("other/free", page)
        self.connection.execute("UPDATE actions SET state='failed', updated_at=?", (NOW-10,))
        self.connection.execute("UPDATE tasks SET state='blocked', updated_at=?", (NOW-10,))
        self.connection.commit()
        self.event("held", "action-recovery-held", NOW-10, action="check-a", attempt="run-a",
                   session="session-safe", stage="review-spec", reason="uncertain-session", error="secret-marker")
        task = json.loads(self.invoke("snapshot").stdout)["tasks"][0]
        self.assertEqual(task["recovery"]["reason"], "uncertain-session")
        self.assertEqual(task["recovery"]["session"], "session-safe")
        self.assertIsNone(task["recovery"]["next_at"])
        self.assertIn("Невідомий стан сесії", self.invoke("dashboard").stdout)
        self.connection.execute("UPDATE actions SET state='done', updated_at=?", (NOW-5,))
        self.connection.execute("UPDATE tasks SET state='done', updated_at=?", (NOW-5,))
        self.connection.commit()
        finished = json.loads(self.invoke("snapshot").stdout)["tasks"][0]
        self.assertIsNone(finished["recovery"])
        self.assertTrue(any(event["id"] == "held" for event in finished["events"]))


if __name__ == "__main__":
    unittest.main()
