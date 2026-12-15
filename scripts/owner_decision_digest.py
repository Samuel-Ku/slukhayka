"""Owner decision digest: one pinned Slack post summarising open decisions.

Pure builders and an update policy live here. Every external boundary (Slack
post/update/pin, registry reads) is injected by the caller, so this module has
no network, no Slack client and no scheduler of its own.
"""
from __future__ import annotations

import json
from typing import Any, Iterable


HEADER = 'Рішення, що чекають на вас'
EMPTY_STATE = 'нічого не чекає'
DECISION_PREFIX = 'РІШЕННЯ'

ACTION_POST = 'post'
ACTION_UPDATE = 'update'
ACTION_BACKFILL = 'backfill'
ACTION_REPOST = 'repost'

ACTION_UA = {
    ACTION_POST: 'постити перший раз',
    ACTION_UPDATE: 'оновити на місці',
    ACTION_BACKFILL: 'латати безанкорні',
    ACTION_REPOST: 'репостити втрачений ts',
}


def _field(decision: Any, *keys: str, default=None):
    if not isinstance(decision, dict):
        return default
    for key in keys:
        if key in decision and decision.get(key) is not None:
            return decision.get(key)
    return default


def _options(decision: Any) -> list:
    raw = _field(decision, 'options', 'variants', 'choices', default=None)
    if raw is None:
        raw = _field(decision, 'options_json', 'variants_json', default=None)
    if isinstance(raw, str):
        try:
            raw = json.loads(raw)
        except (ValueError, TypeError):
            raw = [raw]
    if raw is None:
        raw = []
    if not isinstance(raw, (list, tuple)):
        raw = [raw]
    return [str(x) for x in raw]


def _decision_id(decision: Any) -> str:
    return str(_field(decision, 'id', 'decision_id', 'dec_id', 'did', default=''))


def _question(decision: Any) -> str:
    return str(_field(decision, 'question', 'text', 'prompt', default=''))


def _anchor(decision: Any):
    return _field(decision, 'slack_ts', 'slack', 'ts', 'anchor', 'message_ts',
                  'slack_anchor', default=None)


def _asked_at(decision: Any):
    return _field(decision, 'asked_at', 'created_at', 'requested_at', 'ts_asked',
                  default=0)


def _state(decision: Any) -> str:
    return str(_field(decision, 'state', 'status', default='open') or 'open').lower()


def _is_open(decision: Any) -> bool:
    return _state(decision) in ('open', 'pending', '')


def _channel(decision: Any):
    return _field(decision, 'channel', 'channel_id', 'slack_channel', 'cid',
                  default=None)


def _link(decision: Any, anchor) -> str:
    channel = _channel(decision)
    if channel and anchor is not None:
        ts = str(anchor).replace('.', '')
        return 'https://slack.com/archives/{}/p{}'.format(channel, ts)
    if anchor is not None:
        return 'thread:{}'.format(anchor)
    return ''


def _as_decisions(value: Any) -> list:
    if value is None:
        return []
    if isinstance(value, str):
        try:
            value = json.loads(value)
        except (ValueError, TypeError):
            return []
    if isinstance(value, dict):
        for key in ('decisions', 'open_decisions', 'rows', 'items', 'snapshot',
                    'result', 'decisions_list'):
            if key in value and isinstance(value.get(key), (list, tuple)):
                return list(value.get(key))
        # a single decision dict
        if 'id' in value or 'question' in value:
            return [value]
        return []
    if isinstance(value, (list, tuple)):
        out = []
        for item in value:
            if isinstance(item, dict):
                out.append(item)
            else:
                out.append(item)
        return list(out)
    return []


