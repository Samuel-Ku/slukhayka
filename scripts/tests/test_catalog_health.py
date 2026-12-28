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
from xml.sax.saxutils import escape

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

    def test_assessment_cli_redacts_and_preserves_both_files(self):
        assessment_path = Path(self.temp.name) / 'private-assessments.xml'
        assessment_path.write_text(export([
            ('WRONG_WORK', 'CONFIRMED', False),
            ('ADVERTISEMENT', 'SUSPECTED', False),
            ('DUPLICATE_AUDIO', 'SUSPECTED', True),
        ]))
        self.db.commit()
        before_db, before_xml = self.path.read_bytes(), assessment_path.read_bytes()
        output, errors = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(errors):
            self.assertEqual(0, health.main(['--test-db', str(self.path), '--test-assessments', str(assessment_path)]))
        self.assertEqual(before_db, self.path.read_bytes())
        self.assertEqual(before_xml, assessment_path.read_bytes())
        text = output.getvalue() + errors.getvalue()
        for secret in ('PRIVATE', 'secret.example', 'credential', 'edition-', 'soundbooks', str(assessment_path)):
            self.assertNotIn(secret, text)
        metrics = json.loads(output.getvalue())['metrics']
        for name, count in [('confirmed_content_mismatches', 1), ('content_rechecks', 2), ('content_complaints', 1)]:
            self.assertEqual(count, metrics[name]['count'])
            self.assertEqual(count, len(metrics[name]['ids']))

    def test_assessment_cli_reads_at_most_limit_plus_one_byte(self):
        self.db.commit()
        stream = io.BytesIO(b'x' * 4_000_001)
        with patch.object(stream, 'read', wraps=stream.read) as read, patch.object(Path, 'open', return_value=stream) as opened, contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(0, health.main(['--test-db', str(self.path), '--test-assessments', 'fixture.xml']))
            read.assert_called_once_with(4_000_001)
        opened.assert_called_once_with('rb')
        metrics = json.loads(output.getvalue())['metrics']
        self.assertEqual('unavailable', metrics['content_complaints']['status'])

    def test_missing_assessment_does_not_hide_database_metrics(self):
        self.db.commit()
        with contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(0, health.main(['--test-db', str(self.path), '--test-assessments', str(Path(self.temp.name) / 'missing.xml')]))
        metrics = json.loads(output.getvalue())['metrics']
        self.assertEqual('available', metrics['unique_works']['status'])
        self.assertEqual('unavailable', metrics['content_complaints']['status'])


    def test_source_success_cli_is_read_only_and_redacts_identifiers(self):
        cooldowns = Path(self.temp.name) / 'private-cooldowns.tsv'
        cooldowns.write_text('https://private.example/token\t0\t0\t0\t700\n'
                             'personal-source\t2\t900\t120000\t600')
        self.db.commit()
        before_db, before_export = self.path.read_bytes(), cooldowns.read_bytes()
        output, errors = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(errors), patch.object(health.time, 'time_ns', return_value=1_000_000_000):
            self.assertEqual(0, health.main(['--test-db', str(self.path), '--test-source-cooldowns', str(cooldowns)]))
        self.assertEqual(before_db, self.path.read_bytes())
        self.assertEqual(before_export, cooldowns.read_bytes())
        result = json.loads(output.getvalue())
        self.assertEqual({'status': 'available', 'epoch_millis': 700}, result['metrics']['last_success'])
        self.assertIn('not catalog freshness', result['definitions']['last_success'])
        for secret in ('private.example', 'personal-source', str(cooldowns)):
            self.assertNotIn(secret, output.getvalue() + errors.getvalue())

    def test_missing_or_unreadable_source_export_keeps_other_metrics(self):
        self.db.commit()
        for contents in (None, b'\xff'):
            path = Path(self.temp.name) / 'missing-or-invalid.tsv'
            if contents is not None:
                path.write_bytes(contents)
            with contextlib.redirect_stdout(io.StringIO()) as output:
                self.assertEqual(0, health.main(['--test-db', str(self.path), '--test-source-cooldowns', str(path)]))
            metrics = json.loads(output.getvalue())['metrics']
            self.assertEqual('unavailable', metrics['last_success']['status'])
            self.assertEqual('available', metrics['unique_works']['status'])

    def test_source_export_cli_reads_at_most_limit_plus_one_byte(self):
        self.db.commit()
        stream = io.BytesIO(b'x' * 4_000_001)
        with patch.object(stream, 'read', wraps=stream.read) as read, patch.object(Path, 'open', return_value=stream), contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(0, health.main(['--test-db', str(self.path), '--test-source-cooldowns', 'fixture.tsv']))
            read.assert_called_once_with(4_000_001)
        self.assertEqual('unavailable', json.loads(output.getvalue())['metrics']['last_success']['status'])


