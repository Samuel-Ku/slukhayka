"""Тести scripts/full_functional_gate.py як процесу й імпортованого модуля.

Стиль той самий, що в test_review_gate.py: скрипт женеш підпроцесом, жоден
тест не ходить на пристрій і не читає справжній звіт — звіти підставні у
тимчасовій теці. Піниться рівно обіцянка гейта: без повного pass-звіту під
цей коміт реліз не проходить; fail/blocked одного пункту валить увесь гейт.
"""

import contextlib
import hashlib
import importlib.util
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

REPO_ROOT = Path(__file__).resolve().parents[2]
MODULE = REPO_ROOT / "scripts" / "full_functional_gate.py"
spec = importlib.util.spec_from_file_location("full_functional_gate", MODULE)
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

COMMIT = "a" * 40
EVIDENCE = "спостережено на пристрої: результат, позиція й стан кнопки зійшлися"


def run_gate(*args, env=None):
    return subprocess.run(
        [sys.executable, str(MODULE), *args],
        capture_output=True, text=True, timeout=60,
        env={**dict(PATH="/usr/bin:/bin"), **(env or {})},
    )


def passing_report(expected_ids, commit=COMMIT, apk_sha256="b" * 64):
    report = {
        "schemaVersion": 2,
        "upgradeFrom": {"versionName": "1.4.1", "apkSha256": "c" * 64},
        "controlSet": {"versionName": "1.4.1", "books": "Захар Беркут",
                       "expected": "Продовження з 00:45", "observed": "Початок з 00:00",
                       "evidence": "https://example.org/run/41"},
        "upgradeTestedAt": "2026-12-13T16:30:00+01:00",
        "versionName": "1.4.2",
        "commit": commit,
        "apkSha256": apk_sha256,
        "device": {"serial": "2e7073f4", "model": "IN2023", "android": "14"},
        "testedAt": "2026-12-13T15:00:00+01:00",
        "results": [
            {"id": item_id, "verdict": "pass", "evidence": EVIDENCE,
             **({"searchEvidence": {"query": "Захар Беркут", "source": item_id[5:]}}
                if item_id.startswith("play-") else {})}
            for item_id in expected_ids
        ],
    }

    report["upgradeResults"] = [dict(row, evidence="Після оновлення. " + EVIDENCE) for row in report["results"]]
    return report


class ChecklistCoverageTest(unittest.TestCase):
    def test_checklist_covers_every_source_in_sources_json(self):
        checklist = gate.load_json(gate.DEFAULT_CHECKLIST, "checklist")
        sources = gate.load_json(gate.DEFAULT_SOURCES, "sources")
        expected = gate.expected_item_ids(checklist, sources)
        self.assertIn("widget-resume", expected)
        for row in sources["sources"]:
            wanted = (f"source-refused-{row['id']}" if row.get("scam") is True
                      else f"play-{row['id']}")
            self.assertIn(wanted, expected, row["id"])

    def test_scaffold_covers_the_whole_checklist(self):
        proc = run_gate("--scaffold", "--commit", COMMIT)
        self.assertEqual(0, proc.returncode, proc.stderr)
        report = json.loads(proc.stdout)
        checklist = gate.load_json(gate.DEFAULT_CHECKLIST, "checklist")
        sources = gate.load_json(gate.DEFAULT_SOURCES, "sources")
        expected = gate.expected_item_ids(checklist, sources)
        self.assertEqual(expected, [r["id"] for r in report["results"]])
        self.assertEqual(2, report["schemaVersion"])
        self.assertEqual(expected, [r["id"] for r in report["upgradeResults"]])
        self.assertTrue(all(r["verdict"] == "blocked" for r in report["upgradeResults"]))
        self.assertIsNot(report["results"], report["upgradeResults"])
        self.assertEqual(COMMIT, report["commit"])
        self.assertTrue(all(r["verdict"] == "blocked" for r in report["results"]))


