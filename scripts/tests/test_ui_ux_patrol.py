"""Що пінить нічний UI/UX-патруль (#1466).

  * `FocusRotationTest` — тема дня детермінована й за сім днів проходить усі
    теми; інакше агент або повторює той самий поверхневий прохід, або тема
    залежить від години запуску;
  * `PromptTest` — промпт справді несе контракт: тему, стелю тікетів, відомі
    ключі, обовʼязковий формат «Доказ» із `file:line`, заборону правок,
    контрактний рядок результату; dry-run забороняє `gh issue create`;
  * `MarkerTest` — дедуп-маркери читаються з тіл issues, включно з кількома в
    одному тілі; звіт-issue відрізняється від тікета;
  * `ValidationTest` — контракт прогону відмовляє на тікеті без маркера,
    мітки, доказу `file:line`, на перевищенні стелі й на повторі ключа;
  * `TimeTest` — `createdAt` з `Z` та зсувом розбирається, сміття — ні;
  * `ResultTest` — контрактний рядок агента читається з останнього входження;
  * `ContractRefsTest` — з контракту беруться номери створених тікетів і звіту,
    а чужі issues (без маркера) не рахуються тікетами патруля;
  * `UnitsTest` — systemd-юніт бере скрипт із `origin/main` (а не з робочого
    дерева), таймер щоденний, env-файл не містить токена, якщо його не дали;
  * `SafetyTest` — копія патруля живе у фіксованому `.worktrees/ui-ux-patrol`,
    а не в шляху, який можна випадково навести на чуже дерево;
  * `LogsTest` — старі логи прибираються, свіжі лишаються.

Мережі, git і systemd у тестах немає: усе, що робить зовнішні виклики, —
окремі функції, які тести не викликають. Межа названа прямо: сам прогін
агента тут не перевіряється (для нього потрібні dsh, ключ моделі й `gh`), а
`dry-run` на hub — окрема приймальна перевірка тікета.
"""

import importlib.util
import os
import tempfile
import textwrap
import unittest
from unittest import mock
from contextlib import redirect_stdout, redirect_stderr
import io
import shlex
import subprocess
from datetime import datetime, timezone
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "ui-ux-patrol.py"

spec = importlib.util.spec_from_file_location("ui_ux_patrol", SCRIPT)
patrol = importlib.util.module_from_spec(spec)
spec.loader.exec_module(patrol)

NOW = datetime(2026, 10, 26, 3, 20, tzinfo=timezone.utc)


def issue(
    number,
    *,
    body=None,
    labels=("ready-for-agent", "ui-ux-patrol"),
    created_at="2026-10-26T03:30:00Z",
    title="t",
):
    return {
        "number": number,
        "title": title,
        "body": body if body is not None else valid_body("listen", f"x{number}"),
        "labels": [{"name": name} for name in labels],
        "createdAt": created_at,
        "url": f"https://example.invalid/{number}",
    }


def valid_body(focus, slug, *, evidence="app/src/main/java/X.kt:12", marker=True):
    text = textwrap.dedent(
        f"""\
        ## Що треба
        Дефект.
        ## Доказ
        - `{evidence}` — видно
        - `docs/adr/0044-touch-target-floor-24dp.md` — правило
        ## Що зробити
        1. зробити
        ## Приймальні критерії
        - тест
        ## Межі
        - не чіпати
        """
    )
    if marker:
        text += f"<!-- ui-ux-patrol: key={focus}/{slug} -->"
    return text


class FocusRotationTest(unittest.TestCase):
    def test_same_day_gives_same_focus(self):
        self.assertEqual(
            patrol.focus_for(NOW.replace(hour=0, minute=0))["key"],
            patrol.focus_for(NOW.replace(hour=23, minute=59))["key"],
        )

    def test_seven_consecutive_days_cover_every_focus(self):
        keys = {
            patrol.focus_for(datetime(2026, 10, day, tzinfo=timezone.utc))["key"]
            for day in range(20, 27)
        }
        self.assertEqual(len(keys), len(patrol.FOCUSES))

    def test_every_focus_has_brief_and_title(self):
        for focus in patrol.FOCUSES:
            self.assertTrue(focus["key"])
            self.assertTrue(focus["title"])
            self.assertTrue(focus["brief"])


class MarkerTest(unittest.TestCase):
    def keys(self, issues):
        opened = [{**one, "state": "OPEN"} for one in issues]
        return patrol.split_known_keys(opened)[0]

    def test_reads_keys_from_bodies(self):
        issues = [
            issue(1, body=valid_body("listen", "a")),
            issue(2, body=valid_body("web", "b")),
        ]
        self.assertEqual(self.keys(issues), {"listen/a": 1, "web/b": 2})

    def test_reads_several_markers_in_one_body(self):
        body = (
            "<!-- ui-ux-patrol: key=listen/a -->\n"
            "<!-- ui-ux-patrol: key=listen/b -->"
        )
        self.assertEqual(
            self.keys([issue(3, body=body)]),
            {"listen/a": 3, "listen/b": 3},
        )

    def test_first_issue_wins_a_duplicated_key(self):
        body = "<!-- ui-ux-patrol: key=web/x -->"
        self.assertEqual(
            self.keys([issue(4, body=body), issue(5, body=body)]),
            {"web/x": 4},
        )

    def test_report_issue_is_recognised_and_has_no_ticket_key(self):
        report = issue(9, body=f"{patrol.REPORT_MARKER}\n# звіт")
        self.assertTrue(patrol.is_report_issue(report))
        self.assertEqual(self.keys([report]), {})
        self.assertFalse(patrol.is_report_issue(issue(1)))


