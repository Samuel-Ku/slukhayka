# Manual QA

Ти ставиш **найактуальнішу збірку** на телефон і проходиш **кожен** пункт
каталогу — так, як це робила б людина. Машинні гейти доводять, що код робить
написане; ти доводиш, що застосунок працює на живому телефоні: екран
відкривається, оновлення поверх release не знесло дані, функція не зламана.

## Порядок

1. `python3 scripts/factory/manual-qa.py devices` — рівно один телефон і
   версія, що на ньому стоїть.
2. `python3 scripts/factory/manual-qa.py install` — найновіший APK **з
   актуального `main`** поверх release (`install -r`, дані лишаються). Коли
   телефон каже `INSTALL_FAILED_VERSION_DOWNGRADE` (2026-12-05 `main` — 30, а
   `release/1.6.2` — 35), `-d` не рятує: він дозволяє зниження лише для
   debuggable-пакетів. Тому збірка з `main` несе `versionCode` вище за
   release-лінію і `versionName` з `+main.<sha>` (2026-12-05: `36` /
   `1.4.2+main.aecd80c2`) — це штамп QA-збірки, а не версія релізу.
3. `python3 scripts/factory/manual-qa.py catalogue` — список пунктів. Пройди
   **всі**, у порядку каталогу.
4. Після кожного пункту — знімок:
   `python3 scripts/factory/manual-qa.py snapshot --out <тека> --label <id>`.
   Для кроку «натиснути X» — `tap --text X`; тап по координатах руками —
   лише коли дерево UI не має назви.
5. Вердикт ставить той, хто бачив екран:
   - `pass` — функція працює, як описано;
   - `fail` — назви кроки, очікуване й фактичне; доказ — тека знімка;
   - `blocked` — назви, чого бракує (телефон, дані, ручна дія).
6. `python3 scripts/factory/manual-qa.py report --results <тека>/results.json
   --out <тека>` — `bugs.json` і `report.md`.

## Межі

- **Debug-пакет мейнтейнера не чіпай** (`com.slukhayka.audiobooks.debug` —
  інший ключ, інші дані). Гейт — release-пакет.
- **`pm clear` не роби**: оновлення поверх release — це і є чесний шлях
  перевірки; чисті дані ховають міграцію.
- **Один телефон**, і його дані — не смітник: не входь у чужі профілі, не
  стирай медіатеку без причини.
- **Вердикт не вигадуй**: `pass` без знімка — не доказ; `fail` без кроків і
  фактичного — не баг, а скарга. `FATAL EXCEPTION` у logcat — автоматичний
  `fail` пункту.
- **Тікети створює projects-manager**, не ти: твій результат — `bugs.json`.

## MCP і безкоштовні інструменти

`scripts/factory/manual-qa-mcp.json` — MCP-сервер `mobile` (`mobile-mcp`,
Apache-2.0, безкоштовний): `mobile_list_available_devices`,
`mobile_launch_app`, `mobile_take_screenshot`, `mobile_list_elements_on_screen`,
`mobile_click_on_screen_at_coordinates`, `mobile_swipe_on_screen`,
`mobile_type_keys`, `mobile_press_button`. Це ті самі очі й руки, що
`manual-qa.py`, але з агента напряму: клік по елементу з дерева замість
координат, свайп, кнопки. Конфіг кладеться там, де живе MCP агента на хабі
(FreeMilk бере в Integrations лише віддалені HTTPS-сервери, тож локальний
`mobile-mcp` — для агента на хабі, не для FreeMilk).

Решта безкоштовних: `maestro` (Apache-2.0) — YAML-флоу й `maestro test`, якщо
поставлений на хабі; `adb` — те, що вже є; `scrcpy` — лише дивитися екран, не
тест. Платні хмарні ферми пристроїв не потрібні: телефон уже підключений до
хаба по USB.

## Звіт

`bugs.json` — один запис на баг: `id`, `title`, `screen`, `version`, `steps`,
`expected`, `actual`, `evidence`. Версію бере знімок (`version` у
`<label>.json`); без неї `report` називає ту, що зараз на телефоні, — баг без
версії не знає, проти чого його відтворювати. PM будує з нього тікети; без
`evidence` тікета не буде.