class ValidatorTest(unittest.TestCase):
    def setUp(self):
        checklist = gate.load_json(gate.DEFAULT_CHECKLIST, "checklist")
        sources = gate.load_json(gate.DEFAULT_SOURCES, "sources")
        self.expected = gate.expected_item_ids(checklist, sources)

    def test_complete_pass_report_has_no_failures(self):
        self.assertEqual([], gate.validate_report(
            passing_report(self.expected), self.expected, COMMIT))

    def test_long_placeholders_do_not_prove_a_pass(self):
        for run in ("results", "upgradeResults"):
            for prefix in ("TODO", "НЕ ПЕРЕВІРЕНО"):
                with self.subTest(run=run, prefix=prefix):
                    report = passing_report(self.expected)
                    report[run][0]["evidence"] = "  " + prefix + " " + "x" * 100
                    errors = gate.validate_report(report, self.expected, COMMIT)
                    self.assertTrue(any("placeholder evidence" in e for e in errors))

    def test_template_evidence_cannot_be_promoted_to_pass(self):
        report = passing_report(self.expected)
        checklist = gate.load_json(gate.DEFAULT_CHECKLIST, "checklist")
        report["results"] = gate.scaffold(checklist, self.expected, COMMIT)["results"]
        for item in report["results"]:
            item["verdict"] = "pass"
            if item["id"].startswith("play-"):
                item["searchEvidence"] = {"query": "Захар Беркут", "source": item["id"][5:]}
        failures = gate.validate_report(report, self.expected, COMMIT, report["apkSha256"])
        self.assertEqual(len(self.expected), len(failures))

    def test_pre_release_requires_an_apk_digest(self):
        report = passing_report(self.expected, apk_sha256=None)
        self.assertTrue(gate.validate_report(report, self.expected, COMMIT))

    def test_one_fail_verdict_blocks_the_gate(self):
        report = passing_report(self.expected)
        report["results"][3]["verdict"] = "fail"
        report["results"][3]["evidence"] = "відтворення впало з UNAVAILABLE на PLAYBACK"
        failures = gate.validate_report(report, self.expected, COMMIT)
        self.assertTrue(any(report["results"][3]["id"] in f for f in failures), failures)

    def test_blocked_verdict_blocks_the_gate(self):
        report = passing_report(self.expected)
        report["results"][0]["verdict"] = "blocked"
        failures = gate.validate_report(report, self.expected, COMMIT)
        self.assertTrue(any("blocked" in f for f in failures), failures)

    def test_stale_commit_report_is_rejected(self):
        report = passing_report(self.expected, commit="b" * 40)
        failures = gate.validate_report(report, self.expected, COMMIT)
        self.assertTrue(any("rerun the gate" in f for f in failures), failures)

    def test_missing_result_is_rejected(self):
        report = passing_report(self.expected)
        report["results"] = report["results"][:-1]
        failures = gate.validate_report(report, self.expected, COMMIT)
        self.assertTrue(any("missing result" in f for f in failures), failures)

    def test_duplicate_and_unknown_results_are_rejected(self):
        report = passing_report(self.expected)
        report["results"].append(dict(report["results"][0]))
        report["results"].append({"id": "play-ghost", "verdict": "pass", "evidence": EVIDENCE})
        failures = gate.validate_report(report, self.expected, COMMIT)
        self.assertTrue(any("twice" in f for f in failures), failures)
        self.assertTrue(any("unknown result id play-ghost" in f for f in failures), failures)

    def test_thin_pass_evidence_is_rejected(self):
        report = passing_report(self.expected)
        report["results"][0]["evidence"] = "ок"
        failures = gate.validate_report(report, self.expected, COMMIT)
        self.assertTrue(any("too thin" in f for f in failures), failures)

    def test_apk_sha_must_match_when_apk_is_given(self):
        digest = hashlib.sha256(b"apk-bytes").hexdigest()
        report = passing_report(self.expected, apk_sha256=digest)
        self.assertEqual([], gate.validate_report(report, self.expected, COMMIT, apk_sha256=digest))
        failures = gate.validate_report(report, self.expected, COMMIT, apk_sha256="0" * 64)
        self.assertTrue(any("does not match the APK" in f for f in failures), failures)
        report["apkSha256"] = None
        failures = gate.validate_report(report, self.expected, COMMIT, apk_sha256=digest)
        self.assertTrue(any("is null" in f for f in failures), failures)


    def test_upgrade_results_are_independently_required_and_validated(self):
        for fault in ("absent", "missing", "blocked", "duplicate", "unknown"):
            with self.subTest(fault=fault):
                report = passing_report(self.expected)
                if fault == "absent":
                    del report["upgradeResults"]
                elif fault == "missing":
                    report["upgradeResults"].pop()
                elif fault == "blocked":
                    report["upgradeResults"][0]["verdict"] = "blocked"
                elif fault == "duplicate":
                    report["upgradeResults"].append(dict(report["upgradeResults"][0]))
                else:
                    report["upgradeResults"].append({"id": "ghost", "verdict": "pass", "evidence": EVIDENCE})
                self.assertTrue(gate.validate_report(report, self.expected, COMMIT))

    def test_both_runs_require_real_search_evidence_for_every_play_source(self):
        for run in ("results", "upgradeResults"):
            for source in (key for key in self.expected if key.startswith("play-")):
                for invalid in (None, "", "   ", "TODO", "не перевірено", 123, "x",
                                {"query": "Книга"}, {"source": "site"}, {"query": "TODO", "source": "site"}):
                    with self.subTest(run=run, source=source, invalid=invalid):
                        report = passing_report(self.expected)
                        row = next(r for r in report[run] if r["id"] == source)
                        if invalid is None:
                            row.pop("searchEvidence")
                        else:
                            row["searchEvidence"] = invalid
                        self.assertTrue(gate.validate_report(report, self.expected, COMMIT))

    def test_upgrade_cannot_reuse_clean_observations_or_the_candidate_as_baseline(self):
        for field in ("upgradeResults", "upgradeTestedAt", "upgradeFrom", "controlSet"):
            with self.subTest(field=field):
                report = passing_report(self.expected)
                report[field] = {
                    "upgradeResults": list(reversed(report["results"])),
                    "upgradeTestedAt": report["testedAt"],
                    "upgradeFrom": {"versionName": "1.4.1", "apkSha256": report["apkSha256"]},
                    "controlSet": "missing.json",
                }[field]
                self.assertTrue(gate.validate_report(report, self.expected, COMMIT))

    def test_old_schema_and_missing_upgrade_baseline_never_pass(self):
        report = passing_report(self.expected)
        report["schemaVersion"] = 1
        self.assertTrue(gate.validate_report(report, self.expected, COMMIT))
        for field in ("upgradeFrom", "controlSet"):
            for invalid in (None, "", "   ", 123):
                with self.subTest(field=field, invalid=invalid):
                    report = passing_report(self.expected)
                    report[field] = invalid
                    self.assertTrue(gate.validate_report(report, self.expected, COMMIT))


