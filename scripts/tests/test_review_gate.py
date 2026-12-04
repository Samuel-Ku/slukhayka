"""Тести scripts/review_gate.py на підставному `gh`.

Стиль той самий, що в test_merge_pr.py: скрипт запускається як процес, а
мережевий `gh` підмінюється змінною REVIEW_GATE_GH. Жоден тест не ходить у
мережу й не читає справжній репозиторій.

Перевіряється рівно те, що робить гейт механічним: PASS лише за свіжою міткою
`review:pass`; відмова (код 1) за відсутньої/старої мітки й неготового PR;
невідомість (код 2) — ніколи не PASS.
"""

import json
import os
import shutil
import stat
import subprocess
import sys
import tempfile
import textwrap
import unittest
from datetime import datetime
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
REVIEW_GATE = REPO_ROOT / "scripts" / "review_gate.py"

FAKE_GH = r"""#!/usr/bin/env python3
import json
import os
import sys

arguments = sys.argv[1:]
if os.environ.get("FAKE_FAIL") and os.environ["FAKE_FAIL"] in " ".join(arguments):
    print("gh: simulated failure", file=sys.stderr)
    sys.exit(1)
if arguments[:2] == ["pr", "view"]:
    print(os.environ.get("FAKE_PR_JSON", "{}"))
    sys.exit(0)
if arguments[:2] == ["repo", "view"]:
    print(os.environ.get("FAKE_REPO_JSON", '{"nameWithOwner": "owner/repo"}'))
    sys.exit(0)
if arguments[:1] == ["api"] and "/commits/" in arguments[1]:
    raw = os.environ.get(
        "FAKE_HEAD_DATE", '{"commit": {"committer": {"date": "2026-10-27T10:00:00Z"}}}'
    )
    if "--jq" in arguments:
        value = json.loads(raw)["commit"]["committer"]["date"]
        print(value)
    else:
        print(raw)
    sys.exit(0)
if arguments[:1] == ["api"] and arguments[1].endswith("/timeline"):
    # The real call is `gh api --paginate --slurp`; without --slurp the pages
    # are concatenated arrays that json.loads cannot read. Fail loudly so a
    # future edit that drops the flag reddens the suite instead of silently
    # passing on one-page fixtures.
    if "--slurp" not in arguments:
        print("fake gh: timeline must be read with --paginate --slurp", file=sys.stderr)
        sys.exit(4)
    if os.environ.get("FAKE_TIMELINE_PAGES"):
        print(os.environ["FAKE_TIMELINE_PAGES"])
    else:
        events = json.loads(os.environ.get("FAKE_TIMELINE_JSON", "[]"))
        print(json.dumps([events]))
    sys.exit(0)
print(f"fake gh: unexpected arguments {arguments}", file=sys.stderr)
sys.exit(2)
"""

HEAD_SHA = "0123456789abcdef0123456789abcdef01234567"


def pr_json(state="OPEN", draft=False, labels=(), head=HEAD_SHA):
    return json.dumps({
        "state": state,
        "isDraft": draft,
        "headRefOid": head,
        "headRefName": "t1492-retro-guardrails",
        "labels": [{"name": name} for name in labels],
    })


def timeline(*events):
    return json.dumps([
        {"event": event, "created_at": created_at, **({"label": {"name": label}} if label else {})}
        for event, label, created_at in events
    ])


class ReviewGateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.mkdtemp(prefix="review-gate-")
        self.gh = Path(self.temp) / "gh"
        self.gh.write_text(FAKE_GH, encoding="utf-8")
        self.gh.chmod(self.gh.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

    def tearDown(self):
        shutil.rmtree(self.temp, ignore_errors=True)

    def run_gate(self, *arguments, **environment):
        env = dict(os.environ)
        env.update({
            "REVIEW_GATE_GH": str(self.gh),
            "REVIEW_GATE_REPO": "owner/repo",
            "FAKE_PR_JSON": pr_json(),
            "FAKE_TIMELINE_JSON": "[]",
        })
        env.update({key: value for key, value in environment.items() if value is not None})
        completed = subprocess.run(
            [sys.executable, str(REVIEW_GATE), *arguments],
            capture_output=True, text=True, env=env, check=False,
        )
        return completed.returncode, completed.stdout, completed.stderr

    def test_receipt_classifies_with_the_same_verdict_and_pins_the_head(self):
        label = "review:pass"
        cases = (
            (pr_json(), "[]", "awaiting-review", 1),
            (pr_json(draft=True), "[]", "draft", 1),
            (pr_json(state="MERGED"), "[]", "closed", 1),
            (pr_json(labels=(label,)), timeline(("labeled", label, "2026-10-27T09:00:00Z")), "stale-verdict", 1),
            (pr_json(labels=(label,)), timeline(("labeled", label, "2026-10-27T11:00:00Z")), "pass", 0),
        )
        for data, events, reason, exit_code in cases:
            with self.subTest(reason=reason):
                path = Path(self.temp) / "review-gate.json"
                code, output, error = self.run_gate(
                    "55", "--expect-head", HEAD_SHA, "--receipt", str(path),
                    FAKE_PR_JSON=data, FAKE_TIMELINE_JSON=events, GITHUB_RUN_ID="1138",
                    GITHUB_RUN_ATTEMPT="2", GITHUB_JOB="review-gate",
                )
                self.assertEqual(code, exit_code, output + error)
                self.assertEqual(output.startswith("PASS"), exit_code == 0)
                receipt = json.loads(path.read_text())
                observed = datetime.fromisoformat(receipt.pop("observed_at"))
                self.assertEqual(observed.utcoffset().total_seconds(), 0)
                self.assertEqual(receipt, {
                    "schema_version": 1, "source": "review-gate", "repository": "owner/repo",
                    "pr": 55, "head_sha": HEAD_SHA, "event_head_sha": HEAD_SHA, "review_gate_reason": reason,
                    "run_id": 1138, "attempt": 2, "job": "review-gate",
                })

    def test_an_outdated_workflow_head_never_gets_a_pass_receipt(self):
        path = Path(self.temp) / "receipt.json"
        label = "review:pass"
        code, output, error = self.run_gate(
            "55", "--expect-head", "a" * 40, "--receipt", str(path),
            FAKE_PR_JSON=pr_json(labels=(label,)),
            FAKE_TIMELINE_JSON=timeline(("labeled", label, "2026-10-27T11:00:00Z")),
        )
        self.assertEqual(code, 2, output + error)
        self.assertIn("відрізняється", error)
        receipt = json.loads(path.read_text())
        self.assertEqual(receipt["review_gate_reason"], "unavailable")
        self.assertIsNone(receipt["head_sha"])
        self.assertEqual(receipt["event_head_sha"], "a" * 40)

    def test_invalid_remote_labels_leave_unavailable_receipt_without_log_text(self):
        path = Path(self.temp) / "receipt.json"
        broken = json.loads(pr_json())
        broken["labels"] = "confidential-error-detail"
        code, output, error = self.run_gate(
            "55", "--receipt", str(path), FAKE_PR_JSON=json.dumps(broken),
        )
        self.assertEqual(code, 2, output + error)
        raw = path.read_text()
        self.assertEqual(json.loads(raw)["review_gate_reason"], "unavailable")
        self.assertNotIn("confidential-error-detail", raw)

    def test_workflow_uses_legacy_base_or_exact_receipt_without_invoking_pr_copy(self):
        workflow = (REPO_ROOT / ".github" / "workflows" / "review-gate.yml").read_text()
        command = textwrap.dedent(
            workflow.split("        run: |\n", 1)[1].split("\n      - name:", 1)[0]
        )
        self.assertIn("review-gate-receipt-", workflow)
        root = Path(self.temp)
        base = root / "base" / "scripts" / "review_gate.py"
        branch = root / "pr" / "scripts" / "review_gate.py"
        for path in (base, branch):
            path.parent.mkdir(parents=True)
        branch.write_text("raise SystemExit('must use the base checkout')\n")
        base.write_text(
            "import sys\n"
            "if sys.argv[1:] not in (['--help'], ['55']): raise SystemExit(17)\n"
            "print('legacy help' if '--help' in sys.argv else 'legacy verdict')\n"
        )
        receipt = root / "review-gate.json"
        env = {
            **os.environ, "PR_NUMBER": "55", "PR_HEAD": HEAD_SHA, "RECEIPT_PATH": str(receipt),
            "REVIEW_GATE_GH": str(self.gh), "GITHUB_REPOSITORY": "owner/repo", "FAKE_PR_JSON": pr_json(),
        }
        legacy = subprocess.run(["bash", "-c", command], cwd=root, env=env, capture_output=True, text=True)
        self.assertEqual(legacy.returncode, 0, legacy.stdout + legacy.stderr)
        self.assertEqual(legacy.stdout.strip(), "legacy verdict")
        self.assertFalse(receipt.exists())

        shutil.copyfile(REVIEW_GATE, base)
        current = subprocess.run(["bash", "-c", command], cwd=root, env=env, capture_output=True, text=True)
        self.assertEqual(current.returncode, 1, current.stdout + current.stderr)
        data = json.loads(receipt.read_text())
        self.assertEqual((data["pr"], data["head_sha"], data["review_gate_reason"]),
                         (55, HEAD_SHA, "awaiting-review"))

    def test_a_fresh_label_passes(self):
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_JSON=timeline(
                ("labeled", "review:pass", "2026-10-27T11:00:00Z"),
            ),
        )
        self.assertEqual(0, code, out)
        self.assertIn("PASS", out)

    def test_the_latest_label_event_wins(self):
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_JSON=timeline(
                ("labeled", "review:pass", "2026-10-27T09:00:00Z"),
                ("labeled", "review:pass", "2026-10-27T12:00:00Z"),
            ),
        )
        self.assertEqual(0, code, out)

    def test_a_missing_label_refuses(self):
        code, out, _ = self.run_gate("1492", FAKE_PR_JSON=pr_json(labels=[]))
        self.assertEqual(1, code, out)
        self.assertIn("FAIL", out)
        self.assertIn("review:pass", out)

    def test_a_label_that_predates_a_force_push_refuses(self):
        # The fake emits the same shape as the API; keep the after_commit key
        # on the event so the fixture stays honest.
        timeline_json = json.dumps([
            {"event": "labeled", "created_at": "2026-10-27T11:00:00Z",
             "label": {"name": "review:pass"}},
            {"event": "head_ref_force_pushed", "created_at": "2026-10-27T11:20:00Z",
             "after_commit": "fedcba9876543210fedcba9876543210fedcba98"},
        ])
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_JSON=timeline_json,
        )
        self.assertEqual(1, code, out)
        self.assertIn("перезаписали", out)

    def test_a_force_push_before_the_label_passes(self):
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_JSON=json.dumps([
                {"event": "head_ref_force_pushed", "created_at": "2026-10-27T09:00:00Z",
                 "after_commit": "fedcba9876543210fedcba9876543210fedcba98"},
                {"event": "labeled", "created_at": "2026-10-27T11:00:00Z",
                 "label": {"name": "review:pass"}},
            ]),
        )
        self.assertEqual(0, code, out)

    def test_a_label_on_a_later_timeline_page_is_found(self):
        """A long timeline is paginated; the verdict may live on page two."""
        pages = json.dumps([
            [{"event": "commented", "created_at": "2026-10-27T09:00:00Z"}],
            [{"event": "labeled", "created_at": "2026-10-27T11:00:00Z",
              "label": {"name": "review:pass"}}],
        ])
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_PAGES=pages,
        )
        self.assertEqual(0, code, out)

    def test_events_without_created_at_are_ignored(self):
        """A real timeline has `committed` events with no `created_at` at all.

        GitHub's PR timeline (verified on #1490 and #1499) includes `committed`
        events whose payload has no `created_at` — only the commit's own dates.
        Parsing a timestamp for EVERY event made a healthy PR fail with «порожній
        час»; the check must read only the two kinds of events it cares about.
        """
        timeline_json = json.dumps([
            {"event": "committed", "sha": "deadbeefdeadbeefdeadbeefdeadbeefdeadbeef"},
            {"event": "committed", "sha": "feedfacefeedfacefeedfacefeedfacefeedface"},
            {"event": "labeled", "created_at": "2026-10-27T11:00:00Z",
             "label": {"name": "review:pass"}},
        ])
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_JSON=timeline_json,
        )
        self.assertEqual(0, code, out)
        self.assertIn("PASS", out)

    def test_a_verdict_event_without_created_at_is_unknown(self):
        timeline_json = json.dumps([
            {"event": "labeled", "label": {"name": "review:pass"}},
        ])
        code, out, err = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_JSON=timeline_json,
        )
        self.assertEqual(2, code, out + err)
        self.assertNotIn("PASS", out + err)

    def test_a_label_older_than_head_refuses(self):
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_JSON=timeline(
                ("labeled", "review:pass", "2026-10-27T09:00:00Z"),
            ),
            FAKE_HEAD_DATE='{"commit": {"committer": {"date": "2026-10-27T10:00:00Z"}}}',
        )
        self.assertEqual(1, code, out)
        self.assertIn("старіший", out)

    def test_a_draft_cannot_pass(self):
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(draft=True, labels=["review:pass"]),
            FAKE_TIMELINE_JSON=timeline(("labeled", "review:pass", "2026-10-27T11:00:00Z")),
        )
        self.assertEqual(1, code, out)
        self.assertIn("чернетка", out)

    def test_a_closed_pr_cannot_pass(self):
        code, out, _ = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(state="MERGED", labels=["review:pass"]),
        )
        self.assertEqual(1, code, out)
        self.assertIn("не відкритий", out)

    def test_missing_draft_state_is_unknown(self):
        payload = json.loads(pr_json(labels=["review:pass"]))
        del payload["isDraft"]
        code, out, err = self.run_gate(
            "1492",
            FAKE_PR_JSON=json.dumps(payload),
            FAKE_TIMELINE_JSON=timeline(("labeled", "review:pass", "2026-10-27T11:00:00Z")),
        )
        self.assertEqual(2, code, out + err)
        self.assertIn("невідомий стан чернетки", err)

    def test_a_failing_gh_is_unknown_not_a_pass(self):
        code, out, err = self.run_gate("1492", FAKE_FAIL="pr view")
        self.assertEqual(2, code, out + err)
        self.assertNotIn("PASS", out + err)

    def test_a_label_without_an_event_is_unknown(self):
        code, out, err = self.run_gate(
            "1492",
            FAKE_PR_JSON=pr_json(labels=["review:pass"]),
            FAKE_TIMELINE_JSON="[]",
        )
        self.assertEqual(2, code, out + err)

    def test_a_non_numeric_pr_is_a_usage_error(self):
        code, out, err = self.run_gate("not-a-number")
        self.assertEqual(2, code, out + err)

    def test_help_exits_zero(self):
        code, out, _ = self.run_gate("--help")
        self.assertEqual(0, code, out)
        self.assertIn("usage", out)
        self.assertIn("review:pass", out)


if __name__ == "__main__":
    unittest.main()
