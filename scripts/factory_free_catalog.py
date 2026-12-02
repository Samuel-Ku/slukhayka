#!/usr/bin/env python3
"""Build a DSH pilot overlay for one currently free OpenRouter model."""

import argparse
import json
import re
import urllib.request
from decimal import Decimal, InvalidOperation

CATALOG = "https://openrouter.ai/api/v1/models"
MODEL_ID = re.compile(r"[a-z0-9][a-z0-9.-]*/[a-z0-9][a-z0-9.-]*:free")


def overlay(model_id, models):
    if not MODEL_ID.fullmatch(model_id):
        raise ValueError("use a pinned OpenRouter :free model")
    model = next((entry for entry in models if entry.get("id") == model_id), None)
    if not model or "tools" not in model.get("supported_parameters", []):
        raise ValueError("catalog does not confirm the requested model with tool support")
    pricing = model.get("pricing", {})
    try:
        free = {"prompt", "completion"} <= pricing.keys() and all(
            Decimal(str(value)) == 0 for value in pricing.values()
        )
    except (AttributeError, InvalidOperation):
        free = False
    if not free:
        raise ValueError("catalog does not confirm zero pricing")
    context = model.get("context_length")
    if type(context) is not int or context < 4096:
        raise ValueError("catalog does not confirm a usable context window")

    return f"""- id: llm-pi-ai
  config:
    providers:
      openrouter:
        apiKeyEnv: DSH_OPENROUTER_API_KEY
        api: openai-completions
        baseURL: https://openrouter.ai/api/v1
        retryPolicy:
          mode: normal
          maxRetries: 0
        models:
          - id: {model_id}
            name: {model_id}
            contextWindow: {context}
            maxTokens: {min(context // 2, 4800)}
            input:
              - text
- id: agent-default-model
  config:
    provider: openrouter
    model: {model_id}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", help="pinned OpenRouter model ending in :free")
    args = parser.parse_args()
    try:
        with urllib.request.urlopen(CATALOG, timeout=15) as response:
            data = json.load(response)["data"]
        print(overlay(args.model, data), end="")
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f"OpenRouter pilot overlay refused: {error}\n")


if __name__ == "__main__":
    main()
