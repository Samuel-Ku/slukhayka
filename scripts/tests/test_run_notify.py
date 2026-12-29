"""Receive detached command results through a blocking local socket, without polling."""

import json
import os
from pathlib import Path
import signal
import socket
import subprocess
import sys
import tempfile
import unittest

from test_remote_run import FAKE_SSH, HOST

SCRIPTS = Path(__file__).resolve().parents[1]
CLI = SCRIPTS / "run_notify.py"


class RunNotifyTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.env = {
            "PATH": os.pathsep.join((str(Path(sys.executable).parent), os.defpath)),
            "HOME": str(self.root),
            "LC_ALL": "C",
        }
        self.events = socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM)
        self.addCleanup(self.events.close)
        self.events.settimeout(8)
        self.events.bind(str(self.root / "events"))
        self.hook = self.root / "on exit"
        self.hook.write_text("""#!/usr/bin/env python3
import json, pathlib, socket, sys
path = pathlib.Path(sys.argv[1])
event = json.loads(path.read_text())
assert pathlib.Path(event["log"]).exists()
with socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM) as sock:
    sock.sendto(str(path).encode(), "events")
""")
        self.hook.chmod(0o700)

    def launch(self, *command, **env):
        return subprocess.run(
            [sys.executable, CLI, "--callback", self.hook, "--", *command],
            env={**self.env, **env}, cwd=self.root, timeout=10,
            capture_output=True, text=True,
        )

    def receive(self, launch):
        self.assertEqual(0, launch.returncode, launch.stderr)
        directory = Path(json.loads(launch.stdout)["directory"])
        event = Path(self.events.recv(4096).decode())
        self.assertEqual(directory / "result.json", event)
        result = json.loads(event.read_text())
        self.assertEqual(directory / "output.log", Path(result["log"]))
        return result["exit"], Path(result["log"]).read_text()

    def test_launcher_returns_before_completion_and_preserves_argv(self):
        gate = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.addCleanup(gate.close)
        gate.bind(str(self.root / "release"))
        gate.listen()
        gate.settimeout(8)
        launch = self.launch(sys.executable, "-c",
                             "import socket, sys; s=socket.socket(socket.AF_UNIX); "
                             "s.connect('release'); s.settimeout(8); s.recv(1); print(sys.argv[1])",
                             "a; $(exit 91)")
        # Only release the child after the launcher returned. Bound a failed launch.
        self.assertEqual(0, launch.returncode, launch.stderr)
        with gate.accept()[0] as pipe:
            pipe.sendall(b"x")
        self.assertEqual((0, "a; $(exit 91)\n"), self.receive(launch))

    def test_group_cancellation_reports_signal(self):
        launch = self.launch(sys.executable, "-c",
                             "import socket; s=socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM); "
                             "s.bind('child'); s.sendto(b'ready', 'events'); s.settimeout(8); s.recv(1)")
        self.assertEqual(b"ready", self.events.recv(64))
        os.killpg(json.loads(launch.stdout)["pid"], signal.SIGTERM)
        self.assertEqual(-signal.SIGTERM, self.receive(launch)[0])

    def test_notification_failure_keeps_command_result_without_retry(self):
        self.hook.write_text("#!/bin/sh\necho attempt >> attempts\nexit 9\n")
        worker = subprocess.run(
            [sys.executable, CLI, "--worker-dir", self.root, "--callback", self.hook,
             "--", sys.executable, "-c", "pass"],
            cwd=self.root, env=self.env, capture_output=True, text=True, timeout=10,
        )
        self.assertEqual(1, worker.returncode)
        self.assertIn("Notification failed", worker.stderr)
        self.assertEqual("attempt\n", (self.root / "attempts").read_text())
        self.assertEqual(0, json.loads((self.root / "result.json").read_text())["exit"])

    def test_failure_is_delivered_with_stderr(self):
        result = self.receive(self.launch(sys.executable, "-c",
                              "import sys; print('failed', file=sys.stderr); sys.exit(7)"))
        self.assertEqual((7, "failed\n"), result)

    def test_missing_command_still_delivers(self):
        self.assertEqual(127, self.receive(self.launch("./missing"))[0])

    def test_missing_callback_prevents_launch(self):
        self.hook.unlink()
        self.assertEqual(2, self.launch("touch", "ran").returncode)
        self.assertFalse((self.root / ".remote-runs").exists())

    def test_remote_timeout_arrives_after_cleanup(self):
        ssh = self.root / "ssh"
        ssh.write_text(FAKE_SSH)
        ssh.chmod(0o700)
        trace = self.root / "trace"
        code, output = self.receive(self.launch(
            SCRIPTS / "swarm" / "remote-run.sh", HOST, "--", "true",
            REMOTE_RUN_SSH=str(ssh), FAKE_SSH_LOG=str(trace), FAKE_SSH_MODE="timeout",
        ))
        self.assertEqual(4, code, output)
        self.assertIn("remote timeout", output)
        self.assertEqual(3, len(trace.read_text().splitlines()))