class ClosedKeyTest(unittest.TestCase):
    """Закритий ключ не блокує новий тікет — це обіцяє runbook (#1466)."""

    def test_closed_and_open_keys_are_split(self):
        open_issue = issue(1, body=valid_body("listen", "a"))
        open_issue["state"] = "OPEN"
        closed_issue = issue(2, body=valid_body("listen", "b"))
        closed_issue["state"] = "CLOSED"
        open_keys, closed_keys = patrol.split_known_keys([open_issue, closed_issue])
        self.assertEqual(open_keys, {"listen/a": 1})
        self.assertEqual(closed_keys, {"listen/b": 2})

    def test_regression_with_a_closed_key_is_not_blocked(self):
        closed_issue = issue(1, body=valid_body("listen", "a"))
        closed_issue["state"] = "CLOSED"
        open_keys, _ = patrol.split_known_keys([closed_issue])
        regression = issue(7, body=valid_body("listen", "a"))
        self.assertEqual(
            patrol.validate_created_issues(
                [regression], existing_keys=open_keys, max_tickets=patrol.MAX_TICKETS
            ),
            [],
        )

    def test_open_key_still_blocks(self):
        open_issue = issue(1, body=valid_body("listen", "a"))
        open_issue["state"] = "OPEN"
        open_keys, _ = patrol.split_known_keys([open_issue])
        duplicate = issue(7, body=valid_body("listen", "a"))
        problems = patrol.validate_created_issues(
            [duplicate], existing_keys=open_keys, max_tickets=patrol.MAX_TICKETS
        )
        self.assertTrue(any("ключ" in problem for problem in problems))


class PromptTest(unittest.TestCase):
    def render(self, **kwargs):
        params = dict(
            repo=Path("/repo/.worktrees/ui-ux-patrol"),
            now=NOW,
            dry_run=False,
            max_tickets=patrol.MAX_TICKETS,
            known_keys={},
        )
        params.update(kwargs)
        return patrol.render_prompt(**params)

    def test_contains_contract_core(self):
        prompt = self.render()
        focus = patrol.focus_for(NOW)
        self.assertIn(focus["title"], prompt)
        self.assertIn(f"key={focus['key']}/<slug>", prompt)
        self.assertIn("/repo/.worktrees/ui-ux-patrol", prompt)
        self.assertIn("ready-for-agent", prompt)
        self.assertIn("## Доказ", prompt)
        self.assertIn("file:line", prompt)
        self.assertIn("UI-UX-PATROL-RESULT:", prompt)
        self.assertIn("created=<#12,#13|none>", prompt)
        self.assertIn(str(patrol.MAX_TICKETS), prompt)
        self.assertIn("gh issue create", prompt)
        self.assertIn("Не змінюй жодного файлу", prompt)
        self.assertIn(patrol.REPORT_MARKER, prompt)

    def test_known_keys_are_listed(self):
        prompt = self.render(known_keys={"listen/a": 12, "web/b": 34})
        self.assertIn("- `listen/a` — #12", prompt)
        self.assertIn("- `web/b` — #34", prompt)

    def test_closed_keys_are_listed_separately(self):
        prompt = self.render(
            known_keys={"listen/a": 12},
            closed_keys={"listen/b": 34},
        )
        self.assertIn("Відкриті — не дублюй:", prompt)
        self.assertIn("- `listen/a` — #12", prompt)
        self.assertIn("Закриті", prompt)
        self.assertIn("- `listen/b` — #34", prompt)

    def test_dry_run_forbids_issue_creation(self):
        prompt = self.render(dry_run=True)
        self.assertIn("DRY-RUN", prompt)
        self.assertIn("не виконуй `gh issue create`", prompt)
        self.assertIn("dry-run", prompt)

    def test_battle_prompt_has_no_dry_run_directive(self):
        prompt = self.render(dry_run=False)
        self.assertNotIn("DRY-RUN", prompt)
        self.assertNotIn("не виконуй `gh issue create`", prompt)

    def test_no_unsubstituted_placeholders(self):
        for dry_run in (False, True):
            prompt = self.render(dry_run=dry_run)
            self.assertNotIn("$", prompt)

    def test_coding_standards_is_optional_because_absent_from_main(self):
        prompt = self.render()
        self.assertIn("якщо в дереві є `CODING_STANDARDS.md`", prompt)

    def test_required_reading_list_is_present(self):
        prompt = self.render()
        for name in (
            "AGENTS.md",
            "CONTRIBUTING.md",
            "docs/adr/0033",
            "docs/adr/0044",
            "docs/adr/0018",
            "docs/adr/0049",
            "docs/adr/0058",
            "docs/accessibility/talkback-release-checklist.md",
            "docs/audits/",
        ):
            self.assertIn(name, prompt)

    def test_web_focus_points_at_web_rules(self):
        web_day = next(
            day
            for day in range(20, 28)
            if patrol.focus_for(
                datetime(2026, 10, day, tzinfo=timezone.utc)
            )["key"]
            == "web"
        )
        prompt = self.render(
            now=datetime(2026, 10, web_day, tzinfo=timezone.utc)
        )
        self.assertIn("0034-web-client-parity-baseline.md", prompt)
        self.assertIn("web/`", prompt)


