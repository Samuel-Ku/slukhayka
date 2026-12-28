# Джерела Android. Від пошуку до звуку

26 грудня 2026 · Q4–7, Q18, Q27–30 · [реєстр із 15 записів](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/sources.json) · [підключення в Android](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/App.kt#L1236-L1285)

**Дев’ять сайтів мають прямий доступ.** Із них три адаптери надсилають запит за текстом, два шукають за тегами, чотири повертають порожній результат власного пошуку. [Спільний пошук](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/catalog/SourceCatalog.kt#L1130-L1208) показує місцеві збіги й опитує адаптери. Коли прямий запит порожній, застосунок може пошукати назву або автора серед новинок. Так можна пропустити стару книжку, якої немає в індексі.

Зріз коду `30821a24`. **Живий звук, перемотування й офлайн на телефоні для всіх рядків лишаються неперевіреними.** Посилання в першій колонці ведуть до коду. У колонці «Офлайн» слово «кандидат» означає, що [політика джерела](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/DownloadPolicy.kt#L3-L13) не встановлює загальної заборони. Конкретний запис потребує перевірки дозволу й фактичного відкриття файлу без мережі. [Особиста відмова](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/SourceAudioRefusal.kt#L8-L17) вимикає аудіо джерела, але лишає його метадані.

## Матриця наявних шляхів

| Джерело | Власний пошук | Звідки поповнюється каталог | Що перевірити в плеєрі | Офлайн |
|---|---|---|---|---|
| [Sound-Books](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/SoundBooksAdapter.kt#L77) | За тегами | Категорії й жанрові сторінки | MP3 із плейлиста. Повторити збій на 34:15 з [#1972](https://github.com/Samuel-Ku/slukhayka/issues/1972) | Кандидат |
| [Sluhay UA](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/SluhayuaAdapter.kt#L54) | Запит до allcards | Сторінки новинок | Окремий запит на кожний розділ. Перевірити довгу книгу після відкладеного запиту | Кандидат |
| [audiobook-mp3](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/AudiobookMp3Adapter.kt#L49) | Немає | Жанри, обмежений обхід | JSON-плейлист, перехід між треками | Лише після [свіжого дозволу](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/SourceRegistry.kt#L200-L222) |
| [Lihtar](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/LihtarAdapter.kt#L50) | Немає | Новинки. Окремо жанрові сторінки | Одиночний MP3 і книжка з розділами | Тільки потік |
| [LibriVox](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/LibriVoxAdapter.kt#L60) | Internet Archive | API LibriVox, новинки з архіву | Порядок MP3, мова й відповідність запису в обох системах | Кандидат |
| [Audiobook.co.ua](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/AudiobookCoUaAdapter.kt#L85) | За тегами | Карти сайту й сторінки книжок | Плейлист з адресами архіву. Перевірити перенаправлення й виконавця | Кандидат |
| [Читайло](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/ChytayloAdapter.kt#L55) | Немає | Сторінки переліку аудіокнижок | Треки з даних сторінки. Картка без треків не має обіцяти звук | Кандидат |
| [Knigi-Online](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/KnigiOnlineAdapter.kt#L52) | Запит WordPress | Карта сайту й новинки | JSON-плейлист AudioIgniter, тривалість після старту | Кандидат |
| [Читака](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/ChitakaAdapter.kt#L45) | Немає | Перша сторінка новинок | Один аудіофайл, перемотування до середини | Кандидат |
| [Sluhay](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/SluhayAdapter.kt#L187) | Немає | Головна й категорії з чинною сесією | Плейлист і треки за сесією сайту sluhay.com | Кандидат за наявності доступу |
| [SluhayKnigi](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/App.kt#L1245-L1249) | Немає | Той самий адаптер, окрема сесія sluhayknigi.com | Повторити запуск без даних сесії іншого сайту | Кандидат за наявності доступу |
| [Ukrainian Audiobooks](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/UkrainianaudiobooksAdapter.kt#L149) | Немає | Головна й категорії з чинною сесією | Плейлист зі сторінки, повтор після завершення сесії | Тільки потік |
| [4read](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/SourceRegistry.kt#L130-L156) | Виключено | Виключено зі спільного каталогу | Підміна аудіо. Перевірити, що застосунок не пропонує це джерело навіть як запасне | Заборонено |
| [Telegram](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/TgPreviewSourceAdapter.kt#L25) | Немає загального | Надіслане посилання, дані допису | Попередній перегляд без звуку. [Доступ до аудіо](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/ingest/TelegramMediaFetcher.kt#L5-L32) вимагає власного акаунта й членства. Підключення до релізної збірки не підтверджено | Перевірити окремо |
| [Локальна тека](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/imports/LocalFolderScanner.kt#L43-L65) | Місцевий індекс після імпорту | Вибір теки й повторне сканування | MP3, M4A, M4B, OGG, AAC. Відновити доступ після зміни дозволу | Оригінал у доступній теці |
| [YouTube, окремо від реєстру](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/ingest/YouTubeSubmissionPlanner.kt#L7-L24) | Зовнішній, за [рішенням #726](https://github.com/Samuel-Ku/slukhayka/issues/726) | Надіслане відео або плейлист | [Повторне отримання адреси потоку](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/YouTubeStreamResolver.kt) після її старіння | Перевірити дозвіл і завантаження |

### Що обмежує повноту

- [Строк свіжості](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/catalog/FeedSnapshotPolicy.kt#L13-L24) становить 6 годин для новинок і 24 години для каталогу. Це час повторного використання знімка. Сам собою він не запускає оновлення. [Один прохід](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/catalog/SourceCatalog.kt#L531-L546) передає адаптеру типовий ліміт 60. Для джерел без власного обходу [каталог повторює новинки](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/data/source/SourceAdapter.kt#L172-L182). Перевірити перерваний прохід за [#2038](https://github.com/Samuel-Ku/slukhayka/issues/2038).
- Усі три сайти з браузерною сесією перевіряти на чистій релізній збірці. [Убудований браузер доступний лише під час налагодження](https://github.com/Samuel-Ku/slukhayka/blob/30821a248934376deb429df383c81215f20f5fbc/app/src/main/java/com/slukhayka/audiobooks/ui/BrowserGating.kt#L9-L36). Відкриття сайту в системному браузері не доводить, що застосунок отримав сесію або звук.
- Для майбутнього спільного каталогу вести по джерелу час останнього повного проходу, місце зупинки, число унікальних творів, начиток і перевірених записів. Зберігати останній успішний стан, якщо оновлення обірвалося. Перевірку доступу, залежного від акаунта, залишати на пристрої.

## Як записати живу перевірку

Для кожного заявленого джерела взяти доступний для тестування запис із відомою начиткою. Окремо взяти старішу книжку за межами першої сторінки, якщо джерело має глибший перелік. Тимчасово зафіксувати вибір джерела й звірити фактичне походження звуку, щоб запасний потік не приховав помилку.

1. На чистій установці знайти твір за назвою і через жанр. Записати мову й умови доступу. Якщо джерело працює лише за посиланням або з теки, пройти саме цей шлях.
2. Зіставити почуту назву, голос і зміст із контрольним записом. Перемотати до середини, пройти межу розділів за її наявності, заблокувати екран і відновити позицію після перезапуску.
3. Окремо перевірити збій мережі, повтор і перехід на підтверджену ту саму начитку. За дозволеного завантаження вимкнути мережу та програти фрагмент поза попереднім буфером. Для потокових джерел перевірити відсутність недоступної дії.
4. Повторити пошук після оновлення. Зберегти знеособлений доказ без адрес із підписом, сесій і даних акаунта. Тільки після цього оцінити доступність конкретної начитки.

**Зразок незаповненого запису для [#1972](https://github.com/Samuel-Ku/slukhayka/issues/1972)**

| Поле | Значення |
|---|---|
| Сценарій | Sound-Books, відновлення на 34:15, повтор після помилки |
| Дата, збірка, пристрій, мережа | — |
| Книжка, виконавець, розділ, мова | — |
| Як знайшли, доступ, фактичне джерело | — |
| Час до першого звуку, відповідність голосу, перемотування | — |
| Позиція до та після, різниця в секундах | — |
| Повтор, заміна джерела, офлайн, наступне оновлення | — |
| Результат і посилання на доказ | Не запускали |

## Наступні інтеграції, Q28–29

| Напрям | Перший доказ до включення в каталог |
|---|---|
| Нові українські сайти | Перевірити умови, вибірку унікальних творів, контрольну стару книжку й стабільність звуку |
| Відкриті подкасти й RSS | Відрізнити цілу книжку від промо, зібрати серію випусків у правильному порядку й підхопити новий випуск |
| SD-карта, Google Drive, Dropbox, WebDAV | Перевірити SD через системний вибір теки. Для кожної хмари окремо довести відновлення доступу, перемотування й приватність. Приватні назви й файли не вносити до спільного каталогу |
| BitTorrent | Прямого пошуку роздач, відкриття magnet чи файлу .torrent і потокового запуску немає. Готові файли доступні з теки. На дозволеній роздачі перевірити запуск до завершення завантаження, порядок файлів, перемотування, трафік і зупинку обміну. Пошук у дозволених каталогах перевірити окремо |

Для кожного кандидата записати дату й розмір вибірки, кількість унікальних творів після об’єднання, нові голоси, частку записів з автором, жанром і серією, успішні старти та спроби, спосіб входу, умови використання, спосіб оновлення й оцінку витрат на підтримку. Порівнювати приріст доступних книжок за однаковою методикою. Кандидатів без живого доказу лишати поза фільтром «Можна слухати зараз».
