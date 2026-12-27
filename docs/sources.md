# Джерела — повний список сайтів

Тут перелічено джерела реєстру та розглянуті сайти.
Параметри джерел задає `sources.json` у корені проєкту (ADR-0038).
Відповідність реєстру перевіряє `SourceRegistryConformanceTest`.

**Дата появи джерела** (`appearedOn`) — календарна дата ISO-8601
(`YYYY-MM-DD`), коли джерело вперше з'явилося в реєстрі. Її пише той, хто
додає джерело, тим самим рядком `sources.json`, у наявних 15 джерел поле
порожнє, бо їхньої дати появи ніхто не записав, а сьогоднішня дата
стверджувала б те, чого не було (ADR-0014). Порожнє поле (або відсутній
ключ) читається як «невідомо» й ніколи не підміняється поточною датою.
`SourceRegistry.appearedOn(id)` віддає рівно записане значення або нічого.

## Джерела в реєстрі Android

Режим доступу описує спосіб підключення. Справність джерела перевіряємо окремо.
Порожня мова означає, що реєстр не задає одну мову всьому джерелу.
У стовпці прапорців показано `streamOnly=true`, `scam=true` та
`liveDownloadPermission=true`, коли вони задані. Для решти рядків ці
прапорці мають значення `false`. `releaseBrowserDoor` наведено лише там,
де його явно задає браузерний профіль. Прапорці аудіо не дають дозволу
на незалежний імпорт метаданих.

| id | Сайт | Режим доступу | Мова | Прапорці | Примітки |
|---|---|---|---|---|---|
| `soundbooks` | sound-books.net | DIRECT | uk | — | m3u → mp3 на `arch.sound-books.net` |
| `sluhayua` | sluhay.com.ua | DIRECT | uk | — | SPA, playlist-XHR, `/find` пошук |
| `sluhay` | sluhay.com | BROWSER | uk | — | Власна WebView-сесія (Cloudflare), playerjs |
| `sluhayknigi` | sluhayknigi.com | BROWSER | uk | — | Окрема WebView-сесія й Referer для цього домену |
| `audiobookmp3` | audiobook-mp3.com/uk | DIRECT | uk | `liveDownloadPermission=true` | playerjs + Referer, прапорець стосується аудіо |
| `lihtar` | lihtar.in.ua | DIRECT | uk | `streamOnly=true` | Стрім без завантаження |
| `librivox` | librivox.org | DIRECT | — | — | API каталогу, мова береться з окремої книжки, аудіо з archive.org |
| `audiobookcoua` | audiobook.co.ua | DIRECT | uk | — | WordPress/sitemap, аудіо з archive.org |
| `chytaylo` | chytaylo.com.ua | DIRECT | uk | — | Next.js SSR, лише аудіокнижки |
| `ukrainianaudiobooks` | ukrainianaudiobooks.com | BROWSER | uk | `streamOnly=true`, `releaseBrowserDoor=false` | Власна WebView-сесія, релізний браузерний шлях не підтверджено |
| `telegram` | t.me/slukhayka | TELEGRAM | uk | — | Явно надіслане посилання, аудіо потребує власного акаунта й членства |
| `local` | — | DIRECT | — | — | Явно вибрана тека або локальні файли, приватні метадані не публікуються |
| `knigionline` | knigi-online.com.ua | DIRECT | uk | — | Каталог аудіокнижок, sitemap і WordPress-пошук `/?s=` |
| `chitaka` | chitaka.com.ua | DIRECT | uk | — | Сторінки аудіокнижок, перша сторінка новинок не є повним каталогом |
| `4read` | 4read.org | BROWSER | uk | `streamOnly=true`, `scam=true`, `releaseBrowserDoor=false` | Виключено з каталогу й запасних джерел, імпорт заборонений |

