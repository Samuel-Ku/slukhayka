"""Рунбук оновлень не мусить видавати конфігурацію за доведену активацію (#2025).

Сторож документаційного шва AC-5 зі специфікації slk-20261214-95f273:
`docs/runbooks/component-updates.md` мусить називати дату перевірки,
точну відповідь, яку повернув аутентифікований запит про встановлення,
єдиний крок власника репозиторію — і не твердити теперішнім часом, що
Renovate уже відкриває PR, доки такого виводу не зафіксовано (AC-2).

Зараховано в `scripts/guard_witnesses.py`: мутація веде `RUNBOOK` на
інший файл, і цей тест мусить почервоніти (копія дерева для мутантів
лінкує все, крім `scripts/`, тож правити сам документ у мутанті
механізм не дає — шов мутує вказівник сторожа, не його твердження).
"""

import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
RUNBOOK = REPO_ROOT / "docs" / "runbooks" / "component-updates.md"


class RenovateActivationDocTest(unittest.TestCase):
    def setUp(self):
        self.text = RUNBOOK.read_text(encoding="utf-8")

    def test_runbook_names_the_dated_activation_verdict(self):
        """Дата перевірки й вердикт — на першому ж місці, не в #2025 лише."""
        self.assertIn("2026-12-14", self.text)
        self.assertIn("НЕ доведена", self.text)

    def test_runbook_records_the_exact_installation_response(self):
        """Точна відмова REST, а не переказ: користувацький токен ≠ App-JWT."""
        self.assertIn("A JSON web token could not be decoded", self.text)
        self.assertIn("/repos/Samuel-Ku/slukhayka/installation", self.text)

    def test_runbook_names_the_single_owner_step(self):
        """Один крок і один власник ролі — умова AC-3 документаційного шва."""
        self.assertIn("встановити/авторизувати", self.text)
        self.assertIn("https://github.com/apps/renovate", self.text)
        self.assertIn("#2025", self.text)

    def test_runbook_does_not_claim_bot_prs_already_happen(self):
        """AC-5: без AC-2 виводу теперішній час про weekly-PR — неправда."""
        self.assertNotIn("Renovate уже відкрив PR", self.text)
        self.assertNotIn("він відкриває PR на:", self.text)

    def test_runbook_keeps_the_ordinary_gate_for_bot_prs(self):
        """AC-4 документально: жодного automerge і жодного окремого шляху."""
        self.assertIn("automerge", self.text)
        self.assertIn("merge-gate", self.text)


if __name__ == "__main__":
    unittest.main()
