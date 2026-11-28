#!/usr/bin/env python3
"""Consume at most one trusted main artifact per invocation; suitable for a timer.

The installed worker is fixed local code. Attempts survive crashes; an incomplete
attempt is blocked for inspection rather than silently running UI a second time.
"""
import argparse
import json
import os
from pathlib import Path
import re
import signal
import sys
from types import SimpleNamespace

import device_ci
import poco_ci_worker as worker

PAGE_SIZE = 100
MAX_PAGES = 10


def configuration(path, check=False):
    config = json.loads(path.read_text())
    if not isinstance(config.get('serial'), str) or not config['serial']:
        raise device_ci.DeviceError('configuration requires an explicit device serial')
    config.setdefault('targetId', 'pocof3')
    profile = device_ci.target_config(config['targetId'])
    if profile['serial'] is not None and config['serial'] != profile['serial']:
        raise device_ci.DeviceError('configuration serial differs from dedicated target')
    if check:
        return config
    if config.get('enabled') is not True:
        raise device_ci.DeviceError('device CI watcher is disabled; no jobs executed')
    if (type(config.get('workflowId')) is not int or config['workflowId'] <= 0
            or type(config.get('baselineRunId')) is not int or config['baselineRunId'] < 0
            or type(config.get('publish')) is not bool
            or not isinstance(config.get('stateDir'), str)):
        raise device_ci.DeviceError('configuration requires pinned workflowId, baselineRunId, stateDir and publish')
    return config


def successful_runs(workflow_id, baseline):
    found = []
    for page in range(1, MAX_PAGES + 1):
        data = json.loads(worker.gh('api', f'repos/{worker.REPO}/actions/workflows/{workflow_id}/runs'
                                   f'?branch=main&status=completed&per_page={PAGE_SIZE}&page={page}'))
        runs = data['workflow_runs']
        for run in runs:
            if (run['id'] > baseline and run.get('workflow_id') == workflow_id
                    and run.get('head_branch') == 'main' and run.get('event') in ('push', 'workflow_dispatch')
                    and run.get('status') == 'completed' and run.get('conclusion') == 'success'
                    and (run.get('head_repository') or {}).get('full_name') == worker.REPO
                    and re.fullmatch(r'[0-9a-f]{40}', run.get('head_sha', ''))):
                found.append(run)
        if len(runs) < PAGE_SIZE or any(run['id'] <= baseline for run in runs):
            return sorted(found, key=lambda run: run['id'])
    raise device_ci.DeviceError('device run backlog exceeds bounded scan; inspect baseline before continuing')


def save_attempt(path, value):
    temporary = path.with_suffix('.tmp')
    with temporary.open('w') as stream:
        stream.write(json.dumps(value, indent=2) + '\n')
        stream.flush()
        os.fsync(stream.fileno())
    temporary.replace(path)
    directory = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)


def resume_publication(config, attempts, reports):
    for path in sorted(attempts.glob('*.json')):
        attempt = json.loads(path.read_text())
        if attempt['state'] == 'complete':
            continue
        if attempt.get('targetId', 'pocof3') != config.get('targetId', 'pocof3'):
            raise device_ci.DeviceError('incomplete attempt belongs to another device target')
        if attempt['workflowId'] != config['workflowId']:
            raise device_ci.DeviceError('incomplete attempt belongs to another pinned workflow; inspect state')
        report_dir = reports / str(attempt['runId'])
        receipt_path = report_dir / 'receipt.json'
        if not receipt_path.exists():
            raise device_ci.DeviceError(f'incomplete device attempt {attempt["runId"]}; inspect before retrying UI')
        receipt = json.loads(receipt_path.read_text())
        if receipt.get('targetId', 'pocof3') != config.get('targetId', 'pocof3'):
            raise device_ci.DeviceError('receipt belongs to another device target')
        if receipt.get('runId') != attempt['runId'] or receipt.get('sourceSha') != attempt['sourceSha']:
            raise device_ci.DeviceError('device receipt does not match its attempt')
        if config['publish']:
            worker.publish_receipt(receipt, report_dir)
        save_attempt(path, {**attempt, 'state': 'complete'})
        return True
    return False


