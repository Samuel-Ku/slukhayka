"""Запис діагнозу #1461 — доказ, а доказ має форму (#1461, slk-20261129-c89eff).

Діагностична задача не має продуктової поведінки, яку можна зламати тестом,
тож тест пінить САМЕ ДОКАЗ (критичні критерії AC-3 і AC-4): запис
`docs/audits/…-1461…json` мусить назвати реальний CI-прогін, що залипнув, із
цитатами з логу, мусить мати вердикт і мусить не губити тривалості жодного
прогону — ні свіжого, ні взятого з попереднього аудиту. Очікування взяті зі
spec і з протоколу (межа 40 хв), а не перелічені з коду, який їх виробляє.

Число свіжих прогонів тест НЕ фіксує: AC-1 вимагає трьох, але скільки їх
устигло у вікні стадії — це факт даних, і його судить огляд проти AC-1, а не
тест, який інакше просто забороняв би публікувати частковий, але чесний запис.
Тест ловить інше: запис, з якого половину доказів загублено.

Чого тест НЕ доводить: що прогони справді відбулися. Це доводять сирі логи під
`$SDL_ROOT/tasks/slk-20261129-c89eff/` і артефакти CI, названі в записі.
"""

import json
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
RECORD = REPO_ROOT / "docs" / "audits" / "2026-11-29-1461-room-robolectric-leg-rerun.json"
DOC = REPO_ROOT / "docs" / "audits" / "2026-11-29-1461-room-robolectric-leg-rerun.md"

STUCK_AFTER_S = 40 * 60  # протокол spec: 40+ хвилин без поступу — залипання


class DiagnosisRecordTest(unittest.TestCase):
    def test_the_record_exists(self):
        self.assertTrue(
            RECORD.exists(),
            f"немає запису діагнозу {RECORD}; без нього діагноз не має доказів",
        )

    def test_every_recorded_run_has_a_duration_and_runs_are_consecutive(self):
        record = json.loads(RECORD.read_text(encoding="utf-8"))
        runs = record["runs"]
        self.assertTrue(runs, "AC-1: запис мусить назвати хоч один свіжий прогін")
        for index, run in enumerate(runs, start=1):
            self.assertEqual(run["index"], index, "AC-1: прогони йдуть за порядком")
            self.assertGreater(run["duration_s"], 0, "AC-1: кожен прогін має тривалість")
            self.assertIsInstance(run["exit_code"], int)
            self.assertTrue(run["started_utc"] and run["finished_utc"])
        for previous, following in zip(runs, runs[1:]):
            self.assertLessEqual(
                previous["finished_utc"], following["started_utc"],
                "AC-1: свіжі прогони послідовні, а не паралельні",
            )

    def test_the_earlier_audit_runs_are_carried_with_their_durations(self):
        record = json.loads(RECORD.read_text(encoding="utf-8"))
        prior = record["prior_runs"]
        self.assertGreaterEqual(len(prior), 3, "AC-1: попередній аудит мав три прогони")
        for run in prior:
            self.assertGreater(run["duration_s"], 0, "AC-1: і в них тривалість не губиться")
            self.assertTrue(run["tree_sha"], "AC-1: чуже дерево мусить бути назване")

    def test_every_stuck_run_has_its_captured_diagnostics(self):
        record = json.loads(RECORD.read_text(encoding="utf-8"))
        runs = record["runs"] + record["prior_runs"]
        stuck = [run for run in runs if run["duration_s"] >= STUCK_AFTER_S]
        self.assertEqual(
            [run["index"] for run in stuck],
            record["stuck_runs"],
            "AC-2: залиплими названі саме ті прогони, що перетнули межу протоколу",
        )
        for run in stuck:
            self.assertTrue(run["diagnostics"], f"AC-2: прогін {run['index']} без діагностики")
            for dump in run["diagnostics"]:
                self.assertTrue(Path(dump["path"]).name, "AC-2: дамп мусить мати ім'я")
                self.assertIn(
                    dump["kind"], ("jstack", "top_h", "executing_test"),
                    "AC-2: лише названі види пасивної діагностики",
                )

    def test_the_record_cites_a_real_ci_run_that_hung(self):
        record = json.loads(RECORD.read_text(encoding="utf-8"))
        hung = record["ci"]["hung_run"]
        self.assertIsInstance(hung["run_id"], int, "AC-4: id прогону числом")
        self.assertIsInstance(hung["job_id"], int, "AC-4: id джоби числом")
        self.assertIn("cancel", hung["job_conclusion"], "AC-4: джоба скасована, а не зелена")
        lines = [evidence["line"] for evidence in hung["log_evidence"]]
        self.assertTrue(lines, "AC-4: цитата з логу обов'язкова")
        for line in lines:
            self.assertTrue(line.strip(), "AC-4: порожня цитата не доказ")

    def test_the_verdict_states_fault_or_honest_non_reproduction(self):
        record = json.loads(RECORD.read_text(encoding="utf-8"))
        verdict = record["verdict"]
        self.assertIn(verdict["kind"], ("fault", "non_reproduction"))
        self.assertTrue(verdict["statement"].strip(), "AC-3: вердикт мусить бути реченням")
        self.assertTrue(verdict["conditions"].strip(), "AC-3: умови прогонів названі")
        if verdict["kind"] == "non_reproduction":
            self.assertEqual(
                verdict["runs_attempted"],
                len(record["runs"]) + len(record["prior_runs"]),
                "AC-3: невідтворення називає рівно стільки прогонів, скільки записано",
            )

    def test_the_conclusion_is_published_as_a_document(self):
        self.assertTrue(DOC.exists(), "AC-5: висновок живе в доку, не лише в JSON")
        text = DOC.read_text(encoding="utf-8")
        for heading in ("Висновок", "Прогони", "CI", "Межі"):
            self.assertIn(heading, text, f"AC-5: розділ «{heading}» у висновку")


if __name__ == "__main__":
    unittest.main()
