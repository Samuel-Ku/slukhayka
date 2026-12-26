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
