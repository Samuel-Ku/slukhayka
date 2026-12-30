#!/usr/bin/env bash
# #829 — запуск спайку входу в Telegram на підʼєднаному пристрої.
# Без аргументів — запит коду. З --login — приховане введення коду й 2FA.
# Параметри тесту передаємо через середовище Gradle, без секретів в argv.
set -euo pipefail
if (( $# > 1 )) || [[ $# == 1 && $1 != --login ]]; then
  echo "Використання: $0 [--login]" >&2
  exit 2
fi
cd "$(dirname "$0")/.."
python3 - "${1:-}" 3<&0 <<'PY'
import getpass
import json
import os
from pathlib import Path
import subprocess
import sys

creds = Path.home() / ".config/slukhayka/telegram-app.json"
if not creds.is_file():
    sys.exit(f"немає {creds}")
data = json.loads(creds.read_text())
prefix = "ORG_GRADLE_PROJECT_android.testInstrumentationRunnerArguments."
env = os.environ.copy()
for key in ("api_id", "api_hash", "phone"):
    if not data.get(key):
        sys.exit(f"у {creds} немає поля {key}")
    env[prefix + key] = str(data[key])
for key in ("code", "password"):
    env.pop(prefix + key, None)
if sys.argv[1] == "--login":
    sys.stdin = os.fdopen(3)
    for key, prompt in (("code", "Код Telegram: "), ("password", "Пароль 2FA (або Enter): ")):
        value = getpass.getpass(prompt) if sys.stdin.isatty() else input()
        if value:
            env[prefix + key] = value

# Some /bin/sh implementations discard dotted Gradle environment keys.
command = ["bash", "./gradlew", ":app:connectedDebugAndroidTest",
           "-Pandroid.testInstrumentationRunnerArguments.class=com.slukhayka.audiobooks.telegram.TelegramLoginSpikeTest",
           "--max-workers=1", "--console=plain"]
with subprocess.Popen(command, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                      text=True, errors="replace") as gradle:
    for line in gradle.stdout:
        if any(marker in line for marker in ("SPIKE tdlib", "FAILED", "BUILD", "Tests on")):
            for name, value in env.items():
                if name.startswith(prefix) and value:
                    line = line.replace(value, "***")
            print(line, end="", flush=True)
sys.exit(gradle.returncode)
PY