class ValidationTest(unittest.TestCase):
    def validate(self, created, *, known=None, max_tickets=patrol.MAX_TICKETS):
        return patrol.validate_created_issues(
            created,
            existing_keys=known or {},
            max_tickets=max_tickets,
        )

    def test_reference_outside_evidence_does_not_count(self):
        body = valid_body("listen", "test", evidence="") + "\nX.kt:42"
        self.assertTrue(any("file:line" in p for p in self.validate([issue(1, body=body)])))

    def test_clean_ticket_passes(self):
        self.assertEqual(self.validate([issue(1)]), [])

    def test_missing_marker_is_a_violation(self):
        problems = self.validate([issue(1, body=valid_body("listen", "a", marker=False))])
        self.assertTrue(any("маркера" in problem for problem in problems))

    def test_missing_ready_label_is_a_violation(self):
        problems = self.validate([issue(1, labels=("ui-ux-patrol",))])
        self.assertTrue(any("ready-for-agent" in problem for problem in problems))

    def test_missing_patrol_label_is_a_violation(self):
        problems = self.validate([issue(1, labels=("ready-for-agent",))])
        self.assertTrue(any(patrol.LABEL in problem for problem in problems))

    def test_missing_evidence_section_is_a_violation(self):
        body = "## Що треба\nнемає доказу\n<!-- ui-ux-patrol: key=listen/a -->"
        problems = self.validate([issue(1, body=body)])
        self.assertTrue(any("Доказ" in problem for problem in problems))

    def test_missing_file_line_is_a_violation(self):
        problems = self.validate(
            [issue(1, body=valid_body("listen", "a", evidence="десь у коді"))]
        )
        self.assertTrue(any("file:line" in problem for problem in problems))

    def test_over_the_ceiling_is_a_violation(self):
        created = [issue(number) for number in range(1, patrol.MAX_TICKETS + 2)]
        problems = self.validate(created)
        self.assertTrue(any("стеля" in problem for problem in problems))

    def test_report_issue_does_not_count_as_ticket(self):
        report = issue(
            99,
            body=f"{patrol.REPORT_MARKER}\n# звіт",
            labels=("ui-ux-patrol",),
            created_at="2026-10-26T03:30:00Z",
        )
        created = [issue(number) for number in range(1, patrol.MAX_TICKETS + 1)]
        self.assertEqual(self.validate(created + [report]), [])

    def test_existing_open_key_blocks_refiling(self):
        problems = self.validate([issue(7, body=valid_body("listen", "a"))], known={"listen/a": 3})
        self.assertTrue(any("#7" in problem and "ключ" in problem for problem in problems))

    def test_duplicated_key_inside_one_run_is_a_violation(self):
        first = issue(7, body=valid_body("listen", "same"))
        second = issue(8, body=valid_body("listen", "same"))
        problems = self.validate([first, second])
        self.assertTrue(any("повторює" in problem for problem in problems))


class TimeTest(unittest.TestCase):
    def test_z_timestamp_is_after_start(self):
        start = datetime(2026, 10, 26, 3, 20, tzinfo=timezone.utc)
        self.assertTrue(patrol.is_created_after(issue(1), start))

    def test_offset_timestamp_is_compared_as_instant(self):
        start = datetime(2026, 10, 26, 3, 20, tzinfo=timezone.utc)
        old = issue(1, created_at="2026-10-26T05:00:00+02:00")  # 03:00 UTC
        self.assertFalse(patrol.is_created_after(old, start))

    def test_garbage_timestamp_is_not_after(self):
        start = datetime(2026, 10, 26, 3, 20, tzinfo=timezone.utc)
        self.assertFalse(patrol.is_created_after(issue(1, created_at="не дата"), start))


class ResultTest(unittest.TestCase):
    def test_reads_last_result_line(self):
        text = (
            "UI-UX-PATROL-RESULT: blocked — перша спроба\n"
            "багато тексту\n"
            "UI-UX-PATROL-RESULT: ok created=2 report=#12 — готово\n"
        )
        self.assertEqual(
            patrol.parse_result(text)[0], "ok"
        )
        self.assertIn("created=2", patrol.parse_result(text)[1])

    def test_backticked_result_line_is_read(self):
        text = (
            "готово\n\n"
            "`UI-UX-PATROL-RESULT: ok created=0 report=none — dry-run`"
        )
        self.assertEqual(patrol.parse_result(text)[0], "ok")
        self.assertIn("created=0", patrol.parse_result(text)[1])
        self.assertNotIn("`", patrol.parse_result(text)[1])

    def test_result_in_a_bullet_or_quote_is_read(self):
        for prefix in ("- ", "> ", "* "):
            text = f"{prefix}UI-UX-PATROL-RESULT: ok-partial — частково"
            self.assertEqual(patrol.parse_result(text)[0], "ok-partial")

    def test_missing_result_is_none(self):
        self.assertEqual(patrol.parse_result("просто текст"), (None, ""))

    def test_ok_partial_is_accepted_as_verdict(self):
        self.assertEqual(
            patrol.parse_result("UI-UX-PATROL-RESULT: ok-partial — частково")[0],
            "ok-partial",
        )


