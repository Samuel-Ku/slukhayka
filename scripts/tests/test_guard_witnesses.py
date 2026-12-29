"""Реєстр сторожів і кожна відмова механізму — з прогоном, а не з обіцянки (#1270).

`scripts/guard_witnesses.py` відтворює мутацію кожного записаного сторожа й
вимагає, щоб той почервонів. Тут те саме з другого боку:

  * `RepositoryTest` жене механізм на СПРАВЖНЬОМУ дереві — тим самим викликом, що
    CI: якщо хоч один сторож зелений під своєю мутацією, червоний цей файл;
  * `RegistryTest` пінить сам реєстр: жоден запис не зникає тихо, кожен називає
    ціль, яка резолвиться, і файл, який існує, і жоден не править рядків СВОГО
    тесту;
  * `FixtureTest`/`FindingTest`/`RefusalTest` — підставлене дерево з підставленим
    сторожем: і зелений сторож-свідок, і кожна невідомість (мутація не
    застосовується, базовий прогін червоний, прогін не виконав нічого, мутант не
    розібрано, ціль не резолвиться, механізм усередині себе, порожній реєстр).

Механізм пінить СЕБЕ своїми ж записами (див. `GUARDS` у ньому): перевірка
вердикту має запис, і CI його відтворює. Окремого харнеса чутливості тоді не
треба — і це навмисно: другий механізм для того самого питання розійшовся б із
першим, а питання тут одне.
"""

import contextlib
import io
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
TESTS_DIR = Path("scripts/tests")
MECHANISM = REPO_ROOT / "scripts" / "guard_witnesses.py"
sys.path.insert(0, str(MECHANISM.parent))

import guard_witnesses as w  # noqa: E402

