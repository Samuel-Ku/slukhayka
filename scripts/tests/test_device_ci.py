import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

MODULE = Path(__file__).resolve().parents[1] / 'device_ci.py'
spec = importlib.util.spec_from_file_location('device_ci', MODULE)
device_ci = importlib.util.module_from_spec(spec)
spec.loader.exec_module(device_ci)


class DeviceCiTest(unittest.TestCase):
    def test_successful_empty_package_list_means_first_provision(self):
        device = device_ci.Device('poco')
        with patch.object(device, 'adb', return_value='') as adb:
            self.assertFalse(device.ci_package_installed())
            adb.assert_called_once_with('shell', 'pm', 'list', 'packages', '--user', 'current', device_ci.APP_ID)

    def test_package_presence_uses_exact_id(self):
        device = device_ci.Device('poco')
        with patch.object(device, 'adb', return_value=f'package:{device_ci.APP_ID}.test'):
            self.assertFalse(device.ci_package_installed())
        with patch.object(device, 'adb', return_value=f'package:{device_ci.APP_ID}'):
            self.assertTrue(device.ci_package_installed())

    def test_unknown_package_service_response_is_not_absence(self):
        device = device_ci.Device('poco')
        with patch.object(device, 'adb', return_value='Error: package service unavailable'):
            with self.assertRaisesRegex(device_ci.DeviceError, 'presence'):
                device.ci_package_installed()
        with patch.object(device, 'adb', side_effect=device_ci.DeviceError('device offline')):
            with self.assertRaisesRegex(device_ci.DeviceError, 'device offline'):
                device.ci_package_installed()

    def test_device_ci_runs_the_existing_coverage_guard_suite_set(self):
        import re
        script = MODULE.parents[1] / '.github/scripts/run-accessibility-test.sh'
        existing = re.findall(r'^  (com\.slukhayka\.audiobooks\.[A-Za-z.]+)$', script.read_text(), re.MULTILINE)
        self.assertEqual(list(device_ci.SUITES), existing)

    def test_oneplus_has_exact_serial_model_and_product_pins(self):
        with self.assertRaisesRegex(device_ci.DeviceError, 'serial'):
            device_ci.Device('another-oneplus', 'oneplus8pro')
        for replies in [['device', 'M2012K11AG', 'OnePlus8Pro', '1', '34'], ['device', 'IN2023', 'wrong-product', '1', '34']]:
            device = device_ci.Device('2e7073f4', 'oneplus8pro')
            with patch.object(device, 'adb', side_effect=replies) as adb:
                with self.assertRaises(device_ci.DeviceError): device.preflight()
                self.assertTrue(all('install' not in call.args and 'input' not in call.args for call in adb.call_args_list))
        device = device_ci.Device('2e7073f4', 'oneplus8pro')
        with patch.object(device, 'adb', side_effect=['device', 'IN2023', 'OnePlus8Pro', '1', '34']):
            facts = device.preflight()
        self.assertEqual(facts['targetId'], 'oneplus8pro')
        self.assertEqual(device_ci.suite_plan(facts['apiLevel'])['applicable'], list(device_ci.SUITES))
        with self.assertRaisesRegex(device_ci.DeviceError, 'unknown'):
            device_ci.Device('2e7073f4', 'arbitrary-model')

    def test_oneplus_rejects_api_drift_before_install(self):
        for api in ['33', '35']:
            device=device_ci.Device('2e7073f4','oneplus8pro')
            with patch.object(device,'adb',side_effect=['device','IN2023','OnePlus8Pro','1',api]) as adb:
                with self.assertRaisesRegex(device_ci.DeviceError,'wrong Android API'): device.preflight()
                self.assertTrue(all('install' not in c.args for c in adb.call_args_list))

    def test_public_cli_cannot_install_caller_supplied_artifacts(self):
        import sys
        import contextlib
        import io
        with patch.object(sys,'argv',['device_ci.py','--serial','2e7073f4','--target','oneplus8pro','--artifacts-dir','/tmp/fake']), \
             patch.object(device_ci,'Device') as device,contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as error: device_ci.main()
            self.assertEqual(error.exception.code,2)
            device.assert_not_called()

    def test_artifact_target_cannot_select_a_different_phone_package(self):
        import hashlib
        import json
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in device_ci.APK_NAMES: (root/name).write_bytes(b'apk')
            manifest = {'sourceSha': 'a'*40, 'targetId': 'oneplus8pro',
                        'applicationId': device_ci.target_config('oneplus8pro')['applicationId'],
                        'sha256': {n: hashlib.sha256(b'apk').hexdigest() for n in device_ci.APK_NAMES}}
            (root/'manifest.json').write_text(json.dumps(manifest))
            self.assertEqual(device_ci.verify_artifacts(root, 'oneplus8pro')['targetId'], 'oneplus8pro')
            with self.assertRaises(device_ci.DeviceError): device_ci.verify_artifacts(root, 'pocof3')
            for key,value in [('targetId','pocof3'), ('applicationId',device_ci.APP_ID)]:
                changed={**manifest,key:value}; (root/'manifest.json').write_text(json.dumps(changed))
                with self.assertRaises(device_ci.DeviceError): device_ci.verify_artifacts(root, 'oneplus8pro')

    def test_poco_and_oneplus_have_separate_canonical_device_locks(self):
        with tempfile.TemporaryDirectory() as directory:
            with patch.object(Path, 'home', return_value=Path(directory)):
                with device_ci.device_lock('pocof3'):
                    with device_ci.device_lock('oneplus8pro'):
                        with self.assertRaises(device_ci.DeviceError):
                            with device_ci.device_lock('oneplus8pro'): pass

    def test_another_device_job_is_refused_without_waiting(self):
        with tempfile.TemporaryDirectory() as directory:
            with patch.object(Path, 'home', return_value=Path(directory)):
                with device_ci.device_lock():
                    with self.assertRaisesRegex(device_ci.DeviceError, 'reserved'):
                        with device_ci.device_lock():
                            self.fail('second device job entered the lock')

    def test_wrong_model_stops_before_input_or_install(self):
        calls = []

        def adb(*args, **kwargs):
            calls.append(args)
            return {'get-state': 'device', 'ro.product.model': 'IN2023',
                    'ro.product.device': 'alioth', 'sys.boot_completed': '1',
                    'KEYCODE_UNKNOWN': '', 'ro.build.version.sdk': '33'}[args[-1]]

        device = device_ci.Device('reserved-poco')
        with patch.object(device, 'adb', side_effect=adb):
            with self.assertRaisesRegex(device_ci.DeviceError, 'model'):
                device.preflight()
        self.assertEqual(calls, [('get-state',), ('shell', 'getprop', 'ro.product.model')])

    def test_miui_input_denial_is_a_diagnostic_not_blanket_readiness(self):
        device = device_ci.Device('poco')
        denied = 'java.lang.SecurityException: INJECT_EVENTS permission'
        with patch.object(device, 'adb', return_value=denied):
            self.assertEqual(device.input_diagnostic(), {'systemInputAvailable': False, 'detail': denied})

    def test_readonly_preflight_targets_one_serial_without_injecting_input(self):
        replies = ['device', 'M2012K11AG', 'alioth', '1', '33']
        completed = [subprocess.CompletedProcess([], 0, text, '') for text in replies]
        with patch.object(subprocess, 'run', side_effect=completed) as run:
            facts = device_ci.Device('poco').preflight()
        self.assertEqual(facts, {'model': 'M2012K11AG', 'product': 'alioth', 'serial': 'poco', 'apiLevel': 33, 'targetId': 'pocof3'})
        for call in run.call_args_list:
            self.assertEqual(call.args[0][:3], ['adb', '-s', 'poco'])
            self.assertNotIn('input', call.args[0])
        self.assertEqual(run.call_args.args[0][-1], 'ro.build.version.sdk')

    def test_api33_excludes_only_existing_api34_tracer_and_keeps_settings(self):
        plan = device_ci.suite_plan(33)
        self.assertEqual(plan['applicable'], list(device_ci.SUITES[1:]))
        self.assertEqual(plan['incompatible'], [{'suite': device_ci.SUITES[0], 'requiredMinSdk': 34,
                         'deviceSdk': 33, 'reason': 'existing suite requires Android API 34'}])
        source = MODULE.parents[1] / 'app/src/androidTest/java/com/slukhayka/audiobooks/accessibility/MainActivityAccessibilityTest.kt'
        self.assertIn('@SdkSuppress(minSdkVersion = 34)', source.read_text())

    def test_api34_runs_all_suites_and_invalid_api_is_not_applicability(self):
        self.assertEqual(device_ci.suite_plan(34), {'applicable': list(device_ci.SUITES), 'incompatible': []})
        for value in [0, 23, '33', True, None]:
            with self.subTest(value=value), self.assertRaises(device_ci.DeviceError):
                device_ci.suite_plan(value)

    def test_applicable_settings_failure_is_recorded_and_never_dropped(self):
        import json
        from unittest.mock import Mock
        device = Mock(); device.target_id = 'pocof3'; device.app_id = device_ci.APP_ID
        device.preflight.return_value = {'serial': 'poco', 'apiLevel': 33}
        attempted = []
        def adb(*args, **kwargs):
            if args[0] == 'install': return 'Success'
            if args[:3] == ('shell', 'dumpsys', 'package'):
                return 'android.permission.POST_NOTIFICATIONS: granted=true'
            if args[:3] == ('shell', 'am', 'instrument'):
                suite = args[args.index('class') + 1]; attempted.append(suite)
                if suite.endswith('SettingsNavigationTest'):
                    return 'FAILURES!!!\nTests run: 4, Failures: 4\nINSTRUMENTATION_CODE: -1\n'
                return 'OK (1 test)\nINSTRUMENTATION_CODE: -1\n'
            if args[:3] == ('shell', 'am', 'force-stop'): return ''
            self.fail(f'unexpected device operation: {args}')
        device.adb.side_effect = adb
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with patch.object(device_ci, 'verify_artifacts', return_value={'sourceSha': 'a' * 40}), \
                 patch.object(device_ci, 'validate_apk_manifests', return_value={}):
                with self.assertRaisesRegex(device_ci.DeviceError, '1 of 5 applicable'):
                    device_ci.run_suites(device, root, root / 'reports')
            receipt = json.loads((root / 'reports/suite-results.json').read_text())
        self.assertEqual(attempted, list(device_ci.SUITES[1:]))
        self.assertEqual([x['status'] for x in receipt['results']], ['success', 'success', 'failure', 'success', 'success'])
        self.assertEqual(receipt['incompatible'][0]['suite'], device_ci.SUITES[0])
        self.assertEqual(receipt['results'][2]['suite'], device_ci.SUITES[3])
        self.assertEqual(receipt['results'][0]['tests'], 1)

    def test_adb_nonzero_is_a_failure(self):
        result = subprocess.CompletedProcess([], 1, '', 'device offline')
        with patch.object(subprocess, 'run', return_value=result):
            with self.assertRaisesRegex(device_ci.DeviceError, 'device offline'):
                device_ci.Device('poco').adb('get-state')

    def test_timeout_has_explicit_infrastructure_result(self):
        with patch.object(subprocess, 'run', side_effect=subprocess.TimeoutExpired('adb', 20)):
            with self.assertRaisesRegex(device_ci.DeviceError, 'timed out'):
                device_ci.Device('poco').adb('get-state')

    def test_instrumentation_transport_exit_zero_does_not_mean_tests_passed(self):
        failed = 'INSTRUMENTATION_STATUS_CODE: -2\nFAILURES!!!\nTests run: 1, Failures: 1\nINSTRUMENTATION_CODE: -1\n'
        with self.assertRaisesRegex(device_ci.DeviceError, 'test verdict'):
            device_ci.require_test_success(failed)

    def test_interrupted_suite_stops_only_the_ci_application(self):
        from unittest.mock import Mock
        device = Mock(); device.target_id = 'pocof3'; device.app_id = device_ci.APP_ID
        device.preflight.return_value = {'serial': 'poco', 'apiLevel': 33}
        device.adb.side_effect = ['Success', 'Success', 'android.permission.POST_NOTIFICATIONS: granted=true', KeyboardInterrupt(), '']
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with patch.object(device_ci, 'verify_artifacts', return_value={'sourceSha': 'a' * 40}), \
                 patch.object(device_ci, 'validate_apk_manifests', return_value={}):
                with self.assertRaises(KeyboardInterrupt):
                    device_ci.run_suites(device, root, root / 'reports')
        self.assertEqual(device.adb.call_args.args, ('shell', 'am', 'force-stop', device_ci.APP_ID))

    def test_zero_test_run_is_not_pass(self):
        with self.assertRaises(device_ci.DeviceError):
            device_ci.require_test_success('OK (0 tests)\nINSTRUMENTATION_CODE: -1\n')

    def test_runner_crash_is_not_pass(self):
        with self.assertRaises(device_ci.DeviceError):
            device_ci.require_test_success('INSTRUMENTATION_RESULT: shortMsg=Process crashed.\nINSTRUMENTATION_CODE: 0\n')

    def test_complete_positive_test_verdict_is_accepted(self):
        device_ci.require_test_success('INSTRUMENTATION_RESULT: stream=\nTime: 4\nOK (2 tests)\nINSTRUMENTATION_CODE: -1\n')

    def test_partial_output_is_not_a_finished_run(self):
        with self.assertRaises(device_ci.DeviceError):
            device_ci.require_test_success('OK (2 tests)\n')

    def test_artifact_hash_mismatch_stops_before_adb(self):
        import json
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in device_ci.APK_NAMES:
                (root / name).write_bytes(b'apk')
            (root / 'manifest.json').write_text(json.dumps({
                'sourceSha': 'a' * 40,
                'applicationId': device_ci.APP_ID,
                'sha256': {name: '0' * 64 for name in device_ci.APK_NAMES},
            }))
            with self.assertRaisesRegex(device_ci.DeviceError, 'hash'):
                device_ci.verify_artifacts(root)


