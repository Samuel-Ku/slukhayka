#!/usr/bin/env python3
"""Кожне поле, що вирішує вердикт, мусить мати мутацію-свідка (#1260).

Клас, який тут ловиться, — «поле, яке ніщо не тримає»: вердикт `mutate.sh`
(tests/failures/errors/skipped/artifactSha256) читається з артефакту і їде в
запис, і жоден тест не помічає, коли поле стає нулем. Знайдено двічі за одне
коло і обидва рази — незалежним оглядом, не автором:

 - Python-половина: мутація `"errors": "0"` у runner'і давала 20/20 зелених,
   хоч поле відрізняє `killed` від `no-verdict` — свідок, що падає error'ом, із
   справжнім runner'ом дає killed, а з мутантом no-verdict (PR #1257);
 - JVM-половина: `MUTATE_TEST_ERRORS` у підставному `gradlew` був завжди 0, тож
   шлях «errors у артефакті вирішує вердикт» не пінився ніде (той самий PR).

Авторське судження тут не працює — воно й не спрацювало двічі. Тому механізм
сам будує мутанта на КОЖНЕ поле, жене набір-свідок і вимагає, щоб той
почервонів: зелений набір під мутантом означає, що поле нічого не тримає.

Як будується мутант. Поле не має одного місця в коді — воно їде ланцюгом:
продюсер пише його в артефакт, `mutate.sh` читає його звідти, передає в запис,
а запис і правило вердикту його читають. Кожне місце, де значення поля
з'являється, механізм знаходить САМ (не з авторського списку) і на кожне будує
окремого мутанта, який робить рівно одне: поле несе свій нуль. Решта полів і
решта коду не змінюються — тож почервоніння може прийти лише від цього поля.

Види місць (кожен зі своїм правилом — що саме замінюється на нуль поля):

  артефакт-атрибут   Python: ключ поля в словнику атрибутів `ET.Element(
                     "testsuite", …)` — продюсер пише поле в JUnit XML.
                     Нуль — рядок `"0"`: атрибут XML завжди рядок.
  поле-запису        Python: ключ поля в словнику, який оголошує сам запис
                     (він несе `"schema"`). Нуль — `0` для лічильників і `None`
                     для хеша: рівно те, що поле несе, коли його немає.
  поле-відповіді     Python: той самий ключ у будь-якій іншій відповіді
                     (`status` віддає artifactSha256 у своєму JSON). Нуль —
                     `None`.
  читання-поля       Python: `щось.get("<поле>")` — читання поля зі запису.
                     Нуль — `None`.
  читання-артефакту  shell: `root.get("<поле>", "0")` у сніпеті, який витягує
                     лічильники з XML. Нуль — `"0"`.
  передача-в-запис   shell: токен-аргумент `"<поле>=$змінна"` у виклику
                     рекордера. Нуль — `"<поле>=<нуль>"`.
  правило-вердикту   shell: посилання на змінну поля всередині `[[ … ]]` —
                     там поле й вирішує. Нуль — те, чим став би рядок, якби
                     змінна несла нуль.

Чому саме ці поля. `tests`, `failures`, `errors`, `skipped` — чотири
лічильники, з яких `mutate.sh` складає вердикт: немає `tests` — немає вердикту;
`failures`/`errors` більше нуля — вбита; усі `skipped` — «нічого не виконалося»,
теж немає вердикту. `artifactSha256` — не лічильник, а доказ, і він вирішує
інший вердикт: `status` називає XML на диску артефактом мутації лише тоді, коли
хеш збігається із записаним. П'ять полів — це перелік тікета #1260, і кожне з
них справді міняє вердикт.

Межі, названі прямо (кожну доведено тестом або виміром, а не обіцянкою):

 - продюсер JVM-половини — Gradle, і його в дереві немає. JVM-шлях усе одно
   піниться мутантом на читанні артефакту: якщо жоден тест не проведе через
   підставний `gradlew` артефакт із `errors>0`, цей мутант виживає — рівно та
   діра, яку знайшов незалежний огляд #1257. Продюсер Python-половини в дереві
   є (`mutation_python_runner.py`), і його місце мутується як «атрибут артефакту»;
 - змінна, що обчислює хеш (`artifact_sha=$(sha256_of …)`), місцем не є: ім'я
   змінної не дорівнює імені поля, і в'язати їх здогадом про
   camelCase→snake_case механізм відмовляється. Хеш піниться на передачі в
   запис, у полі запису, на читанні поля й на порівнянні;
 - проза місцем не є: ні `detail="… errors=$errors)"`, ні коментар праворуч від
   правила. Поле там нічого не вирішує, і мутант на такій згадці був би
   еквівалентний — тобто виживав би завжди й давав би відмову за причини, якої
   немає. Тому shell сканується з заміненими пробілами коментарями (зсуви
   лишаються), а `detail` не потрапляє під жодне правило місць;
 - «набір виконав 0 тестів» окремою перевіркою не стоїть: цілі мутанта й
   базового прогону ті самі, а модулі-свідки мутація не чіпає, тож зелений
   базовий прогін доводить, що ті самі цілі виконують ті самі тести. Це названо
   в `verdict_of_run`, а не намальовано перевіркою, яку неможливо змусити
   впасти;
 - `validate` не ловить клас, який інакше пройшов би: інструмент, зламаний до
   прогону, червоний і на базовому прогоні. Він робить «убито» неможливим для
   мутанта, який не запускається, і називає причину ДО прогонів — саме це й
   пінить тест (`bash -n` у повідомленні, код 2), а не вигадана мутація;
 - `skipped` вирішує вердикт, але в запис не їде взагалі: його немає ні в
   `build_record`, ні у виклику рекордера, тож місця «поле запису» в нього
   немає — є читання з артефакту, правило вердикту й атрибут артефакту. Це факт
   про інструмент, а не тиха діра механізму: читач запису не відрізнить «усі
   тести пропущені» від «артефакту немає» за жодним полем, лише за `detail`;
 - поле без жодного місця «правило вердикту» — невідомість (код 2), а не зелене
   світло. Досить перенести рішення на іншу змінну (`[[ $failures -gt 0 ||
   $errors -gt 0 ]]` → без `errors`), і кожен мутант на решті місць виживе:
   поле їде в запис, а вердикт від нього вже не залежить. Цю дірку знайшов
   огляд #1263 — «обіцяли шість видів місць, а вимагали лише непорожній
   перелік»;

Вимикача немає навмисно: жодного `--skip`, жодної змінної, яка дозволяє.
`--field` і `--jobs` — звуження, не вимикачі: перше зменшує перелік полів (ним
користуються фікстури), друге лише вкорочує чергу. Маркер глибини
(`SLUKHAYKA_VERDICT_FIELD_DEPTH`) ставить сам механізм і може лише ВІДМОВИТИ:
свідок, який жене механізм, не може бути свідком самого себе. Таймаут теж можна
вкоротити змінною — це теж може лише додати відмов.

Хто це тримає. Механізм біжить у наявній джобі `script-tests`
(`python3 -m scripts.parallel_unittest discover -s scripts/tests -p "test_*.py"`): його жене
`scripts/tests/test_verdict_field_mutants.py`. Свідок фікстури задає оточення
підставного інструмента САМ (свіжим словником, як `scripts/tests/test_mutate.py`),
а не бере успадковане: у CI-раннера в оточенні може бути будь-що — експортована
функція затіняє `dirname`, `repo_root` стає `/`, і `python3` виходить із кодом 2
при незмінному файлі. Саме так цей модуль і почервонів у CI (шість падінь,
`CalledProcessError: … exit status 2`), і саме тому той факт пінить
`EnvironmentTest`. Той самий файл пінить КОЖНУ
перевірку механізму — з копії механізму знімається одна перевірка за раз, і
названий тест мусить почервоніти: вимога червоного набору, червоний базовий
прогін, таймаут, поле без місця, інструмент без свідка, неповна проводка,
синтаксис мутанта, нерозібраний файл, маркер глибини, копія дерева, покриття
всіх полів, кожна ланка пошуку місць, кожен вид місця й те, що мета-тест набору
свідком не буває.

Історичний доказ — на справжній дірі, не на моделі. Стан до #1257 (коміт
06fb1d40) не мав жодного тесту, який провів би через підставний `gradlew`
артефакт із `errors>0`:

  mkdir -p /tmp/hist1260/scripts/tests /tmp/hist1260/app
  for f in scripts/mutate.sh scripts/mutation_trace.py scripts/test_partitions.py \
           scripts/test-all.sh scripts/tests/test_mutate.py .gitignore app/.gitignore; do
    git show 06fb1d40:$f > /tmp/hist1260/$f
  done
  chmod +x /tmp/hist1260/scripts/*.sh
  cp scripts/verdict_field_mutants.py /tmp/hist1260/scripts/
  python3 scripts/verdict_field_mutants.py --root /tmp/hist1260 --field errors

На старому стані це код 1: чотири місця `errors` (читання з артефакту, правило
вердикту, передача в запис, поле запису) живі — «поле errors тут не пінить
жоден тест». На виправленому дереві той самий виклик зелений: `errors` має п'ять
місць, усі вбиті. Те саме повторює фікстура
`scripts/tests/fixtures/verdict_field/{unpinned,pinned}`: у неї байт-у-байт той
самий інструмент, різниця лише в наборі-свідку.

Ціна й тимчасові дерева (#1271). Копіюється лише `scripts/`, решта top-level
записів — симлінки: виміряно 1.4 MiB на дерево проти 76.2 MiB у повної копії
дерева (0.01 с проти 0.32 с) — на дереві `d6c35cdf`, і число росте разом із
деревом: піниться ВІДНОШЕННЯ, а не число.
На гейт дерева будуються 38 разів, тож разом це 38 × 1.4 MiB = 53.2 MiB проти
38 × 76.2 MiB = 2.8 GiB, якби копіювалося все. Дерево звільняється одразу після
свого прогону, тож пік — це `--jobs` дерев, а не всі 38: виміряно 46.9 MiB піку,
поки всі 38 жили до кінця прогону, і 5.3 MiB після правки (той самий гейт, той
самий метод). Місце перевіряється ДО першої копії (`tmp_budget.prepare`): він
міряє копію, додає запас на воркери й підлогу на scratch свідків і відмовляє
кодом 2 із числами («треба X, вільно Y») замість того, щоб заповнити ФС —
заповнена ФС валить не цей прогін, а кожен запуск процесу в середовищі. Маленький
tmpfs у RAM — окрема відмова, застарілі дерева попередніх падінь прибираються на
старті, а явне перенесення (`SLUKHAYKA_MUTANTS_TMPDIR`) голосне.

Зрізання того самого гейта (#1313). Прогін МУТАНТА спиняється на першій
червоній цілі (`MUTANT_FLAGS`), а базовий прогін лишається повним. Це не
послаблення: для доказу досить коду 1 й однієї названої червоної цілі,
тож прапорець не може ні створити червоне, ні зняти його — він може лише
ВКОРОТИТИ прогін. Базовий прогін прапорця не бере навмисно: його справа —
довести, що зелені ВСІ цілі, і вкоротити його означало б доводити менше, ніж
він обіцяє. Єдине, чим прапорець видимий, — скільком свідкам прогін устигає
впасти; саме це пінить `test_verdict_field_mutants.FailfastTest`, і саме тому
«швидше» тут не може тихо означати «інакше». Скільки це дає — вимір, а не
обіцянка: на машині #1313 найдовша ціль `tests` вкоротилася з 4.7 до 0.7 с,
`artifactSha256` — з 7.3 до 1.1 с, `failures` — з 14.7 до 9.8 с (там перша
червона ціль стоїть десятою, і вкорочувати далі нема чого).

Друге зрізання — порядок фаз (`witness_phases`): вузькі фази ВСІХ свідків ідуть
перед повними будь-кого. Це перестановка, а не звуження — набір фаз той самий, і
якщо жодна вузька не вб'є, повні біжать усі, як і раніше; змінюється лише те,
який свідок назветься першим. Воно прибирає роботу, яка вже не могла нічого
змінити: повна фаза модуля, що не вбиває, більше не біжить перед вузькою
модуля, що вбиває.

Третє зрізання — черга на замку ключа (`warm_baselines`). Базовий прогін
робиться рівно один на ключ, але той, кому той самий ключ потрібен другим,
СТОЇТЬ і чекає, — а це час ВОРКЕРА, не робота: поки сусіди чекають, ядер не
використовує ніхто. Виміряно на цій машині: 41 с із 95 с роботи (43 %) були
очікуванням, і паралелізм падав із 4 до 2.5 при вільних ядрах. Прогрів рахує
базові прогони ПЕРШИХ фаз усіх сайтів однією хвилею — ключі в ній різні, тож
вона не чекає сама на себе, і після неї ті самі прогони лежать у кеші. Вердикт
не змінюється: ключі ті самі, кличе вона той самий `Runner.baseline`.

Межа всіх трьох зрізань — паралелізм, і вона названа. Пул лишається `--jobs` (типово
`DEFAULT_JOBS` — не більше чотирьох, не більше ядер); зрізання зменшує РОБОТУ,
а не додає потоків, тож на одному ядрі воно дає той самий виграш у секундах,
лише без ділення на ядра. Мутації незалежні за побудовою: кожна біжить у
власній копії дерева, у власній теці під спільним носієм, і спільного стану
між ними немає; `TMPDIR` той самий, що й був. Розібраний AST свідків
(`test_targets`) кешується на процес: файли, які він читає, за прогін не
змінюються — мутація живе лише в копії дерева, — а копія механізму біжить в
окремому процесі й тому бере власний, порожній кеш.

Виклик: scripts/verdict_field_mutants.py [--list] [--field <поле>]... [--jobs N] [--root <шлях>]
Коди виходу: 0 — усі місця всіх полів убиті мутантом; 1 — є живі мутанти
(поле нічого не тримає); 2 — перевірити не вдалося (невідомість).
"""

