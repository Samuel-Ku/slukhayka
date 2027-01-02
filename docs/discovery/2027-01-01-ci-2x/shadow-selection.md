# Етап 2: тіньовий вибір JVM-тестів

План: `docs/discovery/2027-01-01-ci-2x/README.md` (етап 2). База коду — `origin/main` на момент передачі, `1cd3dea0926c2fa8aa1e5eedf97e40708815b9d5`. Це тіньовий, а не merge verdict: звіт не запускає тести, не змінює чинних перевірок і не блокує merge.

## Що додано

- `scripts/ci_test_selection_shadow.py` — офлайн `report` на наявних артефактах і `resolve` для прив’язки до exact base/head/merge SHA та run/attempt з job log штатного Pure JVM.
- `scripts/test_partitions.py` — консервативний повний fallback для Android-входів, які вже тримає `classify` у `ci.yml`: `app/src/androidTest/`, `app/src/test/resources/`, `web/src/worker/`, `scripts/e5-assets.sh`, `scripts/e5-assets.sha256`. Поведінка решти шляхів і всіх чинних перевірок не змінена.
- `.github/workflows/test-selection-shadow.yml` — окремий report-only workflow (`workflow_run` для CI на PR і `workflow_dispatch` за run-id). Він не має `pull_request`/`push` тригера, не додає PR-чека, має лише `contents: read` та `actions: read`, не викликає Gradle й не запускає Android-набір удруге. `ci.yml` не змінено.
- `scripts/tests/test_ci_test_selection_shadow.py` (15 тестів) і два нові тести в `scripts/tests/test_test_partitions.py`: Gradle/CI/схема БД/спільні фікстури/невідомий шлях, перейменування, падіння в межах і поза виборкою, відсутні/неповні/неоднозначні XML, розбіжність ревізій, zip-артефакти, resolve job log, контракт workflow.

Автоматичний звіт бере лише першу спробу. Назви JUnit-артефактів
прив’язані до прогону, і в них немає номера спроби. Якщо під час
завантаження почався повтор, звіт позначає докази як неповні.

## Межі й контракт

- План будується з `git diff --no-renames base..merge` і виклику чинного `scripts/test_partitions.py select`; перейменування лишає обидва шляхи, тож старий Android-шлях не зникає.
- `report` перевіряє, що checkout стоїть на `merge`, а merge-коміт має батьків `[base, head]`; розбіжність ревізій, брудне дерево або невідповідність артефакту класу/шляху дають `unknown` (код 2), а не зелений результат. `unknown` означає повний fallback.
- Артефакти GitHub не містять усередині SHA ревізії. Тому production `resolve` читає штатний job log Pure JVM (`+<merge>:refs/remotes/pull/<n>/merge` і `HEAD is now at … Merge <head> into <base>`) і звіряє head із `run.head_sha`; офлайн `report` довіряє виклику, що `--artifacts` походять із переданих `--run-id`/`--run-attempt`, але сам перевіряє ревізію й батьків merge-коміту. Не-Android прогін `resolve` позначає `applicable=false`, а не зеленим звітом.
- Покриття доказів — лише JVM JUnit XML десяти штатних `test-results-*` артефактів. Lint, R8, API 35, Kover, web, script-tests, підписання й merge gate лишаються чинними окремими перевірками; їхні падіння не приховуються виборкою JVM і не рахуються збоями поза виборкою.
- Свіжий `workflow_run` workflow не з’являється як PR-чек (він виконується в контексті default branch), тому `scripts/merge-pr.sh` не бачить його як новий чек; навіть його `report`-крок навмисно завершує job успішно, а результат (`matches`/`missed-failure`/`unknown`) лишає в JSON-артефакті й summary. Це не змінює merge verdict.

## Перевірка на наявних артефактах PR

Вибірка: усі 5 завершених перших спроб PR-прогонів CI з висновком `failure` (скасовані не входили) і повними 10 артефактами `test-results-*` в доступній історії Actions + 15 останніх різних успішних PR із першою спробою й повними 10 артефактами. Разом 20 різних PR, 20 прогонів (усі `run_attempt=1`): 15 success і 5 failure. Нові повні CI-прогони не створювалися; використані наявні артефакти.

- Оброблено 18,304 XML-звітів класів (18 304); очікувані й спостережені класи збіглися в кожному прогоні.
- Результати: 20/20 `matches`; 0 збоїв JVM поза виборкою; 2 збої JVM у виборці; 0 невідомих доказів; 0 розбіжностей ревізій.
- План: 14/20 повний fallback (9 — `shared infrastructure changed`, 5 — `unmapped changed path`), 6/20 вузькі. Вузькі вибірки: 1, 582, 266, 1, 202, 201 клас (разом 1 253 клас-вибори).
- Час побудови плану: min 202.385 ms, медіана 207.236 ms, max 242.676 ms (diff + один виклик `test_partitions.py select`).

