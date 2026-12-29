#!/usr/bin/env bash
set -u

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
selector="$repo_root/scripts/test_partitions.py"
# Свою теку прогону створює спільний прибиральник (`scripts/tmp_budget.py`), а не
# `mktemp`: він же прибирає теку, лишену SIGKILL'ом попереднього прогону, і кладе
# маркер власника, щоб сусідній прогін не зніс живу (#1300). Прибирання в
# `cleanup` лишається як було — SIGKILL його не виконує, і саме тому прибиральник
# мусить бути на СТАРТІ прогону, а не в кінці.
budget_module="$repo_root/scripts/tmp_budget.py"

# Прибирання стоїть на САМОМУ СТАРТІ — до розбору аргументів: тека, лишена
# SIGKILL'ом, мусить зникнути й тоді, коли цей прогін відмовить (криві
# аргументи), — інакше відмова одного прогону лишала б чужу теку в tmpfs
# назавжди (#1300). `claim` нижче прибирає ще раз (дешево) і створює свою.
python3 "$budget_module" sweep --prefix slukhayka-changed-tests. ||
  printf '%s\n' "test-changed.sh: прибирання застарілих тек прогону не вдалося (причина вище)" >&2

base_ref=origin/main
changed_files=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    --base)
      [[ $# -ge 2 ]] || { printf '%s\n' "--base requires a Git ref" >&2; exit 2; }
      base_ref=$2
      shift 2
      ;;
    --changed-file)
      [[ $# -ge 2 ]] || { printf '%s\n' "--changed-file requires a path" >&2; exit 2; }
      changed_files+=("$2")
      shift 2
      ;;
    *)
      printf '%s\n' "Usage: scripts/test-changed.sh [--base <git-ref>] [--changed-file <path>]..." >&2
      exit 2
      ;;
  esac
done

scratch=$(python3 "$budget_module" claim --prefix slukhayka-changed-tests. --owner-pid $$) ||
  { printf '%s\n' "test-changed.sh: cannot create a scratch directory (the reason is above)" >&2; exit 2; }
cleanup() {
  # A cleanup that cannot remove the directory says so instead of passing in
  # silence: the boundary is that the cleanup is no stronger than `rm`, so a
  # read-only parent or a permission problem leaves the directory behind. The
  # exit code is untouched either way — on the exec path the process becomes the
  # full suite, and an EXIT trap does not overwrite the status of the script.
  rm -rf -- "$scratch" ||
    printf '%s\n' "test-changed.sh: cannot remove $scratch" >&2
}
trap cleanup EXIT HUP INT TERM

# Both fallbacks to the full suite `exec` it, and `exec` REPLACES this process:
# a replaced process runs no EXIT trap, so the trap above would never fire on
# that path and every fallback left one empty `slukhayka-changed-tests.*`
# directory in $TMPDIR behind (17 had piled up by #1280). `exec` stays because
# it hands the full suite's exit code through untouched — which means the
# cleanup has to run BEFORE it, at EVERY `exec` site. `rm -rf` is idempotent, so
# running it twice on an interrupted run is not a problem.
run_full_suite() {
  cleanup
  exec "$repo_root/scripts/test-all.sh"
}

if [[ ${#changed_files[@]} -eq 0 ]]; then
  cd "$repo_root" || exit 2
  if ! git rev-parse --verify "$base_ref^{commit}" >/dev/null 2>&1; then
    printf '%s\n' "Base ref '$base_ref' is unavailable; running the full suite." >&2
    run_full_suite
  fi
  git diff --name-only "$base_ref" -- > "$scratch/changed-files" || exit $?
  git ls-files --others --exclude-standard >> "$scratch/changed-files" || exit $?
  while IFS= read -r path; do
    [[ -n "$path" ]] && changed_files+=("$path")
  done < "$scratch/changed-files"
fi

selector_arguments=("$selector" --root "$repo_root" select)
for path in "${changed_files[@]}"; do
  selector_arguments+=(--changed-file "$path")
done
python3 "${selector_arguments[@]}" > "$scratch/selection.json" || exit $?
# Keep the entire selection out of argv. Finish all writes before starting a check.
mode=$(python3 -c '
import json, sys
from pathlib import Path
root = Path(sys.argv[1])
payload = json.load(sys.stdin)
partitions = payload["partitions"]
checks = payload.get("checks", [])
with (root / "selection").open("w") as out:
    for partition, classes in partitions.items():
        names = ",".join(classes)
        # A single Linux argument is limited to 128 KiB on 4 KiB pages.
        # Without the property Gradle runs the entire named partition.
        if len(("-Ptest.selectedClasses=" + names).encode()) >= 131072:
            names = ""
        print(partition, names, sep="\t", file=out)
for name, values in (("checks", checks), ("script-modules", payload.get("scriptModules", []))):
    with (root / name).open("w") as out:
        for value in values:
            print(value, file=out)
if payload["fullSuite"]:
    print("full", payload["reason"])
elif partitions or checks:
    print("selected")
else:
    print("docs")
' "$scratch" < "$scratch/selection.json") || exit $?
if [[ $mode == docs ]]; then
  printf '%s\n' "Documentation-only diff: no test partitions to run."
  exit 0
fi

# Production Kotlin also compiles against app/src/androidTest (the device
# accessibility suites, run only in CI). A changed public Compose signature can
# break that compile while every JVM partition stays green — #1499 paid a
# ~20-minute CI round for exactly that. Run the cheap compile BEFORE the
# partitions, through the same JDK-21/resolver path the suite uses.
androidtest_compile=no
for path in "${changed_files[@]}"; do
  case "$path" in
    app/src/main/java/*) androidtest_compile=yes ;;
  esac
done
# Share the first partition's JVM. Mixed diffs still compile before npm
# or Python, and a failed compile must stop the run there.
if [[ $mode == selected && $androidtest_compile == yes ]]; then
  printf '%s\n' "Production Kotlin changed: also compiling :app:compileDebugAndroidTestKotlin"
  if [[ -s "$scratch/checks" || ! -s "$scratch/selection" ]]; then
    printf '%s\n' :app:compileDebugAndroidTestKotlin > "$scratch/gradle-arguments" || exit $?
    SLUKHAYKA_GRADLE_ARGS_FILE="$scratch/gradle-arguments" \
      "$repo_root/scripts/test-all.sh" || exit $?
    androidtest_compile=no
  fi
fi

# A path the selector maps to a named check instead of a partition. `web` needs
# no JDK, so the full Android matrix would be the wrong answer for it (its steps
# mirror the `web` job in .github/workflows/ci.yml). `script-tests` runs the
# Python pins the selector named for a change under `scripts/` — the pins read
# the whole tree, so the changed script's own module runs beside them.
while IFS= read -r check; do
  case "$check" in
    web)
      (cd "$repo_root/web" && npm ci && npx tsc --noEmit && npx vitest run) || exit $?
      ;;
    script-tests)
      modules=()
      while IFS= read -r module; do
        [[ -n "$module" ]] && modules+=("$module")
      done < "$scratch/script-modules"
      if [[ ${#modules[@]} -eq 0 ]]; then
        printf '%s\n' "script-tests check named no module to run" >&2
        exit 2
      fi
      (cd "$repo_root" && python3 -m unittest "${modules[@]}") || exit $?
      ;;
    *)
      printf '%s\n' "Unknown verification check: $check" >&2
      exit 2
      ;;
  esac
done < "$scratch/checks" || exit $?

if [[ $mode == full\ * ]]; then
  printf '%s\n' "Changed-test selection fell back to the full suite: ${mode#full }"
  run_full_suite
fi

while IFS="$(printf '\t')" read -r partition classes; do
  case "$partition" in
    pure-jvm) task=:app:testPureJvm ;;
    room-native-sdk35) task=:app:testRoomNativeSdk35 ;;
    room-native-sdk36) task=:app:testRoomNativeSdk36 ;;
    room-native-default) task=:app:testRoomNativeDefault ;;
    room-robolectric-only) task=:app:testRoomRobolectricOnly ;;
    compose-roborazzi) task=:app:testComposeRoborazzi ;;
    *) printf '%s\n' "Unknown test partition: $partition" >&2; exit 2 ;;
  esac
  # The selector already called validate() on the entire test tree.
  {
    if [[ $androidtest_compile == yes ]]; then
      printf '%s\n' :app:compileDebugAndroidTestKotlin
      androidtest_compile=no
    fi
    printf '%s\n' "$task"
  } > "$scratch/gradle-arguments" || exit $?
  if [[ -n $classes ]]; then
    printf '%s\n' "-Ptest.selectedClasses=$classes" >> "$scratch/gradle-arguments" || exit $?
  fi
  SLUKHAYKA_GRADLE_ARGS_FILE="$scratch/gradle-arguments" "$repo_root/scripts/test-all.sh" || exit $?
done < "$scratch/selection"
