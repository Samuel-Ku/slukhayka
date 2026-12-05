# Ручний QA на телефоні

Машинні гейти доводять, що код робить написане. Вони не доводять, що
**оновлення поверх release** не знесло дані, що кожен екран відкривається на
живому телефоні й що жодна функція не зламана без тесту. Це ручний гейт: агент
ставить найактуальнішу збірку й проходить **кожен** пункт каталогу, а
projects-manager перетворює знайдені баги на тікети.

## Хто що робить

| Хто | Що робить | Чого не робить |
|---|---|---|
| `manual-qa` (`scripts/factory/roles/manual-qa.md`) | ставить APK, проходить каталог, знімає доказ, ставить `pass`/`fail`/`blocked` | не створює тікетів |
| `scripts/factory/manual-qa.py` | очі й руки: `devices`, `install`, `catalogue`, `snapshot`, `tap`, `report` | не судить — вердикт ставить той, хто бачив екран |
| `projects-manager` | читає `bugs.json`, створює тікети з кроками й доказом | не ставить вердикт QA |

## Каталог

`scripts/factory/manual-qa-scenarios.json` — кожен пункт: `id`, `title`,
`screen`, `steps`. Він покриває всі поверхні з `docs/CODEMAPS/ui-screens.md`:
«Слухати» (продовження, порожній стан, полиця), «Огляд» (стрічка, заголовки,
англійська), «Медіатека» (вкладки, сортування, завантаження, офлайн), сторінка
книги (обкладинка, начитки, джерела, оцінки), плеєр (пауза, seek, швидкість,
таймер сну, закладки, віджет), пошук (глобальний, за джерелом), «Топ-100»,
люди, серії, браузер джерела, налаштування (тема, шрифт, мережа, профіль),
оновлення без Play Store.

Новий екран без пункту в каталозі — діра: каталог і `ui-screens.md` звіряє
оглядач, а не AST.

## MCP

`scripts/factory/manual-qa-mcp.json` — безкоштовний `mobile-mcp` (Apache-2.0) з
тими самими руками: список пристроїв, запуск застосунку, знімок, дерево UI, тап
по координатах, свайп, клавіші. Агент на хабі бере його зі свого MCP-конфігу;
`manual-qa.py` лишається для квитанцій (файли доказу), MCP — для інтерактивних
кроків. `maestro` (Apache-2.0) — YAML-флоу, якщо стоїть; платні ферми не
потрібні.

## Прогін

```bash
python3 scripts/factory/manual-qa.py devices
python3 scripts/factory/manual-qa.py install
python3 scripts/factory/manual-qa.py catalogue
python3 scripts/factory/manual-qa.py snapshot --out /tmp/qa --label listen-continue
python3 scripts/factory/manual-qa.py tap --text "Продовжити"
python3 scripts/factory/manual-qa.py type --text "Broken"
python3 scripts/factory/manual-qa.py report --results /tmp/qa/results.json --out /tmp/qa
```

`type` друкує в поле, яке має фокус; `input text` бере лише ASCII, тож
кирилицю інструмент відмовляється друкувати (`2`), а не вдає, що надрукував:
пошук «King» латиницею не знаходить «Стівен Кінг» кирилицею — це межа пошуку,
не привід мовчки тапнути не туди.

`install` бере найновіший APK під `app/build/outputs/apk` (без `-androidTest`) і
ставить його `install -r` поверх release — дані лишаються, і шлях оновлення
перевірено. `snapshot` збирає екран, дерево UI, logcat і версію пакета
(`versionName` + `versionCode`); `FATAL EXCEPTION` у logcat — це `fail` пункту, а
не знімок. `report` пише `bugs.json` і `report.md`; код виходу `1`, коли є баг
(вердикт), `2` — коли пункт не прочитано.

**Збірка — з актуального `main`, і звіт називає версію.** Release-лінія і
`main` розходяться номерами: 2026-12-05 `origin/main` (`aecd80c2`) має
`versionCode 30` (`1.4.2`), а `origin/release/1.6.2` — `35` (`1.6.2`). Тому
`install` пробує `install -r`, і `-d` не рятує: `adb install -d` дозволяє
зниження лише для debuggable-пакетів, а release — не такий. Чесний шлях —
штамп збірки: `versionCode` вище за release-лінію і `versionName` з
`+main.<sha>` (2026-12-05: `36` / `1.4.2+main.aecd80c2`), зібраний у
`/var/tmp` (домашній розділ хаба під квотою, а `/tmp` — tmpfs на 7,8 Г).
`devices` показує версію на телефоні, кожен `snapshot` штампує свою, `report`
ставить «Збірка: …» у шапку й «Версія: …» кожному багу: баг без версії не
знає, проти чого його відтворювати.

## Межі

- **Debug-пакет мейнтейнера не чіпається** (`com.slukhayka.audiobooks.debug` —
  інший ключ, інші дані); гейт — release-пакет.
- **`pm clear` не робиться**: оновлення поверх release і є чесний шлях.
- **Один телефон**; `MANUAL_QA_SERIAL` називає його, коли підключено кілька.
- **Вердикт не вигадується**: `pass` без знімка — не доказ, `fail` без кроків і
  фактичного — не баг.
- **Тікет створює projects-manager**, не QA: QA віддає `bugs.json`.

## Перевірка

`python3 -m unittest scripts.tests.test_factory_manual_qa` — контракт на
підставному `adb` (єдине, що перевіряється без телефону). Живий прогін на
телефоні лишається ручним гейтом.