from __future__ import annotations

import argparse
import ast
import dataclasses
import functools
import os
import re
import shutil
import subprocess
import sys
import threading
import tempfile
import time
from concurrent.futures import CancelledError, ThreadPoolExecutor
from pathlib import Path

import tmp_budget

ROOT = Path(__file__).resolve().parents[1]
TESTS_DIR = Path("scripts/tests")

# Піддерево, яке копіюється в тимчасове дерево, і те, що в копію не йде. Обидві
# константи читають і копіювання, і вимір копії: розійтися їм нема чого, інакше
# бюджет міряв би не те, що пише `_roots` (#1271). Джерело в них одне —
# `tmp_budget`, де живе саме копіювання (#1270): друга редакція набору розійшлася
# б із першою, і жоден тест цього не побачив би.
COPY_ENTRY = tmp_budget.LINK_COPY_ENTRY
COPY_IGNORE = tmp_budget.LINK_COPY_IGNORE

# Префікс тимчасових дерев механізму: за ним застарілі дерева попередніх падінь
# відрізняються від чужих тек.
TEMP_PREFIX = "slukhayka-field-"

# Теки, куди механізм не дивиться: або не код репозиторію, або кеші з копіями
# того самого коду, які дали б той самий мутант удруге.
SKIP_DIRS = tmp_budget.LINK_SKIP_DIRS

# Скільки мутантів гнати одночасно. Це швидкість, а не вимикач: кожен мутант
# усе одно буде перевірений — черга лише коротшає.
DEFAULT_JOBS = min(4, os.cpu_count() or 1)

# Скільки чекати на один прогін свідка. Таймаут — це НЕ «мутанта вбито»:
# невідомість мусить коштувати відмову, як і решта невідомостей тут. Змінна
# середовища вкорочує терпець і потрібна лише тестам, які пінять сам таймаут:
# коротший таймаут може лише ПЕРЕТВОРИТИ вердикт у невідомість, тобто додати
# відмов, а не дозволів.
DEFAULT_RUN_TIMEOUT_SECONDS = 240

