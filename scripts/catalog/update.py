"""Owner-side publisher. No private key, SSH agent or SQLite on the worker."""

import base64
import fcntl
import gzip
import hashlib
import json
import os
import re
from pathlib import Path
import shlex
import shutil
import sqlite3
import subprocess
import sys
import time

from validate import accepted, merge_key

ROOT = Path.home() / ".local/share/slukhayka-catalog"
DB = "catalog.sqlite"
TSV = "catalog-v1.tsv"
TARGET = {
    DB: "/var/lib/slukhayka-catalog/" + DB,
    TSV: "/var/lib/slukhayka-snapshot/" + TSV,
}


def ssh(host, command, payload=b"", timeout=120):
    result = subprocess.run(
        [
            "/usr/bin/ssh",
            "-oBatchMode=yes",
            "-oForwardAgent=no",
            "-oStrictHostKeyChecking=yes",
            "-F",
            str(ROOT / "ssh_config"),
            "dsh-agent",
            "ssh -oBatchMode=yes -oForwardAgent=no -oStrictHostKeyChecking=yes "
            + host
            + " "
            + shlex.quote(command),
        ],
        input=payload,
        stdout=subprocess.PIPE,
        timeout=timeout,
        check=True,
    )
    return result.stdout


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


def signed(db):
    rows = db.execute(
        "SELECT source_id,page_url,language,coalesce(duration_seconds,0),title,author FROM links ORDER BY rowid"
    ).fetchall()
    revision = max(
        int(time.time()),
        1 + int((ROOT / TSV).read_bytes().split(b"\n", 2)[1].split(b"\t")[1]),
    )
    body = f"slukhayka-v1\t{revision}\t{len(rows)}\n"
    body += "".join("\t".join(map(str, row)) + "\n" for row in rows)
    if len(rows) > 80000 or any(row[2] == "ru" for row in rows):
        raise ValueError("invalid snapshot")
    data = body.encode()
    sig = subprocess.run(
        ["/usr/bin/openssl", "dgst", "-sha256", "-sign", str(ROOT / "signing.pem")],
        input=data,
        stdout=subprocess.PIPE,
        check=True,
    ).stdout
    snapshot = base64.b64encode(sig) + b"\n" + data
    if len(snapshot) > 8 * 1024 * 1024:
        raise ValueError("oversized snapshot")
    return snapshot


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def publish():
    # A pending pair is immutable. A retry can finish either rename after interruption.
    pending = ROOT / "pending"
    old = json.loads((pending / "previous").read_text())
    for name, target in TARGET.items():
        new = digest(pending / name)
        remote = ssh("openclaw-home", "sudo -n sha256sum " + target).decode().split()[0]
        if remote == new:
            continue
        if remote != old[name]:
            raise RuntimeError("unexpected server version")
        group, mode = ("slukhcatalog", "0440") if name == DB else ("root", "0444")
        stage = target + ".next"
        command = f"""set -eu
gzip -dc | sudo -n install -o root -g {group} -m {mode} /dev/stdin {stage}
test "$(sudo -n sha256sum {stage})" = "{new}  {stage}"
test "$(sudo -n sha256sum {target})" = "{remote}  {target}"
sudo -n mv -fT {stage} {target}
sudo -n sha256sum {target}"""
        result = ssh(
            "openclaw-home", command, gzip.compress((pending / name).read_bytes())
        )
        if result.decode().split()[0] != new:
            raise RuntimeError("upload mismatch")
    for name in TARGET:
        shutil.copyfile(pending / name, ROOT / (name + ".tmp"))
        os.replace(ROOT / (name + ".tmp"), ROOT / name)
    pending.rename(ROOT / "published")
    print("published", digest(ROOT / TSV))


def main():
    os.umask(0o077)
    lock = (ROOT / "lock").open("a")
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    if sys.argv[1:2] == ["--prepare"] and (ROOT / "pending").exists():
        raise RuntimeError("finish pending update first")
    if (ROOT / "pending").exists():
        publish()
        return
    if sys.argv[1:] == ["--publish"]:
        raise RuntimeError("no prepared snapshot")
    manual = len(sys.argv) == 3 and sys.argv[1] == "--prepare"
    if manual:
        rows = [
            row
            for path in sorted(Path(sys.argv[2]).glob("*.jsonl"))
            for line in path.read_text().splitlines()
            if accepted(row := json.loads(line))
        ]
    else:
        response = ssh(
            "dragonborn",
            "cd ~/.local/share/slukhayka-harvest && python3 -Es scripts/catalog/collect.py | head -c 1000001",
            timeout=600,
        )
        if len(response) > 1000000:
            raise ValueError("oversized harvest")
        rows = json.loads(response)
        if not isinstance(rows, list) or not 1 <= len(rows) <= 600:
            raise ValueError("unexpected harvest")
    import tempfile

    with tempfile.TemporaryDirectory(dir=ROOT) as temp:
        stage = Path(temp)
        shutil.copyfile(ROOT / DB, stage / DB)
        db = sqlite3.connect(stage / DB)
        try:
            added = append(db, rows, 20000 if manual else 200)
            print(
                time.ctime(),
                "received",
                len(rows),
                "added",
                added,
                "uk links/keys",
                db.execute(
                    "select count(*),count(distinct work_key) from links where language='uk'"
                ).fetchone(),
            )
            if not added:
                return
            (stage / TSV).write_bytes(signed(db))
        finally:
            db.close()
        (stage / "previous").write_text(
            json.dumps({name: digest(ROOT / name) for name in TARGET})
        )
        if (ROOT / "published").exists():
            shutil.rmtree(ROOT / "published")
        stage.rename(ROOT / "pending")
    if not manual:
        publish()


if __name__ == "__main__":
    main()
