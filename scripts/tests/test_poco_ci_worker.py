import copy
import sys
from pathlib import Path
import unittest
from unittest.mock import patch
from types import SimpleNamespace

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import device_ci
import poco_ci_worker


class TrustedRunTest(unittest.TestCase):
    def setUp(self):
        self.run = {'head_sha': 'a' * 40, 'workflow_id': 17,
                    'event': 'workflow_dispatch', 'head_branch': 'main',
                    'status': 'completed', 'conclusion': 'success',
                    'head_repository': {'full_name': poco_ci_worker.REPO}}

    def test_successful_completed_main_build_is_accepted(self):
        self.assertEqual(poco_ci_worker.trusted_run(self.run, 17, {'status': 'identical'}), 'a' * 40)
        self.assertEqual(poco_ci_worker.trusted_run(self.run, 17, {'status': 'ahead'}), 'a' * 40)
        self.run['event'] = 'push'
        self.assertEqual(poco_ci_worker.trusted_run(self.run, 17, {'status': 'identical'}), 'a' * 40)

    def test_pull_request_and_other_workflow_artifacts_are_refused(self):
        for key, value in [('event', 'pull_request'), ('workflow_id', 18),
                           ('head_branch', 'feature'), ('status', 'in_progress'),
                           ('conclusion', 'failure'), ('head_sha', '../main'),
                           ('head_repository', {'full_name': 'fork/slukhayka'}),
                           ('head_repository', None)]:
            with self.subTest(field=key, value=value):
                run = copy.deepcopy(self.run)
                run[key] = value
                with self.assertRaises(device_ci.DeviceError):
                    poco_ci_worker.trusted_run(run, 17, {'status': 'identical'})

    def test_main_ref_text_without_actual_ancestry_is_refused(self):
        for state in ['behind', 'diverged', None]:
            with self.subTest(state=state):
                with self.assertRaises(device_ci.DeviceError):
                    poco_ci_worker.trusted_run(self.run, 17, {'status': state})

    def test_unready_device_stops_before_any_github_call(self):
        args = SimpleNamespace(serial='poco')
        with patch.object(poco_ci_worker.device_ci.Device, 'preflight',
                          side_effect=device_ci.DeviceError('INJECT_EVENTS')):
            with patch.object(poco_ci_worker, 'gh') as github:
                with self.assertRaisesRegex(device_ci.DeviceError, 'INJECT_EVENTS'):
                    poco_ci_worker.execute(args)
                github.assert_not_called()