class ContractRefsTest(unittest.TestCase):
    def test_created_and_report_numbers_are_read(self):
        created, report = patrol.parse_contract_refs(
            "created=#12,#13 report=#5 — готово"
        )
        self.assertEqual(created, [12, 13])
        self.assertEqual(report, 5)

    def test_malformed_created_is_not_zero_or_a_list(self):
        for value in ("", "garbage", "#0", "junk12", "#12, junk"):
            with self.subTest(value=value):
                self.assertIsNone(patrol.parse_contract_refs(f"created={value} report=none")[0])

    def test_none_is_an_explicit_zero(self):
        self.assertEqual(patrol.parse_contract_refs("created=none report=none"), ([], None))
        self.assertEqual(patrol.parse_contract_refs("created=0 report=none"), ([], None))

    def test_spaced_and_conjoined_lists_are_read(self):
        for tail in (
            "created=#12, #13 report=#5 — ok",
            "created=#12,#13 report=#5 — ok",
            "created=#12 і #13 report=#5 — ok",
            "created=#12, #13, report=#5 — ok",
        ):
            with self.subTest(tail=tail):
                created, report = patrol.parse_contract_refs(tail)
                self.assertEqual(created, [12, 13])
                self.assertEqual(report, 5)

    def test_missing_created_field_is_not_zero(self):
        created, report = patrol.parse_contract_refs("report=#5 — готово")
        self.assertIsNone(created)
        self.assertEqual(report, 5)

    def test_foreign_issues_are_not_counted_as_undeclared(self):
        started = datetime(2026, 10, 26, 3, 20, tzinfo=timezone.utc)
        marked = issue(12, body=valid_body("listen", "new"))
        foreign = issue(999, body="## Що треба\nчужий issue\n", labels=())
        foreign["createdAt"] = "2026-10-26T03:40:00Z"
        marked["createdAt"] = "2026-10-26T03:41:00Z"
        self.assertEqual(
            patrol.undeclared_marked_issues(
                [foreign, marked], declared=[12], started=started
            ),
            [],
        )

    def test_undeclared_marked_ticket_is_named(self):
        started = datetime(2026, 10, 26, 3, 20, tzinfo=timezone.utc)
        marked = issue(13, body=valid_body("listen", "new"))
        marked["createdAt"] = "2026-10-26T03:41:00Z"
        self.assertEqual(
            patrol.undeclared_marked_issues([marked], declared=[], started=started),
            [13],
        )


class UnitsTest(unittest.TestCase):
    def test_service_runs_script_from_origin_main(self):
        unit = patrol.render_service_unit(Path("/home/u/Projects/slukhayka"))
        self.assertIn("git show origin/main:scripts/ui-ux-patrol.py", unit)
        self.assertIn("refs/remotes/origin/main", unit)
        self.assertIn(patrol.REPO_URL, unit)
        self.assertIn("WorkingDirectory=/home/u/Projects/slukhayka", unit)
        self.assertIn("run --repo .", unit)
        self.assertIn("EnvironmentFile=-%h/.config/slukhayka/ui-ux-patrol.env", unit)
        self.assertIn("TimeoutStartSec=", unit)

    def test_timer_is_daily_and_persistent(self):
        unit = patrol.render_timer_unit()
        self.assertIn("OnCalendar=*-*-* 03:20:00", unit)
        self.assertIn("Persistent=true", unit)
        self.assertIn("WantedBy=timers.target", unit)

    def test_env_file_has_path_and_optional_token(self):
        text = patrol.render_env_file(["/a/bin", "/b/bin", "/a/bin"], None)
        self.assertIn("PATH=/a/bin:/b/bin", text)
        self.assertNotIn("GH_TOKEN=", text)
        with_token = patrol.render_env_file(["/a/bin"], "gho_example")
        self.assertIn("GH_TOKEN=gho_example", with_token)

    def test_env_path_starts_with_upgrade_proof_dirs(self):
        # #1657 — таймер падав три ночі, бо PATH тримав версійний каталог gh
        # (`…/gh/latest/gh_2.102.0…/bin`), який зникає після mise upgrade.
        # Стабільні каталоги мусять стояти ПЕРШИМИ, щоб активна версія
        # перемагала мертвий шлях.
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            local_bin = home / ".local" / "bin"
            shims = home / ".local" / "share" / "mise" / "shims"
            local_bin.mkdir(parents=True)
            shims.mkdir(parents=True)

            dirs = patrol.patrol_path_dirs(
                home, which=lambda _name: None, python="/usr/bin/python3"
            )

            self.assertEqual(str(local_bin), dirs[0])
            self.assertEqual(str(shims), dirs[1])
            text = patrol.render_env_file(dirs, None)
            self.assertIn("PATH=" + ":".join(dirs), text)

    def test_env_path_skips_absent_upgrade_proof_dirs(self):
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            self.assertEqual([], patrol.stable_tool_dirs(home))
            dirs = patrol.patrol_path_dirs(
                home, which=lambda _name: None, python="/usr/bin/python3"
            )
            self.assertNotIn(str(home / ".local" / "bin"), dirs)
            self.assertNotIn(str(home / ".local" / "share" / "mise" / "shims"), dirs)

    def test_stale_versioned_tool_dir_is_only_a_fallback(self):
        # Найгірший сценарій #1657: `which` віддає мертвий версійний каталог, а
        # стабільні лишились. Мертвий шлях може бути в PATH, але ПОСЛЯ shims —
        # тоді таймер усе одно знаходить робочий gh.
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            shims = home / ".local" / "share" / "mise" / "shims"
            shims.mkdir(parents=True)
            dead = "/dead/gh/2.102.0_linux_amd64/bin"
            dirs = patrol.patrol_path_dirs(
                home, which=lambda _name: dead + "/gh", python="/usr/bin/python3"
            )
            self.assertLess(dirs.index(str(shims)), dirs.index(dead))

    def test_env_file_is_marked_as_generated(self):
        self.assertIn(
            patrol.PROFILE_MARKER,
            patrol.render_env_file(["/a/bin"], None),
        )


