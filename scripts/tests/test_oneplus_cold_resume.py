"""Host control flow only: no ADB, phone, build or network."""
from contextlib import nullcontext
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import oneplus_cold_resume as cold
sys.path.pop(0)

FIXTURE_ID = format(42, '016x')


class Future:
    def done(self):
        return False

    def result(self, timeout):
        return 'process killed'


class Pool:
    def __init__(self, **kwargs):
        pass

    def __enter__(self):
        return self

    def __exit__(self, *args):
        pass

    def submit(self, fn, phase):
        fn(phase)
        return Future()


class Device:
    app_id = cold.APP

    def __init__(self, verification=True, wrong_pid=False):
        self.calls = []
        self.stopped = False
        self.verification = verification
        self.wrong_pid = wrong_pid

    def adb(self, *args, **kwargs):
        self.calls.append(args)
        if args[:4] == ('shell', 'pm', 'list', 'packages'):
            return f'package:{cold.APP} uid:12345'
        if args[:2] == ('logcat', '-d'):
            return (f'armed id={FIXTURE_ID} positionMs=14000 pid=100 elapsedMs=20000\n'
                    f'verified id={FIXTURE_ID} savedMs=10000 resumedMs=10020 pid=101\n')
        if args[:3] == ('shell', 'am', 'instrument'):
            if 'verify' in args:
                if not self.verification:
                    raise cold.ci.DeviceError('verification failed')
                return 'OK (1 test)\nINSTRUMENTATION_CODE: -1'
            return 'process killed'
        if args[:3] == ('shell', 'am', 'force-stop'):
            self.stopped = True
            return ''
        if args == ('shell', 'pidof', cold.APP):
            return '999' if self.wrong_pid else '100'
        if args == ('shell', 'pidof ' + cold.APP + ' || true'):
            return ''
        if args == ('shell', 'cat', '/proc/uptime'):
            return '20.20 1.0'
        if args[:3] == ('shell', 'run-as', cold.APP):
            return ''
        raise AssertionError(args)


class ColdResumeHostTest(unittest.TestCase):
    def measure(self, device):
        with patch.object(cold, 'ThreadPoolExecutor', Pool):
            return cold.measure(device, FIXTURE_ID)

    def assert_cleanup(self, device):
        self.assertEqual(('shell', 'am', 'force-stop', cold.APP), device.calls[-2])
        removal = device.calls[-1]
        self.assertEqual(('shell', 'run-as', cold.APP, 'rm', '-f'), removal[:5])
        self.assertEqual({f'files/cold-resume-{FIXTURE_ID}.wav', f'files/cold-resume-{FIXTURE_ID}.pid',
                          *('databases/read4_audiobook_database_test_resume' + suffix
                            for suffix in ('', '-wal', '-shm', '-journal'))}, set(removal[5:]))
        self.assertNotIn('read4_audiobook_database', removal)

    def test_force_stop_precedes_cold_verify_and_cleanup_is_scratch_only(self):
        device = Device()
        result = self.measure(device)
        self.assertEqual(4210, result['lossUpperMs'])
        self.assertEqual((100, 101), (result['playPid'], result['verifyPid']))
        verify_index = next(i for i, call in enumerate(device.calls) if 'verify' in call)
        stop_index = device.calls.index(('shell', 'am', 'force-stop', cold.APP))
        self.assertLess(stop_index, verify_index)
        for call in device.calls:
            if 'instrument' in call:
                self.assertIn(cold.METHOD, call)
                self.assertIn(FIXTURE_ID, call)
        self.assert_cleanup(device)

    def test_failed_verify_still_force_stops_and_cleans(self):
        device = Device(verification=False)
        with self.assertRaisesRegex(cold.ci.DeviceError, 'verification failed'):
            self.measure(device)
        self.assert_cleanup(device)

    def test_wrong_live_pid_rejects_before_verification_and_cleans(self):
        device = Device(wrong_pid=True)
        with self.assertRaisesRegex(cold.ci.DeviceError, 'Wrong playing PID'):
            self.measure(device)
        self.assertFalse(any('verify' in call for call in device.calls))
        self.assert_cleanup(device)

    def test_wrong_package_receipt_is_rejected_without_device_action(self):
        device = Device()
        with self.assertRaises(cold.ci.DeviceError):
            cold.verify_build(device, dict(targetId='pocof3', state='success', runId=1, sourceSha='a'*40), 1)
        self.assertEqual([], device.calls)

    def test_invalid_run_id_rejects_before_lock_or_adb(self):
        with patch.object(cold.ci, 'device_lock') as lock:
            for run_id in (0, -1, True, '1'):
                with self.subTest(run_id=run_id), self.assertRaises(cold.ci.DeviceError):
                    cold.run(run_id)
            lock.assert_not_called()

    def test_loss_boundary_is_enforced_after_postrun_build_verification(self):
        for loss in (-1, 0, 5000, 5001):
            with self.subTest(loss=loss), tempfile.TemporaryDirectory() as home:
                root = Path(home)/'.local/state/fixture/reports/1'
                root.mkdir(parents=True)
                receipt = dict(targetId=cold.TARGET, runId=1, sourceSha='a'*40, deviceApkSha256={})
                (root/'receipt.json').write_text(json.dumps(receipt))
                device = unittest.mock.Mock(profile={'stateName': 'fixture'})
                with patch.object(cold.Path, 'home', return_value=Path(home)), \
                     patch.object(cold.ci, 'device_lock', return_value=nullcontext()), \
                     patch.object(cold.ci, 'Device', return_value=device) as factory, \
                     patch.object(cold, 'verify_build') as verify, \
                     patch.object(cold, 'measure', return_value={'lossUpperMs': loss}), \
                     patch('sys.stdout', new=io.StringIO()):
                    if loss in (0, 5000):
                        cold.run(1)
                    else:
                        with self.assertRaisesRegex(cold.ci.DeviceError, 'five seconds'):
                            cold.run(1)
                    factory.assert_called_once_with('2e7073f4', cold.TARGET)
                    self.assertEqual(2, verify.call_count)
