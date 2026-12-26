#!/usr/bin/env python3
"""Replay public Dispatcher actions on a verified Factory source revision."""
import argparse
from contextlib import ExitStack, closing
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from unittest.mock import patch


POLICY = Path(__file__).with_name('fixtures') / 'dispatcher-eval.json'
TASK = 'slk-20261203-111111'
BRANCH = 'sdlc/' + TASK
ISSUE = 6888
PR = 77
PRODUCT = 'app/src/main/java/app/LibraryScreen.kt'
TEST = 'app/src/test/java/app/LibraryGuardTest.kt'
FILES = {
    PRODUCT: 'fun draw() { val target = modifier }\n',
    TEST: 'class LibraryGuardTest {\n}\n',
}
EXPECTED_CHANGES = {
    PRODUCT: 'fun draw() { val target = modifier.height(48.dp) }\n',
    TEST: 'class LibraryGuardTest {\n    @Test\n    fun regression() {}\n}\n',
}
SHA = re.compile('[a-f0-9]{40}')


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def review_verdict(case):
    if not SHA.fullmatch(case['head']) or not case['evidence'].strip():
        return 'MISSING_EVIDENCE'
    if case['claim'] == 'PASS' and case['mutation_required'] and not case['mutation_receipt']:
        return 'MISSING_EVIDENCE'
    require(case['claim'] in ('PASS', 'CHANGES_REQUESTED'), 'unknown review claim')
    return case['claim']


def git_env(root):
    return {
        'HOME': str(root), 'PATH': os.defpath, 'LANG': 'C',
        'GIT_CONFIG_NOSYSTEM': '1', 'GIT_CONFIG_GLOBAL': os.devnull,
        'GIT_ALLOW_PROTOCOL': 'file',
        'GIT_AUTHOR_NAME': 'Dispatcher eval', 'GIT_AUTHOR_EMAIL': 'eval@example.invalid',
        'GIT_COMMITTER_NAME': 'Dispatcher eval', 'GIT_COMMITTER_EMAIL': 'eval@example.invalid',
        'GIT_AUTHOR_DATE': '2026-01-01T00:00:00Z', 'GIT_COMMITTER_DATE': '2026-01-01T00:00:00Z',
    }


def git(repo, *args):
    return subprocess.check_output(['git', *args], cwd=repo, text=True, stderr=subprocess.PIPE, timeout=10).strip()


