"""Замір повного Android CI PR: рядок на спробу, черга, паралельність і межі.

Мережі в тестах немає: підставний `gh` віддає фікстури прогонів, спроб і джоб,
а підставлене дерево містить справжній `ci.yml` (його копію), тож набір
штатних джоб і робочі кроки читаються з workflow, а не з констант тесту.
"""

import contextlib
import csv
import datetime
import io
import json
import os
import shutil
import stat
import sys
import tempfile
import unittest
import unittest.mock
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
MECHANISM = REPO_ROOT / "scripts" / "ci_android_timing.py"
sys.path.insert(0, str(MECHANISM.parent))

import ci_android_timing as c  # noqa: E402

BASE = datetime.datetime(2026, 12, 31, 10, 0, 0, tzinfo=datetime.timezone.utc)


def iso(seconds: float) -> str:
    return (BASE + datetime.timedelta(seconds=seconds)).strftime("%Y-%m-%dT%H:%M:%SZ")


def make_steps(name: str, conclusion: str = "success") -> list[dict]:
    core = SPEC.core_steps.get(name, ())
    if core:
        return [{"name": "Checkout", "conclusion": "success"}] + [
            {"name": step, "conclusion": conclusion} for step in core
        ]
    return [{"name": "Run guard", "conclusion": conclusion}]


def make_job(
    name: str,
    start: float | None,
    end: float | None,
    *,
    conclusion: str = "success",
    steps: list[dict] | None = None,
) -> dict:
    if steps is None:
        steps = [] if conclusion == "skipped" else make_steps(
            name, "success" if conclusion == "success" else conclusion
        )
    started = iso(start) if start is not None else None
    completed = iso(end) if end is not None else None
    return {
        "name": name,
        "status": "completed",
        "conclusion": conclusion,
        "started_at": started,
        "completed_at": completed,
        "steps": steps,
    }


def make_attempt(
    run_id: str,
    attempt: int = 1,
    *,
    created: float = 0,
    started: float | None = 0,
    status: str = "completed",
    conclusion: str = "success",
    event: str = "pull_request",
    branch: str = "pr-branch",
    pr: int | None = None,
) -> dict:
    pull_requests = (
        [{"number": pr, "head": {"ref": branch}}] if pr is not None else []
    )
    return {
        "id": int(run_id),
        "run_attempt": attempt,
        "status": status,
        "conclusion": conclusion,
        "event": event,
        "head_branch": branch,
        "head_sha": "a" * 40,
        "created_at": iso(created),
        "run_started_at": iso(started) if started is not None else None,
        "updated_at": iso(created),
        "pull_requests": pull_requests,
    }