class ApkManifestBoundaryTest(unittest.TestCase):
    def setUp(self):
        self.app_id=device_ci.target_config('oneplus8pro')['applicationId']
        self.tree=(MODULE.parent/'tests/fixtures/device-ci/tests/oneplus-test-manifest.txt').read_text()

    def replies(self,tree=None,app=None,test=None):
        return [subprocess.CompletedProcess([],0,text,'') for text in
                [app or self.app_id,test or self.app_id+'.test',tree or self.tree]]

    def test_captured_real_aapt2_tree_proves_exact_package_runner_and_target(self):
        with patch.object(subprocess,'run',side_effect=self.replies()) as run:
            actual=device_ci.validate_apk_manifests(Path('/artifacts'),'oneplus8pro')
        self.assertEqual(actual,{'applicationId':self.app_id,'testApplicationId':self.app_id+'.test',
            'runner':'com.slukhayka.audiobooks.IsolatedDatabaseTestRunner','targetPackage':self.app_id})
        self.assertEqual(run.call_args.args[0][1:],['dump','xmltree','/artifacts/app-debug-androidTest.apk','--file','AndroidManifest.xml'])

    def test_runner_target_and_multiple_instrumentations_are_rejected(self):
        bad=[self.tree.replace('com.slukhayka.audiobooks.IsolatedDatabaseTestRunner','other.Runner'),
             self.tree.replace('android:targetPackage(0x01010021)="'+self.app_id+'"','android:targetPackage(0x01010021)="com.slukhayka.audiobooks"'),
             self.tree+'\n      E: instrumentation (line=100)\n']
        for tree in bad:
            with self.subTest(tree=tree[-70:]),patch.object(subprocess,'run',side_effect=self.replies(tree=tree)):
                with self.assertRaises(device_ci.DeviceError):device_ci.validate_apk_manifests(Path('/artifacts'),'oneplus8pro')

    def test_matching_json_claims_cannot_install_an_apk_for_another_package(self):
        import hashlib,json
        from unittest.mock import Mock
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            for name in device_ci.APK_NAMES:(root/name).write_bytes(b'wrong APK bytes')
            manifest={'targetId':'oneplus8pro','applicationId':self.app_id,'sourceSha':'a'*40,
                'sha256':{n:hashlib.sha256(b'wrong APK bytes').hexdigest() for n in device_ci.APK_NAMES}}
            (root/'manifest.json').write_text(json.dumps(manifest))
            device=Mock();device.target_id='oneplus8pro';device.app_id=self.app_id
            device.preflight.side_effect=lambda: self.fail('invalid APK reached phone preflight')
            device.adb.side_effect=lambda *args,**kwargs:self.fail('invalid APK reached ADB')
            with patch.object(subprocess,'run',side_effect=self.replies(app='com.slukhayka.audiobooks')):
                with self.assertRaisesRegex(device_ci.DeviceError,'actual APK package'):device_ci.run_suites(device,root,root/'reports')
            device.adb.assert_not_called();device.preflight.assert_not_called()

    def test_wrong_actual_apk_cannot_reach_key_generation_or_signing(self):
        import poco_ci_worker
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);device=device_ci.Device('2e7073f4','oneplus8pro')
            with patch.object(subprocess,'run',side_effect=self.replies(app='com.slukhayka.audiobooks')), \
                 patch.object(poco_ci_worker,'signing_command') as signer,patch.object(device,'adb',side_effect=lambda *args,**kwargs:self.fail('invalid APK reached ADB')) as adb:
                with self.assertRaisesRegex(poco_ci_worker.device_ci.DeviceError,'actual APK package'):
                    poco_ci_worker.sign_apks(device,root,{'targetId':'oneplus8pro','applicationId':self.app_id},root/'key')
                signer.assert_not_called();adb.assert_not_called()



class WorkflowAdmissionTest(unittest.TestCase):
    def setUp(self):
        import textwrap
        workflow = MODULE.parents[1] / '.github/workflows/oneplus-device.yml'
        raw = workflow.read_text().split('        run: |\n', 1)[1].split('\n\n', 1)[0]
        self.guard_script = textwrap.dedent(raw)

    def guard(self, ref, enabled):
        import os
        return subprocess.run(['bash', '-c', self.guard_script], capture_output=True, text=True,
                              env={**os.environ, 'GITHUB_REF': ref, 'DEVICE_ENABLED': enabled})

    def test_non_main_is_refused_before_any_checkout(self):
        result = self.guard('refs/heads/feature', 'true')
        self.assertEqual(result.returncode, 1)
        self.assertIn('only runs the reviewed main', result.stdout)

    def test_reviewed_enabled_main_is_admitted(self):
        self.assertEqual(self.guard('refs/heads/main', 'true').returncode, 0)


if __name__ == '__main__':
    unittest.main()