class SourceSuccessTest(unittest.TestCase):
    def test_latest_success_survives_failure_and_legacy_rows(self):
        text = 'old\t1\t100\t60000\nready\t0\t0\t0\t600\nfailed\t2\t900\t120000\t800\n'
        self.assertEqual({'status': 'available', 'epoch_millis': 800}, health.source_last_success(text, 1000))

    def test_absence_legacy_and_no_success_are_unknown(self):
        for text in (None, '', 'old\t1\t100\t60000', 'new\t0\t0\t0\t'):
            with self.subTest(text=text):
                self.assertEqual('unavailable', health.source_last_success(text, 1000)['status'])

    def test_invalid_export_does_not_salvage_a_plausible_success(self):
        invalid = [
            'missing', 's\t0\t0\t0\t100\textra', ' \t0\t0\t0\t100',
            's\t-1\t0\t0\t100', 's\t2147483648\t0\t0\t100',
            's\t0\t1001\t0\t100', 's\t0\t0\t0\t1001',
            's\t0\t0\t0\t-1', 's\t0\t0\t0\tnan',
            's\t0\t0\t0\t١', 's\t0\t0\t9223372036854775808\t100',
            's\t0\t0\t0\t' + '9' * 5000,
            'same\t0\t0\t0\t100\nsame\t0\t0\t0\t200',
            'x' * 4_000_001,
        ]
        for text in invalid:
            with self.subTest(text=text[:80]):
                result = health.source_last_success('valid\t0\t0\t0\t50\n' + text, 1000)
                self.assertEqual('unavailable', result['status'])
                self.assertNotIn('epoch_millis', result)


def export(rows):
    body = []
    for index, (finding, confidence, automatic) in enumerate(rows):
        source, edition = 'soundbooks', f'edition-{index}'
        key = f'{len(source)}:{source}:{edition}'
        row = dict(source=source, edition=edition, finding=finding, confidence=confidence,
                   at=100 + index, evidence='PRIVATE NOTE https://secret.example/audio?token=credential')
        body.append(f'<string name="{key}">{escape(json.dumps(row))}</string>')
        body.append(f'<long name="revision:{key}" value="1"/>')
        body.append(f'<boolean name="automatic:{key}" value="{str(automatic).lower()}"/>')
    return '<map>' + ''.join(body) + '</map>'


class AssessmentTest(unittest.TestCase):
    def test_exact_counts_redaction_and_distinct_confirmation(self):
        result = health.assessment_metrics(export([
            ('WRONG_WORK', 'CONFIRMED', False), ('ADVERTISEMENT', 'SUSPECTED', False),
            ('DUPLICATE_AUDIO', 'SUSPECTED', True), ('ABRIDGED', 'CONFIRMED', False),
        ]), 200)
        for name, count in [('confirmed_content_mismatches', 1), ('content_rechecks', 2), ('content_complaints', 1)]:
            self.assertEqual(count, result[name]['count'])
            self.assertEqual(count, len(result[name]['ids']))
        self.assertEqual(103, result['last_content_assessment']['epoch_millis'])
        text = json.dumps(result)
        for private in ['PRIVATE', 'secret.example', 'credential', 'edition-', 'soundbooks']:
            self.assertNotIn(private, text)

    def test_absence_corrupt_and_future_are_unknown_not_zero(self):
        for text in [None, '<map><string>bad</string></map>', '<map>', export([('WRONG_WORK', 'CONFIRMED', False)])]:
            result = health.assessment_metrics(text, 99)
            self.assertEqual('unavailable', result['confirmed_content_mismatches']['status'])
            self.assertNotIn('count', result['confirmed_content_mismatches'])

    def test_authoritative_empty_export_is_zero_without_claiming_last_success(self):
        result = health.assessment_metrics('<map/>', 200)
        self.assertEqual(0, result['content_complaints']['count'])
        self.assertEqual('unavailable', result['last_content_assessment']['status'])

    def test_dtd_is_rejected(self):
        result = health.assessment_metrics('<!DOCTYPE map [<!ENTITY x "secret">]><map/>', 200)
        self.assertEqual('unavailable', result['content_rechecks']['status'])

    def test_invalid_export_never_claims_zero_or_manual_complaint(self):
        valid = export([('DUPLICATE_AUDIO', 'SUSPECTED', True)])
        invalid = [
            '<map><garbage/></map>',
            '<map><int name="revision:10:soundbooks:edition-0" value="1"/></map>',
            valid.replace('value="true"', 'value="broken"'),
            valid.replace('</map>', '<boolean name="automatic:10:soundbooks:edition-0" value="false"/></map>'),
            valid.replace('value="1"', 'value="bad"'),
            valid.replace('</map>', '<long name="revision:10:soundbooks:edition-0" value="2"/></map>'),
        ]
        for text in invalid:
            with self.subTest(text=text):
                result = health.assessment_metrics(text, 200)
                for name in ('confirmed_content_mismatches', 'content_rechecks', 'content_complaints'):
                    self.assertEqual('unavailable', result[name]['status'])
                    self.assertNotIn('count', result[name])

    def test_missing_blank_or_invalid_evidence_is_not_a_confirmed_assessment(self):
        for evidence in (None, '', '  \n', 12):
            row = dict(source='source', edition='edition', finding='WRONG_WORK', confidence='CONFIRMED', at=100)
            if evidence is not None:
                row['evidence'] = evidence
            text = '<map><string name="6:source:edition">' + escape(json.dumps(row)) + '</string></map>'
            with self.subTest(evidence=evidence):
                self.assertEqual('unavailable', health.assessment_metrics(text, 200)['confirmed_content_mismatches']['status'])

    def test_revision_only_export_after_clearing_automatic_finding_is_empty(self):
        result = health.assessment_metrics('<map><long name="revision:6:source:edition" value="3"/></map>', 200)
        self.assertEqual(0, result['content_rechecks']['count'])
        self.assertEqual(0, result['content_complaints']['count'])

    def test_android_utf16_source_key_length(self):
        row = dict(source='📚', edition='edition', finding='FULL_TEXT', confidence='CONFIRMED', at=100, evidence='Reviewed')
        text = '<map><string name="2:📚:edition">' + escape(json.dumps(row)) + '</string></map>'
        self.assertEqual(100, health.assessment_metrics(text, 200)['last_content_assessment']['epoch_millis'])


if __name__ == '__main__':
    unittest.main()