# Той самий перелік, що в реєстрі механізму, — друге джерело правди, і саме тому
# воно потрібне: `GUARDS = ()` дав би зелений набір, який нічого не перевірив.
# Зникнення запису мусить бути видимим, а не тихим.
GUARD_TESTS = (
    "test_whereami.WhereamiTest.test_a_file_missing_here_is_reported",
    "test_issue_graph.ExtractBlockedByTest.test_url_form_is_the_regression",
    "test_app_dependency_licenses.RepositoryPomTest"
    ".test_the_gpl_license_comes_from_the_jitpack_pom",
    "test_app_dependency_licenses.UnknownTest"
    ".test_an_unverified_license_is_named_unknown_not_none",
    "test_branch_hygiene.ArchiveBranchTest.test_failed_tag_push_keeps_the_branch",
    "test_branch_hygiene.CollectIntegrationTest.test_cleanup_refuses_a_branch_that_moved_after_the_facts",
    "test_branch_hygiene.DecideTest.test_pr_merged_into_a_release_lane_is_not_proof",
    "test_branch_hygiene.LocalDecideTest.test_reserved_branch_is_left_alone",
    "test_branch_hygiene.WorkflowSafetyTest"
    ".test_automatic_and_manual_runs_never_apply_branch_deletion",
    "test_branch_hygiene.WorkflowSafetyTest"
    ".test_dry_run_only_controls_report_publication",
    "test_ci_job_time.ClaimTest"
    ".test_a_local_figure_without_a_named_load_is_a_finding",
    "test_ci_job_time.ClaimTest"
    ".test_a_timeout_minutes_literal_that_is_not_the_limit_is_a_finding",
    "test_ci_job_time.ClaimTest"
    ".test_a_word_that_merely_contains_the_mark_is_not_a_label",
    "test_ci_job_time.LocalRunTest"
    ".test_the_local_mode_reports_a_local_measurement_and_not_the_job_time",
    "test_ci_checkout_scope.CheckoutScopeTest.test_checkout_follows_the_same_scope_as_setup",
    "test_ci_job_time.LimitTest"
    ".test_a_changed_limit_moves_the_number_without_touching_the_mechanism",
    "test_ci_job_time.MeasurementTest"
    ".test_a_window_that_crosses_the_change_boundary_names_the_run_about_this_tree",
    "test_ci_job_time.MeasurementTest"
    ".test_a_window_where_every_run_built_this_tree_behaves_as_before",
    "test_ci_job_time.MeasurementTest"
    ".test_the_relation_floor_reddens_on_the_slowest_run",
    "test_ci_job_time.MeasurementTest"
    ".test_the_tree_revision_is_read_from_git_and_moves_with_a_commit",
    "test_ci_job_time.MeasurementTest"
    ".test_the_window_asks_the_api_for_main_push_runs_only",
    "test_ci_job_time.RefusalTest"
    ".test_a_run_from_another_branch_is_an_unknown_not_a_measurement",
    "test_ci_job_time.RefusalTest.test_a_missing_gh_is_an_unknown_not_a_zero",
    "test_ci_job_time.RefusalTest.test_a_run_without_a_revision_is_an_unknown",
    "test_ci_job_time.RefusalTest"
    ".test_a_window_with_no_run_for_this_tree_is_an_unknown",
    "test_declared_fields.RepositoryTest"
    ".test_every_record_declares_exactly_the_listed_fields",
    "test_doc_numbers.GrammaticalFormTest"
    ".test_a_singular_header_for_a_number_ending_in_one_is_green",
    "test_doc_numbers.GrammaticalFormTest"
    ".test_an_english_plural_after_a_number_ending_in_one_is_green",
    "test_doc_numbers.RepositoryTest.test_every_number_derives_on_the_real_tree",
    "test_doc_numbers.RepositoryTest.test_the_cited_commands_all_exist",
    "test_doc_numbers.RepositoryTest"
    ".test_the_enrolled_prices_are_the_recorded_measurement",
    "test_doc_numbers.ShellStepTest.test_a_number_in_a_shell_step_is_a_finding",
    "test_doc_numbers.ScanWindowTest"
    ".test_the_recorded_window_pins_the_shell_step_numbers",
    "test_fixture_environments.EnvironmentTest"
    ".test_a_named_run_that_is_skipped_is_not_green",
    "test_fixture_environments.EnvironmentTest"
    ".test_a_named_run_that_becomes_skipped_is_a_finding",
    "test_fixture_environments.EnvironmentTest"
    ".test_a_reader_of_a_file_stand_in_is_named_and_not_accepted",
    "test_fixture_environments.EnvironmentTest"
    ".test_a_fixture_module_that_passes_to_skipped_is_not_red",
    "test_fixture_environments.EnvironmentTest"
    ".test_a_run_that_executes_no_stand_in_is_a_finding",
    "test_fixture_environments.EnvironmentTest"
    ".test_every_named_run_reddens_when_every_stand_in_is_broken",
    "test_fixture_environments.EnvironmentTest"
    ".test_the_guard_sees_only_the_runs_it_is_named",
    "test_guard_witnesses.CountTest"
    ".test_the_count_is_the_length_of_the_registry",
    "test_guard_witnesses.FindingTest"
    ".test_a_guard_that_stays_green_under_its_mutation_is_a_finding",
    "test_guard_witnesses.RefusalTest"
    ".test_a_mutation_that_edits_the_guards_own_test_is_refused",
    "test_guard_witnesses.RefusalTest"
    ".test_a_mutation_that_no_longer_applies_is_an_unknown",
    "test_issue_premise.ExtractionTest"
    ".test_a_path_with_arguments_in_the_same_span_is_a_candidate",
    "test_issue_premise.ExtractionTest.test_measure_head_exists_because_the_docs_cite_it",
    "test_issue_premise.GhTest.test_a_missing_gh_is_an_unknown_not_a_stack",
    "test_issue_premise.GhTest"
    ".test_a_gh_that_cannot_read_the_ticket_is_an_unknown_not_a_refusal",
    "test_issue_premise.GitTest.test_a_missing_git_is_an_unknown_not_a_stack",
    "test_issue_premise.ProseNumberMeasureTest"
    ".test_a_bare_noun_without_a_number_is_not_a_figure",
    "test_issue_premise.ProseNumberMeasureTest"
    ".test_a_bare_registry_noun_without_a_number_is_not_a_figure",
    "test_issue_premise.ProseNumberMeasureTest"
    ".test_an_unread_ticket_is_named_and_not_a_zero",
    "test_issue_premise.ProseNumberMeasureTest"
    ".test_the_documented_command_counts_prose_numbers",
    "test_issue_premise.BareTreeMeasureTest"
    ".test_the_documented_command_counts_the_same_class_the_verdict_makes_ambiguous",
    "test_issue_premise.TreeEvidenceTest"
    ".test_a_bare_name_that_matches_only_a_tree_is_ambiguous",
    "test_issue_premise.TreeEvidenceTest"
    ".test_the_same_trailing_slash_is_premise_at_the_root_and_ambiguous_deep",
    "test_named_boundaries.SectionTest"
    ".test_a_boundary_named_in_code_without_a_witness_is_refused",
    "test_named_boundaries.SectionTest"
    ".test_a_closing_mutation_that_edits_the_witness_module_is_refused",
    "test_named_boundaries.SectionTest.test_a_record_without_a_mutation_is_refused",
    "test_mutate.MutationRunTest"
    ".test_a_refused_run_still_reaps_the_scratch_a_sigkill_left",
    "test_new_lane.RefusalTest"
    ".test_a_second_lane_in_the_same_copy_is_refused",
    "test_new_lane.ReleaseTest"
    ".test_release_removes_an_empty_unregistered_directory",
    "test_new_lane.ReleaseTest"
    ".test_release_clears_a_stale_worktree_record_under_a_recreated_directory",
    "test_new_lane.ReleaseTest"
    ".test_release_refuses_a_non_empty_unregistered_directory",
    "test_new_lane.ReleaseTest.test_a_dirty_copy_is_not_removed_by_release",
    "test_new_lane.PremiseTest.test_a_stale_ticket_is_named_and_the_lane_is_still_created",
    "test_new_lane.PremiseTest.test_an_unreadable_ticket_is_an_unknown_and_no_copy_is_made",
    "test_new_lane.LocalPropertiesTest"
    ".test_an_existing_local_properties_is_carried_into_the_lane_and_named",
    "test_new_lane.LocalPropertiesTest"
    ".test_a_copy_without_local_properties_names_why_android_cannot_build",
    "test_new_lane.CreateTest.test_the_reservation_does_not_invent_a_plan_path",
    "test_new_lane.CreateTest.test_a_named_plan_that_does_not_exist_is_refused",
    "test_new_lane.CreateTest.test_a_named_plan_that_exists_is_recorded_and_named",
    "test_new_lane.CreateTest"
    ".test_a_named_plan_that_is_a_directory_is_refused",
    "test_new_lane.RollbackTest.test_a_quoted_reservation_is_removed_too",
    "test_new_lane.RollbackTest"
    ".test_a_rollback_with_a_plain_reservation_removes_the_claim",
    "test_new_lane.RollbackTest"
    ".test_a_claim_that_cannot_be_removed_is_named_not_hidden",
    "test_new_lane.RollbackTest"
    ".test_a_copy_that_survives_the_rollback_is_named_with_the_reason",
    "test_new_lane.RollbackTest"
    ".test_a_quiet_remove_that_leaves_the_copy_is_still_named",
    "test_new_lane.ReleaseTest"
    ".test_release_names_a_copy_that_survived_the_removal",
    "test_review_clone.NormalCaseTest"
    ".test_the_printed_diff_is_the_branch_and_not_the_working_tree",
    "test_review_clone.NormalCaseTest"
    ".test_the_printed_diff_is_pinned_to_the_copy_revision",
    "test_review_clone.ShallowTest"
    ".test_a_shallow_repo_is_deepened_before_the_base_is_named",
    "test_review_clone.UnknownTest.test_a_branch_without_shared_history_is_named",
    "test_review_clone.UnknownTest.test_silent_remove_does_not_claim_success",
    "test_review_clone.UnknownTest.test_failed_checkout_keeps_files_created_by_hook",
    "test_review_clone.UnknownTest.test_successful_checkout_preserves_a_replaced_lock",
    "test_review_clone.UnknownTest.test_failed_checkout_does_not_unlock_another_owners_copy",
    "test_review_clone.UnknownTest.test_failed_checkout_through_symlink_removes_only_the_clean_copy",
    "test_review_clone.NormalCaseTest.test_the_printed_cleanup_is_without_force_for_exactly_this_copy",
    "test_review_clone.UnknownTest.test_a_failed_worktree_add_leaves_no_half_copy",
    "test_review_clone.UnknownTest.test_a_missing_branch_is_named",
    "test_review_clone.UnknownTest.test_a_missing_git_is_named_and_not_the_ref_name",
    "test_review_clone.UnknownTest.test_an_unreachable_origin_is_named_as_no_network",
    "test_suite_time.DecompositionTest"
    ".test_the_module_with_the_slow_setup_is_the_top_consumer",
    "test_test_wrappers.FullSuiteWrapperTest"
    ".test_a_sigkilled_run_is_reaped_by_the_next_run",
    "test_test_wrappers.FullSuiteWrapperTest"
    ".test_an_unavailable_tmpdir_refuses_with_a_named_reason",
    "test_test_wrappers.FullSuiteWrapperTest"
    ".test_a_stale_run_dir_that_cannot_be_removed_does_not_fail_the_run",
    "test_test_wrappers.FullSuiteWrapperTest"
    ".test_two_live_runs_coexist_and_a_sweep_takes_neither",
    "test_tmp_budget.ScratchTest"
    ".test_no_run_dir_prefix_in_the_tree_is_left_outside_the_sweeper",
    "test_named_boundaries.RegistryTest"
    ".test_the_unreadable_boundary_sections_are_the_named_ones",
    "test_test_wrappers.ChangedTestWrapperScratchTest"
    ".test_a_scratch_left_by_a_sigkilled_run_is_reaped_by_the_next_run",
    "test_test_wrappers.ChangedTestWrapperScratchTest"
    ".test_no_scratch_directory_survives_a_run",
    "test_test_wrappers.ChangedTestWrapperScratchTest"
    ".test_the_scratch_of_a_killed_run_names_that_run_as_its_owner",
    "test_tmp_budget.ScratchTest"
    ".test_an_old_scratch_without_a_marker_is_reaped_for_both_prefixes",
    "test_tmp_budget.ScratchTest"
    ".test_the_prefixes_the_scripts_claim_are_the_reaped_ones",
    "test_verdict_field_mutants.FailClosedTest"
    ".test_a_marker_that_cannot_be_written_is_unknown_and_leaves_no_carrier",
    "test_verdict_field_mutants.FailClosedTest"
    ".test_an_unparsable_witness_module_is_unknown_not_a_traceback",
    "test_verdict_field_mutants.FailfastTest"
    ".test_the_mutant_run_stops_at_the_first_red",
    "test_verdict_field_mutants.WitnessTest"
    ".test_the_narrow_phases_of_every_witness_come_before_the_full_ones",
    "test_verdict_field_mutants.WarmTest"
    ".test_the_warmed_baselines_are_the_first_phases_of_every_site",
    "test_witness_derivation.DerivationTest"
    ".test_every_form_is_accepted_and_runs_nothing",
    "test_witness_derivation.DerivationTest.test_the_same_ast_gives_two_truths",
    "test_adr_numbers.TreeTest.test_two_files_with_one_number_are_a_finding",
    "test_adr_numbers.UnknownTest"
    ".test_a_missing_adr_directory_is_an_unknown_not_a_clean_tree",
    "test_adr_numbers.TrialMergeTest"
    ".test_a_conflicted_trial_merge_is_an_unknown_not_a_clean_tree",
    "test_adr_numbers.OpenPrTest"
    ".test_the_same_new_number_in_two_open_prs_names_both",
    "test_test_count_guard.TestCountGuardTest"
    ".test_removing_a_test_without_a_declared_removal_fails",
    "test_full_functional_gate.ValidatorTest"
    ".test_one_fail_verdict_blocks_the_gate",
    "test_renovate_activation_doc.RenovateActivationDocTest"
    ".test_runbook_names_the_dated_activation_verdict",
    "test_agent_rules.AgentRulesTest"
    ".test_operating_rules_are_pinned_in_agents",
)
EXPECTED_GUARDS = len(GUARD_TESTS)