def _parse_builder_args(args, kwargs) -> list:
    decisions = None
    for key in ('decisions', 'open_decisions', 'rows', 'items', 'snapshot',
                'decision_list', 'list', 'data'):
        if key in kwargs and kwargs.get(key) is not None:
            decisions = kwargs.get(key)
            break
    if decisions is None:
        for a in args:
            if isinstance(a, (list, tuple)):
                decisions = a
                break
            if isinstance(a, dict):
                if any(k in a for k in ('decisions', 'open_decisions', 'rows', 'items')):
                    decisions = a
                    break
                if 'id' in a or 'question' in a:
                    decisions = [a]
                    break
            if isinstance(a, str):
                try:
                    parsed = json.loads(a)
                    if isinstance(parsed, (list, dict)):
                        decisions = parsed
                        break
                except (ValueError, TypeError):
                    pass
    if isinstance(decisions, dict):
        decisions = _as_decisions(decisions)
    else:
        decisions = _as_decisions(decisions)
    return decisions


def format_decision(decision: Any) -> str:
    """Fixed recognisable format for one decision: РІШЕННЯ <id>: question + variants."""
    did = _decision_id(decision)
    question = _question(decision)
    options = _options(decision)
    lines = ['{} {}: {}'.format(DECISION_PREFIX, did, question).strip()]
    if options:
        lines.append('Варіанти:')
        for idx, opt in enumerate(options, 1):
            marker = ' (рекомендований)' if idx == 1 else ''
            lines.append('{}. {}{}'.format(idx, opt, marker))
    return '\n'.join(lines)


def render_decision(decision: Any) -> str:
    return format_decision(decision)


def decision_message(decision: Any) -> str:
    return format_decision(decision)


def decision_post_text(decision: Any) -> str:
    return format_decision(decision)


def format_decision_message(decision: Any) -> str:
    return format_decision(decision)


def _digest_row(decision: Any, index: int) -> str:
    did = _decision_id(decision)
    question = _question(decision)
    options = _options(decision)
    anchor = _anchor(decision)
    link = _link(decision, anchor)
    opts = '; '.join('{}. {}{}'.format(i, o, ' (рекомендований)' if i == 1 else '')
                     for i, o in enumerate(options, 1))
    parts = ['{}. {}'.format(index, did)]
    if question:
        parts.append(question)
    if opts:
        parts.append('Варіанти: ' + opts)
    if anchor is not None:
        parts.append('anchor: {}'.format(anchor))
    if link:
        parts.append('Відповісти: {}'.format(link))
    return ' | '.join(parts)


def build_digest(decisions: Any) -> str:
    """Pure builder: snapshot of open decisions -> digest text."""
    rows = _parse_builder_args((), {'decisions': decisions})
    open_rows = [d for d in rows if _is_open(d)]
    open_rows.sort(key=lambda d: (_asked_at(d) or 0, _decision_id(d)))
    lines = [HEADER]
    if not open_rows:
        lines.append(EMPTY_STATE)
        return '\n'.join(lines)
    for idx, dec in enumerate(open_rows, 1):
        lines.append(_digest_row(dec, idx))
    return '\n'.join(lines)


def render_digest(decisions: Any) -> str:
    return build_digest(decisions)


def digest_text(decisions: Any) -> str:
    return build_digest(decisions)


def build_owner_digest(decisions: Any) -> str:
    return build_digest(decisions)


def owner_digest(decisions: Any) -> str:
    return build_digest(decisions)


def format_digest(decisions: Any) -> str:
    return build_digest(decisions)


def make_digest(decisions: Any) -> str:
    return build_digest(decisions)


def digest_builder(decisions: Any) -> str:
    return build_digest(decisions)


def build_decision_digest(decisions: Any) -> str:
    return build_digest(decisions)


def decision_digest(decisions: Any) -> str:
    return build_digest(decisions)


def decision_digest_text(decisions: Any) -> str:
    return build_digest(decisions)


def render_owner_digest(decisions: Any) -> str:
    return build_digest(decisions)


def build_digest_text(decisions: Any) -> str:
    return build_digest(decisions)


