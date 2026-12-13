"""Авто-злиття PR (#2005) тримається на відборі й на тому, що гейт — один.

Що тут піниться:

* `SelectTest` — попередній відбір суворіший за гейт рівно там, де це
  безпечно: draft, чужа база, відсутня мітка вердикту, червоний чек,
  чек, що ще біжить, скасований чек, порожній (невідомий) список чеків,
  конфлікт, `BLOCKED`, `UNKNOWN` mergeable — усе це не кандидат;
* останній прогін за назвою чека вирішує сам (#1492): старий fail,
  перекритий свіжим зеленим перезапуском, кандидата не ховає, а новий
  прогін із нульовою датою завершення («ще біжить») не губиться за
  старим зеленим;
* найстарший за `createdAt` першим, і за прогін — рівно один кандидат:
  після squash-злиття `main` рухається, тож другий кандидат того самого
  прогону зливався б за доказами, зібраними до першого злиття;
* `EndToEndTest` — справжній CLI проти підставного гейта: типово сухий
  прогін (`--dry-run` гейту), `--apply` без `--dry-run`, відмова гейта
  (код 1) зупиняє прогін на цьому кандидатів і не є падінням, код 2
  гейта і непрочитаний список PR — падіння прогону, мітка вердикту
  доходить до гейта тією самою змінною `MERGE_PR_LABEL`, якою гейт її
  читає.

Мережі в тестах немає: список PR — `--fixture`, гейт — записаний
скрипт поруч із тестом.
"""

import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "pr-auto-merge.py"
sys.path.insert(0, str(REPO_ROOT / "scripts"))
spec = importlib.util.spec_from_file_location("pr_auto_merge", SCRIPT)
auto_merge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(auto_merge)

GREEN_ROLLUP = [
    {"name": "CI", "conclusion": "SUCCESS", "status": "COMPLETED",
     "completedAt": "2026-01-02T00:00:00Z", "startedAt": "2026-01-02T00:00:00Z"},
]


def pull(number, **changes):
    record = {
        "number": number,
        "title": f"PR {number}",
        "createdAt": "2026-01-01T00:00:00Z",
        "isDraft": False,
        "baseRefName": "main",
        "headRefOid": f"{number:040d}",
        "labels": [{"name": "review:pass"}],
        "statusCheckRollup": list(GREEN_ROLLUP),
        "mergeable": "MERGEABLE",
        "mergeStateStatus": "CLEAN",
    }
    record.update(changes)
    return record