# Прапорці прогону МУТАНТА (#1313). Досить однієї червоної цілі, тож
# прапорець може лише ВКОРОТИТИ прогін, не створивши й не знявши червоне.
# Базовий прогін його не бере: його справа — довести, що зелені ВСІ цілі.
# Межа названа в шапці («Зрізання того самого гейта»).
MUTANT_FLAGS = ("-f",)


def run_timeout() -> int:
    name = "SLUKHAYKA_VERDICT_FIELD_TIMEOUT"
    try:
        seconds = int(os.environ.get(name, DEFAULT_RUN_TIMEOUT_SECONDS))
        if seconds > 0:
            return seconds
    except ValueError:
        pass
    raise FieldError("%s має бути додатним цілим числом" % name)


# Свідку, який сам жене механізм, глибина закриває двері: інакше прогін іде сам
# у себе. Це не вимикач: маркер може лише ВІДМОВИТИ, а не дозволити.
RECURSION_MARKER = "SLUKHAYKA_VERDICT_FIELD_DEPTH"

# Модуль, який жене цей механізм, свідком бути не може — його ім'я виводиться з
# імені самого механізму, щоб перейменування не лишило дірку.
SELF_TEST_MODULE = "test_%s.py" % Path(__file__).stem

# Проводка інструмента: mutate.sh сам називає свої частини
# (`trace_module=$repo_root/scripts/mutation_trace.py`). Список файлів читається
# звідси, а не з авторської константи: у дереві, де частини інші (історичний
# стан), механізм мусить дивитися на справжні, а не на ті, що є сьогодні.
WIRING_FILE = Path("scripts/mutate.sh")
# Лише сталі шляхи: `artifact_path=$repo_root/$artifact_relative/...` — не
# частина інструмента, а шлях артефакту поточного прогону, і змінної в ньому
# механізм не розв'язує.
WIRING_RE = re.compile(r"^(\w+)=\$repo_root/([A-Za-z0-9_][A-Za-z0-9_./-]*)\s*$", re.MULTILINE)


class FieldError(Exception):
    """Те, що механізм не розібрав. Невідомість, а не «полів немає»."""


@dataclasses.dataclass(frozen=True)
class Field:
    """Поле вердикту: як воно зветься і як виглядає його нуль.

    Поля `decides` тут немає навмисно (#1276). Воно оголошувало, ЧИМ поле
    вирішує вердикт, і не читав його ніхто: ні механізм, ні жоден тест — запис
    ніс прозу, яку не перевіряло ніщо, а `--list` і відмови друкують місця
    (`site.describe()`), а не цю прозу. Проза про те, чим поле вирішує, живе в
    шапці модуля («Чому саме ці поля»), де вона й читається; поле, яке лише
    виглядало захистом, прибрано, а не підперто сьомою перевіркою.
    """

    name: str
    python_zero: str
    shell_zero: str


FIELDS = (
    Field(
        name="tests",
        python_zero="0",
        shell_zero="0",
    ),
    Field(
        name="failures",
        python_zero="0",
        shell_zero="0",
    ),
    Field(
        name="errors",
        python_zero="0",
        shell_zero="0",
    ),
    Field(
        name="skipped",
        python_zero="0",
        shell_zero="0",
    ),
    Field(
        name="artifactSha256",
        # Хеша немає — це порожнеча, а не «нульовий хеш»: саме так поле несе
        # себе, коли артефакт не цього прогону.
        python_zero="None",
        shell_zero="",
    ),
)

FIELDS_BY_NAME = {field.name: field for field in FIELDS}

# Словник, який оголошує сам запис, упізнається за цим ключем: без нього
# «поле запису» не відрізнити від будь-якої іншої відповіді.
RECORD_MARKER = "schema"

# Словник атрибутів JUnit-артефакту впізнається за цим елементом.
ARTIFACT_ELEMENT = "testsuite"

# Вид місця, у якому поле й вирішує. Поле без жодного такого місця — не поле
# вердикту: рішення можна перенести на іншу змінну, і жоден мутант на решті
# місць не почервоніє. Тому цей вид не «один із», а вимога (див. plan).
VERDICT_RULE = "правило вердикту"


@dataclasses.dataclass(frozen=True)
class Site:
    """Місце, де значення поля з'являється: вид, межі у файлі, нуль поля."""

    field: Field
    kind: str
    path: Path
    line: int
    start: int
    end: int
    original: str
    replacement: str

    def describe(self) -> str:
        return "%s:%d — %s (%s)" % (self.path, self.line, self.field.name, self.kind)


@dataclasses.dataclass
class Verdict:
    """Що сталося з одним місцем: убито мутанта чи ні."""

    site: Site
    killed_by: list[str] = dataclasses.field(default_factory=list)
    seconds: float = 0.0
    failure: str = ""

    @property
    def killed(self) -> bool:
        return bool(self.killed_by)


@dataclasses.dataclass
class Report:
    """Результат одного прогону: вердикти по місцях і те, що спинило перевірку."""

    sites: list[Site] = dataclasses.field(default_factory=list)
    verdicts: list[Verdict] = dataclasses.field(default_factory=list)
    blocked: list[str] = dataclasses.field(default_factory=list)

    @property
    def findings(self) -> list[str]:
        return [verdict.failure for verdict in self.verdicts if verdict.failure]

    @property
    def killed(self) -> list[Verdict]:
        return [verdict for verdict in self.verdicts if verdict.killed]


# --------------------------------------------------------------------------
# Проводка інструмента
# --------------------------------------------------------------------------


def tool_files(root: Path) -> list[Path]:
    """Файли, з яких складається інструмент, — прочитані з його ж проводки.

    Один рядок `mutate.sh` називає одну частину; список виходить із коду, тож
    він не старіє. Відсутня частина — невідомість: дивитися на половину
    інструмента й казати «усе піниться» означало б брехати.
    """
    wiring = root / WIRING_FILE
    if not wiring.is_file():
        raise FieldError("немає %s — проводку інструмента нема звідки прочитати" % WIRING_FILE)
    text = wiring.read_text(encoding="utf-8")
    relatives = {WIRING_FILE}
    for match in WIRING_RE.finditer(text):
        relatives.add(Path(match.group(2)))
    files = []
    for relative in sorted(relatives):
        path = root / relative
        if not path.is_file():
            raise FieldError("%s називає %s, якого немає — інструмент розібраний не весь"
                             % (WIRING_FILE, relative))
        files.append(path)
    return files


# --------------------------------------------------------------------------
# Пошук місць
# --------------------------------------------------------------------------


def _line_offsets(text: str) -> list[int]:
    """Зсув початку кожного рядка в СИМВОЛАХ — у тих самих, у яких і `text`."""
    offsets = [0]
    for line in text.splitlines(keepends=True):
        offsets.append(offsets[-1] + len(line))
    return offsets


def _span(text: str, offsets: list[int], node: ast.AST) -> tuple[int, int]:
    """Межі вузла в символах `text`.

    `col_offset` у `ast` — це зсув у БАЙТАХ UTF-8, а `text` — рядок символів:
    без перекладу межа їде на кожному не-ASCII символі перед місцем, і мутант
    замінює не той шматок (або рве файл). Переклад іде від початку рядка:
    `line.encode()[:col].decode()`.
    """
    lines = text.splitlines()

    def position(lineno: int, byte_column: int) -> int:
        column = len(lines[lineno - 1].encode("utf-8")[:byte_column].decode("utf-8"))
        return offsets[lineno - 1] + column

    return position(node.lineno, node.col_offset), position(node.end_lineno, node.end_col_offset)


def _constant_key(node: ast.AST, field: str) -> bool:
    return isinstance(node, ast.Constant) and node.value == field


def _dict_role(node: ast.Dict, parents: dict, field: str) -> str:
    """Що це за словник: артефакт, запис чи відповідь `status`."""
    keys = [key.value for key in node.keys if isinstance(key, ast.Constant)]
    parent = parents.get(node)
    if (
        isinstance(parent, ast.Call)
        and len(parent.args) > 1
        and parent.args[1] is node
        and isinstance(parent.args[0], ast.Constant)
        and parent.args[0].value == ARTIFACT_ELEMENT
    ):
        return "атрибут артефакту"
    if RECORD_MARKER in keys:
        return "поле запису"
    return "поле відповіді"


