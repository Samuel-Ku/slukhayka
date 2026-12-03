import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "pr-snapshot.py"

SHA = {
    "base": "b" * 40,
    "head": "a" * 40,
}


def clean_git_env():
    """A pre-commit hook may export GIT_DIR/GIT_WORK_TREE; the temp clone must not see them."""
    return {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}


def run(args, cwd=None):
    # GIT_DIR from a pre-commit hook would point the script at the OUTER repo,
    # not at the temp clone the remote-derivation test creates.
    return subprocess.run(
        ["python3", str(SCRIPT), *args],
        capture_output=True,
        text=True,
        cwd=cwd or REPO_ROOT,
        env=clean_git_env(),
    )


def pull(number, *, draft=False, rollup="default", issues=(), review=None):
    if rollup == "default":
        rollup = [{"state": "SUCCESS"}]
    return {
        "number": number,
        "title": f"PR {number}",
        "isDraft": draft,
        "baseRefName": "main",
        "baseRefOid": SHA["base"],
        "headRefOid": f"{number:040d}",
        "url": f"https://github.com/Samuel-Ku/slukhayka/pull/{number}",
        "statusCheckRollup": rollup,
        "closingIssuesReferences": [{"number": issue} for issue in issues],
        "labels": [],
        "reviewDecision": review,
    }


def with_paths(pull, *paths, total=None):
    return {
        **pull,
        "files": [{"path": path} for path in paths],
        "changedFiles": len(paths) if total is None else total,
    }


# Підставний `gh` (#1228) — одна вбудована програма, яку бачить скан
# scripts/tests/test_fixture_environments.py. Читає лише файли поруч із собою,
# тож оточення раннера йому не потрібне.
FAKE_GH = """#!/bin/sh
# pr-snapshot fake gh
here=$(dirname "$0")
printf '%s\\n' "$*" >> "$here/gh.calls"
case "$1" in
  pr)
    case "$*" in
      *,files,changedFiles) [ ! -f "$here/no-file-query" ] || exit 1 ;;
    esac
    cat "$here/pulls.json"
    ;;
  api) cat "$here/comment.json" 2>/dev/null; exit "$(cat "$here/exit.code" 2>/dev/null || echo 1)" ;;
  *) exit 1 ;;
esac
"""


def fake_gh(directory, pulls, *, comment_output=None, comment_exit=0):
    """A gh stand-in for the shapes the real CLI returns (fixtures cannot)."""
    path = Path(directory) / "fake-gh"
    path.write_text(FAKE_GH, encoding="utf-8")
    path.chmod(0o755)
    Path(directory, "pulls.json").write_text(json.dumps(pulls), encoding="utf-8")
    if comment_output is not None:
        Path(directory, "comment.json").write_text(comment_output, encoding="utf-8")
    Path(directory, "exit.code").write_text(str(comment_exit), encoding="utf-8")
    return str(path)


class PrSnapshotTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.claims = self.root / "claims"
        self.claims.mkdir()
        self.claims.joinpath("1242.json").write_text(json.dumps({
            "issue": 1242,
            "ownerThread": "alice",
            "reservation": "importplan",
            "status": "prepared-reserved",
        }), encoding="utf-8")

    def fixture(self, pulls, comments=None, truncated=None):
        path = self.root / "pulls.json"
        payload = {"pulls": pulls}
        if comments is not None:
            payload["comments"] = comments
        if truncated is not None:
            payload["truncated"] = truncated
        path.write_text(json.dumps(payload), encoding="utf-8")
        return str(path)

    def base_args(self, fixture):
        return ["--repo", "Samuel-Ku/slukhayka", "--fixture", fixture,
                "--claims-dir", str(self.claims)]

    def test_compact_mode_reports_state_checks_issues_and_reservation(self):
        fixture = self.fixture([
            pull(1, draft=True, rollup=[{"state": "PENDING"}], issues=[1242]),
            pull(2, rollup=[
                {"state": "SUCCESS"},
                {"conclusion": "FAILURE"},
                {"state": "IN_PROGRESS"},
                {"state": "SKIPPED"},
            ], issues=[1240]),
            pull(3, rollup=None),
        ], comments={"1242": {
            "user": {"login": "alice"},
            "created_at": "2026-10-24T09:00:00Z",
        }})

        completed = run(self.base_args(fixture))

        self.assertEqual(0, completed.returncode, completed.stderr)
        output = completed.stdout
        self.assertIn("prs=3", output)
        self.assertIn(f"#1 draft base=main@{SHA['base']} head={1:040d}", output)
        self.assertIn("checks=0ok/0fail/1pend", output)
        self.assertIn("issues=#1242 reservation=alice:prepared-reserved "
                      "last-comment=#1242:alice@2026-10-24", output)
        self.assertIn("divergence=both", output)
        self.assertIn("#2 ready base=main", output)
        self.assertIn("checks=1ok/1fail/1pend/1skip", output)
        self.assertIn("issues=#1240 reservation=absent last-comment=#1240:none", output)
        self.assertIn("divergence=none", output)
        self.assertIn("#3 ready base=main", output)
        self.assertIn("checks=unknown issues=none reservation=absent", output)

    def test_empty_rollup_is_unknown_not_all_green(self):
        fixture = self.fixture([pull(4, rollup=[])])

        completed = run(self.base_args(fixture))

        self.assertIn("checks=unknown", completed.stdout)
        self.assertNotIn("0ok/0fail/0pend", completed.stdout)

    def test_legacy_status_context_error_is_a_failure(self):
        fixture = self.fixture([pull(5, rollup=[{"state": "ERROR"}])])

        completed = run(self.base_args(fixture))

        self.assertIn("checks=0ok/1fail/0pend", completed.stdout)

    def test_comment_only_divergence_is_explicit(self):
        # GitHub says work happened on the linked issue; the local registry is silent.
        fixture = self.fixture([pull(6, issues=[1240])], comments={"1240": {
            "user": {"login": "bob"},
            "created_at": "2026-10-24T09:00:00Z",
        }})

        completed = run(self.base_args(fixture))

        self.assertIn("reservation=absent", completed.stdout)
        self.assertIn("divergence=comment-only", completed.stdout)

    def test_local_only_divergence_is_explicit(self):
        fixture = self.fixture([pull(7, issues=[1242])], comments={})

        completed = run(self.base_args(fixture))

        self.assertIn("last-comment=#1242:none", completed.stdout)
        self.assertIn("divergence=local-only", completed.stdout)

    def test_zero_comment_shape_from_gh_is_none_not_invented(self):
        # `gh api ... --jq '.[-1]|…'` returns a null-filled object for no comments.
        gh = fake_gh(
            self.root,
            [pull(8, issues=[1242])],
            comment_output='{"created_at":null,"user":{"login":null}}',
        )

        completed = run(["--repo", "Samuel-Ku/slukhayka",
                         "--claims-dir", str(self.claims), "--gh", gh])

        self.assertIn("last-comment=#1242:none", completed.stdout)
        self.assertNotIn("None@", completed.stdout)

    def test_unavailable_comments_are_explicit(self):
        gh = fake_gh(self.root, [pull(9, issues=[1242])], comment_exit=1)

        completed = run(["--repo", "Samuel-Ku/slukhayka",
                         "--claims-dir", str(self.claims), "--gh", gh])

        self.assertIn("last-comment=#1242:unavailable", completed.stdout)

    def test_repo_is_derived_from_the_git_remote(self):
        work = self.root / "clone"
        work.mkdir()
        env = clean_git_env()
        subprocess.run(["git", "init", "-q"], cwd=work, check=True, env=env)
        subprocess.run(
            ["git", "remote", "add", "origin", "git@github.com:Owner/Name.git"],
            cwd=work, check=True, env=env,
        )
        fixture = self.fixture([pull(10)])

        completed = run(["--fixture", fixture, "--claims-dir", str(self.claims)], cwd=work)

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("repo=Owner/Name", completed.stdout)

    def test_truncation_at_the_gh_limit_is_announced(self):
        fixture = self.fixture([pull(number) for number in range(1, 1001)])

        completed = run(self.base_args(fixture))

        self.assertIn("prs=1000", completed.stdout)
        self.assertIn("truncated: gh returned at least 1000 open PRs", completed.stdout)

    def test_full_payload_is_written_separately_from_stdout(self):
        fixture = self.fixture([pull(1, issues=[1242])], comments={"1242": {
            "user": {"login": "alice"},
            "created_at": "2026-10-24T09:00:00Z",
        }})
        full = self.root / "full.json"

        completed = run([*self.base_args(fixture), "--full-json", str(full)])

        self.assertNotIn('"pullRequests"', completed.stdout)
        saved = json.loads(full.read_text(encoding="utf-8"))
        self.assertEqual(1, len(saved["pullRequests"]))
        self.assertIn("capturedAt", saved)
        self.assertEqual("alice@2026-10-24", saved["comments"]["1242"])

    def test_full_payload_is_not_written_when_github_is_unavailable(self):
        full = self.root / "full.json"

        completed = run(["--repo", "Samuel-Ku/slukhayka", "--gh", "/bin/false",
                         "--full-json", str(full)])

        self.assertEqual(3, completed.returncode)
        self.assertFalse(full.exists())

    def test_pagination_does_not_truncate_the_list(self):
        fixture = self.fixture([pull(number) for number in range(1, 151)])

        completed = run(self.base_args(fixture))

        self.assertIn("prs=150", completed.stdout)
        self.assertEqual(150, completed.stdout.count("\n#"))
        self.assertNotIn("truncated:", completed.stdout)

    def test_overlap_shows_each_owner_for_a_shared_file_across_tickets(self):
        fixture = self.fixture([
            with_paths(pull(1905, draft=True, issues=[1242]), "scripts/pr_queue.py", total=2),
            with_paths(pull(1948, issues=[1947]), "scripts/pr_queue.py"),
            with_paths(pull(1950, issues=[1949]), "scripts/pr_dispatch.py"),
        ])
        self.claims.joinpath("1947.json").write_text(json.dumps({
            "issue": 1947,
            "ownerThread": "bob",
            "status": "implementing",
        }), encoding="utf-8")
        state = self.root / "queue.json"
        state.write_text("{}", encoding="utf-8")
        advisory = self.root / "next.json"
        args = [*self.base_args(fixture), "--queue-state", str(state), "--queue-json", str(advisory)]

        baseline = run(args)
        baseline_queue = advisory.read_text(encoding="utf-8")
        completed = run([*args, "--overlap"])

        self.assertEqual(0, baseline.returncode, baseline.stderr)
        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertNotIn("overlap:", baseline.stdout)
        self.assertEqual(baseline_queue, advisory.read_text(encoding="utf-8"))
        self.assertIn("overlap-incomplete: pr=#1905 paths=1/2", completed.stdout)
        overlaps = [line for line in completed.stdout.splitlines() if line.startswith("overlap:")]
        self.assertEqual([
            'overlap: observed path="scripts/pr_queue.py" pr=#1905 issues=#1242 '
            'owners=#1242:alice <-> pr=#1948 issues=#1947 owners=#1947:bob',
        ], overlaps)

    def test_candidate_path_uses_exact_paths_and_never_matches_its_own_ticket(self):
        fixture = self.fixture([
            with_paths(pull(1905, issues=[1242]), "scripts/queue helpers=v2.py"),
            with_paths(pull(1948, issues=[1947]), "docs/queue helpers=v2.py"),
        ])
        value = "1947=scripts/queue helpers=v2.py"
        completed = run([*self.base_args(fixture), "--candidate-path", value,
                         "--candidate-path", value, "--candidate-path", "1947=docs/queue helpers=v2.py"])

        self.assertEqual(0, completed.returncode, completed.stderr)
        overlaps = [line for line in completed.stdout.splitlines() if line.startswith("overlap:")]
        self.assertEqual([
            'overlap: candidate path="scripts/queue helpers=v2.py" pr=#1905 issues=#1242 '
            'owners=#1242:alice <-> candidate=#1947 issues=#1947 owners=unknown',
        ], overlaps)

    def test_independent_paths_and_same_ticket_prs_do_not_raise_an_overlap(self):
        fixture = self.fixture([
            with_paths(pull(1, issues=[1242]), "one/pr_queue.py"),
            with_paths(pull(2, issues=[1240]), "two/pr_queue.py"),
            with_paths(pull(3, issues=[1242]), "one/pr_queue.py"),
        ])

        completed = run([*self.base_args(fixture), "--overlap"])

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("overlap: no cross-ticket matches among open PRs and supplied candidates",
                      completed.stdout)
        self.assertNotIn("overlap-incomplete:", completed.stdout)

    def test_missing_and_partial_paths_are_explicit(self):
        fixture = self.fixture([
            pull(1),
            with_paths(pull(2), *(f"src/file-{index}.py" for index in range(100)), total=101),
            {**pull(3), "files": []},
            with_paths(pull(4)),
        ], truncated=True)

        completed = run([*self.base_args(fixture), "--overlap"])

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("overlap-incomplete: open PR list truncated", completed.stdout)
        self.assertIn("overlap-incomplete: pr=#1 files-unavailable", completed.stdout)
        self.assertIn("overlap-incomplete: pr=#2 paths=100/101", completed.stdout)
        self.assertIn("overlap-incomplete: pr=#3 paths=0/unknown", completed.stdout)
        self.assertNotIn("overlap-incomplete: pr=#4", completed.stdout)
        self.assertIn("overlap: no cross-ticket matches in available paths", completed.stdout)

    def test_overlap_adds_a_bounded_file_list_to_the_same_gh_query(self):
        gh = fake_gh(self.root, [with_paths(pull(1), "one.py")])
        args = ["--repo", "Samuel-Ku/slukhayka", "--gh", gh, "--no-comments"]

        completed = run([*args, "--overlap"])
        baseline = run(args)

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertEqual(0, baseline.returncode, baseline.stderr)
        first, second = (self.root / "gh.calls").read_text(encoding="utf-8").splitlines()
        self.assertTrue(first.startswith("pr list "))
        self.assertEqual(f"{second},files,changedFiles", first)

    def test_failed_file_query_preserves_the_snapshot_and_marks_paths_unavailable(self):
        gh = fake_gh(self.root, [pull(1)])
        self.root.joinpath("no-file-query").touch()

        completed = run(["--repo", "Samuel-Ku/slukhayka", "--gh", gh, "--no-comments", "--overlap"])

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("#1 ready base=main", completed.stdout)
        self.assertIn("overlap-incomplete: pr=#1 files-unavailable", completed.stdout)
        calls = (self.root / "gh.calls").read_text(encoding="utf-8").splitlines()
        self.assertEqual(2, len(calls))
        self.assertEqual(f"{calls[1]},files,changedFiles", calls[0])

    def test_candidate_requires_a_ticket_and_repository_relative_path(self):
        fixture = self.fixture([])

        for value in ("0=scripts/pr_queue.py", "5=", "5=/outside", "5=dir/../out", "missing"):
            with self.subTest(value=value):
                completed = run([*self.base_args(fixture), "--candidate-path", value])
                self.assertEqual(2, completed.returncode)
                self.assertIn("--candidate-path expects", completed.stderr)

    def test_head_drift_is_explicit_and_nonzero(self):
        fixture = self.fixture([pull(5)])

        same = run([*self.base_args(fixture), "--expect-head", f"5={5:040d}"])
        moved = run([*self.base_args(fixture), "--expect-head", "5=deadbeef"])

        self.assertEqual(0, same.returncode, same.stdout)
        self.assertEqual(4, moved.returncode, moved.stdout)
        self.assertIn("head-drift: #5", moved.stdout)

    def test_invalid_expect_head_is_refused(self):
        fixture = self.fixture([pull(5)])

        for bad in ("five=deadbeef", "5=", "5=not-a-sha"):
            completed = run([*self.base_args(fixture), "--expect-head", bad])
            self.assertEqual(2, completed.returncode, bad)
            self.assertNotIn("Traceback", completed.stderr)

    def test_missing_pr_is_a_drift_not_a_clean_state(self):
        fixture = self.fixture([pull(5)])

        completed = run([*self.base_args(fixture), "--expect-head", "999=deadbeef"])

        self.assertEqual(4, completed.returncode)
        self.assertIn("head-drift: #999 is not open any more", completed.stdout)

    def test_unreadable_registry_does_not_crash(self):
        broken = self.claims / "broken.json"
        broken.write_text("not a claim", encoding="utf-8")
        fixture = self.fixture([pull(11, issues=[1242])], comments={})

        completed = run(self.base_args(fixture))

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("reservation=alice:prepared-reserved", completed.stdout)

    def test_comments_can_be_skipped_on_request(self):
        fixture = self.fixture([pull(1, issues=[1242])], comments={"1242": {
            "user": {"login": "alice"},
            "created_at": "2026-10-24T09:00:00Z",
        }})

        completed = run([*self.base_args(fixture), "--no-comments"])

        self.assertNotIn("last-comment", completed.stdout)
        self.assertNotIn("divergence", completed.stdout)

    def test_a_trailing_empty_page_does_not_hide_the_last_comment(self):
        # `gh api --paginate` prints one value per page; a real comment followed
        # by an empty page must still read as that comment.
        gh = fake_gh(
            self.root,
            [pull(12, issues=[1242])],
            comment_output='{"user":{"login":"alice"},"created_at":"2026-10-24T09:00:00Z"}\nnull',
        )

        completed = run(["--repo", "Samuel-Ku/slukhayka",
                         "--claims-dir", str(self.claims), "--gh", gh])

        self.assertIn("last-comment=#1242:alice@2026-10-24", completed.stdout)

    def test_unknown_comment_state_is_not_reported_as_no_comment(self):
        gh = fake_gh(self.root, [pull(13, issues=[1242])], comment_exit=1)

        completed = run(["--repo", "Samuel-Ku/slukhayka",
                         "--claims-dir", str(self.claims), "--gh", gh])

        self.assertIn("last-comment=#1242:unavailable", completed.stdout)
        self.assertIn("divergence=unknown", completed.stdout)

    def test_a_valid_but_non_object_registry_entry_does_not_crash(self):
        broken = self.claims / "list.json"
        broken.write_text("[1, 2, 3]", encoding="utf-8")
        fixture = self.fixture([pull(14, issues=[1242])], comments={})

        completed = run(self.base_args(fixture))

        self.assertEqual(0, completed.returncode, completed.stderr)
        self.assertIn("reservation=alice:prepared-reserved", completed.stdout)

    def test_unreadable_github_is_reported_and_never_empty(self):
        completed = run(["--repo", "Samuel-Ku/slukhayka", "--gh", "/bin/false"])

        self.assertEqual(3, completed.returncode)
        self.assertIn("github-unavailable", completed.stderr)
        self.assertNotIn("prs=0", completed.stdout)


if __name__ == "__main__":
    unittest.main()