class SelectTest(unittest.TestCase):
    def reason(self, record):
        return auto_merge.skip_reason(record, "review:pass")

    def test_a_clean_pull_is_a_candidate(self):
        self.assertIsNone(self.reason(pull(1)))

    def test_a_draft_is_skipped(self):
        self.assertIn("чернетка", self.reason(pull(1, isDraft=True)))

    def test_a_pull_into_anything_but_main_is_skipped(self):
        # Стекований PR автоматизація не зливає: його база — проміжна гілка,
        # і злиття в main змінило б сенс стеку.
        self.assertIn("base=t1234-stack", self.reason(pull(1, baseRefName="t1234-stack")))

    def test_missing_verdict_label_is_skipped(self):
        self.assertIn("немає мітки", self.reason(pull(1, labels=[])))
        self.assertIn("немає мітки", self.reason(pull(1, labels=[{"name": "enhancement"}])))

    def test_no_checks_reported_is_unknown_not_green(self):
        # Порожній список чеків — GitHub не віддав доказів; «все зелене»
        # із нього не робимо (той самий принцип, що в pr-snapshot).
        self.assertIn("невідомість", self.reason(pull(1, statusCheckRollup=[])))
        self.assertIn("невідомість", self.reason(pull(1, statusCheckRollup=None)))

    def test_a_red_check_is_skipped(self):
        rollup = GREEN_ROLLUP + [
            {"name": "Lint", "conclusion": "FAILURE", "status": "COMPLETED",
             "completedAt": "2026-01-02T00:00:00Z"}]
        self.assertIn("Lint", self.reason(pull(1, statusCheckRollup=rollup)))

    def test_a_cancelled_check_is_skipped(self):
        rollup = [{"name": "CI", "conclusion": "CANCELLED", "status": "COMPLETED",
                   "completedAt": "2026-01-02T00:00:00Z"}]
        self.assertIn("скасовано", self.reason(pull(1, statusCheckRollup=rollup)))

    def test_a_completed_check_without_a_conclusion_is_skipped(self):
        rollup = [{"name": "CI", "conclusion": None, "status": "COMPLETED",
                   "completedAt": "2026-01-02T00:00:00Z"}]
        self.assertIn("без висновку", self.reason(pull(1, statusCheckRollup=rollup)))

    def test_a_stale_failure_hidden_by_a_fresh_rerun_does_not_block(self):
        # #1492: впалий прогін лишається у зведенні й після перезапуску в
        # зелене; блокувати назавжди кандидата, якого гейт сам просить
        # перезапустити, не можна.
        rollup = [
            {"name": "CI", "conclusion": "FAILURE", "status": "COMPLETED",
             "completedAt": "2026-01-01T00:00:00Z"},
            {"name": "CI", "conclusion": "SUCCESS", "status": "COMPLETED",
             "completedAt": "2026-01-02T00:00:00Z"},
        ]
        self.assertIsNone(self.reason(pull(1, statusCheckRollup=rollup)))

    def test_an_in_progress_rerun_is_not_hidden_by_an_older_success(self):
        # Незавершений прогін приходить із нульовою датою завершення; як
        # справжній час вона програла б старому зеленому, і кандидат пройшов
        # би відбір, поки CI ще біжить.
        rollup = [
            {"name": "CI", "conclusion": "SUCCESS", "status": "COMPLETED",
             "completedAt": "2026-01-01T00:00:00Z"},
            {"name": "CI", "conclusion": None, "status": "IN_PROGRESS",
             "completedAt": "0001-01-01T00:00:00Z", "startedAt": "2026-01-02T00:00:00Z"},
        ]
        self.assertIn("ще біжить", self.reason(pull(1, statusCheckRollup=rollup)))

    def test_status_contexts_are_classified(self):
        green = [{"__typename": "StatusContext", "context": "ci", "state": "SUCCESS",
                  "createdAt": "2026-01-02T00:00:00Z"}]
        pending = [{"__typename": "StatusContext", "context": "ci", "state": "PENDING",
                    "createdAt": "2026-01-02T00:00:00Z"}]
        red = [{"__typename": "StatusContext", "context": "ci", "state": "FAILURE",
                "createdAt": "2026-01-02T00:00:00Z"}]
        self.assertIsNone(self.reason(pull(1, statusCheckRollup=green)))
        self.assertIn("ще не завершено", self.reason(pull(1, statusCheckRollup=pending)))
        self.assertIn("FAILURE", self.reason(pull(1, statusCheckRollup=red)))

    def test_conflicting_blocked_and_unknown_are_skipped(self):
        self.assertIn("конфліктує", self.reason(pull(1, mergeable="CONFLICTING")))
        self.assertIn("конфліктує", self.reason(pull(1, mergeStateStatus="DIRTY")))
        self.assertIn("BLOCKED", self.reason(pull(1, mergeStateStatus="BLOCKED")))
        self.assertIn("ще рахує", self.reason(pull(1, mergeable="UNKNOWN")))

    def test_oldest_candidate_comes_first_and_only_one_is_chosen(self):
        pulls = [
            pull(2003, createdAt="2026-01-03T00:00:00Z"),
            pull(2007, createdAt="2026-01-01T00:00:00Z"),
            pull(2005, createdAt="2026-01-02T00:00:00Z"),
        ]
        chosen, waiting, skipped = auto_merge.select(pulls, "review:pass")
        self.assertEqual([2007], [item["number"] for item in chosen])
        self.assertEqual([2005, 2003], [item["number"] for item in waiting])
        self.assertEqual([], skipped)

    def test_a_missing_creation_time_sorts_last_not_first(self):
        pulls = [pull(2009, createdAt=None), pull(2011, createdAt="2026-01-01T00:00:00Z")]
        chosen, _waiting, _skipped = auto_merge.select(pulls, "review:pass")
        self.assertEqual(2011, chosen[0]["number"])

    def test_skipped_pulls_carry_their_reason(self):
        chosen, _waiting, skipped = auto_merge.select(
            [pull(1, isDraft=True), pull(2)], "review:pass")
        self.assertEqual([2], [item["number"] for item in chosen])
        self.assertEqual([(1, "чернетка (draft)")],
                         [(item["number"], why) for item, why in skipped])


FAKE_GATE = """#!/bin/sh
# pr-auto-merge fake gate — записує виклик поруч із собою і виходить кодом із файлу.
here=$(dirname "$0")
printf 'args=%s label=%s\\n' "$*" "$MERGE_PR_LABEL" >> "$here/called.txt"
echo "OK fake gate: $*"
echo "FAIL fake gate detail" >&2
exit "$(cat "$here/exit.code" 2>/dev/null || echo 0)"
"""


