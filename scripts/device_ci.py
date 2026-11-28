#!/usr/bin/env python3
"""Run prebuilt, trusted CI APKs only on the dedicated Poco F3.

No Gradle, uninstall, ADB-server restart, device settings or permission bypass.
The default command is a preflight; --artifacts-dir explicitly opts into a run.
"""
import argparse
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

APP_ID = 'com.slukhayka.audiobooks.ci.pocof3'
APK_NAMES = ('app-debug.apk', 'app-debug-androidTest.apk')
SUITES = (
    'com.slukhayka.audiobooks.accessibility.MainActivityAccessibilityTest',
    'com.slukhayka.audiobooks.audio.AudioPlaybackEspressoTest',
    'com.slukhayka.audiobooks.accessibility.UiSurfaceAuditTest',
    'com.slukhayka.audiobooks.accessibility.SettingsNavigationTest',
    'com.slukhayka.audiobooks.accessibility.BottomBarLargeTextLayoutTest',
)


# This existing tracer uses Compose accessibility checks available from API 34.
SUITE_MIN_SDK = {SUITES[0]: 34}


class DeviceError(Exception):
    pass


class Device:
    def __init__(self, serial):
        if not serial or serial.startswith('-') or any(c.isspace() for c in serial):
            raise DeviceError('an explicit ADB serial is required')
        self.serial = serial

    def adb(self, *args, timeout=20):
        try:
            result = subprocess.run(['adb', '-s', self.serial, *args], text=True,
                                    capture_output=True, timeout=timeout, check=False)
        except subprocess.TimeoutExpired as error:
            raise DeviceError(f'adb {args[0]} timed out after {timeout}s') from error
        except OSError as error:
            raise DeviceError(f'adb unavailable: {error}') from error
        output = (result.stdout + result.stderr).strip()
        if result.returncode:
            raise DeviceError(f'adb {args[0]} failed: {output}')
        return output

    def preflight(self):
        if self.adb('get-state') != 'device':
            raise DeviceError('Poco is not in ADB device state')
        model = self.adb('shell', 'getprop', 'ro.product.model')
        if model != 'M2012K11AG':
            raise DeviceError(f'wrong device model: {model}; expected Poco F3 M2012K11AG')
        product = self.adb('shell', 'getprop', 'ro.product.device')
        if product != 'alioth':
            raise DeviceError(f'wrong device product: {product}; expected alioth')
        if self.adb('shell', 'getprop', 'sys.boot_completed') != '1':
            raise DeviceError('Poco boot is incomplete')
        raw_api = self.adb('shell', 'getprop', 'ro.build.version.sdk')
        if not re.fullmatch(r'[0-9]+', raw_api) or int(raw_api) < 24:
            raise DeviceError(f'unsupported Android API: {raw_api}')
        return {'serial': self.serial, 'model': model, 'product': product, 'apiLevel': int(raw_api)}

    def input_diagnostic(self):
        # Some app-local instrumentation works even when shell input is denied.
        # This diagnostic describes the system-gesture capability, not readiness.
        output = self.adb('shell', 'input', 'keyevent', 'KEYCODE_UNKNOWN')
        return {'systemInputAvailable': not output, 'detail': output}

    def ci_package_installed(self):
        # `pm path` uses exit 1 for an absent package on MIUI. A successful
        # exact package-list query distinguishes absence from ADB failure.
        output = self.adb('shell', 'pm', 'list', 'packages', '--user', 'current', APP_ID)
        lines = output.splitlines()
        if any(not line.startswith('package:') for line in lines):
            raise DeviceError(f'could not determine CI package presence: {output}')
        return f'package:{APP_ID}' in lines


def suite_plan(api_level):
    if isinstance(api_level, bool) or not isinstance(api_level, int) or api_level < 24:
        raise DeviceError(f'unsupported Android API: {api_level}')
    applicable, incompatible = [], []
    for suite in SUITES:
        minimum = SUITE_MIN_SDK.get(suite, 24)
        if api_level >= minimum:
            applicable.append(suite)
        else:
            incompatible.append({'suite': suite, 'requiredMinSdk': minimum, 'deviceSdk': api_level,
                                 'reason': f'existing suite requires Android API {minimum}'})
    return {'applicable': applicable, 'incompatible': incompatible}