def python_sites(relative: Path, text: str, field: Field) -> list[Site]:
    """Місця поля в Python-файлі: словниковий ключ і читання `get`.

    Порожній файл або `SyntaxError` — невідомість: якщо файл не розібрано,
    «місць немає» й «нічого не знайдено» — різні речі.
    """
    try:
        tree = ast.parse(text)
    except SyntaxError as error:
        raise FieldError("%s не розібрано (%s) — місця поля %s невідомі"
                         % (relative, error, field.name))
    offsets = _line_offsets(text)
    parents: dict = {}
    for node in ast.walk(tree):
        for child in ast.iter_child_nodes(node):
            parents[child] = node

    sites: list[Site] = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Dict):
            role = _dict_role(node, parents, field.name)
            for key, value in zip(node.keys, node.values):
                if not _constant_key(key, field.name):
                    continue
                start, end = _span(text, offsets, value)
                zero = field.python_zero
                if role == "атрибут артефакту":
                    # Атрибут JUnit XML — завжди рядок, тож нуль тут рядковий.
                    zero = '"%s"' % field.shell_zero
                sites.append(Site(field, role, relative, value.lineno, start, end,
                                  text[start:end], zero))
        elif (
            isinstance(node, ast.Call)
            and isinstance(node.func, ast.Attribute)
            and node.func.attr == "get"
            and node.args
            and _constant_key(node.args[0], field.name)
        ):
            start, end = _span(text, offsets, node)
            sites.append(Site(field, "читання поля", relative, node.lineno, start, end,
                              text[start:end], field.python_zero))
    return sites


def _blank_comments(text: str) -> str:
    """Той самий текст, але коментарі замінені пробілами — зсуви не зсуваються.

    Місце поля — це код, а не проза. Згадка в рядку `detail` або в коментарі
    праворуч від правила нічого не вирішує, і мутант на ній був би еквівалентним
    (вижив би завжди) — тобто відмовою за причини, якої немає. Пробіли, а не
    вирізання: межі решти місць лишаються тими самими, і жодне місце не
    посувається.
    """
    out: list[str] = []
    for line in text.splitlines(keepends=True):
        quote: str | None = None
        blanking = False
        previous = ""
        for char in line:
            if blanking:
                out.append("\n" if char == "\n" else " ")
                continue
            if quote:
                out.append(char)
                if char == quote:
                    quote = None
            elif char in "'\"":
                quote = char
                out.append(char)
            elif char == "#" and previous in ("", " ", "\t"):
                # Коментар починається лише на початку слова: `$#` і `#` у
                # лапках — це дані, а не коментар.
                blanking = True
                out.append("#")
            else:
                out.append(char)
            previous = char
    return "".join(out)


def _shell_variable(text: str, field: Field) -> str:
    """Ім'я змінної, у якій поле їде далі, — узяте з передачі в запис.

    Здогад про camelCase→snake_case тут не працює: `artifactSha256` у shell —
    це `artifact_sha`, і вигадувати це перетворення означало б будувати мутанта
    на імені, яке ніхто не обіцяв. Тому ім'я читається з токена
    `"<поле>=$змінна"`, а коли токена немає — з `read -r`, де mutate.sh сам
    називає змінні, у які кладе прочитані лічильники.
    """
    transport = re.search(r'"%s=(\$[A-Za-z_][A-Za-z0-9_]*)"' % re.escape(field.name), text)
    if transport:
        return transport.group(1)[1:]
    read = re.search(r"^\s*read -r ([^\n<]*?)<<<", text, re.MULTILINE)
    if read and field.name in read.group(1).split():
        return field.name
    return ""


def shell_sites(relative: Path, text: str, field: Field) -> list[Site]:
    """Місця поля в shell-інструменті: читання з XML, передача в запис, правило."""
    sites: list[Site] = []
    code = _blank_comments(text)
    variable = _shell_variable(code, field)

    pattern = re.compile(r'root\.get\(\s*"%s"\s*,\s*"0"\s*\)' % re.escape(field.name))
    for match in pattern.finditer(code):
        line = code.count("\n", 0, match.start()) + 1
        sites.append(Site(field, "читання з артефакту", relative, line,
                          match.start(), match.end(), match.group(0),
                          '"%s"' % field.shell_zero))

    transport = re.compile(r'"%s=\$[A-Za-z_][A-Za-z0-9_]*"' % re.escape(field.name))
    for match in transport.finditer(code):
        line = code.count("\n", 0, match.start()) + 1
        sites.append(Site(field, "передача в запис", relative, line,
                          match.start(), match.end(), match.group(0),
                          '"%s=%s"' % (field.name, field.shell_zero)))

    if variable:
        # Правило вердикту: посилання на змінну поля в `[[ … ]]`. Нуль — це те,
        # чим став би рядок, якби змінна несла нуль поля: `$tests` із нулем
        # усередині — це `0`, `"$tests"` — це `"0"`, а порожній хеш у
        # `[[ $artifact_sha == … ]]` — це `""` (порожній операнд у `[[` — те
        # саме, але написаний явно, щоб мутант лишався синтаксично цілим).
        name = re.escape(variable)
        bare = re.compile(r"\$(?:\{%s\}|%s(?![A-Za-z0-9_]))" % (name, name))
        quoted = re.compile('"%s"' % bare.pattern)
        for match in re.finditer(r"^.*\[\[.*$", code, re.MULTILINE):
            for reference in quoted.finditer(match.group(0)):
                start = match.start() + reference.start()
                sites.append(Site(field, VERDICT_RULE, relative,
                                  code.count("\n", 0, start) + 1, start,
                                  match.start() + reference.end(), reference.group(0),
                                  '"%s"' % field.shell_zero))
            stripped = quoted.sub(lambda ref: " " * len(ref.group()), match.group(0))
            for reference in bare.finditer(stripped):
                start = match.start() + reference.start()
                zero = field.shell_zero or '""'
                sites.append(Site(field, VERDICT_RULE, relative,
                                  code.count("\n", 0, start) + 1, start,
                                  match.start() + reference.end(), reference.group(0),
                                  zero))
    return sites


def sites_of(root: Path, files: list[Path], field: Field) -> list[Site]:
    """Усі місця одного поля в усіх файлах інструмента."""
    found: list[Site] = []
    for path in files:
        relative = path.relative_to(root)
        text = path.read_text(encoding="utf-8")
        if path.suffix == ".py":
            found.extend(python_sites(relative, text, field))
        else:
            found.extend(shell_sites(relative, text, field))
    return sorted(found, key=lambda site: (str(site.path), site.start))


# --------------------------------------------------------------------------
# Мутант і його перевірка на осмисленість
# --------------------------------------------------------------------------


def mutate(text: str, site: Site) -> str:
    """Текст, у якому поле несе свій нуль рівно в цьому місці."""
    return text[:site.start] + site.replacement + text[site.end:]


def validate(mutant: str, path: Path) -> None:
    """Мутант мусить бути синтаксично цілим.

    Зламаний мутант червонить набір із причини, якої механізм не перевіряв:
    «убито» тоді означало б «інструмент не запускається», а не «поле щось
    тримає». Тому синтаксис перевіряється до прогону, і невідомість тут —
    окремий код, а не дозвіл.
    """
    if path.suffix == ".py":
        try:
            ast.parse(mutant)
        except SyntaxError as error:
            raise FieldError("мутант %s не розібрано (%s)" % (path, error))
        return
    if shutil.which("bash") is None:
        raise FieldError("немає bash — синтаксис мутанта %s не перевірити" % path)
    result = subprocess.run(
        ["bash", "-n"], input=mutant, capture_output=True, text=True, check=False,
    )
    # Bash 5.2 can report a malformed [[ expression on stderr and still exit zero.
    if result.returncode != 0 or result.stderr.strip():
        raise FieldError("мутант %s не проходить bash -n: %s" % (path, result.stderr.strip()))


