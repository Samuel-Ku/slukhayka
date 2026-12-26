# Порядок у гілках — нічний звіт

Оновлено: 2026-12-26 08:49 UTC · гілок на origin: 100 · з них із PR: 62

## Що зроблено цієї ночі

Поглинутих гілок не було — видаляти нічого.

## Гілки без PR

| гілка | вік | останній коміт |
|---|---|---|
| `release/v1.3.10` | 107 дн. | docs(release): релізні нотатки v1.3.10 |
| `release/v1.3.9` | 107 дн. | docs(adr): ADR-0037 + спека 49 — відмова від аудіо джерела і мапування |
| `legal/bsl-1.1` | 101 дн. | docs(licensing): статус «відкладено» — лишаємо NewPipe, GPL чинна (#78 |
| `codex/media-library-ux` | 100 дн. | docs(ux): концепт медіатеки, читацьких полиць і друзів |
| `fix/scrub-author-narrator-names` | 97 дн. | fix(metadata): #964 — лікувати збережені імена автора й наратора |
| `codex/security-cloud-recovery` | 83 дн. | docs(security): уточнити залишок після живої атестації [skip ci] |
| `release/v1.5` | 82 дн. | fix(release): завантажувати E5-модель перед release-збіркою (#487) |
| `codex/issue-1119-search-completeness` | 81 дн. | fix(test): #948 — один WebView-jar на процес, а флейк детермінований |
| `codex/collective-real-app-trace` | 79 дн. | test(search): відрізнити недоступний SluhayUA від порожнього (#524) |
| `t1181-persist` | 65 дн. | Merge remote-tracking branch 'origin/main' into t1181-persist |
| `release/1.6` | 62 дн. | release: 1.6 — версія й нотатки |
| `release/1.6.1` | 61 дн. | release: 1.6.1 — повертає дані, які 1.6 сховав |
| `t1389-auto-1389` | 61 дн. | feat(i18n): польська, партія 3/3 — решта екранів і повернення локалі ( |
| `release/1.6.2` | 57 дн. | fix(release/1.6.2): порт фіксів заморозок і скрабу з main (#1591) (#15 |
| `codex/handoff-local-work-20261124` | 31 дн. | docs(handoff): зберегти stash та локальні знімки в одному архіві [skip |
| `codex/issue-620-sdk-provenance` | 31 дн. | wip: preserve local work for computer handoff |
| `codex/perf-art-edition-memo` | 31 дн. | docs(perf): уточнити формат сирих вимірів |
| `codex/perf-art-verification` | 31 дн. | docs(perf): зберегти повні текстові свідчення ART-прогонів |
| `codex/perf-completed-collection-index` | 31 дн. | perf(experiment): перевірити й відхилити індекс завершених колекцій |
| `codex/perf-search-merge` | 31 дн. | perf(search): повторно використати ключі творів під час злиття |

…і ще 18.

## Злиті PR, чиї гілки лишилися

- `codex/1825-recommendation-quality` — PR #1827 → t1796-local-recommendations: PR злито не в main (#1827 → t1796-local-recommendations), у main цих змін немає.
- `port-release-1.6.2-fixes` — PR #1594 → release/1.6.2: PR злито не в main (#1594 → release/1.6.2), у main цих змін немає.
- `t1416-swarm-doctor` — PR #1437 → main: PR #1437 злито в main, але гілка рухалася далі.

## Драфти без руху (≥ 14 днів)

Немає.

## Відкриті PR без руху (≥ 14 днів)

Немає.

## Що варто зробити

- `codex/1796-graph-acceptance-20261127` — PR немає, останній коміт 28 дн. тому. Відкрити PR або видалити гілку.
- `codex/1796-mac-acceptance-20261127` — PR немає, останній коміт 28 дн. тому. Відкрити PR або видалити гілку.
- `codex/1825-recommendation-quality` — PR злито не в main (#1827 → t1796-local-recommendations), у main цих змін немає. Перевірити, чи не загубилася робота.
- `codex/1825-verification-20261127` — PR немає, останній коміт 28 дн. тому. Відкрити PR або видалити гілку.
- `codex/1850-main-integration-20261129` — PR немає, останній коміт 27 дн. тому. Відкрити PR або видалити гілку.
- `codex/collective-real-app-trace` — PR немає, останній коміт 79 дн. тому. Відкрити PR або видалити гілку.
- `codex/handoff-local-work-20261124` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/issue-1119-search-completeness` — PR немає, останній коміт 81 дн. тому. Відкрити PR або видалити гілку.
- `codex/issue-620-sdk-provenance` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/media-library-ux` — PR немає, останній коміт 100 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-art-edition-memo` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-art-verification` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-completed-collection-index` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-search-merge` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-startup-profile` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-startup-replay` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-claimed-text` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-collections` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-edition` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-edition-memo` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-entities` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-hosts` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-key` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/perf-verification-strip-tags` — PR немає, останній коміт 31 дн. тому. Відкрити PR або видалити гілку.
- `codex/phone-main-signed-20261125` — PR немає, останній коміт 30 дн. тому. Відкрити PR або видалити гілку.
- `codex/phone-main-signed-20261126` — PR немає, останній коміт 29 дн. тому. Відкрити PR або видалити гілку.
- `codex/security-cloud-recovery` — PR немає, останній коміт 83 дн. тому. Відкрити PR або видалити гілку.
- `codex/uiux-wave2-fixes` — PR немає, останній коміт 29 дн. тому. Відкрити PR або видалити гілку.
- `fix/scrub-author-narrator-names` — PR немає, останній коміт 97 дн. тому. Відкрити PR або видалити гілку.
- `port-release-1.6.2-fixes` — PR злито не в main (#1594 → release/1.6.2), у main цих змін немає. Перевірити, чи не загубилася робота.
- `release/1.6` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/1.6.1` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/1.6.2` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/v1.3.10` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/v1.3.9` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `release/v1.5` — релізна лінія без тега v*, тому чистка її не чіпає. Або тег, або свідоме закриття.
- `t1181-persist` — PR немає, останній коміт 65 дн. тому. Відкрити PR або видалити гілку.
- `t1389-auto-1389` — PR немає, останній коміт 61 дн. тому. Відкрити PR або видалити гілку.
- `t1416-swarm-doctor` — PR #1437 злито в main, але гілка рухалася далі. Перевірити, чи не загубилася робота.

_(LLM не відповів — це детермінований перелік)_

---
Правила й пороги: `docs/runbooks/branch-hygiene.md`. Видаляються лише гілки, чий вміст доведено вже в `main`.
Прогін: https://github.com/Samuel-Ku/slukhayka/actions/runs/51923949558
