#!/usr/bin/env python3
"""Read-only preflight and internal execution for pinned dedicated Android CI devices.

No Gradle, uninstall, ADB-server restart, device settings or permission bypass.
The public command is read-only. Installation belongs to the provenance-verifying worker.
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
    'com.slukhayka.audiobooks.accessibility.BookDetailRatingGestureTest',
)


# This existing tracer uses Compose accessibility checks available from API 34.
SUITE_MIN_SDK = {SUITES[0]: 34}


class DeviceError(Exception):
    pass


class Device:
    def __init__(self, serial, target_id='pocof3'):
        if not serial or serial.startswith('-') or any(c.isspace() for c in serial):
            raise DeviceError('an explicit ADB serial is required')
        self.profile = target_config(target_id)
        if self.profile['serial'] is not None and serial != self.profile['serial']:
            raise DeviceError('wrong dedicated device serial for selected target')
        self.serial = serial
        self.target_id = target_id
        self.app_id = self.profile['applicationId']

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
            raise DeviceError('device is not in ADB device state')
        model = self.adb('shell', 'getprop', 'ro.product.model')
        if model != self.profile['model']:
            raise DeviceError(f'wrong device model: {model}; expected {self.profile["model"]}')
        product = self.adb('shell', 'getprop', 'ro.product.device')
        if product != self.profile['product']:
            raise DeviceError(f'wrong device product: {product}; expected {self.profile["product"]}')
        if self.adb('shell', 'getprop', 'sys.boot_completed') != '1':
            raise DeviceError('device boot is incomplete')
        raw_api = self.adb('shell', 'getprop', 'ro.build.version.sdk')
        if not re.fullmatch(r'[0-9]+', raw_api) or int(raw_api) < 24:
            raise DeviceError(f'unsupported Android API: {raw_api}')
        if self.profile['apiLevel'] is not None and int(raw_api) != self.profile['apiLevel']:
            raise DeviceError(f'wrong Android API: {raw_api}; expected {self.profile["apiLevel"]}')
        return {'serial': self.serial, 'model': model, 'product': product, 'apiLevel': int(raw_api),
                'targetId': self.target_id}

    def input_diagnostic(self):
        # Some app-local instrumentation works even when shell input is denied.
        # This diagnostic describes the system-gesture capability, not readiness.
        output = self.adb('shell', 'input', 'keyevent', 'KEYCODE_UNKNOWN')
        return {'systemInputAvailable': not output, 'detail': output}

    def ci_package_installed(self):
        # `pm path` uses exit 1 for an absent package on MIUI. A successful
        # exact package-list query distinguishes absence from ADB failure.
        output = self.adb('shell', 'pm', 'list', 'packages', '--user', 'current', self.app_id)
        lines = output.splitlines()
        if any(not line.startswith('package:') for line in lines):
            raise DeviceError(f'could not determine CI package presence: {output}')
        return f'package:{self.app_id}' in lines


TARGETS = {
    'pocof3': {'model': 'M2012K11AG', 'product': 'alioth', 'serial': None, 'apiLevel': None,
               'applicationId': APP_ID, 'stateName': 'slukhayka-poco-ci',
               'workflow': 'poco-device.yml', 'artifactPrefix': 'poco-ci-apks', 'context': 'device/poco-f3'},
    'oneplus8pro': {'model': 'IN2023', 'product': 'OnePlus8Pro', 'serial': '2e7073f4', 'apiLevel': 34,
                   'applicationId': 'com.slukhayka.audiobooks.ci.oneplus8pro',
                   'stateName': 'slukhayka-oneplus-ci', 'workflow': 'oneplus-device.yml',
                   'artifactPrefix': 'oneplus-ci-apks', 'context': 'device/oneplus8pro'},
}


def target_config(target_id):
    if target_id not in TARGETS:
        raise DeviceError(f'unknown dedicated CI target: {target_id}')
    return dict(TARGETS[target_id])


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


def verify_artifacts(directory, target_id='pocof3'):
    profile = target_config(target_id)
    try:
        manifest = json.loads((directory / 'manifest.json').read_text())
        if (manifest.get('targetId', 'pocof3') != target_id
                or manifest['applicationId'] != profile['applicationId'] or not re.fullmatch(r'[0-9a-f]{40}', manifest['sourceSha'])):
            raise DeviceError('unexpected artifact applicationId or sourceSha')
        for name in APK_NAMES:
            with (directory / name).open('rb') as stream:
                actual = hashlib.file_digest(stream, 'sha256').hexdigest()
            if actual != manifest['sha256'][name]:
                raise DeviceError(f'artifact hash mismatch: {name}')
        return manifest
    except (OSError, ValueError, KeyError, TypeError) as error:
        raise DeviceError(f'invalid artifact manifest: {error}') from error


def validate_apk_manifests(directory, target_id):
    """Read APK bytes, independently of the artifact's JSON claims."""
    app_id = target_config(target_id)['applicationId']
    sdk = Path(os.environ.get('ANDROID_HOME', str(Path.home() / 'android-sdk')))
    tool = str(sdk / 'build-tools/36.0.0/aapt2')
    def dump(*args):
        try:
            result = subprocess.run([tool, 'dump', *args], capture_output=True, text=True, timeout=30)
        except (OSError, subprocess.TimeoutExpired) as error:
            raise DeviceError(f'APK manifest validation unavailable: {error}') from error
        if result.returncode:
            raise DeviceError(f'APK manifest validation failed: {result.stderr.strip()[:500]}')
        return result.stdout.strip()
    for name, expected in zip(APK_NAMES, [app_id, app_id + '.test']):
        if dump('packagename', str(directory / name)) != expected:
            raise DeviceError(f'actual APK package mismatch: {name}')
    tree = dump('xmltree', str(directory / APK_NAMES[1]), '--file', 'AndroidManifest.xml')
    lines = tree.splitlines()
    indexes = [i for i, line in enumerate(lines) if re.match(r'\s*E: instrumentation(?:\s|\()', line)]
    if len(indexes) != 1:
        raise DeviceError('test APK must declare exactly one instrumentation')
    index = indexes[0]
    indent = len(lines[index]) - len(lines[index].lstrip())
    attributes = {}
    for line in lines[index + 1:]:
        if re.match(r'\s*E:', line) and len(line) - len(line.lstrip()) <= indent:
            break
        match = re.search(r'A:\s+\S*android:(name|targetPackage)(?:\([^)]*\))?="([^"]+)"', line)
        if match:
            if match.group(1) in attributes:
                raise DeviceError('ambiguous test APK instrumentation')
            attributes[match.group(1)] = match.group(2)
    expected = {'name': 'com.slukhayka.audiobooks.IsolatedDatabaseTestRunner', 'targetPackage': app_id}
    if attributes != expected:
        raise DeviceError('actual APK instrumentation runner or target mismatch')
    return {'applicationId': app_id, 'testApplicationId': app_id + '.test',
            'runner': expected['name'], 'targetPackage': app_id}


