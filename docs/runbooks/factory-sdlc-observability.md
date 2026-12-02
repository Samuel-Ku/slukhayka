# Дашборд і ретро Factory SDLC

Дашборд читає журнал Factory на воркері та зріз PR. Той самий інтерфейс
готує тижневий звіт. Запускай ці команди на хості, який уже має право
читати журнал. Використовуй звичайний доступ GitHub для читання PR.

## Перевірка на воркері

Підготуй приватний каталог для знімка. Локальний зріз PR містить службові
поля GitHub, тому зберігай його окремо від дашборда.

```bash
factory_db="$HOME/.local/state/slukhayka-sdlc/state.sqlite3"
factory_views="$HOME/.local/state/slukhayka-sdlc/views"
(umask 077; mkdir -p "$factory_views")

factory_prs=$(mktemp "$factory_views/prs.XXXXXX")
if python3 scripts/pr-snapshot.py --no-comments --full-json "$factory_prs"; then
  mv "$factory_prs" "$factory_views/prs.json"
else
  rm "$factory_prs"
fi

python3 scripts/factory_observability.py dashboard \
  --database "$factory_db" --github-snapshot "$factory_views/prs.json" \
  --cache "$factory_views/cache.json" --output "$factory_views/dashboard.html"
```

Для перевірки звір роль, останню дію та час з журналом на одній реальній
задачі. Відкрий пов’язаний PR і перевір SHA для обох видів огляду. Якщо
джерело недоступне, дашборд показує час останнього доступного знімка.

## Доступ із телефона

Запусти локальний сервер з тими самими джерелами. Він слухає лише
`127.0.0.1`. Для доступу з телефона спочатку звір, що саме вже публікує
цей вузол через Tailscale, і використовуй правила доступу цього tailnet.

```bash
python3 scripts/factory_observability.py serve \
  --database "$factory_db" --github-snapshot "$factory_views/prs.json" \
  --cache "$factory_views/cache.json" --port 8765
```

У другому терміналі виконай `tailscale serve 8765`. У браузері телефона
відкрий адресу, яку покаже Tailscale. Для першої перевірки достатньо
запуску у передньому плані. [Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve)

## Щотижневе ретро

Для понеділкового огляду о 10:00 за Варшавою онови зріз PR тим самим
способом і запусти:

```bash
python3 scripts/factory_observability.py retro \
  --database "$factory_db" --github-snapshot "$factory_views/prs.json" \
  --cache "$factory_views/cache.json" --output "$factory_views/retro.md"
```

Перший звіт після впровадження звір з реальною передачею задачі та зі
спробою відновлення маршруту. У наступному звіті порівняй інциденти за
кількістю повторів і часом від першої відмови до підтвердження відновлення.
Статуси PR і висновки рев’ю лишаються предметом чинного процесу черги.
[Черга PR](../agents/pr-loop.md)

## Звірка резервних маршрутів

Обидва дозволені ключі належать до OpenCode Go й мають окремі квоти.
Задай їм різні групи квоти й перевір, що обидві спроби запускають саме
адаптер OpenCode Go. У перевіреному історичному зрізі повідомлення про
відсутній адаптер стосувалося записів, у яких для запасної спроби було
вибрано маршрут із назвою `opencode`. Для допуску другого ключа потрібна
коротка проба з синтетичним запитом і одним безпечним інструментом.

Для Kilo журнал має завершені запуски й відповіді з вимогою реєстрації.
Перевіряй придатність резерву для конкретної ролі та її даних, зокрема
коли провайдер може зберігати запити. [#1926](https://github.com/Samuel-Ku/slukhayka/issues/1926)

## Допуск безкоштовної моделі

Почни з пілота та звір групи квоти. Для OpenRouter
`factory_free_catalog.py` читає офіційний каталог. Він готує DSH-оверлей
лише для конкретної моделі з нульовою ціною та підтримкою інструментів.
Ключ DSH надходить зі сховища облікових даних воркера через
`DSH_OPENROUTER_API_KEY`.

Список кандидатів ClawLabs, які є в поточному каталозі OpenRouter з нульовою
ціною та підтримкою інструментів:

```bash
python3 scripts/factory_free_catalog.py --list-candidates
```

Для калібрування на синтетичних пакетах запусти на воркері та збережи
квитанції в каталозі пілота:

```bash
python3 scripts/factory_review_benchmark.py --model flint --case code-blocker > blocker.json
python3 scripts/factory_review_benchmark.py --model flint --case clean > clean.json
python3 scripts/factory_review_benchmark.py --model flint --case missing-evidence > missing.json
```

Повтори той самий пакет для `ernie`, `gemma` і `nemotron` в межах квоти.
Звір хеші пакетів і вердикти. Результати показують класифікацію контрольних
випадків. Для другої думки на спірному вердикті або ризикованій зміні
передай чинний SHA публічного PR та успішні квитанції обраної моделі:

```bash
python3 scripts/factory_reserve_review.py "$pr" "$head_sha" --model flint \
  --trigger disputed-verdict --calibration blocker.json \
  --calibration clean.json --calibration missing.json
```

Перед допуском до ролі потрібна окрема жива проба на її публічному
пакеті. При `429` дочекайся паузи, яку повернув провайдер. Якщо область
ліміту невідома, збережи існуючу паузу квоти. Відсутній адаптер потребує
перевірки профілю DSH.

На дашборді перевір пари «маршрут і ключ». Значення HTTP-запитів і 429
походять з виміряних подій. Якщо транспорт не дав лічильника, дашборд
показує неповне покриття. Порівняй це з числом завершених запусків DSH.
Допускай приватний контекст через окремо погоджений маршрут. Порядок
допуску й перевірки ролей описано в [#1928](https://github.com/Samuel-Ku/slukhayka/issues/1928).

### Репетиція на копії Dispatcher

Робочий Dispatcher на Omarchy ведеться в окремому репозиторії. Патч
`scripts/factory-runtime-1928.patch` підготовлено на перевіреній копії його
коду. У копії воркера звір SHA-256 `sdlc.py` з
`ddba52b425298e9a4e77079b26032f750caceef3b20e863b2cf89d8a04da9bd3`.
Якщо база відрізняється, звір зміни перед адаптацією патча.

1. Поклади `factory_free_catalog.py` поруч із `sdlc.py` у копії воркера.
2. Запусти `git apply --check` з патчем, потім застосуй його до копії.
3. Запусти `python3 -m unittest discover -s tests` у копії воркера.
4. На пілотній черзі звір область паузи, результат перевірки після паузи
   та збереження спроби при фолбеку. Потім звір той самий сценарій через DSH.

Допуск OpenRouter вимагає явно публічного контексту, чинної нульової ціни
та оверлею, що збігається з квитанцією маршруту. Патч залишає вибір ролей
чинній політиці воркера. Для приватного Spec потрібен окремий допуск.