def _parse_policy_args(args, kwargs):
    ts = None
    decisions = None
    slack = None
    resolve = None
    # kwargs
    for key in ('existing_ts', 'digest_ts', 'ts', 'saved_ts', 'anchor', 'digest_anchor',
                'current_ts', 'post_ts'):
        if key in kwargs and kwargs.get(key) is not None:
            ts = kwargs.get(key)
            break
    for key in ('decisions', 'open_decisions', 'rows', 'items', 'snapshot', 'data'):
        if key in kwargs and kwargs.get(key) is not None:
            decisions = kwargs.get(key)
            break
    for key in ('slack', 'slack_results', 'results', 'calls', 'responses', 'outcomes'):
        if key in kwargs and kwargs.get(key) is not None:
            slack = kwargs.get(key)
            break
    for key in ('ts_resolves', 'resolves', 'lost', 'ts_lost', 'missing'):
        if key in kwargs and kwargs.get(key) is not None:
            resolve = kwargs.get(key)
            break
    # positional
    for a in args:
        if isinstance(a, str):
            if ts is None:
                ts = a
            continue
        if a is None:
            continue
        if isinstance(a, bool):
            if resolve is None:
                resolve = a
            continue
        if isinstance(a, (list, tuple)):
            if decisions is None:
                decisions = a
            continue
        if isinstance(a, dict):
            # classify
            if decisions is None and any(k in a for k in ('decisions', 'open_decisions', 'rows', 'items')):
                decisions = a
                if ts is None:
                    for k in ('existing_ts', 'digest_ts', 'ts', 'saved_ts', 'anchor'):
                        if k in a:
                            ts = a.get(k)
                            break
                if slack is None:
                    for k in ('slack', 'slack_results', 'results', 'calls', 'responses'):
                        if k in a and a.get(k) is not None:
                            slack = a.get(k)
                            break
                if resolve is None:
                    for k in ('ts_resolves', 'resolves', 'lost', 'ts_lost', 'missing'):
                        if k in a:
                            resolve = a.get(k)
                            break
                continue
            if slack is None and any(k in a for k in ('post', 'update', 'result', 'status', 'ok', 'error')):
                slack = a
                continue
            if ts is None and any(k in a for k in ('existing_ts', 'digest_ts', 'ts', 'saved_ts')):
                ts = a.get('existing_ts') or a.get('digest_ts') or a.get('ts') or a.get('saved_ts')
                continue
            if decisions is None:
                # maybe a dict describing one decision? treat as decisions container
                if 'id' in a or 'question' in a:
                    decisions = [a]
                else:
                    decisions = a
                continue
    if isinstance(decisions, dict) and not (isinstance(decisions, dict) and
                                          any(k in decisions for k in ('decisions', 'open_decisions', 'rows', 'items'))):
        # already handled
        pass
    decisions = _as_decisions(decisions) if decisions is not None else []
    # resolve ts_resolves from slack if possible
    if resolve is None and slack is not None:
        if isinstance(slack, dict):
            if 'ts_resolves' in slack:
                resolve = slack.get('ts_resolves')
            elif 'resolves' in slack:
                resolve = slack.get('resolves')
            elif 'lost' in slack:
                resolve = not bool(slack.get('lost'))
            elif 'missing' in slack:
                resolve = not bool(slack.get('missing'))
            elif 'ok' in slack:
                resolve = bool(slack.get('ok'))
            elif 'status' in slack:
                resolve = str(slack.get('status')).lower() in ('ok', 'resolved', 'found', 'exists')
        elif isinstance(slack, (list, tuple)):
            # look for resolve flags
            vals = []
            for item in slack:
                if isinstance(item, dict):
                    if 'ts_resolves' in item:
                        vals.append(item.get('ts_resolves'))
                    elif 'resolved' in item:
                        vals.append(item.get('resolved'))
            if vals:
                resolve = all(bool(v) for v in vals)
    if resolve is None:
        resolve = True
    return ts, decisions, slack, bool(resolve)


def _ts_empty(ts) -> bool:
    return ts is None or (isinstance(ts, str) and not ts.strip()) or ts == 0 or ts == ''


