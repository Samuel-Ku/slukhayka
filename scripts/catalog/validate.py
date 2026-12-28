"""Recheck untrusted collector rows on the signing machine."""

import re
import sys
import unicodedata
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "recommend"))
from merge_key import merge_key

HOSTS = dict(
    soundbooks="sound-books.net",
    audiobookmp3="audiobook-mp3.com",
    audiobookcoua="audiobook.co.ua",
    sluhayua="sluhay.com.ua",
    chytaylo="chytaylo.com.ua",
    knigionline="knigi-online.com.ua",
    chitaka="chitaka.com.ua",
)
PATHS = dict(
    soundbooks=r"/[\w-]+/\d+-[\w-]+\.html",
    audiobookmp3=r"/uk-audio-\d+-[\w-]+",
    audiobookcoua=r"/[\w-]+/",
    sluhayua=r"/\d+:[\w-]+",
    chytaylo=r"/books/[\w-]+",
    knigionline=r"/audioknyha-[\w-]+/",
    chitaka=r"/knigi/[\w-]+/",
)
EXCLUDE = re.compile(
    r"\b(уривок|уривки|фрагменти?|трейлер|анонс|демоверсія|російською|российский)\b", re.I
)


def accepted(row):
    if not isinstance(row, list) or len(row) != 6:
        return False
    src, url, lang, seconds, title, author = row
    if not all(isinstance(s, str) for s in (src, url, title, author)):
        return False
    if (
        src not in HOSTS
        or lang != "uk"
        or type(seconds) is not int
        or not 0 <= seconds <= 3600000
    ):
        return False
    if len(url) > 512 or not re.fullmatch(
        re.escape("https://" + HOSTS[src]) + PATHS[src], url
    ):
        return False
    if not (
        0 < len(title.encode("utf-16-le")) <= 600
        and 0 < len(author.encode("utf-16-le")) <= 400
    ):
        return False
    if any(
        unicodedata.category(c)[0] == "C" or c in "�<>\u2028\u2029"
        for c in title + author
    ):
        return False
    return (
        not EXCLUDE.search(title)
        and not re.search("[ыъэё]", title + author, re.I)
        and not url.endswith("-ru/")
        and bool(merge_key(title, author))
    )
