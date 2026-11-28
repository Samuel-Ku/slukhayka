# Poco F3 у CI

Це доріжка автоматичних UI-перевірок на Poco F3 (API 33). Реєстр містить
п'ять наявних сюїт; чотири застосовні на API 33. Основний API 35 emulator
job лишається у CI.

GitHub-hosted runner збирає APK після Android-змін у перевіреному `main`
і на ручний `workflow_dispatch`. Фіксований
pull-worker на Omarchy перевіряє походження build-а, бере готові APK і
запускає їх на Poco. Загальний self-hosted Actions runner не потрібен:
на Omarchy не виконується checkout чи скрипт із PR або artifact-а.

## Фактична готовність

На 2026-11-28 Poco доступний з Omarchy як `192.168.2.121:43045`,
`M2012K11AG` / `alioth`, API 33. Телефон заряджається. Wireless ADB port
може змінитися; serial задається явно, модель перевіряється кожним запуском.
OnePlus 8 Pro відведений під поточні перевірки функціональності.

**Автоматичний CI ще не активований.** Початкова перевірка shell input
повертала `INJECT_EVENTS`, а надання дозволів — `GRANT_RUNTIME_PERMISSIONS`.
Штатний UHID-контролер дозволив підтвердити інсталяцію окремих CI APK і
сповіщення без фізичних натискань. На точному `293f8a37` три сюїти пройшли
шість тестів; `SettingsNavigationTest` мав чотири справжні помилки системного
вводу. `MainActivityAccessibilityTest` має чинний `minSdkVersion=34`, тому
на API 33 повернув нуль тестів. Це не PASS і не причина пропустити помилки
інших сюїт. Результати першої перевірки збережені окремо.

Після окремого дозволу користувача пройдено штатні три попередження
`USB debugging (Security settings)`. MIUI показав `Insert your SIM card` і
повернув перемикач у OFF. На цій умові зупинилися: авторизацію не обходили,
інших security settings не змінювали. Поки цей стан не зміниться штатно,
системні жестові перевірки лишаються справжнім blocker-ом.

GitHub API показав нуль repository runners; їхня реєстрація для цієї схеми
не потрібна. Без справжнього зеленого device receipt CI не вважається готовим.

Після локального огляду байти `ebd702c5` встановлено на Omarchy у
`~/.local/lib/slukhayka-poco-ci/`; `version.json` містить source commit і
SHA-256 кожного файла. Конфігурація у
`~/.config/slukhayka-poco-ci/config.json`: `enabled=false`, `workflowId=0`,
`publish=false`. User units встановлені й перевірені через
`systemd-analyze --user verify`, але timer disabled/inactive, service inactive.
LastTrigger та ExecMainStartTimestamp порожні: запуску служб не було.
Виконано лише `daemon-reload` і readiness-команду встановленого watcher-а;
вона теж повернула exit 2 з MIUI `INJECT_EVENTS`. Вхідні staging-копії прибрані.

## Readiness без інсталяцій

На Omarchy потрібні Python 3.11+, `adb` і вже авторизований Poco:

```sh
python3 scripts/device_ci.py --serial 192.168.2.121:43045
```

Скрипт бере неблокуючий lock
`~/.local/state/slukhayka-poco-ci/device.lock`, спільний для SSH і systemd, перевіряє ADB state, модель, product, завантаження та Android API без
подій вводу. Неправильна модель чи непідтримуваний API зупиняють його до
інсталяції. Shell input no-op є окремою діагностикою системних жестів,
а не доказом готовності всіх UI-тестів. Таймаути команд обмежені.

Готовність також потребує штатної unattended-інсталяції CI-пакета,
наявного `POST_NOTIFICATIONS` і зеленого запуску всіх застосовних сюїт.
На API 33 tracer з вимогою API 34 записується в `incompatibleSuites` з причиною;
`SettingsNavigationTest` залишається обов'язковим. `suite-results.json` містить
кожен фактичний результат і кількість тестів. Нуль тестів не приймається.
Наявність `device` в `adb devices` цього не доводить. Доки штатне
provisioning не дозволяє ці дії без людини, device jobs не виконуються.

## Один CI job

1. Після незалежного огляду й merge workflow запусти **Poco F3 device CI**
   вручну з `main`. Інший ref відхиляється до checkout. Скопіюй run ID.
   Цей job лише збирає APK; його зелений колір не є результатом Poco.
2. На Omarchy використай перевірену локальну копію `device_ci.py` та
   `poco_ci_worker.py` з того самого схваленого main. Worker не оновлює
   себе з artifact-а й не виконує завантажений код. Передавай йому лише ID:

   ```sh
   python3 scripts/poco_ci_worker.py \
     --run-id RUN_ID \
     --serial 192.168.2.121:43045 \
     --reports-dir /tmp/slukhayka-poco-ci
   ```

3. Worker вимагає завершений успішний `push` чи `workflow_dispatch` саме
   `poco-device.yml`, того самого repository та `main`. GitHub compare API
   має підтвердити, що SHA build-а є предком поточного `main` або ним самим.
   Перед інсталяцією перевіряються source SHA й SHA-256 обох APK.
