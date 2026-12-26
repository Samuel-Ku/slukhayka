#!/usr/bin/env python3
"""Offline Q32 diagnostics for an explicitly supplied local test database.

Never discovers or pulls a listener database. IDs are SHA-256 pseudonyms, so
joining the same entity across metrics is possible without printing its data.
Counts describe persisted rows, not live source health or playback guarantees.
"""
import argparse
from contextlib import closing
import hashlib
import json
from pathlib import Path
import sqlite3
import time


def stable_id(value):
    return 'sha256:' + hashlib.sha256(str(value).encode('utf-8')).hexdigest()


def report(connection, now_millis=None):
    """Return metrics with count == len(ids), or an explicit unavailable reason."""
    if now_millis is None:
        now_millis = time.time_ns() // 1_000_000
    queries = {
        'unique_works': 'SELECT DISTINCT id FROM works',
        'available_renditions': '''SELECT DISTINCT e.id FROM editions e
            JOIN edition_facets f ON f.editionId=e.id
            WHERE f.availabilityAvailable=1
              AND f.availabilityObservedAtMillis>=0
              AND f.availabilityTtlSeconds BETWEEN 1 AND 2592000
              AND ? >= f.availabilityObservedAtMillis
              AND ? - f.availabilityObservedAtMillis < f.availabilityTtlSeconds * 1000''',
        'failed_launches': 'SELECT DISTINCT id FROM playback_failures',
        'genre_gaps': '''SELECT DISTINCT w.id FROM works w WHERE NOT EXISTS
            (SELECT 1 FROM work_genres g WHERE g.workId=w.id)''',
        'cover_gaps': '''SELECT DISTINCT id FROM works
            WHERE coverImageUrl IS NULL OR trim(coverImageUrl)='' ''',
        'duplicate_works': '''SELECT DISTINCT id FROM works WHERE mergeKey IN
            (SELECT mergeKey FROM works WHERE trim(mergeKey)<>''
             GROUP BY mergeKey HAVING count(DISTINCT id)>1)''',
    }
    metrics = {}
    for name, query in queries.items():
        try:
            ids = sorted({stable_id(row[0]) for row in connection.execute(query, (now_millis, now_millis) if name == 'available_renditions' else ())})
            metrics[name] = {'status': 'available', 'count': len(ids), 'ids': ids}
        except sqlite3.OperationalError:
            metrics[name] = {'status': 'unavailable', 'reason': 'required schema unavailable'}
    for name in ('broken_sources', 'complaints', 'last_success'):
        metrics[name] = {'status': 'unavailable', 'reason': 'no persisted catalog record'}
    try:
        timestamp = connection.execute('SELECT max(fetchedAt) FROM feed_snapshots').fetchone()[0]
        # Only numeric timestamps leave the boundary, never arbitrary stored text.
        if isinstance(timestamp, (int, float)):
            metrics['last_catalog_snapshot'] = {'status': 'available', 'epoch_millis': timestamp}
        else:
            metrics['last_catalog_snapshot'] = {'status': 'unavailable', 'reason': 'no snapshot timestamp'}
    except sqlite3.OperationalError:
        metrics['last_catalog_snapshot'] = {'status': 'unavailable', 'reason': 'required schema unavailable'}
    return {'scope': 'local test database only; persisted observations, not live checks',
            'id_format': 'sha256 of stored stable ID',
            'as_of_epoch_millis': now_millis,
            'definitions': {'available_renditions': 'distinct editions with availability=true and fresh assertions under EditionAvailabilityPolicy',
                            'failed_launches': 'recorded playback failure IDs, not inferred launch attempts',
                            'duplicate_works': 'work IDs sharing a nonempty exact mergeKey'},
            'metrics': metrics}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--test-db', required=True, type=Path,
                        help='existing synthetic/test SQLite file only; never supply a user database')
    args = parser.parse_args(argv)
    try:
        path = args.test_db.resolve(strict=True)
        if not path.is_file():
            raise ValueError()
        with closing(sqlite3.connect(path.as_uri() + '?mode=ro', uri=True)) as connection:
            connection.execute('PRAGMA query_only=ON')
            result = report(connection)
    except (OSError, sqlite3.Error, ValueError):
        parser.exit(2, 'catalog health: cannot read the supplied test database\n')
    print(json.dumps(result, sort_keys=True, indent=2))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