# --------------------------------------------------------------------------
# Свідки
# --------------------------------------------------------------------------


def paired_modules(root: Path, tests_dir: Path, path: Path) -> list[Path]:
    """Модулі, які називають цей файл: свідки, проти яких іде мутант.

    Пошук за іменем файлу — той самий прийом, що `SLUKHAYKA_MUTATE_SCRIPT` у
    самих тестах: якщо модуль імені не називає, він цей файл не запускає і
    свідком бути не може. Модуль самого механізму серед свідків не стоїть: він
    жене механізм, а не перевіряє інструмент.
    """
    modules = []
    for module in sorted((root / tests_dir).glob("test_*.py")):
        if module.name == SELF_TEST_MODULE:
            continue
        if path.name in module.read_text(encoding="utf-8"):
            modules.append(module)
    return modules


def _mentions(node: ast.AST, field: str) -> bool:
    """Чи називає цей код поле — в коді, а не в прозі.

    Рядок у docstring або в повідомленні («every test was skipped») полем не є:
    якщо його рахувати, «вузький» набір стане всім модулем і нічого не
    звузить. Тому збігається або рядковий літерал, рівний імені поля, або
    ідентифікатор, у якому ім'я поля стоїть як слово (MUTATE_TEST_ERRORS).
    """
    for child in ast.walk(node):
        if isinstance(child, ast.Constant) and isinstance(child.value, str):
            if child.value == field:
                return True
        elif isinstance(child, ast.Name) and field.lower() in child.id.lower():
            return True
        elif isinstance(child, ast.Attribute) and field.lower() in child.attr.lower():
            return True
        elif isinstance(child, ast.keyword) and child.arg and field.lower() in child.arg.lower():
            return True
    return False


def module_programs(tree: ast.Module) -> dict[str, str]:
    """Сталі рядки модуля: `PROGRAM = '''…'''` — програми, які клас ГАНЯЄ.

    Без них форма виклику не читається: `subprocess.run([sys.executable, "-c",
    PROGRAM, …])` називає програму ІМЕНЕМ, а не текстом, і «ганяє набір» видно
    лише з того, що в програмі написано (#1270).
    """
    programs: dict[str, str] = {}
    for node in tree.body:
        if (
            isinstance(node, ast.Assign)
            and len(node.targets) == 1
            and isinstance(node.targets[0], ast.Name)
            and isinstance(node.value, ast.Constant)
            and isinstance(node.value.value, str)
        ):
            programs[node.targets[0].id] = node.value.value
    return programs


def runs_tests_by_name(call: ast.Call, programs: dict[str, str]) -> bool:
    """Чи цей виклик передає `-c` програму, яка вантажить тести ЗА ІМЕНАМИ.

    Це та сама поведінка, що `-m unittest <ціль>`: клас, який кличе таку
    програму, ганяє набір, а не перевіряє інструмент. Ознака береться з ОБʼЄКТА
    виклику (аргумент-стала чи стала модуля), а не з підрядка в тексті класу:
    згадка в прозі — не запуск, і саме на цьому вже горів реєстр фікстур.
    """
    literals = [
        part.value for part in ast.walk(call)
        if isinstance(part, ast.Constant) and isinstance(part.value, str)
    ]
    literals += [
        programs[part.id] for part in ast.walk(call)
        if isinstance(part, ast.Name) and part.id in programs
    ]
    return any("loadTestsFromNames" in text for text in literals)


def runs_the_suite(node: ast.ClassDef, programs: dict[str, str] | None = None) -> bool:
    """Чи цей клас ганяє набір у собі (`sys.executable` + unittest).

    Такий клас — свідок НАБОРУ, а не інструмента: він сам підсовує інструментові
    копії й вимагає, щоб укладена в нього мутація почервонила названий тест.
    Порахувати його свідком поля означало б визнати вбитим будь-якого мутанта:
    він вимагає, щоб `intact`-прогін був зелений, а `intact` тут — той самий
    мутант. Мета-тест, який ловить «щось змінилося», не є свідком того, ЩО саме.

    Дві форми — одна поведінка: `-m unittest` (ім'я видно у виклику) і `-c
    <програма>`, яка вантажить тести за іменами (#1270). Друга форму зробив
    ґард оточення, коли почав брати лічильники з прогону: сам лише підрядок
    `unittest` у виклику перестав його впізнавати, і клас-мета-тест раптом став
    свідком поля — на кожне місце `mutate.sh` по десять секунд прогону.
    """
    programs = programs or {}
    for child in ast.walk(node):
        if not (isinstance(child, ast.Call) and isinstance(child.func, ast.Attribute)):
            continue
        if child.func.attr not in {"run", "Popen", "check_output", "check_call"}:
            continue
        spelled = ast.unparse(child)
        if "sys.executable" not in spelled:
            continue
        if "unittest" in spelled or runs_tests_by_name(child, programs):
            return True
    return False


@functools.lru_cache(maxsize=None)
def _parsed_targets(module: Path, field: str | None = None) -> tuple[str, ...]:
    """Розібраний перелік цілей — незмінний, тож і кешований (#1313).

    Той самий модуль розбирається на кожне місце й на кожну фазу: за повний
    виклик `test_targets` кличуть 356 разів, а розборів — 24 (чотири
    модулі-свідки на п'ять полів і повний набір кожного), решту 332 віддає кеш.
    Числа виміряні `cache_info()` після повного виклику (356 викликів, 332
    влучання, 24 промахи), а не взяті з голови.

    Вміст модуля за прогін не змінюється: мутація живе лише в копії дерева. Кеш
    не спільний між процесами, тож копія механізму у своєму процесі починає з
    порожнього, а тека-фікстура дає власний ключ (шлях входить у нього). Порядок
    і вміст ті самі, що були до кеша: розбір — чиста функція від (шлях, поле).
    """
    try:
        tree = ast.parse(module.read_text(encoding="utf-8"))
    except SyntaxError as error:
        raise FieldError("%s не розібрано (%s) — свідків поля не знайти" % (module, error))

    # Тестовий клас — той, що (через свої бази в цьому ж модулі) доходить до
    # `unittest.TestCase`. Спільна фікстура на кшталт `MutateFixtureTest` — теж
    # предок, тож прямий пошук `TestCase` у базах не побачив би жодного тесту.
    classes = {node.name: node for node in ast.walk(tree) if isinstance(node, ast.ClassDef)}
    programs = module_programs(tree)

    def is_test_class(name: str, seen: frozenset = frozenset()) -> bool:
        if name in seen or name not in classes:
            return False
        for base in classes[name].bases:
            spelled = ast.unparse(base)
            if "TestCase" in spelled:
                return True
            if is_test_class(spelled.split(".")[-1], seen | {name}):
                return True
        return False

    targets = []
    for name, node in classes.items():
        if not is_test_class(name) or runs_the_suite(node, programs):
            continue
        for item in node.body:
            if not isinstance(item, ast.FunctionDef) or not item.name.startswith("test"):
                continue
            if field is not None:
                # Проза не рахується: рядок у docstring або в повідомленні
                # («every test was skipped») полем не є, інакше «вузький» набір
                # стане всім модулем. Збігається або рядковий літерал, рівний
                # імені поля, або ідентифікатор, у якому ім'я поля стоїть як
                # слово (MUTATE_TEST_ERRORS).
                body = [statement for statement in item.body
                        if not (isinstance(statement, ast.Expr)
                                and isinstance(statement.value, ast.Constant))]
                if not any(_mentions(statement, field) for statement in body):
                    continue
            targets.append("%s.%s.%s" % (module.stem, name, item.name))
    return tuple(sorted(targets))


def test_targets(module: Path, field: str | None = None) -> list[str]:
    """Тести модуля — усі або лише ті, що називають поле.

    Спільний список для обох фаз: вузька (лише ті, що називають поле) — швидкий
    шлях до вбивства, повна (усі) — те, чим механізм закриває питання, коли
    вузька не вбила. Звузити можна лише ВБИВСТВО, тож хибної відмови звуження
    не робить. Мета-тести набору (`runs_the_suite`) не входять до жодної фази.

    Назовні йде СВІЖИЙ список, а кешується незмінний кортеж: виклик не може
    зіпсувати кеш сусідові, а розбір не повторюється (див. `_parsed_targets`).
    """
    return list(_parsed_targets(module, field))


