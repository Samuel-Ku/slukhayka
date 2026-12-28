#!/usr/bin/env python3
"""Publish the signed CI artifact a Factory operator approved on their phone."""

import base64
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.parse import quote


TAG = re.compile(r'v([0-9]+)\.([0-9]+)(?:\.([0-9]+))?')
SHA = re.compile(r'[0-9a-f]{40}')
DIGEST = re.compile(r'[0-9a-f]{64}')
MAX_AGE = 3600


def approved_manifest(raw, signature, key, repo, now):
    if len(key) < 32 or not DIGEST.fullmatch(signature):
        raise ValueError('release approval signing is not configured')
    expected = hmac.new(key.encode(), raw.encode(), hashlib.sha256).hexdigest()
    if not hmac.compare_digest(signature, expected):
        raise ValueError('invalid Factory approval signature')
    data = json.loads(raw)
    if (set(data) != {'repository', 'tag', 'head', 'apk_sha256', 'ci_run', 'readiness_run', 'approved_at'}
            or data['repository'] != repo or not TAG.fullmatch(data['tag'])
            or not SHA.fullmatch(data['head']) or not DIGEST.fullmatch(data['apk_sha256'])
            or any(type(data[field]) is not int or data[field] < 1
                   for field in ('ci_run', 'readiness_run', 'approved_at'))
            or not 0 <= now - data['approved_at'] <= MAX_AGE):
        raise ValueError('release approval does not identify a current candidate')
    return data


def gh(*args):
    return subprocess.check_output(('gh', *args), text=True, timeout=600)


def api(path):
    return json.loads(gh('api', path))


def checked_run(repo, run_id, head, workflow):
    run = api(f'repos/{repo}/actions/runs/{run_id}')
    if (run['head_sha'] != head or run['conclusion'] != 'success'
            or run['path'] != f'.github/workflows/{workflow}'
            or run['head_repository']['full_name'] != repo or not run['head_branch'].startswith('release/')
            or run['event'] not in ('push', 'workflow_dispatch')):
        raise ValueError('release evidence belongs to a different or unsuccessful run')
    return run


def download(repo, run_id, name, directory):
    gh('run', 'download', str(run_id), '--repo', repo, '--name', name, '--dir', str(directory))


def sha256(path):
    with path.open('rb') as handle:
        return hashlib.file_digest(handle, 'sha256').hexdigest()


def release_notes(repo, head, tag):
    tree = api(f'repos/{repo}/contents/docs/releases?ref={head}')
    names = [entry['name'] for entry in tree if entry['type'] == 'file'
             and (entry['name'] == f'{tag}.md' or entry['name'].endswith(f'-{tag}.md'))]
    if len(names) != 1 or not re.fullmatch(r'[A-Za-z0-9._-]+', names[0]):
        raise ValueError('the approved commit requires one versioned release notes file')
    note = api(f'repos/{repo}/contents/docs/releases/{names[0]}?ref={head}')
    return base64.b64decode(note['content'])


def current_draft(repo, tag):
    result = subprocess.run(('gh','release','view',tag,'--repo',repo,'--json','isDraft,assets,body,url'),
                            text=True,capture_output=True,timeout=60)
    if result.returncode:
        if 'release not found' in result.stderr.lower():
            return None
        raise RuntimeError('could not inspect the existing release draft')
    return json.loads(result.stdout)


