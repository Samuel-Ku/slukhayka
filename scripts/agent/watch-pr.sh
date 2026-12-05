#!/usr/bin/env bash
#
# Один блокуючий watcher замість циклу `sleep` + `gh pr checks` (#retro).
#
# Навіщо. Сесія зробила 214 викликів `sleep` на 63 892 с (17.7 год) і 248
# `gh pr checks`; кожен `sleep` — окремий хід моделі з усім контекстом. `gh`
# уже вміє чекати сам: `gh pr checks --watch` повертається, коли всі чеки
# завершились, і віддає код 1 на падінні. Тож чекати треба ОДНИМ викликом.
#
# Виклик: scripts/agent/watch-pr.sh <номер-PR> [--interval <сек>]
# Змінні: WATCH_PR_GH — шлях до gh (типово `gh`; для тестів),
#         WATCH_PR_INTERVAL — типовий інтервал опитування (30 с).
# Коди: 0 — усі чеки зелені; 1 — є падіння/скасування; 2 — аргументи/gh.
set -euo pipefail

GH="${WATCH_PR_GH:-gh}"
INTERVAL="${WATCH_PR_INTERVAL:-30}"

usage() {
  printf 'usage: scripts/agent/watch-pr.sh <номер-PR> [--interval <сек>]\n'
  printf '\n'
  printf 'Один виклик чекає, доки CI PR завершиться (gh pr checks --watch).\n'
  printf 'Коди: 0 — зелені; 1 — є падіння; 2 — аргументи або gh.\n'
}

PR_NUMBER=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h | --help) usage; exit 0 ;;
    --interval)
      if [ "$#" -lt 2 ]; then
        printf 'FAIL  --interval потребує число секунд\n' >&2
        usage >&2
        exit 2
      fi
      INTERVAL="$2"
      shift 2
      ;;
    -*) printf 'FAIL  невідомий прапорець: %s\n' "$1" >&2; usage >&2; exit 2 ;;
    *)
      if [ -n "$PR_NUMBER" ]; then
        printf 'FAIL  зайвий аргумент: %s\n' "$1" >&2
        exit 2
      fi
      PR_NUMBER="$1"
      shift
      ;;
  esac
done

if [ -z "$PR_NUMBER" ]; then
  usage >&2
  exit 2
fi
case "$PR_NUMBER" in
  *[!0-9]*) printf "FAIL  номер PR має бути числом: '%s'\n" "$PR_NUMBER" >&2; exit 2 ;;
esac
if ! [[ "$INTERVAL" =~ ^[0-9]+$ ]]; then
  printf "FAIL  інтервал має бути додатним числом: '%s'\n" "$INTERVAL" >&2
  exit 2
fi
if [ "$INTERVAL" -le 0 ]; then
  printf "FAIL  інтервал має бути додатним числом: '%s'\n" "$INTERVAL" >&2
  exit 2
fi
if ! command -v "$GH" >/dev/null 2>&1; then
  printf 'FAIL  gh не знайдено (%s)\n' "$GH" >&2
  exit 2
fi

exec "$GH" pr checks "$PR_NUMBER" --watch --interval "$INTERVAL"