# --------------------------------------------------------------------------
# Прогони
# --------------------------------------------------------------------------


def copy_bytes(root: Path) -> int:
    """Байти, які займе одна копія дерева: рівно те, що пише `_roots`.

    Міряється те саме піддерево з тими самими винятками, що й копіюється:
    інакше бюджет охороняв би не той обсяг, який механізм справді пише.
    """
    return tmp_budget.tree_bytes(root / COPY_ENTRY, COPY_IGNORE)


def _roots(root: Path, tmp: Path) -> Path:
    """Копія дерева, де `scripts/` справжня, а решта — посилання.

    Саме копіювання (і те, чому воно таке) — у `tmp_budget.link_tree`: та сама
    функція будує копію для всіх трьох механізмів мутацій (#1270), тож копія не
    може розійтися з виміром `copy_bytes` і з копією сусіднього механізму. Тут
    лишаються самі константи — вони факти про ЦЕЙ механізм, і їх пінять його
    власні тести.
    """
    return tmp_budget.link_tree(
        root, tmp, copy_entry=COPY_ENTRY, ignore=COPY_IGNORE, skip_dirs=SKIP_DIRS
    )


def _run(work: Path, tests_dir: Path, targets: list[str],
         flags: tuple[str, ...] = ()) -> tuple[int | None, str]:
    """Один прогін свідка в копії. `None` — прогін не завершився.

    Цілі вантажаться як `test_mutate.Class.test` з каталогу тестів — рівно те,
    що робить джоба script-tests, коли `discover` знаходить модуль. `flags` —
    прапорці `unittest`: базовий прогін іде без них (усі цілі мусять бути
    зелені), мутант — із `MUTANT_FLAGS` (досить однієї червоної).
    """
    environment = os.environ.copy()
    environment["PYTHONDONTWRITEBYTECODE"] = "1"
    environment[RECURSION_MARKER] = str(int(environment.get(RECURSION_MARKER) or 0) + 1)
    try:
        timeout = run_timeout()
        result = subprocess.run(
            [sys.executable, "-m", "unittest", *flags, *targets],
            cwd=str(work / tests_dir), capture_output=True, text=True,
            env=environment, timeout=timeout,
        )
    except subprocess.TimeoutExpired:
        return None, "прогін не завершився за %d с" % timeout
    except (FieldError, OverflowError) as error:
        return None, str(error)
    except OSError as error:
        return None, "прогін не вдався: %s" % error
    return result.returncode, result.stderr or result.stdout


def failing_tests(output: str, targets: list[str]) -> list[str]:
    """Назви тестів, які почервонили, — щоб відмова й доказ називали свідка.

    Лишаються тільки ті, що механізм справді гнав: у AssertionError тесту, який
    запускає інструмент, потрапляє stderr вкладеного прогону разом із його
    `FAIL:`-рядками, і без цього фільтра відмова називала б свідком тест, якого
    в цьому прогоні не було.
    """
    known = set(targets)
    return [name for name in re.findall(r"^(?:FAIL|ERROR): \S+ \((\S+)\)", output, re.MULTILINE)
            if name in known]


def verdict_of_run(status: int | None, output: str) -> tuple[str, str]:
    """Що сказав прогін: `green`, `red` чи невідомість із причиною.

    Невідомість тут — це прогін, який не завершився (таймаут, незапуск): без
    неї «мутанта вбито» не відрізнити від «набір не дійшов до кінця».

    «Набір виконав 0 тестів» окремою перевіркою тут НЕ стоїть навмисно. Цілі
    мутанта й базового прогону — ті самі, а модулі-свідки мутація не чіпає (вона
    живе лише у файлі інструмента), тож зелений базовий прогін доводить, що ті
    самі цілі виконують ті самі тести. Перевірка, яку неможливо змусити впасти,
    — це перевірка, яка нічого не тримає; тут вона названа, а не намальована.
    """
    if status is None:
        return "unknown", output
    if status not in (0, 1):
        return "unknown", "прогін завершився з кодом %d" % status
    return ("green" if status == 0 else "red"), ""


class Runner:
    """Ганяє свідків по копіях дерева й пам'ятає, що вже перевірено зеленим."""

    def __init__(self, root: Path, tests_dir: Path):
        self.root = root
        self.tests_dir = tests_dir
        self._baselines: dict[tuple, str] = {}
        self._lock = threading.Lock()
        # Замок на КЛЮЧ, а не на весь базовий прогін (#1266). Під спільним
        # замком перший-ліпший базовий прогін спиняв решту потоків на свої
        # секунди: виміряно 35 % простою пулу на 4 ядрах, а після правки — 16 %.
        # Ключі незалежні (кожен прогін іде у власній копії дерева), тож чекати
        # один одного їм нема чого; той самий ключ, як і раніше, рахується один
        # раз — за це відповідає замок самого ключа.
        self._baseline_locks: dict[tuple, threading.Lock] = {}
        # Тимчасові дерева живуть у спільному корені, який сам себе позначає
        # власником (#1271): сусідній прогін бачить маркер і не приймає живий
        # корінь за застарілий, а корінь без живого власника — прибирає.
        #
        # Місце міряється ТУТ, ДО першої копії — і це ЄДИНЕ місце перевірки.
        # Заповнена ФС валить не цей прогін, а кожен запуск процесу в середовищі
        # (`bash` не стартує навіть на `true`), тож відмова з числами — те, що
        # потрібно, а не `ENOSPC` посередині. Другого такого виклику немає
        # навмисно: перевірку, розмазану по двох місцях, зняття одного з них не
        # червонить, і мутація-свідок перестає щось тримати. Одного виміру досить
        # і за побудовою: пік прогону — `--jobs` дерев (`COPY_HEADROOM` = 8), а
        # не всі 38, тож запас покриває весь прогін, а не лише першу копію.
        base = tmp_budget.prepare(tmp_budget.OWN_PREFIXES, copy_bytes(root))
        # Тека-носій створюється й позначається одним викликом — та сама форма,
        # що в порожній формі (#1271, огляд #1275): маркер окремим рядком легко
        # лишити поза `try`, і збій його запису дав би трейсбек і теку без
        # власника. Прибирання — явне, у `cleanup` (тут воно в `finally`).
        self._temporary = tmp_budget.claim(base, TEMP_PREFIX)

    def _baseline_lock(self, key: tuple) -> threading.Lock:
        """Замок цього ключа. Словник замків — під `self._lock`."""
        with self._lock:
            return self._baseline_locks.setdefault(key, threading.Lock())

    def cleanup(self) -> None:
        shutil.rmtree(self._temporary, ignore_errors=True)

    def baseline(self, module: Path, targets: list[str]) -> str:
        """Зелений прогін БЕЗ мутації, або причина, чому його немає.

        Без нього «мутанта вбито» не відрізнити від «набір зламаний»: червоний
        набір під мутантом доводить щось лише тоді, коли без мутанта він зелений.
        """
        key = (module.name, tuple(targets))
        with self._baseline_lock(key):
            with self._lock:
                if key in self._baselines:
                    return self._baselines[key]
            tmp = Path(tempfile.mkdtemp(dir=str(self._temporary)))
            try:
                work = _roots(self.root, tmp)
                status, output = _run(work, self.tests_dir, targets)
            finally:
                # Дерево звільняється одразу (#1271): інакше всі 38 копій живуть
                # до кінця прогону, і пік тимчасової ФС — це 38 дерев, а не `--jobs`.
                shutil.rmtree(tmp, ignore_errors=True)
            state, why = verdict_of_run(status, output)
            if state == "unknown":
                value = "набір-свідок %s не дав вердикту: %s" % (module.name, why)
            elif state == "red":
                value = (
                    "набір-свідок %s червоний БЕЗ мутації — зеленого мутанта тут не "
                    "відрізнити від зламаного набору:\n%s" % (module.name, output)
                )
            else:
                value = ""
            with self._lock:
                self._baselines[key] = value
            return value

    def mutant(self, site: Site, module: Path, targets: list[str],
               seconds: list[float]) -> tuple[bool, str, str]:
        """Прогін мутанта. Повертає (червоний, вивід, причина-невідомості)."""
        tmp = Path(tempfile.mkdtemp(dir=str(self._temporary)))
        try:
            work = _roots(self.root, tmp)
            target_file = work / site.path
            if not target_file.resolve().is_relative_to(work.resolve()):
                return False, "", "мутант поза копією: %s" % site.path
            started = time.monotonic()
            try:
                target_file.write_text(mutate(target_file.read_text(encoding="utf-8"), site),
                                       encoding="utf-8")
            except OSError as error:
                return False, "", "мутанта не записати: %s" % error
            # Мутант спиняється на першій червоній цілі (MUTANT_FLAGS): решта
            # цілей додала б секунди, не правду.
            status, output = _run(work, self.tests_dir, targets, MUTANT_FLAGS)
            seconds.append(time.monotonic() - started)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)
        state, why = verdict_of_run(status, output)
        if state == "unknown":
            return False, output, why
        return state == "red", output, ""


