import os
from pathlib import Path
import subprocess
import tempfile
import unittest


WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/ci.yml"
RELEASE = ".github/workflows/release-approved-candidate.yml"

# Scripts that execute the Android CI matrix itself. A change to any of them
# has to wake the Android jobs even though the broad scripts/ rule excludes it.
ANDROID_MATRIX_SCRIPTS = (
    "scripts/test_partitions.py",
    "scripts/verify_partition_coverage.py",
    "scripts/wait-for-android-package-service.sh",
)


class CIPathScopeTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        self.git("init", "-q")
        self.write("app/AndroidManifest.xml", "manifest")
        self.base = self.commit()

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, env=self.env, text=True).strip()

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)

    def commit(self):
        self.git("add", "-A")
        self.git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "-qm", "test")
        return self.git("rev-parse", "HEAD")

    def classify(self, head, event="pull_request", before=None, ref="refs/heads/main",
                 env_extra=None):
        workflow = WORKFLOW.read_text()
        section = workflow.split("\n  classify:\n", 1)[1].split("\n  lint:\n", 1)[0]
        script = "\n".join(line[10:] for line in section.split("        run: |\n", 1)[1].splitlines())
        # PR fields and push fields are all substituted; the event name decides
        # which branch the extracted bash actually reads.
        replacements = {"github.event_name": event,
                        "github.event.pull_request.base.sha": self.base,
                        "github.event.pull_request.head.sha": head,
                        "github.event.before": self.base if before is None else before,
                        "github.sha": head}
        for key, value in replacements.items():
            script = script.replace("${{ " + key + " }}", value)
        output = self.root / ".git" / "classification"
        summary = self.root / ".git" / "classification-summary"
        env = {**self.env,
               "GITHUB_OUTPUT": str(output),
               "GITHUB_STEP_SUMMARY": str(summary),
               "GITHUB_REF": ref,
               "GITHUB_REPOSITORY": "Samuel-Ku/slukhayka",
               "GITHUB_SERVER_URL": "https://github.com",
               "GITHUB_RUN_ID": "999",
               **(env_extra or {})}
        subprocess.run(["bash", "-c", script], cwd=self.root, env=env, check=True)
        self.summary = summary.read_text() if summary.exists() else ""
        return dict(line.split("=", 1) for line in output.read_text().splitlines())

    def report_release_commit(self, extra=None):
        self.write("scripts/full_functional_gate.py",
                   "import os, sys\n"
                   "args = os.environ.get('GATE_ARGS')\n"
                   "if args:\n"
                   "    open(args, 'w').write(' '.join(sys.argv[1:]))\n"
                   "evidence = os.environ.get('GATE_EVIDENCE')\n"
                   "if evidence:\n"
                   "    print(evidence)\n"
                   "    sys.exit(0)\n"
                   "print('NO EVIDENCE: fake failure', file=sys.stderr)\n"
                   "sys.exit(1)\n")
        self.write("docs/releases/full-functional-gate.json", '{"version": 0}')
        parent = self.commit()
        self.write("docs/releases/full-functional-gate.json", '{"version": 1}')
        if extra:
            self.write(extra, "changed too")
        head = self.commit()
        return parent, head

    def test_only_the_approved_candidate_workflow_skips_android(self):
        self.write(RELEASE, "release")
        self.assertEqual({"android": "false", "web": "false"}, self.classify(self.commit()))
        self.write(".github/workflows/review-gate.yml", "review")
        self.assertEqual("true", self.classify(self.commit())["android"])

    def test_renaming_an_android_file_to_an_excluded_path_preserves_android_checks(self):
        (self.root / ".github/workflows").mkdir(parents=True)
        (self.root / "app/AndroidManifest.xml").rename(self.root / RELEASE)
        self.assertEqual("true", self.classify(self.commit())["android"])

    def test_web_frontend_keeps_web_checks_and_skips_android(self):
        self.write("web/src/App.tsx", "ui")
        self.write("docs/change.md", "notes")
        self.assertEqual({"android": "false", "web": "true"}, self.classify(self.commit()))
        self.write("app/build.gradle.kts", "android")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))

    def test_worker_fixtures_are_inputs_to_android_tests(self):
        self.write("web/src/worker/fixtures/soundbooks-categories.html", "genres")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))

    def test_e5_asset_inputs_trigger_android_verification(self):
        for suffix in ("sh", "sha256"):
            self.write("scripts/e5-assets." + suffix, "changed")
            self.assertEqual({"android": "true", "web": "false"}, self.classify(self.commit()))
            self.base = self.git("rev-parse", "HEAD")

    def test_android_matrix_scripts_trigger_android_on_pr_and_push(self):
        for path in ANDROID_MATRIX_SCRIPTS:
            with self.subTest(path=path):
                self.write(path, "matrix input")
                head = self.commit()
                for event in ("pull_request", "push"):
                    with self.subTest(event=event):
                        self.assertEqual(
                            {"android": "true", "web": "false"},
                            self.classify(head, event=event),
                        )
                self.base = head

    def test_deleting_an_android_matrix_script_keeps_android_on_pr_and_push(self):
        for path in ANDROID_MATRIX_SCRIPTS:
            self.write(path, "matrix input")
        self.base = self.commit()
        for path in ANDROID_MATRIX_SCRIPTS:
            with self.subTest(path=path):
                (self.root / path).unlink()
                head = self.commit()
                for event in ("pull_request", "push"):
                    with self.subTest(event=event):
                        self.assertEqual(
                            {"android": "true", "web": "false"},
                            self.classify(head, event=event),
                        )
                self.base = head

    def test_renaming_an_android_matrix_script_to_docs_keeps_android(self):
        (self.root / "docs").mkdir(parents=True)
        for path in ANDROID_MATRIX_SCRIPTS:
            self.write(path, "matrix input")
        self.base = self.commit()
        for index, path in enumerate(ANDROID_MATRIX_SCRIPTS):
            with self.subTest(path=path):
                # --no-renames splits this into the old script path (deleted)
                # and the new docs path (added); only the old one forces Android.
                destination = f"docs/moved-matrix-{index}.md"
                (self.root / path).rename(self.root / destination)
                head = self.commit()
                for event in ("pull_request", "push"):
                    with self.subTest(event=event):
                        self.assertEqual(
                            {"android": "true", "web": "false"},
                            self.classify(head, event=event),
                        )
                self.base = head

    def test_android_script_with_a_web_change_runs_both_suites(self):
        self.write("scripts/test_partitions.py", "matrix input")
        self.write("web/src/main.ts", "console.log(1)")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))

    def test_root_readme_only_change_skips_both_suites(self):
        self.write("README.md", "# Слухайка")
        self.assertEqual({"android": "false", "web": "false"}, self.classify(self.commit()))

    def test_docs_only_non_markdown_change_skips_both_suites(self):
        # A non-.md file pins the docs/ prefix rule itself, not the markdown one.
        self.write("docs/guide.txt", "guide")
        self.assertEqual({"android": "false", "web": "false"}, self.classify(self.commit()))

    def test_move_from_android_to_web_still_checks_both(self):
        (self.root / "web").mkdir()
        (self.root / "app/AndroidManifest.xml").rename(self.root / "web/index.html")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))

    def test_empty_diff_fails_open_to_both_suites(self):
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.base))
        # The push branch resolves base/head from before/sha; equal SHAs are empty.
        self.assertEqual({"android": "true", "web": "true"},
                         self.classify(self.base, event="push"))

    def test_unicode_frontend_path_runs_web(self):
        self.write("web/src/книга.ts", "book")
        self.assertEqual({"android": "false", "web": "true"}, self.classify(self.commit()))

    def test_quoted_path_keeps_both_checks(self):
        self.write("web/src/tab\tname.ts", "book")
        self.assertEqual({"android": "true", "web": "true"}, self.classify(self.commit()))

    def test_report_only_release_push_reuses_verified_parent_evidence(self):
        parent, head = self.report_release_commit()
        args = self.root / ".git" / "gate-args"
        evidence = f"parent sha={parent} run=https://github.com/Samuel-Ku/slukhayka/actions/runs/555"
        result = self.classify(
            head, event="push", before=parent, ref="refs/heads/release/v1.9",
            env_extra={"GATE_ARGS": str(args), "GATE_EVIDENCE": evidence},
        )
        self.assertEqual({"android": "false", "web": "false", "evidence": evidence}, result)
        self.assertEqual(
            f"--release-evidence --commit {head} --repo Samuel-Ku/slukhayka",
            args.read_text(),
        )
        self.assertIn(parent, self.summary)
        self.assertIn("actions/runs/555", self.summary)

    def test_report_only_release_push_without_evidence_runs_real_checks(self):
        parent, head = self.report_release_commit()
        result = self.classify(head, event="push", before=parent, ref="refs/heads/release/v1.9")
        self.assertEqual(
            {"android": "true", "web": "false",
             "evidence": f"revision sha={head} run=https://github.com/Samuel-Ku/slukhayka/actions/runs/999"},
            result,
        )
        self.assertIn(head, self.summary)
        self.assertIn("actions/runs/999", self.summary)

    def test_report_push_with_another_file_runs_real_checks(self):
        self.write("scripts/full_functional_gate.py", "raise SystemExit(0)\n")
        for index, extra in enumerate(("docs/notes.md", "app/AndroidManifest.xml")):
            with self.subTest(extra=extra):
                self.write("docs/releases/full-functional-gate.json", f'{{"base": {index}}}')
                self.write("app/AndroidManifest.xml", f"manifest {index}")
                parent = self.commit()
                self.write("docs/releases/full-functional-gate.json", f'{{"report": {index}}}')
                self.write(extra, f"changed {index}")
                head = self.commit()
                result = self.classify(head, event="push", before=parent,
                                       ref="refs/heads/release/v1.9",
                                       env_extra={"GATE_EVIDENCE": "should not be used"})
                self.assertEqual("true", result["android"])
                self.assertIn(f"revision sha={head}", result["evidence"])

    def test_report_only_main_push_is_not_release_evidence(self):
        parent, head = self.report_release_commit()
        result = self.classify(head, event="push", before=parent, ref="refs/heads/main")
        self.assertEqual({"android": "false", "web": "false"}, result)

    def test_manual_dispatch_runs_real_checks_for_a_report_commit(self):
        _parent, head = self.report_release_commit()
        args = self.root / ".git" / "gate-args"
        result = self.classify(
            head, event="workflow_dispatch", before="", ref="refs/heads/release/v1.9",
            env_extra={"GATE_ARGS": str(args), "GATE_EVIDENCE": "should not be used"},
        )
        self.assertEqual({"android": "true", "web": "true"}, result)
        self.assertFalse(args.exists())
