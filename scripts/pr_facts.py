"""Відкриті PR як записи: один список полів, один виклик `gh` — для читачів.

Навіщо. Три модулі питали GitHub про той самий pull request трьома списками
полів: `pr-snapshot.py` (повний знімок), `factory/status.py` (стан фабрики) і
`pr_queue.py` (черга). Найновіший — `status.py`, написаний цього тижня, —
перечитував те, що `pr-snapshot.py` уже має: нове поле перевірки мусило
з'явитися у трьох місцях, а розмір сторінки (`--limit`) і правило «сторінка
повна ⇒ список обрізано» жили в одному з них.

Що тут: `fetch_prs(repo, gh, fixture)` — один `gh pr list --state open` зі
списком `FIELDS`, і `GithubUnavailable`, коли GitHub не читається (це
невідомість, а не порожній список). `pr-snapshot.py` лишається CLI над цим
читачем: рендер, `--watch`, коментарі — його; `factory/status.py` і `pr_queue.py`
беруть ті самі записи.

Межа названа: `fetch_prs` читає лише ВІДКРИТІ PR (одна сторінка `--limit`), тож
закритий PR — це відсутність, а не «такого немає»; повна сторінка названа
`truncated=True`, а не «більше немає».
"""

from __future__ import annotations

import json
import subprocess
from pathlib import Path

# `gh pr list --limit`; повна сторінка означає, що список може бути обрізаний.
PR_LIMIT = 1000

# Один список полів на всіх читачів: `headRefName` — щоб знайти PR за гілкою,
# `mergeable` — щоб стан фабрики сказав, чи PR злитий; решта — знімок.
# `createdAt` і `mergeStateStatus` — авто-злиття (#2005) вибирає найстаршого
# кандидата за часом створення й бачить `BLOCKED` без другого запиту.
FIELDS = (
    "number,title,createdAt,isDraft,baseRefName,baseRefOid,headRefName,headRefOid,url,"
    "mergeable,mergeStateStatus,statusCheckRollup,closingIssuesReferences,labels,reviewDecision"
)


class GithubUnavailable(Exception):
    """GitHub не читається зовсім — ніколи не звітувати це як порожній стан."""


def repo_slug(root=None):
    """`owner/name` із `git remote get-url origin` — або `GithubUnavailable`.

    Тут, а не в `pr-snapshot`: `--repo` приймає лише `[HOST/]OWNER/REPO`, тож
    шлях поточної теки — це відмова, а не власник і назва (перевірено:
    `gh pr list --repo .` → `expected the "[HOST/]OWNER/REPO" format`).
    """
    try:
        url = subprocess.run(["git", "remote", "get-url", "origin"], cwd=root,
                             capture_output=True, text=True, check=True).stdout.strip()
    except (OSError, subprocess.CalledProcessError) as error:
        raise GithubUnavailable(f"cannot read git remote: {error}")
    if url.startswith("git@github.com:"):
        slug = url[len("git@github.com:"):]
    elif "github.com/" in url:
        slug = url.split("github.com/", 1)[1]
    else:
        raise GithubUnavailable(f"origin is not a GitHub remote: {url}")
    slug = slug.removesuffix(".git").strip("/")
    if slug.count("/") != 1:
        raise GithubUnavailable(f"cannot derive owner/name from {url}")
    return slug


def fetch_prs(repo=None, gh="gh", fixture=None, root=None):
    """Відкриті PR: `(pulls, коментарі з фікстури, truncated)`.

    `fixture` — файл із тим самим JSON (для тестів і для офлайну); `gh` —
    підставний виклик. Обидва — параметри, а не глобальні змінні: читач
    приймає залежності, а не створює їх. Без `repo` власник і назва читаються
    з `git remote get-url origin` у `root` (типово — поточна тека).
    """
    if fixture:
        try:
            payload = json.loads(Path(fixture).read_text(encoding="utf-8"))
        except (OSError, ValueError) as error:
            raise GithubUnavailable(f"cannot read fixture: {error}")
        if isinstance(payload, dict):
            pulls = payload.get("pulls", [])
            return (
                pulls,
                payload.get("comments", {}),
                payload.get("truncated", len(pulls) >= PR_LIMIT),
            )
        return payload, {}, len(payload) >= PR_LIMIT
    if repo is None:
        repo = repo_slug(root)
    command = [
        gh, "pr", "list", "--repo", repo, "--state", "open", "--limit", str(PR_LIMIT),
        "--json", FIELDS,
    ]
    try:
        completed = subprocess.run(command, cwd=root, capture_output=True, text=True,
                                   check=True)
    except (OSError, subprocess.CalledProcessError) as error:
        raise GithubUnavailable(str(error))
    try:
        pulls = json.loads(completed.stdout or "[]")
    except ValueError as error:
        raise GithubUnavailable(f"gh returned invalid JSON: {error}")
    return pulls, {}, len(pulls) >= PR_LIMIT