| run | PR | гілка | висновок | base | head | merge | план | вибрано | XML | збої |
|---:|---:|---|---|---|---|---|---|---:|---:|---|
| 53218011441 | #2351 | `t3/android-ci-timing-report-1-main` | success | `1cd3dea0` | `4770121d` | `aa830a53` | full: unmapped (unmapped changed path) | 921 | 921/921 | 0 |
| 53172012010 | #2349 | `t968-catalog-anchor` | success | `bc8d9680` | `25c13073` | `d80bd6cb` | full: unmapped (unmapped changed path) | 921 | 921/921 | 0 |
| 53082835715 | #2285 | `t3/oneplus-saf-grant-revocation-test` | success | `859fc380` | `b114b283` | `b186f175` | full: shared (shared infrastructure changed) | 921 | 921/921 | 0 |
| 53057824155 | #2284 | `t3/saf-grant-loss-recovery` | success | `0831fcf2` | `632e9210` | `c33b1e20` | narrow (matched changed logical modules) | 1 | 921/921 | 0 |
| 53031587751 | #2282 | `ci/router-jvm-pin-head` | success | `80262aff` | `404eeba3` | `d4b200ff` | full: shared (shared infrastructure changed) | 919 | 919/919 | 0 |
| 53031571051 | #2281 | `ci/router-jvm-live-proof` | success | `80262aff` | `8b3df1fd` | `96fafde4` | full: shared (shared infrastructure changed) | 919 | 919/919 | 0 |
| 53024717892 | #2280 | `t3/refresh-queued-local-source` | success | `23b7ac62` | `4c34a760` | `024ade58` | narrow (matched changed logical modules) | 582 | 919/919 | 0 |
| 53020239243 | #2243 | `ci/router-v5-integration` | success | `252a113d` | `f8bd68f1` | `8ad6bc8e` | full: shared (shared infrastructure changed) | 917 | 917/917 | 0 |
| 52994370659 | #2252 | `t3/osv-scanner` | success | `4d8e791d` | `74e38a17` | `4203626d` | full: shared (shared infrastructure changed) | 917 | 917/917 | 0 |
| 52979630727 | #2255 | `t3/preserve-manual-pause-focus` | success | `63c540c1` | `b08f1ce0` | `a518251d` | full: unmapped (unmapped changed path) | 914 | 914/914 | 0 |
| 52977667127 | #2254 | `t3/wifi-next-chapter-download` | success | `63c540c1` | `21e3cb98` | `b507e309` | full: unmapped (unmapped changed path) | 917 | 917/917 | 0 |
| 52971571458 | #2253 | `ci/router-evidence-probe` | success | `dacf8c5e` | `37eec9fe` | `bd9be41b` | full: shared (shared infrastructure changed) | 914 | 914/914 | 0 |
| 52950850615 | #2250 | `t3/book-duration-remaining-time` | success | `8ecf6f88` | `7ab0aa1f` | `4cc3c631` | narrow (matched changed logical modules) | 266 | 913/913 | 0 |
| 52949633833 | #2249 | `t3/library-filtered-device-host` | success | `497232ad` | `101dd1f0` | `5d097fd0` | full: shared (shared infrastructure changed) | 912 | 912/912 | 0 |
| 52944305790 | #2248 | `t3/android-tab-navigation-tests` | success | `2dc0a5ab` | `3f24bbee` | `d59241ab` | narrow (matched changed logical modules) | 1 | 912/912 | 0 |
| 52928930696 | #2239 | `fix/book-detail-transparent-toolbar` | failure | `be74d14c` | `458e08df` | `7ebc5928` | full: shared (shared infrastructure changed) | 912 | 912/912 | 0 |
| 52857133844 | #2236 | `t3/settings-scroll-end-resize` | failure | `0b9a465a` | `63b89d04` | `2e09359c` | narrow (matched changed logical modules) | 202 | 911/911 | у виборці: WorkFeedFilterWiringTest.tapping_a_genre_chip_keeps_matching_books_visible |
| 52830075031 | #2232 | `t3/person-catalogue-focus-return` | failure | `0ad24eff` | `bd370682` | `c7c1a02f` | narrow (matched changed logical modules) | 201 | 910/910 | 0 |
| 52784402974 | #2206 | `fix/audit-critical-high` | failure | `be3bb31d` | `66527bf8` | `b31c2bbb` | full: shared (shared infrastructure changed) | 909 | 909/909 | у виборці: HomeCatalogPartialStatusTest.deferredZeroHitCatalogShowsVisiblePartialStatusAndRetryThatCompletes |
| 52779822833 | #2229 | `agent/onboarding-redesign` | failure | `dc3e0a85` | `0fa2d91e` | `5174a7fc` | full: unmapped (unmapped changed path) | 905 | 905/905 | 0 |

Повні base/head/merge SHA, run/attempt, змінені шляхи й класифікація збоїв — у `shadow-selection-sample.json`.

### Розбір падінь