Надходження YouTube-посилань (YouTube-відео/плейлисти,
ADR-0035) входять локальним Source `youtube` через «+ Додати → Надіслати
посилання», окремим каталогом не є. У `sources.json` цього id немає.

Незалежне поповнення описано в [пропозиції #2050 до ADR-0028](adr/0028-collective-feed-and-metadata-channel.md#запропоноване-доповнення-2050-незалежне-поповнення-метаданих).
Доповнення ще не прийнято і не реалізовано. Дозволені незалежні канали
не підтверджені, тому їхній бюджет становить нуль запитів. Наявність
API, sitemap або адаптера не змінює цього статусу. Явні дії слухача,
приватна сесія й незалежний імпорт мають окремі межі.

## Жанрові заяви джерел

Єдиний жанровий словник застосунку — `GenreIdentity.canonical` (ADR-0033:
один словник для Android і web). Правило входження (#1053, ADR-0014): жанр
додається лише тоді, коли джерело реально заявляє цей текст на захопленій
сторінці; докази прикріплені регресійним тестом `GenreSourceClaimTest`,
тож нове встановлення отримує заяву з першого запуску, без міграції.

Запізніла заява «жахи»→`horror` (без неї жодна названа жанрова нагорода
#702 не відкривалась, а встановлення, що встигли записати заяву до
розширення словника, потребували міграції 52→53):

| Текст заяви | id | Доказ (захоплена сторінка) |
|---|---|---|
| «Жахи» | `horror` | 4read — меню жанрів (`/horror/`) у `app/src/test/resources/fixtures/4read-book-7589-2026-09-03.html`; sound-books — категорії (`/zhakhy/`) у `web/src/worker/fixtures/soundbooks-categories.html` |
| «Попаданці» | `portal-fantasy` | chitaka — піджанр Фантастики (`/zhanryi/fantastika/popadancy/`) у `app/src/test/resources/fixtures/chitaka-zhanryi-2026-10-10.html`; 4read має лише теґ, не жанр. Жанри chitaka застосунок поки не читає (відкладено до #1162), тож чіп прийде з першою жанровою заявою |

Lihtar у захоплених фікстурах слова «жахи» не заявляє, тому рядка немає —
додати його можна лише з новою фікстурою. Решта записів словника та їхні
докази — у `docs/plans/2026-10-05-702-genre-awards.md`.

## Розглянуті та відхилені

| Сайт | Вердикт | Причина |
|---|---|---|
| books-audio.in | REJECT | російськомовний контент |
| md-eksperiment.org | REJECT | лише YouTube-вбудовування, не книжковий каталог |
| notatky.com.ua/audiobooks | REJECT | лише YouTube-вбудовування |

## Кандидати на майбутнє

Новий сайт входить лише через спайк за критеріями приймання (українська мова,
безкоштовно/без реєстрації, прямі аудіо-URL без DRM, ToS/robots дозволяють
стрімінг) із фікстурами живих захоплень — прецедент:
`docs/wayfinder/research/source-pool-spike.md` і
`docs/wayfinder/research/sources-wave-47-spike.md`. Провалений спайк
знімає кандидата без нової архітектури.

Джерело-профільні дані: `docs/adr/0036-shared-browser-recovery-profile.md`,
`docs/adr/0038-source-registry-one-carrier-of-source-facts.md`.

## Живі фікстури для перевірки стрімінгу (перевірено 2026-09-26)

Набір перевірених живих книг для ґейта #533 (AC5). Кожен рядок пройдено
мережею: discovery → chapters → stream → Range. Тримайте його оновленим —
сторінки джерел зникають (див. нижче).

| Джерело | Книга | Discovery | Розділів | Потік | Перевірка |
|---|---|---|---|---|---|
| `sluhayua` | Стороженко Олекса — Марко Проклятий | `/find/allcards?search=стороженко` | 8 | `/play?bookId=1403735&fileId=0..7` → `mp3.sluhay.com.ua` | GET 200 `audio/mpeg` 61 542 400 B; RANGE 206 |
| `sluhayua` | Григорій Квітка-Основ'яненко — Сердешна Оксана | `/find/allcards?search=квітка` | 7 | `/play?bookId=5931576&fileId=N` | 200 |
| `soundbooks` | Роберт Шеклі — Безглузді запитання | `/zarubizhna-literatura/2827-bezgluzdi-zapytannia.html` | 1 | m3u → `arch.sound-books.net/3261/…mp3?expires=…` | GET 200 `audio/mpeg`; RANGE 206 |
| `soundbooks` | Джоан Ролінґ — Гаррі Поттер і таємна кімната | `/zarubizhna-literatura/1860-garri-potter-i-taiemna-kimnata.html` | 1 | m3u → `reasd.org/2519/…mp3?expires=…` | 200 |
| `soundbooks` | Ярослав Гашек — Пригоди бравого вояка Швейка | `/zarubizhna-literatura/2790-prygody-bravogo-voiaka-shveika.html` | 120 | m3u → `reasd.org/347/…` | 200 |
| `soundbooks` | Убивство під час дощу | `/zarubizhna-literatura/2581-ubyvstvo-pid-chas-doshchu.html` | 12 | m3u → `arch.sound-books.net/322/01.mp3` | GET 200 `audio/mpeg`; RANGE 206 |
| `audiobookmp3` | Браян Ламлі — Мій дивний пятниця | `/uk-audio-6217-brajan-lamli-mij-divnij-pjatnicja` | 1 | `.pl.txt` → JSON `[{title,file}]` → `redirectto.cc/…/track-0.mp3` | GET 200 `audio/mpeg` 43 548 672 B; RANGE 206 |
| `audiobookmp3` | Джек Лондон — Жага до життя | `/uk-audio-1246-dzhek-london-zhaga-do-zhittja` | 14 | `.pl.txt` → `redirectto.cc/…/track-0.mp3` | GET 200 `audio/mpeg` 7 908 017 B; RANGE 206 |
| `audiobookmp3` | Крессіда Коельо — Як приборкати дракона | `/uk-audio-5523-kressida-kouell-jak-priborkati-drakona` | 2 | те саме | 200 |
| `audiobookmp3` | Кассандра Клевеленд — Мовчазна пацієнтка | `/uk-audio-6287-movchazna-paciyentka` | **0** | — | ⚠ непридатна для фікстур (порожній плейлист) |
| `lihtar` | (стрім-онлі) Олена і Тимур Литовченки — І знову про любов | `lihtar.in.ua/biblioteka/…/i-znovu-pro-lubov` | — | JS-плеєр; прямого mp3 у HTML немає | потребує UI-прогону, не перевірки мережею |

### Що ламається і як

- **Referer обов'язковий.** `arch.sound-books.net`, `reasd.org` і
  `redirectto.cc` віддають **403** без нього; правильний Referer оголошено в
  `SourceRegistry` (ADR-0038), і застосунок його посилає. Перевіряючи `curl`-ом,
  додавайте `-H "Referer: https://sound-books.net/"` (або `…/audiobook-mp3.com/`),
  інакше побачите фальшивий 403.
- **Не кожна книга має розділи.** SluhayUA «Адриан Кащенко — Над кодацьким
  порогом» віддає `var playlist = []` — нуль глав. Фікстуру беріть із
  перевіреним `playlist`, інакше тест хибно впаде на «немає глав».
- **Сторінки джерел зникають.** SoundBooks «Доктор Сон»
  (`/zarubizhna-literatura/2841-doktor-son.html`) тепер віддає **301** на
  індекс розділу — книгу прибрали, хоч сусідні URL живі. Саме тому фікстуру
  не варто хардкодити за номером сторінки.
- **Range важливий.** Перевіряйте `206`, а не лише `200`: від Range залежать
  seek і локальне завантаження глави, тобто половина AC5.
