#!/usr/bin/env bash
# Run from Omarchy. Only the current public main commit is eligible.
set -euo pipefail

repo=Samuel-Ku/slukhayka
url="https://github.com/$repo.git"
sha=$(git ls-remote --exit-code "$url" refs/heads/main | cut -f1)
[[ "$sha" =~ ^[0-9a-f]{40}$ ]]
ssh_options=(-o BatchMode=yes -o ConnectTimeout=5 -o ConnectionAttempts=1)

for worker in dragonborn openclaw-home; do
  case "$worker" in
    dragonborn) target=dragonborn ;;
    openclaw-home) target=semen@openclaw-home ;;
  esac

  if ! ssh "${ssh_options[@]}" "$target" true; then
    echo "$worker unavailable"
    continue
  fi

  status=0
  ssh "${ssh_options[@]}" "$target" bash -s -- "$worker" "$sha" <<'REMOTE' || status=$?
set -eu
worker=$1
sha=$2
sdk="$HOME/swarm/android-sdk"
jdk="$HOME/swarm/jdk-21"
slot="$HOME/swarm/slukhayka/.worktrees/.build-slot"
scratch="$HOME/swarm/room-ci"
options=()
gradle_options=()
if [ "$worker" = openclaw-home ]; then
  mountpoint -q /data || exit 75
  scratch=/data/slukh-room-ci
else
  options=(nice -n 19 taskset -c 0-3)
  gradle_options=(-Dorg.gradle.jvmargs=-Xmx4g -Dorg.gradle.workers.max=2 -Dorg.gradle.parallel=false)
fi

if ! [ -f "$slot" ] || ! [ -x "$jdk/bin/java" ] ||
   ! [ -d "$sdk/platforms/android-36.1" ] ||
   ! [ -d "$sdk/build-tools/36.0.0" ]; then
  echo "$worker is missing its build slot, JDK 21 or Android SDK" >&2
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
git fetch --depth=1 https://github.com/Samuel-Ku/slukhayka.git refs/heads/main
if [ "$(git rev-parse FETCH_HEAD)" != "$sha" ]; then
  echo "main moved during dispatch. Run again to select the new commit." >&2
  exit 1
fi
git checkout -q --detach FETCH_HEAD
echo "Running Room native SDK 36 on $worker at $sha"
# A test failure or connection loss must remain visible to the caller.
if ! "${options[@]}" python3 scripts/build-slot-guard.py --floor-mb 3500 -- \
    ./gradlew "${gradle_options[@]}" :app:validateTestPartitions :app:testRoomNativeSdk36 \
    :app:testDebugUnitTest --rerun --no-daemon --stacktrace; then
  exit 1
fi
REMOTE

  case "$status" in
    0) exit 0 ;;
    75) echo "$worker busy or unconfigured" ;;
    *) exit "$status" ;;
  esac
done

echo "Dispatching Room native SDK 36 to GitHub at $sha"
gh workflow run room-ci-fallback.yml --repo "$repo" --ref main -f sha="$sha"
