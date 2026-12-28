#!/usr/bin/env bash
set -euo pipefail

# A cold cache used to leave every test worker fetching its own
# missing SDK metadata. A Maven 429 then failed class setup in
# otherwise unrelated tests (#2131). Fetch once per SDK and runner.
local_repo="$HOME/.m2/repository/org/robolectric/android-all-instrumented"
offline_dir="$RUNNER_TEMP/robolectric-jars"
maven="https://repo.maven.apache.org/maven2/org/robolectric/android-all-instrumented"
mkdir -p "$offline_dir"
while read -r version; do
  [[ -z "$version" || "$version" == \#* ]] && continue
  jar="android-all-instrumented-$version.jar"
  destination="$local_repo/$version"
  if [[ ! -s "$destination/$jar" ]]; then
    mkdir -p "$destination"
    url="$maven/$version/$jar"
    curl -fsSL --retry 5 --connect-timeout 10 --max-time 120 "$url" -o "$destination/$jar.part"
    checksum=$(curl -fsSL --retry 5 --connect-timeout 10 --max-time 30 "$url.sha512")
    printf '%s  %s\n' "$checksum" "$destination/$jar.part" | sha512sum -c
    mv "$destination/$jar.part" "$destination/$jar"
  fi
  ln -s "$destination/$jar" "$offline_dir/$jar"
done < .github/robolectric-sdks.txt
echo "JAVA_TOOL_OPTIONS=-Drobolectric.offline=true -Drobolectric.dependency.dir=$offline_dir" >> "$GITHUB_ENV"
