# Порядок у гілках — нічний звіт

Оновлено: 2026-12-19 08:08 UTC · гілок на origin: 101 · з них із PR: 64

## Що зроблено цієї ночі

Поглинутих гілок не було — видаляти нічого.

## Гілки без PR

| гілка | вік | останній коміт |
|---|---|---|
| `release/v1.3.10` | 100 дн. | docs(release): релізні нотатки v1.3.10 |
| `release/v1.3.9` | 100 дн. | docs(adr): ADR-0037 + спека 49 — відмова від аудіо джерела і мапування |
| `legal/bsl-1.1` | 94 дн. | docs(licensing): статус «відкладено» — лишаємо NewPipe, GPL чинна (#78 |
| `codex/media-library-ux` | 93 дн. | docs(ux): концепт медіатеки, читацьких полиць і друзів |
| `fix/scrub-author-narrator-names` | 90 дн. | fix(metadata): #964 — лікувати збережені імена автора й наратора |
| `codex/security-cloud-recovery` | 76 дн. | docs(security): уточнити залишок після живої атестації [skip ci] |
| `release/v1.5` | 75 дн. | fix(release): завантажувати E5-модель перед release-збіркою (#487) |
| `codex/issue-1119-search-completeness` | 74 дн. | fix(test): #948 — один WebView-jar на процес, а флейк детермінований |
| `codex/collective-real-app-trace` | 72 дн. | test(search): відрізнити недоступний SluhayUA від порожнього (#524) |
| `t1181-persist` | 58 дн. | Merge remote-tracking branch 'origin/main' into t1181-persist |
| `release/1.6` | 55 дн. | release: 1.6 — версія й нотатки |
| `release/1.6.1` | 54 дн. | release: 1.6.1 — повертає дані, які 1.6 сховав |
| `t1389-auto-1389` | 54 дн. | feat(i18n): польська, партія 3/3 — решта екранів і повернення локалі ( |
| `release/1.6.2` | 50 дн. | fix(release/1.6.2): порт фіксів заморозок і скрабу з main (#1591) (#15 |
| `codex/handoff-local-work-20261124` | 24 дн. | docs(handoff): зберегти stash та локальні знімки в одному архіві [skip |
| `codex/issue-620-sdk-provenance` | 24 дн. | wip: preserve local work for computer handoff |
| `codex/perf-art-edition-memo` | 24 дн. | docs(perf): уточнити формат сирих вимірів |
| `codex/perf-art-verification` | 24 дн. | docs(perf): зберегти повні текстові свідчення ART-прогонів |
| `codex/perf-completed-collection-index` | 24 дн. | perf(experiment): перевірити й відхилити індекс завершених колекцій |
| `codex/perf-search-merge` | 24 дн. | perf(search): повторно використати ключі творів під час злиття |

…і ще 17.

## Злиті PR, чиї гілки лишилися

- `codex/1825-recommendation-quality` — PR #1827 → t1796-local-recommendations: PR злито не в main (#1827 → t1796-local-recommendations), у main цих змін немає.
- `port-release-1.6.2-fixes` — PR #1594 → release/1.6.2: PR злито не в main (#1594 → release/1.6.2), у main цих змін немає.
- `t1416-swarm-doctor` — PR #1437 → main: PR #1437 злито в main, але гілка рухалася далі.

## Драфти без руху (≥ 14 днів)

- #1929 `codex/factory-free-models-1928` — 15 дн.: Factory SDLC: допуск і перевірка безкоштовних моделей (#1928
- #1957 `codex/review-gate-receipts` — 14 дн.: feat(factory): зберігати квитанцію Review gate
- #1949 `codex/script-verification-baselines` — 15 дн.: fix(scripts): перевіряти Python і точні ревізії реєстру
- #1927 `t1926-factory-recovery` — 16 дн.: feat(factory): відновлення маршрутів, дашборд і ретро (#1926
- #1944 `t1942-factory-dispatcher-evals` — 15 дн.: Factory SDLC: офлайн-evals траєкторії Dispatcher
- #1945 `t1943-factory-project-profile` — 15 дн.: Factory SDLC: окремі профілі репозиторію і стану

## Відкриті PR без руху (≥ 14 днів)

- #1948 `codex/factory-ready-handoff` — 15 дн.: fix(factory): звіряти Ready, SHA й передачу резервації
- #1950 `codex/pr-snapshot-overlap` — 15 дн.: feat(agents): показувати перетини файлів у черзі PR
- #1901 `retro-agent-tooling` — 18 дн.: chore(agents): шість виправлень після retro — preflight, que
- #1905 `sdlc/slk-20261130-ec648c` — 18 дн.: chore(scripts): enforce mutation evidence for guards at revi
- #1934 `sdlc/slk-20261202-19b7c6` — 15 дн.: Factory SDLC: free-model mode pacing under quota (slk-202612
- #1941 `sdlc/slk-20261203-6d6c71` — 16 дн.: chore(scripts): enforce no hardcoded user home paths in comm

## Що варто зробити

- `codex/1796-graph-acceptance-20261127` — PR немає, останній коміт 21 дн. тому. Відкрити PR або видалити гілку.
- `codex/1796-mac-acceptance-20261127` — PR немає, останній коміт 21 дн. тому. Відкрити PR або видалити гілку.
- `codex/1825-recommendation-quality` — PR злито не в main (#1827 → t1796-local-recommendations), у main цих змін немає. Перевірити, чи не загубилася робота.
- `codex/1825-verification-20261127` — PR немає, останній коміт 21 дн. тому. Відкрити PR або видалити гілку.
- `codex/1850-main-integration-20261129` — PR немає, останній коміт 20 дн. тому. Відкрити PR або видалити гілку.
- `codex/collective-real-app-trace` — PR немає, останній коміт 72 дн. тому. Відкрити PR або видалити гілку.
- `codex/handoff-local-work-20261124` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/issue-1119-search-completeness` — PR немає, останній коміт 74 дн. тому. Відкрити PR або видалити гілку.
- `codex/issue-620-sdk-provenance` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/media-library-ux` — PR немає, останній коміт 93 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-art-edition-memo` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-art-verification` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-completed-collection-index` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-search-merge` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-startup-profile` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-startup-replay` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-claimed-text` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-collections` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-edition` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-edition-memo` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-entities` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-hosts` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-key` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-strip-tags` — PR немає, останній коміт 24 дн. тому. Відкрити PR або видалити гілку.
- `codex/phone-main-signed-20261125` — PR немає, останній коміт 23 дн. тому. Відкрити PR або видалити гілку.
- `codex/phone-main-signed-20261126` — PR немає, останній коміт 22 дн. тому. Відкрити PR або видалити гілку.
- `codex/security-cloud-recovery` — PR немає, останній коміт 76 дн. тому. Відкрити PR або видалити гілку.
- `codex/uiux-wave2-fixes` — PR немає, останній коміт 22 дн. тому. Відкрити PR або видалити гілку.
- `fix/scrub-author-narrator-names` — PR немає, останній коміт 90 дн. тому. Відкрити PR або видалити гілку.
- `port-release-1.6.2-fixes` — PR злито не в main (#1594 → release/1.6.2), у main цих змін немає. Перевірити, чи не загубилася робота.
- `release/1.6` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/1.6.1` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/1.6.2` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/v1.3.10` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/v1.3.9` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/v1.5` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `t1181-persist` — PR немає, останній коміт 58 дн. тому. Відкрити PR або видалити гілку.
- `t1389-auto-1389` — PR немає, останній коміт 54 дн. тому. Відкрити PR або видалити гілку.
- `t1416-swarm-doctor` — PR #1437 злито в main, але гілка рухалася далі. Перевірити, чи не загубилася робота.
- PR #1929 (codex/factory-free-models-1928) — драфт без руху 15 дн.. Оновити або закрити.
- PR #1957 (codex/review-gate-receipts) — драфт без руху 14 дн.. Оновити або закрити.
- PR #1949 (codex/script-verification-baselines) — драфт без руху 15 дн.. Оновити або закрити.
- PR #1927 (t1926-factory-recovery) — драфт без руху 16 дн.. Оновити або закрити.
- PR #1944 (t1942-factory-dispatcher-evals) — драфт без руху 15 дн.. Оновити або закрити.
- PR #1945 (t1943-factory-project-profile) — драфт без руху 15 дн.. Оновити або закрити.
- PR #1948 (codex/factory-ready-handoff) — без руху 15 дн.. Дотиснути або закрити.
- PR #1950 (codex/pr-snapshot-overlap) — без руху 15 дн.. Дотиснути або закрити.
- PR #1901 (retro-agent-tooling) — без руху 18 дн.. Дотиснути або закрити.
- PR #1905 (sdlc/slk-20261130-ec648c) — без руху 18 дн.. Дотиснути або закрити.
- PR #1934 (sdlc/slk-20261202-19b7c6) — без руху 15 дн.. Дотиснути або закрити.
- PR #1941 (sdlc/slk-20261203-6d6c71) — без руху 16 дн.. Дотиснути або закрити.

_(LLM не відповів — це детермінований перелік)_

---
Правила й пороги: `docs/runbooks/branch-hygiene.md`. Видаляються лише гілки, чий вміст доведено вже в `main`.
Прогін: https://github.com/Samuel-Ku/slukhayka/actions/runs/50463431470