- **PR #2236 / run 52857133844** — JUnit-падіння `WorkFeedFilterWiringTest.tapping_a_genre_chip_keeps_matching_books_visible` (`ComposeTimeoutException`). План вузький (202 класи) і містить цей клас у виборці (`failIn=1`, `failOut=0`). Не пропущене.
- **PR #2206 / run 52784402974** — JUnit-падіння `HomeCatalogPartialStatusTest.deferredZeroHitCatalogShowsVisiblePartialStatusAndRetryThatCompletes` (`ComposeTimeoutException`). План повний fallback (`shared infrastructure changed`: змінені `.github/workflows/*`, `app/build.gradle.kts`, схема БД), тому клас у виборці (`failIn=1`, `failOut=0`). Не пропущене.
- **PR #2239 / run 52928930696** — впала нога Compose + Roborazzi на snapshot gate (`snapshot gate: a fresh record differs from the committed goldens`), не JVM-тест; усі JUnit XML зелені. Чинний snapshot gate збережений і не входить до JVM-вибірки.
- **PR #2232 / run 52830075031** — впала API 35 accessibility journey (`connectedDebugAndroidTest`: 1 of 6 suite(s) failed, дві спроби), JUnit XML усі зелені. API 35 — чинна окрема перевірка; швидкий JVM-режим її не вимикає.
- **PR #2229 / run 52779822833** — впала Kover aggregate gate (`compileReleaseKotlin`/`compileMinifiedDebugKotlin`: `OutOfMemoryError: Java heap space`), JUnit XML усі зелені. Kover — чинна окрема перевірка; вибірка JVM її не підмінює.
- **PR #2206 / run 52784402974** також має падіння API 35 (окрема чинна перевірка, не JVM XML); його JUnit-падіння вже включене планом вище.

Жодного видимого JUnit-падіння поза виборкою в 20 PR немає; отже, непояснених падінь поза виборкою й блокерів увімкнення швидкого режиму за цим доказом немає. Названі межі: висока частка повного fallback (14/20) обмежує виграш, але не правильність; production-прив’язка тримається на штатному job log Pure JVM, тож зміна його формату має дати відмову/`unknown`, а не зелений звіт.

## Команди перевірки

```sh
python3 -m unittest scripts.tests.test_ci_test_selection_shadow scripts.tests.test_test_partitions
python3 scripts/test_partitions.py --root . select --changed-file <path>
# офлайн-звіт на завантажених артефактах:
gh run download <run-id> --repo Samuel-Ku/slukhayka --pattern "test-results-*" --dir /tmp/artifacts
python3 scripts/ci_test_selection_shadow.py resolve --run-id <run-id>
git fetch --no-tags origin <base> <head> <merge>
git worktree add --detach /tmp/merge-tree <merge>
python3 scripts/ci_test_selection_shadow.py report --root /tmp/merge-tree --artifacts /tmp/artifacts \
  --base-sha <base> --head-sha <head> --merge-sha <merge> --run-id <run-id> --run-attempt <attempt> \
  --output /tmp/shadow-report.json --summary /tmp/shadow-summary.md
```

На цій macOS-копії повний `scripts/tests` має середовищні падіння (немає
`/proc/loadavg`, `sha256sum`, обмеження sandbox на `.git`), не пов'язані з цим
дифом; цільові набори нижче зелені, зокрема `test_fixture_environments`.

## Мутації

П'ять мутацій через `scripts/mutate.sh --python` на чистому дереві; усі
`killed` (записи — у `.mutations/runs.jsonl`, патчі — `.mutations/patches/`,
обидва git-ignored; тіло мутацій нижче):

| мутація | ціль | вердикт | деталь |
|---|---|---|---|
| `shadow-drop-no-renames` — прибрати `--no-renames` з diff | `test_ci_test_selection_shadow.PlanAndFailureTest` | killed | 5 тестів, 1 fail (перейменування) |
| `shadow-miss-outside-failure` — усі збої вважати вибраними | `test_ci_test_selection_shadow.PlanAndFailureTest` | killed | 5 тестів, 1 fail (збій поза виборкою) |
| `shadow-accept-incomplete-evidence` — невідомі докази приймати за `matches` | `test_ci_test_selection_shadow.EvidenceCompletenessTest` | killed | 6 тестів, 15 fails (усі випадки неповних/неоднозначних доказів) |
| `shadow-skip-head-revision-check` — не звіряти HEAD checkout із merge SHA | `test_ci_test_selection_shadow.EvidenceCompletenessTest` | killed | 6 тестів, 1 fail (розбіжність ревізій) |
| `selector-drop-worker-fixture` — прибрати `web/src/worker/` зі спільних входів | `test_test_partitions.TestPartitionsCliTest` | killed | 29 тестів, 1 fail (shared input) |

Патчі застосовувалися до дерева з цим кодом і відкотилися з однаковим
sha256; після мутацій змінено лише тестову фікстуру (прибрано shebang із
даних) і цей звіт.
