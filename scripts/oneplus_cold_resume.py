"""Measure progress lost on process death using an already installed OnePlus CI build."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
import json
from pathlib import Path
import re
import secrets
import time

import device_ci as ci

TARGET = 'oneplus8pro'
APP = 'com.slukhayka.audiobooks.ci.oneplus8pro'
METHOD = 'com.slukhayka.audiobooks.audio.ColdResumeTest#survivesProcessDeath'


def check(ok, message):
    if not ok:
        raise ci.DeviceError(message)


def verify_build(device, receipt, run_id):
    check(device.app_id == APP and receipt['targetId'] == TARGET and receipt['state'] == 'success'
          and run_id == receipt['runId'] and re.fullmatch('[0-9a-f]{40}', receipt['sourceSha']),
          'Expected a successful OnePlus CI receipt for this run')
    check(device.adb('shell', 'wm', 'user-rotation') == 'lock 0', 'Portrait lock required')
    for name, suffix in zip(ci.APK_NAMES, ('', '.test')):
        path = device.adb('shell', 'pm', 'path', APP + suffix).removeprefix('package:')
        check(re.fullmatch(r'/data/app/[\w.+=~/-]+/base\.apk', path), 'Unexpected package path')
        digest = device.adb('shell', 'sha256sum', path).split()[0]
        check(re.fullmatch('[0-9a-f]{64}', digest) and digest == receipt['deviceApkSha256'][name],
              f'Installed {name} differs from device receipt')


def measure(device, token):
    def instrument(phase):
        return device.adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', METHOD,
                          '-e', 'coldResumePhase', phase, '-e', 'coldResumeId', token,
                          APP + '.test/com.slukhayka.audiobooks.IsolatedDatabaseTestRunner', timeout=85)

    packages = device.adb('shell', 'pm', 'list', 'packages', '-U', APP)
    uid = re.search(rf'^package:{re.escape(APP)} uid:(\d+)$', packages, re.M)
    check(uid, 'Missing CI package UID')

    def last(pattern):
        logs = device.adb('logcat', '-d', '--uid=' + uid[1], '-v', 'raw', '-s', 'ColdResume:I', '*:S')
        matches = re.findall(pattern, logs, re.M)
        return tuple(map(int, matches[-1])) if matches else None

    armed = rf'^armed id={token} positionMs=(\d+) pid=(\d+) elapsedMs=(\d+)$'
    with ThreadPoolExecutor(max_workers=1) as pool:
        play = pool.submit(instrument, 'play')
        try:
            deadline = time.monotonic() + 45
            while not (sample := last(armed)):
                check(not play.done() and time.monotonic() < deadline, 'Missing playing sample')
                time.sleep(.2)
            pid = sample[1]
            check(device.adb('shell', 'pidof', APP) == str(pid) and not play.done(), 'Wrong playing PID')
            device.adb('shell', 'am', 'force-stop', APP)
            check(not device.adb('shell', 'pidof ' + APP + ' || true'), 'Process survived force-stop')
            # /proc/uptime truncates CLOCK_BOOTTIME to hundredths of a second.
            upper = int(Decimal(device.adb('shell', 'cat', '/proc/uptime').split()[0]) * 1000) + 10
            position, observed_pid, sampled = last(armed)
            check(pid == observed_pid and position >= 10000 and sampled <= upper, 'Invalid last sample')
            play.result(timeout=15)
            check(ci.require_test_success(instrument('verify')) == 1, 'Expected exactly one verification')
            verified = last(rf'^verified id={token} savedMs=(\d+) resumedMs=(\d+) pid=(\d+)$')
            check(verified, 'Missing verification sample')
            saved, resumed, new_pid = verified
            check(new_pid != pid and saved >= 5000 and saved - 2000 <= resumed <= saved + 5000,
                  'Invalid recovery evidence')
            return dict(id=token, playPid=pid, verifyPid=new_pid, lastMs=position, sampledMs=sampled,
                        stoppedByMs=upper, savedMs=saved, resumedMs=resumed,
                        lossUpperMs=position + upper - sampled - saved)
        finally:
            device.adb('shell', 'am', 'force-stop', APP)
            db = 'databases/read4_audiobook_database_test_resume'
            device.adb('shell', 'run-as', APP, 'rm', '-f', 'files/cold-resume-' + token + '.wav',
                       'files/cold-resume-' + token + '.pid', db, db + '-wal', db + '-shm', db + '-journal')


def run(run_id):
    check(type(run_id) is int and run_id > 0, 'Invalid run ID')
    with ci.device_lock(TARGET):
        device = ci.Device('2e7073f4', TARGET)
        device.preflight()
        root = Path.home() / '.local/state' / device.profile['stateName'] / 'reports' / str(run_id)
        receipt = json.loads((root / 'receipt.json').read_text())
        verify_build(device, receipt, run_id)
        result = measure(device, secrets.token_hex(8))
        verify_build(device, receipt, run_id)
        result.update({k: receipt[k] for k in ('targetId', 'runId', 'sourceSha', 'deviceApkSha256')})
        print(json.dumps(result, sort_keys=True))
        check(0 <= result['lossUpperMs'] <= 5000, 'Could not establish loss within five seconds')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run-id', type=int, required=True)
    run(parser.parse_args().run_id)
