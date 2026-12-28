"""Public Ukrainian audiobook directory metadata only. Never fetch media."""

import concurrent.futures
import html
import json
import re
import sys
import time
import urllib.parse
import urllib.robotparser
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "recommend"))
import public_catalog_http as http
from validate import HOSTS as hosts
from validate import accepted

root = Path.cwd()
http.ALLOWED_HOSTS = frozenset(hosts.values())


def directory(src, n):
    return (
        "https://"
        + hosts[src]
        + dict(
            audiobookmp3="/uk" + (f"?page={n}" if n > 1 else ""),
            soundbooks=f"/page/{n}/" if n > 1 else "/",
            audiobookcoua="/audioknigi-na-ukrainskom-yazyke/"
            + (f"page/{n}/" if n > 1 else ""),
            sluhayua=f"/find/allcards?sort=time&order=desc&page={n}",
            chytaylo="/audiobooks" + (f"?page={n}" if n > 1 else ""),
            knigionline="/audioknyhy/",
            chitaka="/audioknigi/",
        )[src]
    )


def clean(t):
    return " ".join(html.unescape(re.sub("<[^>]+>", " ", t)).split())


def duration(text):
    m = re.search(r"\b(\d{1,3}):(\d\d):(\d\d)\b", text)
    return sum(int(a) * b for a, b in zip(m.groups(), (3600, 60, 1))) if m else 0


def one(rx, text):
    m = re.search(rx, text, re.S)
    return clean(m[1]) if m else ""


def listing(src, s):
    if src == "sluhayua":
        for card in json.loads(s)["cards"]:
            authors = card.get("bookAuthor") or []
            if not isinstance(authors, list) or not authors:
                continue
            yield (
                "/" + str(card["_id"]) + ":" + card["slug"],
                card["bookName"],
                authors[0],
                int(card.get("totalSeconds") or duration(card.get("timeLength") or "")),
            )
    elif src == "audiobookmp3":
        for block in re.findall('<article class="abook-item">(.*?)</article>', s, re.S):
            url = one(r'href="(/uk-audio-\d+-[^"]+)"', block)
            t = one(r'<h2 class="abook-title">(.*?)</h2>', block)
            parts = re.split(r"\s+[—–-]\s+", t, maxsplit=1)
            if len(parts) == 2:
                yield (
                    url,
                    parts[1],
                    parts[0],
                    duration(block.partition("fa-clock-o")[2]),
                )
    elif src == "soundbooks":
        for b in s.split('<div class="short-item')[1:]:
            m = re.search(
                r'<a class="short-title" href="(https://sound-books.net/[^"]+\.html)">([^<]+)</a>',
                b,
            )
            if m and "/reklama/" not in m[1] and "#sluhay" in b:
                yield (
                    m[1],
                    m[2],
                    one(r'class="byline">\s*<a [^>]+>([^<]+)', b),
                    duration(b.partition("fa-clock")[2]),
                )
    elif src == "audiobookcoua":
        for url, t in re.findall(
            r'href="(https://audiobook[.]co[.]ua/[^"/]+/)" target="_self"><img[^>]*?alt="([^"]+)',
            s,
        ):
            parts = re.split(" [—–-] ", clean(t), maxsplit=1)
            if len(parts) == 2:
                yield url, parts[0], parts[1], 0
    elif src == "chitaka":
        for url, t, a in re.findall(
            r'<a href="(https://chitaka[.]com[.]ua/knigi/[^"/]+/)" class="recomend-book-title"[^>]*>([^<]+)</a>\s*<a [^>]*class="recomended-book-author"[^>]*>([^<]+)',
            s,
        ):
            yield url, t, a, 0
    elif src == "knigionline":
        for url, t, a in re.findall(
            r'itemprop="headline">\s*<a href="(https://knigi-online[.]com[.]ua/audioknyha-[^"/]+/)">Аудіокнига «([^»]+)» ([^<]+)</a>',
            s,
        ):
            yield url, t, a, 0
    elif src == "chytaylo":
        for b in re.findall('<article class="group min-w-0">(.*?)</article>', s, re.S):
            yield (
                one('href="(/books/[^"]+)"', b),
                one('class="line-clamp-2[^"]*"[^>]*>([^<]+)', b),
                one('class="mt-1 line-clamp-2[^"]*"[^>]*>([^<]+)', b),
                0,
            )


def collect(src, cap):
    out = root / (src + ".jsonl")
    seen = set()
    if out.exists():
        seen = {json.loads(l)[1] for l in out.open()}

    def fetch(url):
        return http.fetch_text(
            url,
            timeout=22,
            headers={"X-Requested-With": "XMLHttpRequest"}
            if src == "sluhayua" and "/find/" in url
            else {},
        )

    rule = urllib.robotparser.RobotFileParser()
    rule.parse(fetch("https://" + hosts[src] + "/robots.txt").splitlines())
    prior = set()
    for n in range(1, cap + 1):
        url = directory(src, n)
        if not rule.can_fetch("slukhayka-catalog", url):
            raise ValueError("robots denied " + url)
        time.sleep(max(2, rule.crawl_delay("slukhayka-catalog") or 0))
        s = fetch(url)
        keys = set()
        with out.open("a") as f:
            for path, t, a, d in listing(src, s):
                t, a = clean(t), clean(a)
                if not path:
                    continue
                addr = urllib.parse.urljoin("https://" + hosts[src], path)
                if not accepted([src, addr, "uk", d, t, a]):
                    continue
                if src in ("knigionline", "chitaka"):
                    if not rule.can_fetch("slukhayka-catalog", addr):
                        continue
                    time.sleep(max(2, rule.crawl_delay("slukhayka-catalog") or 0))
                    page = fetch(addr)
                    if (
                        'data-tracks-url="' if src == "knigionline" else "<audio"
                    ) not in page:
                        continue
                keys.add(addr)
                if addr in seen:
                    continue
                seen.add(addr)
                print(
                    json.dumps([src, addr, "uk", d, t, a], ensure_ascii=False), file=f
                )
        if n == 1 or n % 20 == 0:
            print(src, n, len(keys), len(seen), file=sys.stderr, flush=True)
        if not keys or keys == prior:
            break
        prior = keys
        if src == "sluhayua" and n >= int(json.loads(s)["pageCount"]):
            break
        if src in ("soundbooks", "audiobookcoua") and f"/page/{n + 1}/" not in s:
            break
        if src == "audiobookmp3" and f'/uk?page={n + 1}"' not in s:
            break
    print("end", src, n, len(seen), file=sys.stderr, flush=True)


def run():
    import tempfile

    global root
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            jobs = {
                pool.submit(
                    collect, src, 1 if src in ("knigionline", "chitaka") else 4
                ): src
                for src in hosts
            }
            for task in concurrent.futures.as_completed(jobs):
                try:
                    task.result()
                except Exception as e:
                    print(jobs[task], type(e).__name__, file=sys.stderr)
        rows = [
            json.loads(line)
            for file in sorted(root.glob("*.jsonl"))
            for line in file.read_text().splitlines()
        ]
        if not rows:
            raise RuntimeError("empty harvest")
        print(json.dumps(rows, ensure_ascii=False))


if __name__ == "__main__":
    run()
