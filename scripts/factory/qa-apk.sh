#!/usr/bin/env bash
# QA-APK з довільної ревізії — одна команда замість п'яти пасток.
#
# Для чого. Ручний гейт ставить найновішу збірку з `main`, а `main` має
# `versionCode` нижчий за release-лінію: `install -r` відмовляє
# `INSTALL_FAILED_VERSION_DOWNGRADE`, і `-d` не рятує не-debuggable пакет. Тому
# збірка штампується: `versionCode` над найвищим `origin/release*`, а
# `versionName` — `<версія main>+main.<sha>`. Це штамп QA, не версія релізу;
# звіт ручного гейта називає обидві (`docs/agents/manual-qa.md`).
#
# Пастки, які ця команда обходить (виміряно 2026-12-05, увесь шлях — 1,5 год):
#   - `/tmp` — tmpfs на 7,8 Г: `mktemp` пише там 0 байтів без помилки;
#   - домашній розділ хаба під квотою: `Disk quota exceeded` у
#     `compressReleaseAssets`, хоч `df` показує 97 Г;
#   - чужий Gradle-демон зі своїм `TMPDIR` (`~/.cache/giant/tmp`): тому
#     `--no-daemon` і власний `TMPDIR` у `/var/tmp`;
#   - Chaquopy-venv створює файл `𝜋thon`, і JVM без UTF-8 локалі не може
#     його хешувати: тому `LC_ALL=C.utf8`;
#   - tdlb (40 МБ) і E5-модель (118 МБ + 17 МБ tokenizer) — завдання
#     `downloadTdlib` і `downloadE5Model` беруть їх самі;
#   - `google-services.json` (gitignored) потрібен `uploadCrashlyticsMappingFileRelease`.
#
# Виклик:
#   scripts/factory/qa-apk.sh [--rev REV] [--out DIR] [--from DIR]
#                             [--no-fetch] [--no-build] [--keep]
#
# Межі. Скрипт не ставить APK на телефон (це `manual-qa.py install`), не чіпає
# `main` і не пушить нічого. Копія дерева живе в `/var/tmp/qa/<sha>`; `--keep`
# лишає її після друку, інакше вона лишається теж (наступний прогін її
# перевикористає) — прибирає її `git worktree remove` руками.

set -euo pipefail

REV="origin/main"
OUT=""
FROM=""
FETCH=1
BUILD=1

while [ $# -gt 0 ]; do
  case "$1" in
    --rev) REV="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --from) FROM="$2"; shift 2 ;;
    --no-fetch) FETCH=0; shift ;;
    --no-build) BUILD=0; shift ;;
    --keep) shift ;;
    -h|--help) sed -n '2,40p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "невідомий аргумент: $1" >&2; exit 2 ;;
  esac
done

root=$(git rev-parse --show-toplevel)
if [ "$FETCH" = 1 ]; then
  git -C "$root" fetch -q origin --prune
fi
sha=$(git -C "$root" rev-parse --short "$REV")
full=$(git -C "$root" rev-parse "$REV")

if [ -z "$OUT" ]; then
  OUT="/var/tmp/qa/$sha"
fi
if [ -z "$FROM" ]; then
  FROM="$root"
fi

checkout="$OUT"
if [ -e "$checkout/.git" ]; then
  if [ ! -f "$checkout/.git" ] ||
     [ "$(git -C "$checkout" rev-parse --absolute-git-dir)" = "$(git -C "$root" rev-parse --absolute-git-dir)" ] ||
     [ "$(git -C "$checkout" rev-parse --path-format=absolute --git-common-dir)" != "$(git -C "$root" rev-parse --path-format=absolute --git-common-dir)" ] ||
     git -C "$checkout" symbolic-ref -q HEAD >/dev/null; then
    echo "потрібна окрема від’єднана копія QA: $checkout" >&2
    exit 1
  fi
  changes=$(git -C "$checkout" status --porcelain --untracked-files=normal)
  if [ -n "$changes" ]; then
    echo "копія QA має зміни або попередній штамп, вкажи чисту --out: $checkout" >&2
    exit 1
  fi
  echo "використовую копію: $checkout" >&2
  git -C "$checkout" checkout -q --detach "$full"
