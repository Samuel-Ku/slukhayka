"""Offline evaluation of frozen judgements. Unlabelled works are not explicit negatives."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import statistics
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parents[1] / "app/src/main/java/com/slukhayka/audiobooks/data/recommend"
UNITS = ("LocalRecommendationRanker", "NegativeRecommendationIndex", "PrecomputedRecommendationGraph",
         "RecommendationEngine", "BookRecommendationText", "RecommendationPersonalization",
         "TextEmbedder", "RecommendationRefreshPolicy")


def validate(profiles, catalog):
    seeds = set()
    for profile in profiles:
        seed = profile["seed"]
        keys = [seed, *profile["expected"], *profile["avoid"]]
        if (seed in seeds or not profile["expected"] or len(set(keys)) != len(keys)
                or not set(keys) <= catalog):
            raise ValueError(f"unknown, duplicate or contradictory labels for {seed}")
        seeds.add(seed)
    if not seeds:
        raise ValueError("empty profiles")


def score(profiles, shelves, catalog, days):
    validate(profiles, catalog)
    if set(shelves) != {(p["seed"], day) for p in profiles for day in range(days)}:
        raise ValueError("incomplete replay")
    repeats, hits, ndcg, recall = [], [], [], []
    unique = avoided = 0
    by_seed = {}
    for p in profiles:
        seed, expected, avoid = p["seed"], set(p["expected"]), set(p["avoid"])
        ideal = sum(1 / math.log2(i + 2) for i in range(min(10, len(expected))))
        found = set()
        for day in range(days):
            row = shelves[seed, day]
            chosen = set(row)
            if len(row) != 10 or len(chosen) != 10 or seed in chosen or not chosen <= catalog:
                raise ValueError(f"invalid top ten for {seed}")
            if day:
                repeats.append(len(chosen.intersection(shelves[seed, day - 1])))
            hits.append(len(chosen & expected))
            recall.append(hits[-1] / len(expected))
            avoided += len(chosen & avoid)
            found.update(chosen & expected)
            ndcg.append(sum(1 / math.log2(i + 2) for i, key in enumerate(row) if key in expected) / ideal)
        by_seed[seed] = len(found)
        unique += len(found)
    return dict(shelves=len(hits), hit_at_10=round(sum(n > 0 for n in hits) / len(hits), 4),
                recall_at_10=round(statistics.mean(recall), 4),
                ndcg_at_10=round(statistics.mean(ndcg), 4), labelled_hits=sum(hits),
                distinct_hits=unique, avoid_appearances=avoided,
                median_repeats=statistics.median(repeats) if repeats else None, distinct_by_seed=by_seed)


def replay(args, profiles, start):
    with tempfile.TemporaryDirectory() as tmp:
        jar = Path(tmp) / "replay.jar"
        subprocess.run(["java", "-cp", args.classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-cp", args.classpath,
                        *(SOURCE / f"{name}.kt" for name in UNITS), HERE / "Replay.kt", "-d", jar], check=True)
        result = subprocess.run(["java", "-cp", f"{jar}{os.pathsep}{args.classpath}",
                                 "com.slukhayka.audiobooks.data.recommend.ReplayKt",
                                 args.books, args.graph, str(start)], check=True, text=True,
                                input="".join(p["seed"] + "\n" for p in profiles), stdout=subprocess.PIPE)
    modes = {key: {} for key in ("light", "local", "hybrid")}
    for line in result.stdout.splitlines():
        mode, seed, day, *keys = line.split("\t")
        index = seed, int(day)
        if index in modes[mode]:
            raise ValueError("duplicate shelf")
        modes[mode][index] = keys
    return modes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--books", type=Path, required=True)
    parser.add_argument("--graph", type=Path, required=True)
    parser.add_argument("--profiles", type=Path, default=HERE / "blind-profiles.json")
    parser.add_argument("--classpath", required=True, help="Local K2 compiler, stdlib, Moshi and Okio jars")
    parser.add_argument("--retrieval", nargs="*", type=Path, default=[])
    args = parser.parse_args()
    profiles = json.loads(args.profiles.read_bytes())
    raw = args.books.read_bytes()
    rows = [line.split("\t") for line in raw.decode().splitlines()]
    authors = {r[0]: r[2].strip().casefold() for r in rows}
    catalog = set(authors)
    if len(catalog) != len(rows):
        raise ValueError("duplicate Work keys")
    validate(profiles, catalog)
    graph = json.loads(args.graph.read_bytes())
    if set(graph["workKeys"]) != catalog:
        raise ValueError("graph and catalogue keys differ")
    modes = replay(args, profiles, graph["generatedAt"])
    report = dict(books_sha256=hashlib.sha256(raw).hexdigest(),
                  profiles_sha256=hashlib.sha256(args.profiles.read_bytes()).hexdigest(),
                  graph_sha256=hashlib.sha256(args.graph.read_bytes()).hexdigest(),
                  modes={name: score(profiles, rows, catalog, 7) for name, rows in modes.items()})
    for mode, shelves in modes.items():
        counts = [len({authors[key] for key in row} - {"", "казка"}) for row in shelves.values()]
        report["modes"][mode]["mean_authors"] = round(statistics.mean(counts), 2)
    retrieval = {}
    digest = None
    for path in args.retrieval:
        data = json.loads(path.read_bytes())
        keys = data["workKeys"]
        if set(keys) != catalog or len(keys) != len(catalog) or digest not in (None, data["catalogSha256"]):
            raise ValueError("retrieval experiments must use the same public texts")
        digest = data["catalogSha256"]
        rows = dict(zip(keys, data["neighbors"], strict=True))
        top = {}
        for profile in profiles:
            seed = profile["seed"]
            indices = [i for i, _ in rows[seed][:10]]
            if any(type(i) is not int or not 0 <= i < len(keys) for i in indices):
                raise ValueError("invalid retrieval neighbour")
            top[seed, 0] = [keys[i] for i in indices]
        if data["model"] in retrieval:
            raise ValueError("duplicate retrieval model")
        retrieval[data["model"]] = score(profiles, top, catalog, 1)
    report["retrieval"] = retrieval
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
