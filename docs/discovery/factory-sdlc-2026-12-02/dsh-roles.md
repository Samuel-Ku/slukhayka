# Вісім ролей Factory на DSH

Ролі зі [скриншота Grok Bot](agent-research.md) дали початкові сценарії. У Factory їх виконує **DeepSeek Harness (DSH)**. У репозиторії є [вісім інструкцій ролей](../../../scripts/factory/roles/) і [одна команда запуску](../../../scripts/factory/dsh-role.py). Dispatcher готує бриф для однієї дії, DSH повертає звіт. Поточна черга визначає резервації, повтори, переходи, Spec/Standards, merge та release. [Чинний шлях DSH-воркера](https://github.com/Samuel-Ku/slukhayka/blob/main/docs/agents/swarm.md) · [Приватний Dispatcher і #1927](https://github.com/Samuel-Ku/slukhayka/pull/1927)

## Що знайшлося за межами Grok Bot

Перевірив GitHub, ClawHub і каталог Hermes за назвами й авторами. Точних портів цих восьми шаблонів у перевірених джерелах не знайшов. Eric Zakariasson і Lingxi Li опублікували власні описи робочих процесів. Lauren Tan має окремі інженерні проєкти pstack і Noodle, з яких можна взяти роботу з ролями, передачами й незалежною перевіркою. [Eric Zakariasson](https://grok.com/guides/bot/how-i-run-multiple-teams-of-grok-bots) · [Lingxi Li](https://grok.com/guides/bot/grok-bot-for-engineering) · [pstack у Cursor Marketplace](https://cursor.com/marketplace?pluginId=9717366) · [Код pstack](https://github.com/cursor/plugins/tree/main/pstack) · [Noodle](https://github.com/poteto/noodle)

| Джерело | Що переноситься в DSH |
| --- | --- |
| [Hermes dogfood](https://github.com/NousResearch/hermes-agent/blob/main/skills/software-development/dogfood/SKILL.md) · [Vercel dogfood](https://github.com/vercel-labs/agent-browser/blob/main/skill-data/dogfood/SKILL.md) | Для QA — кроки відтворення, очікувана й фактична поведінка, знімки чи логи. Для web можна підключити браузерний інструмент на воркері. Android бере докази із чинних пристрійних перевірок. |
| [Hermes Parallel CLI](https://hermes-agent.nousresearch.com/docs/user-guide/skills/optional/research/research-parallel-cli) · [OpenClaw Deep Research на ClawHub](https://clawhub.ai/milleniumgenai/skills/deep-research-openclaw-agent) · [Код видавця](https://github.com/MilleniumGenAI/deep-research-openclaw-agent) | Для Researchy — джерело на рівні твердження, дата перевірки, позначені прогалини. Доступ до пошуку залежить від профілю DSH воркера. |
| [OpenClaw Lobster](https://docs.openclaw.ai/plugins/reference/lobster) · [GitHub Repo Assist](https://github.github.com/gh-aw/guides/maintaining-repos/) | Для Engineering Watch і Nightly Audit — один обмежений прохід, звіт із доказами та перевірка перед дією, яка публікує результат. |
| [Superpowers](https://github.com/obra/superpowers/tree/main/skills/subagent-driven-development) · [Порт рев’ю для OpenClaw](https://clawhub.ai/axelhu/skills/openclaw-requesting-code-review) | Для SWE — передача змін окремим оглядачам специфікації та якості коду. Це збігається з чинним поділом Spec і Standards у Factory. |
| [DSH Agent Teams](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/team/agent-team/README.md) · [oh-my-dsh](https://github.com/byhongyu/oh-my-dsh) · [MoA+](https://github.com/Burns1028/moa-plus) | DSH-приклади поділу ролей і передач. Agent Teams працює в одному checkout. Для паралельної реалізації й незалежних оглядів Factory має свої смуги. MoA+ і oh-my-dsh мають вимоги до сумісності з DSH. |

## Як запустити одну дію

Цей приклад формує бриф і запускає Researchy у поточному checkout на DSH-воркері. Заміни `run` на `render`, щоб побачити промпт офлайн.

```sh
python3 scripts/factory/dsh-role.py run researchy <<'JSON'
{
  "task_id": "pilot-research",
  "action_id": "pilot-research-1",
  "cycle": 0,
  "objective": "Звір за офіційним README, чи підтримує DSH Headless продовження сесії за ID.",
  "context": {
    "sources": ["https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/bundle/headless/README.md"]
  }
}
JSON
```

Команда передає бриф через stdin у `dsh --profile headless`. Роль повертає `status`, `summary` і `findings`. Обгортка перевіряє структуру й додає `task_id`, `action_id`, `cycle`, роль і SHA зі вхідного брифу. Нульовий код означає валідний звіт. QA може повернути валідний звіт із `fail` або `blocked` для окремого критерію. Для QA додай `head_sha` і `criteria` з парами `id` і `text`. Звіт мусить містити один вердикт на кожен ID. За помилки запуску або невалідного результату команда виходить без JSON на stdout. [DSH Headless](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/bundle/headless/README.md)

За замовчуванням команда запитує профіль дозволів DSH `read-only`. Для `swe` і `tinkabot` координатор може передати `--workspace-write` у виділеній смузі після резервації та з точним `head_sha`. Обгортка звіряє локальний HEAD. Реалізацію SWE можна й далі запускати через чинний `scripts/swarm/run-issue.sh`, який уже готує смугу і супроводжує тікет. Доступ до MCP, мережі й облікових записів задає профіль воркера. Для пілота використовуй публічні питання й профіль із засобами читання. [Дозволи DSH](https://github.com/deepseek-ai/deepseek-harness/blob/master/docs/subsystems/permission-presets.md) · [Запуск тікета](https://github.com/Samuel-Ku/slukhayka/blob/main/docs/agents/swarm.md)

## Підключення до Dispatcher

Приватний Dispatcher запускає DSH у своєму профілі з чинними правилами маршрутів. Для цього `dsh-role.py render <роль>` формує промпт, а `dsh-role.py validate <роль>` приймає об’єкт `{"brief": ..., "report": ...}` і повертає квитанцію без нового виклику моделі. Dispatcher подає початковий зареєстрований бриф і звіт із завершальної події DSH. Він повторно звіряє цикл, SHA та ID спроби перед прийманням. Для QA окремо перевіряється, що середовище віддало саме збірку кандидата. Контракт виходу й збою DSH тепер названий і в `docs/agents/swarm.md` (покажчик на офіційний README пакета, розділи «Exit mapping» і «Help and task errors»), тож обгортка й цей запис читають його з одного місця.

Кандидат підготовлено на ізольованій копії приватного Dispatcher від `190c159`. У ньому `dsh_role_pilot` вмикає контрольовані дії, а `dsh_role_launcher` вказує абсолютний шлях до перевіреної копії `scripts/factory/dsh-role.py`. Реєстрацію (`dsh-role-enqueue <task-id> <роль>` із брифом через stdin) виконує той самий приватний Dispatcher: у публічному репозиторії такої команди немає, тож із цього checkout її не запустити (див. «Що змінено після ревізії»). Перед увімкненням треба звірити поточний commit на воркері та застосовність змін. Для відкату вимкнути `dsh_role_pilot`, звірити вже активні запуски й зберегти журнал. Вимкнений пілот пропускає нові запуски, а записи черги лишаються доступними для звірки.

Для довгих запусків ліміт часу й очищення групи процесів належать чинному транспорту Dispatcher або `scripts/swarm/remote-run.sh`. У другому випадку шлях до брифу може бути на воркері, а перенаправлення stdin виконується віддаленим shell. Після обриву спершу звір стан зареєстрованого запуску. Звіти з того самого action/cycle приймає чинний Dispatcher за своїм контрактом. [Віддалені запуски](https://github.com/Samuel-Ku/slukhayka/blob/main/docs/agents/swarm.md) · [Черга PR](https://github.com/Samuel-Ku/slukhayka/blob/main/docs/agents/pr-loop.md)

## Пілот на Omarchy · 4 грудня 2026

Окремий профіль `dsh-agent` підтвердив безпарольний SSH-вхід через Tailscale. На воркері DSH `0.2.3-alpha.2`, робочий Dispatcher на `418b607` із локальними змінами. Окремий commit інтеграції `ee7d00bbdd5358e1031c8e59df74f615520f3e41` пройшов штатну перевірку приватного checkout'у (`check.sh`, 342 тести); цього скрипта в публічному репозиторії немає, тож він належить приватному checkout'у. Робочий checkout і таймер під час пілота лишилися на своїй версії.

Два приймальні запуски пройшли через реальний DSH та дозволений маршрут `opencode-go/iceman-contributor-free` в окремому журналі Factory. Хеші збережених квитанцій звірено із записами журналу.

| Роль | ID запуску | Доказ приймання |
| --- | --- | --- |
| Researchy | `run-5cdbf8e3958746508036e8cc7de1d4b7` | Завершений звіт із джерелами. Підтверджено stdin для порожнього аргументу або `-` і відмову для невідомого session ID. [Офіційний README DSH Headless](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/bundle/headless/README.md) |
| QA | `run-7651f32504504c5bbc024ded4be01a52` | Тестова web-збірка `0a1d783cf35697215d7817629a45d4895b9b4eca`. Три критерії `pass`: SHA та контрольні суми, HTML із module script, українська мова в PWA-маніфесті й наявний service worker. |

У пілотному журналі є вісім звірених артефактів. Окремо перевірено точний вміст `swe-proof.txt` і JSON-схему `tinkabot-proof.json` у виділених Git-смугах. У тесті відновлення Dispatcher побачив ID сесії без завершальної події, записав тайм-аут і залишив дію на звірці. Повторний бриф повернув той самий action ID. Зміна SHA після запуску й невалідний JSON відхиляються до запису артефакту.

## Робочий Dispatcher

Інтеграцію з commit `ee7d00bbdd5358e1031c8e59df74f615520f3e41` застосовано до робочого дерева `418b607` під блокуванням штатного таймера. Підготовчий прогін прямого й зворотного патча зберіг побайтово всі вихідні файли з локальними змінами. Вісім контрольованих дій заведено в робочу чергу під ідентифікаторами `probe-dsh-ee7d00bb-*`. Штатний таймер запускає їх за наявності слота.

Для відкату оператор виставляє `dsh_role_pilot: false` у конфігурації Dispatcher. Після цього черга пропускає нові запуски й зберігає їхні записи. Для зняття самого патча спершу звірити завершення смуг, а потім під штатним блокуванням виконати `git apply --reverse --check` для копії `integration.patch` із квитанції розгортання. Застосувати зворотний патч лише після успішної перевірки.

### Приймання в робочому журналі

На DSH `0.2.3-alpha.2` штатний Dispatcher завершив усі вісім контрольних дій. У кожної дії один фактичний запуск і один прийнятий артефакт. SHA-256 файлів збігаються з реєстром. Запуски використали затверджені маршрути з нульовою записаною вартістю.

| Роль | ID робочого запуску |
| --- | --- |
| researchy | `run-13dcf7063e404a9bafc19cb62c8f3b47` |
| qa | `run-e6b29b9487c64e3ea85a5d73fc896ca2` |
| projects-manager | `run-b7f969e4b51a46f0bf2de90498234622` |
| engineer-watch | `run-5de9e18c26ec47ee86a1e932480dc63c` |
| engineering-lead | `run-84dedf2030484d5f9911338dff6fd87f` |
| nightly-audit | `run-4b537127707647459cb9e145b1d91c59` |
| swe | `run-3d066797dd46441b8ceb0c192ae249f9` |
| tinkabot | `run-2c0fad64fede4386a47f3d8938af3b36` |

Researchy підтвердив читання зі stdin без позиційного аргументу або з `-` і відмову для невідомого session ID. QA підтвердив усі три критерії для web-збірки `0a1d783cf35697215d7817629a45d4895b9b4eca` за журналом збірки та контрольними сумами. SWE і tinkabot створили по одному очікуваному файлу у своїх смугах, із перевіреним вмістом. [Першоджерело Researchy](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/bundle/headless/README.md)

## Автоматичний вибір ролі

Запис для окремої DSH-задачі створює приватний Dispatcher (`dsh-task-create "<назва>"`), а JSON-бриф іде йому через stdin; у публічному репозиторії цієї команди немає. Обов’язкове поле `objective` описує потрібний результат. У `context` можна передати джерела або відомі факти. Обсяг даних за замовчуванням — `restricted`. Власник брифу явно встановлює `public` для роботи з публічними даними.

Штатний Dispatcher читає задачу, обирає роль із допустимого списку й записує підставу вибору разом з ID свого запуску. QA доступний, коли бриф містить критерії та повний SHA. SWE і tinkabot потребують заданої Git-смуги, її точного SHA та обмеженого маршруту. На один цикл задачі допускається один вибір. Звичайні задачі поставки проходять чинні стадії специфікації, реалізації, QA, незалежних оглядів, merge та release.

Показ дії та прийнятого артефакту (`show <task-id>`), список призначених дій (`actions`) і запусків (`runs`) — теж команди приватного Dispatcher, не цього репозиторію; тут є лише `scripts/factory/dsh-role.py render|run|validate`. Щоб вимкнути нові автоматичні призначення, Dispatcher виставляє `dsh_auto_route: false`.

### Перевірка на живій задачі · 4 грудня 2026

Патч із коміту `6d824a11f695a7d6d1bab20346083f14857d4c14` розгорнуто на Omarchy після 355 тестів. У робочу чергу зареєстрували задачу `slk-20261204-a1f922` з питанням про відновлення завислих DSH-запусків. Бриф містив мету, публічні джерела й межу перевірки. Dispatcher `run-2eb1b94bcc9f4c6f9725208fd0fbb7fc` сам обрав Researchy з першої спроби. Дію `act-f46994f8618c` виконав DSH `run-205051e08a684350b7036cb1deff7cf9`. Задача в стані `done`, SHA-256 артефакту `45aa411e4959538276ca85d12596471c723ff7430869dbd33281dbfa31af8e16`.

Встановлений headless CLI DSH `0.2.3-alpha.2` документує `--session-id` для продовження. У його help немає опції скасування за ID. Дослідницька смуга отримала EROFS під час підготовки профілю для help, тож повний вивід штатного профілю додатково перевірено на воркері. Upstream Session Controller має метод скасування активного ходу в живому контролері. Для повтору після тайм-ауту Factory далі потребує доказу, що попередній процес завершився. [Headless README](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/bundle/headless/README.md) · [Session Controller](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/api/session-controller/src/index.ts)

## Автоматичний вибір із GitHub intake

Штатний GitHub intake приймає новий відкритий тікет із `ready-for-agent` і створює одну задачу Factory. Dispatcher обирає DSH-роль для початкової оцінки за назвою, описом та очікуваним результатом. Оцінка працює лише на читання. Звіт містить перевірені факти, прогалини і рекомендовані перевірки для Spec. Після приймання звіт прив’язується до GitHub-джерела та його контрольної суми, а задача переходить до звичайного Spec.

Повторне надходження того самого тікета використовує наявний запис. Якщо опис або інші значущі поля змінилися, Dispatcher припиняє приймання старого звіту й фіксує конфлікт. Після трьох спроб планування без допустимого вибору задача повертається до штатного Spec. `dsh_github_intake: false` вимикає цей етап для нових GitHub-надходжень.

### Перевірка штатного GitHub intake · 4 грудня 2026

Патч `13e0cf2decd0422232910c5def71b4186961ea86` пройшов 360 тестів і розгорнутий на Omarchy. У штатному опитуванні GitHub було 46 відкритих тікетів із `ready-for-agent`, усі вже мали записи Factory. Тікет #1936 двічі надійшов через той самий GitHub intake в ізольований журнал і створив одну задачу `slk-20261204-291ac2`. У робочому журналі тікет уже мав задачу `slk-20261203-a441f9` і злитий PR #1956. [Тікет #1936](https://github.com/Samuel-Ku/slukhayka/issues/1936) · [PR #1956](https://github.com/Samuel-Ku/slukhayka/pull/1956)

Dispatcher `run-396ad878f79c406997843669c2ab9335` сам обрав `researchy`. DSH `run-af83217229a64a439167ae2409ea8018` перевірив, що кнопка відновлення профілю вже має `type="button"` і використовує `var(--accent-contrast)`. Factory прийняла звіт зі статусом `complete`, звірила SHA-256 `cd00ad2ff05719032072c4d97a9954e82af4614b87570e5c29f9b30dc753d9d3` і зафіксувала перехід до `spec`. На цьому повтор завершили. Квитанція та звіт збережені на Omarchy у `~/.local/state/slukhayka-sdlc/dsh-role-rollouts/13e0cf2d.zz2l22ce/`. [Код кнопки у перевіреній ревізії](https://github.com/Samuel-Ku/slukhayka/blob/0a1d783cf35697215d7817629a45d4895b9b4eca/web/src/ui/Settings.tsx#L209-L223)

Перший штатний цикл після увімкнення о 13:20 за варшавським часом завершився успішно. Він побачив 46 тікетів і не запустив повторну обробку. У робочому журналі для #1936 залишився один запис.


## Що змінено після ревізії

- **Збій запуску.** `dsh-role.py run` при збої не пише JSON у stdout. У stderr є рядок JSON з полями `class` (`rate-limited`, `route-gone`, `model-missing`, `timeout`, `dsh-missing` або `dsh-failed`), `retry_after` і хвіст діагностики. Клас визначають лише рядки `dsh: <code>: <message>`, які DSH пише при збої, разом із текстом `Retry-After` або «retry after N» у них. Потік міркувань під заголовком `dsh: reasoning:` не враховується: у типовому режимі DSH ллє його в той самий stderr, і згадка 429 у міркуваннях не робить запуск rate-limited. Без жодного рядка `dsh:` обгортка читає сирий stderr, бо іншого свідчення немає. Форму `dsh: <code>: <message>` взято з офіційного README DSH Headless; перша реальна відмова має підтвердити самі коди.
- **Бюджет часу.** Бриф може мати `"budget": {"max_minutes": N}`, від 0 до 120. Без нього діє 20 хвилин. Після тайм-ауту група процесів завершується. Ліміт кроків і викликів інструментів обвідка не рахує: його задає профіль DSH. Промпт просить роль повернути `blocked` із частковими findings, коли ліміт вичерпано.
- **SHA звіту.** Якщо в брифі є `head_sha`, звіт мусить містити `observed_sha` з тим самим SHA. Інакше звіт відхиляється і квитанції не буде. Звіти, які вже є в черзі для закріплених брифів без цього поля, після оновлення обвідки буде відхилено.
- **Команди `dsh-*`.** Вони належать приватному Dispatcher. Публічний `sdlc.py` (у `scripts/` на `origin/main`) містить схему реєстру без планувальника; у цьому робочому дереві його немає зовсім, бо `main` відстає від `origin/main` на 62 коміти. Команд `dsh-role-enqueue`, `dsh-task-create`, `show`, `actions` і `runs` немає ніде в публічному репозиторії, тому текст вище всюди називає їхнім власником Dispatcher, а не цей checkout.
- **Метрики для ретро.** `python3 scripts/factory/factory-retro-metrics.py <registry.db>` читає таблиці `runs` і `events` лише для читання та виводить JSON: повтори, класи помилок за маршрутами, час від першого збою до першого успіху й витрати.
- **Перевірка.** `python3 -m unittest scripts/tests/test_factory_dsh_role.py scripts/tests/test_factory_retro_metrics.py` проходить: 18 тестів (5 грудня 2026). Повний `python3 -m unittest discover -s scripts/tests -p "test_*.py"` на macOS у пісочниці цього чату дав 1 143 тести, 284 падіння, 96 помилок і 1 пропущений, і жодне з них не стосувалося фабрики. 202 звіти прямо казали `Operation not permitted` на `.git`, а решта в тих самих модулях — `fatal: not a git repository`: пісочниця не дає git створити `.git`, і голий `git init` у `mktemp -d`, без жодного файлу репозиторію, відмовляє так само. Далі — macOS без `sha256sum` і `/proc/loadavg`, без мережі та з `origin`, що не є локальним шляхом. Окремо лишалася розбіжність чисел у `docs/agents/gates.md` (`test_doc_numbers`) і знімків `test_goldens`; цих файлів зміни не торкалися. Набір писано під Linux-воркер, тож зелений він буває там. Того ж дня `scripts/doc_numbers.py` став зеленим разом із `test_doc_numbers` (59 тестів): червоні числа в `docs/agents/gates.md` і два вигадані `scripts/`-шляхи в цих знімках виправлено.
