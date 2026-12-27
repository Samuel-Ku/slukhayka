#!/usr/bin/env python3
"""Collect report-only Web diagnostics for an immutable Slukhayka revision."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

TOOLING = Path(__file__).resolve().parent


def run(argv, cwd, env=None):
    return subprocess.run(argv, cwd=cwd, capture_output=True, timeout=180, env=env)


def snapshot(repo, head, scratch):
    revision = run(['git', 'rev-parse', '--verify', head + '^{commit}'], repo)
    if revision.returncode or revision.stdout.decode().strip() != head:
        raise ValueError('missing exact Web revision')
    archive = scratch / 'web.tar'
    subprocess.run(
        ['git', 'archive', '--output=' + str(archive), head, 'web', 'sources.json'],
        cwd=repo, check=True, timeout=30,
    )
    subprocess.run(['tar', '-xf', str(archive), '-C', str(scratch)], check=True, timeout=30)
    return scratch / 'web'


def diagnostic_count(name, data):
    if not isinstance(data, dict):
        return None
    if name == 'dependency-cruiser':
        summary = data.get('summary')
        if not isinstance(summary, dict) or not summary.get('totalCruised'):
            return None
        findings = summary.get('violations')
    elif name == 'oxlint':
        if not data.get('number_of_files'):
            return None
        findings = data.get('diagnostics')
    elif name == 'semgrep':
        paths = data.get('paths')
        if not isinstance(paths, dict) or not paths.get('scanned') or data.get('errors'):
            return None
        findings = data.get('results')
    else:
        raise ValueError('unknown diagnostic tool')
    return len(findings) if isinstance(findings, list) else None


def capture(name, argv, web, output, env):
    try:
        result = run(argv, web, env=env)
        raw, stderr, status = result.stdout, result.stderr, result.returncode
    except (OSError, subprocess.TimeoutExpired) as error:
        raw, stderr, status = b'', str(error).encode(), None

    try:
        count = diagnostic_count(name, json.loads(raw))
    except (ValueError, TypeError):
        count = None

    destination = output / (name + '.json')
    destination.write_bytes(raw)
    if stderr:
        (output / (name + '.stderr.log')).write_bytes(stderr)
    return {
        'tool': name,
        'status': 'reported' if count is not None and status in (0, 1) else 'blocked',
        'exit': status,
        'records': count,
        'file': destination.name,
        'sha256': hashlib.sha256(raw).hexdigest(),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, required=True)
    parser.add_argument('--head', required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--semgrep', required=True, help='Pinned Semgrep CLI in an isolated runtime')
    args = parser.parse_args()
    if not re.fullmatch(r'[a-f0-9]{40}', args.head):
        parser.error('--head requires the full commit SHA')
    output = args.output.resolve()
    output.mkdir(mode=0o700)
    repo = args.repo.resolve(strict=True)
    tools = TOOLING / 'node_modules/.bin'
    with tempfile.TemporaryDirectory(prefix='factory-quality-') as name:
        web = snapshot(repo, args.head, Path(name))
        node_path = subprocess.check_output(
            ['node', '-p', 'process.execPath'], text=True, timeout=10,
        ).strip()
        env = {
            'PATH': str(Path(node_path).parent) + os.pathsep + os.environ['PATH'],
            'HOME': name,
            'npm_config_cache': str(Path.home() / '.npm'),
        }
        deps = run(['npm', 'ci', '--ignore-scripts', '--no-audit', '--no-fund'], web, env=env)
        if deps.returncode:
            (output / 'npm-ci.log').write_bytes(deps.stderr)
            raise SystemExit('Web dependencies unavailable')
        commands = {
            'dependency-cruiser': [
                str(tools / 'depcruise'), 'src', '--config', str(TOOLING / 'dependency.cjs'),
                '--output-type', 'json',
            ],
            'oxlint': [str(tools / 'oxlint'), '-f', 'json', 'src'],
            'semgrep': [
                args.semgrep, 'scan', '--metrics=off', '--disable-version-check', '--json',
                '--config', str(TOOLING / 'semgrep.yml'), 'src',
            ],
        }
        reports = [capture(name, cmd, web, output, env) for name, cmd in commands.items()]
    receipt = {'schema': 1, 'head_sha': args.head, 'mode': 'report-only', 'reports': reports}
    (output / 'summary.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps(receipt))
    return any(report['status'] == 'blocked' for report in reports)


if __name__ == '__main__':
    raise SystemExit(main())
