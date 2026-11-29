# OnePlus 8 Pro у CI через Omarchy

Постійна ціль — OnePlus 8 Pro, USB serial `2e7073f4`, model `IN2023`,
product `OnePlus8Pro`, Android 14 / API 34. Усі п'ять чинних UI-сюїт
застосовні до цього API. Реєстр і перевірка непорожнього verdict спільні
з Poco; помилки окремої сюїти не можна приховати виключенням.

`device_ci.py` має лише два закриті профілі. `--target oneplus8pro` вимагає
саме цей serial, model, product і API 34; інша API відхиляється до інсталяції. Немає довільних expected-model чи
applicationId параметрів. APK manifest мусить мати `targetId=oneplus8pro`
та `com.slukhayka.audiobooks.ci.oneplus8pro`; test APK має суфікс `.test`.
Source SHA і hashes перевіряються до інсталяції. Actual APK manifests
перевіряються окремо від JSON claims: обидва package IDs, exact isolated
runner і instrumentation target — до signing та першої інсталяції.
Публічний device_ci.py має лише read-only preflight; install належить
provenance-verifying worker-у та внутрішній контрольованій acceptance.

Workflow `oneplus-device.yml` збирає APK тільки з перевіреного `main` після
Android-змін і через `workflow_dispatch`. Init script приймає лише закриті
`deviceCiTarget` значення. Artifact — `oneplus-ci-apks-RUN_ID`; worker
перевіряє його workflow ID, main ancestry та source SHA. PR або довільний
ref не виконується на Omarchy. Загального Actions runner немає.

## Ізоляція

- Пакет: `com.slukhayka.audiobooks.ci.oneplus8pro`.
- Signer, claims, reports і lock: `~/.local/state/slukhayka-oneplus-ci/`.
- Signer metadata `signer-target.json` прив'язує key до target і package;
  key іншого чи незаписаного target відхиляється до signing.
- Runtime: `~/.local/lib/slukhayka-oneplus-ci/`; config:
  `~/.config/slukhayka-oneplus-ci/config.json`.
- User units: `slukhayka-oneplus-ci.service` та `.timer`.
- GitHub context: `device/oneplus8pro`; receipts містять target і всі
  фактичні suite results/counts.

Poco config, key, units і докази збережені окремо; його timer залишається
вимкненим. Історія та SIM-умова — [poco-device-ci.md](poco-device-ci.md).

## Підготовка й перевірка

Read-only identity/boot/API preflight:

```sh
python3 scripts/device_ci.py --target oneplus8pro --serial 2e7073f4
```

Початкова фактична оцінка показала API 34, штатні `INJECT_EVENTS` і
`GRANT_RUNTIME_PERMISSIONS` для Android shell. No-op input завершився
exit 0 без виводу. Налаштування безпеки телефону не змінювалися.
На exact source `5127347c83861aaa965ee5ab61568f8388b2026e` віддалена
quiet/shared-lock збірка обох CI APK завершилася exit 0. На OnePlus
пройшли всі п'ять сюїт: accessibility tracer — 1 тест, audio — 1,
UI audit — 4, SettingsNavigation — 4, large text — 1. Разом 11 справжніх
тестів; жодних несумісних чи порожніх запусків. Після першого встановлення
надано тільки CI-пакету штатний POST_NOTIFICATIONS; security settings
OnePlus не змінювалися.

Другий signing job повторно використав той самий захищений OnePlus key
та certificate. Нормальне оновлення обох APK завершилося exit 0/Success.
Installed hashes збіглися з підписаними APK; firstInstallTime збережений,
lastUpdateTime оновився. Це локальний пристрійний доказ, а не hosted
workflow receipt: повний main build → pull-worker job ще попереду.

Локальний worker викликається з явно вибраним профілем:

```sh
python3 scripts/poco_ci_worker.py --target oneplus8pro --serial 2e7073f4 \
  --run-id RUN_ID --reports-dir ~/.local/state/slukhayka-oneplus-ci/reports
```

Історична назва Python-файлів збережена для попередньої неактивної Poco
інсталяції. Ціль, package, workflow, context, key і lock беруться з
закритого профілю; назва файла не обирає телефон.

Конфігурація — `scripts/systemd/slukhayka-oneplus-ci.example.json`.
`enabled=false`, `workflowId=0`, `publish=false` залишаються до незалежного
огляду, merge workflow, закріплення справжнього ID/baseline та першого
успішного trusted hosted-build → device → receipt job. Сам merge не
вмикає user timer. До цього ні service, ні timer запускати не слід.

Ручні перевірки після активації мають поважати той самий OnePlus device
lock і reservation. Поточний CI-пристрій не слід паралельно віддавати
іншим інструментованим запускам.

## Черга й журнал

За один tick береться найстаріший серед уже завершених придатних builds.
Після обробки новішого run його номер стає межею: старіші IDs вважаються
заміщеними, навіть якщо старіший build уперше завершився пізніше. Це
доріжка останніх придатних збірок main, а не обіцянка прогнати кожен історичний commit.
Для свідомої повторної перевірки потрібен новий hosted run ID.

Claim і завершений receipt записуються через file flush/fsync, atomic
replace і fsync каталогу. Receipt стає доступним для публікації лише
цілим файлом після цього запису. Якщо interruption лишив тільки temporary
receipt, незавершений claim блокує повторний UI job. Якщо завершений receipt
є, retry повторює тільки GitHub publication, без нової інсталяції чи тестів.

## Перевірка виправлень незалежного огляду

Runtime `75f3869d29929b17bc09f8f61bd1b20ff14ebdb0` повторно перевірено на
тих самих APK source `5127347c`: actual manifest checks виконані перед
signing та першою інсталяцією, усі п'ять сюїт знову дали 11 PASS. Після
цього другий signing/update обох APK завершився Success із тим самим
захищеним key/certificate, перевіреними installed hashes і збереженим
firstInstallTime. Final acceptance receipts записані атомарно.

115 script CI tests пройшли. Сім цільових мутацій — actual package,
runner/target, пропуск перевірки перед sign, пропуск перед install,
API pin, final receipt write та recovery sync — killed з нулем test errors
і exact rollback. Це локальний runtime/device доказ. Встановлена неактивна
копія лишається на `15ebed5b` до наступного огляду та окремого оновлення;
trusted hosted job і timer activation ще не виконані.

Фінальний durability delta окремо перевірено 117 host CI tests. Маркер
`publication.json` також має atomic write і повторну синхронізацію при
recovery. Каталоги journal roots і кожного run синхронізуються разом з
усіма батьківськими entries до зовнішніх ефектів. Fault injection показує:
перерваний temporary publication marker не повторює UI й не дублює commit
comment; відмова parent sync зупиняє роботу до зовнішніх викликів. Ці зміни
стосуються тільки file I/O; пристрійний guard proof лишається runtime75.
