# Від «Фентезі» до звуку

26 грудня 2026 · [зріз main](https://github.com/Samuel-Ku/slukhayka/tree/30821a24) · 125 відкритих GitHub Issues. Перевірив тікети, коментарі й код. Застосунок на пристрої не запускав. Відкритий статус означає, що тікет лишився в черзі. Частина роботи могла вже потрапити в застосунок.

## Що заважає показати застосунок людям

1. **Пошук може збрехати, що книжки немає.** За [#2038](https://github.com/Samuel-Ku/slukhayka/issues/2038), коли джерело просить зачекати, Android може видати порожній пошук і запам’ятати неповний каталог на 24 години. У вебі [#2040](https://github.com/Samuel-Ku/slukhayka/issues/2040) описує, як під новим жанром лишаються старі книжки. Обидві помилки видно навіть з ідеальними обкладинками.
2. **Знайдена книжка може не заграти.** У [#1972](https://github.com/Samuel-Ku/slukhayka/issues/1972) є конкретний запис про Sound-Books. На 34:15 повторна спроба лишила слухача без звуку. Спочатку відтворити цей випадок на поточній збірці. Перевірити, що повтор працює, а інше джерело тієї самої начитки зберігає місце. Для іншого голосу запропонувати вибір і зберегти стару позицію окремо.
3. **Уже є куди вести з банера.** [«Жанри» відкриває загальні фільтри](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/app/src/main/java/com/slukhayka/audiobooks/ui/screens/HomeScreen.kt#L405-L429). [#1918](https://github.com/Samuel-Ku/slukhayka/issues/1918) змінює вигляд навігації. Жоден відкритий тікет явно не вимагає одного натискання на «Фентезі» з усіма джерелами. Пропоную відкривати той самий каталог з готовим фільтром. Видно вибраний жанр, кількість творів і дію «Усі жанри». Після повернення з книжки список лишається на місці.
4. **Жанр залежить від даних.** [Словник](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/app/src/main/java/com/slukhayka/audiobooks/data/facets/GenreIdentity.kt#L43-L50) об’єднує «Фентезі» й «Фантазія». Англійське Fantasy отримає [окремий ключ](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/app/src/main/java/com/slukhayka/audiobooks/data/facets/GenreIdentity.kt#L102-L108). Варто об’єднати ці написання й перевірити вже збережені записи. «Фантастика» залишається окремо. Книжка без жанру має бути в загальному каталозі й пошуку.
5. **Твір, начитка й джерело мають різні ролі.** За [ADR-0001](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/docs/adr/0001-separate-work-edition-source-and-listener-state.md) один твір може мати кілька голосів і майданчиків. У списку достатньо однієї картки. За [#968](https://github.com/Samuel-Ku/slukhayka/issues/968) збіг автора й назви сам по собі не дозволяє склеювати записи. [#1973](https://github.com/Samuel-Ku/slukhayka/issues/1973) показує, чому ім’я виконавця треба перевіряти до показу.

## Що означає «з усіх джерел»

[Реєстр](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/sources.json) описує 15 записів. Це не 15 повних пошукових каталогів. [Оновлення](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/app/src/main/java/com/slukhayka/audiobooks/data/catalog/SourceCatalog.kt#L531-L546) передає кожному адаптеру типовий ліміт 60 за один прохід. Дзеркало поповнюється й іншими шляхами. [Пошук](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/app/src/main/java/com/slukhayka/audiobooks/data/catalog/SourceCatalog.kt#L1130-L1156) може перевірити лише новинки, коли прямий запит порожній. Тож обіцяти всі книжки кожного сайту підстав немає.

| Джерела | Що врахувати |
|---|---|
| Sound-Books, Sluhay UA, audiobook-mp3, Lihtar, LibriVox, Audiobook.co.ua, Читайло, Knigi-Online, Читака | Прямий доступ за реєстром. Читайло покладається на збережений каталог і новинки, Audiobook.co.ua має обмежений пошук за тегами. Кожне джерело потребує окремої перевірки звуку. |
| Sluhay, SluhayKnigi, Ukrainian Audiobooks | Залежать від браузерного доступу. Перевіряти саме збірку для слухачів. Для Ukrainian Audiobooks [вхід у релізі закритий](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/app/src/main/java/com/slukhayka/audiobooks/App.kt#L1260-L1266). |
| 4read | У реєстрі позначено підміну аудіо. Виключити з обіцянки слухачеві. |
| Telegram | Спільна бібліотека й підтверджені надходження мають власні умови доступу. Публічний [попередній перегляд](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/app/src/main/java/com/slukhayka/audiobooks/App.kt#L1279-L1284) не дає наскрізного пошуку Telegram. |
| Локальні файли | Потрібен доступ до вибраної теки. Відновлення доступу описує [#1230](https://github.com/Samuel-Ku/slukhayka/issues/1230). |
| YouTube | Окремий шлях за посиланням. [#726](https://github.com/Samuel-Ku/slukhayka/issues/726) закрили з рішенням шукати на YouTube зовні. |
| Торенти | У коді та серед відкритих і закритих тікетів не знайшов пошуку роздач, відкриття magnet чи .torrent або відтворення через BitTorrent. [Сканер теки](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/app/src/main/java/com/slukhayka/audiobooks/data/imports/LocalFolderScanner.kt#L43-L65) приймає готові MP3, M4A, M4B, OGG, AAC від зовнішнього клієнта. [Доступ за посиланням на теку](https://github.com/Samuel-Ku/slukhayka/blob/30821a24/docs/adr/0061-local-folder-source-is-a-reference.md) потребує збереження оригіналів. |

## Як перевірити перед показом

На чистій установці відкрити «Фентезі» без запиту. Взяти два джерела з різними книжками й одну спільну книжку з двома голосами. Перевірити обидві унікальні книжки, одну картку спільної, обидва голоси й правильний лічильник. Звірити з пошуком за назвою при тих самих мовах. Знайти книжку за межами першої сторінки. Перемкнути жанр під час завантаження. Зімітувати відмову одного джерела, побачити решту книжок і повторити тільки невдалий запит.

Запустити справжній розділ, почути саме книжку, перейти до наступного, заблокувати екран, повернутися після перезапуску. Перевірити втрату мережі, альтернативу й локальну теку без мережі. Для кожного джерела записати назву, версію застосунку, шлях знаходження, умови входу, почутий розділ і позицію після повернення. Це запропонована перевірка, її ще не виконано.

## Де тікети перетинаються

- Закриті [#1826](https://github.com/Samuel-Ku/slukhayka/issues/1826), [#1846](https://github.com/Samuel-Ku/slukhayka/issues/1846), [#1848](https://github.com/Samuel-Ku/slukhayka/issues/1848) уже охоплювали каталог, пошук і добірки. [#1918](https://github.com/Samuel-Ku/slukhayka/issues/1918) не покриває доступ до конкретного жанру. [#525](https://github.com/Samuel-Ku/slukhayka/issues/525) стосується лише Sluhay UA.
- [#521](https://github.com/Samuel-Ku/slukhayka/issues/521) і [#533](https://github.com/Samuel-Ku/slukhayka/issues/533) пов’язані з [#1238](https://github.com/Samuel-Ku/slukhayka/issues/1238). Спільний каталог між пристроями й реальне відтворення треба приймати окремо. [#524](https://github.com/Samuel-Ku/slukhayka/issues/524) дає конкретний сценарій для Sluhay UA. Закритий [#1162](https://github.com/Samuel-Ku/slukhayka/issues/1162) не доводить роботу всіх джерел.
- [#1185](https://github.com/Samuel-Ku/slukhayka/issues/1185) і [#831](https://github.com/Samuel-Ku/slukhayka/issues/831) уже мають виконані частини. Звірити залишок перед повторним плануванням. [#1768](https://github.com/Samuel-Ku/slukhayka/issues/1768) і [#1872](https://github.com/Samuel-Ku/slukhayka/issues/1872) значною мірою дублюються. Для [#1767](https://github.com/Samuel-Ku/slukhayka/issues/1767) перевірити, що лишилося після закритого [#1874](https://github.com/Samuel-Ku/slukhayka/issues/1874).
- [#480](https://github.com/Samuel-Ku/slukhayka/issues/480), [#487](https://github.com/Samuel-Ku/slukhayka/issues/487), [#1796](https://github.com/Samuel-Ku/slukhayka/issues/1796) і [#1825](https://github.com/Samuel-Ku/slukhayka/issues/1825) стосуються якості рекомендацій. Вони не визначають, які книжки потраплять у повний жанровий список.

## Реєстр відкритих тікетів

Назви з GitHub. Кожен номер наведено в одній групі нижче. Перші групи стосуються основного шляху, далі йдуть суміжні роботи й перевірки.

### Пошук, жанри, автори й серії

- [#2038](https://github.com/Samuel-Ku/slukhayka/issues/2038) Відкладені запити шлюзу маскуються під порожній пошук і повний каталог — Огляд/каталог, Android
- [#1917](https://github.com/Samuel-Ku/slukhayka/issues/1917) Лічильник «Знайдені книги» показує лише прямі збіги, а список — усі результати, і з'являється при помилці — Огляд, пошук
- [#1918](https://github.com/Samuel-Ku/slukhayka/issues/1918) Ряд «Жанри / Автори / Серії / Мови» на Огляді використовує TextButton замість NavigationChip — Огляд, каталог
- [#1919](https://github.com/Samuel-Ku/slukhayka/issues/1919) Індекс серій показує порожній стан без завантаження і без дії повтору — Огляд, серії
- [#1916](https://github.com/Samuel-Ku/slukhayka/issues/1916) Назви мов каталогу форматуються локаллю мови, а не мовою застосунку — Огляд, фільтри
- [#2041](https://github.com/Samuel-Ku/slukhayka/issues/2041) Рядки сторінки автора — рукописний Row із іконкою людини замість канонічного BookRow і обкладинкою — Огляд → Автори, Android
- [#2039](https://github.com/Samuel-Ku/slukhayka/issues/2039) Всесвіт попередньої книги переписує рядок усесвіту на сторінці поточної — сторінка книги, серії
- [#1762](https://github.com/Samuel-Ku/slukhayka/issues/1762) Back: очищення пошуку «Огляду» зникає при скролі шапки
- [#1767](https://github.com/Samuel-Ku/slukhayka/issues/1767) UI: одне поле пошуку в «Огляді» й «Медіатеці»
- [#1235](https://github.com/Samuel-Ku/slukhayka/issues/1235) spec-900: the same two-pane book lists without an empty pane

### Джерела, спільний каталог, імпорт і дублікати

- [#521](https://github.com/Samuel-Ku/slukhayka/issues/521) Spec: collective catalog and a live Explore from direct sources
- [#524](https://github.com/Samuel-Ku/slukhayka/issues/524) sluhayua: on-demand search → sound → shared delta
- [#525](https://github.com/Samuel-Ku/slukhayka/issues/525) sluhayua: new arrivals, recommendations and collections on Explore
- [#533](https://github.com/Samuel-Ku/slukhayka/issues/533) acceptance: two installations, request budget, sound and fallback
- [#1238](https://github.com/Samuel-Ku/slukhayka/issues/1238) Collective catalog: server lease, collection identity and delta order
- [#620](https://github.com/Samuel-Ku/slukhayka/issues/620) Spec: deepen Source Catalog, Feed Snapshot and Listener Review
- [#968](https://github.com/Samuel-Ku/slukhayka/issues/968) Existing duplicate Works (different mergeKey) do not merge — an identity decision
- [#753](https://github.com/Samuel-Ku/slukhayka/issues/753) Spec: Community Library — Telegram as a source with community moderation
- [#831](https://github.com/Samuel-Ku/slukhayka/issues/831) Community Library T4: origin marks and the «From listeners» rail
- [#1185](https://github.com/Samuel-Ku/slukhayka/issues/1185) Spec: a local folder is a source by reference (no private copy, ADR-0061)
- [#1230](https://github.com/Samuel-Ku/slukhayka/issues/1230) A local book with an unreadable file: the door to device files must come first, not a network search
- [#2015](https://github.com/Samuel-Ku/slukhayka/issues/2015) Провал читання черги «Імпортоване» показує порожню чергу замість помилки — Медіатека Android
- [#1763](https://github.com/Samuel-Ku/slukhayka/issues/1763) Back у WebView-браузері: системний Back закриває сесію замість історії

### Вибір начитки, запуск, плеєр і повернення

- [#1972](https://github.com/Samuel-Ku/slukhayka/issues/1972) Плеєр: стрім зависає в BUFFERING на 34:15, «Ponów» не допомагає — Плеєр
- [#1975](https://github.com/Samuel-Ku/slukhayka/issues/1975) Прихований HERO («Продовжити слухати») лишає вкладку «Слухати» без транспорту — міні-плеєр приглушений безумовно
- [#1996](https://github.com/Samuel-Ku/slukhayka/issues/1996) Hero-кнопка показує «Продовжити» під час відтворення цієї книги — вкладка «Слухати», Android
- [#2033](https://github.com/Samuel-Ku/slukhayka/issues/2033) Тап по поточному розділу в шиті плеєра перезапускає розділ і вмикає звук
- [#2032](https://github.com/Samuel-Ku/slukhayka/issues/2032) Закладка зі сторінки книги записує позицію плеєра іншої книги
- [#1973](https://github.com/Samuel-Ku/slukhayka/issues/1973) Начитка — сирий ключ джерела «audiobookcoua narrator» замість імені — Слухати, сторінка книги
- [#1974](https://github.com/Samuel-Ku/slukhayka/issues/1974) Сторінка книги й плеєр не показують загальний час книги — Сторінка книги, Плеєр
- [#1769](https://github.com/Samuel-Ku/slukhayka/issues/1769) Плеєр: один прогрес і один годинник
- [#1761](https://github.com/Samuel-Ku/slukhayka/issues/1761) Back: кореневий BackHandler програє екранним (плеєр/панель не закриваються)
- [#1765](https://github.com/Samuel-Ku/slukhayka/issues/1765) UI: контент не ховається під міні-плеєром і статусбаром

### Медіатека й полиці Android

- [#1979](https://github.com/Samuel-Ku/slukhayka/issues/1979) Підсумок результатів Медіатеки не дає скинути пошук без збігів, а «Скинути фільтр» лишає активний запит — Медіатека
- [#1890](https://github.com/Samuel-Ku/slukhayka/issues/1890) Лічильник у шапці Медіатеки рахує начитки, а список — Твори: «2 книги» на одну картку
- [#2012](https://github.com/Samuel-Ku/slukhayka/issues/2012) Бейджі подання не видно в сітці Медіатеки, хоча у списку вони є — Android
- [#1978](https://github.com/Samuel-Ku/slukhayka/issues/1978) Бейдж «Очікує відтворення» в картці Медіатеки недоступний для TalkBack і менший за 24 dp — Медіатека
- [#1888](https://github.com/Samuel-Ku/slukhayka/issues/1888) Порожній результат пошуку в Медіатеці малює іконку-заглушку замість канонічного EmptyStatePanel — паперова тема
- [#1887](https://github.com/Samuel-Ku/slukhayka/issues/1887) Дата перевірки джерела в Медіатеці форматується локаллю пристрою, а не мовою застосунку — картка книги
- [#1980](https://github.com/Samuel-Ku/slukhayka/issues/1980) Чип «Фільтр» у рядку статусів Медіатеки має іншу форму й обвідку, ніж сусідні чипи — Медіатека
- [#1871](https://github.com/Samuel-Ku/slukhayka/issues/1871) Заголовки полиць «Слухати» не позначені як heading — TalkBack не стрибає між блоками
- [#1856](https://github.com/Samuel-Ku/slukhayka/issues/1856) ↑/↓ у «Керувати полицями» не діють для полиці, якої немає у збереженому порядку — «Прослухані» після оновлення
- [#1855](https://github.com/Samuel-Ku/slukhayka/issues/1855) Причина полиці «Слухати» лишається від книги, яку дедуп зняв — «До кінця 10 хв» і «Завершено: 2» без відповідних карток
- [#1889](https://github.com/Samuel-Ku/slukhayka/issues/1889) «Люди» і «Закладки» у «Збереженому» — друга реалізація заголовка без heading і паперового стилю — Медіатека

### Рекомендації й мова

- [#2037](https://github.com/Samuel-Ku/slukhayka/issues/2037) Рекомендації «Для вас» ігнорують мову контенту слухача — Огляд, Android
- [#1796](https://github.com/Samuel-Ku/slukhayka/issues/1796) Recommendations: replace phone inference with lightweight local ranking and rotating discovery
- [#1825](https://github.com/Samuel-Ku/slukhayka/issues/1825) Влучні рекомендації при неповному графі та дешеве повторне ранжування
- [#487](https://github.com/Samuel-Ku/slukhayka/issues/487) Recommendations: real-scale eval-gate + a check that no silent fallback remains
- [#480](https://github.com/Samuel-Ku/slukhayka/issues/480) Recommendations: event-driven, stable cache, full pool and an honest model (spec)

### Веб · каталог, картка й бібліотека

- [#2040](https://github.com/Samuel-Ku/slukhayka/issues/2040) Жанрова добірка web показує старі книжки під новим заголовком і мовчить про часткову невдачу — Огляд, web
- [#1994](https://github.com/Samuel-Ku/slukhayka/issues/1994) Провал запиту індексів ТОП 100 / Виконавці / Серії web маскується під «зʼявиться після завантаження» без повтору — Огляд
- [#2013](https://github.com/Samuel-Ku/slukhayka/issues/2013) У web-Медіатеці немає пошуку власними книжками — лише фільтри й сортування
- [#2014](https://github.com/Samuel-Ku/slukhayka/issues/2014) Провал завантаження web-Медіатеки лишає вічне «Завантаження» без помилки й повтору
- [#1966](https://github.com/Samuel-Ku/slukhayka/issues/1966) Поле пошуку TabHeader у web без доступної назви, а заголовок екрана зникає під час пошуку — Огляд
- [#1964](https://github.com/Samuel-Ku/slukhayka/issues/1964) Картки PosterCard/CycleCard у web маскують автора, тривалість і прогрес від скрінрідера — Огляд, сторінка книги
- [#1920](https://github.com/Samuel-Ku/slukhayka/issues/1920) Фільтри джерел на web-Огляді не оголошують вибраний стан скрінрідеру — Огляд web, доступність
- [#1236](https://github.com/Samuel-Ku/slukhayka/issues/1236) spec-900: Web — a rail and a list with details under the shared map
- [#1999](https://github.com/Samuel-Ku/slukhayka/issues/1999) Web-«Слухати»: рядки полиць не відкривають книгу і не показують прогрес — мертвий кінець
- [#1998](https://github.com/Samuel-Ku/slukhayka/issues/1998) Причина полиці web лишається від книги, яку дедуп зняв — «Слухати»
- [#1997](https://github.com/Samuel-Ku/slukhayka/issues/1997) Web-«Слухати» змішує порожні стани: приховані полиці показують підказку «збережіть книгу» — web
- [#2000](https://github.com/Samuel-Ku/slukhayka/issues/2000) Web: аркуш «Керувати полицями» доступний до завантаження prefs і перезаписує збережені полиці — «Слухати»
- [#1935](https://github.com/Samuel-Ku/slukhayka/issues/1935) Web-клієнт за замовчуванням відкриває «Огляд» замість «Слухати» — selectedTab

### Веб · плеєр, розділи, закладки й доступність

- [#2036](https://github.com/Samuel-Ku/slukhayka/issues/2036) Seek-слайдер web-плеєра ховається без каталогової тривалості розділу
- [#2035](https://github.com/Samuel-Ku/slukhayka/issues/2035) Escape у діалозі закладок плеєра мертвий або закриває весь плеєр — web
- [#2034](https://github.com/Samuel-Ku/slukhayka/issues/2034) Подвійний Smart Rewind після скасованого старту відтворення — web
- [#1993](https://github.com/Samuel-Ku/slukhayka/issues/1993) Результат додавання/видалення закладки не озвучується: повідомлення панелі без live-region — плеєр, закладки
- [#1992](https://github.com/Samuel-Ku/slukhayka/issues/1992) Доступне імʼя розділу в плеєрі маскує тривалість і бейдж «у кеші» — список розділів плеєра
- [#1991](https://github.com/Samuel-Ku/slukhayka/issues/1991) Кнопки закриття ✕ без доступної назви в аркушах «Керувати полицями» й додавання закладки — скрінрідер
- [#1990](https://github.com/Samuel-Ku/slukhayka/issues/1990) Кнопки .feed-chip у web рендеряться браузерним стилем без правила в theme.css і нижчі за підлогу 24 px — закладки, таймер сну, відгуки
- [#1910](https://github.com/Samuel-Ku/slukhayka/issues/1910) Кнопки відтворення/паузи у web-плеєрі й міні-плеєрі не називають книгу й розділ — скрінрідер
- [#1909](https://github.com/Samuel-Ku/slukhayka/issues/1909) Кнопка відтворення розділу на сторінці книги web озвучує лише номер, а не назву розділу — доступність
- [#1908](https://github.com/Samuel-Ku/slukhayka/issues/1908) Сторінка книги web не показує тривалість розділів, на відміну від Android — розділи
- [#1907](https://github.com/Samuel-Ku/slukhayka/issues/1907) Кнопки ▶/⏸ у web-плеєрі зашивають чорний текст замість токена контрасту — MiniPlayer і PlayerSheet
- [#1841](https://github.com/Samuel-Ku/slukhayka/issues/1841) Модальні аркуші web не тримають фокус, а частина не закривається Escape — клавіатура й скрінрідер
- [#1840](https://github.com/Samuel-Ku/slukhayka/issues/1840) Позиція й тривалість у web показуються як 125:07 замість 2:05:07 — плеєр, розділи, міні-плеєр
- [#1791](https://github.com/Samuel-Ku/slukhayka/issues/1791) Цілі «Назад», транспорту плеєра й зірок оцінки у web менші за підлогу 24 px — дотик

### Суміжні · дизайн, ширші специфікації та перевірки

- [#1947](https://github.com/Samuel-Ku/slukhayka/issues/1947) Android: реалізувати «Папір і скло»
- [#1768](https://github.com/Samuel-Ku/slukhayka/issues/1768) UI: один хедер на рівень для пушнутих екранів
- [#1872](https://github.com/Samuel-Ku/slukhayka/issues/1872) UI: один хедер на рівень для пушнутих екранів
- [#1938](https://github.com/Samuel-Ku/slukhayka/issues/1938) Телефонний нижній бар web лишає «Налаштування» коренем замість шестерні — App.tsx
- [#557](https://github.com/Samuel-Ku/slukhayka/issues/557) Spec: Web Client 1:1 with Android (web parity)
- [#817](https://github.com/Samuel-Ku/slukhayka/issues/817) spec: web-parity release is no longer v1.5 — move it to a later release
- [#842](https://github.com/Samuel-Ku/slukhayka/issues/842) Moderation T9 — Telegram bot: queue, approve/reject/remove (outside the repo)
- [#2007](https://github.com/Samuel-Ku/slukhayka/issues/2007) Release gate: повна функціональна перевірка на пристрої перед тегом
- [#2018](https://github.com/Samuel-Ku/slukhayka/issues/2018) Verification-карта Слухайки та перший повторюваний Playwright-сценарій пошуку
- [#1510](https://github.com/Samuel-Ku/slukhayka/issues/1510) UI/UX-патруль — нічний звіт

Відібрано 86 зі 125 відкритих тікетів разом із суміжними. Поза переліком лишилися, зокрема, інфраструктура, звіти про гілки, досягнення, відгуки й налаштування профілю. Закриті тікети наведено вибірково для перевірки попередніх рішень.