class ModelKeyTest(unittest.TestCase):
    """#1659 — ключ моделі headless-профілю мусить доходити до env таймера."""

    def test_profile_api_key_env_is_read_from_patch(self):
        with tempfile.TemporaryDirectory() as raw:
            patch = Path(raw) / "cordis.patch.yml"
            patch.write_text(
                "providers:\n  opencode-go:\n    apiKeyEnv: OPENCODE_API_KEY\n",
                encoding="utf-8",
            )
            self.assertEqual("OPENCODE_API_KEY", patrol.profile_api_key_env(patch))
            self.assertIsNone(patrol.profile_api_key_env(Path(raw) / "missing.yml"))

    def test_credential_refs_parser_reads_only_the_refs_block(self):
        with tempfile.TemporaryDirectory() as raw:
            credentials = Path(raw) / ".credentials.yaml"
            credentials.write_text(
                textwrap.dedent(
                    """\
                    version: 1
                    records:
                      client-connection/browser-session:
                        kind: grant
                    refs:
                      # коментар усередині блоку
                      OPENCODE_API_KEY: oc_sk_example
                      DEEPSEEK_API_KEY: "sk-quoted"
                    other_key: value
                    """
                ),
                encoding="utf-8",
            )
            refs = patrol.credential_refs(credentials)
            self.assertEqual(
                {
                    "OPENCODE_API_KEY": "oc_sk_example",
                    "DEEPSEEK_API_KEY": "sk-quoted",
                },
                refs,
            )

    def test_credential_refs_missing_or_broken_file_is_empty(self):
        self.assertEqual({}, patrol.credential_refs(Path("/nonexistent/creds.yaml")))
        with tempfile.TemporaryDirectory() as raw:
            broken = Path(raw) / ".credentials.yaml"
            broken.write_text("refs:\n  NO_COLON_HERE\n", encoding="utf-8")
            self.assertEqual({}, patrol.credential_refs(broken))
            non_utf8 = Path(raw) / ".credentials.bin"
            non_utf8.write_bytes(b"refs:\n  OPENCODE_API_KEY: \xff\xfe\n")
            self.assertEqual({}, patrol.credential_refs(non_utf8))

    def test_resolve_model_key_prefers_environment(self):
        with mock.patch.dict(os.environ, {"OPENCODE_API_KEY": "from-env"}):
            self.assertEqual(
                "from-env", patrol.resolve_model_key("OPENCODE_API_KEY", home=Path("/nowhere"))
            )
        self.assertIsNone(patrol.resolve_model_key(None))

    def test_resolve_model_key_falls_back_to_credentials_file(self):
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            (home / ".dsh").mkdir()
            (home / ".dsh" / ".credentials.yaml").write_text(
                "refs:\n  OPENCODE_API_KEY: oc_sk_from_file\n", encoding="utf-8"
            )
            with mock.patch.dict(os.environ, {}, clear=False):
                os.environ.pop("OPENCODE_API_KEY", None)
                self.assertEqual(
                    "oc_sk_from_file",
                    patrol.resolve_model_key("OPENCODE_API_KEY", home=home),
                )

    def test_env_file_carries_the_model_key_but_not_without_it(self):
        with_key = patrol.render_env_file(
            ["/a/bin"], None, {"OPENCODE_API_KEY": "oc_sk_test"}
        )
        self.assertIn("OPENCODE_API_KEY=oc_sk_test", with_key)
        self.assertIn("не комітити й не копіювати в репо", with_key)
        without_key = patrol.render_env_file(["/a/bin"], None)
        self.assertNotIn("OPENCODE_API_KEY=", without_key)

    def test_render_env_file_rejects_newline_in_values(self):
        # #1662 — без екранування новий рядок у значенні дозволив би інʼєкцію
        # довільних змінних у файл таймера.
        with self.assertRaises(patrol.PatrolError):
            patrol.render_env_file(
                ["/a/bin"], None, {"OPENCODE_API_KEY": "ok\nevil=1"}
            )

    def test_write_env_file_does_not_print_the_key(self):
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            out, err = io.StringIO(), io.StringIO()
            with mock.patch.dict(os.environ, {"HOME": str(home)}):
                with redirect_stdout(out), redirect_stderr(err):
                    patrol.write_env_file(
                        write_token=False,
                        model_env={"OPENCODE_API_KEY": "oc_sk_secret_value"},
                    )
            # #1663 (огляд #1662) — ключ не має текти ні в stdout, ні в stderr.
            self.assertNotIn("oc_sk_secret_value", out.getvalue())
            self.assertNotIn("oc_sk_secret_value", err.getvalue())
            env_path = home / ".config" / "slukhayka" / "ui-ux-patrol.env"
            env_text = env_path.read_text(encoding="utf-8")
            self.assertIn("OPENCODE_API_KEY=oc_sk_secret_value", env_text)

    def test_install_writes_env_before_smoke(self):
        # #1663 — центральна зміна #1662 мусить пінитися: env пишеться до
        # димового прогону, інакше без ключа install падає до запису файла.
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            repo = home / "repo"
            (repo / ".git").mkdir(parents=True)
            order: list[str] = []

            def record(name):
                order.append(name)

            args = patrol.argparse.Namespace(
                repo=repo,
                skip_smoke=False,
                no_enable=True,
                no_gh_token=True,
                no_model_key=False,
            )
            completed = subprocess.CompletedProcess([], 0, "", "")
            with mock.patch.object(patrol.Path, "home", return_value=home), \
                    mock.patch.object(patrol.shutil, "which", return_value="/fake/bin"), \
                    mock.patch.object(patrol, "run", return_value=completed), \
                    mock.patch.object(patrol, "ensure_headless_profile"), \
                    mock.patch.object(
                        patrol, "profile_api_key_env", return_value="OPENCODE_API_KEY"
                    ), \
                    mock.patch.object(
                        patrol, "resolve_model_key", return_value="oc_sk_test"
                    ), \
                    mock.patch.object(
                        patrol, "ensure_label", side_effect=lambda _repo: record("label")
                    ), \
                    mock.patch.object(
                        patrol,
                        "write_env_file",
                        side_effect=lambda **_kw: record("env") or Path("/fake/env"),
                    ), \
                    mock.patch.object(
                        patrol,
                        "smoke_headless",
                        side_effect=lambda *_a, **_kw: record("smoke"),
                    ), \
                    redirect_stdout(io.StringIO()):
                self.assertEqual(0, patrol.cmd_install(args))

            self.assertEqual(["label", "env", "smoke"], order)

    def test_install_skip_smoke_still_writes_env(self):
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            repo = home / "repo"
            (repo / ".git").mkdir(parents=True)
            calls: list[str] = []
            args = patrol.argparse.Namespace(
                repo=repo,
                skip_smoke=True,
                no_enable=True,
                no_gh_token=True,
                no_model_key=True,
            )
            completed = subprocess.CompletedProcess([], 0, "", "")
            with mock.patch.object(patrol.Path, "home", return_value=home), \
                    mock.patch.object(patrol.shutil, "which", return_value="/fake/bin"), \
                    mock.patch.object(patrol, "run", return_value=completed), \
                    mock.patch.object(patrol, "ensure_headless_profile"), \
                    mock.patch.object(
                        patrol, "ensure_label", side_effect=lambda _r: calls.append("label")
                    ), \
                    mock.patch.object(
                        patrol,
                        "write_env_file",
                        side_effect=lambda **_kw: calls.append("env") or Path("/fake/env"),
                    ), \
                    mock.patch.object(
                        patrol,
                        "smoke_headless",
                        side_effect=lambda *_a, **_kw: calls.append("smoke"),
                    ), \
                    mock.patch.object(patrol, "profile_api_key_env") as profiles, \
                    redirect_stdout(io.StringIO()):
                self.assertEqual(0, patrol.cmd_install(args))

            self.assertEqual(["label", "env"], calls)
            profiles.assert_not_called()

    def test_install_warns_and_still_writes_env_when_model_key_is_missing(self):
        # Ключа моделі немає ні в оточенні, ні в ~/.dsh/.credentials.yaml: install
        # мусить гучно назвати змінну (MISSING_CREDENTIAL таймера інакше мовчки),
        # але все одно записати env без ключа, а не впасти до запису файла.
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            repo = home / "repo"
            (repo / ".git").mkdir(parents=True)
            written: dict = {}
            args = patrol.argparse.Namespace(
                repo=repo,
                skip_smoke=True,
                no_enable=True,
                no_gh_token=True,
                no_model_key=False,
            )
            completed = subprocess.CompletedProcess([], 0, "", "")
            err = io.StringIO()
            with mock.patch.dict(os.environ, {}, clear=True), \
                    mock.patch.object(patrol.Path, "home", return_value=home), \
                    mock.patch.object(patrol.shutil, "which", return_value="/fake/bin"), \
                    mock.patch.object(patrol, "run", return_value=completed), \
                    mock.patch.object(patrol, "ensure_headless_profile"), \
                    mock.patch.object(
                        patrol, "profile_api_key_env", return_value="OPENCODE_API_KEY"
                    ), \
                    mock.patch.object(patrol, "ensure_label"), \
                    mock.patch.object(
                        patrol,
                        "write_env_file",
                        side_effect=lambda **kw: written.update(kw) or Path("/fake/env"),
                    ), \
                    redirect_stdout(io.StringIO()), redirect_stderr(err):
                self.assertEqual(0, patrol.cmd_install(args))

            self.assertIn("OPENCODE_API_KEY", err.getvalue())
            self.assertIn("MISSING_CREDENTIAL", err.getvalue())
            self.assertIsNone(written.get("model_env"))

    def test_fchmod_makes_existing_env_private_before_write(self):
        # #1664 (ніт огляду #1663): для ВЖЕ наявного env-файла з 0644 сам
        # `os.open(..., 0o600)` режим не змінює, тож без fchmod секрет ліг би
        # у світ до фінального chmod. Пінимо режим У МОМЕНТ запису.
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            env_dir = home / ".config" / "slukhayka"
            env_dir.mkdir(parents=True)
            env_path = env_dir / "ui-ux-patrol.env"
            env_path.write_text("old=1\n", encoding="utf-8")
            env_path.chmod(0o644)

            modes: list[int] = []
            real_write = os.write

            def spy(fd, data):
                modes.append(os.fstat(fd).st_mode & 0o777)
                return real_write(fd, data)

            with mock.patch.dict(os.environ, {"HOME": str(home)}), \
                    mock.patch.object(patrol.os, "write", side_effect=spy):
                patrol.write_env_file(
                    write_token=False,
                    model_env={"OPENCODE_API_KEY": "oc_sk_fchmod"},
                )

            self.assertEqual(
                [0o600],
                modes,
                "env-файл мусить стати 0600 ДО запису секрету, не після",
            )
            self.assertEqual(0o600, env_path.stat().st_mode & 0o777)
            self.assertIn(
                "OPENCODE_API_KEY=oc_sk_fchmod", env_path.read_text(encoding="utf-8")
            )

    def test_write_env_file_writes_key_with_0600(self):
        with tempfile.TemporaryDirectory() as raw:
            home = Path(raw)
            with mock.patch.dict(os.environ, {"HOME": str(home)}):
                path = patrol.write_env_file(
                    write_token=False, model_env={"OPENCODE_API_KEY": "oc_sk_written"}
                )
            text = path.read_text(encoding="utf-8")
            self.assertIn("OPENCODE_API_KEY=oc_sk_written", text)
            self.assertEqual(0o600, path.stat().st_mode & 0o777)