# Підставлене дерево: субʼєкт, який сторож тримає, і три сторожі — той, що бачить
# зміну, той, що червоний завжди, і той, що не виконується.
SUBJECT = "ANSWER = 42\nOTHER = 1\n"

WITNESS_MODULE = '''"""Підставлений сторож: тримає СТРУКТУРУ субʼєкта, а не підрядок."""
import ast
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SUBJECT = ROOT / "scripts" / "subject.py"


def answer():
    tree = ast.parse(SUBJECT.read_text(encoding="utf-8"))
    return [node.value.value for node in ast.walk(tree)
            if isinstance(node, ast.Assign)
            and getattr(node.targets[0], "id", "") == "ANSWER"]


class WitnessTest(unittest.TestCase):
    def test_the_subject_still_answers_42(self):
        self.assertEqual([42], answer())


class RedTest(unittest.TestCase):
    def test_always_red(self):
        self.fail("зламаний сторож")


class SkippedTest(unittest.TestCase):
    @unittest.skip("сторож, який не виконується")
    def test_never_runs(self):
        pass
'''


def edit(file: str, find: str, replace: str) -> w.Edit:
    return w.Edit(file=file, find=find, replace=replace)


# Мутації підставленого дерева: та, що червонить сторожа, і та, до якої йому
# байдуже (нею й піниться «зелений під мутацією — відмова»).
REDDENS = edit("scripts/subject.py", "ANSWER = 42\n", "ANSWER = 0\n")
HARMLESS = edit("scripts/subject.py", "OTHER = 1\n", "OTHER = 2\n")
STALE = edit("scripts/subject.py", "ANSWER = 7\n", "ANSWER = 0\n")
BREAKS_SYNTAX = edit("scripts/subject.py", "ANSWER = 42\n", "ANSWER = (\n")
OWN_TEST_LINE = edit("scripts/tests/test_witness.py",
                     "        self.assertEqual([42], answer())\n",
                     "        self.fail()  # mutated\n")
