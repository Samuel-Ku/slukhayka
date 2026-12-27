import base64
import hashlib
import hmac
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


script = Path(__file__).resolve().parents[1] / 'factory' / 'publish-approved-candidate.py'
spec = importlib.util.spec_from_file_location('publish_approved_candidate', script)
publisher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publisher)


class ApproveCandidateTest(unittest.TestCase):
    repo = 'Samuel-Ku/slukhayka'
    head = 'a' * 40
    tag = 'v1.6.3'
    key = 'fixture' * 10
    now = 123456
    apk = b'signed APK fixture'

    def manifest(self):
        return {'repository': self.repo, 'tag': self.tag, 'head': self.head,
                'apk_sha256': hashlib.sha256(self.apk).hexdigest(),
                'ci_run': 1, 'readiness_run': 2, 'approved_at': self.now}

    def sign(self, raw):
        return hmac.new(self.key.encode(), raw.encode(), hashlib.sha256).hexdigest()

    def test_unsigned_edited_and_stale_approvals_fail(self):
        raw = json.dumps(self.manifest())
        signature = self.sign(raw)
        self.assertEqual(self.manifest(), publisher.approved_manifest(raw, signature, self.key, self.repo, self.now))
        for payload, signed, now in ((raw, '', self.now), (raw.replace('v1.6.3', 'v1.6.4'), signature, self.now),
                                       (raw, signature, self.now + publisher.MAX_AGE + 1)):
            with self.subTest(payload=payload, now=now), self.assertRaises(ValueError):
                publisher.approved_manifest(payload, signed, self.key, self.repo, now)

    def test_unmatched_apk_cannot_create_a_tag_or_release(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch)
            (path / f'slukhayka-{self.tag}.apk').write_bytes(b'another APK')
            with (patch.object(publisher, 'api', side_effect=[{'tag_name': 'v1.6.2'}, {'commit': {'sha': self.head}}]),
                  patch.object(publisher, 'checked_run', return_value={'head_branch': 'release/1.6.3'}),
                  patch.object(publisher, 'download'), patch.object(publisher, 'gh') as gh):
                with self.assertRaisesRegex(ValueError, 'phone-approved binary'):
                    publisher.publish(self.repo, self.manifest(), path)
                gh.assert_not_called()

    def test_mismatched_functional_gate_report_cannot_publish_approved_binary(self):
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch)
            (path / f'slukhayka-{self.tag}.apk').write_bytes(self.apk)
            report = base64.b64encode(json.dumps({'apkSha256': 'c' * 64}).encode()).decode()
            responses = [{'tag_name': 'v1.6.2'}, {'commit': {'sha': self.head}}, {'content': report}]
            with (patch.object(publisher, 'api', side_effect=responses),
                  patch.object(publisher, 'checked_run', return_value={'head_branch': 'release/1.6.3'}),
                  patch.object(publisher, 'download'), patch.object(publisher, 'gh') as gh):
                with self.assertRaisesRegex(ValueError, 'functional gate report describes a different APK'):
                    publisher.publish(self.repo, self.manifest(), path)
                gh.assert_not_called()

    def test_moved_branch_cannot_download_or_publish_the_approval(self):
        with (patch.object(publisher, 'api', side_effect=[{'tag_name': 'v1.6.2'}, {'commit': {'sha': 'c' * 40}}]),
              patch.object(publisher, 'checked_run', return_value={'head_branch': 'release/1.6.3'}),
              patch.object(publisher, 'download') as download):
            with self.assertRaisesRegex(ValueError, 'branch changed'):
                publisher.publish(self.repo, self.manifest(), Path('/unused'))
            download.assert_not_called()

    def test_resumes_the_exact_draft_and_rechecks_before_publication(self):
        data = self.manifest()
        names = [f'slukhayka-{self.tag}.apk', f'slukhayka-{self.tag}.apk.sha256']
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch)
            (path / names[0]).write_bytes(self.apk)
            expected_calls = []
            draft = {'isDraft': True, 'assets': [{'name': names[0]}], 'body': 'Notes', 'url': 'approved-draft'}
            branch_heads = iter([self.head, 'c' * 40, self.head, self.head])

            def api(resource):
                if resource.endswith('/releases/latest'):
                    return {'tag_name': 'v1.6.2'}
                if '/branches/' in resource:
                    return {'commit': {'sha': next(branch_heads)}}
                if '/contents/docs/releases/full-functional-gate.json' in resource:
                    report = json.dumps({'apkSha256': data['apk_sha256']})
                    return {'content': base64.b64encode(report.encode()).decode()}
                return {'object': {'sha': self.head}}

            def cli(*args):
                expected_calls.append(args[:2])
                if args[:2] == ('release', 'upload'):
                    draft['assets'].append({'name': names[1]})
                if args[:2] == ('release', 'download'):
                    for name in names:
                        (Path(args[-1]) / name).write_bytes((path / name).read_bytes())
                return ''

            with (patch.object(publisher, 'api', side_effect=api),
                  patch.object(publisher, 'checked_run', return_value={'head_branch': 'release/1.6.3'}),
                  patch.object(publisher, 'download'), patch.object(publisher, 'release_notes', return_value=b'Notes'),
                  patch.object(publisher.subprocess, 'check_output', return_value=f'{self.head}\trefs/tags/{self.tag}'),
                  patch.object(publisher, 'current_draft', return_value=draft),
                  patch.object(publisher, 'gh', side_effect=cli)):
                with self.assertRaisesRegex(ValueError, 'revision changed'):
                    publisher.publish(self.repo, data, path, clock=lambda: self.now)
                self.assertEqual([('release','upload'),('release','download')],expected_calls)
                self.assertEqual('approved-draft',publisher.publish(self.repo,data,path,clock=lambda:self.now))
            self.assertEqual([('release','upload'),('release','download'),('release','download'),('release','edit')],expected_calls)
