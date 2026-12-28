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


def assessment_metrics(xml_text, now_millis):
    """Read the explicit #2083 synthetic SharedPreferences export, without returning text."""
    import xml.etree.ElementTree as ET
    names = ('confirmed_content_mismatches', 'content_rechecks', 'content_complaints')
    unavailable = {name: {'status': 'unavailable', 'reason': 'assessment export unavailable or invalid'} for name in names}
    unavailable['last_content_assessment'] = {'status': 'unavailable', 'reason': 'no confirmed assessment timestamp'}
    if xml_text is None:
        return unavailable
    try:
        if len(xml_text) > 4_000_000 or '<!DOCTYPE' in xml_text.upper() or '<!ENTITY' in xml_text.upper():
            return unavailable
        root = ET.fromstring(xml_text)
        if root.tag != 'map':
            return unavailable
        keys = [node.attrib['name'] for node in root]
        if len(keys) != len(set(keys)):
            return unavailable
        automatic = {}
        for node in root:
            key = node.attrib['name']
            if len(node):
                return unavailable
            if node.tag == 'boolean':
                if not key.startswith('automatic:') or node.attrib.get('value') not in {'true', 'false'}:
                    return unavailable
                automatic[key] = node.attrib['value'] == 'true'
            elif node.tag == 'long':
                value = node.attrib.get('value', '')
                if not key.startswith('revision:') or not value.isascii() or not value.isdecimal() or int(value) > 9223372036854775807:
                    return unavailable
            elif node.tag != 'string':
                return unavailable
        strings = [node for node in root if node.tag == 'string']
        ids = {name: set() for name in names}
        latest = None
        findings = {'FULL_TEXT', 'EXCERPT', 'ABRIDGED', 'ADVERTISEMENT', 'WRONG_WORK', 'DUPLICATE_AUDIO', 'MISSING_CHAPTER'}
        for node in strings:
            row = json.loads(node.text or '')
            source, edition = row['source'], row['edition']
            at, confidence, finding = row['at'], row['confidence'], row['finding']
            evidence = row['evidence']
            key = node.attrib['name']
            if not isinstance(source, str) or not source.strip() or not isinstance(edition, str) or not edition.strip() or key != f'{len(source.encode("utf-16-le")) // 2}:{source}:{edition}':
                return unavailable
            if not isinstance(evidence, str) or not evidence.strip():
                return unavailable
            if type(at) is not int or not 0 <= at <= now_millis or confidence not in {'SUSPECTED', 'CONFIRMED'} or finding not in findings:
                return unavailable
            identity = stable_id(key)
            if confidence == 'CONFIRMED':
                latest = at if latest is None else max(latest, at)
                if finding in {'ADVERTISEMENT', 'WRONG_WORK'}:
                    ids['confirmed_content_mismatches'].add(identity)
            if confidence == 'SUSPECTED' or finding in {'DUPLICATE_AUDIO', 'MISSING_CHAPTER'}:
                ids['content_rechecks'].add(identity)
            if confidence == 'SUSPECTED' and not automatic.get('automatic:' + key, False):
                ids['content_complaints'].add(identity)
        result = {name: {'status': 'available', 'count': len(values), 'ids': sorted(values)} for name, values in ids.items()}
        result['last_content_assessment'] = ({'status': 'available', 'epoch_millis': latest} if latest is not None else unavailable['last_content_assessment'])
        return result
    except (ValueError, KeyError, TypeError, ET.ParseError):
        return unavailable


def source_last_success(cooldowns_tsv, now_millis):
    """Last recorded successful Source use, not a catalog fetch or a live check."""
    unavailable = {'status': 'unavailable', 'reason': 'no valid Source success export'}
    if cooldowns_tsv is None or len(cooldowns_tsv) > 4_000_000:
        return unavailable
    seen, successes = set(), []
    for line in cooldowns_tsv.splitlines():
        fields = line.split('\t')
        if len(fields) not in (4, 5) or not fields[0].strip() or fields[0] in seen:
            return unavailable
        seen.add(fields[0])
        numbers = fields[1:4] + ([fields[4]] if len(fields) == 5 and fields[4] else [])
        if any(not value.isascii() or not value.isdecimal() or len(value) > 19 for value in numbers):
            return unavailable
        values = [int(value) for value in numbers]
        if values[0] > 2147483647 or any(value > 9223372036854775807 for value in values[1:]):
            return unavailable
        if values[1] > now_millis:
            return unavailable
        if len(values) == 4:
            if values[3] > now_millis:
                return unavailable
            successes.append(values[3])
    return ({'status': 'available', 'epoch_millis': max(successes)}
            if successes else unavailable)


def report(connection, now_millis=None, assessments_xml=None, cooldowns_tsv=None):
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
    for name in ('broken_sources', 'complaints'):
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
    metrics.update(assessment_metrics(assessments_xml, now_millis))
    metrics['last_success'] = source_last_success(cooldowns_tsv, now_millis)
    return {'scope': 'local test database only; persisted observations, not live checks',
            'id_format': 'sha256 of stored stable ID',
            'as_of_epoch_millis': now_millis,
            'definitions': {'available_renditions': 'distinct editions with availability=true and fresh assertions under EditionAvailabilityPolicy',
                            'failed_launches': 'recorded playback failure IDs, not inferred launch attempts',
                            'duplicate_works': 'work IDs sharing a nonempty exact mergeKey',
                            'last_success': 'latest recorded successful Source use in the supplied cooldown export; not catalog freshness or live availability'},
            'metrics': metrics}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--test-db', required=True, type=Path,
                        help='existing synthetic/test SQLite file only; never supply a user database')
    parser.add_argument('--test-assessments', type=Path,
                        help='explicit synthetic source_content_assessments SharedPreferences XML only')
    parser.add_argument('--test-source-cooldowns', type=Path,
                        help='explicit synthetic SourceCooldownStore TSV only; records Source use, not catalog fetches')
    args = parser.parse_args(argv)
    try:
        path = args.test_db.resolve(strict=True)
        if not path.is_file():
            raise ValueError()
        with closing(sqlite3.connect(path.as_uri() + '?mode=ro', uri=True)) as connection:
            connection.execute('PRAGMA query_only=ON')
            assessment_xml = None
            if args.test_assessments:
                try:
                    with args.test_assessments.open('rb') as export:
                        raw = export.read(4_000_001)
                    if len(raw) <= 4_000_000:
                        assessment_xml = raw.decode('utf-8')
                except (OSError, UnicodeError):
                    pass
            cooldowns_tsv = None
            if args.test_source_cooldowns:
                try:
                    with args.test_source_cooldowns.open('rb') as export:
                        raw = export.read(4_000_001)
                    if len(raw) <= 4_000_000:
                        cooldowns_tsv = raw.decode('utf-8')
                except (OSError, UnicodeError):
                    pass
            result = report(connection, assessments_xml=assessment_xml, cooldowns_tsv=cooldowns_tsv)
    except (OSError, sqlite3.Error, ValueError):
        parser.exit(2, 'catalog health: cannot read the supplied test database\n')
    print(json.dumps(result, sort_keys=True, indent=2))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