class ApiReceiptTest(unittest.TestCase):
    def test_api33_receipt_retains_incompatible_tracer_and_applicable_settings_failure(self):
        import tempfile
        import json
        from unittest.mock import Mock
        manifest = {'sourceSha': 'a' * 40, 'sha256': {'app-debug.apk': 'b' * 64}}
        def github(*args):
            if args[:2] == ('run', 'download'): return ''
            path = args[1]
            if '/actions/workflows/' in path: return json.dumps({'id': 17})
            if '/actions/runs/' in path:
                return json.dumps({'head_sha': 'a' * 40, 'workflow_id': 17, 'event': 'push',
                                   'head_branch': 'main', 'status': 'completed', 'conclusion': 'success',
                                   'head_repository': {'full_name': poco_ci_worker.REPO}})
            if '/compare/' in path: return json.dumps({'status': 'identical'})
            self.fail(f'unexpected GitHub request {args}')
        def sign(device, artifacts, incoming, signer):
            signed = artifacts / 'signed'; signed.mkdir()
            (signed / 'manifest.json').write_text(json.dumps(manifest))
            return signed, 'c' * 64
        def failed_suites(device, signed, reports):
            result = {**device_ci.suite_plan(33), 'results': [{'suite': device_ci.SUITES[3], 'status': 'failure'}]}
            (reports / 'suite-results.json').write_text(json.dumps(result))
            raise device_ci.DeviceError('SettingsNavigationTest failed')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            args = SimpleNamespace(serial='poco', run_id=29, reports_dir=root, signer_dir=root/'signer', publish=False)
            device = Mock(); device.target_id = 'pocof3'; device.app_id = device_ci.APP_ID; device.preflight.return_value = {'serial': 'poco', 'apiLevel': 33}
            with patch.object(device_ci, 'Device', return_value=device), patch.object(poco_ci_worker, 'gh', side_effect=github), \
                 patch.object(device_ci, 'verify_artifacts', return_value=manifest), patch.object(poco_ci_worker, 'sign_apks', side_effect=sign), \
                 patch.object(device_ci, 'run_suites', side_effect=failed_suites):
                self.assertEqual(poco_ci_worker.execute(args), 1)
            receipt = json.loads((root/'29/receipt.json').read_text())
        self.assertEqual(receipt['state'], 'failure')
        self.assertEqual(receipt['suites'], list(device_ci.SUITES[1:]))
        self.assertEqual(receipt['incompatibleSuites'][0]['requiredMinSdk'], 34)
        self.assertEqual(receipt['suiteResults']['results'][0]['status'], 'failure')
        self.assertIn('SettingsNavigationTest failed', receipt['detail'])

    def test_oneplus_job_uses_only_its_pinned_workflow_artifact_and_all_suite_results(self):
        import tempfile
        import json
        from unittest.mock import Mock
        profile = device_ci.target_config('oneplus8pro')
        manifest = {'sourceSha':'a'*40,'targetId':'oneplus8pro','applicationId':profile['applicationId'],'sha256':{}}
        calls=[]
        synced_directories=[]
        def github(*args):
            calls.append(args)
            if args[:2]==('run','download'):
                self.assertIn(root.resolve(),synced_directories)
                self.assertIn((root/'41').resolve(),synced_directories)
                return ''
            path=args[1]
            if path.endswith('/actions/workflows/oneplus-device.yml'):return json.dumps({'id':37})
            if '/actions/runs/' in path:return json.dumps({'head_sha':'a'*40,'workflow_id':37,'event':'push',
                'head_branch':'main','status':'completed','conclusion':'success','head_repository':{'full_name':poco_ci_worker.REPO}})
            if '/compare/' in path:return json.dumps({'status':'identical'})
            self.fail(f'unexpected workflow/artifact request {args}')
        def sign(device,artifacts,incoming,signer):
            signed=artifacts/'signed';signed.mkdir();(signed/'manifest.json').write_text(json.dumps(manifest));return signed,'c'*64
        results={**device_ci.suite_plan(34),'apiLevel':34,'results':[{'suite':x,'status':'success','tests':1} for x in device_ci.SUITES]}
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);args=SimpleNamespace(target='oneplus8pro',serial='2e7073f4',run_id=41,reports_dir=root,signer_dir=root/'signer',publish=True)
            device=Mock();device.preflight.return_value={'targetId':'oneplus8pro','apiLevel':34}
            import os,stat
            events=[];real_sync=os.fsync;real_replace=Path.replace
            def sync(fd):
                events.append('directory-sync' if stat.S_ISDIR(os.fstat(fd).st_mode) else 'file-sync');real_sync(fd)
            def replace(temp,target):
                events.append('replace');return real_replace(temp,target)
            real_directory_sync=device_ci.sync_directory
            def directory_sync(path):
                synced_directories.append(path);real_directory_sync(path)
            def publish(receipt,reports):
                events.append('publish');self.assertEqual(json.loads((reports/'receipt.json').read_text()),receipt)
            with patch.object(device_ci,'sync_directory',side_effect=directory_sync), \
                 patch.object(device_ci.os,'fsync',side_effect=sync),patch.object(Path,'replace',new=replace), \
                 patch.object(poco_ci_worker,'publish_receipt',side_effect=publish), \
                 patch.object(device_ci,'Device',return_value=device) as constructor,patch.object(poco_ci_worker,'gh',side_effect=github), \
                 patch.object(device_ci,'verify_artifacts',return_value=manifest),patch.object(poco_ci_worker,'sign_apks',side_effect=sign), \
                 patch.object(device_ci,'run_suites',return_value=results):
                self.assertEqual(poco_ci_worker.execute(args),0)
                constructor.assert_called_once_with('2e7073f4','oneplus8pro')
            receipt=json.loads((root/'41/receipt.json').read_text())
        download=next(x for x in calls if x[:2]==('run','download'))
        self.assertEqual(download[download.index('--name')+1],'oneplus-ci-apks-41')
        self.assertEqual(events[-4:],['file-sync','replace','directory-sync','publish'])
        self.assertTrue(events[:-4] and all(e=='directory-sync' for e in events[:-4]))
        self.assertEqual(receipt['context'],'device/oneplus8pro')
        self.assertEqual(receipt['incompatibleSuites'],[])
        self.assertEqual(receipt['suites'],list(device_ci.SUITES))
        self.assertEqual(len(receipt['suiteResults']['results']), 6)


