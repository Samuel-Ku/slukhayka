import json
import os
import tempfile
import unittest
from pathlib import Path

BASE = Path(__file__).resolve().parents[1]
os.environ.setdefault('SDL_ROOT', tempfile.mkdtemp(prefix='sdlc-profile-test-'))


def _load(name, filename):
    import importlib.util
    spec = importlib.util.spec_from_file_location(name, BASE / filename)
    module = importlib.util.module_from_spec(spec)
    import sys
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


pp = _load('project_profile', 'project_profile.py')
sdlc = _load('sdlc_pp', 'sdlc.py')


class ProjectProfileValidationTest(unittest.TestCase):
    def test_valid_profile_has_no_errors(self):
        profile = pp.sample_profile()
        self.assertEqual([], pp.validation_errors(profile))

    def test_incomplete_profile_rejected(self):
        profile = {"project_id": "x"}
        errors = pp.validation_errors(profile)
        self.assertNotEqual(errors, [])
        self.assertFalse(pp.is_valid_profile(profile))

    def test_git_remote_mismatch_rejected_before_external_call(self):
        profile = pp.sample_profile()
        errors = pp.validation_errors(profile, actual_remote="https://github.com/other/repo.git")
        self.assertTrue(any("mismatch" in e for e in errors))

    def test_shared_state_dir_rejected(self):
        p1 = pp.sample_profile("a", "/tmp/shared-state")
        p2 = pp.sample_profile("b", "/tmp/shared-state")
        with self.assertRaises(pp.StateDirConflict):
            pp.ensure_state_dir([p1, p2])

    def test_two_profiles_independent_state(self):
        d1 = tempfile.mkdtemp(prefix="st1-")
        d2 = tempfile.mkdtemp(prefix="st2-")
        p1 = pp.sample_profile("a", d1)
        p2 = pp.sample_profile("b", d2)
        db1 = pp.open_state(p1)
        db2 = pp.open_state(p2)
        sdlc.meta_set(db1, "issue_counter", 100)
        self.assertIsNone(sdlc.meta_get(db2, "issue_counter"))
        db1.close()
        db2.close()

    def test_open_state_refuses_cross_project_reuse(self):
        d = tempfile.mkdtemp(prefix="shared-")
        p1 = pp.sample_profile("a", d)
        p2 = pp.sample_profile("b", d)
        db1 = pp.open_state(p1)
        db1.close()
        with self.assertRaises(pp.StateDirConflict):
            pp.open_state(p2)

    def test_offline_check_distinguishes_stub_and_public(self):
        profile = pp.sample_profile()
        out = tempfile.mkdtemp(prefix="off-")
        stub_report = pp.run_offline(profile, issue=42, use_stub=True, output_dir=out)
        self.assertTrue(stub_report["used_stub_adapter"])
        self.assertFalse(stub_report["public_draft"])
        self.assertEqual("stub", stub_report["adapter"])
        pub_report = pp.run_offline(profile, issue=42, use_stub=False, output_dir=out + "2")
        self.assertFalse(pub_report["used_stub_adapter"])
        self.assertTrue(pub_report["public_draft"])
        self.assertEqual("public", pub_report["adapter"])


if __name__ == "__main__":
    unittest.main()