OWN_HELPER_LINE = edit("scripts/tests/test_witness.py",
                       "    return [node.value.value for node in ast.walk(tree)\n"
                       "            if isinstance(node, ast.Assign)\n"
                       '            and getattr(node.targets[0], "id", "") == "ANSWER"]\n',
                       "    return []  # mutated\n")

WITNESS = "test_witness.WitnessTest.test_the_subject_still_answers_42"
RED = "test_witness.RedTest.test_always_red"
SKIPPED = "test_witness.SkippedTest.test_never_runs"


def entry(test: str, *edits: w.Edit) -> w.Guard:
    return w.Guard(test=test, protects="підставлений сторож у підставленому дереві",
                   edits=tuple(edits))


class FixtureBase(unittest.TestCase):
    """Підставлене дерево, на якому механізм перевіряють, а не вдають."""

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory(prefix="guard-witness-")
        self.addCleanup(self._tmp.cleanup)
        self.base = Path(self._tmp.name)
        (self.base / "tmp").mkdir()
        # Дерева механізму йдуть у свою теку: `prepare` прибирає в ній застарілі
        # дерева СВОЇХ префіксів, і робити це в спільному TMPDIR під час набору
        # означало б чіпати чужі прогони.
        patch = mock.patch.dict(os.environ,
                                {w.tmp_budget.RELOCATE_VARIABLE: str(self.base / "tmp")})
        patch.start()
        self.addCleanup(patch.stop)
        self.root = self.tree()

    def tree(self) -> Path:
        """Дерево, у якому механізм має що перевіряти: субʼєкт, сторож і runner."""
        root = Path(tempfile.mkdtemp(dir=self.base)) / "root"
        scripts = root / "scripts"
        (scripts / "tests").mkdir(parents=True)
        (scripts / "subject.py").write_text(SUBJECT, encoding="utf-8")
        (scripts / "tests" / "test_witness.py").write_text(WITNESS_MODULE, encoding="utf-8")
        # Runner — той самий, що в репозиторії: інакше підставлене дерево
        # перевіряло б не той інструмент. Шлях береться з константи механізму, а
        # не з літерала: імені цього файлу тут бути не повинно — за іменем модулі
        # знаходять свідків інші механізми, і зайва згадка робила б цей модуль
        # свідком там, де він нічого не запускає.
        shutil.copy(REPO_ROOT / w.RUNNER, scripts / w.RUNNER.name)
        return root

    def check(self, *entries: w.Guard) -> w.Report:
        return w.check(self.root, TESTS_DIR, entries, jobs=1)


