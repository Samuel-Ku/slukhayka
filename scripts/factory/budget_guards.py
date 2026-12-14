#!/usr/bin/env python3
"""Budget guards by independent keys (#2029, AC-5).

* a stale balance never reserves;
* concurrent reservations under one lock never exceed the key's limit,
  and one key's spend never eats another key's budget;
* a 429 pauses only inside a confirmed quota — an unconfirmed 429 is
  reported, not treated as a quota pause;
* failures never raise the configured limits;
* estimates and confirmed provider charges stay separate, and missing
  charges are reported as unknown, never as zero.
"""

import threading


class BudgetGuard:
    def __init__(self, limits, *, stale_after=3600):
        self.limits = dict(limits)
        self.stale_after = stale_after
        self._lock = threading.Lock()
        self._reserved = {key: 0.0 for key in limits}

    def reserve(self, key, amount, *, now, balance_as_of, balance):
        with self._lock:
            if key not in self.limits:
                return {"allowed": False, "reason": "unknown-key", "key": key}
            if now - balance_as_of > self.stale_after:
                return {"allowed": False, "reason": "stale-balance", "key": key}
            if balance < amount:
                return {"allowed": False, "reason": "insufficient-balance", "key": key}
            if self._reserved[key] + amount > self.limits[key]:
                return {"allowed": False, "reason": "budget-exceeded", "key": key,
                        "reserved_total": self._reserved[key]}
            self._reserved[key] += amount
            return {"allowed": True, "reason": "reserved", "key": key,
                    "reserved_total": self._reserved[key]}

    def pause_for_429(self, key, *, now, retry_after, quota_confirmed):
        if not quota_confirmed:
            return {"paused": False, "key": key, "reason": "quota-unconfirmed"}
        return {"paused": True, "key": key, "reason": "quota-429",
                "paused_until": now + retry_after}

    def confirmed_cost(self, key, *, charges, estimate_usd):
        """Provider charges are the truth; the estimate is labelled as such."""
        if charges is None:
            return {"cost_usd": None, "known": False,
                    "estimate_usd": estimate_usd, "key": key}
        return {"cost_usd": round(sum(charges), 6), "known": True,
                "estimate_usd": estimate_usd, "key": key}