class ProfilePatchTest(unittest.TestCase):
    def test_empty_template_is_replaceable(self):
        template = "# comments\n# more\n[]\n"
        self.assertTrue(patrol.is_replaceable_profile_patch(template))

    def test_blank_file_is_replaceable(self):
        self.assertTrue(patrol.is_replaceable_profile_patch("\n# only a comment\n"))

    def test_our_own_patch_is_replaceable(self):
        self.assertTrue(
            patrol.is_replaceable_profile_patch(
                f"{patrol.PROFILE_MARKER}\n- id: x\n"
            )
        )

    def test_foreign_configuration_is_not_replaceable(self):
        self.assertFalse(
            patrol.is_replaceable_profile_patch("- id: agent-default-model\n  config: {}\n")
        )


class CommittedUnitsTest(unittest.TestCase):
    """Комічені юніти не мусять розійтися з тим, що ставить `install`."""

    def test_timer_file_matches_render(self):
        committed = (REPO_ROOT / "scripts" / "systemd" / "ui-ux-patrol.timer").read_text(
            encoding="utf-8"
        )
        self.assertEqual(committed, patrol.render_timer_unit())

    def test_service_execstart_matches_render(self):
        committed = (
            REPO_ROOT / "scripts" / "systemd" / "ui-ux-patrol.service"
        ).read_text(encoding="utf-8")
        rendered = patrol.render_service_unit(Path("%h/Projects/slukhayka"))
        self.assertEqual(
            [line for line in rendered.splitlines() if line.startswith("ExecStart=")],
            [line for line in committed.splitlines() if line.startswith("ExecStart=")],
        )


