import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scripts import crash_slack as relay


class CrashSlackTest(unittest.TestCase):
    def test_only_aggregate_fields_cross_boundary(self):
        issue = dict(id="a"*32, errorType="ANR", title="private", lastSeenVersion="private")
        group = dict(issue=issue, metrics=[dict(eventsCount="5")])
        rows = relay.summaries([group, group])
        self.assertEqual(len(rows), 1)
        key = next(iter(rows))
        self.assertEqual(rows[key], ["ANR", "", 5])
        self.assertNotIn(issue["id"], key)
        self.assertIn("невідома", relay.render(key, rows[key]))
        with self.assertRaises(ValueError):
            relay.render(key, ["ANR", "<!channel>", 5])

    @patch("scripts.crash_slack.post")
    def test_only_confirmed_groups_survive_partial_failure(self, post):
        with tempfile.TemporaryDirectory() as root:
            receipts = Path(root) / "seen"
            rows = {k*20: ["FATAL", "1.6.2", 1] for k in "ab"}
            post.side_effect = [None, TimeoutError(), None]
            with self.assertRaises(TimeoutError):
                relay.deliver(rows, receipts)
            self.assertEqual(receipts.read_text().splitlines(), ["a"*20])
            relay.deliver(rows, receipts)
            relay.deliver(rows, receipts)
            self.assertEqual(post.call_count, 3)
            self.assertIn("b"*20, post.call_args.args[0])

    @patch.dict(os.environ, SLACK_WEBHOOK="https://example.org/services/T/B/X")
    @patch("urllib.request.urlopen")
    def test_no_other_destination(self, send):
        with self.assertRaises(ValueError):
            relay.post("test")
        send.assert_not_called()