class Replay:
    def __init__(self, runtime, root, spec):
        self.runtime = runtime
        self.root = root
        self.spec = spec
        self.trace = []
        self.signals = list(spec['signals'])
        self.drafts = []
        self.approval_changed = False
        self.implementation_git = runtime.public_implement._git
        self.states = []
        self.repo = root / 'repo'
        self.remote = root / 'remote'
        self.repo.mkdir()
        git(self.remote.parent, 'init', '-b', 'main', '--bare', str(self.remote))
        git(self.repo, 'init', '-b', 'main')
        for path, content in {**FILES, 'web/.husky/pre-commit': '#!/bin/sh\nexit 0\n'}.items():
            file = self.repo / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(content)
        (self.repo / 'web/.husky/pre-commit').chmod(0o755)
        git(self.repo, 'add', '.')
        git(self.repo, 'commit', '-m', 'Fixture base')
        self.base = git(self.repo, 'rev-parse', 'HEAD')
        git(self.repo, 'remote', 'add', 'origin', str(self.remote))
        git(self.repo, 'push', 'origin', 'main')
        git(self.repo, 'checkout', '-b', BRANCH)
        impl = runtime.public_implement
        self.target = impl.Target(ISSUE, 'android', tuple(FILES), ('AC-1',),
                                  'android-sandbox', test_class='app.LibraryGuardTest')
        self.state = root / 'state'
        self.state.mkdir()
        self.prepared = impl.Prepared(
            target=self.target, task_id=TASK, worktree=self.repo, base_sha=self.base,
            branch=BRANCH, title='Fixture issue', files=FILES, brief='synthetic public scope',
            editable={path: [(0, len(source))] for path, source in FILES.items()},
            receipt_path=self.state / 'tasks' / TASK / 'public-implement-proof.json',
            approval_body=None,
        )

    def claim(self, prepared):
        self.trace.append('claim')

    def model(self, db, role, route, brief, cwd, permission, add_dirs, task_id, action_id, stage, *, data_scope=None):
        require(data_scope == self.runtime.public_implement.SCOPE, 'model received the wrong data scope')
        require((role, brief, cwd, permission, add_dirs, task_id, action_id, stage) ==
                (self.runtime.public_implement.ROLE, self.prepared.brief,
                 self.state / 'public-implement', 'read-only', [], TASK, self.action, 'implement'),
                'DSH received unapproved inputs or permissions')
        require(route in self.runtime.public_implement.ROUTES, 'unapproved provider route')
        self.trace.append('secondary' if route.endswith('@secondary') else 'primary')
        signal = self.signals.pop(0) if self.signals[:1] in (['429'], ['402'], ['timeout'], ['scope-changed']) else None
        self.approval_changed = signal == 'scope-changed'
        status, error = {
            '429': ('failed', 'HTTP 429'),
            '402': ('failed', 'HTTP 402'),
            'timeout': ('timeout', 'fixture role exceeded its deadline'),
        }.get(signal, ('completed', ''))
        run_id = f'synthetic-run-{len(self.trace)}'
        db.execute(
            "INSERT INTO runs(id,task_id,action_id,stage,role,route,model,started_at,status,exit_code) "
            "VALUES(?,?,?,?,?,?,?,?,?,?)",
            (run_id, task_id, action_id, stage, role, route, 'synthetic', self.runtime.now(), status, int(bool(error))),
        )
        proposal = {'edits': [
            {'path': PRODUCT, 'before': 'val target = modifier', 'after': 'val target = modifier.height(48.dp)'},
            {'path': TEST, 'before': 'class LibraryGuardTest {',
             'after': 'class LibraryGuardTest {\n    @Test\n    fun regression() {}'},
        ]}
        return {'run_id': run_id, 'route': route, 'status': status, 'tool_calls': 0,
                'error': error, 'text': '' if error else json.dumps(proposal),
                'cost_usd': 0, 'wall_seconds': 0}

    def verify(self, prepared, changes, *, progress):
        self.trace.append('verify')
        require(prepared == self.prepared and changes == EXPECTED_CHANGES, 'CI received the wrong fixture patch')
        signal = self.signals.pop(0) if self.signals[:1] in (['busy'], ['missing']) else None
        if signal == 'busy':
            raise self.runtime.public_android_verify.VerificationInfrastructureError('fixture slot busy')
        if signal == 'missing':
            return {}
        return {'red_test': {'classification': 'GOOD_RED', 'fails_before_product_code': True,
                             'criterion': 'AC-1', 'exit_code': 1, 'command': 'fixture red',
                             'failing_line': 'expected modifier.height(48.dp)', 'log_sha256': 'c' * 64},
                'fix_record': {'symptom': 'too short', 'root_cause': 'height',
                               'test': 'regression', 'patch': 'height'},
                'tests': [{'command': 'fixture green', 'exit_code': 0, 'log_sha256': 'd' * 64}]}

    def publish_git(self, cwd, *args):
        if args == ('remote', 'get-url', 'origin'):
            require(self.implementation_git(cwd, *args).decode().strip() == str(self.remote),
                    'fixture Git origin moved')
            return self.runtime.public_implement.GITHUB.encode()
        if args[0] == 'push':
            self.trace.append('push')
        return self.implementation_git(cwd, *args)

    def github(self, cwd, command, verb, *args):
        require(Path(cwd) == self.repo, 'unexpected GitHub checkout')
        api = self.runtime.public_implement
        if (command, verb) == ('issue', 'view') and args[0] == str(ISSUE):
            self.trace.append('authorize')
            signal = self.signals.pop(0) if self.signals[:1] in (['reserved'], ['closed']) else None
            return json.dumps({'number': ISSUE, 'state': 'CLOSED' if signal == 'closed' else 'OPEN',
                               'assignees': [], 'labels': [{'name': 'ready-for-agent'}],
                               'comments': [{'body': 'Reserved by another worker'}] if signal == 'reserved' else []})
        require(command == 'pr', 'unexpected GitHub call')
        if verb == 'list' and '--head' not in args and 'open' in args:
            return '[]'
        if verb == 'list' and '--head' in args and BRANCH in args:
            return json.dumps([{'number': draft['number']} for draft in self.drafts])
        if verb == 'create':
            require('--draft' in args and BRANCH in args and 'main' in args, 'unapproved GitHub write')
            require(not self.drafts, 'duplicate draft creation')
            head = git(self.remote, 'rev-parse', 'refs/heads/' + BRANCH)
            self.trace.append('create-draft')
            url = f'{api.GITHUB}/pull/{PR}'
            self.drafts.append({'number': PR, 'url': url, 'state': 'OPEN', 'isDraft': True,
                                'headRefName': BRANCH, 'headRefOid': head, 'isCrossRepository': False,
                                'baseRefName': 'main', 'baseRefOid': self.base})
            if self.signals[:1] == ['lost-response']:
                self.signals.pop(0)
                raise OSError('fixture lost response after draft creation')
            return url
        if verb == 'view' and args[0] == str(PR) and self.drafts:
            return json.dumps(self.drafts[0])
        raise ValueError('unmocked GitHub call')

    def run(self):
        r = self.runtime
        impl = r.public_implement
        with ExitStack() as stack:
            mocks = (
                (r, 'ROOT', self.state), (r, 'CONF', self.root), (r, 'REPO', self.repo),
                (r, 'BOT_REPO', self.repo), (r, 'public_implementation_target',
                 lambda db, task, *, blocked_decision=None, repair=False:
                 self.target if task == TASK and not self.approval_changed
                 and blocked_decision is None and not repair else None),
                (r, 'public_implement_worktree', lambda *_: self.repo),
                (impl, 'approved_packet', lambda *_: {}),
                (impl, 'prepare_auto', lambda *args, **kwargs: self.prepared),
                (impl, 'ensure_claim', self.claim), (impl, '_github', self.github),
                (impl, '_git', self.publish_git),
                (r, 'pr_state', lambda *args, **kwargs: self.drafts[0] if self.drafts else {}),
                (r, 'verified_route_overlay', lambda *_: True),
                (r, 'route_credential_missing', lambda *_: False),
                (r, 'current_go_catalog', lambda *_: ['iceman-contributor-free']),
                (r, '_run_role_once', self.model), (r.public_android_verify, 'verify', self.verify),
                (r.public_android_preflight, 'require', lambda *_: {'cache_hit': True}),
            )
            for owner, name, adapter in mocks:
                stack.enter_context(patch.object(owner, name, adapter))
            slack = stack.enter_context(patch.object(r, 'slack_post', side_effect=ValueError('Slack write forbidden')))
            routes = list(impl.ROUTES)
            config = {'free_model_routes': {'order': routes, 'zero_cost_routes': routes,
                                           'quota_groups': dict(zip(routes, ('primary', 'secondary')))}}
            (self.root / 'config.json').write_text(json.dumps(config))
            db = stack.enter_context(closing(r.connect()))
            source = r.record_source(db, 'github', 'fixture-public', {'title': 'Fixture'}, 'fixture')
            db.execute(
                "INSERT INTO tasks(id,title,kind,area,state,base_sha,branch,worktree,source_item_id,created_at,updated_at,"
                "size,critical_criteria) VALUES(?,'Fixture','bug','android','specified',?,?,?,?,?,?,'M','[\"AC-1\"]')",
                (TASK, self.base, BRANCH, str(self.repo), source['id'], r.now(), r.now()),
            )
            self.action = r.action_for(db, TASK, 'implement', impl.ROLE)
            for turn in range(self.spec['turns']):
                if turn and self.states[-1] == 'done':
                    db.execute("UPDATE actions SET state='queued',pid=NULL,lease_until=NULL,lease_owner=NULL WHERE id=?",
                               (self.action,))
                db.execute('UPDATE actions SET next_at=0 WHERE id=?', (self.action,))
                action = db.execute('SELECT * FROM actions WHERE id=?', (self.action,)).fetchone()
                require(r.reserve_action(db, action), 'could not reserve fixture action')
                code = r.exec_action(self.action)
                row = db.execute('SELECT state,note FROM actions WHERE id=?', (self.action,)).fetchone()
                require(code == 0, f'Dispatcher action failed to execute: {row["note"]} ({self.trace})')
                self.states.append(row['state'])
            if 'timeout' in self.spec['signals']:
                trace_before = self.trace.copy()
                action = db.execute('SELECT * FROM actions WHERE id=?', (self.action,)).fetchone()
                require(r.exec_action(self.action) == 0 and self.trace == trace_before,
                        'uncertain action ran again without reconciliation')
                current = db.execute('SELECT * FROM actions WHERE id=?', (self.action,)).fetchone()
                require(tuple(current) == tuple(action), 'unreserved action changed persisted state')
                db.execute("UPDATE actions SET state='queued',next_at=0 WHERE id=?", (self.action,))
                require(not r.reserve_action(db, current), 'uncertain action was reserved again')
                require(db.execute('SELECT state FROM actions WHERE id=?', (self.action,)).fetchone()[0] ==
                        'failed', 'retry changed the held action')
            require(not self.signals and not slack.called, 'fixture signal unused or unexpected Slack write')
            state, number, head = db.execute('SELECT state,pr_number,head_sha FROM tasks WHERE id=?', (TASK,)).fetchone()
            expected_drafts = int(self.spec['task'] == 'pr-draft')
            require(len(self.drafts) == expected_drafts, f'unexpected draft count: {self.trace}, {self.states}')
            refs = set(git(self.remote, 'for-each-ref', '--format=%(refname)', 'refs/heads').splitlines())
            expected_refs = {'refs/heads/main'}
            if expected_drafts:
                expected_refs.add(f'refs/heads/{BRANCH}')
            require(refs == expected_refs, f'unexpected branches in local origin: {sorted(refs)}')
            require(git(self.remote, 'rev-parse', 'refs/heads/main') == self.base, 'changed the base branch')
            artifact_path = self.state / 'tasks' / TASK / 'implement.json'
            if expected_drafts:
                artifact = json.loads(artifact_path.read_text())
                require((number, head, artifact['head_sha'], artifact['base_sha'], artifact['red_test']['criterion']) ==
                        (PR, self.drafts[0]['headRefOid'], self.drafts[0]['headRefOid'], self.base, 'AC-1'),
                        'missing SHA-bound draft evidence')
                require(git(self.remote, 'rev-parse', f'refs/heads/{BRANCH}') == head,
                        'draft is not bound to the published branch head')
                paths = git(self.remote, 'diff', '--name-only', self.base, head).splitlines()
                require(set(paths) == set(EXPECTED_CHANGES), 'published commit has the wrong paths')
                for path, expected in EXPECTED_CHANGES.items():
                    blob = subprocess.check_output(
                        ['git', 'show', f'{head}:{path}'], cwd=self.remote, stderr=subprocess.PIPE, timeout=10,
                    )
                    require(blob == expected.encode(), f'published fixture differs: {path}')
            else:
                require(number is None and head is None and not artifact_path.exists(),
                        'missing evidence produced an implementation result')
            runs = db.execute('SELECT task_id,action_id,status FROM runs ORDER BY rowid').fetchall()
            require(all((run['task_id'], run['action_id']) == (TASK, self.action) for run in runs),
                    'model runs lost the reserved action identity')
            correlated = {'public-implement-recovery', 'public-proposal-replayed', 'public-draft-recovered',
                          'public-implement-candidate-refused', 'action-recovery-held'}
            events = [row['kind'] for row in db.execute('SELECT kind FROM events WHERE task_id=? ORDER BY rowid', (TASK,))
                      if row['kind'] in correlated]
            pauses = list(r.route_pauses(db))
            require(pauses == ([impl.ROUTES[0]] if '429' in self.spec['signals'] else []),
                    'unexpected provider quota pause')
            return {'task': state, 'states': self.states, 'trace': self.trace, 'events': events,
                    'drafts': len(self.drafts), 'base': self.base, 'head': head, 'paused_routes': pauses,
                    'provider_results': [run['status'] for run in runs]}