class StableSignerTest(unittest.TestCase):
    def setUp(self):
        patcher=patch.object(device_ci,'validate_apk_manifests',return_value={})
        patcher.start();self.addCleanup(patcher.stop)

    def test_two_jobs_reuse_one_key_and_sign_both_apks_with_it(self):
        import tempfile
        from unittest.mock import Mock
        calls = []

        def tool(*args):
            calls.append(args)
            if args[0] == 'keytool':
                Path(args[args.index('-keystore') + 1]).write_bytes(b'fixed key')
            elif args[1] == 'sign':
                Path(args[args.index('--out') + 1]).write_bytes(b'signed APK')
            else:
                return 'Signer #1 certificate SHA-256 digest: ' + 'a' * 64 + '\n'
            return ''

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            signer = root / 'signer'
            device = Mock(); device.target_id = 'pocof3'; device.app_id = device_ci.APP_ID
            device.ci_package_installed.return_value = False
            with patch.object(poco_ci_worker, 'signing_command', side_effect=tool):
                for number in range(2):
                    artifacts = root / str(number)
                    artifacts.mkdir()
                    _, cert = poco_ci_worker.sign_apks(device, artifacts, {'applicationId': device_ci.APP_ID}, signer)
                    self.assertEqual(cert, 'a' * 64)
            self.assertEqual(sum(c[0] == 'keytool' for c in calls), 1)
            signs = [c for c in calls if c[1] == 'sign']
            self.assertEqual(len(signs), 4)
            self.assertEqual({c[c.index('--ks') + 1] for c in signs}, {str(signer / 'debug.keystore')})
            device.ci_package_installed.assert_called_once_with()

    def test_existing_ci_app_with_lost_key_is_refused_without_key_generation(self):
        import tempfile
        from unittest.mock import Mock
        with tempfile.TemporaryDirectory() as directory:
            device = Mock(); device.target_id = 'pocof3'; device.app_id = device_ci.APP_ID
            device.ci_package_installed.return_value = True
            with patch.object(poco_ci_worker, 'signing_command') as tool:
                with self.assertRaisesRegex(device_ci.DeviceError, 'signer is missing'):
                    poco_ci_worker.sign_apks(device, Path(directory), {'applicationId': device_ci.APP_ID}, Path(directory) / 'signer')
                tool.assert_not_called()

    def test_oneplus_cannot_reuse_poco_signer_even_with_valid_oneplus_artifacts(self):
        import tempfile
        import json
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); (root/'debug.keystore').write_bytes(b'Poco key')
            (root/'signer-target.json').write_text(json.dumps({'targetId': 'pocof3', 'applicationId': device_ci.APP_ID}))
            device = device_ci.Device('2e7073f4', 'oneplus8pro')
            manifest = {'targetId': 'oneplus8pro', 'applicationId': device.app_id}
            with patch.object(poco_ci_worker, 'signing_command', side_effect=lambda *args: self.fail('wrong-target key reached signing')) as tool:
                with self.assertRaisesRegex(device_ci.DeviceError, 'another or unrecorded target'):
                    poco_ci_worker.sign_apks(device, root, manifest, root)
                tool.assert_not_called()
            self.assertEqual((root/'debug.keystore').read_bytes(), b'Poco key')