def tick(config):
    target_id = config.get('targetId', 'pocof3')
    profile = device_ci.target_config(target_id)
    state = Path(config['stateDir']).expanduser().resolve()
    if target_id == 'oneplus8pro' and state != (Path.home() / '.local/state' / profile['stateName']).resolve():
        raise device_ci.DeviceError('OnePlus state must use its dedicated directory')
    attempts, reports = state / 'attempts', state / 'reports'
    attempts.mkdir(parents=True, exist_ok=True, mode=0o700)
    reports.mkdir(parents=True, exist_ok=True, mode=0o700)
    if resume_publication(config, attempts, reports):
        return 0
    device_ci.Device(config['serial'], target_id).preflight()
    workflow = json.loads(worker.gh('api', f'repos/{worker.REPO}/actions/workflows/{profile["workflow"]}'))
    if workflow['id'] != config['workflowId']:
        raise device_ci.DeviceError('pinned device workflow ID changed; review configuration')
    # Automatic jobs consume the oldest eligible run first. Completed claims
    # therefore form a durable frontier, keeping old processed history out of
    # the bounded scan. A rerun of an older hosted ID needs an explicit new job.
    baseline = config['baselineRunId']
    for path in attempts.glob('*.json'):
        attempt = json.loads(path.read_text())
        if (attempt['state'] == 'complete' and attempt['workflowId'] == config['workflowId']
                and attempt.get('targetId', 'pocof3') == target_id):
            baseline = max(baseline, attempt['runId'])
    candidates = successful_runs(config['workflowId'], baseline)
    for run in candidates:
        attempt_path = attempts / f'{run["id"]}.json'
        if attempt_path.exists() or (reports / str(run['id'])).exists():
            continue
        comparison = json.loads(worker.gh('api', f'repos/{worker.REPO}/compare/{run["head_sha"]}...main'))
        sha = worker.trusted_run(run, config['workflowId'], comparison)
        attempt = {'targetId': target_id, 'runId': run['id'], 'workflowId': config['workflowId'], 'sourceSha': sha, 'state': 'started'}
        # The shared device lock serializes automatic and manual workers. This
        # durable claim is written before any installation or instrumentation.
        save_attempt(attempt_path, attempt)
        args = SimpleNamespace(target=target_id, serial=config['serial'], run_id=run['id'], workflow_id=config['workflowId'],
                               reports_dir=reports, signer_dir=state, publish=config['publish'])
        try:
            result = worker.execute(args)
        except BaseException as error:
            save_attempt(attempt_path, {**attempt, 'state': 'blocked', 'detail': str(error)})
            raise
        save_attempt(attempt_path, {**attempt, 'state': 'complete'})
        return result
    print(json.dumps({'state': 'idle', 'workflowId': config['workflowId']}))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config', required=True, type=Path)
    parser.add_argument('--check', action='store_true', help='read-only device readiness; never query or execute CI jobs')
    args = parser.parse_args()
    def interrupted(signum, frame):
        raise KeyboardInterrupt('watcher stopped')

    signal.signal(signal.SIGTERM, interrupted)
    try:
        config = configuration(args.config, check=args.check)
        with device_ci.device_lock(config['targetId']):
            if args.check:
                print(json.dumps(device_ci.Device(config['serial'], config['targetId']).preflight()))
                return 0
            return tick(config)
    except (device_ci.DeviceError, OSError, ValueError, KeyError, TypeError) as error:
        print(f'BLOCKED: {error}', file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print('BLOCKED: watcher interrupted; inspect incomplete attempt before retrying', file=sys.stderr)
        return 130


if __name__ == '__main__':
    sys.exit(main())
