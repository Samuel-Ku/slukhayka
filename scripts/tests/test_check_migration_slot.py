import os
from pathlib import Path
import subprocess
import tempfile
import unittest


GUARD = Path(__file__).resolve().parents[1] / "check-migration-slot.sh"


class MigrationSlotTest(unittest.TestCase):
    def test_equal_schemas_skip_blob_reads_but_keep_version_checks(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
            schema = root / "app/schemas/com.slukhayka.audiobooks.data.db.AudiobookDatabase/8.json"
            db = root / "app/src/main/java/com/slukhayka/audiobooks/data/db/AudiobookDatabase.kt"
            for path in (schema, db):
                path.parent.mkdir(parents=True)

            def git(*args):
                subprocess.run(["git", "-c", "user.name=test", "-c", "user.email=test@example.org",
                                *args], cwd=root, env=env, check=True)

            def check():
                return subprocess.run(["bash", str(GUARD), "base", "HEAD"], cwd=root,
                                      env=dict(env, GIT_TRACE="1"), text=True, capture_output=True)

            git("init", "-q")
            schema.write_text("{}")
            db.write_text("version = 8")
            git("add", "app")
            git("commit", "-qm", "base")
            git("tag", "base")
            same = check()
            self.assertEqual(same.returncode, 0, same.stderr)
            self.assertNotIn("git show base:app/schemas/", same.stderr)

            db.write_text("version = 9")
            git("commit", "-qam", "version only")
            self.assertIn("слот уже зайнято", check().stdout)

            schema.write_text('{"changed":true}')
            git("commit", "-qam", "rewrite schema")
            conflict = check()
            self.assertEqual(conflict.returncode, 1)
            self.assertIn("слот міграції зайнято", conflict.stdout)