class ReceiptPublicationTest(unittest.TestCase):
    def test_oneplus_receipt_cannot_publish_the_poco_context(self):
        import tempfile
        with tempfile.TemporaryDirectory() as directory:
            receipt = {'targetId':'oneplus8pro','context':'device/poco-f3'}
            with patch.object(poco_ci_worker, 'gh') as github:
                with self.assertRaisesRegex(device_ci.DeviceError, 'context'):
                    poco_ci_worker.publish_receipt(receipt, Path(directory))
                github.assert_not_called()

    def test_lost_status_response_reuses_existing_comment_and_never_repeats_ui(self):
        import json
        import tempfile
        with tempfile.TemporaryDirectory() as directory:
            reports = Path(directory)
            receipt = {'runId': 101, 'sourceSha': 'a' * 40, 'state': 'success', 'detail': 'passed'}
            comment = {'html_url': 'https://github.com/Samuel-Ku/slukhayka/commit/a#commitcomment-1',
                       'user': {'login': 'owner'}}
            created = []

            def github(*args):
                if args == ('api', 'user'):
                    return json.dumps({'login': 'owner'})
                if '--slurp' in args:
                    return json.dumps([[comment] if created else []])
                if '/statuses/' in args[3]:
                    raise device_ci.DeviceError('status response lost')
                comment['body'] = next(value[5:] for value in args if value.startswith('body='))
                created.append(comment['body'])
                return json.dumps(comment)

            with patch.object(poco_ci_worker, 'gh', side_effect=github):
                with self.assertRaisesRegex(device_ci.DeviceError, 'status response lost'):
                    poco_ci_worker.publish_receipt(receipt, reports)
                with self.assertRaisesRegex(device_ci.DeviceError, 'status response lost'):
                    poco_ci_worker.publish_receipt(receipt, reports)
            self.assertEqual(len(created), 1)

    def test_completed_publication_is_not_sent_twice(self):
        import json
        import tempfile
        with tempfile.TemporaryDirectory() as directory:
            reports = Path(directory)
            receipt = {'runId': 101, 'sourceSha': 'a' * 40, 'state': 'success', 'detail': 'passed'}
            replies = [json.dumps({'login': 'owner'}), '[[]]',
                       json.dumps({'html_url': 'https://github.com/receipt'}), '{}']
            with patch.object(poco_ci_worker, 'gh', side_effect=replies * 2) as github:
                poco_ci_worker.publish_receipt(receipt, reports)
                self.assertEqual(github.call_count, 4)
                poco_ci_worker.publish_receipt(receipt, reports)
                self.assertEqual(github.call_count, 4)

    def test_marker_from_other_author_does_not_replace_own_evidence(self):
        import json
        import tempfile
        with tempfile.TemporaryDirectory() as directory:
            reports = Path(directory)
            receipt = {'runId': 101, 'sourceSha': 'a' * 40, 'state': 'success', 'detail': 'passed'}
            replies = [json.dumps({'login': 'owner'}), json.dumps([[{
                'body': '<!-- android-device-ci:pocof3:101 -->fake', 'user': {'login': 'other'}, 'html_url': 'fake'}]]),
                json.dumps({'html_url': 'own-receipt'}), '{}']
            with patch.object(poco_ci_worker, 'gh', side_effect=replies) as github:
                poco_ci_worker.publish_receipt(receipt, reports)
                self.assertIn('POST', github.call_args_list[2].args)


if __name__ == '__main__':
    unittest.main()
