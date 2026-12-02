#!/usr/bin/env python3
"""Build a DSH pilot overlay for one currently free OpenRouter model."""

import argparse
import json
import re
import urllib.request
from decimal import Decimal, InvalidOperation

CATALOG = "https://openrouter.ai/api/v1/models"
DISCOVERY = "https://raw.githubusercontent.com/ClawLabsAI/free-ai-models/main/data/models.json"
MODEL_ID = re.compile(r"[a-z0-9][a-z0-9.-]*/[a-z0-9][a-z0-9.-]*:free")


def overlay(model_id, models):
    if not isinstance(model_id, str) or not MODEL_ID.fullmatch(model_id):
        raise ValueError("use a pinned OpenRouter :free model")
    if not isinstance(models, list):
        raise ValueError("expected an OpenRouter catalog list")
    model = next((entry for entry in models if isinstance(entry, dict) and entry.get("id") == model_id), {})
    parameters = model.get("supported_parameters")
    if (not isinstance(parameters, list) or not all(isinstance(item, str) for item in parameters)
            or "tools" not in parameters):
        raise ValueError("catalog does not confirm the requested model with tool support")
    pricing = model.get("pricing")
    if not isinstance(pricing, dict) or not {"prompt", "completion"} <= pricing.keys():
        raise ValueError("catalog does not confirm zero pricing")
    try:
        free = all(
            type(value) in (str, int, float) and Decimal(str(value)) == 0
            for value in pricing.values()
        )
    except InvalidOperation:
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
- id: session-title-llm
  disabled: true
"""


def candidates(ranked_models, official_models):
    """Keep the upstream ranking after checking the official catalog."""
    if not isinstance(ranked_models, list) or not isinstance(official_models, list):
        raise ValueError("expected catalog and ranking lists")
    catalog = {model["id"]: model for model in official_models
               if isinstance(model, dict) and isinstance(model.get("id"), str)}
    ranked = {}
    for candidate in ranked_models:
        if not isinstance(candidate, dict):
            continue
        model_id, rank = candidate.get("id"), candidate.get("rank")
        if not isinstance(model_id, str) or type(rank) is not int or rank < 1:
            continue
        try:
            overlay(model_id, [catalog[model_id]])
        except (KeyError, ValueError):
            continue
        ranked[model_id] = min(rank, ranked.get(model_id, rank))
    return sorted(ranked, key=lambda model_id: (ranked[model_id], model_id))


def fetch_json(url):
    with urllib.request.urlopen(url, timeout=15) as response:
        return json.load(response)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", nargs="?", help="pinned OpenRouter model ending in :free")
    parser.add_argument("--list-candidates", action="store_true", help="cross-check ClawLabs ranking")
    args = parser.parse_args()
    if bool(args.model) == args.list_candidates:
        parser.error("provide a pinned model or --list-candidates")
    try:
        models = fetch_json(CATALOG)["data"]
        if args.list_candidates:
            discovery = fetch_json(DISCOVERY)
            print(json.dumps({"discovery_updated_at": discovery["updated_at"],
                              "candidate_models": candidates(discovery["models"], models)}))
        else:
            print(overlay(args.model, models), end="")
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f"OpenRouter pilot overlay refused: {error}\n")


if __name__ == "__main__":
    main()