# Hooks export GIT_DIR and GIT_INDEX_FILE. A nested git init must never
# reinitialize the caller's repository or stage files into its index.
isolated_git = patch.dict(os.environ, {"PATH": os.environ["PATH"]}, clear=True)


class CandidateTest(unittest.TestCase):
    @isolated_git
    def test_only_a_report_commit_can_follow_the_tested_revision(self):
        with tempfile.TemporaryDirectory() as work:
            repo = Path(work)

            def git(*args):
                subprocess.run(["git", "-C", work, "-c", "user.name=Test",
                                "-c", "user.email=test@example.invalid", *args],
                               capture_output=True, check=True)

            git("init")
            report = repo / gate.DEFAULT_REPORT.relative_to(gate.REPO)
            report.parent.mkdir(parents=True)
            code = repo / "app.kt"
            code.write_text("original")
            git("add", ".")
            git("commit", "-m", "candidate")
            candidate = gate.head_commit(repo)
            report.write_text("first")
            git("add", ".")
            git("commit", "-m", "report")
            self.assertEqual(candidate, gate.candidate_commit(repo, gate.head_commit(repo)))
            code.write_text("changed")
            report.write_text("second")
            git("commit", "-am", "mixed")
            head = gate.head_commit(repo)
            self.assertEqual(head, gate.candidate_commit(repo, head))
            self.assertNotEqual(candidate, head)


class ProcessTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)
        checklist = gate.load_json(gate.DEFAULT_CHECKLIST, "checklist")
        sources = gate.load_json(gate.DEFAULT_SOURCES, "sources")
        self.expected = gate.expected_item_ids(checklist, sources)

    def write_report(self, report, name="report.json"):
        path = self.dir / name
        path.write_text(json.dumps(report, ensure_ascii=False), "utf-8")
        return path

    @isolated_git
    def test_pre_release_requires_both_runs_for_the_candidate(self):
        # Exercise the actual shell entry point without contacting GitHub or YouTube.
        root = self.dir
        (root / "scripts").mkdir()
        for source in (MODULE, MODULE.with_name("pre-release.sh"), gate.DEFAULT_CHECKLIST, gate.DEFAULT_SOURCES):
            shutil.copyfile(source, root / source.relative_to(REPO_ROOT))
        for tool in ("gh", "gradlew"):
            path = root / tool
            path.write_text("#!/bin/sh\necho 0\n", encoding="utf-8")
            path.chmod(0o755)
        subprocess.run(["git", "init", "-q"], cwd=root, check=True)
        subprocess.run(["git", "add", "."], cwd=root, check=True)
        subprocess.run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                        "commit", "-qm", "candidate"], cwd=root, check=True)

        def pre_release():
            return subprocess.run(["bash", "scripts/pre-release.sh"], cwd=root, text=True,
                                  env={"PATH": f"{root}:{Path(sys.executable).parent}:/usr/bin:/bin"},
                                  capture_output=True, timeout=30)

        path = root / gate.DEFAULT_REPORT.relative_to(REPO_ROOT)
        path.parent.mkdir(parents=True)
        missing = pre_release()
        self.assertEqual(1, missing.returncode)
        self.assertIn("no functional gate report", missing.stderr)
        report = passing_report(self.expected, commit=gate.head_commit(root))
        path.write_text(json.dumps(report), "utf-8")
        complete = pre_release()
        self.assertEqual(0, complete.returncode, complete.stderr)
        report["upgradeResults"].pop()
        path.write_text(json.dumps(report), "utf-8")
        partial = pre_release()
        self.assertEqual(1, partial.returncode)
        self.assertIn("upgradeResults: missing result", partial.stderr)
        path.write_text(json.dumps(passing_report(self.expected)), "utf-8")
        wrong = pre_release()
        self.assertEqual(1, wrong.returncode)
        self.assertIn("report is bound to commit", wrong.stderr)

    def test_missing_report_fails_with_named_path(self):
        proc = run_gate("--report", str(self.dir / "absent.json"), "--commit", COMMIT)
        self.assertEqual(1, proc.returncode)
        self.assertIn("absent.json", proc.stderr)

    def test_complete_pass_report_exits_zero(self):
        report = self.write_report(passing_report(self.expected))
        proc = run_gate("--report", str(report), "--commit", COMMIT)
        self.assertEqual(0, proc.returncode, proc.stderr)
        self.assertIn("OK", proc.stdout)

    def test_cli_rejects_incomplete_upgrade_report(self):
        data = passing_report(self.expected)
        data["upgradeResults"].pop()
        report = self.write_report(data)
        proc = run_gate("--report", str(report), "--commit", COMMIT)
        self.assertEqual(1, proc.returncode, proc.stderr)

    def test_scaffold_report_alone_does_not_pass(self):
        report = self.write_report(passing_report(self.expected))
        report_data = json.loads(report.read_text("utf-8"))
        for entry in report_data["results"]:
            entry["verdict"] = "blocked"
        report.write_text(json.dumps(report_data, ensure_ascii=False), "utf-8")
        proc = run_gate("--report", str(report), "--commit", COMMIT)
        self.assertEqual(1, proc.returncode)
        self.assertIn("blocked", proc.stderr)

    def test_apk_argument_checks_the_artifact_hash(self):
        apk = self.dir / "app.apk"
        apk.write_bytes(b"apk-bytes")
        digest = hashlib.sha256(b"apk-bytes").hexdigest()
        report = self.write_report(passing_report(self.expected, apk_sha256=digest))
        ok = run_gate("--report", str(report), "--commit", COMMIT, "--apk", str(apk))
        self.assertEqual(0, ok.returncode, ok.stderr)
        bad = run_gate("--report", str(report), "--commit", COMMIT,
                       "--apk", str(self.write_report_bytes()))
        self.assertEqual(1, bad.returncode)

    def write_report_bytes(self):
        other = self.dir / "other.apk"
        other.write_bytes(b"different-bytes")
        return other

    def test_checklist_missing_a_source_is_unknown_not_pass(self):
        checklist = {"items": [i for i in gate.load_json(gate.DEFAULT_CHECKLIST, "checklist")["items"]
                               if i["id"] != "play-lihtar"]}
        bad = self.dir / "checklist.json"
        bad.write_text(json.dumps(checklist, ensure_ascii=False), "utf-8")
        report = self.write_report(passing_report(
            [i for i in self.expected if i != "play-lihtar"]))
        proc = run_gate("--report", str(report), "--commit", COMMIT, "--checklist", str(bad))
        self.assertEqual(2, proc.returncode)
        self.assertIn("play-lihtar", proc.stderr)


