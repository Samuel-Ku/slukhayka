"""Minimal durable-registry shim for factory scripts.

This module mirrors the small subset of the factory runtime's registry that
offline factory scripts (such as promo_watch) need for tests: an SQLite store
with the core tables, event journal, meta key/value store and public-text
sanitisation. It intentionally contains no network, Slack or scheduler logic.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import sqlite3
import time
import uuid
from pathlib import Path

ROOT = Path(os.environ.get('SDL_ROOT', '/home/stealth/.local/state/slukhayka-sdlc'))
CONF = Path(os.environ.get('SDL_CONF', '/home/stealth/.config/slukhayka-sdlc'))
REPO = Path('/home/stealth/Projects/slukhayka')

SECRET_PATTERNS = [
    r'sk-[A-Za-z0-9_-]{16,}',
    r'ghp_[A-Za-z0-9]{20,}',
    r'xox[baprs]-[A-Za-z0-9-]{10,}',
    r'\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b',
]

SCHEMA = """
CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS source_items (
    id TEXT PRIMARY KEY,
    kind TEXT NOT NULL,
    external_key TEXT NOT NULL,
    payload_sha256 TEXT NOT NULL,
    source_json TEXT NOT NULL,
    public_text TEXT NOT NULL,
    state TEXT NOT NULL DEFAULT 'new',
    task_id TEXT,
    received_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    UNIQUE(kind, external_key)
);
CREATE TABLE IF NOT EXISTS tasks (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    kind TEXT NOT NULL DEFAULT 'bug',
    area TEXT NOT NULL DEFAULT 'unknown',
    priority INTEGER NOT NULL DEFAULT 3,
    state TEXT NOT NULL DEFAULT 'new',
    owner TEXT,
    source_item_id TEXT,
    issue_number INTEGER,
    pr_number INTEGER,
    base_sha TEXT,
    head_sha TEXT,
    merge_sha TEXT,
    worktree TEXT,
    branch TEXT,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_at INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    size TEXT,
    size_defaulted INTEGER NOT NULL DEFAULT 0,
    critical_criteria TEXT,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    done_at INTEGER,
    cycle INTEGER NOT NULL DEFAULT 0,
    executor TEXT,
    handoff_issue INTEGER,
    handoff_at INTEGER
);
CREATE TABLE IF NOT EXISTS actions (
    id TEXT PRIMARY KEY,
    task_id TEXT,
    stage TEXT NOT NULL,
    role TEXT NOT NULL,
    state TEXT NOT NULL DEFAULT 'queued',
    attempts INTEGER NOT NULL DEFAULT 0,
    next_at INTEGER NOT NULL DEFAULT 0,
    lease_owner TEXT,
    lease_until INTEGER,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    note TEXT,
    zone TEXT,
    lane TEXT,
    pid INTEGER,
    cycle INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS actions_ready ON actions(state, next_at);
CREATE TABLE IF NOT EXISTS runs (
    id TEXT PRIMARY KEY,
    task_id TEXT,
    action_id TEXT,
    stage TEXT NOT NULL,
    role TEXT NOT NULL,
    model TEXT NOT NULL,
    session_id TEXT,
    started_at INTEGER NOT NULL,
    finished_at INTEGER,
    exit_code INTEGER,
    status TEXT NOT NULL DEFAULT 'running',
    input_tokens INTEGER NOT NULL DEFAULT 0,
    output_tokens INTEGER NOT NULL DEFAULT 0,
    cost_usd REAL NOT NULL DEFAULT 0,
    wall_seconds INTEGER NOT NULL DEFAULT 0,
    log_path TEXT,
    result_text TEXT,
    error TEXT
);
CREATE TABLE IF NOT EXISTS events (
    id TEXT PRIMARY KEY,
    ts INTEGER NOT NULL,
    actor TEXT NOT NULL,
    kind TEXT NOT NULL,
    task_id TEXT,
    payload_json TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS events_task ON events(task_id, ts);
CREATE TABLE IF NOT EXISTS decisions (
    id TEXT PRIMARY KEY,
    task_id TEXT,
    question TEXT NOT NULL,
    options_json TEXT NOT NULL DEFAULT '[]',
    state TEXT NOT NULL DEFAULT 'open',
    answer TEXT,
    asked_at INTEGER,
    answered_at INTEGER,
    slack_ts TEXT
);
CREATE TABLE IF NOT EXISTS reviews (
    id TEXT PRIMARY KEY,
    task_id TEXT NOT NULL,
    pr_number INTEGER NOT NULL,
    head_sha TEXT NOT NULL,
    axis TEXT NOT NULL,
    verdict TEXT NOT NULL,
    artifact_sha256 TEXT NOT NULL,
    reviewer_run TEXT,
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS constraints (
    id TEXT PRIMARY KEY,
    class TEXT NOT NULL,
    enforcement TEXT NOT NULL,
    source_task TEXT,
    source_review TEXT,
    status TEXT NOT NULL DEFAULT 'proposed',
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS artifacts (
    id TEXT PRIMARY KEY,
    task_id TEXT NOT NULL,
    stage TEXT NOT NULL,
    name TEXT NOT NULL,
    path TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
"""


def now() -> int:
    return int(time.time())


def jdump(value) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(',', ':'))


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode('utf-8')).hexdigest()


def connect(readonly: bool = False, path: Path | None = None) -> sqlite3.Connection:
    """The one door to the registry.

    Writers get the schema applied and the file sealed to 0600. ``readonly``
    opens ``mode=ro`` and touches nothing: no schema, no chmod, no WAL, so a
    reader never creates tables or changes a file it only counts. ``path``
    names another registry file; by default it is ``ROOT/state.sqlite3``.
    """
    global ROOT
    root = ROOT
    db_path = Path(path) if path is not None else root / 'state.sqlite3'
    if readonly:
        db = sqlite3.connect(db_path.resolve().as_uri() + '?mode=ro', uri=True, timeout=30)
        db.row_factory = sqlite3.Row
        return db
    root.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(root, 0o700)
    except OSError:
        pass
    db = sqlite3.connect(str(db_path), timeout=30, isolation_level=None)
    db.row_factory = sqlite3.Row
    db.execute('PRAGMA journal_mode=WAL')
    db.execute('PRAGMA foreign_keys=ON')
    db.execute('PRAGMA busy_timeout=30000')
    apply_schema(db, SCHEMA)
    try:
        os.chmod(db_path, 0o600)
    except OSError:
        pass
    return db


def apply_schema(db, schema: str) -> None:
    """Create tables from a schema string on an open writer connection.

    connect() applies the registry's own SCHEMA through it. A module with its
    own tables may apply its schema through it too; promo_watch still runs its
    own ensure_schema, so this door has one caller today.
    """
    db.executescript(schema)


def migrate(db):
    return None


def meta_get(db, key, default=None):
    row = db.execute('SELECT value FROM meta WHERE key=?', (key,)).fetchone()
    return json.loads(row['value']) if row else default


def meta_set(db, key, value):
    db.execute('INSERT INTO meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value',
               (key, jdump(value)))


def event(db, actor, kind, task_id=None, **payload):
    db.execute('INSERT INTO events(id,ts,actor,kind,task_id,payload_json) VALUES(?,?,?,?,?,?)',
               ('ev-' + uuid.uuid4().hex, now(), actor, kind, task_id, jdump(payload)))


def sanitize_public(text: str) -> str:
    out = str(text or '')
    for pattern in SECRET_PATTERNS:
        out = re.sub(pattern, '[redacted]', out)
    return out


def slack_token() -> str | None:
    return None


# ---------------------------------------------------------------------------
# Project profile support (added for Factory SDLC project portability).
# Delegated to project_profile.py to keep this shim thin.
# ---------------------------------------------------------------------------
def _pp():
    import importlib.util
    import sys
    from pathlib import Path
    base = Path(__file__).resolve().parent
    spec = importlib.util.spec_from_file_location("_project_profile", base / "project_profile.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules["_project_profile"] = module
    spec.loader.exec_module(module)
    return module


def validate_project_profile(*args, **kwargs):
    return _pp().validate_project_profile(*args, **kwargs)


def validation_errors(*args, **kwargs):
    return _pp().validation_errors(*args, **kwargs)


def is_valid_profile(*args, **kwargs):
    return _pp().is_valid_profile(*args, **kwargs)


def require_profile(*args, **kwargs):
    return _pp().require_profile(*args, **kwargs)


def load_project_profile(*args, **kwargs):
    return _pp().load_project_profile(*args, **kwargs)


def load_profile(*args, **kwargs):
    return _pp().load_profile(*args, **kwargs)


def project_id(*args, **kwargs):
    return _pp().project_id(*args, **kwargs)


def git_remote(*args, **kwargs):
    return _pp().git_remote(*args, **kwargs)


def base_branch(*args, **kwargs):
    return _pp().base_branch(*args, **kwargs)


def state_dir(*args, **kwargs):
    return _pp().state_dir(*args, **kwargs)


def open_state(*args, **kwargs):
    return _pp().open_state(*args, **kwargs)


def run_offline(*args, **kwargs):
    return _pp().run_offline(*args, **kwargs)


def offline_check(*args, **kwargs):
    return _pp().offline_check(*args, **kwargs)


def run_dispatcher_offline(*args, **kwargs):
    return _pp().run_dispatcher_offline(*args, **kwargs)