4. Результат — `receipt.json`, `source.json` і окремі логи у
   `<reports-dir>/<run-id>/`. Наявний каталог не перезаписується: повтор
   потребує явної перевірки попереднього результату й іншого reports-dir.
5. За потреби додай `--publish`: через **наявний** `gh`-доступ worker
   публікує commit comment із source SHA, hosted run URL і хвостами логів,
   та commit status `device/poco-f3`, що посилається на цей receipt.
   Без прапорця немає записів у GitHub. Нові токени чи secrets скрипт не
   встановлює. Якщо чинний доступ не дозволяє comment/status write,
   локальний receipt лишається для координатора; запис не вважається успішним.

При автоматичному виклику координатор передає worker-у run ID тією самою
командою після завершення hosted job. Постійний GitHub runner чи відкритий
мережевий listener на Omarchy не потрібні. Реальна активація й перший
успішний job ще попереду: саме реальний device receipt, а не read-only
preflight, має підтвердити всі застосовні сюїти.
Підготовлені `poco_ci_watch.py`, user-systemd service і timer. Вони ще не
активні. Timer можна вмикати лише після першого справжнього зеленого device
job і merge перевіреного workflow.


## Автоматичне опитування через Omarchy

`poco_ci_watch.py` — один обмежений tick, а не загальний Actions runner.
Кожен tick виконує щонайбільше один найстаріший непройдений main build.
Приймаються тільки `push` і `workflow_dispatch` успішного закріпленого
workflow ID. Source SHA ще раз перевіряється через main ancestry та APK
manifest. PR events, інші workflows/repositories і довільні refs відхиляються.

Конфігурація — `scripts/systemd/slukhayka-poco-ci.example.json`. Для активації
потрібно зберегти її як `~/.config/slukhayka-poco-ci/config.json`:

- `enabled`: лишається `false`, доки всі activation gates нижче не виконані;
- `serial`: актуальна адреса саме Poco F3;
- `workflowId`: справжній позитивний ID workflow після merge, отриманий через
  `gh api repos/Samuel-Ku/slukhayka/actions/workflows/poco-device.yml`;
- `baselineRunId`: погоджена нижня межа; старі run IDs не відтворюються;
- `stateDir`: постійна тека signer, attempts і reports;
- `publish`: дозволяє автоматичні receipt/status writes через чинний `gh`.

Прапорець `--check` не читає чергу й не запускає CI jobs, навіть коли
конфігурація disabled. Він перевіряє тільки ідентичність, boot та API Poco; це не пристрійний job:

```sh
python3 scripts/poco_ci_watch.py   --config scripts/systemd/slukhayka-poco-ci.example.json --check
```

Автоматичний worker тримає той самий lock, що й ручний. Перед виконанням
він зберігає `attempts/<run-id>.json`. Після завершення лишаються receipt і
стан complete. Повторний tick не запускає UI для цього run ID знову. Після
обриву без receipt наступний tick зупиняється з точним incomplete-attempt
blocker, а не вгадує, чи можна повторити інсталяцію. Координатор спершу
перевіряє attempt, Android-процес і наявні логи; для свідомого повтору
створює новий hosted run або явно розв'язує незавершений локальний стан.
Claim flush/fsync виконується перед atomic replace, потім синхронізується
каталог. Невдалий fsync зупиняє job до запуску worker-а. State-каталоги
попередньо створені й синхронізовані під час неактивного встановлення.

Якщо збережений device receipt уже є, але GitHub write перервався, наступний
tick повторює лише публікацію. Телефон і UI не запускаються повторно.
Comment знаходиться за run marker та поточним автором; інший receipt із
тим самим marker не підміняє докази. Закінчена publication також зберігається
локально, щоб не надсилати її щохвилини.

Черга сканується сторінками по 100 runs, щонайбільше 10 сторінок за tick.
Завершені claims просувають збережену межу, тож уже оброблена історія не
вичерпує scan budget. Якщо до цієї межі черга не дійшла, це явний backlog
blocker, а не мовчазне відкидання старих jobs. Старий hosted run ID після
цієї межі автоматично не відтворюється; для свідомого повтору потрібен
новий dispatch/run ID. Неуспішний hosted build не дає device job.

Service запускає тільки три фіксовані локальні Python-файли з
`~/.local/lib/slukhayka-poco-ci/`. Він не оновлює їх із main чи artifact-а.
Оновлення цих файлів — окрема перевірена установка. Готові unit files:

```text
scripts/systemd/slukhayka-poco-ci.service
scripts/systemd/slukhayka-poco-ci.timer
```

Встановлення копіює їх у `~/.config/systemd/user/`, без перезапису інших
служб і без credentials. Timer має 60-секундну паузу після завершення job,
тому не накладає ticks; service має 90-хвилинну верхню межу. SIGTERM дає
інструментації штатний cleanup власного CI-пакета, а attempt лишається
видимим для перевірки. User-manager має бути активним; системні налаштування
linger цей рецепт не змінює.

