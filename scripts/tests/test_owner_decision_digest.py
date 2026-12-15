"""Offline behaviour tests for the owner decision digest builder and policy."""
import json
import os
import tempfile
import unittest
from pathlib import Path

BASE = Path(__file__).resolve().parents[1]
os.environ.setdefault('SDL_ROOT', tempfile.mkdtemp(prefix='sdlc-owner-digest-test-'))


def _load(name, filename):
    import importlib.util
    spec = importlib.util.spec_from_file_location(name, BASE / filename)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


digest = _load('owner_decision_digest', 'owner_decision_digest.py')


def _dec(did, question, options, asked_at=1, state='open', slack_ts=None):
    return {'id': did, 'question': question, 'options': options,
            'asked_at': asked_at, 'state': state, 'slack_ts': slack_ts}


class DigestBuilderTests(unittest.TestCase):
    def test_header_and_rows(self):
        decs = [_dec('dec-1', 'Q1?', ['a', 'b'], asked_at=2),
                _dec('dec-2', 'Q2?', ['x', 'y'], asked_at=1)]
        text = digest.build_digest(decs)
        self.assertTrue(text.startswith('Рішення, що чекають на вас'))
        # order by asked_at
        self.assertLess(text.index('dec-2'), text.index('dec-1'))
        self.assertIn('dec-1', text)
        self.assertIn('Q1?', text)
        self.assertIn('1. a (рекомендований)', text)
        self.assertIn('2. b', text)

    def test_empty_state(self):
        text = digest.build_digest([])
        self.assertIn('нічого не чекає', text)

    def test_excludes_answered(self):
        decs = [_dec('dec-1', 'Q1?', ['a'], state='answered')]
        text = digest.build_digest(decs)
        self.assertNotIn('dec-1', text)
        self.assertIn('нічого не чекає', text)

    def test_link_present(self):
        dec = _dec('dec-1', 'Q?', ['a'], slack_ts='123.456')
        dec['channel'] = 'C1'
        text = digest.build_digest([dec])
        self.assertIn('123.456', text)
        self.assertIn('slack.com/archives/C1/p123456', text)

    def test_recommended_first(self):
        dec = _dec('dec-1', 'Q?', ['first', 'second'])
        text = digest.format_decision(dec)
        self.assertTrue(text.startswith('РІШЕННЯ dec-1:'))
        self.assertIn('1. first (рекомендований)', text)
        self.assertIn('2. second', text)


class PolicyTests(unittest.TestCase):
    def test_post_when_no_ts(self):
        decs = [_dec('dec-1', 'Q?', ['a'])]
        res = digest.digest_update_policy(None, decs)
        self.assertEqual(res['action'], 'post')
        self.assertEqual(res['action_ua'], 'постити перший раз')

    def test_update_when_ts_and_anchored(self):
        decs = [_dec('dec-1', 'Q?', ['a'], slack_ts='111')]
        res = digest.digest_update_policy('999', decs)
        self.assertEqual(res['action'], 'update')

    def test_backfill_when_unanchored(self):
        decs = [_dec('dec-1', 'Q?', ['a'])]  # no slack_ts
        res = digest.digest_update_policy('999', decs)
        self.assertEqual(res['action'], 'backfill')

    def test_repost_when_ts_lost(self):
        decs = [_dec('dec-1', 'Q?', ['a'], slack_ts='111')]
        res = digest.digest_update_policy('999', decs, ts_resolves=False)
        self.assertEqual(res['action'], 'repost')

    def test_decide_action_string(self):
        decs = [_dec('dec-1', 'Q?', ['a'])]
        self.assertEqual(digest.decide_digest_action(None, decs), 'post')


if __name__ == '__main__':
    unittest.main()