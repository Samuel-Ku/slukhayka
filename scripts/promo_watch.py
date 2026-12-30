"""Watcher for official @opencode announcements, built on the durable registry.

Every external boundary is injected: ``fetcher`` reads one official feed,
``notifier`` posts to Slack, ``sdlc_module`` owns the event journal. Post text is
data only — nothing in this module interprets or executes it.
"""
import datetime
import hashlib
import json

OFFICIAL_HANDLE = 'opencode'
OFFICIAL_FEED_URL = 'https://x.com/opencode'
WATCH_INTERVAL_SECONDS = 6 * 3600
MAX_GATE_ATTEMPTS = 3
BACKOFF_SECONDS = (60, 300, 900)
FALLBACK_MODEL = 'deepseek-v4.1-flash'  # the only allowed automatic fallback

SCHEMA = """
CREATE TABLE IF NOT EXISTS promo_offers (
    id TEXT PRIMARY KEY,
    post_id TEXT NOT NULL,
    revision TEXT NOT NULL,
    url TEXT NOT NULL,
    author TEXT NOT NULL,
    body TEXT NOT NULL,
    model TEXT,
    provider TEXT,
    provider_model_id TEXT,
    terms_json TEXT NOT NULL,
    deadline TEXT,
    first_seen_at INTEGER NOT NULL,
    last_checked_at INTEGER NOT NULL,
    state TEXT NOT NULL DEFAULT 'new',
    reason TEXT,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_at INTEGER,
    UNIQUE(post_id, revision)
);
CREATE INDEX IF NOT EXISTS promo_offers_post ON promo_offers(post_id);
CREATE TABLE IF NOT EXISTS promo_receipts (
    id TEXT PRIMARY KEY,
    offer_id TEXT NOT NULL,
    provider TEXT NOT NULL,
    provider_model_id TEXT NOT NULL,
    client TEXT NOT NULL,
    session TEXT NOT NULL,
    result TEXT NOT NULL,
    receipt_json TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS promo_routes (
    id TEXT PRIMARY KEY,
    offer_id TEXT NOT NULL,
    task_id TEXT,
    role TEXT,
    model TEXT NOT NULL,
    state TEXT NOT NULL,
    reason TEXT,
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS promo_notifications (
    id TEXT PRIMARY KEY,
    offer_id TEXT NOT NULL,
    kind TEXT NOT NULL,
    revision TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    UNIQUE(offer_id, kind, revision)
);
"""


def _jdump(value):
    return json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(',', ':'))


def ensure_schema(db):
    db.executescript(SCHEMA)


def canonical_terms(post):
    """The facts that make an offer an offer; check time is deliberately absent."""
    terms = post.get('terms') or {}
    return {'model': post.get('model'), 'provider': post.get('provider'),
            'provider_model_id': post.get('provider_model_id'),
            'price': terms.get('price'), 'quota': terms.get('quota'),
            'requirements': terms.get('requirements'), 'deadline': terms.get('deadline')}


def terms_revision(post):
    return hashlib.sha256(_jdump(canonical_terms(post)).encode('utf-8')).hexdigest()


def is_official(post):
    """Only the official @opencode account on its own feed; links in text are data."""
    author = str(post.get('author') or '').lstrip('@').lower()
    source = str(post.get('source_url') or '').lower().rstrip('/')
    return author == OFFICIAL_HANDLE and (source == OFFICIAL_FEED_URL or
                                          source.startswith(OFFICIAL_FEED_URL + '/'))


def notify(db, offer_id, kind, revision, text, notifier, sdlc_module, clock=None):
    """One Slack message per (offer, kind, revision), also across restarts."""
    if notifier is None or not text:
        return False
    ensure_schema(db)
    key = hashlib.sha256(f'{offer_id}|{kind}|{revision}'.encode()).hexdigest()[:24]
    cur = db.execute('INSERT OR IGNORE INTO promo_notifications(id,offer_id,kind,revision,created_at) '
                     'VALUES(?,?,?,?,?)', (key, offer_id, kind, revision, clock or sdlc_module.now()))
    if not cur.rowcount:
        return False
    notifier(sdlc_module.sanitize_public(text))
    return True