class SafetyTest(unittest.TestCase):
    def test_worktree_path_is_fixed_inside_repo(self):
        repo = Path("/repo")
        path = patrol.patrol_worktree_path(repo)
        self.assertEqual(path, Path("/repo/.worktrees/ui-ux-patrol"))

    def test_worktree_name_does_not_depend_on_ticket(self):
        self.assertNotIn("#", patrol.WORKTREE_NAME)
        self.assertEqual(patrol.WORKTREE_NAME, "ui-ux-patrol")


class PatrolRunTest(unittest.TestCase):
    def test_series_prompt_omits_crash_report_adr(self):
        brief = next(f["brief"] for f in patrol.FOCUSES if "всесвіти" in f["brief"])
        self.assertNotIn("ADR-0025", brief)

    def test_service_uses_working_directory_and_propagates_show_failure(self):
        with tempfile.TemporaryDirectory(prefix="repo with spaces ") as tmp:
            repo = Path(tmp)
            unit = patrol.render_service_unit(repo)
            command = next(line.split("=", 1)[1] for line in unit.splitlines()
                           if line.startswith("ExecStart="))
            self.assertIn(f"WorkingDirectory={repo}", unit)
            argv = shlex.split(command)
            # Exercise the actual pipeline in an empty repo, without fetching.
            self.assertIn("git fetch", argv[-1])
            argv[-1] = argv[-1].split(" && ", 1)[1]
            result = subprocess.run(argv, cwd=repo, capture_output=True,
                                    env={"PATH": "/usr/bin:/bin", "HOME": tmp,
                                         "GIT_CEILING_DIRECTORIES": tmp})
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(b"fatal:", result.stderr)

    def test_smoke_requires_exact_success(self):
        for code, output in [(1, "READY"), (0, "NOT READY"), (0, "READY later")]:
            with mock.patch.object(patrol, "run", return_value=mock.Mock(
                    stdout=output, returncode=code)), self.assertRaises(patrol.PatrolError):
                patrol.smoke_headless("fixture")

    def test_partial_writes_are_retried(self):
        write = os.write
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(
                Path, "home", return_value=Path(tmp)), mock.patch.object(
                patrol, "patrol_path_dirs", return_value=[]), mock.patch.object(
                os, "write", side_effect=lambda fd, data: write(fd, data[:7])):
            path = patrol.write_env_file(write_token=False)
            self.assertEqual(path.read_text(), patrol.render_env_file([], None, None))

    def test_group_survives_leader_exit(self):
        proc = mock.Mock(pid=1234, stdout=[])
        proc.wait.side_effect = [subprocess.TimeoutExpired("fixture", 1), 0]
        proc.poll.return_value = 0
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(
                subprocess, "Popen", return_value=proc), mock.patch.object(
                os, "killpg") as kill, mock.patch.object(
                patrol.time, "monotonic", side_effect=[0, 1, 31]), mock.patch.object(
                patrol.time, "sleep"):
            agent = patrol.AgentRun(log_path=Path(tmp) / "log", timeout_min=1)
            self.assertEqual(124, agent.execute("", cwd=Path(tmp), dsh="fake")[0])
            kill.assert_any_call(proc.pid, 0)
            kill.assert_called_with(proc.pid, patrol.signal.SIGKILL)

    def test_wrong_worktree_is_never_reset(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp).resolve()
            path = patrol.patrol_worktree_path(repo)
            common = repo / ".git"
            admin = common / "worktrees" / "fixture"
            admin.mkdir(parents=True)
            (admin / "gitdir").write_text(str(path / ".git"))
            path.mkdir(parents=True)
            for reason in ("attached", "foreign", "symlink"):
                if reason == "symlink":
                    path.rename(repo / "other")
                    path.symlink_to(repo / "other")
                def git(cwd, command, *args, **kwargs):
                    if command == "symbolic-ref":
                        return mock.Mock(returncode=int(reason != "attached"))
                    self.assertEqual("rev-parse", command)
                    result = {"--absolute-git-dir": admin, "--show-toplevel": path,
                              "--git-common-dir": common if cwd == repo or reason != "foreign"
                              else repo / "foreign"}[args[-1]]
                    return mock.Mock(stdout=str(result), returncode=0)
                with self.subTest(reason=reason), mock.patch.object(
                        patrol, "git", side_effect=git), self.assertRaises(patrol.PatrolError):
                    patrol.ensure_patrol_worktree(repo)

    def run_fixture(self, *, code=0, refs="none", head="base", status_error=False,
                    created_at="2099-01-01T00:00:00Z"):
        heads = iter(["base", head])
        def git(cwd, command, *args, **kwargs):
            if command == "status" and status_error and cwd == worktree and kwargs.get("check", True):
                raise patrol.PatrolError("status failed")
            return mock.Mock(stdout=next(heads) if command == "rev-parse" else "")

        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            worktree = patrol.patrol_worktree_path(repo)
            args = patrol.build_parser().parse_args(["run"])
            output = f"UI-UX-PATROL-RESULT: ok created={refs} report=none"
            with mock.patch.multiple(
                patrol, ensure_origin_main=mock.Mock(return_value="base"),
                ensure_patrol_worktree=mock.Mock(return_value=worktree),
                check_patrol_worktree=mock.Mock(), git=git,
                collect_labeled_issues=mock.Mock(return_value=[]),
                collect_recent_issues=mock.Mock(return_value=[]),
                fetch_issue=mock.Mock(return_value=issue(1, created_at=created_at)),
            ), mock.patch.object(patrol.shutil, "which", return_value="fake"), mock.patch.object(
                patrol.AgentRun, "execute", return_value=(code, output)
            ), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
                return patrol._run_locked(args, repo, repo)

    def test_success_line_cannot_hide_process_or_git_failures(self):
        self.assertEqual(0, self.run_fixture())
        self.assertEqual(2, self.run_fixture(code=7))
        self.assertEqual(2, self.run_fixture(head="changed"))
        with self.assertRaisesRegex(patrol.PatrolError, "status failed"):
            self.run_fixture(status_error=True)

    def test_only_unique_new_issues_count(self):
        self.assertEqual(0, self.run_fixture(refs="#1"))
        self.assertEqual(2, self.run_fixture(refs="#1,#1"))
        self.assertEqual(2, self.run_fixture(refs="#1", created_at="2000-01-01T00:00:00Z"))

    def test_status_shows_newest_eight_tickets_without_report(self):
        tickets = [issue(i) for i in range(1, 10)] + [issue(10, body=patrol.REPORT_MARKER)]
        out = io.StringIO()
        with tempfile.TemporaryDirectory() as tmp, mock.patch.multiple(
                patrol, run=mock.Mock(return_value=mock.Mock(stdout="", returncode=0)),
                git_common_dir=mock.Mock(return_value=Path(tmp)),
                collect_labeled_issues=mock.Mock(return_value=tickets)), redirect_stdout(out):
            patrol.cmd_status(mock.Mock(repo=Path(tmp)))
        self.assertIn("відкритих тікетів патруля: 9", out.getvalue())
        self.assertEqual([f"  #{i} t" for i in range(9, 1, -1)], out.getvalue().splitlines()[-8:])


class LogsTest(unittest.TestCase):
    def test_old_logs_are_removed_and_fresh_kept(self):
        import time as time_module

        with tempfile.TemporaryDirectory() as tmp:
            logs = Path(tmp)
            old = logs / "old.log"
            fresh = logs / "fresh.log"
            old.write_text("old", encoding="utf-8")
            fresh.write_text("fresh", encoding="utf-8")
            stamp = time_module.time() - 30 * 24 * 3600
            os.utime(old, (stamp, stamp))
            patrol.cleanup_old_logs(logs, patrol.KEEP_LOGS)
            self.assertFalse(old.exists())
            self.assertTrue(fresh.exists())


if __name__ == "__main__":
    unittest.main()