class EndToEndTest(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.TemporaryDirectory()
        self.directory = Path(self.work.name)
        self.gate = self.directory / "fake-merge-pr.sh"
        self.gate.write_text(FAKE_GATE, encoding="utf-8")
        self.gate.chmod(0o755)
        self.fixture = self.directory / "pulls.json"
        self.called = self.directory / "called.txt"
        self.gate_exit = self.directory / "exit.code"

    def tearDown(self):
        self.work.cleanup()

    def write_pulls(self, pulls):
        self.fixture.write_text(json.dumps({"pulls": pulls}), encoding="utf-8")

    def run_cli(self, *extra):
        env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        return subprocess.run(
            ["python3", str(SCRIPT), "--fixture", str(self.fixture),
             "--merge-script", str(self.gate), *extra],
            capture_output=True, text=True, cwd=REPO_ROOT, env=env, timeout=60,
        )

    def gate_calls(self):
        if not self.called.exists():
            return []
        return self.called.read_text(encoding="utf-8").splitlines()

    def test_without_candidates_the_gate_is_not_called(self):
        self.write_pulls([pull(1, labels=[]), pull(2, isDraft=True)])
        completed = self.run_cli()
        self.assertEqual(0, completed.returncode, completed.stdout + completed.stderr)
        self.assertIn("ГОТОВИХ НЕМАЄ", completed.stdout)
        self.assertEqual([], self.gate_calls())

    def test_the_default_run_is_a_dry_run_of_the_gate(self):
        self.write_pulls([pull(2001)])
        completed = self.run_cli()
        self.assertEqual(0, completed.returncode, completed.stdout + completed.stderr)
        self.assertIn("DRY-RUN #2001", completed.stdout)
        # Голий запуск нічого не зливає: гейт бачить --dry-run, а мітку —
        # тією змінною, якою гейт її читає.
        self.assertEqual(["args=2001 --dry-run label=review:pass"], self.gate_calls())

    def test_apply_merges_without_the_dry_run_flag(self):
        self.write_pulls([pull(2001)])
        completed = self.run_cli("--apply")
        self.assertEqual(0, completed.returncode, completed.stdout + completed.stderr)
        self.assertIn("ЗЛИТО #2001", completed.stdout)
        self.assertEqual(["args=2001 label=review:pass"], self.gate_calls())

    def test_the_oldest_by_creation_time_is_the_one_called(self):
        self.write_pulls([
            pull(2003, createdAt="2026-01-03T00:00:00Z"),
            pull(2007, createdAt="2026-01-01T00:00:00Z"),
        ])
        completed = self.run_cli("--apply")
        self.assertEqual(0, completed.returncode, completed.stdout + completed.stderr)
        self.assertEqual(["args=2007 label=review:pass"], self.gate_calls())
        self.assertIn("#2003", completed.stdout)

    def test_a_gate_refusal_stops_the_run_without_failing_it(self):
        # Відмова гейта (код 1) — очікуваний результат запланованого
        # прогону: наступного кандидата цей прогін не бере, бо після
        # злиття main рухається й кандидатів переоцінює свіжий прогін.
        self.write_pulls([
            pull(2001, createdAt="2026-01-01T00:00:00Z"),
            pull(2002, createdAt="2026-01-02T00:00:00Z"),
        ])
        self.gate_exit.write_text("1", encoding="utf-8")
        completed = self.run_cli("--apply")
        self.assertEqual(0, completed.returncode, completed.stdout + completed.stderr)
        self.assertIn("ВІДМОВА ГЕЙТА #2001", completed.stdout)
        self.assertEqual(["args=2001 label=review:pass"], self.gate_calls())

    def test_a_gate_infrastructure_failure_fails_the_run(self):
        self.write_pulls([pull(2001)])
        self.gate_exit.write_text("2", encoding="utf-8")
        completed = self.run_cli("--apply")
        self.assertEqual(2, completed.returncode)
        self.assertIn("код 2", completed.stdout)

    def test_a_missing_gate_script_fails_the_run(self):
        self.write_pulls([pull(2001)])
        env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        completed = subprocess.run(
            ["python3", str(SCRIPT), "--fixture", str(self.fixture),
             "--merge-script", str(self.directory / "no-such-gate.sh"), "--apply"],
            capture_output=True, text=True, cwd=REPO_ROOT, env=env, timeout=60,
        )
        self.assertEqual(2, completed.returncode)
        self.assertIn("гейт не запустився", completed.stdout)

    def test_an_unreadable_pull_list_fails_the_run_before_the_gate(self):
        completed = subprocess.run(
            ["python3", str(SCRIPT), "--fixture", str(self.directory / "absent.json"),
             "--merge-script", str(self.gate), "--apply"],
            capture_output=True, text=True, cwd=REPO_ROOT, timeout=60,
        )
        self.assertEqual(2, completed.returncode)
        self.assertIn("не вдалося прочитати відкриті PR", completed.stdout)
        self.assertEqual([], self.gate_calls())

    def test_apply_and_dry_run_together_are_rejected(self):
        self.write_pulls([pull(2001)])
        completed = self.run_cli("--apply", "--dry-run")
        self.assertEqual(2, completed.returncode)
        self.assertEqual([], self.gate_calls())

    def test_the_label_reaches_the_gate_through_merge_pr_label(self):
        self.write_pulls([pull(2001, labels=[{"name": "custom:pass"}])])
        completed = self.run_cli("--apply", "--label", "custom:pass")
        self.assertEqual(0, completed.returncode, completed.stdout + completed.stderr)
        self.assertEqual(["args=2001 label=custom:pass"], self.gate_calls())


if __name__ == "__main__":
    unittest.main()