def _offer_message(post, revision):
    terms = canonical_terms(post)
    deadline = terms['deadline'] or 'невідомо'
    return ('promo offer | source @opencode | ' + str(post.get('url') or '') +
            ' | model ' + str(terms['model'] or 'невідомо') +
            ' | provider/model ' + str(terms['provider_model_id'] or 'невідомо') +
            ' | tariff ' + str(terms['price'] or 'невідомо') +
            ' | quota ' + str(terms['quota'] or 'невідомо') +
            ' | requirements ' + str(terms['requirements'] or 'невідомо') +
            ' | deadline ' + str(deadline) + ' | gate not run | revision ' + revision[:12])


def watch_tick(db, fetcher, *, clock, notifier=None, sdlc_module=None,
               fetch_interval=WATCH_INTERVAL_SECONDS):
    """Six-hour observation without a model call. One event per new/changed offer."""
    if sdlc_module is None:
        raise ValueError('sdlc_module is required: events live in the existing registry')
    ensure_schema(db)
    clock = int(clock)
    state = sdlc_module.meta_get(db, 'promo_watch', {}) or {}
    last_fetched = int(state.get('last_fetched_at') or 0)
    # Every tick advances "last checked"; only a six-hour-old check triggers a fetch.
    state['last_checked_at'] = clock
    if clock - last_fetched < fetch_interval:
        sdlc_module.meta_set(db, 'promo_watch', state)
        return {'fetched': False, 'offers': 0, 'error': None}

    state['last_fetched_at'] = clock
    sdlc_module.meta_set(db, 'promo_watch', state)
    try:
        result = fetcher(OFFICIAL_FEED_URL) or {}
    except Exception as exc:
        result = {'error': f'{type(exc).__name__}: {exc}'}
    error = result.get('error')
    if error:
        sdlc_module.event(db, 'promo-watch', 'promo-observation-error', None,
                          source=OFFICIAL_FEED_URL, reason=sdlc_module.sanitize_public(str(error))[:500])
        notify(db, 'watch:' + OFFICIAL_FEED_URL, 'observation-error', str(clock),
               'promo observation error | source @opencode | reason ' + str(error),
               notifier, sdlc_module, clock=clock)
        return {'fetched': True, 'offers': 0, 'error': str(error)}

    seen = 0
    for post in result.get('posts') or []:
        if not is_official(post):
            continue
        seen += 1
        post_id = str(post.get('post_id') or '')
        if not post_id:
            continue
        revision = terms_revision(post)
        offer_id = f'{post_id}:{revision[:12]}'
        terms = canonical_terms(post)
        cur = db.execute(
            'INSERT OR IGNORE INTO promo_offers(id,post_id,revision,url,author,body,model,provider,'
            'provider_model_id,terms_json,deadline,first_seen_at,last_checked_at,state) '
            'VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)',
            (offer_id, post_id, revision, str(post.get('url') or ''), OFFICIAL_HANDLE,
             sdlc_module.sanitize_public(str(post.get('body') or '')), terms['model'], terms['provider'],
             terms['provider_model_id'], _jdump(terms), terms['deadline'], clock, clock, 'new'))
        db.execute('UPDATE promo_offers SET last_checked_at=? WHERE post_id=?', (clock, post_id))
        if cur.rowcount:
            sdlc_module.event(db, 'promo-watch', 'promo-offer', None, post_id=post_id,
                              url=str(post.get('url') or ''), source=OFFICIAL_FEED_URL,
                              revision=revision, model=terms['model'], provider=terms['provider'],
                              provider_model_id=terms['provider_model_id'], terms=terms,
                              deadline=terms['deadline'])
            notify(db, offer_id, 'promo-offer', revision, _offer_message(post, revision),
                   notifier, sdlc_module, clock=clock)
    return {'fetched': True, 'offers': seen, 'error': None}


