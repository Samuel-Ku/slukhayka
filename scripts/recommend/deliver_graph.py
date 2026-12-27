#!/usr/bin/env python3
"""Sign and stage a built graph for publication; separate from the model process.

The model service never sees the signing key. The operator runs this process
with the graph, the private key and the matching public key; it refuses to
stage anything unless the signature verifies. One JSON envelope contains the
exact graph text and base64 DER ECDSA P-256 signature, replaced atomically.
"""
import argparse
import base64
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import tempfile
import time

MAX_BYTES = 8 * 1024 * 1024
MAX_ENVELOPE_BYTES = 2 * MAX_BYTES + 8192
SIGNATURE_MAX_BYTES = 4 * 1024


def sign(graph: Path, key: Path) -> bytes:
    with tempfile.TemporaryDirectory() as directory:
        raw = Path(directory) / "graph.sig"
        subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", str(key), "-out", str(raw), str(graph)],
            check=True, capture_output=True)
        return raw.read_bytes()


def verify(graph: Path, public_key: Path, signature: bytes) -> bool:
    with tempfile.TemporaryDirectory() as directory:
        raw = Path(directory) / "graph.sig"
        raw.write_bytes(signature)
        result = subprocess.run(
            ["openssl", "dgst", "-sha256", "-verify", str(public_key),
             "-signature", str(raw), str(graph)],
            capture_output=True, text=True)
        return result.returncode == 0 and "Verified OK" in result.stdout


def _unique_fields(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate JSON field")
    return result


def _integer(value):
    return type(value) is int or (type(value) is float and value.is_integer())


def validate(graph: Path) -> bytes:
    with graph.open("rb") as stream:
        content = stream.read(MAX_BYTES + 1)
    validate_content(content)
    return content


def validate_content(content: bytes) -> None:
    """Mirror Android PrecomputedRecommendationGraph before signing or serving."""
    if len(content) > MAX_BYTES:
        raise ValueError("graph exceeds 8 MiB")
    payload = json.loads(content.decode("utf-8"), object_pairs_hook=_unique_fields)
    if not isinstance(payload, dict) or not _integer(payload.get("schemaVersion")) or payload["schemaVersion"] != 1:
        raise ValueError("graph is not schemaVersion 1")
    public_fields = {"schemaVersion", "model", "revision", "catalogSha256", "generatedAt",
                     "expiresAt", "workKeys", "neighbors"}
    if set(payload) != public_fields or payload["model"] != "minishlab/potion-multilingual-128M":
        raise ValueError("only a public content graph may be staged")
    for name, length in (("revision", 40), ("catalogSha256", 64)):
        if not isinstance(payload[name], str) or not re.fullmatch(r"[0-9a-f]{%d}" % length, payload[name]):
            raise ValueError(f"invalid {name}")
    generated, expires = payload["generatedAt"], payload["expiresAt"]
    if not all(_integer(t) and 0 <= t < 2**53 for t in (generated, expires)):
        raise ValueError("invalid graph timestamp")
    now = time.time_ns() // 1_000_000
    if not 0 < expires - generated <= 7 * 86_400_000 or generated > now + 300_000 or now >= expires:
        raise ValueError("invalid graph lifetime")

    keys, rows = payload["workKeys"], payload["neighbors"]
    if not isinstance(keys, list) or not isinstance(rows, list) or len(keys) != len(rows):
        raise ValueError("graph workKeys/neighbors mismatch")
    if not 2 <= len(keys) <= 20_000:
        raise ValueError("graph must contain 2..20000 works")
    for key in keys:
        # Kotlin String.length counts UTF-16 code units.
        if not isinstance(key, str) or not key.strip() or len(key.encode("utf-16-le")) > 2 * 512:
            raise ValueError("invalid work key")
    if len(set(keys)) != len(keys):
        raise ValueError("duplicate work key")
    for index, row in enumerate(rows):
        if not isinstance(row, list) or len(row) > 32:
            raise ValueError("invalid graph row")
        seen = set()
        for edge in row:
            if not isinstance(edge, list) or len(edge) != 2:
                raise ValueError("invalid graph edge")
            target, score = edge
            if not _integer(target) or not 0 <= target < len(keys) or target == index or target in seen:
                raise ValueError("invalid graph target")
            if type(score) not in (int, float) or not 0 < score <= 1:
                raise ValueError("invalid graph score")
            seen.add(target)


def validate_envelope(body: bytes) -> bytes:
    """Check the wire format. The app verifies the signature against its pinned public key."""
    if len(body) > MAX_ENVELOPE_BYTES:
        raise ValueError("signed envelope exceeds transport limit")
    data = json.loads(body.decode("utf-8"), object_pairs_hook=_unique_fields)
    if not isinstance(data, dict) or set(data) != {"formatVersion", "signature", "graph"}:
        raise ValueError("invalid envelope fields")
    if not _integer(data["formatVersion"]) or data["formatVersion"] != 1 or not isinstance(data["graph"], str):
        raise ValueError("invalid envelope")
    signature = data["signature"]
    if not isinstance(signature, str) or not 0 < len(signature) <= SIGNATURE_MAX_BYTES:
        raise ValueError("invalid signature length")
    if base64.b64encode(base64.b64decode(signature, validate=True)).decode("ascii") != signature:
        raise ValueError("invalid signature encoding")
    content = data["graph"].encode("utf-8")
    validate_content(content)
    return content


def graph_etag(content: bytes) -> str:
    return f'W/"{hashlib.sha256(content).hexdigest()}"'


def deliver(graph: Path, key: Path, public_key: Path, output_dir: Path) -> dict:
    if graph.resolve() == (output_dir / "graph.json").resolve():
        raise ValueError("delivery needs a separate output directory; keep the raw worker graph")
    content = validate(graph)
    # Sign the captured, validated bytes, not a mutable worker path (no read/sign TOCTOU).
    with tempfile.TemporaryDirectory() as staging:
        captured = Path(staging) / "graph.json"
        captured.write_bytes(content)
        signature = sign(captured, key)
        if not signature or len(base64.b64encode(signature)) > SIGNATURE_MAX_BYTES:
            raise ValueError("signature is missing or too large")
        if not verify(captured, public_key, signature):
            raise ValueError("signature does not verify with the supplied public key")
    envelope = json.dumps({"formatVersion": 1, "graph": content.decode("utf-8"),
                           "signature": base64.b64encode(signature).decode("ascii")},
                          ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(envelope) > MAX_ENVELOPE_BYTES:
        raise ValueError("signed envelope exceeds transport limit")
    output_dir.mkdir(parents=True, exist_ok=True)
    graph_out = output_dir / "graph.json"
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=output_dir, prefix=".graph-", delete=False) as stream:
            temporary = Path(stream.name)
            stream.write(envelope)
            stream.flush()
            os.fchmod(stream.fileno(), 0o644)
            os.fsync(stream.fileno())
        os.replace(temporary, graph_out)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
    # Serve this weak ETag for graph.json. Re-signing identical graph bytes changes only the envelope.
    return {"etag": graph_etag(content), "graph": str(graph_out),
            "bytes": len(envelope), "graphBytes": len(content),
            "signatureBytes": len(signature), "formatVersion": 1}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--graph", required=True, type=Path)
    parser.add_argument("--key", required=True, type=Path)
    parser.add_argument("--public-key", required=True, type=Path)
    parser.add_argument("--output-dir", required=True, type=Path)
    args = parser.parse_args()
    print(json.dumps(deliver(args.graph, args.key, args.public_key, args.output_dir)))


if __name__ == "__main__":
    main()
