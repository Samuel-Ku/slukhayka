#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
assets="$root/app/src/main/assets/models/e5"
manifest="$root/scripts/e5-assets.sha256"
base=https://huggingface.co/Xenova/multilingual-e5-small/resolve/761b726dd34fb83930e26aab4e9ac3899aa1fa78
if command -v sha256sum >/dev/null 2>&1; then
  checksum=(sha256sum)
else
  checksum=(shasum -a 256)
fi

case "${1:-}" in
  verify)
    if ! (cd "$assets" && "${checksum[@]}" -c "$manifest"); then
      echo "Missing or invalid E5 assets. Run ./gradlew :app:downloadE5Model" >&2
      exit 1
    fi
    ;;
  download)
    mkdir -p "$assets" "$root/app/build"
    stage=$(mktemp -d "$root/app/build/e5.XXXXXXXX")
    trap 'rm -rf "$stage"' EXIT
    while read -r hash file; do
      if (cd "$assets" && printf '%s  %s\n' "$hash" "$file" | "${checksum[@]}" -c - >/dev/null 2>&1); then
        continue
      fi
      case "$file" in
        model.onnx) remote=onnx/model_quantized.onnx ;;
        tokenizer.json) remote=tokenizer.json ;;
        *) exit 2 ;;
      esac
      curl --fail --silent --show-error --location --retry 2 --max-time 1200 \
        --output "$stage/$file" "$base/$remote"
      (cd "$stage" && printf '%s  %s\n' "$hash" "$file" | "${checksum[@]}" -c -)
    done < "$manifest"
    # Publish only after every required download has passed verification.
    for file in model.onnx tokenizer.json; do
      if [[ -f "$stage/$file" ]]; then
        mv "$stage/$file" "$assets/$file"
      fi
    done
    ;;
  *) exit 2 ;;
esac
