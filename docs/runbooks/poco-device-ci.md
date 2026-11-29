# Poco F3: збережена неактивна спроба CI

Це історія перевірки Poco F3, а не чинна інструкція запуску. Для постійного
CI обрано [OnePlus 8 Pro](oneplus-device-ci.md). Команди, workflow, init
script і конфігурацію для роботи бери з його runbook.

## Фактичні результати Poco

Poco доступний з Omarchy як `192.168.2.121:43045`, model `M2012K11AG`,
product `alioth`, Android API 33. Перша перевірка shell input повертала
`INJECT_EVENTS`, надання дозволів — `GRANT_RUNTIME_PERMISSIONS`.

Штатний UHID-контролер через офіційний pinned scrcpy v5.0.1 дозволив
підтвердити встановлення окремих `.ci.pocof3` app і test APK та сповіщення.
Перевірялися source/hash, package IDs, runner/target і підпис. Тимчасові
процеси, jar і forwards прибрані; прапорець запам'ятовування не змінювався.

На exact APK source `293f8a37ab949b0559c59ba7fe92074e949c9ce4`:

- AudioPlaybackEspressoTest — 1 PASS;
- UiSurfaceAuditTest — 4 PASS;
- BottomBarLargeTextLayoutTest — 1 PASS;
- SettingsNavigationTest — 4 справжні FAIL: три INJECT_EVENTS exceptions
  і keyboard-back timeout;
- MainActivityAccessibilityTest — чинний minSdk34, тому не застосовний
  до API33. Raw `OK (0 tests)` відхилено, це не PASS.

Після окремого дозволу користувача пройдено три штатні інформаційні
попередження USB debugging (Security settings). MIUI показав
`Insert your SIM card` і повернув перемикач у OFF. Збережено transient
ON/toast, наступний XML checked=false та пізніший screenshot OFF.
На SIM-умові зупинилися, авторизацію не обходили.

Два signing jobs використали той самий захищений Poco CI key/certificate.
Повторне нормальне оновлення app повернуло `Success` без нового діалогу;
installed APK hash і package timestamps перевірено. Одноразовий UI wrapper
повернув exit1, бо чекав відсутній діалог. Його false-negative збережено
окремо від фактичного install success. Повторного кліку не було.

## Що лишилося встановленим

На Omarchy збережені перевірені байти `ebd702c5` у
`~/.local/lib/slukhayka-poco-ci/`, config у
`~/.config/slukhayka-poco-ci/config.json`, окремий key/state/lock у
`~/.local/state/slukhayka-poco-ci/` та user units `slukhayka-poco-ci.*`.
Config має `enabled=false`, `workflowId=0`, `publish=false`; timer
**disabled/inactive**, service **inactive**. Автоматичних jobs не було.
Ці байти й результати не переписуються під OnePlus.

Перший Poco-only workflow та init script були частиною підготовчої
доріжки й не є чинними шляхами запуску. Назви `poco_ci_worker.py` і
`poco_ci_watch.py` збережено для сумісності; у поточній реалізації телефон,
package, key, workflow, context і lock обирає закритий профіль.

Poco не довів готовність до повного CI: системна навігація лишилася з
реальними failures, а API34 tracer на цьому API не застосовний. Успішні
окремі сюїти й одноразовий UHID provisioning не видаються за готовий CI.