else
  mkdir -p "$(dirname "$checkout")"
  git -C "$root" worktree add --detach "$checkout" "$full" >&2
fi
release_floor=$(git -C "$root" for-each-ref --format='%(refname:short)' \
  'refs/remotes/origin/release*' | while read -r ref; do
    git -C "$root" show "$ref:app/build.gradle.kts" 2>/dev/null \
      | sed -n 's/^ *versionCode = \([0-9]\+\).*/\1/p' | head -1
  done | sort -n | tail -1)
: "${release_floor:=0}"

# Штамп — у `qa_version.py`, а не в here-doc: той самий формат читає
# `manual-qa.py` з телефона, і жоден із двох не тримає регексу іншого.
here=$(cd "$(dirname "$0")" && pwd)
stamp_dir=$(mktemp -d)
trap 'rm -rf "$stamp_dir"' EXIT
mkdir "$stamp_dir/app"
source_file="$checkout/app/build.gradle.kts"
stamped="$stamp_dir/app/build.gradle.kts"
cp "$source_file" "$stamped"
stamp=$(python3 "$here/qa_version.py" stamp \
  --checkout "$stamp_dir" --sha "$sha" --floor "$release_floor")
stamp_code=${stamp%% *}
stamp_name=${stamp#* }

echo "копія: $checkout" >&2
echo "штамп: $stamp_name ($stamp_code, release-лінія $release_floor)" >&2

if [ "$BUILD" = 1 ]; then
  mkdir -p "$checkout/tmp"

  # gitignored файли, без яких release не збирається: ключ, шляхи SDK і Firebase.
  for name in keystore.properties my-upload-key.jks local.properties app/google-services.json; do
    if [ -f "$FROM/$name" ]; then
      mkdir -p "$(dirname "$checkout/$name")"
      cp -f "$FROM/$name" "$checkout/$name"
    fi
  done

  cp "$source_file" "$stamp_dir/original"
  restore_stamp() {
    if cmp -s "$source_file" "$stamped"; then
      cp "$stamp_dir/original" "$source_file"
    fi
    rm -rf "$stamp_dir"
  }
  trap restore_stamp EXIT
  cp "$stamped" "$source_file"
  (
    cd "$checkout"
    TMPDIR="$checkout/tmp" LC_ALL=C.utf8 LANG=C.utf8 \
      ./gradlew downloadE5Model --console=plain >&2
    TMPDIR="$checkout/tmp" LC_ALL=C.utf8 LANG=C.utf8 \
      ./gradlew :app:assembleRelease --console=plain --no-daemon --no-build-cache \
      -Dorg.gradle.jvmargs="-Xmx4g -Djava.io.tmpdir=$checkout/tmp" >&2
  )
fi

apk=""
for candidate in "$checkout/app/build/outputs/apk/release/"*.apk; do
  [ -f "$candidate" ] || continue
  case "$candidate" in *-androidTest.apk) continue ;; esac
  if python3 "$here/qa_version.py" verify-apk --path "$candidate" --code "$stamp_code" --name "$stamp_name"; then
    apk="$candidate"
    break
  fi
done
if [ -z "$apk" ]; then
  echo "немає APK із потрібним пакетом і штампом: $stamp_name" >&2
  exit 1
fi

if command -v sha256sum >/dev/null 2>&1; then
  digest=$(sha256sum "$apk" | awk '{print $1}')
else
  digest=$(shasum -a 256 "$apk" | awk '{print $1}')
fi

printf 'APK: %s\n' "$apk"
printf 'versionName: %s\n' "$stamp_name"
printf 'versionCode: %s\n' "$stamp_code"
printf 'sha256: %s\n' "$digest"