REPO_SLUG = "Samuel-Ku/slukhayka"
RUN_URL = "https://github.com/Samuel-Ku/slukhayka/actions/runs/555"


def full_android_jobs():
    return [
        {"name": name, "conclusion": "success",
         "steps": [{"name": step, "conclusion": "success"} for step in steps]}
        for name, steps in gate.REQUIRED_ANDROID_STEPS.items()
    ]


def eligible_run(sha, **overrides):
    run = {
        "id": 555,
        "head_sha": sha,
        "status": "completed",
        "conclusion": "success",
        "event": "push",
        "head_branch": "release/v1.9",
        "path": ".github/workflows/ci.yml",
        "head_repository": {"full_name": REPO_SLUG},
        "html_url": RUN_URL,
    }
    run.update(overrides)
    return run


class EvidenceTest(unittest.TestCase):
    @isolated_git
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.repo = Path(self.tmp.name)
        self.git("init")
        self.report = self.repo / gate.DEFAULT_REPORT.relative_to(gate.REPO)
        self.report.parent.mkdir(parents=True)
        (self.repo / "app.kt").write_text("original")
        self.report.write_text("{}")
        self.git("add", ".")
        self.git("commit", "-qm", "candidate")
        self.candidate = gate.head_commit(self.repo)
        self.report.write_text('{"run": 1}')
        self.git("add", ".")
        self.git("commit", "-qm", "report")
        self.head = gate.head_commit(self.repo)

    def git(self, *args):
        return subprocess.check_output(
            ["git", "-C", str(self.repo), "-c", "user.name=Test",
             "-c", "user.email=test@example.invalid", *args],
            text=True, stderr=subprocess.STDOUT,
        )

    def api(self, runs=None, jobs=None):
        runs = runs or {}
        jobs = jobs or {}

        def call(path):
            if "/actions/workflows/ci.yml/runs" in path:
                sha = path.split("head_sha=", 1)[1].split("&", 1)[0]
                chunk = runs.get(sha, [])
                return {"total_count": len(chunk), "workflow_runs": chunk}
            if "/actions/runs/" in path and "/jobs" in path:
                run_id = int(path.split("/actions/runs/", 1)[1].split("/jobs", 1)[0])
                chunk = jobs.get(run_id, [])
                return {"total_count": len(chunk), "jobs": chunk}
            raise AssertionError(path)

        return call

    @isolated_git
    def test_report_only_commit_exposes_its_immediate_parent(self):
        self.assertEqual(self.candidate, gate.report_only_parent(self.repo, self.head))
        (self.repo / "app.kt").write_text("changed")
        self.report.write_text('{"run": 2}')
        self.git("commit", "-am", "mixed")
        mixed = gate.head_commit(self.repo)
        self.assertIsNone(gate.report_only_parent(self.repo, mixed))
        self.assertEqual(mixed, gate.candidate_commit(self.repo, mixed))

    @isolated_git
    def test_merge_commit_never_counts_as_report_only(self):
        tree = self.git("rev-parse", f"{self.head}^{{tree}}").strip()
        merge = subprocess.check_output(
            ["git", "-C", str(self.repo), "-c", "user.name=Test",
             "-c", "user.email=test@example.invalid", "commit-tree", tree,
             "-p", self.candidate, "-p", self.head, "-m", "merge"],
            text=True,
        ).strip()
        self.assertIsNone(gate.report_only_parent(self.repo, merge))

    @isolated_git
    def test_parent_evidence_is_reused_for_a_report_only_commit(self):
        evidence = gate.release_evidence(
            self.repo, self.head, REPO_SLUG,
            api=self.api(runs={self.candidate: [eligible_run(self.candidate)]},
                         jobs={555: full_android_jobs()}),
        )
        self.assertEqual({"source": "parent", "sha": self.candidate, "run_url": RUN_URL}, evidence)
        self.assertEqual(f"parent sha={self.candidate} run={RUN_URL}", gate.format_evidence(evidence))

    @isolated_git
    def test_this_revisions_own_full_run_is_preferred(self):
        evidence = gate.release_evidence(
            self.repo, self.head, REPO_SLUG,
            api=self.api(
                runs={self.head: [eligible_run(self.head, id=777)],
                      self.candidate: [eligible_run(self.candidate)]},
                jobs={777: full_android_jobs()},
            ),
        )
        self.assertEqual({"source": "revision", "sha": self.head, "run_url": RUN_URL}, evidence)

    @isolated_git
    def test_missing_stale_or_incomplete_evidence_requires_a_real_run(self):
        def assert_no_evidence(runs, jobs):
            with self.assertRaises(gate.EvidenceError):
                gate.release_evidence(self.repo, self.head, REPO_SLUG,
                                      api=self.api(runs=runs, jobs=jobs))

        good = [eligible_run(self.candidate)]
        jobs = full_android_jobs()
        # No run at all.
        assert_no_evidence({}, {})
        # The run does not belong to this exact revision.
        assert_no_evidence({self.candidate: [eligible_run(self.head)]}, {555: jobs})
        for field, value in (
            ("status", "in_progress"),
            ("conclusion", "failure"),
            ("conclusion", "cancelled"),
            ("event", "pull_request"),
            ("head_branch", "main"),
            ("path", ".github/workflows/release.yml"),
            ("head_repository", {"full_name": "someone/fork"}),
            ("html_url", ""),
        ):
            with self.subTest(field=field, value=value):
                bad = [eligible_run(self.candidate, **{field: value})]
                assert_no_evidence({self.candidate: bad}, {555: jobs})
        # Every Android job must exist and execute its core step; a release
        # android=false run leaves green jobs whose only step was the skip.
        for removed in ("Accessibility journey (API 35)", "R8 minified APK", "Pure JVM"):
            with self.subTest(missing_job=removed):
                partial = [job for job in jobs if job["name"] != removed]
                assert_no_evidence({self.candidate: good}, {555: partial})
        skipped_job = [dict(job) for job in jobs]
        for job in skipped_job:
            if job["name"] == "Pure JVM":
                job["conclusion"] = "skipped"
                job["steps"] = []
        assert_no_evidence({self.candidate: good}, {555: skipped_job})
        skipped_step = [dict(job) for job in jobs]
        for job in skipped_step:
            if job["name"] == "Pure JVM":
                job["steps"] = [dict(step, conclusion="skipped") for step in job["steps"]]
        assert_no_evidence({self.candidate: good}, {555: skipped_step})
        # The mandatory APK check includes the canary verification step.
        no_canary_check = []
        for job in jobs:
            if job["name"] == "R8 minified APK":
                job = dict(job, steps=[step for step in job["steps"]
                                       if step["name"] != "Verify the canary is a non-debuggable .debug build"])
            no_canary_check.append(job)
        assert_no_evidence({self.candidate: good}, {555: no_canary_check})

    @isolated_git
    def test_changed_code_or_another_file_cannot_reuse_parent_evidence(self):
        (self.repo / "app.kt").write_text("changed")
        self.report.write_text('{"run": 2}')
        self.git("commit", "-am", "report plus code")
        head = gate.head_commit(self.repo)
        with self.assertRaises(gate.EvidenceError):
            gate.release_evidence(
                self.repo, head, REPO_SLUG,
                api=self.api(runs={self.candidate: [eligible_run(self.candidate)]},
                             jobs={555: full_android_jobs()}),
            )

    @isolated_git
    def test_cli_prints_the_evidence_sha_and_run_link(self):
        stdout, stderr = io.StringIO(), io.StringIO()
        with patch.object(gate, "report_only_parent", return_value=self.candidate), \
                patch.object(gate, "_gh_api_json", side_effect=self.api(
                    runs={self.candidate: [eligible_run(self.candidate)]},
                    jobs={555: full_android_jobs()})):
            with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                code = gate.main(["--release-evidence", "--commit", self.head,
                                  "--repo", REPO_SLUG])
        self.assertEqual(0, code, stderr.getvalue())
        self.assertEqual(f"parent sha={self.candidate} run={RUN_URL}", stdout.getvalue().strip())

    @isolated_git
    def test_cli_returns_one_when_no_evidence_exists(self):
        stdout, stderr = io.StringIO(), io.StringIO()
        with patch.object(gate, "report_only_parent", return_value=self.candidate), \
                patch.object(gate, "_gh_api_json", side_effect=self.api()):
            with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                code = gate.main(["--release-evidence", "--commit", self.head,
                                  "--repo", REPO_SLUG])
        self.assertEqual(1, code)
        self.assertIn("NO EVIDENCE", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