**Активація ще не виконана.** Потрібні незалежний огляд/merge workflow,
зафіксований реальний workflow ID та baseline, штатний зелений preflight,
усі п'ять справжніх UI-сюїт і перевірена публікація receipt. Лише після цього
конфігурація стає enabled і виконується:

```sh
systemctl --user daemon-reload
systemctl --user enable --now slukhayka-poco-ci.timer
```

Це рецепт наступного етапу, не твердження, що timer уже ввімкнений.

## Дані й межі

`.github/gradle/poco-ci.init.gradle` задає окремий applicationId
`com.slukhayka.audiobooks.ci.pocof3` і відповідний test package. Hosted job
читає package name обох готових APK через `aapt2` перед публікацією.
Звичайні `.debug` і release не замінюються.
`IsolatedDatabaseTestRunner` використовує окрему scratch-базу.

Hosted AGP debug key не є стабільним між свіжими runner-ами. Тому після
перевірки походження worker перепідписує **обидва** APK одним локальним
CI-only ключем. Він створюється один раз у
`~/.local/state/slukhayka-poco-ci/debug.keystore` і повторно використовується.
Потрібні `keytool` і Android build-tools 36.0.0; на Omarchy вони наявні.
`ANDROID_HOME` або `SLUKHAYKA_CI_APKSIGNER` задають шлях до інструмента.
Це окремий debug signer зі стандартним debug password, не ключ продукту.
Його не копіюють у репозиторій, APK artifact чи GitHub secrets.
Збережи signer при перенесенні worker-а: якщо CI-пакет уже встановлений,
а локальний ключ загублено, worker відмовляє до генерації іншого ключа.
Uninstall як спосіб виправити підпис не використовується.

Receipt записує вихідні й перепідписані APK hashes та публічний SHA-256
сертифіката. При перевірці пакування два послідовні signing jobs на Omarchy
перепідписали обидва наявні тестові APK тим самим незміненим тимчасовим
ключем; `apksigner verify` підтвердив підпис. На телефоні прочитано лише наявність CI-пакета; інсталяцій чи
інструментації в цьому proof немає. Це не доказ проходження device suites.

Пристрійний скрипт не збирає код, не робить uninstall, не перезапускає ADB
server і не змінює налаштування телефону. Анімації й navigation mode також
не перемикаються: це перевірка OEM-пристрою, не точна копія емулятора.
Усі ADB-команди мають явний `-s`. Після таймауту інструментації скрипт
зупиняє лише свій CI-пакет.

Виконуються ті самі п'ять класів, що у
`scripts/run-instrumented-suites.sh`. Кожен має окремий запуск і свіжу
scratch-базу. Порожній набір, crash, незавершена інструментація і
`FAILURES!!!` не стають зеленими через код виходу ADB 0. Загальний logcat
і скриншоти інших застосунків не збираються.

Host-тести перевіряють guard-и й відбір build-а; вони не доводять, що
телефон запускає UI. Потрібен справжній receipt зі всіх п'яти сюїт.

[GitHub застерігає від загальних self-hosted runners на public repository](https://docs.github.com/en/actions/how-tos/manage-runners/self-hosted-runners/add-runners).
Тут цю межу тримає pull-worker: він приймає лише готовий перевірений main
build і не виконує довільних Actions jobs на Omarchy.

## Підтвердження інсталяції MIUI

Окремі встановлення CI app і test APK пройдені стандартною UHID-мишею
через офіційний scrcpy server v5.0.1. Перевірялися модель, source SHA,
ідентифікатори й підпис APK, точна системна activity, активна кнопка
«Zainstaluj» та незмінений прапорець запам'ятовування. Тимчасові jar,
процеси й forwards прибрані. Ці одноразові provisioning-скрипти не є
частиною встановленого worker-а.

Повторне підписування з тим самим постійним CI key дало той самий
certificate та SHA-256 APK. Нормальне оновлення встановленої CI app
повернуло `Success` без нового MIUI діалогу. Допоміжний контролер повернув
exit 1, бо чекав цей діалог; цей false-negative збережено окремо від
фактичного встановлення, яке додатково перевірено за installed APK hash
і package timestamps. Повторного кліку не було.

Постійний UHID installer не реалізований у цьому PR. Поточному оновленню
він не знадобився; якщо після іншого штатного стану MIUI знову запитає
підтвердження, worker має зупинитися. Окремий контролер вимагатиме pinned
server і descriptor, єдиного device lock, точних CI/UI guards та обмеженого cleanup.
Не можна видавати одноразове встановлення чи read-only preflight за
доказ повного автоматичного device job. Timer лишається вимкненим.

## Поточна CI-ціль

Для постійного CI обрано [OnePlus 8 Pro](oneplus-device-ci.md), який має
API 34 та штатні debugger permissions. Цей Poco лишається неактивним;
його попередні результати й SIM-умова не переписуються.
