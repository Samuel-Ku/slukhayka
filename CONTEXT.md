# Слухайка — Audiobook Library

The domain describes a personal audiobook library that unifies works, audiobook renditions, available sources, and a listener's state across devices.

## Library identity

**Work**:
The abstract authored book, independent of narration, language, file format, provider, or device. It owns bibliographic identity and series membership but not listening progress.
_Avoid_: Book, audiobook, copy

**Edition**:
A specific audiobook rendition of one Work, distinguished by language, narrator, audio content, and logical chapter structure; it owns the logical Chapter list and the listening totals (chapter count, duration). Sources with materially different narration or chapter topology belong to different Editions, and every Listening State row anchors to exactly one Edition.
_Avoid_: Version, copy, source

**Language**:
The BCP-47 primary tag (`uk`, `en`, `de`, …) of one Edition's narration. The Work stays language-free — `mergeKey` is title|author — while the Edition id hashes `mergeKey|narrator|language`, so two languages of one Work are two Editions, never two cards (ADR-0029). Only a KNOWN claim yields a tag (`LanguageCode.normalize` / web `normalizeLanguage`: «English»→en, `eng`→en, `en-US`→en); unknown = absent, never guessed, and rows without a language are never hidden by any Content Language Preference (US17). A whole-language source declares one `contentLanguage`; a card may override it per book. Admission is the adapter's own claim mapped to a tag — the catalog admits every language a source really serves. The one standing exclusion is Russian: a `ru` claim never becomes a card or an Edition («усі крім російської» is an admission rule of the catalog, not a listener preference).
_Avoid_: language on the Work, guessed language from text/URL heuristics

**Source**:
A provenance-bearing origin or copy through which one Edition may be played, such as a local folder, an M4B file, a 4read stream, or a downloaded copy. A Source can exist in the library even when it is not currently available on a device. A Source owns the physical tracks of its Edition — stream URLs, local file copies, content hashes, download state — aligned with logical Chapters one-to-one by index.
_Avoid_: Edition, book

**Source Access Mode**:
The static capability of a Source: `DIRECT` for a native HTTP path, `UNKNOWN`
for a legacy/unclassified path, `BROWSER` when a live in-app browser
session is required (4read and the Cloudflare-backed sources), or `TELEGRAM`
when the audio is fetched under the listener's own Telegram account (Спільна
бібліотека). Recommendations and automatic playback try local files first,
then direct, unknown and browser in that order, with `TELEGRAM` tried last —
each filterable by the listener's Source Audio Refusal (ADR-0037), which
removes a source from every automatic path before any probing. A browser
Source is never opened as an implicit side effect of a card tap; it is an
explicit recovery/import action. The same discipline holds for `TELEGRAM`:
authentication and membership are never an implicit side effect. This is a
capability order, not a health score, so a transient HTTP failure does not
permanently demote a Source.
_Avoid_: health-ranked Source order, silent browser launch, implicit Telegram login

**Resolution Recipe**:
Знання, як одне Source дає аудіо для одного Edition: URL сторінки плюс
ідентичність адаптера, що її розбирає, разом із вердиктом, коли це востаннє
реально програвалося чистим cookie-free шляхом. Медіа-URL у рецепті немає —
підписані та cookie-bound стріми виводяться на вимогу й ніколи не діляться
(ADR-0019, ADR-0028, ADR-0032).
_Avoid_: спільна база посилань, збережені підписані URL, cookie-bound знання в спільній базі

