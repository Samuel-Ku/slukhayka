#!/usr/bin/env python3
"""Build an unsigned E5 graph for offline evaluation of public Works only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import time

if __package__:
    from .build_graph import atomic_write, build_graph, cached_vectors, fit_artifact, read_catalog
else:
    from build_graph import atomic_write, build_graph, cached_vectors, fit_artifact, read_catalog

MODEL = "intfloat/multilingual-e5-small"
REVISION = "614241f622f53c4eeff9890bdc4f31cfecc418b3"
# Staged copies of onnx/model.onnx and tokenizer.json from this revision.
FILES = {
    "model.onnx": "ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665",
    "tokenizer.json": "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39",
}
THREADS = 3
MAX_TOKENS = 128


class E5Encoder:
    def __init__(self, directory):
        for name, expected in FILES.items():
            digest = hashlib.sha256()
            with (directory / name).open("rb") as stream:
                for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                    digest.update(chunk)
            if digest.hexdigest() != expected:
                raise ValueError(f"{name} does not match {MODEL}@{REVISION}")

        import onnxruntime as rt
        from tokenizers import Tokenizer

        rt.disable_telemetry_events()
        options = rt.SessionOptions()
        options.intra_op_num_threads = THREADS
        self.session = rt.InferenceSession(str(directory / "model.onnx"), sess_options=options,
                                           providers=["CPUExecutionProvider"])
        self.tokenizer = Tokenizer.from_file(str(directory / "tokenizer.json"))
        self.tokenizer.enable_truncation(max_length=MAX_TOKENS)
        self.tokenizer.enable_padding(pad_id=1, pad_token="<pad>")

    def encode(self, texts):
        import numpy as np

        fields = {"input_ids": "ids", "attention_mask": "attention_mask", "token_type_ids": "type_ids"}
        batches = []
        for start in range(0, len(texts), 8):
            tokens = self.tokenizer.encode_batch(["query: " + text for text in texts[start:start + 8]])
            inputs = {
                item.name: np.array([getattr(row, fields[item.name]) for row in tokens], dtype=np.int64)
                for item in self.session.get_inputs()
            }
            hidden = self.session.run(None, inputs)[0]
            mask = inputs["attention_mask"][:, :, None]
            batches.append((hidden * mask).sum(axis=1) / mask.sum(axis=1))
        # cached_vectors applies L2 normalization after merging cached and fresh rows.
        return np.concatenate(batches)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model-dir", required=True, type=Path)
    parser.add_argument("--catalog", required=True, type=Path)
    parser.add_argument("--cache", required=True, type=Path, help="Dedicated experiment SQLite cache")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--top-k", type=int, default=24, choices=range(1, 33))
    args = parser.parse_args(argv)
    os.environ["TOKENIZERS_PARALLELISM"] = "false"
    for name in ("OPENBLAS_NUM_THREADS", "OMP_NUM_THREADS", "MKL_NUM_THREADS"):
        os.environ[name] = str(THREADS)

    catalog = read_catalog(args.catalog)
    cache_id = f"{MODEL}:query:mean:{MAX_TOKENS}"
    matrix, computed = cached_vectors(catalog, args.cache, cache_id, REVISION,
                                      lambda: E5Encoder(args.model_dir))
    graph = build_graph(catalog, matrix, REVISION, int(time.time() * 1000), args.top_k)
    graph["model"] = MODEL
    content, width = fit_artifact(graph)
    atomic_write(args.output, content)
    print(json.dumps({"works": len(catalog), "computed": computed, "topK": width,
                      "bytes": len(content), "output": str(args.output)}))


if __name__ == "__main__":
    main()