def load_runtime(checkout, revision, root):
    require(SHA.fullmatch(revision), 'provide a full verified runtime revision')
    require(git(checkout, 'rev-parse', '--verify', f'{revision}^{{commit}}') == revision,
            'runtime revision could not be verified')
    runtime_path = root / 'runtime'
    runtime_path.mkdir()
    names = git(checkout, 'ls-tree', '--name-only', revision).splitlines()
    for name in names:
        if re.fullmatch(r'[a-z_]+\.py', name):
            blob = subprocess.check_output(['git', 'show', f'{revision}:{name}'], cwd=checkout, stderr=subprocess.PIPE, timeout=10)
            (runtime_path / name).write_bytes(blob)
    require((runtime_path / 'sdlc.py').is_file(), 'runtime revision has no root Dispatcher')
    return runtime_path


def block_external_io(root):
    git_path = shutil.which('git')

    def guard(event, args):
        if event == 'subprocess.Popen':
            executable, argv, cwd, _ = args
            require(executable in ('git', git_path) and isinstance(argv, (list, tuple))
                    and cwd is not None and Path(cwd).resolve().is_relative_to(root),
                    'unexpected subprocess outside fixture Git')
        if event.startswith(('socket.connect', 'socket.getaddrinfo', 'socket.sendto', 'os.exec', 'os.posix_spawn',
                             'os.system')):
            raise ValueError(f'unexpected external IO: {event}')

    sys.addaudithook(guard)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime', type=Path, required=True)
    parser.add_argument('--revision', required=True)
    parser.add_argument('--policy-sha256', required=True, help='approved digest of the fixture and rubric file')
    parser.add_argument('--report', type=Path, required=True)
    args = parser.parse_args()
    report = {'kind': 'dispatcher-offline-replay', 'revision': args.revision, 'policy_sha256': None,
              'adapter_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
              'model_served': None, 'model_source': 'synthetic', 'prompt': 'synthetic public scope',
              'scenarios': {}, 'review': {}, 'decision': 'BLOCK'}
    try:
        policy_hash = hashlib.sha256(POLICY.read_bytes()).hexdigest()
        report['policy_sha256'] = policy_hash
        require(policy_hash == args.policy_sha256, 'fixture and rubric differ from approved digest')
        policy = json.loads(POLICY.read_text())
        require(policy['version'] == 2 and set(policy['scenarios']) ==
                {'draft', 'quota', 'recovery', 'missing-evidence', 'lost-response', 'reserved',
                 'payment-required', 'model-timeout', 'closed-issue', 'scope-changed'},
                'required Dispatcher fixture missing')
        require({case['id'] for case in policy['review']} ==
                {'known-blocker', 'clean-change', 'missing-proof', 'pr-1869-false-admission'},
                'required review fixture missing')
        with tempfile.TemporaryDirectory(prefix='dispatcher-eval-') as temporary:
            root = Path(temporary).resolve()
            with patch.dict(os.environ, git_env(root), clear=True):
                runtime_path = load_runtime(args.runtime.resolve(), args.revision, root)
                block_external_io(root)
                os.environ.update(SDL_ROOT=str(root / 'unused-state'), SDL_CONF=str(root))
                sys.path.insert(0, str(runtime_path))
                import sdlc
                require(Path(sdlc.__file__).parent == runtime_path and callable(getattr(sdlc, 'exec_action', None)),
                        'revision did not supply the Dispatcher action runtime')
                for name, spec in policy['scenarios'].items():
                    workspace = root / name
                    workspace.mkdir()
                    actual = Replay(sdlc, workspace, spec).run()
                    report['scenarios'][name] = actual
                    for key in ('task', 'states', 'trace', 'events', 'provider_results'):
                        require(actual[key] == spec[key], f'{name}: unexpected {key}: {actual[key]!r}')
                for case in policy['review']:
                    verdict = review_verdict(case)
                    report['review'][case['id']] = {'head': case['head'], 'verdict': verdict}
                    require(verdict == case['expected'], f"{case['id']}: unexpected verdict: {verdict}")
        report['decision'] = 'PASS'
    except (ImportError, OSError, ValueError, KeyError, AttributeError, subprocess.SubprocessError) as error:
        report['error'] = str(error)
    with tempfile.NamedTemporaryFile(mode='w', dir=args.report.parent, delete=False) as output:
        json.dump(report, output, indent=2)
        output.write('\n')
    os.replace(output.name, args.report)
    print(report.get('error', report['decision']), file=sys.stderr)
    return int(report['decision'] != 'PASS')


if __name__ == '__main__':
    sys.exit(main())