**Source Request Gate**:
Один шлюз ввічливості, крізь який проходить кожен HTML/API-запит до домену
джерела: спершу свіжий кеш (нуль запитів), далі персистентний token bucket на
домен, далі горло «один запит у польоті» на хост джерела з джитер-проміжком
між запитами того самого хоста — різні джерела ходять паралельно, тож тап чи
пошук не стоять у черзі за чужими хостами (уточнення 2026-09-11, #722/#723).
Запити бувають дією слухача, оновленням за TTL або фонові; фон палить бюджет
лише коли кошик повний більш ніж наполовину, дія слухача стрибає в голову
черги. Легасі-блокуючі двері не чекають токена: сухий кошик — чесний Deferred
одразу. Токен списується на запит; прохід обмежений кошиком — частковий
каталог це чесний стан, а не фабрикація (ADR-0040).
Аудіо-стріми та жива браузерна сесія поза шлюзом (ADR-0039).
_Avoid_: власний ритм кожної фічі, сплеск до багатьох доменів на старті, паузи для аудіо-стрімів, глобальне горло на всі джерела

**Source Request Profile**:
Декларація адаптера на ендпоінт: клас запиту і TTL кешу, які шов
ввічливості читає (ADR-0040). Фіча не класифікує запити й не знає чисел;
нове джерело декларує профіль поруч зі своїм адаптером.
_Avoid_: requestClass/cacheTtl у викликача, per-feature ритм-політики


**Source Registry**:
Одна декларативна таблиця статичних фактів кожного Source — стабільний
id, назва, домашня URL, content language, режим доступу (Source Access
Mode), внутрішній порядок усередині tier, stream-only, header-правила
з host-скоупінгом, door-шаблони, hosts транспорту, браузерні факти
профілю відновлення і дата появи джерела (`appearedOn`, ISO-дата;
порожня там, де її ніхто не записав — не вигадуємо). Носій — один
`sources.json` на рівні репо: web-воркер імпортує його напряму,
Android тримає типовий `SourceRegistry`-читач, припінаний JVM
conformance-тестом проти того самого файлу — паритет платформ будується,
а не коментується. Browser Recovery Profiles лишаються декларованими
per-source (ADR-0036) і читаються з того самого носія. Правило порядку
(LOCAL < DIRECT < UNKNOWN < BROWSER) — це код у `SourceAccessPolicy`;
дані (tier і порядок) — реєстр. Персистовані `source`-рядки свідомо
tримають plain-string id: реєстр — це ідентичність, не сховище.
_Avoid_: факти джерела в політиках (SourceAccessPolicy/DownloadPolicy/GlobalSearch),
другий список порядку на web, браузерні факти поза реєстром

**Source Binding**:
A device's locator, permission, and availability relationship to a Source. Bindings are device-specific even when the Source identity is shared. No Binding rows exist yet — with a single device, locator and permission stay on the Source row; the Binding table arrives with device sync, not before. NOTE (spec-40): the Firestore collection `device_bindings` is NOT this domain concept — it is the reinstall-recovery anchor mapping a derived device id (never the raw ANDROID_ID — see Recovery Code) to the listener's own uid.
_Avoid_: Source, download

**Source Catalog**:
The union of browseable Works a Source exposes — sections, genres, series listings, people — observed as Metadata Assertions and mirrored into the Catalog Mirror as it is enumerated; no screen renders the Source Catalog directly. A Source of a mixed site contributes only its audio: text-only content (e-books, online reading) of the same site never enters the catalog (spec-47: chytaylo; spec-50: chitaka — its fb2/epub/txt pages share the `/knigi/` path but render no `<audio>`) until a separate recorded decision.
_Avoid_: Store, browse cache, text content of a mixed site as catalog rows, a screen rendering the live catalog

**Дзеркало каталогу** (Catalog Mirror):
Локально збережений перелік Творів, які джерела вже перелічили, разом із придбаними при переліченні Metadata Assertions. Єдина контентна база поверхонь відкриттів — рекомендацій, безкінечного фіду та сусідів на сторінках деталей; полиці стоять на Медіатеці (імпортованих Library Entries). Дзеркало ніколи не є джерелом істини: усе в ньому — чиїсь Metadata Assertions, а твір у Дзеркалі не означає, що слухач його має.
_Avoid_: Медіатека, живий каталог, сховище істини, імпорт за фактом перелічення

**Search Genre Assertion**:
Genre-claim, який несе картка пошуку (`SourceBook.genre`) для одного
Source×Work. Пишеться у фасети крізь `LocalFacetWriter` у формі assertion
того самого джерела (sourceId, сторінка, exact source text, observedAt) на
рівні per-adapter результату, ДО об'єднання карток (ADR-0040). Документ з
enumeration завжди старший за пошуковий для тієї самої пари — каталог не
зменшується пошуковим хітом; пошук заповнює прогалину творів, які ніколи не
перелічувалися. Жанр ніколи не вигадується; порожній рядок нічого не пише
(ADR-0014).
_Avoid_: жанр лише з каталогу, guessed genre з тексту/URL, запис на рівні об'єднаної картки

**Пошуковий індекс** (Search Index):
Локально збережена проєкція Дзеркала каталогу — назва, автор, серія й
наратор Твору, — яка відповідає на пошук слухача без жодного мережевого
запиту. На кожен запит слухача локальні результати показуються першими,
а паралельний пошук у всіх чинних джерелах доповнює їх незалежно від
кількості локальних збігів (#1119). Пошук не обіцяє вичерпної бібліографії:
джерело може повернути частину каталогу або не відповісти. Пишеться тими самими дверками, що й Дзеркало: перелічення —
повний письменник, пошуковий хіт лише латає прогалину. Як і Дзеркало,
ніколи не є джерелом істини. Tombstone і скам до індексу не потрапляють;
запис сесійно-залежного джерела придатний лише за живої сесії.
_Avoid_: друга база творів, живе джерело істини, фоновий краулер повз шлюз ввічливості, неявний браузерний вхід з індексу

**Chapter**:
An ordered logical subdivision of one Edition to which positions and bookmarks can be anchored, independent of how a Source divides its files. A Chapter row carries order, title, and duration only — stream URLs, file paths, and content hashes belong to Source tracks.
Manual chapter order changes Chapter and all SourceTrack indices atomically while retaining their stable ids. Persisted Listening State indices remain in the original order; displayed indices are projected through local order memory (ADR-0056). Progress Sync keeps the original anchor, so devices with different display orders resume the same audio.
_Avoid_: Track, file

**Manual Chapter Order**:
A listener's local permutation of an Edition's Chapter/SourceTrack pairs. It survives local rescan and source refresh. It changes neither source identity nor stored bookmark/progress timestamps. New Source tracks arrive in provider order and are projected inside the DAO write transaction; updates to existing track ids retain their current slots. Shared profiles keep provider order. Confirmed topology replacement clears order memory.

**Local Folder Grouping**:
The listener’s explicit choice for audio files directly inside a picked SAF tree: one book with chapters or separate books. Each subfolder remains its own book. The choice and actual folder name travel with the durable grant; older grants default to separate books. Preview, direct import and rescan share the same grouping rule (ADR-0057).
_Avoid_: guessing a book from similar filenames, choosing a title from the first file

**Local Folder Provenance**:
Local memory linking a book to the physical groups, relative paths and content hashes observed in each SAF tree. It survives metadata corrections, splitting, merging and folder renames. It is written in the Edition’s Room transaction and re-anchored during a confirmed narration claim. Live tracks from explicit import take precedence; removed owners’ remembered bytes prevent automatic resurrection. Ambiguous new files require an explicit decision (ADR-0057).
_Avoid_: editable title as folder identity, logical Chapter title as physical filename, second import writer

**Series**:
A named bibliographic sequence or cycle containing ordered Works.
_Avoid_: Кураторська колекція, Добірка слухача, Shelf

**Series Membership**:
A Work's place in a Series, including its position when known. One Work may have more than one Series Membership.
_Avoid_: Series, volume file

**Добірка слухача** (Listener Collection):
Локально створена слухачем добірка книжок: назва, необов'язковий опис і
книжки в порядку додавання, з необов'язковою короткою причиною на кожну
(поле причини є і подорожує в публікацію/форк; вводу причини в UI ще немає).
Локально кількість не обмежена; публікація не приймає порожню добірку,
порожній псевдонім або відсутній shared-шар, а публікуються перші 500
книжок. Чернетка живе лише на пристрої; публікація під псевдонімом — окрема
явна дія, після якої добірку видно іншим, можна оцінити, поскаржитись або
форкнути з атрибуцією. Порядок книжок — порядок додавання, тобто подача
належить слухачеві. Член добірки — `bookId`, а не Library Entry: книжка поза
локальною бібліотекою теж допустима й на опублікованій поверхні чесно
позначається як така (локальна сторінка поки показує сирий id — відома
прогалина). Це не кураторська колекція, не Recommendation Set (алгоритмічні
персональні добірки), не Series і не Listening State (спека «добірки
слухачів», 2026-09-10).
_Avoid_: Полиця, Shelf, тег, папка, плейлист, «розумна добірка», кураторська
колекція, персональна добірка

**Кураторська колекція** (Curated Collection):
Збірний термін для двох типів зовнішніх списків, які слухач не створює й не
редагує: **Smart collections** — тематичні асети, які шипить проєкт
(Нобелівські лауреати, Шевченківська премія, Букер); **Live collections** —
рейтинги, які тягнуться з джерел на оновленні каталогу (spec-37). Означення й
поведінка кожного типу — в їхніх статтях нижче; тут лише спільна межа.
Обидва локально матчаться до Медіатеки для особистих списків (ADR-0041).
У тематичних добірках відкриття «Огляду» є окремий матчинг до Дзеркала
каталогу (#1826), доступний без власних книжок; це не особиста колекція.
Результати матчингу не зберігаються, порожня колекція не показується. Рангові сигнали живих списків
можуть зберігатися як popularity assertions (#485). Це не «Добірка слухача» й
не Recommendation Set.
_Avoid_: добірка слухача, редагована колекція, «моя колекція», збережені
результати матчингу

У коді `curator*` (`curator_collections`, `CuratorIdentity`, «профіль
куратора») — це ОПУБЛІКОВАНІ добірки слухача, інший сенс; кураторські
колекції живуть у `CollectionAssets`/`CollectionMatcher`, а живі — у
`LiveCollectionSource`. Третій, не
пов'язаний сенс — «куратор» як модератор надходжень у «Черзі модерації».

## Source access (spec #425/#426, v1.3.7)

**Direct Source**:
A Source whose Adapter declares direct access — its pages and audio come through the plain transport with no browser session. The preferred class everywhere one Edition is opened; a temporary outage never reclassifies it.
_Avoid_: trusted source, fast source, unauthenticated source

**Browser Source**:
A Source whose Adapter declares browser access — reachable only through the listener's in-app WebView session (4read after its August 2026 change). A declared fallback, never a default: the browser opens only after a listener action and only after direct options fail.
_Avoid_: broken source, legacy source, system browser

**Browser Recovery Profile**:
The declared capabilities of one Browser Source that the shared Browser Recovery flow consults — its page hosts, observed audio hosts, search door, entry notice, in-page manifest probe, and whether the source may carry the browser door in a Release build. The source declares its own profile beside its adapter; the recovery engine reads profiles, never hard-coded source ids. Release browser access stays an individually decided privilege (4read only today) — enabling it for another source is a recorded decision, not a switch.
_Avoid_: hardcoded sourceId branches, a second browser screen per source, release doors by configuration

**Browser Recovery**:
The Play-initiated refresh of one existing Edition's Source tracks through its Browser Source: the exact source book page loads silently behind the Player (a missing page falls back to pre-filled source search), and the app captures the real audio. Only a Cloudflare challenge that requires human input is revealed; after it passes, the Player returns automatically. Recovery succeeds only on an actual playback verdict and never forks a duplicate Work, Edition, or Source. One shared engine serves every Browser Source — per-source knowledge comes from the source's Browser Recovery Profile, never from a screen fork. 4read was the first instance (v1.3.7) and remains the only release-browser one.
_Avoid_: full browser chrome during automatic recovery, re-import as a new book, URL-prefix success, per-source recovery implementations

**Verified Source×Edition Profile**:
An anonymously shared, provenance-bearing claim that one Source URL actually started playback and passed a clean cookie-free probe. Read before recovery so the next listener may skip the browser; it never carries cookies, audio files, browser history, or listener identity, and unavailable shared storage removes only the shortcut, never the local flow.
_Avoid_: session sharing, publishing cookie-bound URLs

**Edition Availability Assertion**:
A local, expiring observation about one Edition, never a Work-wide claim. A
positive verdict is fresh for 6 hours and a negative verdict for 15 minutes;
both are stale at the exact expiry boundary. A shared clean Source×Edition
profile is fresh for 24 hours. Checking is limited to the active card or a
bounded viewport window. An action prepares at most two Sources of the same
Edition concurrently within each adapter's resolution budget (8 seconds by
default; Soundbooks 45 seconds, Lihtar 180 seconds including polite waits),
then gives ready candidates their own 8-second turn in Android's singleton Player; only an actual Player
`playing` event creates a positive verdict. A late cancelled probe cannot alter the result or reorder
the current list.
_Avoid_: HTML/challenge as proof, catalogue-wide crawl, Work availability,
cross-Edition fallback, reordering under the listener

**Feed Snapshot**:
A persisted copy of one Source feed response (homepage sections or page cards) stored in Room with its fetch time. The ingestion refresh reads the snapshot first; the network is asked only after the TTL — новинки 6 hours, каталог 24 hours — or on an explicit listener refresh. Books from a snapshot enter the Catalog Mirror through the same upsert path as live fetches: tombstones keep blocking, nothing is ever deleted.
_Avoid_: re-fetch on every start, feed deletion, snapshot as the only truth, a screen rendering a live feed

**Cross-resolve**:
The one-request check made when a listener taps a card whose only Source needs the browser: the same Work (by MergeKey) is looked up on a Direct Source, and a match imports and plays/opens without the browser. One search per tap, no background crawling; the verdict is memoized with the Edition Availability Assertion windows. Generalized by Replacement Mapping (ADR-0037): all direct sources instead of one, whenever a Work's audio is refused or absent.
_Avoid_: background cross-index, multi-request probe, silent browser fallback

## Listener-submitted sources (ADR-0035)

**Verified Submission**:
Посилання слухача (публічний пост Telegram-каналу, YouTube-відео чи плейлист),
яке пристрій подавача реально забрав і програв, — єдине, що будь-коли
публікується у спільний каталог. Їде як Source (посилання, режим доступу)
плюс дельти метаданих (ідентичність Твору, тривалість, URL обкладинки) і
ніколи не несе аудіо: кожна інсталяція добуває звук із джерела-оригіналу
власним пристроєм крізь свій маршрут (ADR-0028, ADR-0035). Добування
виконується на пристрої слухача — серверного конвертера немає; «голе»
вставлення посилання без верифікованого програвання не пише нічого. Локальна
копія подавача — звичайний локальний Source через наявний шлях імпорту.
_Avoid_: серверний конвертер, модераторський шлюз, хостинг аудіо, публікація без верифікації

**Спільна бібліотека** (Community Library):
Зареєстрована спільнотна Telegram-група, куди самі слухачі заливають аудіо, а
адміни/боти групи його модерують. Джерело з режимом доступу `TELEGRAM`: файл
добуває пристрій слухача під власним Telegram-акаунтом, який мусить бути
членом групи; проєкт не хостить, не конвертує й не роздає аудіо, а вхід у
Telegram і членство ніколи не стаються неявно. Модерація — зовнішня (в самій
групі); у застосунку лишається чинний бар'єр Verified Submission плюс Shared
Tombstone і скарги. Завантаження файлу — поза застосунком (людина робить це
в Telegram); завантаження із застосунку та відтворення у Web Client —
майбутні напрямки, не v1.
_Avoid_: проєктне сховище файлів, серверний Telegram-релей, хостинг аудіо, плутання зі «Спільним каталогом»

**«Від слухачів»**:
Ознака походження Source, який подав слухач (YouTube чи Telegram-посилання) і
який реально заграло, — себто кожне Verified Submission. Це факт походження,
не оцінка якості, не кураторство й не гарантія модерації. На Огляді —
рейка «Від слухачів».
_Avoid_: «ексклюзив», гарантія якості, модерація як зміст ознаки

**«Зі спільної бібліотеки»**:
Другий рівень ознаки походження: Source, чиє аудіо фізично лежить у Спільній
бібліотеці (модерованій групі), а не на публічній платформі. Рендериться
бейджем на картці й фільтрується всередині рейки «Від слухачів» на Огляді, а
не окремою рейкою.
_Avoid_: «ексклюзив», «перевірено спільнотою» як гарантія, друга рейка, плутання з Verified Submission

**Observed Chapter Boundary**:
Межа розділів, яку джерело реально показує: треки плейлиста, часові мітки
YouTube-розділів в описі, трек-лист TG-посту. Немає спостережених меж — файл
лишається одним Chapter, межі ніколи не вигадуються (ADR-0014). Один файл і
плейлист однієї начитки — один Edition із двома Sources: обидві спостережені
топології описують той самий логічний перелік розділів (ADR-0007).
_Avoid_: silence-детектор, вигадані часові мітки, окремий Edition на кожен варіант файлу

**Shared Tombstone**:
Кураторський негативний запис у спільній базі, що блокує опубліковане
надходження — Source чи ввесь Work — для кожної інсталяції. Це модель
локального Tombstone (ADR-0005), продовжена на колективний канал: уже
опубліковане прибирається саме так, і жоден наступний синк його не воскрешає.
_Avoid_: тихе повторне імпортування, видалення спостережених рядків

**Черга модерації (Candidate)**:
Черга `pending_submissions`, у яку застосунок кладе **кандидата** —
перевірене реальним програванням надходження, яке ще не стало карткою
спільного каталогу. Ключ — `sha256(canonicalUrl)`, автор — **хеш** uid;
рішення («схвалено» / «відхилено») ухвалює куратор через бота, і клієнт
не має права ні змінювати стан, ні переписувати документ. Відхилене
потрапляє в блокліст і не повертається (ADR-0050, спека 2026-09-15).
_Avoid_: «уже в спільній базі» про кандидата, обіцянки публікації, сирий uid

**Channel Post Pattern**:
Шаблон постів одного каналу чи джерела, за яким чистий JVM `TitleNormalizer`
(родич нормалізації MergeKey і `CollectionMatcher`) розбирає заголовок на
Metadata Assertions про Твір: назва, автор, начитувач, серія, позиція.
Правила — за шаблоном конкретного каналу, фікстурні тести з реальних постів;
нерозібраний залишок лишається сирим текстом і ніколи не вигадує автора.
_Avoid_: серверний LLM-прохід, вигаданий автор, вільний LIKE-пошук як ідентичність

## Source refusal and replacement (ADR-0037)

**Source Audio Refusal**:
Особисте, несинхронізоване рішення слухача, що одне джерело (за `sourceId`)
більше не постачає аудіо: його Sources ніколи не пропонуються — жоден probe,
жоден автоматичний Play, жодне завантаження, — але джерело лишається
повноцінним джерелом метаданих: секції, «Новинки», union, обкладинки,
збагачення тривалості. Наявні Source рядки лишаються приспаними; відміна
відмови повертає їх без повторного імпорту. Джерело-специфічне й абсолютне —
не Tombstone (той блокує ввесь Твір разом із метаданими), не відмова на клас
браузерних джерел, без браузерного виходу всупереч відмові.
Окремо від вибору слухача, **скам-джерело** (`scam` у Реєстрі джерел) відмовлене
вбудовано й назавжди: жодна дія не може його дозволити, жоден запис у базу не
проходить, а наявні фальшиві Sources/глави/Edition чистить стартовий пас —
картка Твору лишається чесним «аудіо недоступне».
На транспортній межі аудіо з `4read.org` та його піддоменів також відмовлене,
незалежно від `sourceId` картки. За останнім рішенням слухача книжкове аудіо
з `reasd.org` дозволене, але його каталог `/notice/` і файл
`4read-notice.mp3` заблоковані до запиту, включно з редиректами.
HTML, метадані й обкладинки не блокуються; Soundbooks, Lihtar та інші
джерела не відмовляються цілком (ADR-0037).
_Avoid_: Tombstone за Твором, відмова на клас, синхронізація, браузерний вихід всупереч відмові, скам-джерело як вибір слухача

**Replacement Mapping**:
Відома аудіозаглушка `reasd.org/notice/4read-notice.mp3` не є Source:
спільний HTTP-транспорт блокує її прямий URL і редиректи до неї до запиту
заглушки. Плеєр один раз шукає сумісне інше дозволене джерело, спершу серед
Sources того самого Edition. Заміна зберігає Chapter і позицію; відмовлене
джерело, інша начитка чи сама заглушка не можуть бути заміною.

Мапування Твору, чиє аудіо відмовлене чи відсутнє, на джерела інших джерел —
лише при торканні книжки: спершу нуль запитів по локальній union, спільному
SearchCache і локальному індексі творів, за промахом один паралельний
пошуковий залп усіма прямими джерелами, зведений за MergeKey і мемоїзований
6h/15m як вердикт Твору. Індекс може нести і session-backed BROWSER-джерело:
такий матч придатний лише за живої першосторонньої сесії (вона — робочий
транспорт, не нові браузерні двері); без неї запис пропускається. Узагальнення
Cross-resolve (#469): той самий шов і дисципліна, всі прямі джерела замість
одного. Медіатека мапується поступово сама; фонового обходу й пакетного
мапування не існує. Чесна невдача — «аудіо недоступне» плюс Source Watch, а не
браузерні двері.
_Avoid_: фоновий обхід, пакетне мапування, пошук на кожне джерело окремо, вигадане аудіо, нові браузерні двері з мапування

**Narration Claim**:
Явна претензія слухача, що Source, знайдений мапуванням, — та сама начитка,
що й наявний Edition без назви наратора: так пере-прив'язує Source до
наявного Edition (прогрес несесться), а начитувач заповнюється твердженням
знайденої сторінки. Без претензії знайдена начитка лишається власним Edition
у «Інших начитках». Збіг кількості розділів ніколи не є доказом тотожності
начитки — це фабрикація; збіг названих нараторів причіплюється сам (ADR-0007).
_Avoid_: автозлепка за топологією, вигаданий наратор, другий прогрес для тієї самої начитки

**Source Watch**:
Локальне, несинхронізоване спостереження за Твором, чиє аудіо зараз ніде не
грає: перевіряється безкоштовно на вже наявних оновленнях union/фідів і
вердиктах мапування, без власного циклу опитування. Поява джерела
(збіг за MergeKey) — подієве сповіщення; тап імпортує звичайними дверима.
Мовчазного авто-імпорту не буває. Канал цього сповіщення зветься «Чекає на
джерело» і не має нічого спільного зі станом надсилання «Шукаємо джерело»,
який сам нічого не постить.
_Avoid_: мовчазний авто-імпорт, власний опитувальний цикл, спільна вимога,
плутання каналу «Чекає на джерело» зі станом надсилання

## Metadata

**Metadata Assertion**:
A provenance-bearing claim about a Work, Edition, Chapter, or Series supplied by a provider, embedded tag, folder structure, or recognition process.
_Avoid_: Canonical metadata, truth

**Metadata Override**:
A listener-authored replacement for a metadata value. It takes precedence over Metadata Assertions and survives source refreshes and rescans.
_Avoid_: Metadata Assertion, corrected source data

**Canonical cover**:
The one cover URL of a Work in the shared metadata base (`book_covers`, keyed by the Work mergeKey — one cover per Work, shared across narrations). Covers are URL-only (never rehosted) and curated/seeded first: the curated seed pours the bundled asset idempotently, untrusted device write-backs are deferred until AppCheck + reporting exist. Reads are client-first — a locally known cover wins, the shared base fills the gap and mirrors into the local database via the existing cover write path (`updateCoverImageUrl`), the source's own claim is the last resort; corrupt documents are misses (spec-30 T3, ADR-0020).
_Avoid_: per-source cover claims, rehosting covers, fabricated URLs

## App

**Release**:
A published build of the app itself, tagged `v<versionName>` on GitHub Releases — the single source of truth for the in-app update banner. Not a book concept: never use «version» for an Edition or narration (that word is reserved here).
_Avoid_: version (for an Edition), update feed

**App Locale**:
The language of the interface chrome — a dimension fully separate from the content Language that NEVER filters content (US12, ADR-0029). Android: `AppLocale` (Ukrainian default, `en` pins the context) with the full `values-en` resource set (381 keys of parity, incl. the hardcoded-literal migration). Web: the typed uk/en dictionary `i18n/strings.ts` (key parity at compile time) with `locale.ts` device resolution — English on English-speaking devices (US15) — and a persisted manual override in the header. EN/UA badges on cards show the rendition's Language, not the App Locale.
_Avoid_: UI language filtering content, locale stored in sync, UI strings mixed with content metadata

**Crash Reporting Consent**:
The listener's durable choice for anonymous production crash reports: `UNDECIDED`, `ALLOWED` or `DENIED`. A report held after the first fatal crash or ANR stays on-device until that explicit choice. The diagnostic context is only five bounded facts (`app_visibility`, `playback_state`, `playback_service`, `audio_origin`, `cast_active`); it never carries listener identity, book/media identity, a Source URL, Listening State or arbitrary logs (ADR-0025).
_Avoid_: analytics consent, implicit opt-in, user identity, listening history

**Unexpected Playback Exit**:
A controlled nonfatal diagnostic created on the next launch when Android 11+ records an actionable OS/resource/signal process exit and the last bounded process summary says playback was `PLAYING` or `BUFFERING`. It follows Crash Reporting Consent and carries only the exit reason enum, status, process importance, RSS/PSS, app/Android versions and the same five bounded context facts. A timestamp plus a stable hash is a local deduplication watermark, not report content (ADR-0025).
_Avoid_: fatal crash or ANR, user-requested stop, raw trace, exit description, media identity

**Подієве сповіщення** (Alert Notification):
Локальне сповіщення про те, що сталося й варте уваги слухача: поява джерела
для відстежуваного Твору, новинки від збережених людей. Слухач може заглушити
його в застосунку — але заглушення зупиняє сповіщення, ніколи не саму фічу:
спостереження й збереження працюють далі, а стан у застосунку оновлюється.
Тап веде туди, про що сповіщення сказало (сторінка Твору, новинки названої
людини), і ніколи не в загальну стрічку.
_Avoid_: сповіщення як дозвіл на фічу, тихе зняття спостереження, тап у нікуди

**Службове сповіщення** (Service Notification):
Сповіщення, що супроводжує вже запущену роботу — завантаження або програвання.
Його вимагає Android, поки робота триває, тож слухач не може вимкнути його в
застосунку: застосунок показує його лише для читання і чесно пояснює, чому.
_Avoid_: попередження, вимикальне службове сповіщення

## Listener relationship

**Library Entry**:
A listener's personal relationship to one Work — the one place a book becomes
"mine". It exists only when the relationship began with Personal Intent
(ADR-0047/ADR-0063); an automatic pass — the catalogue seed, a catalogue sync,
or a technical card open — creates no personal link. (The automatic pass may
keep a hidden anchor row in the same table so the Work stays reachable; that
anchor is not a Library Entry and no personal surface reads it.) It carries how
the relationship began (the origin fact), the favourite flag, and Metadata
Overrides. It carries no position: audio position stays in the Listening State,
reading progress in a Readthrough. Removing a Library Entry does not erase the
underlying Work, Editions, or Sources.
_Avoid_: Book, collection item, a relationship created by opening a card or by a catalogue sync

**Reading Format**:
Побутова форма, у якій людина читає чи слухає один твір: папір, електронна
книга або аудіо. Це властивість одного Readthrough, ніколи не Work і ніколи
не Reading State: той самий твір можна одночасно читати на папері й слухати,
і кожен формат веде власний прогрес. Аудіо — єдиний формат, чия позиція
живе в Listening State, бо єдиний має Edition.
_Avoid_: media type, content type, формат як стан, Edition як формат

**Readthrough**:
Один прохід людини одним Work в одному Reading Format, який належить
Library Entry цього Work. Несе власний Reading State, дати, журнал записів
прогресу й власні одиниці — сторінки, відсотки та час ніколи не
перераховуються між собою. Завершення одного Readthrough не завершує інший;
повторне читання починає новий Readthrough, зберігаючи попередній в історії.
Аудіо-Readthrough посилається на наявний Edition і не має другої правди про
позицію.
_Avoid_: session, attempt, progress, reading (без означення), Listening State

**Reading State**:
Стан одного Readthrough: «Хочу прочитати», «Читаю», «Прочитано», а також
«Відкладено» і «Не завершено». Обирається явно й ніколи не рухається сам —
пропущений день чи довга пауза не змінюють стану. Незалежний від Reading
Format, доступності аудіо, завантаження й членства в добірках. Для аудіо та
сама поверхня підписується «Слухаю» / «Прослухано», не заводячи другої
правди.
_Avoid_: прогрес як стан, автозавершення паузою, окремий стан на формат

**«Мої книги»** (Personal Library):
Поверхня особистого вибору: усі формати, полиці Reading State, власні
добірки, обране, збережене й «Мій рік». Будується на Library Entries,
початих явною дією слухача (ADR-0047); твір, який лише перелічено з
каталогу, лишається доступним для відкриття, але не вдає особистий вибір.
_Avoid_: Медіатека як синонім локальної бази, автосід як особиста книжка

**Personal Intent** (особистий намір):
Явна дія слухача, яка починає Library Entry: збереження книжки, вибір стану
«Хочу прочитати», власний імпорт файлу чи папки, позначка «в обране» на
картці, фактичний початок відтворення твору. Саме вона, а не поява рядка в
локальній базі, робить твір особистим (ADR-0047/ADR-0063).
_Avoid_: імпорт як намір, автосід, технічне відкриття картки, перегляд
сторінки як збереження

**Технічна матеріалізація** (Technical Open):
Тимчасове матеріальне втілення Твору з Дзеркала каталогу — `audiobooks`,
Edition, Chapter і Source — щоб сторінка книги та плеєр працювали для
книжки, якої слухач ще не зберіг. Особистого зв'язку не створює й не
потрапляє в «Імпортоване»: це не вибір, а механіка перегляду (ADR-0063).
Фактичний початок відтворення перетворює її на Personal Intent.
_Avoid_: Library Entry, «моя книга», кандидат на тріаж

**«Імпортоване»** (Unclassified Import):
Тимчасовий підрозділ «Моїх книг» для Library Entries, чиє походження не
відновлюється з наявних даних. Записи тут видимі з поясненням і не вдають
особистий вибір; людина підтверджує їх як особисті або прибирає. Це не друга
бібліотека: підрозділ має спорожніти, а не стати постійним домом.
_Avoid_: друга бібліотека, автосід як пояснення походження, безмовне приховування старих рядків

**Listening State**:
A listener's progress, bookmarks, completion state, and playback preferences for one Edition. It is independent of the Source currently used to play that Edition — its row is keyed by Edition alone, so a Source switch never forks progress.
In the Web Client, actual audio position comes from HTMLAudioElement.currentTime, and natural completion from the current confirmed media session's ended fact (ADR-0059). Wall time never advances Chapters or seeks audio; explicit seek/load/Smart Rewind remain commands. An end-of-chapter sleep timer stops at that media boundary before any next Chapter starts.
_Avoid_: Library Entry, playback progress

**Нагорода** (Achievement):
Локальна особиста відзнака за підтверджений поступ слухача. Один знімок
AchievementProgressSource живить декларативний каталог і чистий оцінювач;
здобуте зберігається ідемпотентно, а повідомлення з’являється тихо лише на
активній поверхні. Невідомий історичний факт не вгадується. Години спираються
на verifiedListenedMillis фактичного монотонного часу відтворення, а не
позицію, швидкість чи старий приблизний лічильник (ADR-0060).
_Avoid_: бейдж за вхід, streak-покарання, рейтинг слухачів, приватна історія у cloud sync

**Відстежуваний твір** (Tracked Work):
Library Entry над Work без жодного Source: твір живе в Медіатеці з чесним станом «аудіо недоступне», ручна позначка «Прослухано» фіксує слухання поза Слухайкою; поява аудіо підсвічується Source Watch і мапуванням та імпортується звичайними дверима без авто-імпорту. Зовнішня база дає лише Work-рівень Metadata Assertions (назва, автор, обкладинка), ніколи не доказ аудіо.
_Avoid_: полиця прочитаного, Goodreads-трекер, текстова книжка як каталог, аудіо-поля ззовні

**«Прослухано» (Listened)**:
Стан завершення одного Listening State, який слухач може виставити й прибрати вручну, а не лише автоматично дійти до кінця. Це аудіо-обличчя Reading State «Прочитано» для аудіо-Readthrough цього Work, а не друга правда й не окремий стан: ручна позначка виставляє той самий прапорець завершення, а не другий маркер поруч. Поверхня «Прослухано» — це «Мої книги», відфільтровані за завершенням; це не «Добірка слухача» й не кураторська колекція.
_Avoid_: окремий ручний маркер прослуханого, `listened` поруч із `isCompleted`, друга правда завершення, плутання з «Добіркою слухача»

**Smart Rewind**:
The Listening State rule that a resume position steps back by how long the pause lasted. One rule serves both in-session resume and resume across restarts.
_Avoid_: sleep timer, resume offset

**Tombstone**:
A durable record that a listener intentionally removed or rejected a relationship, preventing imports, catalog refreshes, or sync from silently recreating it. Its identity anchors at the Work: one tombstone blocks every Edition and Source of that Work.
_Avoid_: Missing Source, unavailable file

**Progress Sync**:
The rule that one listener's Listening State mirrors across that listener's own linked devices, resolved last-write-wins by server time. It exists only between devices the listener deliberately linked and never carries Library Entries, Metadata Overrides, or anything belonging to another listener.
_Avoid_: backup, history upload, library sync

**Web Client**:
The browser surface of Слухайка — installable to the iOS home screen — where a listener browses the Source Catalog, plays Editions, and keeps a Listening State exactly like any other device. There is one listener relationship model across platforms; the Web Client introduces no second kind of profile. Surface parity with Android is the standing bar (ADR-0034): the same screens, the same canonical component vocabulary (React equivalents of the v1.4 system — never a web-second vocabulary), and the same data after deliberate linking; mechanically impossible platform differences are recorded honestly in the delivery spec's delta ledger, never papered over.
_Avoid_: mobile site, native iOS app, companion viewer, a web-only second vocabulary

**Listener Review**:
The one shared review («Відгук») a listener may leave per Work — a required 1–5 star rating plus optional bounded text and an optional narration tag (`editionTag`). Anchored at the Work mergeKey like Canonical covers; document identity `workId_uid` in the shared base's `book_reviews` collection makes double-voting impossible by construction. The headline score above the cards is the honest flat average over every source WITH a rating and every review (ADR-0022); a source's own ★ stays a separate row. A source page's visitors' comments are NOT reviews — they render as a plainly-labelled simple subblock, never mixed into community cards.
_Avoid_: source visitor comment, fabricated zeros

**Narration Rating**:
The listener's stars-only verdict (1–5) on one Edition of a Work — «як мені ось ця озвучка» — beside, never instead of, the Work-level Listener Review. One rating per (Work × Edition × listener); document identity `workId_uid_editionId` in the shared base's `edition_ratings` collection makes double voting impossible by construction, with the review's security model mirrored rule-for-rule (public read, owner-only writes under App Check, shape gate). Narration averages render by the narrator's name and on «Інші начитки» cards; they NEVER feed the book's headline average or recommendations (ADR-0023).
_Avoid_: mixing into the headline average, edition-scoped Listener Review (the old wording), stars + text

**Recommendation Preference**:
An explicit, local-only listener verdict that changes discovery ranking without changing a Work, Library Entry, Listening State or Listener Review. It is one of `HIDE_WORK`, `REDUCE_SIMILAR` or `HIDE_AUTHOR`, keyed by normalized Work/author identity and reversible from recommendation settings. It stores no embedding or listening history.
_Avoid_: deletion, tombstone, implicit dislike, server-side listening profile

**Person Bookmark**:
A local listener relationship with one canonical Author or Narrator, keyed by `(role, deterministic id)`. Both roles use the Author Identity normalizer, while distinct `author` and `narrator` id prefixes prevent cross-role collisions. The bookmark owns notification preference and seen/notified timestamps; it remains useful without network or Firebase.
_Avoid_: Work bookmark, raw display name as identity, mandatory cloud relationship

**Recovery Code**:
The encoded credential pair of the silent anonymous profile («Код відновлення профілю»), shown in ⚙️ Профіль only behind BiometricPrompt and accepted on a fresh install — or in the Web Client — to restore or link the same uid. Surviving reinstall also rides Android Auto Backup of the generated credentials and the Firestore `device_bindings` silent restore — the binding exists ONLY for recovery of one's own profile, written solely for the caller's own uid. Its document key is a SHA-256 of the versioned namespace `slukhayka/device-bindings/v1` and the device's ANDROID_ID, never the raw id, because exact document lookup is public before auth exists (#1738). Rules permit `get` only for 64 lowercase hex characters, deny collection listing and deny access to old raw-id documents; they validate the key shape, not its derivation. Old documents remain stored until a separate administrative cleanup.
_Avoid_: login screen, hardware identifiers (IMEI), password reset

## Playback

**Smart Rewind**:
One pure rule (`SmartRewind.rewoundPositionMs`): the longer the pause, the further back playback resumes (tiers of 3/12/25 s), clamped at zero. It serves both the in-session resume (live engine position) and the across-restart resume (persisted Listening State), so the two paths can never drift (ADR-0003).
_Avoid_: per-path rewind logic

**Self-healing stream URLs**:
A 404/403 stream failure re-resolves the book's source page through the `LibraryImport.refreshStreamUrl` door and retries ONCE with the fresh URL — the pure `StreamHealPolicy` decides (404/403 + heal budget of one per user-initiated chapter prepare). The index pairing heals only while the page still serves the other chapters at their own indices (a reordered page never heals — it would play the wrong chapter). An exhausted budget surfaces the honest «Книга недоступна» state — never a fabricated retry (ADR-0019).
_Avoid_: heal loops, retrying the same dead URL, index-based healing on reordered pages, synthesized substitute audio

**Seek Session**:
The one local gesture that turns a drag on the chapter slider into exactly ONE player seek. While the finger is down the slider label renders a local preview — a pure function (`SeekSession.commitPositionMs(fraction, exactDurationMs)`) of the finger's fraction and the chapter's exact millisecond duration — and the player hears only the release (`DragInteraction.Stop`); a cancelled drag commits nothing (`Cancel`), while a TalkBack `SetProgress` or a tap on the track commits immediately because there is no release. Preview seconds and the committed millisecond position are derived from the SAME exact `playerState.durationMs`, so the time under the finger is the second the seek lands in; feeding either side a duration truncated to whole seconds would let them disagree by one second (~25 % of scrub positions, #1571/#1569). The book ruler stays read-only (the #1490 refresh kept ONE adjustable control in the player).
_Avoid_: a seek per move, previewing from a duration truncated to seconds, restoring a second adjustable slider

## Architecture

**Module reads**:
Screens read the six deep modules' flows and suspend functions directly — `module.flow.collectAsState(...)` for flows, `rememberCoroutineScope().launch { module.suspendFun(...) }` for actions. MainViewModel keeps only composition, navigation and orchestration; the pure download/import outcome messages and the resume start-position decision live in `ui.library` (`OutcomeMessages`, `computeResumeStart`) with JVM tests (ADR-0008). Person Bookmarks is the sixth module and is composed once in `App`; it has no network dependency.
_Avoid_: forwarding StateFlows, 1:1 ViewModel forwarders

**Works and Library Entries**:
`audiobooks` is ONE concept — the metadata of the user's copy. The Work identity (mergeKey, series) lives in `works` (the shared spec-23 table, #142), the Library Entry (isFavorite, createdAt, downloadProgress) in `library_entries` (one row per audiobooks row, `workId` linking to the Work), and the per-book speed in the Listening State row (`playback_progress.preferredSpeed`). DAO reads join all three and fill `@Ignore` projections on `AudiobookEntity` (via the `BookRow` projection), so the UI keeps reading one shaped row while the persisted columns are gone (ADR-0009).
_Avoid_: fused columns on audiobooks

**Local facet projection**:
The indexed Room read model used by «Огляд» filters. Work facets carry canonical author/series references and indexed genre memberships; every genre membership is Source-owned, and a strictly newer Source document atomically replaces that Source's whole set (including an empty set) while equal/older replay is a no-op. Edition facets separately carry narrator, language, duration bucket, chapter count, full/abridged status and an expiring availability assertion. Edition availability is atomic (available, observed-at epoch milliseconds and bounded TTL), is stale at exact expiry, and never moves onto Work. Raw genre assertions keep their exact Source text, assertion identity and observation provenance beside the derived relation. `LocalFacetWriter` is the one bounded transactional write door for both local raw normalization and canonical shared assertions, and `WorkFacetFilter` is the frozen Paging query contract: values inside one dimension are OR, dimensions are AND, and an empty dimension is unfiltered. It is a projection of Metadata Assertions, never a replacement Work, Edition or Source.
_Avoid_: free-form `LIKE` filters, genre text as identity, duration on Work, direct facet-table writes from sync

**One Source seam, one HTTP transport**:
Captured-page import is a [SourceAdapter] capability — `parseCapturedPage(html, url)` with a "not mine" default; the WebView-pattern adapters (4read, sluhay) override it under one name and no import door downcasts to a concrete adapter. All HTTP goes through the shared [HttpFetcher] on the ONE shared OkHttp client (pool, identity, route, DoH): it serves text (`getText`) and binary streams (`getStream`), and the offline download loop consumes the stream method — every request carries the device's browser identity (the real system WebView User-Agent, static fallback on JVM; superseding ADR-0006's dedicated download agent) and rides the listener's network privacy route (spec-38), never silently falling back to direct. Domain names resolve through encrypted DoH with a transparent system-resolver fallback (spec-38 T4) — one decision independent of the chosen route, on by default. Offline downloads ride the human-rhythm pacing from the privacy door (`PacingPolicy`: random pause + per-domain burst budget; the loop owns no thresholds) so bulk fetching never looks like scraping (spec-38 T5). The relay prototype (spec-38 T6) is just another resolved route: requests are rewritten `<base>?url=<target>` at the transport's single request-shaping seam, never a default; a route WebView cannot carry refuses the browser instead of going direct. The source-browser WebView sessions ride the SAME route through the official webkit proxy controller and keep the same session hygiene (third-party cookies rejected, geolocation/sensors denied). WebView keeps its durable first-party cookie jar across restarts so a solved Source session serves future lists too; cookies stay host/origin-bound in CookieManager and are never copied or serialized by the app. The listener can explicitly clear only one Source's allowlisted hosts. Per-source header rules (Referer) stay beside the transport in the source package.
_Avoid_: per-adapter captured-page methods, raw HttpURLConnection in modules, app-named User-Agents, system-DNS lookups for transport hosts, special-cased relay branches outside the door, WebView sessions off-route

**Browser recovery engine**:
The one shared recovery flow for every Browser Source: hidden page load behind the Player, bounded attempt, challenge-only reveal, captured-page import through `parseCapturedPage`, coordinator-verified playback verdict, source-scoped cookie jar. Per-source facts (allowlisted hosts, audio hosts, search door, notices, manifest probes, release permission) come from the source's Browser Recovery Profile; no screen or gate branches on a hard-coded source id. First-party cookies remain only in WebView's durable, host-bound cookie jar.
_Avoid_: unbounded hidden recovery, full browser chrome during automatic
recovery, track replacement by request-arrival order, cross-source cookies,
resetting progress during recovery

**Web Transport**:
The web-side transport door for the Web Client: it resolves Source pages into structured catalog and book data server-side, and relays an audio stream only when the Source refuses direct playback. Direct-to-source audio is the default path; relaying everything is not this concept.
_Avoid_: full-traffic proxy, client-side CORS workarounds

**Проксі відтворення**:
Вбудований HTTP-сервер на телефоні, який віддає байтами аудіо для зовнішнього
приймача й сам фетчить апстрім крізь єдиний транспорт (`HttpFetcher`),
зберігаючи per-source `Referer`, приватний маршрут і самозагоєння стрімів.
Приймач грає `http://<телефон>:<порт>/<токен>/...`; проксі релеїть байти
дослівно (403 на неправильний токен, 416 на недосяжний діапазон, 502 на
невдалий апстрім) і ніколи не фабрикує тіла.
_Avoid_: прямий fetch приймачем, друга мережева дорога, hosted-ресивер як транспорт

**Приймач**:
Зовнішній пристрій відтворення (Chromecast/ТВ), який грає аудіо з Проксі
відтворення на телефоні й ніколи не ходить в інтернет сам; телефон лишається
джерелом байтів і пультом. Втрата приймача завершує сесію, а локальний рушій
перепідготовлює відтворення `PAUSED` на дзеркальній позиції.
_Avoid_: приймач як окреме джерело, каст повз телефон-проксі, тихий фолбек на телефон

**Bibliographic Work, Edition-owned narrator**:
The Work is `title|author` — the mergeKey carries NO narrator. The narrator is an Edition (rendition) property: it lives on `editions` and on the audiobooks row (the user's copy of one rendition), never on `works`. The Edition id hashes `mergeKey|narrator|language`, so two narrations of one Work never share listening state (ADR-0001) even though they share the Work (ADR-0010).
_Avoid_: narrator in the mergeKey, narrator on the Works row

**Multi-Edition library**:
Import dedup is per RENDITION (Edition id), not per Work — the same narration merges into its card, a DIFFERENT narration of the same Work creates a NEW card of that Work (own audiobooks row, own Library Entry under the same `workId`, own Edition/chapters/sources/tracks/progress). The book page lists the other rendition cards in the «Інші начитки» block via the pure, JVM-tested `siblingNarrations` (ADR-0011). No schema change — the v16 split already allowed several entries per Work.
_Avoid_: one card per Work with unreachable second narrations

**Smart collections**:
The «Колекції» Огляд block is curated external lists (Нобелівські лауреати, Шевченківська премія, Букер) shipped as static JSON assets (`assets/collections/`), matched locally against the Media Library’s Works for personal lists, or against the Catalog Mirror for thematic discovery in «Огляд» (#1826). The strict decoder (`CollectionJson`) and the matcher (`CollectionMatcher`) are pure JVM; the matcher reuses the MergeKey normalization plus diacritics (Cyrillic-preserving) and parenthetical-annotation trimming, requires author agreement, and hides non-matches (author-only fallback for title-less entries). `SourceCatalog.smartCollections` is recomputed on the SAME trigger as the union (`refreshUnifiedCatalog`); empty collections are dropped, nothing about the match itself is persisted — no schema change (ADR-0012).
_Avoid_: network lists, Room persistence of match results, a personal collection row for a book the listener does not have, catalog discovery presented as ownership

**Live collections**:
The same matcher also consumes LIVE lists over the `LiveCollectionSource` seam (keyless OpenLibrary trending → «Популярне зараз»; sluhay.com.ua most-viewed → «Популярне у sluhay.com.ua»; sound-books.net top-100 → «ТОП-100 sound-books», spec-37), fetched through the shared HttpFetcher on the union refresh, TTL-cached per source like the feeds, best-effort (failure → no collection, never a broken refresh). Static + live feed `matchAll` against the Media Library for personal lists and separately against the Catalog Mirror for thematic discovery (#1826); the JSON parser behind the assets is the shared pure-JVM `MiniJson` (ADR-0013).
_Avoid_: raw connections in live sources, live lists persisted to Room as a collection row

## Discovery surfaces (spec-28)

**Personal Recommendation**:
Твір, запропонований слухачеві для наступного прослуховування з урахуванням його смаку, зокрема вже доданий у медіатеку, але ще не розпочатий. Кандидати приходять із Дзеркала каталогу та Медіатеки; рекомендація без імпорту відкривається тапом через звичайні двері імпорту. Персональні рекомендації допомагають швидко обрати цікаву книгу й залишають місце для відкриття незнайомих авторів.
_Avoid_: загальна популярність як доказ особистого смаку, рекомендація як гарантія вподобання

**Recommendation Set**:
Упорядкована добірка персональних рекомендацій, яку слухач переглядає в «Огляді» зі стабільним порядком карток. Повернення зі сторінки книги продовжує той самий перегляд зі збереженням добірки та місця.
_Avoid_: Feed Snapshot, безперервне перемішування видимих карток

**Successful Recommendation**:
Вибір із рекомендацій, після якого слухач реально почав твір і продовжив його слухати в інший день або завершив. Явна низька оцінка твору переважає це поведінкове свідчення вдалого підбору.
_Avoid_: відкриття картки як успіх, непідтверджений успіх як негативне вподобання

**Рейтинг медіатеки** (Library Rating Chart):
Впорядкований за спільною середньою (ADR-0022) список Творів медіатеки; у рейтинг входять лише твори з хоч одним свідченням — джерельною оцінкою або відгуком слухача. Твір без свідчень у рейтингу відсутній, а не отримує нуль. Це не чарт джерела і не список усього каталогу.
_Avoid_: rank за замовчуванням, нуль за відсутності оцінок, чарт 4read

**Exploration Recommendation**:
Персональна рекомендація, яка знайомить слухача з твором поза найочевиднішим продовженням його звичного смаку. Має підставу очікувати інтерес слухача, зокрема змістовий зв’язок або спільні вподобання інших слухачів.
_Avoid_: випадкова книга заради квоти, гарантія нового вподобання

**Collective Preference Pattern**:
Закономірність у вподобаннях кількох слухачів, що допомагає пропонувати твори за їхнім спільним досвідом. Доповнює власні вподобання слухача та змістову схожість творів; внесок у спільне навчання є добровільним.
_Avoid_: загальна популярність, змістова схожість, гарантія вподобання

**Collective Work Graph**:
Сукупність підтверджених спільними вподобаннями зв’язків між творами, що доповнює особистий підбір слухача. Містить зв’язки творів, а особисті історії належать Recommendation Profile.
_Avoid_: список схожих людей, персональна історія, граф джерел

**Recommendation Profile**:
Добровільно створений серверний профіль власних оцінок, початкових вподобань і досвіду прослуховування для поліпшення рекомендацій. Слухач може видалити цей профіль; відмова від нього зберігає локальні персональні рекомендації.
_Avoid_: публічна медіатека, Listening State, повністю анонімний список

**Recommendation Participation**:
Окрема добровільна згода слухача на передавання визначених власних сигналів і результатів підбору для поліпшення рекомендацій. Її відкликання припиняє внески й видаляє серверний профіль, зберігаючи локальні рекомендації та бібліотеку.
_Avoid_: Progress Sync, реєстрація, мовчазна згода через користування

**Recommendation Signal**:
Відомість про оцінку твору слухачем або про його прослуховування, яка впливає на персональні рекомендації. Явна оцінка твору переважає факт завершення та прогрес при визначенні вподобання.
_Avoid_: прослухано означає сподобалося, оцінка озвучення як оцінка твору

**Initial Taste Preference**:
Твір або жанр, який слухач сам позначив як такий, що йому подобається, під час необов’язкового початкового налаштування рекомендацій. Дає початкове уявлення про смак до появи історії в застосунку й впливає на порядок рекомендацій.
_Avoid_: Listener Review, Listening State, позначка «прослухано», жанровий фільтр каталогу

**Recommendation Outcome**:
Спостережений результат одного показу персональної добірки: вибір, реальне слухання, продовження, завершення або явна оцінка. Дозволяє перевіряти користь підбору; непідтверджений успіх сам по собі не означає несхвалення твору.
_Avoid_: клік як доказ задоволення, Recommendation Signal за будь-якої відсутності дії

**Private recommendation adaptation**:
Локальне уточнення персональних рекомендацій за власними вподобаннями й досвідом слухача. Працює незалежно від його участі у спільному навчанні та від наявності серверного Recommendation Profile.
_Avoid_: Recommendation Profile, пауза або незавершення як явне несхвалення

**«Новинки» медіатеки**:
The one Огляд rail of recent arrivals: the listener’s recently imported Works (auto-seeded or manual), Work-deduplicated, with a per-Source badge on each card. It is computed from Library Entries alone — a Source’s own new-arrival feed is never rendered (spec-28 #192, Рішення C).
_Avoid_: per-source «Нове» rows, source new-arrival feeds, duplicate arrival rails

**«Серії» index screen**:
A pushed screen listing every Series present in the Media Library, deduplicated; tapping one opens the series page, whose books come from the Media Library while its neighbours may be revealed from the Catalog Mirror as discovery. No new series data source — it only indexes the Works the listener already has (spec-28 #189).
_Avoid_: inline-only series row, new series data source, a series row with no library book

**«Колекції» index screen**:
A pushed screen listing every curated collection (smart + live) matched against the Media Library (Нобелівські лауреати, Шевченківська премія, Букер, live lists); a collection shows only Works the listener already has, and tapping a book resolves-and-plays it exactly like the inline collection cards — the move changes location, not behaviour (spec-28 #190).
_Avoid_: duplicated collection behaviour, new collection data source, a personal collection row for a book the listener does not have, catalog discovery presented as ownership

**Content Language Preference**:
The local-only set of content languages shown in discovery: every known language on by default («Усі»), an empty selection means ALL, and a card is hidden only when every Edition of its Work carries a known language outside the selection. Rows with an unknown language stay visible under any selection (US17, ADR-0029). The offered languages are the ones with actual content, on both platforms. Android: `ContentLanguagePrefs` → `SourceCatalog.contentLanguageSelection` plus the «Мови контенту» destination and the «Мова» chip opening the same multiselect. Web: `contentLanguagePrefs.filterWorksByLanguage` plus language chips. It never syncs and never touches Listening State. In Android’s explicit «Усі книжки» scope (#1826), the catalog has its own visible language filter rather than an additional hidden intersection with this preference. Clearing that catalog filter shows all admitted languages; it does not change the preference used by recommendations, search or other surfaces.
_Avoid_: server-side preference, hiding unknown-language rows, an all-off state, a hardcoded two-language toggle

**First Language Choice**:
The one-time first-run question «якими мовами хочеш книжки»: the listener sees the languages in the local catalog, using the signed bundled snapshot when the database is empty. All start selected. «Лише українські» and «Усі мови» finish immediately. Skipping keeps all languages. Any answer — explicit selection or quick action — is terminal: persisted locally, never re-asked across restarts, and an already-narrowed preference counts as the answer. It replaces the earlier bilingual uk/en prompt and inherits its fires-once discipline. It shapes the Content Language Preference only; it never syncs and never touches Listening State.
_Avoid_: asking before any content exists, a second prompt after an answer, pre-selecting from the device locale

## v1.4 UI consistency (spec-27, ADR-0033)

**Canonical UI Components**:
The enforced code-level vocabulary of v1.4: one `PosterCard` (120×168 portrait with slots for author/duration/progress/caption/dismiss/download), one landscape `CycleCard`, one flat `BookRow` (64 dp cover, hairline progress, divider not border), one non-interactive `MetadataChip` (language/source/plain slots), two-level section headers (group + section with optional action/count) and two canonical empty/loading states. They replace the earlier twin implementations (`CatalogBookCard`, `UnifiedCatalogCard`, `CollectionBookCard`, `LanguageBadge`, `SourceBadgePill`, `TagPill`, `OverviewGroupHeader`, `CatalogRowHeader`, `IndexEmptyState`, …), which are deleted, not deprecated. The a11y contracts (panes, headings, 48 dp targets, focus-restore) live inside the components as mandatory behavior.
_Avoid_: per-screen card/chip/header reinventions, a fourth card type, dead canonical components referenced only by tests

**Shelf Management**:
The one «Керувати полицями» sheet on «Слухати» that owns reorder, hide and restore for the eight blocks (ADR-0015's mechanics, one chrome entry). It replaces the per-block ⋮ menus.
_Avoid_: eight identical ⋮ menus, hiding the manage entry inside a destination screen

**One Feedback Door**:
The book page's single entry to listener feedback: the «Відгуки» block (stars + text + narration tag). The post-completion prompt (ADR-0032) opens the same form automatically; the former «Ваші враження» button after the chapter list is gone.
_Avoid_: two competing feedback entries, an entry that bypasses the shared form

**Search Field on Roots**:
Android has one search pattern, and it is the permanently visible field above the content of every root that searches — Огляд first (#910), then Медіатека. There is no 🔍 toggle: ✕ only clears the query and the field stays on screen; Back clears the query first; opening a root never raises the keyboard by itself (ADR-0033, «Зміна рішення 2026-09-18»). Web still keeps the older collapsible gesture as a deliberate parity delta (ADR-0034), not as the shared Android pattern.
_Avoid_: two search patterns on sibling roots, a toggle that hides the field, «restoring» the collapsible gesture on Android, a second search row above the fold

## UX principles (spec-27)

The standing UI rules distilled from the four UX reviews (spec-27 #184). New screens must satisfy them; a change that violates one needs a recorded decision, not silence.

**One book, one card**:
Every Work renders as exactly one card on a screen — duplicate rows, raw SEO-suffixed titles, and the same book styled two ways at once are defects (write-path normalization + the one-time DuplicateWorkMerger; Listen cross-shelf dedup).
_Avoid_: «Трохи ненависті» + «… - АудіоКниги Українською» as two rows

**Destructive actions never look neutral**:
Deleting files is a red, explicitly-labelled action behind a confirmation quoting the exact scope (count + size). A refresh-looking button must never wipe data (ClearCacheConfirmDialog, ⋮ → «Завантаження та пам'ять»).
_Avoid_: «Очистити» next to neutral storage info without a dialog

**Numbers match the user's experience**:
A displayed count, percent or duration must be the truth the user can verify — the library counter is live (Room flow), the hero percent is cumulative, unknown durations render as absent, never «00:00» (ADR-0014).
_Avoid_: stale counters, in-chapter percent passed off as book progress, fabricated 4:00:00

**One tool, one place**:
Each capability has one obvious home: import is «+ Додати» (a sheet), genre filtering uses the catalog’s single facet mechanism: the «Жанри» browse entry opens that same catalog with a selected facet, and «Фільтри» edits that selection (#1826; supersedes the spec-42 #302 restriction on a genre browse entry), destructive delete lives in ⋮. Duplicate affordances (three genre rows, two import buttons) are the defect this rule kills.
_Avoid_: the same action reachable from competing buttons/chips

**A landing answers one question**:
Each tab answers one question — Слухати «що я слухаю?», Огляд «що знайти?», Медіатека «де мої книги?» — with its real content above the fold and the endless feed always last.
_Avoid_: discovery mixed into the listening tab, an infinite feed burying curated shelves

**Control-to-content ratio**:
Chrome rows (headers, chips, filters) stay a small fraction of the screen; content starts above the fold. When chrome grows, collapse it (rare filters into a sheet); the root's search field is the primary action and stays visible (ADR-0033).
_Avoid_: six stacked chrome rows before the first book

**Only truthful data**:
While a value is unknown, render the loading state («довантажуємо серію…»), not a provisional number; a failed resolution contributes nothing (best-effort, silent). Numbers only when they are real (ADR-0014).
_Avoid_: «1 книг у циклі» as a placeholder while resolution runs

**Rare actions live in secondary menus**:
Frequent actions are first-class buttons; rare or destructive ones hide in ⋮ / long-press / confirmation dialogs — reachable, never in the way.
_Avoid_: delete/share icons at the same rank as play

**Локальний змістовий підбір (пропозиція #1796)**:
Розріджена схожість відомих описів і метаданих Творів у Дзеркалі каталогу,
окремі позитивні й негативні інтереси та ротація відкриттів. Не потребує
нейромережі на пристрої або серверного профілю. Межі й приймання — ADR-0064;
задоволеність слухача не виводиться з успішних сценарних тестів.

**Граф змістової схожості (Content Similarity Graph, пробний #1796)**:
Публічні зв'язки Твір→Твір, обчислені зовнішнім воркером лише за метаданими.
Телефон завантажує однаковий для всіх обмежений артефакт і персоналізує
локально. Це не граф спільної поведінки слухачів і не Recommendation Profile.
Відсутній або прострочений граф не блокує рекомендації; локальний підбір
залишається резервом. Деталі формату й межі — ADR-0064.
