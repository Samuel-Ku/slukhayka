# Перевірка Web у браузері

| Функція | Сценарій | Що має відбутися | Доказ |
| --- | --- | --- | --- |
| Пошук в Огляді | `catalog-search-focus` | Escape і кнопка закриття повертають фокус на «Пошук». Tab із порожнього поля закриває пошук і залишає фокус поза кнопкою. | `qa-report.json` і `trace.zip` |

З кореня репозиторію, на Node 22:

```bash
npm ci --prefix scripts/factory/web-qa --ignore-scripts
(cd scripts/factory/web-qa && npx --no-install playwright install chromium)
node scripts/factory/web-qa/verify.mjs --repo . --head-sha "$(git rev-parse HEAD)" \
  --scenario catalog-search-focus --output /tmp/slukhayka-web-qa
```

Вкажи новий каталог для доказів. Для перевірки PR можна додати `--pr НОМЕР`.
Драйвер розпаковує Web і `sources.json` із зазначеного SHA, запускає локальний
preview і блокує зовнішні браузерні запити. Сценарій перевіряє фокус без backend.

CI запускає сценарій на head PR і зберігає докази в артефакті `web-qa-<SHA>`.
Звіт містить SHA, висновок за кожною дією і SHA-256 trace. `blocked` означає
збій підготовки, браузера або збереження доказу. `fail` означає, що критерій
не пройшов. Відкрити trace можна у встановленому Playwright через `show-trace`.

## Діагностика коду

Той самий workflow зберігає dependency-cruiser, Oxlint і Semgrep у
`web-quality-<SHA>`. `summary.json` показує кількість діагностик і SHA-256
кожного звіту. Знахідки читаємо зі звіту. Якщо сканер не відпрацював або
не просканував файлів, job завершується з помилкою. Налаштування обов’язкових
перевірок GitHub визначаються окремо.
