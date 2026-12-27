"""Offline evaluation only. Never publish this unsigned graph or mix it into public metadata.

The trusted profile service supplies a consistent snapshot of device consent receipts and
current Work facts. Input records contain neither playback history nor impression logs.
"""
from collections import Counter, defaultdict
from dataclasses import dataclass
from itertools import combinations
from math import sqrt

CONSENT_VERSION = 2
TTL_MS = 72 * 60 * 60 * 1000


@dataclass(frozen=True)
class Receipt:
    epoch: int
    version: int
    active: bool


@dataclass(frozen=True)
class Fact:
    profile: str
    device: str
    epoch: int
    work: str
    revision: int
    rating: int | None = None
    favorite: bool = False
    completed: bool = False
    selected: bool = False

    def strength(self):
        if self.rating is not None:
            if type(self.rating) is not int or not 1 <= self.rating <= 5:
                raise ValueError("invalid work rating")
            return self.rating if self.rating >= 4 else 0
        return 3 if self.favorite else 2 if self.selected else 1 if self.completed else 0


def build(facts, receipts, generation, now_ms, catalog):
    """Collapse devices before counting. A stale receipt cannot restore a revoked contribution."""
    if type(generation) is not int or generation < 1:
        raise ValueError("missing consent generation")
    current = defaultdict(dict)
    for fact in facts:
        receipt = receipts.get((fact.profile, fact.device))
        if not receipt or receipt.active is not True or receipt.version != CONSENT_VERSION:
            continue
        if receipt.epoch != fact.epoch or fact.work not in catalog:
            continue
        if not fact.profile or not fact.device or fact.epoch < 1 or fact.revision < 1:
            raise ValueError("invalid profile revision")
        if any(type(flag) is not bool for flag in (fact.favorite, fact.completed, fact.selected)):
            raise ValueError("invalid fact")
        strength = fact.strength()
        previous = current[fact.profile].get(fact.work)
        # Revisions are assigned by the service across the linked profile.
        # Conflicting equal revisions fail closed in favour of the weaker signal.
        if previous is None or fact.revision > previous[0] or (
                fact.revision == previous[0] and strength < previous[1]):
            current[fact.profile][fact.work] = (fact.revision, strength)

    profiles = []
    for works in current.values():
        eligible = sorted(((-strength, -revision, key) for key, (revision, strength)
                           in works.items() if strength > 0))
        if len(eligible) >= 3:
            profiles.append(sorted(key for _, _, key in eligible[:100]))
    if len(profiles) < 50:
        return None

    totals = Counter(key for works in profiles for key in works)
    # Pairs involving a rare work cannot reach the disclosure threshold.
    pairs = Counter()
    for works in profiles:
        pairs.update(combinations((key for key in works if totals[key] >= 10), 2))
    rows = defaultdict(list)
    for (a, b), support in pairs.items():
        if support < 10:
            continue
        score = round(support / sqrt(totals[a] * totals[b]) * support / (support + 10), 6)
        rows[a].append((b, score))
        rows[b].append((a, score))
    if not rows:
        return None
    keys = sorted(rows)
    indices = {key: i for i, key in enumerate(keys)}
    neighbors = [[[indices[key], score] for key, score in
                  sorted(rows[source], key=lambda edge: (-edge[1], edge[0]))[:20]] for source in keys]
    return dict(schemaVersion=1, signalVersion=1, consentGeneration=generation,
                generatedAt=now_ms, expiresAt=now_ms + TTL_MS, workKeys=keys, neighbors=neighbors)


class EvaluationGraph:
    """Fail closed while rebuilding. No stale fallback after revocation or build failure."""
    def __init__(self):
        self._snapshot = None
        self._generation = 0

    def rebuild(self, facts, receipts, generation, now_ms, catalog):
        if generation < self._generation:
            raise ValueError("stale consent generation")
        self._snapshot = None
        self._generation = generation
        snapshot = build(facts, receipts, generation, now_ms, catalog)
        if generation == self._generation:
            self._snapshot = snapshot

    def read(self, generation, now_ms):
        graph = self._snapshot
        if graph and graph["consentGeneration"] == generation and graph["generatedAt"] <= now_ms < graph["expiresAt"]:
            return graph
        return None


def rerank(graph, local_scores, positive_weights, excluded, *, generation, now_ms):
    """Offline replay on an already filtered local pool. No edge leaves the local score intact."""
    scores = {key: value for key, value in local_scores.items() if key not in excluded}
    if not graph or graph["consentGeneration"] != generation or not graph["generatedAt"] <= now_ms < graph["expiresAt"]:
        return scores
    keys = graph["workKeys"]
    for key, row in zip(keys, graph["neighbors"], strict=True):
        if key not in scores:
            continue
        total = weight = 0.0
        for index, affinity in row:
            strength = positive_weights.get(keys[index], 0)
            if strength > 0:
                total += affinity * strength
                weight += strength
        if weight:
            scores[key] = .7 * scores[key] + .3 * total / weight
    return scores
