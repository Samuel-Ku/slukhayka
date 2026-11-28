import copy
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import device_ci
import poco_ci_watch as watch
import poco_ci_worker as worker


def run(number, **changes):
    return {'id': number, 'workflow_id': 17, 'event': 'push', 'head_branch': 'main',
            'status': 'completed', 'conclusion': 'success', 'head_sha': 'a' * 40,
            'head_repository': {'full_name': worker.REPO}, **changes}


class WatchTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.state = Path(self.directory.name)
        self.config = {'enabled': True, 'serial': 'poco', 'workflowId': 17,
                       'baselineRunId': 100, 'stateDir': str(self.state), 'publish': False}
        self.preflight = patch.object(device_ci.Device, 'preflight', return_value={'serial': 'poco'})
        self.preflight.start()
        self.addCleanup(self.preflight.stop)

    def github(self, *args):
        if '/compare/' in args[-1]:
            return json.dumps({'status': 'identical'})
        if '/runs?' in args[-1]:
            return json.dumps({'workflow_runs': [run(103), run(102), run(101)]})
        return json.dumps({'id': 17})

    def execute(self, args):
        reports = args.reports_dir / str(args.run_id)
        reports.mkdir()
        (reports / 'receipt.json').write_text(json.dumps({'runId': args.run_id, 'sourceSha': 'a' * 40,
                                                         'state': 'success', 'detail': 'passed'}))
        return 0

    def test_each_tick_consumes_one_oldest_unprocessed_run(self):
        with patch.object(worker, 'gh', side_effect=self.github):
            with patch.object(worker, 'execute', side_effect=self.execute) as execute:
                self.assertEqual(watch.tick(self.config), 0)
                self.assertEqual(execute.call_args.args[0].run_id, 101)
                self.assertEqual(watch.tick(self.config), 0)
                self.assertEqual(execute.call_args.args[0].run_id, 102)
                self.assertEqual(execute.call_count, 2)

    def test_durable_claim_exists_before_the_worker_can_install_anything(self):
        def execute(args):
            path = self.state / 'attempts' / f'{args.run_id}.json'
            self.assertTrue(path.exists(), 'worker started before its durable claim')
            self.assertEqual(json.loads(path.read_text())['state'], 'started')
            return self.execute(args)

        with patch.object(worker, 'gh', side_effect=self.github):
            with patch.object(worker, 'execute', side_effect=execute):
                self.assertEqual(watch.tick(self.config), 0)

    def test_claim_flush_and_file_sync_precede_replace_and_directory_sync(self):
        import os
        import stat
        path = self.state / '101.json'
        events = []
        fsync, replace = os.fsync, Path.replace

        def sync(descriptor):
            if stat.S_ISDIR(os.fstat(descriptor).st_mode):
                events.append('directory-sync')
                self.assertTrue(path.exists())
            else:
                events.append('file-sync')
                self.assertFalse(path.exists())
                self.assertEqual(json.loads(path.with_suffix('.tmp').read_text()), {'state': 'started'})
            fsync(descriptor)

        def atomic_replace(temporary, target):
            events.append('replace')
            return replace(temporary, target)

        with patch.object(watch.os, 'fsync', side_effect=sync):
            with patch.object(Path, 'replace', new=atomic_replace):
                watch.save_attempt(path, {'state': 'started'})
        self.assertEqual(events, ['file-sync', 'replace', 'directory-sync'])

    def test_sync_failure_stops_before_worker_execution(self):
        with patch.object(worker, 'gh', side_effect=self.github):
            with patch.object(watch.os, 'fsync', side_effect=OSError('fsync unavailable')):
                with patch.object(worker, 'execute') as execute:
                    with self.assertRaisesRegex(OSError, 'fsync unavailable'):
                        watch.tick(self.config)
                    execute.assert_not_called()

    def test_repeated_tick_after_finished_queue_never_runs_ui_again(self):
        with patch.object(worker, 'gh', side_effect=self.github):
            with patch.object(worker, 'execute', side_effect=self.execute) as execute:
                for _ in range(4):
                    watch.tick(self.config)
                self.assertEqual(execute.call_count, 3)

    def test_completed_frontier_does_not_replay_old_hosted_run_ids(self):
        attempts = self.state / 'attempts'
        attempts.mkdir()
        watch.save_attempt(attempts / '102.json', {'runId': 102, 'workflowId': 17,
                                                 'sourceSha': 'a' * 40, 'state': 'complete'})
        with patch.object(worker, 'gh', side_effect=self.github):
            with patch.object(worker, 'execute', side_effect=self.execute) as execute:
                self.assertEqual(watch.tick(self.config), 0)
                self.assertEqual(execute.call_args.args[0].run_id, 103)

    def test_late_first_completion_is_superseded_by_newer_processed_run(self):
        completed=[run(103)]
        def github(*args):
            if '/runs?' in args[-1]:return json.dumps({'workflow_runs':completed})
            return self.github(*args)
        with patch.object(worker,'gh',side_effect=github),patch.object(worker,'execute',side_effect=self.execute) as execute:
            self.assertEqual(watch.tick(self.config),0)
            completed.append(run(102))  # The older build finishes for the first time later.
            self.assertEqual(watch.tick(self.config),0)
            self.assertEqual([c.args[0].run_id for c in execute.call_args_list],[103])
        self.assertFalse((self.state/'attempts/102.json').exists())

    def test_interrupted_final_receipt_without_atomic_commit_never_replays_ui(self):
        attempts=self.state/'attempts';attempts.mkdir();reports=self.state/'reports/101';reports.mkdir(parents=True)
        watch.save_attempt(attempts/'101.json',{'runId':101,'workflowId':17,'sourceSha':'a'*40,'state':'started'})
        path=reports/'receipt.json'
        with patch.object(Path,'replace',side_effect=KeyboardInterrupt('receipt interrupted')):
            with self.assertRaises(KeyboardInterrupt):device_ci.atomic_json(path,{'runId':101,'sourceSha':'a'*40})
        self.assertFalse(path.exists());self.assertTrue(path.with_suffix('.tmp').exists())
        with patch.object(worker,'execute') as execute,patch.object(worker,'publish_receipt') as publish:
            with self.assertRaisesRegex(device_ci.DeviceError,'incomplete device attempt'):watch.tick({**self.config,'publish':True})
            execute.assert_not_called();publish.assert_not_called()

    def test_interrupted_attempt_is_not_retried(self):
        with patch.object(worker, 'gh', side_effect=self.github):
            with patch.object(worker, 'execute', side_effect=device_ci.DeviceError('download interrupted')) as execute:
                with self.assertRaisesRegex(device_ci.DeviceError, 'download interrupted'):
                    watch.tick(self.config)
                with self.assertRaisesRegex(device_ci.DeviceError, 'incomplete device attempt'):
                    watch.tick(self.config)
                self.assertEqual(execute.call_count, 1)

    def test_service_stop_leaves_an_explicit_incomplete_attempt(self):
        with patch.object(worker, 'gh', side_effect=self.github):
            with patch.object(worker, 'execute', side_effect=KeyboardInterrupt('service stopped')) as execute:
                with self.assertRaises(KeyboardInterrupt):
                    watch.tick(self.config)
                with self.assertRaisesRegex(device_ci.DeviceError, 'incomplete device attempt'):
                    watch.tick(self.config)
                self.assertEqual(execute.call_count, 1)

    def test_publication_retry_reuses_receipt_without_ui_or_device_preflight(self):
        attempts = self.state / 'attempts'
        reports = self.state / 'reports'
        attempts.mkdir()
        (reports / '101').mkdir(parents=True)
        watch.save_attempt(attempts / '101.json', {'runId': 101, 'workflowId': 17,
                                                 'sourceSha': 'a' * 40, 'state': 'blocked'})
        (reports / '101/receipt.json').write_text(json.dumps({'runId': 101, 'sourceSha': 'a' * 40}))
        with patch.object(device_ci.Device, 'preflight', side_effect=AssertionError('must not touch phone')):
            with patch.object(worker, 'execute', side_effect=AssertionError('must not rerun UI')):
                with patch.object(worker, 'publish_receipt') as publish:
                    self.assertEqual(watch.tick({**self.config, 'publish': True}), 0)
                    publish.assert_called_once()

    def test_recovered_receipt_must_sync_before_publication_without_ui(self):
        attempts=self.state/'attempts';attempts.mkdir();reports=self.state/'reports/101';reports.mkdir(parents=True)
        watch.save_attempt(attempts/'101.json',{'runId':101,'workflowId':17,'sourceSha':'a'*40,'state':'blocked'})
        (reports/'receipt.json').write_text(json.dumps({'runId':101,'sourceSha':'a'*40}))
        atomic_write=device_ci.atomic_json
        def receipt_sync_failure(path,value):
            if path.name=='receipt.json':raise OSError('receipt sync failed')
            return atomic_write(path,value)
        with patch.object(worker,'execute') as execute,patch.object(worker,'publish_receipt') as publish:
            with patch.object(device_ci,'atomic_json',side_effect=receipt_sync_failure):
                with self.assertRaisesRegex(OSError,'receipt sync failed'):watch.tick({**self.config,'publish':True})
            execute.assert_not_called();publish.assert_not_called()
            self.assertEqual(watch.tick({**self.config,'publish':True}),0)
            execute.assert_not_called();publish.assert_called_once()

    def test_interrupted_publication_marker_recovers_without_ui_replay(self):
        attempts=self.state/'attempts';attempts.mkdir();reports=self.state/'reports/101';reports.mkdir(parents=True)
        receipt={'runId':101,'sourceSha':'a'*40,'state':'success','detail':'passed'}
        watch.save_attempt(attempts/'101.json',{'runId':101,'workflowId':17,'sourceSha':'a'*40,'state':'blocked'})
        device_ci.atomic_json(reports/'receipt.json',receipt)
        comments=[];statuses=[];replace=Path.replace
        def github(*args):
            if args==('api','user'):return json.dumps({'login':'owner'})
            if '--slurp' in args:return json.dumps([comments])
            if '/statuses/' in args[3]:statuses.append(args);return '{}'
            comment={'body':next(x[5:] for x in args if x.startswith('body=')),
                     'user':{'login':'owner'},'html_url':'https://github.com/receipt'}
            comments.append(comment);return json.dumps(comment)
        def interrupted_marker(temp,target):
            if target.name=='publication.json':raise KeyboardInterrupt('marker interrupted before commit')
            return replace(temp,target)
        with patch.object(worker,'gh',side_effect=github):
            with patch.object(Path,'replace',new=interrupted_marker):
                with self.assertRaises(KeyboardInterrupt):worker.publish_receipt(receipt,reports)
            self.assertFalse((reports/'publication.json').exists())
            (reports/'publication.tmp').write_text('{')  # A partial temporary marker is not a committed result.
            with patch.object(worker,'execute') as execute,patch.object(device_ci.Device,'preflight',side_effect=AssertionError('UI replay')):
                self.assertEqual(watch.tick({**self.config,'publish':True}),0)
                execute.assert_not_called()
        self.assertEqual(len(comments),1);self.assertEqual(len(statuses),2)
        self.assertEqual(json.loads((reports/'publication.json').read_text())['runId'],101)
        self.assertEqual(json.loads((attempts/'101.json').read_text())['state'],'complete')

    def test_journal_parent_sync_failure_stops_before_external_work(self):
        sync=device_ci.sync_directory
        def parent_failure(path):
            if path.resolve()==self.state.resolve():raise OSError('journal parent sync failed')
            sync(path)
        with patch.object(device_ci,'sync_directory',side_effect=parent_failure), \
             patch.object(worker,'gh',side_effect=lambda *args:self.fail('external work before journal ancestry sync')), \
             patch.object(worker,'execute') as execute:
            with self.assertRaisesRegex(OSError,'journal parent sync failed'):watch.tick(self.config)
            execute.assert_not_called()
        self.assertFalse(any((self.state/'attempts').glob('*.json')))

    def test_mismatched_local_receipt_cannot_be_published(self):
        attempts = self.state / 'attempts'
        reports = self.state / 'reports'
        attempts.mkdir()
        (reports / '101').mkdir(parents=True)
        watch.save_attempt(attempts / '101.json', {'runId': 101, 'workflowId': 17,
                                                 'sourceSha': 'a' * 40, 'state': 'blocked'})
        (reports / '101/receipt.json').write_text(json.dumps({'runId': 101, 'sourceSha': 'b' * 40}))
        with patch.object(worker, 'publish_receipt') as publish:
            with self.assertRaisesRegex(device_ci.DeviceError, 'does not match'):
                watch.tick({**self.config, 'publish': True})
            publish.assert_not_called()

    def test_wrong_pinned_workflow_never_executes(self):
        def wrong_workflow(*args):
            return json.dumps({'workflow_runs': []} if '/runs?' in args[-1] else {'id': 18})

        with patch.object(worker, 'gh', side_effect=wrong_workflow):
            with patch.object(worker, 'execute') as execute:
                with self.assertRaisesRegex(device_ci.DeviceError, 'workflow ID changed'):
                    watch.tick(self.config)
                execute.assert_not_called()

    def test_unprovisioned_device_stops_before_network(self):
        with patch.object(device_ci.Device, 'preflight', side_effect=device_ci.DeviceError('INJECT_EVENTS')):
            with patch.object(worker, 'gh') as github:
                with self.assertRaisesRegex(device_ci.DeviceError, 'INJECT_EVENTS'):
                    watch.tick(self.config)
                github.assert_not_called()

    def test_configuration_disabled_before_any_job(self):
        config = self.state / 'config.json'
        config.write_text(json.dumps({**self.config, 'enabled': False}))
        with self.assertRaisesRegex(device_ci.DeviceError, 'disabled'):
            watch.configuration(config)
        self.assertEqual(watch.configuration(config, check=True)['serial'], 'poco')

    def test_completed_main_push_and_dispatch_only_after_baseline(self):
        records = [run(100), run(101), run(102, event='workflow_dispatch'), run(103, event='pull_request'),
                   run(104, head_branch='feature'), run(105, workflow_id=18), run(106, conclusion='failure'),
                   run(107, head_repository={'full_name': 'fork/slukhayka'})]
        with patch.object(worker, 'gh', return_value=json.dumps({'workflow_runs': records})):
            self.assertEqual([r['id'] for r in watch.successful_runs(17, 100)], [101, 102])

    def test_scan_limit_is_blocked_instead_of_dropping_backlog(self):
        records = [run(n) for n in range(200, 300)]
        with patch.object(worker, 'gh', return_value=json.dumps({'workflow_runs': records})) as github:
            with self.assertRaisesRegex(device_ci.DeviceError, 'backlog exceeds'):
                watch.successful_runs(17, 100)
            self.assertEqual(github.call_count, watch.MAX_PAGES)



class DedicatedTargetStateTest(unittest.TestCase):
    def test_oneplus_cannot_process_the_poco_state_directory(self):
        config = {'targetId': 'oneplus8pro', 'serial': '2e7073f4',
                  'stateDir': '~/.local/state/slukhayka-poco-ci'}
        import tempfile
        with tempfile.TemporaryDirectory() as directory, patch.object(Path, 'home', return_value=Path(directory)), \
             patch.object(worker, 'gh', side_effect=lambda *args: self.fail('cross-target state reached GitHub')), \
             patch.object(device_ci, 'Device') as device:
            with self.assertRaisesRegex(device_ci.DeviceError, 'dedicated directory'):
                watch.tick(config)
            device.assert_not_called()

    def test_publication_cannot_cross_device_targets(self):
        import tempfile
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);attempts=root/'attempts';attempts.mkdir();reports=root/'reports';reports.mkdir()
            (attempts/'7.json').write_text(json.dumps({'targetId':'pocof3','state':'started','runId':7,'workflowId':17}))
            with self.assertRaisesRegex(device_ci.DeviceError, 'another device target'):
                watch.resume_publication({'targetId':'oneplus8pro','workflowId':17},attempts,reports)

if __name__ == '__main__':
    unittest.main()