class FixtureTest(FixtureBase):
    """Зелений сторож-свідок і межа правила «не ламай себе»."""

    def test_a_guard_that_reddens_on_its_mutation_is_a_witness(self):
        report = self.check(entry(WITNESS, REDDENS))

        self.assertEqual([], report.blocked)
        self.assertEqual([], report.findings)
        self.assertEqual([WITNESS], [verdict.guard.test for verdict in report.killed])
        self.assertEqual(("scripts/subject.py",), report.killed[0].files)
        self.assertEqual("green", report.killed[0].baseline.state)

    def test_a_mutation_outside_the_test_but_inside_its_module_is_a_witness(self):
        """Межа правила «не ламай себе»: хелпери модуля мутувати можна.

        Правило сторожа живе в хелпері, і саме мутація правила доводить, що тест
        його тримає. Заборона на весь модуль робила б таку мутацію неможливою — а
        вона й потрібна.
        """
        report = self.check(entry(WITNESS, OWN_HELPER_LINE))

        self.assertEqual([], report.blocked)
        self.assertEqual([], report.findings)
        self.assertEqual([WITNESS], [verdict.guard.test for verdict in report.killed])

    def test_the_tree_is_not_touched(self):
        """Мутант живе лише в копії: корінь під перевіркою лишається байт-у-байт."""
        before = {
            path.relative_to(self.root): path.read_bytes()
            for path in sorted((self.root / "scripts").rglob("*")) if path.is_file()
        }

        self.assertEqual([], self.check(entry(WITNESS, REDDENS)).findings)

        after = {
            path.relative_to(self.root): path.read_bytes()
            for path in sorted((self.root / "scripts").rglob("*")) if path.is_file()
        }
        self.assertEqual(sorted(before), sorted(after))
        for relative, content in before.items():
            self.assertEqual(content, after[relative], relative)


