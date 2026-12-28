import sqlite3
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "catalog"))
import update as publisher

ROW = [
    "audiobookmp3",
    "https://audiobook-mp3.com/uk-audio-1-book",
    "uk",
    1,
    "Крила",
    "Ліна Костенко",
]


class CatalogTests(unittest.TestCase):
    def test_only_public_book_paths(self):
        for url in (
            "https://127.0.0.1/book",
            ROW[1] + "?token=a",
            ROW[1] + "#fragment",
            ROW[1] + "/../x",
            "https://audiobook-mp3.com/ru-audio-1-book",
            "https://audiobook-mp3.com.evil.example/uk-audio-1-book",
        ):
            with self.subTest(url=url):
                self.assertFalse(publisher.accepted([ROW[0], url, *ROW[2:]]))
        for i, value in (
            (0, "local"),
            (2, "ru"),
            (3, -1),
            (4, "Крила (уривок)"),
            (5, "a\nb"),
            (5, "a\u202eb"),
        ):
            row = ROW.copy()
            row[i] = value
            self.assertFalse(publisher.accepted(row))

    def test_idempotent_transaction_and_search(self):
        db = sqlite3.connect(":memory:")
        db.executescript("""
        CREATE TABLE links(work_key,title,author,language,source_id,page_url,duration_seconds,
          PRIMARY KEY(source_id,page_url));
        CREATE VIRTUAL TABLE search USING fts5(title,author,content=links,content_rowid=rowid);
        """)
        self.addCleanup(db.close)
        self.assertEqual(publisher.append(db, [ROW, ROW], 1), 1)
        self.assertEqual(publisher.append(db, [ROW], 1), 0)
        second = [ROW[0], ROW[1] + "-two", *ROW[2:]]
        with self.assertRaises(ValueError):
            publisher.append(db, [second], 0)
        with self.assertRaises(ValueError):
            publisher.append(db, [second, []], 5)
        self.assertEqual(db.execute("select count(*) from links").fetchone(), (1,))
        self.assertEqual(
            db.execute(
                "select title from search where search match 'крила'"
            ).fetchall(),
            [("Крила",)],
        )

    def test_unexpected_master_is_never_overwritten(self):
        import tempfile

        with (
            tempfile.TemporaryDirectory() as directory,
            patch.object(publisher, "ROOT", Path(directory)),
            patch.object(publisher, "ssh", return_value=b"changed") as ssh,
        ):
            stage = Path(directory) / "pending"
            stage.mkdir()
            (stage / "previous").write_text('{"catalog.sqlite":"expected"}')
            (stage / "catalog.sqlite").write_bytes(b"new")
            with self.assertRaises(RuntimeError):
                publisher.publish()
            self.assertEqual(ssh.call_count, 1)
            self.assertTrue(stage.exists())
