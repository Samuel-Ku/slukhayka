#!/usr/bin/env bash
# Run from Omarchy. Only the current public main commit is eligible.
set -euo pipefail

repo=Samuel-Ku/slukhayka
url="https://github.com/$repo.git"
sha=$(git ls-remote --exit-code "$url" refs/heads/main | cut -f1)
[[ "$sha" =~ ^[0-9a-f]{40}$ ]]
ssh_options=(-o BatchMode=yes -o ConnectTimeout=5 -o ConnectionAttempts=1)

if ssh "${ssh_options[@]}" dragonborn true; then
  status=0
  ssh "${ssh_options[@]}" dragonborn bash -s -- "$sha" <<'REMOTE' || status=$?
set -eu
sha=$1
sdk="$HOME/swarm/android-sdk"
jdk="$HOME/swarm/jdk-21"
slot="$HOME/swarm/slukhayka/.worktrees/.build-slot"
scratch="$HOME/swarm/room-ci"
options=(nice -n 19 taskset -c 0-3)
gradle_options=(-Dorg.gradle.jvmargs=-Xmx4g -Dorg.gradle.workers.max=2 -Dorg.gradle.parallel=false)

if ! [ -f "$slot" ] || ! [ -x "$jdk/bin/java" ] ||
   ! [ -d "$sdk/platforms/android-36.1" ] ||
   ! [ -d "$sdk/build-tools/36.0.0" ]; then
  echo "dragonborn is missing its build slot, JDK 21 or Android SDK" >&2
  exit 75
fi
exec 9>>"$slot"
flock -n -E 75 9 || exit "$?"
mkdir -p "$scratch"/{checkout,gradle,tmp,home,android-user} || exit 75
export GRADLE_USER_HOME="$scratch/gradle"
export TMPDIR="$scratch/tmp"
export ANDROID_HOME="$sdk"
export ANDROID_USER_HOME="$scratch/android-user"
export JAVA_HOME="$jdk"
export PATH="$JAVA_HOME/bin:$PATH"
export HOME="$scratch/home"
export JAVA_TOOL_OPTIONS="-Duser.home=$HOME -Djava.io.tmpdir=$TMPDIR -Drobolectric.dependency.repo.url=https://repo.maven.apache.org/maven2"
cd "$scratch/checkout"
git init -q
if [ -n "$(git status --porcelain)" ]; then
  echo "dragonborn checkout has local changes" >&2
  exit 75
fi
git fetch --depth=1 https://github.com/Samuel-Ku/slukhayka.git refs/heads/main
if [ "$(git rev-parse FETCH_HEAD)" != "$sha" ]; then
  echo "main moved during dispatch. Run again to select the new commit." >&2
  exit 1
fi
git checkout -q --detach FETCH_HEAD
room_ci_started=$(mktemp "$TMPDIR/gradle-started.XXXXXX") || exit 75
trap 'rm -f -- "$room_ci_started"' EXIT
guard_status=0
"${options[@]}" python3 scripts/build-slot-guard.py --floor-mb 3500 -- \
  bash -ec '
    printf "started\n" > "$1"
    echo "Running Room native SDK 36 on dragonborn at $2"
    shift 2
    exec "$@"
  ' \
  _ "$room_ci_started" "$sha" ./gradlew "${gradle_options[@]}" \
  :app:validateTestPartitions :app:testRoomNativeSdk36 \
  :app:testDebugUnitTest --rerun --no-daemon --stacktrace || guard_status=$?
# The guard uses 3 for a preflight refusal, and Gradle may also exit 3.
# Once Gradle is launched, report its failure without dispatching a second run.
if [ "$guard_status" -eq 3 ] && [ ! -s "$room_ci_started" ]; then
  exit 75
fi
[ "$guard_status" -eq 0 ] || exit 1
REMOTE

  case "$status" in
    0) exit 0 ;;
    75) echo "dragonborn busy or unable to start the build" ;;
    *) exit "$status" ;;
  esac
else
  echo "dragonborn unavailable"
fi

echo "Dispatching Room native SDK 36 to GitHub at $sha"
gh workflow run room-ci-fallback.yml --repo "$repo" --ref main -f sha="$sha"
