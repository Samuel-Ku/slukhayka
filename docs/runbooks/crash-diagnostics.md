# Crash diagnostics: перший безпечний запуск

Цей контур нічого не збирає, доки його не налаштувати. Це навмисно: збої не
повинні перетворюватися на ще один прихований канал даних.

## 1. Read-only Crashlytics

Створіть окремий Google service account тільки для `crash-collect.yml`.
Він має читати потрібний Crashlytics `v1alpha` endpoint і не має прав на
зміну Firebase issue, Firestore, Storage або Secret Manager.

Зв'яжіть лише цей репозиторій і лише workflow `crash-collect.yml` із
Workload Identity Federation. Не створюйте service-account JSON key. WIF
саме для цього й потрібен: GitHub видає короткий OIDC token, а не зберігає
довгоживучий ключ. [Налаштування Google auth](https://github.com/google-github-actions/auth/blob/main/docs/EXAMPLES.md)
і [Crashlytics REST API](https://firebase.google.com/docs/reference/crashlytics/rest)
— джерела для фактичних IAM налаштувань.

Додайте GitHub Actions **Variables** (не Secrets):

| Variable | Значення |
| --- | --- |
| `CRASHLYTICS_WIF_PROVIDER` | Повне ім'я provider: `projects/<number>/locations/global/workloadIdentityPools/<pool>/providers/<provider>` |
| `CRASHLYTICS_READER_SERVICE_ACCOUNT` | email окремого read-only service account |
| `CRASHLYTICS_PROJECT_ID` | Firebase / Google Cloud project id |
| `CRASHLYTICS_ANDROID_APP_ID` | Firebase Android app id |

Provider використовує **project number**, не project id. Обмежте його GitHub
claims репозиторієм `Samuel-Ku/slukhayka` і workflow/branch, з якого дозволено
collect. Після зміни WIF зачекайте кілька хвилин: IAM тут не завжди
спрацьовує миттєво.

## 2. Перевірка без публікації

Запустіть `Crash diagnostics collect` вручну. Collect job має тільки
`contents: read` і `id-token: write`; queue не має ні того, ні іншого, а
publish має лише `issues: write`. Результат collect — artifact
`crash-sanitized-groups`, у якому тільки allowlisted дані. Там не повинно бути
raw event, URL, session/installation id, headers чи trace.

Перший запуск перевіряє лише те, що API відповідає і sanitizer відкидає
невідомі поля. Якщо job пише `needs-triage`, не додавайте ширші права «щоб
запрацювало»: спершу перевірте WIF identity, read scope та відповідь adapter.

## 3. OpenCode diagnosis proxy

Diagnosis запускається окремо від collect і отримує лише sanitized artifact
та checkout. Proxy для GLM-5.3-Flash має сам зберігати provider credential.
Workflow і OpenCode не отримують reusable Z.ai key. Proxy мусить мати окремі
OIDC audiences `crash-diagnosis-proxy` і `crash-implementation-proxy`: другий
дозволений тільки для opt-in implementation job і не має доступу до Firebase.

Перед увімкненням diagnosis додайте public URL proxy як
`CRASH_DIAGNOSIS_PROXY_URL`. Proxy повинен приймати лише short-lived GitHub
OIDC token із фіксованою audience, дозволяти тільки цей репозиторій/workflow і
відповідати структурованим diagnosis contract. Не передавайте ключ у GitHub
Secret як заміну proxy.

## 4. Межа реалізації

Навіть proven diagnosis не мержиться сам. Щоб дозволити implementation run,
вручну запустіть workflow з `dry_run=false`, `implement=true` і конкретним
`issue_number`. Він повторює зафіксовану red-команду, створює максимум один
`codex/crash-<issue>` PR і залишає його на CI та людське рішення. Auto-merge,
release і deployment тут не дозволені.

## Сповіщення у Slack

`crash-collect.yml` щогодини на 17-й хвилині запитує відкриті групи
`reports/topIssues` за останні сім днів. У цій гілці немає сирих подій,
публікації Issues чи викликів моделі. Окремий щотижневий збирач бере
ідентифікатори з того ж звіту для обов'язкового фільтра `filter.issue.id`.

Чотири змінні з таблиці вище належать середовищу `crash-reader`. Для
`CRASHLYTICS_PROJECT_ID` використовуйте номер проєкту. Обмежте обидва
середовища гілкою main. У провайдері перевіряйте також числові ID власника
й репозиторію, workflow_ref, середовище crash-reader, GitHub-hosted runner
і подію schedule або workflow_dispatch. Друге середовище `crash-slack`
зберігає тільки секрет `SLACK_WEBHOOK` для одного каналу.

1. Запустіть вручну з `slack=preview` і `dry_run=true`. Перевірте reports.
2. Для одного тестового повідомлення виберіть `slack=test` і `dry_run=false`.
3. Після перевірки каналу вимкніть попередній відправник. Установіть
   змінну репозиторію `CRASH_SLACK_ENABLED=true`. Значення `false` зупиняє
   планову доставку. Ручна доставка потребує `slack=send` і `dry_run=false`.

Кеш Actions містить тільки короткі відбитки підтверджених груп.
Якщо GitHub видалить кеш або Slack прийме повідомлення без підтвердження,
можливий повтор. Звірте маркер у каналі перед ручним перезапуском.
