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

if __package__:
    from . import build_e5_experiment as e5, build_graph as potion
else:
    import build_e5_experiment as e5
    import build_graph as potion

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


def paired_start(graph, experiment):
    if (graph["model"] != potion.MODEL or experiment["model"] != e5.MODEL
            or experiment["revision"] != e5.REVISION):
        raise ValueError("expected Potion and pinned E5")
    if (graph["catalogSha256"] != experiment["catalogSha256"]
            or graph["workKeys"] != experiment["workKeys"]
            or max(map(len, graph["neighbors"])) != max(map(len, experiment["neighbors"]))):
        raise ValueError("different texts, keys or neighbour limits")
    start = max(graph["generatedAt"], experiment["generatedAt"])
    if start + 6 * 86_400_000 >= min(graph["expiresAt"], experiment["expiresAt"]):
        raise ValueError("no shared week of daily rankings")
    return start


def compare(modes, trial):
    if any(modes[k] != trial[k] for k in ("local", "light")):
        raise ValueError("control rankings changed")
    shelves = trial["hybrid"]
    return {name: sum(set(row) != set(modes[mode][index]) for index, row in shelves.items())
            for name, mode in (("vs_local", "local"), ("vs_potion", "hybrid"))}


def compile_replay(tmp, classpath, experiment, joint=False):
    jar = Path(tmp) / "replay.jar"
    sources = [SOURCE / f"{name}.kt" for name in UNITS]
    if experiment:
        # Compile an isolated reader. Do not relabel graphs or enable E5 in Android.
        reader = SOURCE / "PrecomputedRecommendationGraph.kt"
        code = reader.read_text()
        guard = f'require(json["model"] == "{potion.MODEL}")'
        if code.count(guard) != 1:
            raise ValueError("review the graph reader before running E5")
        copy = Path(tmp) / reader.name
        copy.write_text(code.replace(guard, f'require(json["model"] == "{e5.MODEL}")'))
        sources[sources.index(reader)] = copy
    if joint:
        ranker = SOURCE / "LocalRecommendationRanker.kt"
        copy = Path(tmp) / ranker.name
        copy.write_bytes(ranker.read_bytes())
        subprocess.run(["git", "apply", "--no-index", "-p0", HERE / "joint.patch"], cwd=tmp, check=True)
        sources[sources.index(ranker)] = copy
    subprocess.run(["java", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "-no-stdlib", "-no-reflect", "-cp", classpath,
                    *sources, HERE / ("Joint.kt" if joint else "Replay.kt"), "-d", jar], check=True)
    return jar


def replay(args, profiles, start, experiment=False):
    with tempfile.TemporaryDirectory() as tmp:
        jar = compile_replay(tmp, args.classpath, experiment)
        result = subprocess.run(["java", "-cp", f"{jar}{os.pathsep}{args.classpath}",
                                 "com.slukhayka.audiobooks.data.recommend.ReplayKt",
                                 args.books, args.e5 if experiment else args.graph, str(start)], check=True, text=True,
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
    parser.add_argument("--e5", type=Path, help="Paired offline E5 graph for the same public texts")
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
    start = paired_start(graph, json.loads(args.e5.read_bytes())) if args.e5 else graph["generatedAt"]
    modes = replay(args, profiles, start)
    extra = {}
    if args.e5:
        trial = replay(args, profiles, start, experiment=True)
        extra = dict(start=start, e5_sha256=hashlib.sha256(args.e5.read_bytes()).hexdigest(),
                     changed_membership=compare(modes, trial), catalog_sha256=graph["catalogSha256"],
                     max_neighbors=max(map(len, graph["neighbors"])))
        modes["e5"] = trial["hybrid"]
    report = dict(**extra, books_sha256=hashlib.sha256(raw).hexdigest(),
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
