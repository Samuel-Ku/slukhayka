import sqlite3
import sys
import unittest
from pathlib import Path
from unittest.mock import patch
import subprocess
import tempfile
import base64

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

    def test_rotate_and_resume_without_new_links(self):
        with tempfile.TemporaryDirectory() as work, sqlite3.connect(":memory:") as db:
            db.execute(
                "CREATE TABLE links(source_id,page_url,language,duration_seconds,title,author)"
            )
            db.execute("INSERT INTO links VALUES (?,?,?,?,?,?)", ROW)
            key = Path(work) / "test.pem"
            snapshot = Path(work) / "snapshot.tsv"
            subprocess.run(
                [
                    "openssl",
                    "genpkey",
                    "-algorithm",
                    "EC",
                    "-pkeyopt",
                    "ec_paramgen_curve:prime256v1",
                    "-out",
                    str(key),
                ],
                check=True,
            )
            public = subprocess.check_output(
                ["openssl", "pkey", "-in", str(key), "-pubout", "-outform", "DER"]
            )
            with self.assertRaises(ValueError):
                publisher.publish(db, snapshot, key)
            self.assertFalse(snapshot.exists())
            with patch.object(publisher, "PIN", base64.b64encode(public).decode()):
                self.assertTrue(publisher.publish(db, snapshot, key))
                first = snapshot.read_bytes()
                self.assertFalse(publisher.publish(db, snapshot, key))
                self.assertEqual(first, snapshot.read_bytes())
                snapshot.chmod(0o600)
                snapshot.write_bytes(b"YWJj" + first[first.index(b"\n") :])
                self.assertTrue(publisher.publish(db, snapshot, key))
                self.assertFalse(publisher.publish(db, snapshot, key))