# --------------------------------------------------------------------------
# Перевірка
# --------------------------------------------------------------------------


# Імена фаз. Вони не лише проза у виводі: за ними `witness_phases` ставить
# вузькі фази ВСІХ свідків перед повними будь-кого (#1313).
NARROW_PHASE = "вузький набір"
FULL_PHASE = "повний модуль"


def phases_for(module: Path, field: str) -> list[tuple[str, list[str]]]:
    """Дві фази свідка: вузька (називає поле), потім повна (увесь модуль).

    Вузька може лише ВБИТИ — зелений вузький набір не дозволяє нічого, і саме
    тому звуження не робить хибної відмови. Повна фаза — те, чим закривається
    питання: поле могло вирішити вердикт і в тесті, який його не називає
    (`assertEqual("killed", record["outcome"])`).
    """
    narrow = test_targets(module, field)
    full = test_targets(module)
    phases = []
    if narrow:
        phases.append((NARROW_PHASE, narrow))
    if full and full != narrow:
        phases.append((FULL_PHASE, full))
    return phases


def witness_phases(modules: list[Path],
                   field: str) -> list[tuple[Path, str, list[str]]]:
    """Усі фази всіх свідків — і вузькі ВСІХ перед повними будь-кого (#1313).

    Порядок усередині модуля лишається тим, що й був (`phases_for`: вузька, тоді
    повна), і це пінить `WitnessTest.test_the_two_phases_are_narrow_then_full`.
    Змінюється лише порядок МІЖ модулями, і вердикту він змінити не може: killed
    — це «хоч одна фаза червона», а не «перша-ліпша». Нічого не скасовується:
    якщо жодна вузька не вб'є, повні біжать усі, як і раніше, — просто пізніше.

    Коштує це тим, що повна фаза модуля, який не вбиває, більше не біжить перед
    вузькою модуля, який убиває. Виміряно на дереві #1313: 26 повних фаз
    `test_fixture_environments.py` (~29 с) і повна `test_mutate.py` (~17 с) були
    зелені — і стояли саме там, перед вузькою, яка вбивала.
    """
    narrow: list[tuple[Path, str, list[str]]] = []
    full: list[tuple[Path, str, list[str]]] = []
    for module in modules:
        for phase, targets in phases_for(module, field):
            if not targets:
                continue
            (narrow if phase == NARROW_PHASE else full).append((module, phase, targets))
    return narrow + full


def first_phase_baselines(sites: list[Site],
                          witnesses: dict) -> dict[tuple, tuple[Path, list[str]]]:
    """Базові прогони, які кожен сайт попросить ПЕРШИМИ: ключ → (модуль, цілі).

    Сайт починає з першої фази свого першого свідка (`witness_phases`), і саме
    цей базовий прогін він попросить раніше за всіх. Ключів тут рівно стільки,
    скільки різних перших фаз, тож прогрів (`warm_baselines`) не рахує нічого
    зайвого — він лише переносить ту саму роботу раніше й без черги.
    """
    keys: dict[tuple, tuple[Path, list[str]]] = {}
    for site in sites:
        phases = witness_phases(witnesses[site.path], site.field.name)
        if not phases:
            continue
        module, _phase, targets = phases[0]
        keys.setdefault((module.name, tuple(targets)), (module, targets))
    return keys


def warm_baselines(pool: ThreadPoolExecutor, runner: Runner, keys: dict) -> None:
    """Прогріти базові прогони перших фаз ПАРАЛЕЛЬНО — до першої мутації (#1313).

    Замок ключа робить базовий прогін рівно один на ключ, але той, кому той самий
    ключ потрібен другим, СТОЇТЬ і чекає, — і це час ВОРКЕРА, а не робота: поки
    сусіди чекають, ядер не використовує ніхто. Виміряно на дереві #1313:
    очікування на замку — 41 с із 95 с роботи (43 %), і паралелізм падає з 4 до
    2.5, хоч ядра вільні. Тут ключі РІЗНІ, тож хвиля не чекає сама на себе, а
    після неї ті самі прогони лежать у кеші й черга не збирається.

    Це не звуження і не зміна вердикту: ключі — ті самі, що попросив би
    `judge_site`, і кличе тут той самий `Runner.baseline`. Провал базового прогону
    хвилю не спиняє: його однаково назве `judge_site` — з тим самим ключем,
    значенням із кеша й тим самим текстом.
    """
    futures = [pool.submit(runner.baseline, module, targets)
               for module, targets in keys.values()]
    for future in futures:
        try:
            future.result()
        except (OSError, FieldError):
            continue


def judge_site(site: Site, tests_dir: Path, witnesses: dict, runner: Runner):
    """Один мутант: вердикт або рядок-невідомість.

    Фази йдуть від дешевої до повної (`witness_phases`: вузькі всіх свідків перед
    повними будь-кого), і перше червоне вікно закриває питання: мутант, який
    червонить хоч один тест, — убитий. Якщо не почервонив жоден, поле тут не
    тримає нічого, і це відмова, а не «ну, майже».
    """
    modules = witnesses[site.path]
    if not modules:
        return (
            "FAIL  %s — жоден модуль %s не називає %s, тож мутанта нема кому ловити.\n"
            "      Далі: додай тест, який запускає %s і читає поле %s."
            % (site.describe(), tests_dir, site.path, site.path, site.field.name)
        )
    verdict = Verdict(site)
    seconds: list[float] = []
    done: set = set()
    for module, phase, targets in witness_phases(modules, site.field.name):
        if (module.name, tuple(targets)) in done:
            continue
        done.add((module.name, tuple(targets)))
        broken = runner.baseline(module, targets)
        if broken:
            return "FAIL  %s: %s" % (site.describe(), broken)
        red, output, unreadable = runner.mutant(site, module, targets, seconds)
        if unreadable:
            return "FAIL  %s: %s" % (site.describe(), unreadable)
        if red:
            verdict.killed_by.extend(failing_tests(output, targets))
            if not verdict.killed_by:
                return "FAIL  %s: %s (%s) не назвав червоної цілі.\n%s" % (
                    site.describe(), module.name, phase, output[-4000:])
            break
    verdict.seconds = max(seconds) if seconds else 0.0
    if not verdict.killed_by:
        verdict.failure = (
            "FAIL  %s — поле %s тут не пінить жоден тест: мутант, який лишає полю "
            "його нуль, дав зелений набір (%s).\n"
            "      Далі: додай свідка, який ВИРОБЛЯЄ поле ненульовим і вимагає, щоб "
            "вердикт це побачив, або прибери місце, якщо поле тут не вирішує."
            % (site.describe(), site.field.name,
               ", ".join(module.name for module in modules))
        )
    return verdict