def sync_directory(path):
    directory = os.open(path, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)


def durable_directory(path):
    path.mkdir(parents=True, exist_ok=True, mode=0o700)
    # Commit the entry in every ancestor too, including paths left visible by
    # an earlier process interruption before its parent directory was synced.
    for directory in [path, *path.parents]:
        sync_directory(directory)


def atomic_json(path, value):
    """Expose a complete synced JSON file, then sync its directory before returning."""
    temporary = path.with_suffix('.tmp')
    with temporary.open('w') as stream:
        stream.write(json.dumps(value, indent=2) + '\n')
        stream.flush()
        os.fsync(stream.fileno())
    temporary.replace(path)
    sync_directory(path.parent)


def require_test_success(output):
    verdict = re.search(r'^OK \(([1-9][0-9]*) tests?\)\s*$', output, re.MULTILINE)
    finished = re.search(r'^INSTRUMENTATION_CODE: -1\s*$', output, re.MULTILINE)
    if not verdict or not finished or re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|INSTRUMENTATION_STATUS_CODE: -[12]', output):
        raise DeviceError('instrumentation has no successful non-empty test verdict')
    return int(verdict.group(1))


def run_suites(device, directory, reports):
    manifest = verify_artifacts(directory, device.target_id)
    apk_facts = validate_apk_manifests(directory, device.target_id)
    app_id = device.app_id
    facts = device.preflight()
    reports.mkdir(parents=True, exist_ok=True)
    (reports / 'source.json').write_text(json.dumps({**facts, 'sourceSha': manifest['sourceSha'], 'apkManifests': apk_facts}, indent=2) + '\n')
    for name in APK_NAMES:
        output = device.adb('install', '-r', '-t', str(directory / name), timeout=45)
        if not re.search(r'^Success\s*$', output, re.MULTILINE):
            raise DeviceError(f'APK installation did not succeed: {output}')
    package = device.adb('shell', 'dumpsys', 'package', app_id)
    if 'android.permission.POST_NOTIFICATIONS: granted=true' not in package:
        raise DeviceError('CI notification permission needs normal per-app UI provisioning')
    plan = suite_plan(facts['apiLevel'])
    result = {**plan, 'apiLevel': facts['apiLevel'], 'apkManifests': apk_facts, 'results': []}
    result_path = reports / 'suite-results.json'
    result_path.write_text(json.dumps(result, indent=2) + '\n')
    failed = []
    try:
        for suite in plan['applicable']:
            log = reports / f'{suite.rsplit(".", 1)[-1]}.log'
            entry = {'suite': suite, 'status': 'failure'}
            try:
                output = device.adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', suite,
                                    f'{app_id}.test/com.slukhayka.audiobooks.IsolatedDatabaseTestRunner', timeout=600)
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
                device.adb('shell', 'am', 'force-stop', app_id)
            finally:
                result['results'].append(entry)
                result_path.write_text(json.dumps(result, indent=2) + '\n')
    finally:
        device.adb('shell', 'am', 'force-stop', app_id)
    if failed:
        raise DeviceError(f'{len(failed)} of {len(plan["applicable"])} applicable suites failed; reports: {reports}')
    return result


@contextmanager
def device_lock(target_id='pocof3'):
    # SSH and user-systemd may have different XDG_RUNTIME_DIR values. They
    # must still reserve the very same physical device with one lock.
    lock_path = Path.home() / '.local/state' / target_config(target_id)['stateName'] / 'device.lock'
    lock_path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    with os.fdopen(os.open(lock_path, os.O_CREAT | os.O_RDWR, 0o600), 'w') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise DeviceError(f'{target_id} is reserved by another device job') from error
        yield


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--target', choices=tuple(TARGETS), default='pocof3')
    args = parser.parse_args()
    try:
        with device_lock(args.target):
            device = Device(args.serial, args.target)
            print(json.dumps(device.preflight()))
        return 0
    except (DeviceError, OSError) as error:
        print(f'BLOCKED: {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
