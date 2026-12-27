"""Fit an offline E5 weight on single seeds, then evaluate unseen pairs once."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

if __package__:
    from . import evaluate_replay as replay
else:
    import evaluate_replay as replay

HERE = replay.HERE
WEIGHTS = (0.025, 0.05, 0.1, 0.2, 0.4)


def select_weight(scores):
    # Compare nonzero challengers only. Zero remains the independent local control.
    return max(WEIGHTS, key=lambda w: (scores[str(w)]["ndcg_at_10"],
                                       scores[str(w)]["recall_at_10"], -w))


def flatten(pairs, training, catalog):
    used = {key for p in training for key in [p["seed"], *p["expected"], *p["avoid"]]}
    profiles = []
    for p in pairs:
        seeds, groups = p["seeds"], p["expected"]
        expected = [key for group in groups for key in group]
        keys = seeds + expected + p["avoid"]
        if (len(seeds) != 2 or [len(g) for g in groups] != [3, 3] or len(p["avoid"]) != 2
                or len(set(keys)) != len(keys) or set(seeds) & used or not set(keys) <= catalog):
            raise ValueError("invalid or reused pair")
        used.update(seeds)
        profiles.append(dict(seed=seeds[0], expected=expected, avoid=p["avoid"]))
    replay.validate(profiles, catalog)
    return profiles


def metrics(pairs, profiles, shelves, catalog, days=7):
    result = replay.score(profiles, shelves, catalog, days)
    both = over = 0
    for p in pairs:
        first, second = p["seeds"]
        for day in range(days):
            row = set(shelves[first, day])
            if second in row:
                raise ValueError("second seed leaked")
            both += all(row.intersection(group) for group in p["expected"])
            if day and len(row.intersection(shelves[first, day - 1])) > 2:
                over += 1
    return dict(result, both_interests=both, transitions_above_two=over)


def rankings(args, jar, start, inputs, variants):
    requests, lines = {}, []
    for mode, (weight, balance, cap) in variants.items():
        for seeds in inputs:
            index = str(len(lines))
            requests[index] = mode, seeds[0]
            lines.append("\t".join([index, str(weight), str(balance).lower(), str(cap).lower(), *seeds]))
    output = subprocess.run(["java", "-cp", f"{jar}{os.pathsep}{args.classpath}",
                             "com.slukhayka.audiobooks.data.recommend.JointKt",
                             args.books, args.e5, str(start)], check=True, text=True,
                            input="\n".join(lines) + "\n", stdout=subprocess.PIPE)
    modes = {name: {} for name in variants}
    for line in output.stdout.splitlines():
        index, day, *keys = line.split("\t")
        mode, seed = requests[index]
        key = seed, int(day)
        if key in modes[mode]:
            raise ValueError("duplicate shelf")
        modes[mode][key] = keys
    return modes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--books", type=Path, required=True)
    parser.add_argument("--e5", type=Path, required=True)
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--catalog", choices=["Sluhayua", "LibriVox"], required=True)
    args = parser.parse_args()
    uk = args.catalog == "Sluhayua"
    labels = HERE / ("blind-profiles.json" if uk else "blind-librivox.json")
    files = [HERE / f"mixed-{name}.json" for name in (("a", "b") if uk else ("lv",))]
    training = json.loads(labels.read_bytes())
    graph = json.loads(args.e5.read_bytes())
    catalog = set(graph["workKeys"])
    books = [line.split("\t")[0] for line in args.books.read_text().splitlines()]
    if (graph["model"] != replay.e5.MODEL or graph["revision"] != replay.e5.REVISION
            or set(books) != catalog or len(books) != len(catalog)):
        raise ValueError("expected pinned E5 and matching catalogue")
    start = graph["generatedAt"]
    replay.validate(training, catalog)
    with tempfile.TemporaryDirectory() as tmp:
        jar = replay.compile_replay(tmp, args.classpath, experiment=True, joint=True)
        grid = {str(w): (w, False, False) for w in (0, "gap", *WEIGHTS)}
        rows = rankings(args, jar, start, [[p["seed"]] for p in training], grid)
        scores = {name: replay.score(training, r, catalog, 7) for name, r in rows.items()}
        weight = select_weight(scores)
        pairs = [p for f in files for p in json.loads(f.read_bytes())]
        profiles = flatten(pairs, training, catalog)
        variants = {"gap": ("gap", False, False)}
        for name, w in (("local", 0), ("joint", weight)):
            for suffix, balance, cap in (("", False, False), ("_balance", True, False),
                                         ("_cap", False, True), ("_both", True, True)):
                variants[name + suffix] = w, balance, cap
        rows = rankings(args, jar, start, [p["seeds"] for p in pairs], variants)
        results = {name: metrics(pairs, profiles, r, catalog) for name, r in rows.items()}
    for score in scores.values():
        score.pop("distinct_by_seed")
    hashes = {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in [args.books, args.e5, labels, *files]}
    print(json.dumps(dict(start=start, inputs=hashes, calibration=scores, weight=weight, holdout=results),
                     ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