def plan(root: Path, tests_dir: Path = TESTS_DIR,
         only: list[str] | None = None) -> tuple[list[Site], dict, list[str]]:
    """Що механізм перевірятиме: місця, свідки й те, що вже видно як невідомість.

    Окремо від прогонів, щоб питання «а чи покриє типовий виклик усі поля?»
    можна було поставити без жодного мутанта.
    """
    names = list(only) if only else [field.name for field in FIELDS]
    unknown = [name for name in names if name not in FIELDS_BY_NAME]
    if unknown:
        return [], {}, ["FAIL  поля %s немає серед полів, що вирішують вердикт (%s)."
                        % (", ".join(unknown), ", ".join(FIELDS_BY_NAME))]
    fields = [FIELDS_BY_NAME[name] for name in names]

    try:
        files = tool_files(root)
        found = {field.name: sites_of(root, files, field) for field in fields}
        witnesses = {path.relative_to(root): paired_modules(root, tests_dir, path)
                     for path in files}
    except (OSError, UnicodeError, FieldError) as error:
        return [], {}, ["FAIL  %s" % error]

    blocked: list[str] = []
    sites: list[Site] = []
    for field in fields:
        places = found[field.name]
        if not places:
            # «Поле не знайдено» — не дозвіл, а невідомість: механізм не знає,
            # що мутувати, і не вдає, що поле піниться.
            blocked.append(
                "FAIL  поле %s не знайдено в жодному місці ланцюга (%s) — механізм не знає, "
                "що мутувати."
                % (field.name, ", ".join(str(path.relative_to(root)) for path in files))
            )
        elif not any(site.kind == VERDICT_RULE for site in places):
            # Поле, яке ніде не вирішує, — не поле вердикту: досить перенести
            # рішення на іншу змінну, і мутанти на решті місць лишаться
            # зеленими. Обіцянка «кожне місце ланцюга, в тому числі правило
            # вердикту» мусить триматися, а не мовчати: без цієї вимоги
            # інструмент, де поле їде лише в запис, проходив би як зелений
            # (знахідка огляду #1263).
            blocked.append(
                "FAIL  поле %s має місця (%s), але жодного «%s»: поле, яке ніде не вирішує "
                "вердикт, мутантом не перевірити — перенесення рішення на іншу змінну "
                "лишило б набір зеленим."
                % (field.name, ", ".join(sorted({site.kind for site in places})), VERDICT_RULE)
            )
        sites.extend(places)

    for site in sites:
        try:
            source = root / site.path
            validate(mutate(source.read_text(encoding="utf-8"), site), site.path)
        except (OSError, FieldError) as error:
            blocked.append("FAIL  %s: %s" % (site.describe(), error))
    return sites, witnesses, blocked


def check(root: Path, tests_dir: Path = TESTS_DIR, only: list[str] | None = None,
          jobs: int = DEFAULT_JOBS) -> Report:
    """Будує мутанта на кожне місце кожного поля і вимагає, щоб набір почервонів."""
    report = Report()
    if os.environ.get(RECURSION_MARKER):
        report.blocked.append(
            "FAIL  механізм усередині механізма (%s=%s) — прогін у себе не доводить "
            "нічого." % (RECURSION_MARKER, os.environ[RECURSION_MARKER])
        )
        return report

    report.sites, witnesses, blocked = plan(root, tests_dir, only)
    report.blocked.extend(blocked)
    if report.blocked:
        return report

    try:
        runner = Runner(root, tests_dir)
    except tmp_budget.BudgetError as error:
        # Бюджет тимчасових дерев (#1271): відмова ДО копіювання, з числами —
        # «треба X, вільно Y». Це код 2, а не «заповнимо ФС і подивимось».
        report.blocked.append("FAIL  %s" % error)
        return report
    except OSError as error:
        report.blocked.append("FAIL  тимчасового каталогу для мутантів не створити: %s" % error)
        return report
    try:
        with ThreadPoolExecutor(max_workers=max(1, jobs)) as pool:
            # Прогрів перших базових прогонів — ДО першої мутації: інакше сусіди
            # стоять у черзі за тим самим ключем, і ядра простоюють (див.
            # `warm_baselines`).
            try:
                warm = first_phase_baselines(report.sites, witnesses)
            except (OSError, FieldError) as error:
                # Невідомість — код 2, а не трейсбек: той самий контракт, що в
                # `judged`. Ключі читають СВІДКІВ, і модуль-свідок, якого не
                # розібрано, падає саме тут — до першої мутації, — тож спіймати
                # його мусить теж тут, а не `judged` (знахідка огляду #1313).
                report.blocked.append("FAIL  %s" % error)
                return report
            warm_baselines(pool, runner, warm)

            def judged(site: Site):
                try:
                    return judge_site(site, tests_dir, witnesses, runner)
                except (OSError, FieldError) as error:
                    # Копіювання дерева, тимчасовий каталог, читання файлу —
                    # усе це може не вдатися (диск, права, ліміти). Контракт
                    # каже «невідомість — код 2», а не «трейсбек і код 1».
                    return "FAIL  %s: перевірити не вдалося: %s" % (site.describe(), error)

            futures = [pool.submit(judged, site) for site in report.sites]
            outcomes = []
            for position, future in enumerate(futures):
                try:
                    outcome = future.result()
                except CancelledError:
                    break
                outcomes.append(outcome)
                if isinstance(outcome, str):
                    # Невідомість спиняє перевірку: решта мутантів уже нічого не
                    # додасть, а прогін, який не завершується, коштував би свого
                    # таймауту ЧЕРГУ разів.
                    for pending in futures[position + 1:]:
                        pending.cancel()
                    break
    finally:
        runner.cleanup()

    for outcome in outcomes:
        if isinstance(outcome, Verdict):
            report.verdicts.append(outcome)
        else:
            report.blocked.append(outcome)
    return report


# --------------------------------------------------------------------------
# Виклик
# --------------------------------------------------------------------------


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Кожне поле, що вирішує вердикт, мусить мати мутацію-свідка.",
    )
    parser.add_argument("--root", type=Path, default=ROOT, help="корінь дерева (типово — репозиторій)")
    parser.add_argument("--list", action="store_true", help="лише назвати місця, не гнати мутантів")
    parser.add_argument("--field", action="append", default=[],
                        help="обмежитись одним полем; можна кілька разів")
    parser.add_argument("--jobs", type=int, default=DEFAULT_JOBS,
                        help="скільки мутантів гнати одночасно (типово %d); це швидкість, "
                             "а не вимикач — кожне місце однаково перевіряється"
                             % DEFAULT_JOBS)
    arguments = parser.parse_args(argv)
    root = arguments.root.resolve()

    if arguments.list:
        unknown = [name for name in arguments.field if name not in FIELDS_BY_NAME]
        if unknown:
            # Той самий перелік, що й у перевірочному шляху: `--list` не має
            # відповідати мовчки на поле, якого механізм не знає.
            print("FAIL  поля %s немає серед полів, що вирішують вердикт (%s)."
                  % (", ".join(unknown), ", ".join(FIELDS_BY_NAME)), file=sys.stderr)
            return 2
        try:
            files = tool_files(root)
            for field in FIELDS:
                if arguments.field and field.name not in arguments.field:
                    continue
                found = sites_of(root, files, field)
                if not found:
                    print("FAIL  поле %s не знайдено" % field.name)
                    return 2
                for site in found:
                    print("%s — %s" % (site.describe(), site.replacement))
        except (OSError, FieldError) as error:
            print("FAIL  %s" % error, file=sys.stderr)
            return 2
        return 0

    report = check(root, TESTS_DIR, arguments.field or None, max(1, arguments.jobs))
    for verdict in report.killed:
        print("OK    %s убита %s (%.1f с)"
              % (verdict.site.describe(), ", ".join(verdict.killed_by), verdict.seconds))

    for failure in report.findings:
        print(failure, file=sys.stderr)
    if report.blocked:
        for failure in report.blocked:
            print(failure, file=sys.stderr)
        return 2
    if report.findings:
        return 1
    print("OK    місць полів, що вирішують вердикт: %d, усі піняться мутантом"
          % len(report.killed))
    return 0


if __name__ == "__main__":
    sys.exit(main())
