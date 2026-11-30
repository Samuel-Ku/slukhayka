#!/usr/bin/env bash
#
# GLM 5.3 як незалежний рев'юер, коли Codex-координатор без токенів.
#
# Caveman-стиснення: prompt ≤100 слів, відповідь ≤20 рядків, без преамбули й
# переказу. Замір на #1869: 1.5k output / 431k cache проти 5.0k output /
# 833k–1.73m cache у попередніх GLM-сесій — 45–73% менше токенів.
#
# Виклик:
#   scripts/agent/glm-review.sh <PR> spec|standards [--post]
# Змінні: GLM_REVIEW_GH — gh (тести), GLM_REVIEW_OPENCODE — opencode (тести),
#         GLM_REVIEW_MODEL — типова opencode-go/glm-5.3,
#         GLM_REVIEW_TMPDIR — scratch (типово ~/.cache/slukhayka/glm-review).
# НЕ ставить вердикт: після огляду його окремо фіксує scripts/review-pass.sh.
set -euo pipefail

GH="${GLM_REVIEW_GH:-gh}"
OPENCODE="${GLM_REVIEW_OPENCODE:-opencode}"
MODEL="${GLM_REVIEW_MODEL:-opencode-go/glm-5.3}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRATCH="${GLM_REVIEW_TMPDIR:-$HOME/.cache/slukhayka/glm-review}"

usage() {
  printf 'usage: scripts/agent/glm-review.sh <PR> spec|standards [--post]\n'
  printf '\n'
  printf 'Один caveman-огляд GLM 5.3 на точному head PR; друкує тіло огляду.\n'
  printf -- '--post також публікує його як COMMENTED review у PR.\n'
}

PR=""
KIND=""
POST=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h | --help) usage; exit 0 ;;
    --post) POST=1; shift ;;
    -*) printf 'FAIL  невідомий прапорець: %s\n' "$1" >&2; usage >&2; exit 2 ;;
    *)
      if [ -z "$PR" ]; then PR="$1"
      elif [ -z "$KIND" ]; then KIND="$1"
      else printf 'FAIL  зайвий аргумент: %s\n' "$1" >&2; exit 2
      fi
      shift
      ;;
  esac
done
[ -n "$PR" ] && [ -n "$KIND" ] || { usage >&2; exit 2; }
case "$PR" in *[!0-9]*) printf 'FAIL  номер PR має бути числом\n' >&2; exit 2 ;; esac
case "$KIND" in
  spec | standards) ;;
  *) printf "FAIL  тип огляду: spec або standards, не '%s'\n" "$KIND" >&2; exit 2 ;;
esac
command -v "$OPENCODE" >/dev/null 2>&1 || { printf 'FAIL  opencode не знайдено\n' >&2; exit 2; }
command -v "$GH" >/dev/null 2>&1 || { printf 'FAIL  gh не знайдено\n' >&2; exit 2; }

mkdir -p "$SCRATCH"
HEAD="$("$GH" pr view "$PR" --json headRefOid --jq '.headRefOid')"
[ -n "$HEAD" ] || { printf 'FAIL  не вдалося прочитати head PR #%s\n' "$PR" >&2; exit 2; }
SHORT="${HEAD:0:8}"

case "$KIND" in
  spec) TITLE="Spec" ;;
  standards) TITLE="Standards" ;;
esac
PROMPT="Independent $TITLE review. PR #$PR, exact head $HEAD, repo $ROOT. Read \`gh pr diff $PR\`, the issue it closes, and the changed files. Read-only: no edits, commits, push, merge, review-pass, Gradle. Check the issue's acceptance criteria and boundaries. Reply MAX 20 lines. Start \`## $TITLE review — head $SHORT\`. Bullets \`ACn PASS/FAIL — file:line reason\`. End \`VERDICT: PASS\` or \`VERDICT: CHANGES\`. Caveman: no preamble, recap, or evidence prose."

OUT="$SCRATCH/pr-$PR-$KIND.md"
ERR="$SCRATCH/pr-$PR-$KIND.err"
BODY="$SCRATCH/pr-$PR-$KIND.body.md"
TMPDIR="$SCRATCH" timeout "${GLM_REVIEW_TIMEOUT:-900}" \
  "$OPENCODE" run --model "$MODEL" --agent plan --auto --format default "$PROMPT" \
  >"$OUT" 2>"$ERR" || {
    printf 'FAIL  GLM-огляд не завершився; хвіст stderr:\n' >&2
    tail -20 "$ERR" >&2 || true
    exit 2
  }
awk 'BEGIN { printing = 0 } /^## (Spec|Standards) review/ { printing = 1 } printing { print }' "$OUT" >"$BODY"
if [ ! -s "$BODY" ]; then
  printf 'FAIL  у виводі GLM немає заголовка огляду; файл: %s\n' "$OUT" >&2
  exit 2
fi
if ! grep -Eq '^VERDICT: (PASS|CHANGES)$' "$BODY"; then
  printf 'FAIL  у виводі GLM немає VERDICT: PASS|CHANGES; файл: %s\n' "$BODY" >&2
  exit 2
fi
cat "$BODY"
if [ "$POST" = "1" ]; then
  "$GH" pr review "$PR" --comment --body-file "$BODY"
fi
