#!/usr/bin/env python3
"""Execute one trusted, completed hosted build on a pinned device, using fixed local code.

No self-hosted Actions runner, downloaded script execution or arbitrary refs.
GitHub writes require the explicit --publish flag and existing gh authorization.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

import device_ci

REPO = 'Samuel-Ku/slukhayka'


def signing_command(*args):
    try:
        result = subprocess.run(list(args), capture_output=True, text=True, timeout=120, check=False)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise device_ci.DeviceError(f'CI signing tool unavailable: {error}') from error
    if result.returncode:
        raise device_ci.DeviceError(f'CI signing failed: {result.stderr.strip()}')
    return result.stdout


def sign_apks(device, artifacts, manifest, signer_dir):
    # A fresh hosted runner has a fresh AGP debug key. Keep one device-local
    # test-only signer across jobs so updates never require uninstalling data.
    profile = device_ci.target_config(device.target_id)
    expected_identity = {'targetId': device.target_id, 'applicationId': profile['applicationId']}
    if manifest.get('targetId', 'pocof3') != device.target_id or manifest.get('applicationId') != profile['applicationId']:
        raise device_ci.DeviceError('CI signer target differs from verified artifacts')
    keystore = signer_dir / 'debug.keystore'
    identity_path = signer_dir / 'signer-target.json'
    if keystore.exists():
        if not identity_path.exists() or json.loads(identity_path.read_text()) != expected_identity:
            raise device_ci.DeviceError('existing CI signer belongs to another or unrecorded target')
    device_ci.validate_apk_manifests(artifacts, device.target_id)
    if not keystore.exists():
        if identity_path.exists():
            raise device_ci.DeviceError('CI signer metadata exists but its key is missing; inspect state')
        if device.ci_package_installed():
            raise device_ci.DeviceError('CI package exists but its stable signer is missing; restore the signer')
        signer_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
        previous_umask = os.umask(0o077)
        try:
            signing_command('keytool', '-genkeypair', '-keystore', str(keystore),
                            '-storepass', 'android', '-keypass', 'android', '-alias', 'androiddebugkey',
                            '-dname', f'CN=Slukhayka {device.target_id} CI,O=Android,C=US', '-keyalg', 'RSA',
                            '-keysize', '2048', '-validity', '3650')
        finally:
            os.umask(previous_umask)
        keystore.chmod(0o600)
        with identity_path.open('x') as stream:
            stream.write(json.dumps(expected_identity) + '\n')
            stream.flush()
            os.fsync(stream.fileno())
        identity_path.chmod(0o600)
    sdk = Path(os.environ.get('ANDROID_HOME', str(Path.home() / 'android-sdk')))
    apksigner = os.environ.get('SLUKHAYKA_CI_APKSIGNER', str(sdk / 'build-tools/36.0.0/apksigner'))
    signed = artifacts / 'signed'
    signed.mkdir()
    certs, hashes = [], {}
    for name in device_ci.APK_NAMES:
        target = signed / name
        signing_command(apksigner, 'sign', '--ks', str(keystore), '--ks-key-alias', 'androiddebugkey',
                        '--ks-pass', 'pass:android', '--key-pass', 'pass:android',
                        '--out', str(target), str(artifacts / name))
        output = signing_command(apksigner, 'verify', '--print-certs', str(target))
        match = re.search(r'^Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})$', output, re.MULTILINE)
        if not match:
            raise device_ci.DeviceError('signed APK has no verified signer certificate')
        certs.append(match.group(1))
        with target.open('rb') as stream:
            hashes[name] = hashlib.file_digest(stream, 'sha256').hexdigest()
    if len(set(certs)) != 1:
        raise device_ci.DeviceError('CI application and test APK signers differ')
    (signed / 'manifest.json').write_text(json.dumps({**manifest, 'sha256': hashes}) + '\n')
    return signed, certs[0]


def gh(*args):
    try:
        result = subprocess.run(['gh', *args], capture_output=True, text=True, timeout=120, check=False)
    except (OSError, subprocess.TimeoutExpired) as error:
        raise device_ci.DeviceError(f'GitHub command unavailable: {error}') from error
    if result.returncode:
        raise device_ci.DeviceError(f'GitHub command failed: {result.stderr.strip()}')
    return result.stdout


def trusted_run(run, workflow_id, comparison):
    sha = run.get('head_sha', '')
    if (run.get('workflow_id') != workflow_id or run.get('event') not in ('push', 'workflow_dispatch')
            or run.get('head_branch') != 'main' or run.get('status') != 'completed'
            or run.get('conclusion') != 'success'
            or (run.get('head_repository') or {}).get('full_name') != REPO
            or not re.fullmatch(r'[0-9a-f]{40}', sha)
            or comparison.get('status') not in ('identical', 'ahead')):
        raise device_ci.DeviceError('run is not a successful trusted main build of the dedicated device workflow')
    return sha



def publish_receipt(receipt, reports):
    profile = device_ci.target_config(receipt.get('targetId', 'pocof3'))
    if receipt.get('context', profile['context']) != profile['context']:
        raise device_ci.DeviceError('receipt context differs from its dedicated target')
    publication = reports / 'publication.json'
    if publication.exists():
        recorded = json.loads(publication.read_text())
        if (recorded.get('runId') == receipt['runId'] and recorded.get('sourceSha') == receipt['sourceSha']
                and recorded.get('state') == receipt['state'] and recorded.get('commentUrl')
                and recorded.get('targetId', 'pocof3') == receipt.get('targetId', 'pocof3')):
            device_ci.atomic_json(publication, recorded)
            return
        raise device_ci.DeviceError('publication record does not match the dedicated device receipt')
    sha, state, detail = receipt['sourceSha'], receipt['state'], receipt['detail']
    marker = f'<!-- android-device-ci:{receipt.get("targetId", "pocof3")}:{receipt["runId"]} -->'
    account = json.loads(gh('api', 'user'))['login']
    pages = json.loads(gh('api', '--paginate', '--slurp', f'repos/{REPO}/commits/{sha}/comments?per_page=100'))
    comments = [comment for page in pages for comment in page
                if (comment.get('body') or '').startswith(marker)
                and (comment.get('user') or {}).get('login') == account]
    logs = []
    for log in sorted(reports.glob('*.log')):
        logs.append(f'**{log.name}**\n```text\n{log.read_text()[-1800:]}\n```')
    body = (f'{marker}\n{receipt.get("targetId", "pocof3")} CI: **{state}**\n\n'
            f'Source: `{sha}`\nHosted run: https://github.com/{REPO}/actions/runs/{receipt["runId"]}\n\n'
            f'{detail}\n\n' + '\n\n'.join(logs))
    if len(comments) > 1:
        raise device_ci.DeviceError('multiple GitHub receipts for one device run; inspect before publishing')
    if comments:
        comment = comments[0]
        if comment['body'] != body:
            raise device_ci.DeviceError('GitHub receipt differs from the local result; inspect before publishing')
    else:
        comment = json.loads(gh('api', '--method', 'POST', f'repos/{REPO}/commits/{sha}/comments',
                                '-f', f'body={body}'))
    gh('api', '--method', 'POST', f'repos/{REPO}/statuses/{sha}',
       '-f', f'state={state}', '-f', f'context={profile["context"]}',
       '-f', f'description={receipt.get("targetId", "pocof3")}: {detail[:100]}', '-f', f'target_url={comment["html_url"]}')
    device_ci.atomic_json(publication, {'targetId': receipt.get('targetId', 'pocof3'),
                                       'runId': receipt['runId'], 'sourceSha': sha,
                                       'commentUrl': comment['html_url'], 'state': state})


def execute(args):
    # Read-only identity/boot/API facts fail fast, before network/downloads.
    target_id = getattr(args, 'target', 'pocof3')
    profile = device_ci.target_config(target_id)
    device = device_ci.Device(args.serial, target_id)
    facts = device.preflight()
    workflow = json.loads(gh('api', f'repos/{REPO}/actions/workflows/{profile["workflow"]}'))
    if getattr(args, 'workflow_id', workflow['id']) != workflow['id']:
        raise device_ci.DeviceError('pinned device workflow ID changed; review configuration')
    run = json.loads(gh('api', f'repos/{REPO}/actions/runs/{args.run_id}'))
    candidate_sha = run.get('head_sha', '')
    if not re.fullmatch(r'[0-9a-f]{40}', candidate_sha):
        raise device_ci.DeviceError('invalid source SHA in GitHub run')
    comparison = json.loads(gh('api', f'repos/{REPO}/compare/{candidate_sha}...main'))
    sha = trusted_run(run, workflow['id'], comparison)
    reports = args.reports_dir.resolve() / str(args.run_id)
    if reports.exists():
        raise device_ci.DeviceError(f'receipt directory already exists; inspect before retry: {reports}')
    device_ci.durable_directory(reports)
    plan = device_ci.suite_plan(facts['apiLevel'])
    state, detail = 'success', f'{len(plan["applicable"])} applicable instrumented suites passed'
    suite_results = None
    with tempfile.TemporaryDirectory(prefix='slukhayka-device-apks-') as temporary:
        artifacts = Path(temporary)
        gh('run', 'download', str(args.run_id), '--repo', REPO,
           '--name', f'{profile["artifactPrefix"]}-{args.run_id}', '--dir', str(artifacts))
        manifest = device_ci.verify_artifacts(artifacts, target_id)
        if manifest['sourceSha'] != sha:
            raise device_ci.DeviceError('artifact source SHA differs from the trusted hosted run')
        signed, certificate = sign_apks(device, artifacts, manifest, args.signer_dir)
        signed_hashes = json.loads((signed / 'manifest.json').read_text())['sha256']
        try:
            suite_results = device_ci.run_suites(device, signed, reports)
        except device_ci.DeviceError as error:
            state, detail = 'failure', str(error)
        result_path = reports / 'suite-results.json'
        if suite_results is None and result_path.exists():
            suite_results = json.loads(result_path.read_text())
    receipt = {'targetId': target_id, 'context': profile['context'], 'runId': args.run_id, 'sourceSha': sha, 'device': facts,
               'state': state, 'detail': detail, 'suites': plan['applicable'], 'incompatibleSuites': plan['incompatible'],
               'suiteResults': suite_results,
               'hostedApkSha256': manifest['sha256'], 'deviceApkSha256': signed_hashes,
               'deviceSignerSha256': certificate}
    device_ci.atomic_json(reports / 'receipt.json', receipt)
    if args.publish:
        publish_receipt(receipt, reports)
    print(json.dumps(receipt))
    return 0 if state == 'success' else 1

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run-id', required=True, type=int)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--target', choices=tuple(device_ci.TARGETS), default='pocof3')
    parser.add_argument('--reports-dir', required=True, type=Path)
    parser.add_argument('--signer-dir', type=Path,
                        default=None)
    parser.add_argument('--publish', action='store_true', help='publish the target-specific commit receipt and status')
    args = parser.parse_args()
    if args.signer_dir is None:
        args.signer_dir = Path.home() / '.local/state' / device_ci.target_config(args.target)['stateName']
    if args.run_id <= 0:
        parser.error('--run-id must be positive')
    try:
        with device_ci.device_lock(args.target):
            return execute(args)
    except (device_ci.DeviceError, OSError, ValueError, KeyError) as error:
        print(f'BLOCKED: {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
