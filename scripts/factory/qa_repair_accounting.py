#!/usr/bin/env python3
"""Shared QA/re-review repair-attempt accounting (#2029, AC-3).

QA and re-review count attempts together under one key:
(PR, SHA, check, normalized reason). The bound is the caller's current
limit; a new day, a new cycle or a restart never renews an exhausted key
(the key simply does not contain them). A new SHA or a new reason is a new
key. A confirmed environment fix admits exactly one more attempt on an
exhausted key. Decisions are serialised, so simultaneous events cannot
both slip past the bound.
"""

import re
import threading

_SHA = re.compile(r"\b[0-9a-f]{40}\b|\b[0-9a-f]{64}\b", re.IGNORECASE)
_WS = re.compile(r"\s+")
_TRAILING = re.compile(r"[.\s]+$")


def normalize_reason(text):
    """Cosmetic differences merge; different causes stay different."""
    lowered = (text or "").strip().lower()
    lowered = _SHA.sub("<sha>", lowered)
    lowered = _WS.sub(" ", lowered)
    return _TRAILING.sub("", lowered)


class QaRepairLedger:
    def __init__(self, limit=3):
        if limit < 1:
            raise ValueError("repair limit must be positive")
        self.limit = limit
        self._lock = threading.Lock()
        self._attempts = {}
        self._env_fix_used = set()

    def record(self, *, source, pr, sha, check, reason,
               day=None, cycle=None, environment_fixed=False):
        # day/cycle/source are deliberately not part of the key: QA and
        # review share the budget, and time passing renews nothing.
        key = (pr, sha, check, normalize_reason(reason))
        with self._lock:
            attempts = self._attempts.get(key, 0)
            if attempts < self.limit:
                attempts += 1
                self._attempts[key] = attempts
                allowed = True
            elif environment_fixed and key not in self._env_fix_used:
                self._env_fix_used.add(key)
                attempts += 1
                self._attempts[key] = attempts
                allowed = True
            else:
                allowed = False
            return {"allowed": allowed, "attempts": attempts,
                    "limit": self.limit, "exhausted": attempts >= self.limit,
                    "key": [pr, sha, check, key[3]]}
