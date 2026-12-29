#!/usr/bin/env bash
#
# «На якій гілці я стою і чим вона відрізняється від main» — однією командою.
#
# Навіщо. Сесія чотири рази запускала `scripts/merge-pr.sh` з кореневої копії,
# де теки `scripts/` немає взагалі — і отримувала «No such file or directory»
# замість відповіді «ти не в тому дереві». Двічі з цього народилось хибне
# «файлу не існує» про файл, який у `main` є.
#
# Що друкує: гілку, ahead/behind `origin/main`, різницю набору файлів
# (лише-в-main / лише-тут), кількість незакомічених змін і ПОРЯДОК гілок —
# три числа: локальні, дерева (`git worktree list`), `origin`.
#
# Коди виходу:
#   0 — робоче дерево збігається з `origin/main` за набором файлів
#   1 — НЕ збігається (ти не на main)
#   2 — не вдалося прочитати стан репозиторію або порівняти дерева
#
# `--quiet` — один рядок вердикту.
#
# `--mine <шлях>…` — інше питання: чи брудний КОЖЕН із названих шляхів. Автор
# знає, що він редагував; дерево каже, чи це справді незакомічено (`git status`
# по кожному), тож чужі правки в тому самому дереві не видаються за свої.
# Коди виходу тут: 0 — жоден не брудний, 1 — хоч один брудний, 2 — шляхів не
# названо, шлях відсутній або git не зміг визначити його стан.

set -uo pipefail

QUIET=0
MINE_MODE=0
MINE=()

while [ $# -gt 0 ]; do
    case "$1" in
        --quiet)
            QUIET=1
            shift
            ;;
        --mine)
            MINE_MODE=1
            shift
            while [ $# -gt 0 ]; do
                MINE+=("$1")
                shift
            done
            ;;
        *)
            echo "whereami: невідомий аргумент '$1'" >&2
            exit 2
            ;;
    esac
done

if [ "$MINE_MODE" = "1" ] && [ "${#MINE[@]}" = "0" ]; then
    echo "whereami: --mine без шляхів — назви, що вважати своїм" >&2
    exit 2
fi

if [ "$(git rev-parse --is-inside-work-tree 2>/dev/null)" != true ]; then
    echo "whereami: не всередині робочого дерева git" >&2
    exit 2
fi

BRANCH="$(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo '?')"

if [ "$MINE_MODE" = "1" ]; then
    MINE_DIRTY=0
    MINE_UNKNOWN=0
    for path in "${MINE[@]}"; do
        if [ ! -e "$path" ]; then
            echo "немає:   $path"
            MINE_UNKNOWN=$((MINE_UNKNOWN + 1))
        elif ! status="$(git --literal-pathspecs status --porcelain -- "$path")"; then
            echo "невідомо: $path"
            MINE_UNKNOWN=$((MINE_UNKNOWN + 1))
        elif [ -n "$status" ]; then
            echo "брудний: $path"
            MINE_DIRTY=$((MINE_DIRTY + 1))
        else
            echo "чистий:  $path"
        fi
    done
    echo "мої незакомічені: $MINE_DIRTY з ${#MINE[@]} (гілка: $BRANCH)"
    if [ "$MINE_UNKNOWN" -gt 0 ]; then
        exit 2
    fi
    if [ "$MINE_DIRTY" -gt 0 ]; then
        exit 1
    fi
    exit 0
fi

BASE="origin/main"

if ! git rev-parse --verify --quiet "$BASE" >/dev/null 2>&1; then
    echo "whereami: посилання '$BASE' недоступне — зроби git fetch" >&2
    exit 2
fi

COUNTS="$(git rev-list --left-right --count "$BASE...HEAD")" || exit 2
read -r BEHIND AHEAD <<< "$COUNTS" || exit 2

if [ "$QUIET" = "1" ]; then
    if [ "$BRANCH" = "main" ] && [ "$AHEAD" = "0" ]; then
        echo "на main"
        exit 0
    fi
    echo "НЕ на main (гілка: $BRANCH)"
    exit 1
fi

echo "гілка:        $BRANCH"
echo "origin/main:  позаду $BEHIND, попереду $AHEAD"

TMP="$(mktemp -d "${TMPDIR:-/tmp}/whereami.XXXXXX")" || exit 2
trap 'rm -rf "$TMP"' EXIT
git ls-tree -r --name-only "$BASE" | sort > "$TMP/main.txt" || exit 2
git ls-tree -r --name-only HEAD | sort > "$TMP/here.txt" || exit 2

ONLY_MAIN="$(comm -23 "$TMP/main.txt" "$TMP/here.txt" | wc -l | tr -d ' ')" || exit 2
ONLY_HERE="$(comm -13 "$TMP/main.txt" "$TMP/here.txt" | wc -l | tr -d ' ')" || exit 2

echo "файлів лише в main: $ONLY_MAIN"
echo "файлів лише тут:    $ONLY_HERE"

DIRTY="$(git status --porcelain | wc -l | tr -d ' ')" || exit 2
echo "незакомічених змін: $DIRTY"

LOCAL_BRANCHES="$(git for-each-ref --format='%(refname)' refs/heads | wc -l | tr -d ' ')" || exit 2
WORKTREES="$(git worktree list --porcelain | grep -c '^worktree ')" || exit 2
REMOTE_BRANCHES="$(git for-each-ref --format='%(symref)' refs/remotes/origin | awk '!NF {n++} END {print n+0}')" || exit 2
echo "гілок: $LOCAL_BRANCHES локальних, $WORKTREES дерев, $REMOTE_BRANCHES в origin"

if [ "$ONLY_MAIN" = "0" ] && [ "$ONLY_HERE" = "0" ]; then
    exit 0
fi
exit 1