def _without_secrets(value, keys, sdlc_module):
    """Drop every known secret value before anything is persisted or announced."""
    if isinstance(value, dict):
        return {k: _without_secrets(v, keys, sdlc_module) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [_without_secrets(v, keys, sdlc_module) for v in value]
    if isinstance(value, str):
        out = sdlc_module.sanitize_public(value)
        for key in keys:
            if key:
                out = out.replace(key, '[redacted]')
        return out
    return value


def _gate_message(offer, outcome, detail):
    terms = json.loads(offer['terms_json'])
    return ('promo gate ' + outcome + ' | source @opencode | ' + offer['url'] +
            ' | model ' + str(terms['model'] or 'невідомо') +
            ' | provider/model ' + str(terms['provider_model_id'] or 'невідомо') +
            ' | test ' + detail + ' | deadline ' + str(terms['deadline'] or 'невідомо'))


def run_gate(db, offer_id, runner, *, keys, client_id, sdlc_module, notifier=None, clock=None):
    """Run one short real DSH test with the announced identity and both keys.

    A catalogue row, a different model, a different provider/client or a missing
    session is not a receipt and cannot activate anything. Secrets are never
    persisted, announced or returned.
    """
    if sdlc_module is None:
        raise ValueError('sdlc_module is required: receipts live in the existing registry')
    ensure_schema(db)
    offer = db.execute('SELECT * FROM promo_offers WHERE id=?', (offer_id,)).fetchone()
    if offer is None:
        raise ValueError('unknown promo offer')
    keys = [str(k) for k in (keys or [])]
    if offer['state'] == 'verified':
        row = db.execute('SELECT receipt_json FROM promo_receipts WHERE offer_id=?', (offer_id,)).fetchone()
        return {'ok': True, 'reasons': [], 'receipt': json.loads(row['receipt_json']) if row else {}}
    if offer['state'] == 'blocked' and offer['reason']:
        return {'ok': False, 'reasons': [offer['reason']], 'receipt': {}}

    try:
        raw = runner(offer['provider'], offer['provider_model_id'], client_id, list(keys)) or {}
    except Exception as exc:
        raw = {'error': f'{type(exc).__name__}: {exc}'}
    receipt = _without_secrets({
        'provider': raw.get('provider'), 'provider_model_id': raw.get('provider_model_id'),
        'client': raw.get('client'), 'session': raw.get('session') or raw.get('task'),
        'task': raw.get('task'), 'result': raw.get('status') or raw.get('result'),
        'free': raw.get('free') is True, 'keys_checked': int(raw.get('keys_checked') or 0),
    }, keys, sdlc_module)

    reasons = []
    if receipt['provider'] not in ('opencode', 'opencode-go') or receipt['provider'] != offer['provider']:
        reasons.append('provider mismatch')
    if (receipt['provider_model_id'] != offer['provider_model_id'] or
            not str(receipt['provider_model_id'] or '').startswith(str(offer['provider']) + '/')):
        reasons.append('model mismatch')
    if client_id != OFFICIAL_HANDLE or receipt['client'] != client_id:
        reasons.append('client identity mismatch')
    if not (receipt['session'] or receipt['task']):
        reasons.append('no receipt session or task')
    if receipt['result'] != 'pass':
        reasons.append('test did not pass')
    if not receipt['free']:
        reasons.append('not verified free')
    if receipt['keys_checked'] < 2 or len(keys) < 2:
        reasons.append('both keys not checked')
    combined = _jdump(receipt)
    if any(key and key in combined for key in keys):
        reasons.append('secret in receipt')

    stamp = clock or sdlc_module.now()
    if reasons:
        reason = ', '.join(reasons)
        db.execute('UPDATE promo_offers SET state=?, reason=? WHERE id=?', ('blocked', reason, offer_id))
        sdlc_module.event(db, 'promo-watch', 'promo-gate-rejected', None, offer_id=offer_id,
                          post_id=offer['post_id'], reasons=reasons, provider=receipt['provider'],
                          provider_model_id=receipt['provider_model_id'])
        return {'ok': False, 'reasons': reasons, 'receipt': {}}

    receipt_id = 'rc-' + hashlib.sha256(offer_id.encode()).hexdigest()[:16]
    db.execute('INSERT OR REPLACE INTO promo_receipts(id,offer_id,provider,provider_model_id,client,session,'
               'result,receipt_json,created_at) VALUES(?,?,?,?,?,?,?,?,?)',
               (receipt_id, offer_id, receipt['provider'], receipt['provider_model_id'],
                receipt['client'], receipt['session'] or receipt['task'], receipt['result'],
                _jdump(receipt), stamp))
    db.execute("UPDATE promo_offers SET state='verified', reason=NULL WHERE id=?", (offer_id,))
    sdlc_module.event(db, 'promo-watch', 'promo-gate-passed', None, offer_id=offer_id,
                      post_id=offer['post_id'], provider=receipt['provider'],
                      provider_model_id=receipt['provider_model_id'],
                      session=receipt['session'] or receipt['task'], result=receipt['result'],
                      keys_checked=receipt['keys_checked'])
    return {'ok': True, 'reasons': [], 'receipt': receipt}


def handle_rate_limit(db, offer_id, *, code, clock, sdlc_module, notifier=None,
                      fallback_model=FALLBACK_MODEL):
    """429/limit: finite backoff, then a terminal fallback, never a paid model."""
    if sdlc_module is None:
        raise ValueError('sdlc_module is required: limits live in the existing registry')
    ensure_schema(db)
    offer = db.execute('SELECT * FROM promo_offers WHERE id=?', (offer_id,)).fetchone()
    if offer is None:
        raise ValueError('unknown promo offer')
    if offer['state'] in ('blocked', 'fallback', 'reverted'):
        return {'terminal': True, 'attempts': int(offer['attempts'] or 0),
                'next_at': offer['next_at'], 'state': offer['state']}

    attempts = int(offer['attempts'] or 0)
    stamp = int(clock)
    if attempts < MAX_GATE_ATTEMPTS:
        attempts += 1
        delay = BACKOFF_SECONDS[min(attempts - 1, len(BACKOFF_SECONDS) - 1)]
        next_at = stamp + delay
        db.execute('UPDATE promo_offers SET state=?, attempts=?, next_at=?, reason=? WHERE id=?',
                   ('backoff', attempts, next_at, str(code), offer_id))
        sdlc_module.event(db, 'promo-watch', 'promo-rate-limit', None, offer_id=offer_id,
                          post_id=offer['post_id'], code=int(code), attempts=attempts,
                          backoff_seconds=delay, next_at=next_at)
        return {'terminal': False, 'attempts': attempts, 'next_at': next_at, 'state': 'backoff'}

    reason = f'{code} exhausted after {MAX_GATE_ATTEMPTS} attempts'
    db.execute("UPDATE promo_offers SET state='fallback', attempts=?, next_at=NULL, reason=? WHERE id=?",
               (attempts, reason, offer_id))
    db.execute("UPDATE promo_routes SET state='reverted', reason=? WHERE offer_id=? AND state='active'",
               (reason, offer_id))
    sdlc_module.event(db, 'promo-watch', 'promo-terminal', None, offer_id=offer_id,
                      post_id=offer['post_id'], state='fallback', model=fallback_model,
                      reason=reason)
    notify(db, offer_id, 'terminal', offer['revision'],
           _gate_message(offer, 'blocked', reason + ' | fallback ' + fallback_model),
           notifier, sdlc_module, clock=stamp)
    return {'terminal': True, 'attempts': attempts, 'next_at': None, 'state': 'fallback'}


def effective_route(db, task_id=None):
    """What a new assignment actually gets: active route, honest block or fallback."""
    ensure_schema(db)
    if task_id:
        row = db.execute("SELECT model,state,reason FROM promo_routes WHERE task_id=? AND state='active' "
                         'ORDER BY created_at DESC LIMIT 1', (task_id,)).fetchone()
        if row:
            return {'state': 'active', 'model': row['model'], 'reason': row['reason']}
    blocked = db.execute("SELECT reason FROM promo_offers WHERE state='blocked' "
                         'ORDER BY first_seen_at DESC LIMIT 1').fetchone()
    if blocked:
        return {'state': 'blocked', 'model': None, 'reason': blocked['reason']}
    return {'state': 'fallback', 'model': FALLBACK_MODEL, 'reason': 'no verified active route'}


def _route_message(offer, route, receipt):
    terms = json.loads(offer['terms_json'])
    return ('promo route active | source @opencode | ' + offer['url'] +
            ' | task ' + str(route['task_id']) + ' role ' + str(route['role']) +
            ' | model ' + str(route['model']) +
            ' | provider/model ' + str(terms['provider_model_id'] or 'невідомо') +
            ' | test ' + str(receipt.get('result') or 'невідомо') +
            ' session ' + str(receipt.get('session') or 'невідомо') +
            ' | deadline ' + str(terms['deadline'] or 'невідомо'))


def activate_route(db, offer_id, *, task_id, role, model_layers, sdlc_module,
                   notifier=None, clock=None):
    """Switch exactly one new low-risk flow, only after a passing gate receipt."""
    if sdlc_module is None:
        raise ValueError('sdlc_module is required: routes live in the existing registry')
    ensure_schema(db)
    offer = db.execute('SELECT * FROM promo_offers WHERE id=?', (offer_id,)).fetchone()
    if offer is None:
        raise ValueError('unknown promo offer')
    reasons = []
    if offer['state'] != 'verified':
        reasons.append('gate not passed')
    if db.execute("SELECT 1 FROM promo_routes WHERE state='active' LIMIT 1").fetchone():
        reasons.append('another route is already active')
    if not isinstance(model_layers, dict) or any(
            model_layers.get(layer) != offer['provider_model_id']
            for layer in ('defaults', 'overrides', 'children')):
        reasons.append('defaults, overrides and children disagree')
    if reasons:
        sdlc_module.event(db, 'promo-watch', 'promo-route-rejected', task_id,
                          offer_id=offer_id, reasons=reasons)
        return None

    stamp = clock or sdlc_module.now()
    route_id = 'prt-' + hashlib.sha256(f'{task_id}:{offer_id}'.encode()).hexdigest()[:16]
    db.execute('INSERT OR IGNORE INTO promo_routes(id,offer_id,task_id,role,model,state,reason,created_at) '
               "VALUES(?,?,?,?,?,'active',NULL,?)",
               (route_id, offer_id, task_id, role, offer['provider_model_id'], stamp))
    row = db.execute('SELECT * FROM promo_routes WHERE id=?', (route_id,)).fetchone()
    receipt_row = db.execute('SELECT receipt_json FROM promo_receipts WHERE offer_id=?',
                             (offer_id,)).fetchone()
    receipt = json.loads(receipt_row['receipt_json']) if receipt_row else {}
    sdlc_module.event(db, 'promo-watch', 'promo-route-activated', task_id, offer_id=offer_id,
                      role=role, model=offer['provider_model_id'],
                      provider=offer['provider'], result=receipt.get('result'),
                      session=receipt.get('session'))
    notify(db, offer_id, 'route-active', offer['revision'],
           _route_message(offer, row, receipt), notifier, sdlc_module, clock=stamp)
    return dict(row)


def deactivate_route(db, *, reason, sdlc_module, notifier=None, clock=None):
    """End or revoke the offer: remove the route; new work gets fallback or a block."""
    if sdlc_module is None:
        raise ValueError('sdlc_module is required: routes live in the existing registry')
    ensure_schema(db)
    stamp = clock or sdlc_module.now()
    active = [dict(r) for r in db.execute("SELECT * FROM promo_routes WHERE state='active'")]
    for route in active:
        db.execute("UPDATE promo_routes SET state='reverted', reason=? WHERE id=?", (reason, route['id']))
        offer = db.execute('SELECT * FROM promo_offers WHERE id=?', (route['offer_id'],)).fetchone()
        db.execute("UPDATE promo_offers SET state='reverted', reason=? WHERE id=?",
                   (reason, route['offer_id']))
        sdlc_module.event(db, 'promo-watch', 'promo-route-reverted', route['task_id'],
                          offer_id=route['offer_id'], model=route['model'], reason=reason)
        if offer is not None:
            notify(db, route['offer_id'], 'reverted', offer['revision'],
                   _gate_message(offer, 'reverted', reason), notifier, sdlc_module, clock=stamp)
    return len(active)


def check_deadline(db, *, clock, sdlc_module, notifier=None, warn_before=24 * 3600):
    """Announce a *known* approaching deadline once; an unknown date stays unknown."""
    if sdlc_module is None:
        raise ValueError('sdlc_module is required: events live in the existing registry')
    ensure_schema(db)
    warned = []
    for offer in db.execute('SELECT * FROM promo_offers WHERE deadline IS NOT NULL AND '
                            "state NOT IN ('blocked','fallback','reverted')"):
        try:
            deadline = datetime.datetime.fromisoformat(str(offer['deadline']).replace('Z', '+00:00'))
            if deadline.tzinfo is None:
                deadline = deadline.replace(tzinfo=datetime.timezone.utc)
            remaining = deadline.timestamp() - int(clock)
        except (ValueError, TypeError):
            continue  # an unparsable deadline is not a reason to invent one
        if not 0 < remaining <= warn_before:
            continue
        sdlc_module.event(db, 'promo-watch', 'promo-deadline-approaching', None,
                          offer_id=offer['id'], post_id=offer['post_id'],
                          deadline=offer['deadline'], remaining_seconds=int(remaining))
        notified = notify(db, offer['id'], 'deadline-near', offer['revision'],
                          _gate_message(offer, 'deadline near', 'deadline ' + str(offer['deadline'])),
                          notifier, sdlc_module, clock=clock)
        warned.append((offer['id'], notified))
    return warned