def publish(repo, data, directory, *, clock=time.time):
    tag, head = data['tag'], data['head']
    current = api(f'repos/{repo}/releases/latest')
    version, latest = TAG.fullmatch(tag), TAG.fullmatch(current['tag_name'])
    if latest and tuple(int(part or 0) for part in version.groups()) <= tuple(int(part or 0) for part in latest.groups()):
        raise ValueError('release version must be newer than the current public version')
    ci = checked_run(repo, data['ci_run'], head, 'ci.yml')
    readiness = checked_run(repo, data['readiness_run'], head, 'release-readiness.yml')
    if ci['head_branch'] != readiness['head_branch']:
        raise ValueError('CI and pre-release gate used different release branches')
    branch = api(f'repos/{repo}/branches/{quote(ci["head_branch"], safe="")}')
    if branch['commit']['sha'] != head:
        raise ValueError('release branch changed after phone approval')
    apk_name = f'slukhayka-{tag}.apk'
    download(repo, data['ci_run'], f'slukhayka-{tag}-signed-smoke', directory)
    apk = directory / apk_name
    if not apk.is_file() or apk.is_symlink() or sha256(apk) != data['apk_sha256']:
        raise ValueError('the downloaded APK is not the phone-approved binary')
    # Readiness validates the report on this head. Bind that same report
    # to the downloaded artifact before creating any tag or release.
    report = api(f'repos/{repo}/contents/docs/releases/full-functional-gate.json?ref={head}')
    evidence = json.loads(base64.b64decode(report['content']))
    if evidence.get('apkSha256') != data['apk_sha256']:
        raise ValueError('the functional gate report describes a different APK')
    notes = directory / 'release-notes.md'
    notes.write_bytes(release_notes(repo, head, tag))
    checksum = directory / f'{apk_name}.sha256'
    checksum.write_text(f'{data["apk_sha256"]}  {apk_name}\n')
    # The job uses GITHUB_TOKEN so this tag does not also trigger the tag-based publisher.
    tag_ref = f'refs/tags/{tag}'
    advertised = subprocess.check_output(('git','ls-remote','--refs',f'https://github.com/{repo}.git',tag_ref),
                                         text=True,timeout=60).strip()
    if advertised and advertised != f'{head}\t{tag_ref}':
        raise ValueError('the release tag already points to a different commit')
    if not advertised:
        gh('api','-X','POST',f'repos/{repo}/git/refs','-f','ref='+tag_ref,'-f','sha='+head)
    record = current_draft(repo,tag)
    if record is None:
        gh('release','create',tag,'--repo',repo,'--verify-tag','--target',head,
           '--title',f'Слухайка {tag}','--notes-file',str(notes),'--draft')
        record = current_draft(repo,tag)
    ref = api(f'repos/{repo}/git/ref/tags/{tag}')
    expected = {apk.name:apk,checksum.name:checksum}
    if (not record or not record['isDraft'] or ref['object']['sha']!=head
            or record['body'].strip()!=notes.read_text().strip()):
        raise ValueError('the existing release draft is not for the approved commit and notes')
    present = {asset['name'] for asset in record['assets']}
    if not present <= expected.keys():
        raise ValueError('the release draft contains unrelated assets')
    for name in sorted(expected.keys()-present):
        gh('release','upload',tag,str(expected[name]),'--repo',repo)
    with tempfile.TemporaryDirectory(dir=directory,prefix='draft-asset-') as downloaded:
        gh('release','download',tag,'--repo',repo,'--pattern',apk.name,'--pattern',checksum.name,'--dir',downloaded)
        verified = Path(downloaded)
        if any(sha256(verified/name)!=sha256(path) for name,path in expected.items()):
            raise ValueError('the draft assets do not match the phone-approved binary and checksum')
    if not 0 <= int(clock())-data['approved_at'] <= MAX_AGE:
        raise ValueError('phone approval expired before publication')
    branch = api(f'repos/{repo}/branches/{quote(ci["head_branch"], safe="")}')
    ref = api(f'repos/{repo}/git/ref/tags/{tag}')
    if branch['commit']['sha']!=head or ref['object']['sha']!=head:
        raise ValueError('approved release revision changed before publication')
    gh('release','edit',tag,'--repo',repo,'--draft=false')
    return record['url']


def main():
    repo = os.environ['GITHUB_REPOSITORY']
    data = approved_manifest(os.environ['FACTORY_RELEASE_MANIFEST'], os.environ['FACTORY_RELEASE_SIGNATURE'],
                             os.environ.get('FACTORY_RELEASE_APPROVAL_KEY', ''), repo, int(time.time()))
    with tempfile.TemporaryDirectory(prefix='approved-release-') as scratch:
        print(publish(repo, data, Path(scratch)))


if __name__ == '__main__':
    main()
