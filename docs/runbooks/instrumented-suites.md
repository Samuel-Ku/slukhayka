# Інструментовані сюїти: запуск і межа CI

Інструментовані тести живуть у `app/src/androidTest/` і виконуються лише на
пристрої або емуляторі. У CI біжить **шість сюїт цього набору**, як і локально. Gradle запускає кожен клас окремо. Решта класів
компілюється кожним прогоном і не виконується ніде. Це борг **#984**,
зафіксований списком у `InstrumentedCoverageGuardTest`: додати клас у прогін
можна лише явним рішенням, бо це ціна CI, а не код. Розширення з одного класу
до п'яти — #1017 (25.09), після того як пристрійна перевірка #852 зробила всі
п'ять зеленими.

Цей документ — як прогнати набір локально **однією командою**, як підняти
емулятор і на які граблі вже наступили.

## Коротко

```bash
scripts/run-instrumented-suites.sh          # шість сюїт, послідовно, по одному класу
scripts/run-instrumented-suites.sh com.slukhayka.audiobooks.accessibility.UiSurfaceAuditTest
```

Скрипт вимагає пристрій у стані `device`, ставить 3-button navigation і
вимикає анімації (як CI), жене класи по черзі й падає з ненульовим кодом,
якщо хоч один червоний. Логи — `/tmp/instrumented-<Class>.log` (каталог
перекривається `SLUKHAYKA_INSTRUMENTED_LOG_DIR`).

## Що саме бігає

| Клас | Що перевіряє |
|---|---|
| `accessibility.MainActivityAccessibilityTest` | вендорський Google ATF на реальному `MainActivity` + подорож accessibility-вузлами |
| `audio.AudioPlaybackEspressoTest` | бібліотека → тап по картці → сторінка книги → `isPlaying` за 3 с |
| `accessibility.UiSurfaceAuditTest` | 21 контрольована сцена × `fontScale` 1f і 2f: твірні розміри, перекриття, порожні стани |
| `accessibility.SettingsNavigationTest` | чотири корені × шестерня → налаштування → BACK; сім маршрутів кнопкою, dispatcher та системним Back; IME перед очищенням пошуку; повернення з підрозділу й сторінки колекцій; вихід із кореня |
| `accessibility.BottomBarLargeTextLayoutTest` | підписи нижнього бару при 200 % тексту (винесено із `SettingsNavigationTest`) |
| `accessibility.BookDetailRatingGestureTest` | незалежність улюбленого читця й оцінки начитки, оцінка після відпускання пальця та розгортання опису |

Перші чотири — це набір тікета **#852**; `BottomBarLargeTextLayoutTest`
з'явився, коли з'ясувалось, що двом тестам одного класу потрібні різні хости.

## Емулятор (перевірено 2026-09-22, API 35)

```bash
ls -l /dev/kvm                      # має існувати; режим 0666 достатній навіть без групи kvm
SDK=$HOME/android-sdk

"$SDK/cmdline-tools/latest/bin/avdmanager" create avd -n slukhayka-api35 \
  -k 'system-images;android-35;google_apis;x86_64' -d pixel_6

ANDROID_AVD_HOME=$HOME/.config/.android/avd \
ANDROID_SDK_ROOT=$SDK \
  "$SDK/emulator/emulator" -avd slukhayka-api35 \
  -no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -no-snapshot -no-metrics &

adb wait-for-device
adb shell getprop sys.boot_completed   # 1 — можна запускати
```

**`ANDROID_AVD_HOME` тут обов'язковий.** `avdmanager` кладе AVD у
`$XDG_CONFIG_HOME/.android/avd` (`~/.config/.android/avd`), а емулятор шукає
його в `$ANDROID_AVD_HOME`, `$ANDROID_SDK_HOME/avd` і `$HOME/.android/avd` —
без змінної він відповідає `Unknown AVD name`.

## Граблі, на які вже наступили