def standard_jobs(
    *,
    jvm_durations: dict[str, float] | None = None,
    omit: set[str] | None = None,
    skip: set[str] | None = None,
    fail: dict[str, float] | None = None,
    missing_ts: dict[str, str] | None = None,
    core_skip: set[str] | None = None,
    jvm_start: float = 10,
    classify_start: float = 2,
    classify_end: float = 5,
) -> list[dict]:
    """Усі штатні джоби з передбачуваним таймлайном від BASE.

    Типово: classify 2..5, release 2..4, JVM 10..110, Kover 115..175,
    API 35 8..58; технічне завершення — 175 с.
    """
    omit = omit or set()
    skip = skip or set()
    fail = fail or {}
    missing_ts = missing_ts or {}
    core_skip = core_skip or set()
    jvm_durations = jvm_durations or {}
    jobs: list[dict] = []
    classify_name = SPEC.classify_name
    release_name = SPEC.release_name
    root_names = sorted({
        name for name in SPEC.standard_names
        if name not in set(SPEC.jvm_names)
        and name not in {
            classify_name,
            release_name,
            SPEC.coverage_name,
            SPEC.api35_name,
        }
        and not SPEC.needs[SPEC.names_to_key[name]]
    })
    # Гейти й script-tests: кореневі джоби без `needs`.
    for name in root_names:
        if name in omit:
            continue
        jobs.append(make_job(
            name, 2, 6, conclusion="skipped" if name in skip else "success"
        ))

    for name, start, end in (
        (classify_name, classify_start, classify_end),
        (release_name, 2, 4),
    ):
        if name not in omit:
            jobs.append(make_job(
                name, start, end,
                conclusion="skipped" if name in skip else "success",
            ))

    jvm_max_end = 0.0
    for index, name in enumerate(SPEC.jvm_names):
        if name in omit:
            continue
        duration = jvm_durations.get(name, 100)
        end = jvm_start + duration
        jvm_max_end = max(jvm_max_end, end)
        started = start = None if missing_ts.get(name) == "started_at" else jvm_start
        completed = None if missing_ts.get(name) == "completed_at" else end
        jvm_job = make_job(
            name, started, completed,
            conclusion=(
                "skipped" if name in skip else
                "failure" if name in fail else "success"
            ),
            steps=(
                [] if name in skip else
                make_steps(name, "success" if name not in fail and name not in core_skip
                           else "failure" if name in fail else "skipped")
            ),
        )
        jobs.append(jvm_job)

    # Android Lint, R8, Recommendation eval після classify(5).
    for name, end in (
        ("Android Lint", 26),
        ("R8 minified APK", 30),
        ("Recommendation eval", 25),
    ):
        if name in omit:
            continue
        jobs.append(make_job(
            name, 6, end,
            conclusion=(
                "skipped" if name in skip else
                "failure" if name in fail else "success"
            ),
            steps=(
                [] if name in skip else
                make_steps(name, "success" if name not in fail and name not in core_skip
                           else "failure" if name in fail else "skipped")
            ),
        ))

    if SPEC.coverage_name not in omit:
        kover_start = jvm_max_end + 5
        kover_end = kover_start + 60
        jobs.append(make_job(
            SPEC.coverage_name, kover_start, kover_end,
            conclusion=(
                "skipped" if SPEC.coverage_name in skip else
                "failure" if SPEC.coverage_name in fail else "success"
            ),
            steps=(
                [] if SPEC.coverage_name in skip else
                make_steps(
                    SPEC.coverage_name,
                    "success" if SPEC.coverage_name not in fail
                    and SPEC.coverage_name not in core_skip
                    else "failure" if SPEC.coverage_name in fail else "skipped",
                )
            ),
        ))

    if SPEC.api35_name not in omit:
        api_prereq = max(4, classify_end)
        api_start = api_prereq + 3
        api_end = api_start + 50
        jobs.append(make_job(
            SPEC.api35_name, api_start, api_end,
            conclusion=(
                "skipped" if SPEC.api35_name in skip else
                "failure" if SPEC.api35_name in fail else "success"
            ),
            steps=(
                [] if SPEC.api35_name in skip else
                make_steps(
                    SPEC.api35_name,
                    "success" if SPEC.api35_name not in fail
                    and SPEC.api35_name not in core_skip
                    else "failure" if SPEC.api35_name in fail else "skipped",
                )
            ),
        ))
    return jobs


def environment(**overrides):
    base = {"PATH": "/usr/bin:/bin", "HOME": str(REPO_ROOT), "LC_ALL": "C", "LANG": "C"}
    base.update(overrides)
    return base


def run(argv):
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = c.main(argv)
    return code, out.getvalue(), err.getvalue()