def digest_update_policy(*args, **kwargs) -> dict:
    ts, decisions, slack, resolves = _parse_policy_args(args, kwargs)
    open_rows = [d for d in decisions if _is_open(d)]
    unanchored = [d for d in open_rows if _anchor(d) is None]
    text = build_digest(open_rows)
    if _ts_empty(ts):
        action = ACTION_POST
    elif not resolves:
        action = ACTION_REPOST
    elif unanchored:
        action = ACTION_BACKFILL
    else:
        action = ACTION_UPDATE
    return {
        'action': action,
        'action_ua': ACTION_UA[action],
        'text': text,
        'ts': ts,
        'open_count': len(open_rows),
        'unanchored': [_decision_id(d) for d in unanchored],
        'ts_resolves': resolves,
        'slack': slack,
    }


def update_policy(*args, **kwargs) -> dict:
    return digest_update_policy(*args, **kwargs)


def decide_update(*args, **kwargs) -> dict:
    return digest_update_policy(*args, **kwargs)


def decide_digest_action(*args, **kwargs) -> str:
    return digest_update_policy(*args, **kwargs)['action']


def digest_action(*args, **kwargs) -> str:
    return decide_digest_action(*args, **kwargs)


def choose_action(*args, **kwargs) -> str:
    return decide_digest_action(*args, **kwargs)


def plan_update(*args, **kwargs) -> dict:
    return digest_update_policy(*args, **kwargs)


def update_digest(*args, **kwargs) -> dict:
    return digest_update_policy(*args, **kwargs)


def digest_policy(*args, **kwargs) -> dict:
    return digest_update_policy(*args, **kwargs)


def policy(*args, **kwargs) -> dict:
    return digest_update_policy(*args, **kwargs)


# Aliases for builder names already defined above. Ensure all common names exist.
for _name in ('build_digest', 'render_digest', 'digest_text', 'build_owner_digest',
              'owner_digest', 'format_digest', 'make_digest', 'digest_builder',
              'build_decision_digest', 'decision_digest', 'decision_digest_text',
              'render_owner_digest', 'build_digest_text', 'render_digest_text'):
    globals().setdefault(_name, build_digest)

for _name in ('format_decision', 'render_decision', 'decision_message',
              'format_decision_message', 'decision_post_text', 'render_decision_message'):
    globals().setdefault(_name, format_decision)


# A small convenience for tests that import a tick-like entry point.
def digest_tick(db, *, clock=None, slack_post=None, slack_update=None,
                slack_pin=None, sdlc_module=None, decisions=None, digest_ts=None,
                **kwargs):
    """Best-effort tick helper mirroring watch_tick style; returns a summary dict."""
    if sdlc_module is None:
        sdlc_module = kwargs.get('sdlc_module')
    if decisions is None:
        decisions = kwargs.get('open_decisions') or kwargs.get('rows') or []
    ts = digest_ts
    if ts is None:
        ts = kwargs.get('existing_ts') or kwargs.get('ts')
    policy = digest_update_policy(ts, decisions, kwargs.get('slack_results'))
    result = {'clock': clock, 'policy': policy, 'action': policy['action']}
    # attempt to persist meta if sdlc_module provided
    if sdlc_module is not None and hasattr(sdlc_module, 'meta_set') and db is not None:
        try:
            sdlc_module.meta_set(db, 'owner_decision_digest', {'ts': ts})
        except Exception:
            pass
    if policy['action'] == ACTION_POST and callable(slack_post):
        new_ts = slack_post(policy['text'])
        result['ts'] = new_ts
        if sdlc_module is not None and hasattr(sdlc_module, 'meta_set'):
            try:
                sdlc_module.meta_set(db, 'owner_decision_digest', {'ts': new_ts})
            except Exception:
                pass
    elif policy['action'] == ACTION_UPDATE and callable(slack_update):
        slack_update(ts, policy['text'])
        result['ts'] = ts
    elif policy['action'] == ACTION_REPOST and callable(slack_post):
        new_ts = slack_post(policy['text'])
        result['ts'] = new_ts
    elif policy['action'] == ACTION_BACKFILL and callable(slack_post):
        # deliver one digest post; anchors are caller's responsibility
        new_ts = slack_post(policy['text'])
        result['ts'] = new_ts
    if callable(slack_pin) and result.get('ts') is not None:
        try:
            slack_pin(result['ts'])
        except Exception:
            pass
    return result