1. **Власне дерево тесту → контент-вільний хост.** `MainActivity` ставить
   контент у `onCreate`. Тест, який малює своє дерево поверх нього
   (`rule.activity.setContent` з `runOnUiThread`), не реєструє семантичного
   кореня — і кожен запит падає з `No compose hierarchies found in the app`.
   Таким тестам потрібен `TestHostActivity` (#766 A2) і `rule.setContent`
   (див. `UiSurfaceAuditTest`, `BottomBarLargeTextLayoutTest`).
2. **Дозволи.** Застосунок просить `POST_NOTIFICATIONS` на старті
   (`MainActivity.onCreate`). Без `GrantPermissionRule` системний діалог
   виходить на передній план, активність не досягає RESUMED — і Compose-кореня
   немає взагалі. Так падали `SettingsNavigationTest`, `LanguageFilterTest`,
   `RecommendationCoverFailureTest` і `SearchReturnNavigationTest` (усі — #766 A
   і #1024).

   **Симптом оманливий:** падає не з «немає дозволу», а з таймауту на
   очікуванні якогось тега (`Condition still not satisfied after 20000 ms`) або
   з `No compose hierarchies found`. Читається як «екран не завантажився» і
   легко заводить у хибний бік — я сам спершу вирішив, що стрічка не має
   живих даних.

   **Перевірка списком** (усі, хто стоїть на `MainActivity` і не мають правила):

   ```bash
   for f in app/src/androidTest/java/com/slukhayka/audiobooks/*/*.kt; do
     grep -q 'createAndroidComposeRule<MainActivity>' "$f" || continue
     grep -q GrantPermissionRule "$f" || echo "MISSING: $f"
   done
   ```

   `@Ignore`-«живі» тести (`Live*`) на капкан не натрапляють — вони
   пропускаються, тож чіпати їх не треба.
3. **`UiAutomation`.** Зовнішній демон `app_process` (mobilecli) тримає
   `UiAutomation` зайнятим, і тоді падає кожен інструментований тест:
   `adb shell pkill -f app_process` перед прогоном.
4. **Витяг Room-бази з пристрою — лише всі три файли разом.** Room працює в
   WAL-режимі, тож свіжі коміти лежать у `-wal`. Команда

   ```bash
   adb exec-out run-as <pkg> cat databases/read4_audiobook_database > snap.db
   ```

   дає **застарілий** знімок, а окремо дотягнутий `-wal` без `-shm` — ще й
   неконсистентний. Забирати треба всі три, одним заходом і **відразу після**
   знімка екрана, з яким порівнюєш:

   ```bash
   for f in read4_audiobook_database read4_audiobook_database-wal read4_audiobook_database-shm; do
     adb exec-out run-as <pkg> cat "databases/$f" > "snap.db${f#read4_audiobook_database}"
   done
   sqlite3 snap.db "select …"
   ```

   Ціна помилки — неіснуючий дефект у трекері: саме так народився #1020
   («рядок каже `Призупинено`, база каже `DOWNLOADING`»), який закрито як хибне
   спрацювання, коли знімок і екран узяли одночасно.

## Чому по одному класу

І CI, і скрипт женуть по класу — і тепер це не лише зручність. Кожен
gradle-виклик `:app:connectedDebugAndroidTest` — це окремий інструментований
прогін, а отже окрема база: `IsolatedDatabaseTestRunner` чистить scratch-файл
в `onCreate`. Один спільний прогін на всі класи змішав би фікстури —
`MainActivityAccessibilityTest` навмисно перезаписує базу, і сусідній клас
побачив би не свої дані.

Історична причина — «кілька класів перебивають `UiAutomation` одне одному» —
не підтвердилась (#957 показав, що зайнятий `UiAutomation` давав зовнішній
демон, а не сусідні класи), але послідовний запуск лишається: він дає
пофайловий вердикт і не змішує логи. Фільтр
`-Pandroid.testInstrumentationRunnerArguments.class=` приймає й `package=`, якщо
треба прогнати пакет цілком.

## Межа CI

П'ятірка вище біжить у ніжці `Accessibility journey (API 35)` — її жене
`.github/scripts/run-accessibility-test.sh` (той самий список класів, по
одному gradle-виклику на клас, `--no-daemon --max-workers=1`).

Щоб у CI почав бігати **новий** клас, треба **дві** правки в одному PR:

1. додати його в масив `suites` у `.github/scripts/run-accessibility-test.sh`;
2. прибрати його з `KNOWN_UNEXECUTED_BY_CI` і дописати в `EXECUTED_BY_CI`
   у `InstrumentedCoverageGuardTest`.

Guard навмисно валить збірку на новому класі, якого немає в жодному списку:
мовчазна поява «скомпільованого, але не запущеного» тесту — це та сама ілюзія
покриття, проти якої писався #984.
