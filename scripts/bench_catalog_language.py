"""SQLite in memory, Room schema 56. Run from the repository root.

python3 scripts/bench_catalog_language.py 100 1000 10000
git show 4a159a40:app/src/main/java/com/slukhayka/audiobooks/data/db/AudiobookDao.kt \
    | python3 scripts/bench_catalog_language.py --stdin 100 1000
"""
import argparse
import json
from pathlib import Path
import re
import sqlite3
from statistics import median
import sys
from time import perf_counter

APP = Path(__file__).resolve().parents[1] / "app"
DAO = APP / "src/main/java/com/slukhayka/audiobooks/data/db/AudiobookDao.kt"
SCHEMA = APP / "schemas/com.slukhayka.audiobooks.data.db.AudiobookDatabase/56.json"
SORTS = ("pagedWorksFeedRecent", "pagedWorksFeedByTitle")
COUNT = "observeFilteredWorkCount"


def database():
    db = sqlite3.connect(":memory:")
    for table in json.loads(SCHEMA.read_text())["database"]["entities"]:
        for item in [table, *table.get("indices", [])]:
            db.execute(item["createSql"].replace("${TABLE_NAME}", table["tableName"]))
    return db


def query(source, method):
    before, found, _ = source.partition("fun " + method + "(")
    if not found:
        raise ValueError(method)
    sql = before.rsplit('"""', 2)[1]
    # Expand the same shared predicates Room sees, including the policy limit.
    for name in ("WORK_FEED_FILTER", "PLAYABLE_MATCHING_EDITION",
                 "MATCHING_EDITION_FILTER", "FRESH_EDITION_AVAILABILITY"):
        if "$" + name in sql:
            fragment = source.split('const val ' + name + ' = """', 1)[1].split('"""', 1)[0]
            sql = sql.replace("$" + name, fragment)
    ttl = "${EditionAvailabilityPolicy.MAX_TTL_SECONDS}"
    if ttl in sql:
        policy = DAO.parent.parent / "facets/EditionAvailabilityPolicy.kt"
        value = re.search(r"const val MAX_TTL_SECONDS = ([0-9_]+)", policy.read_text())
        sql = sql.replace(ttl, value.group(1).replace("_", ""))
    return sql


def bindings(sql, **options):
    return {**dict.fromkeys(re.findall(r":(\w+)", sql), 0),
            "catalogLanguages": "uk", **options}


def work(db, key, title, added):
    db.execute("INSERT INTO works(id,mergeKey,title,author,addedAt) VALUES(?,?,?,'a',?)",
               (key, key, title, added))
    db.execute("""INSERT INTO work_sources(id,workId,sourceId,sourceUrl,streamOnly,addedAt)
                  VALUES(?,?,'s',?,1,0)""", (key, key, "https://example.org/" + key))


def entry(db, key, owner):
    db.execute("""INSERT INTO library_entries
                  (id,workId,origin,isFavorite,createdAt,downloadProgress,downloadState)
                  VALUES(?,?,'LOCAL',0,0,0,'NONE')""", (key, owner))


def edition(db, key, owner, language):
    db.execute("""INSERT INTO editions
                  (id,workId,language,narrator,totalChapters,totalDurationSeconds,addedAt)
                  VALUES(?,?,?,'a',1,100,0)""", (key, owner, language))


def benchmark(db, source, size):
    for method in (*SORTS, COUNT):
        sql = query(source, method)
        cases = [("count", sql)] if method == COUNT else [
            ("count", f"SELECT COUNT(*) FROM ({sql})"), ("page", sql + " LIMIT 30")]
        for active in (0, 1):
            params = bindings(sql, catalogLanguageActive=active)
            for case, statement in cases:
                samples = []
                for _ in range(4):
                    start = perf_counter()
                    rows = db.execute(statement, params).fetchall()
                    samples.append((perf_counter() - start) * 1000)
                print(size, method, active, case, rows[0][0] if rows else "empty",
                      f"{median(samples[1:]):.3f} ms", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stdin", action="store_true", help="read DAO from stdin")
    parser.add_argument("sizes", type=int, nargs="+")
    args = parser.parse_args()
    source = sys.stdin.read() if args.stdin else DAO.read_text()
    print("SQLite", sqlite3.sqlite_version)
    db = database()
    previous = 0
    for size in sorted(args.sizes):
        for i in range(previous, size):
            key = f"w{i}"
            work(db, key, key, i)
            entry(db, f"b{i}", key)
            edition(db, key, f"b{i}", "uk" if i % 2 else "en")
        benchmark(db, source, size)
        previous = size
    db.close()
