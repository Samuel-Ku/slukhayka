"""Synthetic offline Hit@10 smoke test. No input, persistence or production quality estimate."""
import json
from random import Random

if __package__:
    from . import build_collaborative as model
else:
    import build_collaborative as model


def fixture():
    # Six taste groups, three per broad genre. Synthetic authors span groups.
    rng = Random(31)
    catalog = {str(i): (i // 24, i % 5) for i in range(48)}
    receipts, facts, targets = {}, [], {}
    for i in range(120):
        profile = str(i)
        receipts[profile, "device"] = model.Receipt(1, model.CONSENT_VERSION, True)
        start = i // 20 * 8
        works = [str(n) for n in range(start, start + 8)]
        rng.shuffle(works)
        target = works.pop()
        # Some listeners next choose another group within the same genre.
        if rng.random() < 0.2:
            target = rng.choice([key for key, (genre, _) in catalog.items()
                                 if genre == start // 24 and not start <= int(key) < start + 8])
        targets[profile] = target
        negative = works.pop()
        for work in works + [negative]:
            rating = 1 if work == negative else 5
            facts.append(model.Fact(profile, "device", 1, work, 1, rating=rating, completed=True))
    return catalog, receipts, facts, targets


def local_pool(catalog, history):
    # A genre and author proxy, not the Android ranker. Only observed facts are available.
    positive = {f.work: f.strength() for f in history if f.strength()}
    negative = {f.work for f in history if not f.strength()}
    genres, authors = zip(*(catalog[key] for key in positive))
    scores = {
        key: (0.25 * genres.count(genre) + 0.1 * authors.count(author)) / len(positive)
        for key, (genre, author) in catalog.items() if key not in positive
    }
    return scores, positive, negative


def top10(scores):
    return sorted(scores, key=lambda key: (-scores[key], key))[:10]


def cohorts(receipts):
    order = list(receipts)
    Random(54).shuffle(order)
    for percent in (10, 25, 50, 75, 100):
        yield percent, {key: receipts[key] for key in order[:len(order) * percent // 100]}


def run():
    catalog, receipts, facts, targets = fixture()
    pools = []
    local_hits = negative_leaks = stale_changes = 0
    for profile, target in targets.items():
        history = [f for f in facts if f.profile == profile]
        scores, positive, negative = local_pool(catalog, history)
        local = {k: v for k, v in scores.items() if k not in negative}
        pools.append((scores, positive, negative, local, target))
        local_hits += target in top10(local)

    # Nested training cohorts, always evaluated on the same held-out choices.
    levels = []
    for percent, cohort in cohorts(receipts):
        training = [f for f in facts if (f.profile, f.device) in cohort]
        store = model.EvaluationGraph()
        store.rebuild(training, cohort, 1, 0, catalog)
        graph = store.read(1, 0)
        changed = shared_hits = 0
        for scores, positive, negative, local, target in pools:
            shared = model.rerank(graph, scores, positive, negative, generation=1, now_ms=0)
            changed += shared != local
            shared_hits += target in top10(shared)
            negative_leaks += len(negative.intersection(shared))
        levels.append(dict(percent=percent, training_profiles=len(cohort),
                           graph_available=graph is not None, coverage=changed / len(pools),
                           hit_at_10=shared_hits / len(pools)))

    if graph is None:
        raise RuntimeError("Synthetic cohort failed to build a graph")

    # Replay old facts against revoked receipts. Below 50 active profiles no graph may survive.
    for key in list(receipts)[49:]:
        receipts[key] = model.Receipt(2, model.CONSENT_VERSION, False)
    store.rebuild(facts, receipts, 2, 1, catalog)
    blocked = store.read(1, 1) is None and store.read(2, 1) is None

    for scores, positive, negative, local, _ in pools:
        stale = model.rerank(graph, scores, positive, negative, generation=2, now_ms=1)
        stale_changes += stale != local
    return dict(cases=len(targets), local_hit_at_10=local_hits / len(targets),
                collaborative_hit_at_10=levels[-1]["hit_at_10"], levels=levels,
                negative_leaks=negative_leaks, revocation_blocked_graph=blocked,
                stale_graph_changes=stale_changes)


if __name__ == "__main__":
    print(json.dumps(run(), sort_keys=True))
