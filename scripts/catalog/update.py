"""Networkless publisher on openclaw-home. Only systemd supplies the signing credential."""

import base64
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import time
import tempfile

from validate import accepted, merge_key

DB = Path("/var/lib/slukhayka-catalog/catalog.sqlite")
TSV = Path("/var/lib/slukhayka-snapshot/catalog-v1.tsv")
INPUT = Path("/var/lib/slukhayka-input/rows.json")
PIN = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEy5uPSFJUm5rEbypPNiMHSH/2cDYGqcV6pNkBFbfu87sjerF6MmvR9hbug0GY2HZHWN6d9/Z1ymMZFj3ce59w7w=="


def append(db, rows, limit):
    db.execute("PRAGMA foreign_keys=ON")
    with db:
        initial = db.total_changes
        for row in rows:
            if not accepted(row):
                raise ValueError("invalid collector record")
            src, url, lang, seconds, title, author = row
            if src == "audiobookmp3" and title.casefold().startswith(
                author.casefold() + " "
            ):
                short = re.sub(r"^\s*[-–—|]\s*", "", title[len(author) :], count=1)
                if short != title[len(author) :] and merge_key(short, author):
                    title = short
            db.execute(
                "INSERT INTO links VALUES (?,?,?,?,?,?,?) ON CONFLICT(source_id,page_url) DO NOTHING",
                (merge_key(title, author), title, author, lang, src, url, seconds),
            )
        added = db.total_changes - initial
        if added > limit:
            raise ValueError("unexpected growth")
        if added:
            db.execute("INSERT INTO search(search) VALUES('rebuild')")
            db.execute("INSERT INTO search(search,rank) VALUES('integrity-check',1)")
            if db.execute("pragma integrity_check").fetchone() != ("ok",):
                raise ValueError("integrity")
    return added


def publish(db, snapshot, key):
    public = subprocess.check_output(
        ["/usr/bin/openssl", "pkey", "-in", str(key), "-pubout", "-outform", "DER"]
    )
    if base64.b64encode(public).decode() != PIN:
        raise ValueError("unexpected signing key")
    rows = db.execute(
        "SELECT source_id,page_url,language,coalesce(duration_seconds,0),title,author FROM links ORDER BY rowid"
    ).fetchall()
    if not 1 <= len(rows) <= 80000 or any(row[2] == "ru" for row in rows):
        raise ValueError("invalid snapshot")
    data = "".join("\t".join(map(str, row)) + "\n" for row in rows).encode()
    revision = int(time.time())
    if snapshot.exists():
        previous = snapshot.read_bytes()
        signature, header, prior = previous.split(b"\n", 2)
        revision = max(revision, int(header.split(b"\t")[1]) + 1)
        if prior == data and signature:
            # Vault rotation or corruption must trigger a new signature, even on a quiet day.
            with tempfile.TemporaryDirectory() as work:
                pub = Path(work) / "public.der"
                sig = Path(work) / "sig"
                pub.write_bytes(public)
                sig.write_bytes(base64.b64decode(signature))
                check = subprocess.run(
                    [
                        "/usr/bin/openssl",
                        "dgst",
                        "-sha256",
                        "-keyform",
                        "DER",
                        "-verify",
                        str(pub),
                        "-signature",
                        str(sig),
                    ],
                    input=header + b"\n" + data,
                    capture_output=True,
                )
                if check.returncode == 0:
                    return False
    body = f"slukhayka-v1\t{revision}\t{len(rows)}\n".encode() + data
    sig = subprocess.check_output(
        ["/usr/bin/openssl", "dgst", "-sha256", "-sign", str(key)], input=body
    )
    content = base64.b64encode(sig) + b"\n" + body
    if len(content) > 8 * 1024 * 1024:
        raise ValueError("oversized snapshot")
    with tempfile.TemporaryDirectory(dir=snapshot.parent) as temp:
        target = Path(temp) / "new.tsv"
        with target.open("xb") as stream:
            stream.write(content)
            stream.flush()
            os.fsync(stream.fileno())
        target.chmod(0o444)
        target.replace(snapshot)
    return True


def main():
    key = Path(os.environ["CREDENTIALS_DIRECTORY"]) / "signing.pem"
    with INPUT.open("rb") as stream:
        payload = stream.read(1000001)
    if len(payload) > 1000000:
        raise ValueError("oversized harvest")
    rows = json.loads(payload)
    if not isinstance(rows, list) or not 1 <= len(rows) <= 600:
        raise ValueError("unexpected harvest")
    db = sqlite3.connect(DB.as_uri() + "?mode=rw", uri=True)
    try:
        added = append(db, rows, 200)
        # Rebuild from committed SQLite even after a crash between commit and rename.
        changed = publish(db, TSV, key)
        print("received", len(rows), "added", added, "published", changed)
    finally:
        db.close()


if __name__ == "__main__":
    main()