class FindingTest(FixtureBase):
    """Сторож, зелений під СВОЄЮ мутацією, — це відмова, а не свідок."""

    def test_a_guard_that_stays_green_under_its_mutation_is_a_finding(self):
        report = self.check(entry(WITNESS, HARMLESS))

        self.assertEqual([], report.blocked)
        self.assertEqual(1, len(report.findings))
        self.assertIn("не червоніє", report.findings[0])
        self.assertIn(WITNESS, report.findings[0])


class RefusalTest(FixtureBase):
    """Кожна невідомість — код 2 і причина, а не тихий дозвіл."""

    def refusal(self, *entries: w.Guard) -> str:
        report = self.check(*entries)
        self.assertEqual([], report.verdicts, report.verdicts)
        self.assertEqual(1, len(report.blocked), report.blocked)
        return report.blocked[0]

    def test_a_mutation_that_no_longer_applies_is_an_unknown(self):
        blocked = self.refusal(entry(WITNESS, STALE))

        self.assertIn("не застосовується", blocked)
        self.assertIn("scripts/subject.py", blocked)

    def test_a_mutation_that_edits_the_guards_own_test_is_refused(self):
        blocked = self.refusal(entry(WITNESS, OWN_TEST_LINE))

        self.assertIn("САМ ТЕСТ сторожа", blocked)

    def test_self_edits_include_decorators_overlaps_aliases_and_shifted_lines(self):
        file = OWN_TEST_LINE.file
        heading = "class WitnessTest(unittest.TestCase):\n"
        prefix = heading + "    def test_the_subject_still_answers_42(self):\n"
        for test, edits in (
            (SKIPPED, (edit(file, "@unittest.skip", "@unittest.skipIf"),)),
            (WITNESS, (edit(file, prefix, prefix + "        self.fail()\n"),)),
            (WITNESS, (edit("./" + file, OWN_TEST_LINE.find, OWN_TEST_LINE.replace),)),
            (WITNESS, (edit("./" + file, heading, "\n\n" + heading), OWN_TEST_LINE)),
        ):
            with self.subTest(edits=edits):
                path, span = w.guard_module(self.root, test)
                with self.assertRaisesRegex(w.GuardError, "САМ ТЕСТ"):
                    w.apply_edits(self.root, str(path.relative_to(self.root)), span, edits)

    def test_runner_and_artifact_must_agree(self):
        for status, failures, expected in ((0, 0, "green"), (1, 1, "red"), (1, 0, "unknown"),
                                           (0, 1, "unknown"), (-9, 1, "unknown"),
                                           (2, 1, "unknown")):
            counts = dict(tests=1, skipped=0, failures=failures, errors=0)
            self.assertEqual(expected, w.outcome_of(status, counts, "").state)

    def test_a_guard_that_is_red_without_a_mutation_is_an_unknown(self):
        blocked = self.refusal(entry(RED, REDDENS))

        self.assertIn("червоний БЕЗ мутації", blocked)

    def test_a_guard_that_executes_nothing_is_an_unknown(self):
        """Скіп — не зелень і тут: прогін, який нічого не виконав, не вердикт."""
        blocked = self.refusal(entry(SKIPPED, REDDENS))

        self.assertIn("виконаного немає", blocked)

    def test_a_mutant_that_does_not_parse_is_an_unknown(self):
        blocked = self.refusal(entry(WITNESS, BREAKS_SYNTAX))

        self.assertIn("не розібрано", blocked)

    def test_a_guard_that_does_not_resolve_is_an_unknown(self):
        blocked = self.refusal(entry("test_witness.WitnessTest.test_absent", REDDENS))

        self.assertIn("не оголошує", blocked)

    def test_a_module_that_does_not_exist_is_an_unknown(self):
        blocked = self.refusal(entry("test_absent.SomeTest.test_x", REDDENS))

        self.assertIn("немає модуля сторожа", blocked)

    def test_an_empty_registry_is_refused_instead_of_passing_silently(self):
        blocked = self.refusal()

        self.assertIn("реєстр порожній", blocked)

    def test_the_mechanism_refuses_its_own_root(self):
        """Прогін у себе не доводить нічого — і це відмова, а не рекурсія."""
        patch = mock.patch.dict(os.environ, {w.RECURSION_MARKER: str(self.root)})
        patch.start()
        self.addCleanup(patch.stop)

        blocked = self.refusal(entry(WITNESS, REDDENS))

        self.assertIn("механізм усередині себе", blocked)

    def test_another_root_under_the_marker_is_not_recursion(self):
        """Фікстура — не той самий корінь: свідок механізму мусить лишатися свідком."""
        patch = mock.patch.dict(os.environ, {w.RECURSION_MARKER: str(self.base / "other")})
        patch.start()
        self.addCleanup(patch.stop)

        report = self.check(entry(WITNESS, REDDENS))

        self.assertEqual([], report.blocked)
        self.assertEqual([WITNESS], [verdict.guard.test for verdict in report.killed])

    def test_an_unknown_guard_name_is_refused_without_running_anything(self):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            status = w.main(["--root", str(self.root), "--guard", "test_witness.Nope.test_x"])

        self.assertEqual(2, status, out.getvalue())
        self.assertIn("немає в реєстрі", err.getvalue())

    def test_the_cli_maps_the_verdicts_to_exit_codes(self):
        """Коди виходу — це контракт: 0 свідки, 1 фальшивий сторож, 2 невідомість."""
        codes = {}
        for name, report in (
            ("clean", w.Report(verdicts=[])),
            ("finding", w.Report(verdicts=[w.Verdict(
                guard=entry(WITNESS, HARMLESS), failure="FAIL  підставлений фальшивий")])),
            ("blocked", w.Report(blocked=["FAIL  підставлена невідомість"])),
        ):
            out, err = io.StringIO(), io.StringIO()
            with mock.patch.object(w, "check", return_value=report), \
                    contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                # Без `--guard`: перевіряється саме відображення вердикту в код
                # виходу, а не звуження; `check` підставлений, тож реєстр не біжить.
                codes[name] = w.main([])

        self.assertEqual({"clean": 0, "finding": 1, "blocked": 2}, codes)

    def test_the_mechanism_has_no_switch_to_turn_it_off(self):
        """Вимикача немає навмисно: гейт, який можна вимкнути, — не гейт."""
        hostile = {**os.environ, "SKIP_GUARD_WITNESSES": "1", "GUARD_WITNESSES": "off",
                   "CI": "true"}
        skipped = subprocess.run(
            [sys.executable, str(MECHANISM), "--root", str(self.root), "--skip"],
            check=False, capture_output=True, text=True, env=hostile,
        )
        listed = subprocess.run(
            [sys.executable, str(MECHANISM), "--root", str(self.root), "--list"],
            check=False, capture_output=True, text=True, env=hostile,
        )

        self.assertEqual(2, skipped.returncode, skipped.stderr)
        self.assertEqual(0, listed.returncode, listed.stderr)
        self.assertEqual(EXPECTED_GUARDS,
                         len([line for line in listed.stdout.splitlines()
                              if line.startswith("test_")]))


