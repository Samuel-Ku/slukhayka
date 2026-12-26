"""Exercise offline diagnostics against the checked-in Room schema."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('catalog_health', ROOT / 'scripts/catalog_health.py')
health = importlib.util.module_from_spec(spec)
spec.loader.exec_module(health)


class CatalogHealthTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / 'fixture.sqlite'
        self.db = sqlite3.connect(self.path)
        self.addCleanup(self.db.close)
        schemas = ROOT / 'app/schemas/com.slukhayka.audiobooks.data.db.AudiobookDatabase'
        schema = json.loads(max(schemas.glob('*.json'), key=lambda p: int(p.stem)).read_text())
        wanted = {'works', 'editions', 'edition_facets', 'playback_failures', 'work_genres', 'feed_snapshots'}
        self.entities = {e['tableName']: e for e in schema['database']['entities'] if e['tableName'] in wanted}
        for name, entity in self.entities.items():
            self.db.execute(entity['createSql'].replace('${TABLE_NAME}', name))

    def insert(self, table, **values):
        row = {}
        for field in self.entities[table]['fields']:
            if field.get('notNull', False):
                row[field['columnName']] = '' if field['affinity'] == 'TEXT' else 0
        row.update(values)
        self.db.execute(f"INSERT INTO {table} ({','.join(row)}) VALUES ({','.join('?' for _ in row)})", list(row.values()))

    def test_counts_lists_gaps_duplicates_and_privacy(self):
        for id, key, cover in [('w1', 'same', None), ('w2', 'same', 'https://secret'), ('w3', 'other', ' ')]:
            self.insert('works', id=id, mergeKey=key, coverImageUrl=cover)
        self.insert('work_genres', workId='w1', genreId='g1', sourceId='s1')
        self.insert('work_genres', workId='w1', genreId='g2', sourceId='s2')
        self.insert('editions', id='e1', workId='w1')
        self.insert('edition_facets', editionId='e1', workId='w1', availabilityAvailable=1,
                    availabilityObservedAtMillis=500, availabilityTtlSeconds=1)
        self.insert('playback_failures', id=12, streamUrl='https://private', bookId='personal')
        self.insert('feed_snapshots', sourceId='s', feedKey='f', pageCursor='', fetchedAt=123)
        self.db.commit()
        before = self.path.read_bytes()
        output = io.StringIO()
        with contextlib.redirect_stdout(output), patch.object(health.time, 'time_ns', return_value=1_000_000_000):
            self.assertEqual(0, health.main(['--test-db', str(self.path)]))
        self.assertEqual(before, self.path.read_bytes())
        text = output.getvalue()
        self.assertNotIn('https://', text)
        self.assertNotIn('personal', text)
        metrics = json.loads(text)['metrics']
        for name, ids in {'unique_works': ['w1', 'w2', 'w3'], 'genre_gaps': ['w2', 'w3'],
                          'cover_gaps': ['w1', 'w3'], 'duplicate_works': ['w1', 'w2'],
                          'available_renditions': ['e1'], 'failed_launches': [12]}.items():
            self.assertEqual(sorted(health.stable_id(i) for i in ids), metrics[name]['ids'])
            self.assertEqual(len(ids), metrics[name]['count'])
        self.assertEqual(123, metrics['last_catalog_snapshot']['epoch_millis'])
        for name in ('complaints', 'broken_sources', 'last_success'):
            self.assertEqual('unavailable', metrics[name]['status'])
            self.assertNotIn('count', metrics[name])

    def test_availability_freshness_matches_android_policy(self):
        cases = [
            ('fresh', 500, 1, 1), ('expired', 0, 1, 1),
            ('future', 1001, 1, 1), ('negative_time', -1, 1, 1),
            ('zero_ttl', 500, 0, 1), ('oversized_ttl', 500, 2592001, 1),
            ('max_ttl', 0, 2592000, 1), ('unavailable', 500, 1, 0),
            ('unknown', 500, 1, None),
        ]
        for id, observed, ttl, available in cases:
            self.insert('editions', id=id, workId='w')
            self.insert('edition_facets', editionId=id, workId='w',
                        availabilityAvailable=available,
                        availabilityObservedAtMillis=observed, availabilityTtlSeconds=ttl)
        metric = health.report(self.db, now_millis=1000)['metrics']['available_renditions']
        self.assertEqual(2, metric['count'])
        self.assertEqual(sorted(health.stable_id(i) for i in ('fresh', 'max_ttl')), metric['ids'])

    def test_missing_schema_is_unavailable_not_zero(self):
        with contextlib.closing(sqlite3.connect(':memory:')) as db:
            result = health.report(db)
        self.assertTrue(all(m['status'] == 'unavailable' for m in result['metrics'].values()))

    def test_missing_file_is_not_created_and_error_hides_path(self):
        path = Path(self.temp.name) / 'private-name.sqlite'
        errors = io.StringIO()
        with contextlib.redirect_stderr(errors), self.assertRaises(SystemExit) as raised:
            health.main(['--test-db', str(path)])
        self.assertEqual(2, raised.exception.code)
        self.assertFalse(path.exists())
        self.assertNotIn('private-name', errors.getvalue())


if __name__ == '__main__':
    unittest.main()