def verify_artifacts(directory):
    try:
        manifest = json.loads((directory / 'manifest.json').read_text())
        if manifest['applicationId'] != APP_ID or not re.fullmatch(r'[0-9a-f]{40}', manifest['sourceSha']):
            raise DeviceError('unexpected artifact applicationId or sourceSha')
        for name in APK_NAMES:
            with (directory / name).open('rb') as stream:
                actual = hashlib.file_digest(stream, 'sha256').hexdigest()
            if actual != manifest['sha256'][name]:
                raise DeviceError(f'artifact hash mismatch: {name}')
        return manifest
    except (OSError, ValueError, KeyError, TypeError) as error:
        raise DeviceError(f'invalid artifact manifest: {error}') from error


def require_test_success(output):
    verdict = re.search(r'^OK \(([1-9][0-9]*) tests?\)\s*$', output, re.MULTILINE)
    finished = re.search(r'^INSTRUMENTATION_CODE: -1\s*$', output, re.MULTILINE)
    if not verdict or not finished or re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|INSTRUMENTATION_STATUS_CODE: -[12]', output):
        raise DeviceError('instrumentation has no successful non-empty test verdict')
    return int(verdict.group(1))


def run_suites(device, directory, reports):
    manifest = verify_artifacts(directory)
    facts = device.preflight()
    reports.mkdir(parents=True, exist_ok=True)
    (reports / 'source.json').write_text(json.dumps({**facts, 'sourceSha': manifest['sourceSha']}, indent=2) + '\n')
    for name in APK_NAMES:
        output = device.adb('install', '-r', '-t', str(directory / name), timeout=45)
        if not re.search(r'^Success\s*$', output, re.MULTILINE):
            raise DeviceError(f'APK installation did not succeed: {output}')
    package = device.adb('shell', 'dumpsys', 'package', APP_ID)
    if 'android.permission.POST_NOTIFICATIONS: granted=true' not in package:
        raise DeviceError('CI notification permission needs normal per-app UI provisioning')
    plan = suite_plan(facts['apiLevel'])
    result = {**plan, 'apiLevel': facts['apiLevel'], 'results': []}
    result_path = reports / 'suite-results.json'
    result_path.write_text(json.dumps(result, indent=2) + '\n')
    failed = []
    try:
        for suite in plan['applicable']:
            log = reports / f'{suite.rsplit(".", 1)[-1]}.log'
            entry = {'suite': suite, 'status': 'failure'}
            try:
                output = device.adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', suite,
                                    f'{APP_ID}.test/com.slukhayka.audiobooks.IsolatedDatabaseTestRunner', timeout=600)
                log.write_text(output + '\n')
                entry['tests'] = require_test_success(output)
                entry['status'] = 'success'
                print(f'PASS {suite}', flush=True)
            except DeviceError as error:
                with log.open('a') as stream:
                    stream.write(f'\nERROR: {error}\n')
                entry['error'] = str(error)
                failed.append(suite)
                print(f'FAIL {suite}: {error}', flush=True)
                device.adb('shell', 'am', 'force-stop', APP_ID)
            finally:
                result['results'].append(entry)
                result_path.write_text(json.dumps(result, indent=2) + '\n')
    finally:
        device.adb('shell', 'am', 'force-stop', APP_ID)
    if failed:
        raise DeviceError(f'{len(failed)} of {len(plan["applicable"])} applicable suites failed; reports: {reports}')
    return result


@contextmanager
def device_lock():
    # SSH and user-systemd may have different XDG_RUNTIME_DIR values. They
    # must still reserve the very same physical device with one lock.
    lock_path = Path.home() / '.local/state/slukhayka-poco-ci/device.lock'
    lock_path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    with os.fdopen(os.open(lock_path, os.O_CREAT | os.O_RDWR, 0o600), 'w') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise DeviceError('Poco F3 is reserved by another device job') from error
        yield


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--artifacts-dir', type=Path)
    parser.add_argument('--reports-dir', type=Path, default=Path('device-ci-reports'))
    args = parser.parse_args()
    try:
        with device_lock():
            device = Device(args.serial)
            if args.artifacts_dir:
                run_suites(device, args.artifacts_dir.resolve(), args.reports_dir.resolve())
            else:
                print(json.dumps(device.preflight()))
        return 0
    except (DeviceError, OSError) as error:
        print(f'BLOCKED: {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