class CountTest(unittest.TestCase):
    """`--count` — довжина РЕЄСТРУ одним рядком для цитати (#1321).

    Саме тут двічі народилося хибне число в брифи: `--list` друкує два рядки на
    запис, і `wc -l` дає вдвічі більше за реєстр. Тому число мусить виводитися
    РЕЄСТРОМ. Піниться саме обіцянка — `--count == len(GUARDS)`, — а не
    випадкова властивість сусіднього виводу: `--count != рядків --list` істинне
    лише ПОКИ `--list` дворядковий, і одного дня це зламало б сторожа на
    правильному коді (огляд #1321, F4).
    """

    def test_the_count_is_the_length_of_the_registry(self):
        counted = subprocess.run(
            [sys.executable, str(MECHANISM), "--count"],
            check=False, capture_output=True, text=True,
        )

        self.assertEqual(0, counted.returncode, counted.stderr)
        self.assertEqual(1, len(counted.stdout.splitlines()),
                         "число мусить бути ОДНИМ рядком, придатним для цитати")
        self.assertEqual(len(w.GUARDS), int(counted.stdout.strip()),
                         "--count мусить дорівнювати довжині САМОГО реєстру")

    def test_a_narrowed_count_is_the_number_of_the_named_entries(self):
        """`--count` міряє те саме, що `--list` назвав би, — тож `--guard` звужує."""
        counted = subprocess.run(
            [sys.executable, str(MECHANISM), "--count", "--guard", GUARD_TESTS[0]],
            check=False, capture_output=True, text=True,
        )

        self.assertEqual(0, counted.returncode, counted.stderr)
        self.assertEqual("1", counted.stdout.strip())