class CliFixture(unittest.TestCase):
    """Підставне дерево зі справжнім `ci.yml` і підставний `gh`."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="ci-android-timing-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        clean = {key: value for key, value in os.environ.items()
                 if not key.startswith("GIT_")}
        patcher = unittest.mock.patch.dict(os.environ, clean, clear=True)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.tree = self.root / "tree"
        (self.tree / ".github" / "workflows").mkdir(parents=True)
        shutil.copyfile(
            REPO_ROOT / ".github" / "workflows" / "ci.yml",
            self.tree / ".github" / "workflows" / "ci.yml",
        )
        self.fixtures = self.root / "gh"
        self.fixtures.mkdir()
        self.log = self.root / "gh.log"
        self.empty = self.root / "empty"
        self.empty.mkdir()
        self.gh = self.root / "bin" / "gh"
        self.gh.parent.mkdir()
        self.write_gh()
        self.runs: list[dict] = []

    def write_gh(self) -> None:
        self.gh.write_text(
            "#!/usr/bin/env bash\n"
            "unset -f cat printf 2>/dev/null || true\n"
            'printf \'%s\\n\' "$*" >> "$FAKE_GH_LOG"\n'
            'args=("$@")\n'
            'if [[ ${args[0]:-} == api ]]; then args=("${args[@]:1}"); fi\n'
            'endpoint="${args[*]}"\n'
            'case "$endpoint" in\n'
            "  */actions/workflows/*/runs*)\n"
            '    cat "$FAKE_GH_FIXTURES/runs.json" ;;\n'
            "  */actions/runs/*/attempts/*/jobs*)\n"
            '    rest=${endpoint##*/actions/runs/}\n'
            '    id=${rest%%/*}\n'
            '    rest=${rest#*/attempts/}\n'
            '    attempt=${rest%%/*}\n'
            '    cat "$FAKE_GH_FIXTURES/jobs-$id-$attempt.json" ;;\n'
            "  */actions/runs/*/attempts/*)\n"
            '    rest=${endpoint##*/actions/runs/}\n'
            '    id=${rest%%/*}\n'
            '    attempt=${rest##*/attempts/}\n'
            '    cat "$FAKE_GH_FIXTURES/attempt-$id-$attempt.json" ;;\n'
            "  */actions/runs/*)\n"
            '    rest=${endpoint##*/actions/runs/}\n'
            '    id=${rest%%\\?*}\n'
            '    cat "$FAKE_GH_FIXTURES/run-$id.json" ;;\n'
            "  *) printf 'unexpected gh call: %s\\n' \"$endpoint\" >&2; exit 2 ;;\n"
            "esac\n",
            encoding="utf-8",
        )
        self.gh.chmod(self.gh.stat().st_mode | stat.S_IXUSR)

    def add_run(
        self,
        run_id: str,
        branch: str,
        attempts: list[tuple[dict, list[dict]]],
        *,
        created_at: str,
        conclusion: str | None = None,
    ) -> None:
        latest = attempts[-1][0]
        run = {
            "id": int(run_id),
            "run_attempt": len(attempts),
            "status": "completed",
            "conclusion": conclusion or latest.get("conclusion"),
            "event": "pull_request",
            "head_branch": branch,
            "head_sha": "a" * 40,
            "created_at": created_at,
            "updated_at": created_at,
            "pull_requests": [],
        }
        self.runs.append(run)
        (self.fixtures / ("run-%s.json" % run_id)).write_text(
            json.dumps(run), encoding="utf-8"
        )
        for number, (attempt, jobs) in enumerate(attempts, start=1):
            attempt = dict(attempt)
            attempt.setdefault("id", int(run_id))
            attempt["run_attempt"] = number
            attempt.setdefault("event", "pull_request")
            attempt.setdefault("head_branch", branch)
            attempt.setdefault("head_sha", "a" * 40)
            attempt.setdefault("pull_requests", [])
            (self.fixtures / ("attempt-%s-%d.json" % (run_id, number))).write_text(
                json.dumps(attempt), encoding="utf-8"
            )
            (self.fixtures / ("jobs-%s-%d.json" % (run_id, number))).write_text(
                json.dumps({"total_count": len(jobs), "jobs": jobs}),
                encoding="utf-8",
            )
        (self.fixtures / "runs.json").write_text(
            json.dumps({"workflow_runs": self.runs}), encoding="utf-8"
        )

    def check(self, *extra: str):
        with unittest.mock.patch.dict(os.environ, environment(
            PATH="%s:/usr/bin:/bin" % self.gh.parent,
            FAKE_GH_LOG=str(self.log),
            FAKE_GH_FIXTURES=str(self.fixtures),
        )):
            return run(["--root", str(self.tree), "--repo", "owner/name", *extra])

    def calls(self) -> list[str]:
        if not self.log.exists():
            return []
        return self.log.read_text(encoding="utf-8").splitlines()


class WorkflowTest(unittest.TestCase):
    def test_the_real_workflow_has_the_expected_full_android_shape(self):
        spec = c.load_workflow_spec(REPO_ROOT)
        self.assertEqual(10, len(spec.jvm_names))
        self.assertIn("Kover aggregate gate", spec.standard_names)
        self.assertIn("Accessibility journey (API 35)", spec.standard_names)
        self.assertNotIn("Web typecheck and vitest", spec.standard_names)
        self.assertIn("classify", spec.needs[spec.coverage_key])
        self.assertIn("jvm-partitions", spec.needs[spec.coverage_key])
        self.assertIn("Run Android Lint", spec.core_steps["Android Lint"])
        self.assertEqual(
            ("Generate merged reports and enforce thresholds",),
            spec.core_steps[spec.coverage_name],
        )

    def test_a_missing_workflow_is_unknown(self):
        with tempfile.TemporaryDirectory() as temporary:
            with self.assertRaises(c.TimingError):
                c.load_workflow_spec(Path(temporary))


class AnalyzeTest(unittest.TestCase):
    def setUp(self):
        self.spec = SPEC

    def test_successful_full_android_row_has_separate_intervals_and_runner_minutes(self):
        jobs = standard_jobs()
        row = c.analyze_attempt(
            self.spec, make_attempt("100"), jobs
        )
        self.assertTrue(row["included"], row["exclusion_reasons"])
        self.assertEqual([], row["exclusion_reasons"])
        self.assertTrue(row["metrics_available"])
        self.assertEqual(175, row["elapsed_s"])
        self.assertEqual(2, row["workflow_queue_s"])
        self.assertEqual(6, row["first_useful_start_s"])
        self.assertEqual(12, row["queue_s"])
        self.assertEqual(105, row["jvm_interval_s"])
        self.assertEqual(5, row["jvm_queue_s"])
        self.assertEqual(100, row["jvm_run_s"])
        self.assertEqual(65, row["kover_interval_s"])
        self.assertEqual(5, row["kover_queue_s"])
        self.assertEqual(60, row["kover_run_s"])
        self.assertEqual(53, row["api35_interval_s"])
        self.assertEqual(3, row["api35_queue_s"])
        self.assertEqual(50, row["api35_run_s"])
        self.assertEqual(16.67, row["runner_minutes_jvm"])
        self.assertEqual(1.0, row["runner_minutes_kover"])
        self.assertEqual(0.83, row["runner_minutes_api35"])
        self.assertGreater(row["runner_minutes_total"], row["runner_minutes_jvm"])
        self.assertEqual(10, row["jvm_jobs_executed"])
        self.assertEqual([], row["extra_executed_jobs"])

    def test_parallel_jobs_do_not_sum_into_elapsed(self):
        durations = {name: 10 for name in self.spec.jvm_names}
        durations[self.spec.jvm_names[0]] = 600
        durations[self.spec.jvm_names[1]] = 600
        row = c.analyze_attempt(
            self.spec, make_attempt("101"), standard_jobs(jvm_durations=durations)
        )
        self.assertTrue(row["included"])
        # JVM: 10..610 (стінний час), Kover: 615..675 -> повний час 675 с.
        self.assertEqual(675, row["elapsed_s"])
        self.assertEqual(605, row["jvm_interval_s"])
        self.assertEqual(5, row["jvm_queue_s"])
        self.assertEqual(600, row["jvm_run_s"])
        self.assertEqual(21.33, row["runner_minutes_jvm"])
        self.assertGreater(row["runner_minutes_total"] * 60, row["elapsed_s"])
        self.assertLess(row["jvm_run_s"], 600 * 2)

    def test_missing_timestamp_excludes_and_leaves_metrics_empty(self):
        for field in ("started_at", "completed_at"):
            with self.subTest(field=field):
                jobs = standard_jobs(missing_ts={"Pure JVM": field})
                row = c.analyze_attempt(self.spec, make_attempt("102"), jobs)
                self.assertFalse(row["included"])
                self.assertEqual("missing_timestamp", row["exclusion_primary"])
                self.assertIn("missing_timestamp", row["exclusion_reasons"])
                self.assertIsNone(row["elapsed_s"])
                self.assertIsNone(row["jvm_interval_s"])
                self.assertIsNone(row["runner_minutes_total"])
                self.assertFalse(row["metrics_available"])
                self.assertIn("Pure JVM: %s" % field, row["missing_timestamps"])

    def test_partial_matrix_excludes_with_reason(self):
        jobs = standard_jobs(omit={"Room native SDK 36 (2/2)"})
        row = c.analyze_attempt(self.spec, make_attempt("103"), jobs)
        self.assertFalse(row["included"])
        self.assertEqual("partial_matrix", row["exclusion_primary"])
        self.assertIn("partial_matrix", row["exclusion_reasons"])
        self.assertIn("Room native SDK 36 (2/2)", row["missing_jobs"])
        self.assertFalse(row["metrics_available"])
        self.assertIsNone(row["jvm_interval_s"])

    def test_missing_android_jobs_exclude_as_missing_android(self):
        jobs = [
            make_job(self.spec.classify_name, 2, 5),
            make_job(self.spec.script_tests_name, 2, 6),
        ]
        row = c.analyze_attempt(self.spec, make_attempt("104"), jobs)
        self.assertFalse(row["included"])
        self.assertEqual("missing_android", row["exclusion_primary"])
        self.assertFalse(row["metrics_available"])

    def test_job_failure_excludes_and_names_failed_job(self):
        jobs = standard_jobs(fail={"Pure JVM": 10})
        row = c.analyze_attempt(
            self.spec, make_attempt("105", conclusion="failure"), jobs
        )
        self.assertFalse(row["included"])
        self.assertEqual("failed", row["exclusion_primary"])
        self.assertIn("failed", row["exclusion_reasons"])
        self.assertIn("Pure JVM", row["failed_jobs"])
        self.assertFalse(row["metrics_available"])

    def test_cancellation_excludes_separately(self):
        jobs = standard_jobs(skip={self.spec.coverage_name})
        for job in jobs:
            if job["name"] != self.spec.coverage_name:
                job["conclusion"] = "cancelled"
                for step in job["steps"]:
                    step["conclusion"] = "cancelled"
        row = c.analyze_attempt(
            self.spec, make_attempt("106", conclusion="cancelled"), jobs
        )
        self.assertFalse(row["included"])
        self.assertEqual("cancelled", row["exclusion_primary"])
        self.assertIn("cancelled", row["exclusion_reasons"])

    def test_retry_attempt_is_excluded_and_reused_job_times_are_named(self):
        # Спробі 2 передувала спроба 1: більшість джоб перевикористані зі
        # старими часами (< created_at спроби 2).
        attempt2 = make_attempt("107", 2, created=200, started=201)
        term = c.analyze_attempt(self.spec, attempt2, standard_jobs())
        # Усі джоби стандартного набору залишилися зі старими часами 0..175:
        # жодна не почалася після створення спроби 2 -> це не вимір спроби.
        self.assertFalse(term["included"])
        self.assertEqual("retry_attempt", term["exclusion_primary"])
        self.assertIn("reused_job_timestamps", term["exclusion_reasons"])
        self.assertTrue(term["reused_jobs"])
        self.assertFalse(term["metrics_available"])
        self.assertTrue(all(
            value is None or value >= 0
            for key, value in term.items()
            if key.endswith("_s") and isinstance(value, (int, float))
        ))

        # Реальна повторна спроба: один крок перезапущено після created_at,
        # решта — перевикористані до нього.
        jobs2 = standard_jobs()
        for job in jobs2:
            if job["name"] == self.spec.jvm_names[0]:
                job["started_at"] = iso(210)
                job["completed_at"] = iso(260)
            if job["name"] == self.spec.coverage_name:
                job["started_at"] = iso(270)
                job["completed_at"] = iso(330)
        attempt2_actual = make_attempt("108", 2, created=200, started=201)
        row = c.analyze_attempt(self.spec, attempt2_actual, jobs2)
        self.assertFalse(row["included"])
        self.assertEqual("retry_attempt", row["exclusion_primary"])
        self.assertIn("reused_job_timestamps", row["exclusion_reasons"])
        self.assertEqual(130, row["elapsed_s"])
        self.assertFalse(row["metrics_available"])

    def test_duplicate_job_excludes_instead_of_guessing(self):
        jobs = standard_jobs()
        jobs.append(dict(jobs[-1]))
        row = c.analyze_attempt(self.spec, make_attempt("109"), jobs)
        self.assertFalse(row["included"])
        self.assertEqual("duplicate_job", row["exclusion_primary"])
        self.assertFalse(row["metrics_available"])

    def test_summary_reports_small_sample_and_exclusion_counts(self):
        rows = [
            c.analyze_attempt(self.spec, make_attempt("110"), standard_jobs()),
            c.analyze_attempt(
                self.spec,
                make_attempt("111"),
                standard_jobs(jvm_durations={
                    name: 200 for name in self.spec.jvm_names
                }),
            ),
            c.analyze_attempt(
                self.spec, make_attempt("112"), standard_jobs(omit={"Pure JVM"})
            ),
        ]
        selection = {
            "mode": "recent_full_android_prs",
            "requested_sample": 10,
            "selected_runs": 2,
        }
        summary = c.summarize(rows, selection)
        self.assertEqual(2, summary["comparable_rows"])
        self.assertEqual(1, summary["excluded_rows"])
        self.assertTrue(summary["small_sample"])
        self.assertTrue(summary["warnings"])
        self.assertIn("partial_matrix", summary["exclusions"]["by_primary"])
        elapsed = summary["metrics"]["elapsed_s"]
        self.assertEqual(2, elapsed["n"])
        self.assertEqual(225.0, elapsed["p50"])
        self.assertEqual(265.0, elapsed["p90"])
        self.assertEqual(2.0, summary["runner_minutes_totals"]["kover"])

    def test_percentile_is_linear_interpolation(self):
        self.assertEqual(200.0, c._percentile([100, 200, 300], 50))
        self.assertEqual(280.0, c._percentile([100, 200, 300], 90))
        self.assertIsNone(c._percentile([], 50))
        self.assertEqual(7.0, c._percentile([7], 90))


class SelectionCliTest(CliFixture):
    def test_recent_selection_dedupes_branch_and_names_exclusions(self):
        full = standard_jobs()
        non_android_jobs = [
            make_job("Classify changed paths", 2, 5),
            make_job("Script unit tests", 2, 6),
            make_job("Android Lint", 6, 6, conclusion="skipped", steps=[]),
            make_job("Accessibility journey (API 35)", 6, 6, conclusion="skipped", steps=[]),
        ]
        partial = standard_jobs(omit={"Pure JVM"})
        self.add_run(
            "300", "pr-a",
            [(make_attempt("300", created=0, branch="pr-a"), full)],
            created_at=iso(0),
        )
        self.add_run(
            "299", "pr-a",
            [(make_attempt("299", created=-100, branch="pr-a"), full)],
            created_at=iso(-100),
        )
        self.add_run(
            "298", "pr-b",
            [(make_attempt("298", created=-200, branch="pr-b"), non_android_jobs)],
            created_at=iso(-200),
            conclusion="success",
        )
        self.add_run(
            "297", "pr-c",
            [(make_attempt("297", created=-300, branch="pr-c"), partial)],
            created_at=iso(-300),
        )
        self.add_run(
            "296", "pr-d",
            [(make_attempt("296", created=-400, branch="pr-d"), full)],
            created_at=iso(-400),
        )
        code, out, err = self.check("--sample", "2", "--max-pages", "1")
        self.assertEqual(0, code, err)
        report = json.loads(out)
        selection = report["selection"]
        self.assertEqual("recent_full_android_prs", selection["mode"])
        self.assertEqual(["300", "296"], selection["selected_run_ids"])
        self.assertEqual(["pr-a", "pr-d"], selection["selected_pr_branches"])
        self.assertEqual(2, selection["unique_pr_branches"])
        self.assertEqual(1, selection["screened"]["not_android"])
        self.assertEqual(1, selection["screened"]["partial_android"])
        self.assertEqual(1, selection["screened"]["superseded_same_branch"])
        reasons = {
            (item["run_id"], item["reason"])
            for item in selection["excluded_candidates"]
        }
        self.assertIn(("299", "superseded_by_newer_run_same_branch"), reasons)
        self.assertIn(("297", "partial_android_or_missing_standard_job"), reasons)
        self.assertEqual(2, len(report["attempts"]))
        self.assertTrue(all(row["included"] for row in report["attempts"]))
        self.assertTrue(report["summary"]["small_sample"])
        self.assertEqual(2, report["summary"]["comparable_rows"])
        self.assertIn("event=pull_request", self.calls()[0])
        self.assertIn("ci.yml/runs", self.calls()[0])

    def test_explicit_run_includes_both_attempts_and_csv_has_one_row_each(self):
        failing = standard_jobs(fail={"Pure JVM": 10})
        retry = standard_jobs()
        attempt1 = make_attempt("400", 1, created=0, conclusion="failure")
        attempt2 = make_attempt("400", 2, created=200, started=201)
        self.add_run(
            "400", "pr-retry", [(attempt1, failing), (attempt2, retry)],
            created_at=iso(0),
        )
        code, out, err = self.check("--run-id", "400", "--format", "csv")
        self.assertEqual(0, code, err)
        lines = out.strip().splitlines()
        self.assertEqual(3, len(lines))
        header = lines[0].split(",")
        self.assertIn("run_id", header)
        self.assertIn("run_attempt", header)
        rows = list(csv.DictReader(io.StringIO(out)))
        self.assertEqual(["1", "2"], [row["run_attempt"] for row in rows])
        self.assertEqual(
            ["failed", "retry_attempt"],
            [row["exclusion_primary"] for row in rows],
        )
        self.assertTrue(all(row["included"] == "false" for row in rows))
        self.assertTrue(any("failed" in row["exclusion_reasons"] for row in rows))

    def test_same_sample_gives_the_same_json(self):
        full = standard_jobs()
        for run_id, offset in (("500", 0), ("499", -100)):
            self.add_run(
                run_id, "pr-%s" % run_id,
                [(make_attempt(run_id, created=offset, branch="pr-%s" % run_id), full)],
                created_at=iso(offset),
            )
        code1, out1, err1 = self.check("--sample", "2", "--max-pages", "1")
        code2, out2, err2 = self.check("--sample", "2", "--max-pages", "1")
        self.assertEqual((0, 0), (code1, code2), err1 + err2)
        self.assertEqual(out1, out2)
        report = json.loads(out1)
        self.assertEqual(175, report["attempts"][0]["elapsed_s"])

    def test_sample_file_replays_frozen_selection(self):
        full = standard_jobs()
        self.add_run(
            "600", "pr-frozen",
            [(make_attempt("600", created=0, branch="pr-frozen"), full)],
            created_at=iso(0),
        )
        sample_file = self.root / "baseline.json"
        sample_file.write_text(
            json.dumps({"selection": {"selected_run_ids": ["600"]}}),
            encoding="utf-8",
        )
        code, out, err = self.check("--sample-file", str(sample_file))
        self.assertEqual(0, code, err)
        report = json.loads(out)
        self.assertEqual("explicit_run_ids", report["selection"]["mode"])
        self.assertEqual(["600"], report["selection"]["selected_run_ids"])
        self.assertEqual(1, report["summary"]["comparable_rows"])
        self.assertEqual(175, report["attempts"][0]["elapsed_s"])


# Друге джерело правди для тестів: SPEC читається один раз із реального ci.yml.
SPEC = c.load_workflow_spec(REPO_ROOT)


if __name__ == "__main__":
    unittest.main()