class RegistryTest(unittest.TestCase):
    """Реєстр — це дані, які читає оглядач: звузити його мовчки не можна."""

    def test_the_registry_is_the_named_set(self):
        self.assertEqual(EXPECTED_GUARDS, len(w.GUARDS),
                         "оголошених сторожів мусить бути рівно стільки")
        self.assertEqual(sorted(GUARD_TESTS), sorted(guard.test for guard in w.GUARDS))

    def test_every_entry_says_what_it_protects(self):
        for guard in w.GUARDS:
            with self.subTest(guard=guard.test):
                self.assertTrue(guard.protects.strip(), "запис мусить назвати, що він тримає")
                self.assertTrue(guard.edits, "запис без мутації нічого не доводить")
                for one in guard.edits:
                    self.assertNotEqual(one.find, one.replace)
                    self.assertTrue((w.ROOT / one.file).is_file(),
                                    "мутація вказує на неіснуючий файл: %s" % one.file)

    def test_every_named_guard_resolves(self):
        for guard in w.GUARDS:
            with self.subTest(guard=guard.test):
                path, span = w.guard_module(w.ROOT, guard.test)
                self.assertTrue(path.is_file())
                self.assertLessEqual(span[0], span[1])

    def test_no_entry_mutates_the_lines_of_its_own_test(self):
        for guard in w.GUARDS:
            path, span = w.guard_module(w.ROOT, guard.test)
            for one in guard.edits:
                if (w.ROOT / one.file).resolve() != path.resolve():
                    continue
                with self.subTest(guard=guard.test, find=one.find):
                    self.assertFalse(w.inside_test(path.read_text(encoding="utf-8"),
                                                   one.find, span),
                                     "запис править рядки СВОГО тесту")


class RepositoryTest(unittest.TestCase):
    """Механізм на справжньому дереві: той самий виклик, що CI."""

    @classmethod
    def setUpClass(cls):
        # Один прогін на клас: гейт коштує секунди, і другий такий самий прогін
        # додав би їх до джоби, не додавши жодної нової правди.
        cls.result = subprocess.run(
            [sys.executable, str(MECHANISM), "--root", str(w.ROOT)],
            cwd=str(w.ROOT), check=False, capture_output=True, text=True, timeout=900,
        )

    def test_the_enrolled_guards_redden_on_their_mutations(self):
        self.assertEqual(0, self.result.returncode, self.result.stderr[-4000:])
        self.assertNotIn("FAIL", self.result.stderr)
        killed = [line for line in self.result.stdout.splitlines() if line.startswith("OK    ")]
        self.assertEqual(EXPECTED_GUARDS + 1, len(killed),
                         "на кожен запис мусить бути рядок-свідчення і підсумок:\n%s"
                         % self.result.stdout)
        self.assertIn("сторожів у реєстрі: %d" % EXPECTED_GUARDS, self.result.stdout)

    def test_the_registry_covers_no_more_than_it_says(self):
        """Межа названа вголос: реєстр покриває НАЗВАНИХ сторожів, не всіх.

        Це не перевірка покриття — це пін на те, що межа лишається видимою в
        виводі механізму («решта тестів набору мутацій не має»). Якщо колись
        з'явиться твердження про покриття всього набору, цей рядок почервоніє.
        """
        self.assertIn("мутацій не має", self.result.stdout)
        self.assertNotIn("кожен тест набору", self.result.stdout)

    def test_the_registry_names_its_mutations_readably(self):
        """`--list` називає сторожа і те, що він тримає, — саме це читає оглядач."""
        result = subprocess.run(
            [sys.executable, str(MECHANISM), "--list"],
            check=False, capture_output=True, text=True,
        )

        self.assertEqual(0, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        for guard in w.GUARDS:
            with self.subTest(guard=guard.test):
                self.assertTrue(any(line.startswith(guard.test) and guard.protects in line
                                    for line in lines),
                                "реєстр мусить називати сторожа і те, що він тримає")
