# Ручний QA: звіт

Пунктів: 10, багів: 4, невідомих: 0

Збірка: 1.4.2+main.aecd80c2 (36)

## listen-continue — Слухати: продовжити книгу

Екран: ListenScreen
Версія: 1.4.2+main.aecd80c2 (36)

Кроки:
- Відкрити «Слухати»
- Натиснути «Продовжити» на картці останньої книги
- Перевірити, що плеєр відкрився на збереженій позиції

Очікувано: «Kontynuuj słuchanie» показує справжню начитку й загальний час; кнопка грає з 1:47:15

Фактично: начитка — сирий ключ джерела «Czyta: audiobookcoua narrator», не імʼя; загального часу книги немає (лише «Przesłuchano 1 godz. 47 min» і «Rozdział 3 z 24»); кнопка веде в плеєр, де сесія стоїть у BUFFERING (ERROR «Unexpected runtime error» до того). Обкладинка є з мережею, без мережі — плейсхолдер «ДС»

Доказ: ~/manual-qa/evidence/main-listen-online-2.png, ~/manual-qa/evidence/main-player-session.txt, ~/manual-qa/evidence/main-open.png

## book-detail — Сторінка книги: обкладинка, назва, дії

Екран: BookDetailScreen
Версія: 1.4.2+main.aecd80c2 (36)

Кроки:
- Відкрити книгу з довгою назвою циклу
- Перевірити повну обкладинку без обрізання
- Перевірити меню дій, мініплеєр і опис

Очікувано: сторінка книги показує справжню обкладинку, загальний час, начитку; дії не обрізані

Фактично: обкладинка є з мережею (без мережі — плейсхолдер «ДС»); «24 rozdziały» без загального часу; начитка «Nieznany lektor»; «Dodaj do kolekcji» без значення й кнопка «Kontynuuj od 1:47:15» не обрізана — ці два на 1.6.2 (35) були й виправлені на main

Доказ: ~/manual-qa/evidence/main-book.png, ~/manual-qa/evidence/main-book.ui.xml, ~/manual-qa/evidence/book.png

## player-controls — Плеєр: пауза, seek, швидкість

Екран: PlayerScreen
Версія: 1.4.2+main.aecd80c2 (36)

Кроки:
- Відкрити плеєр
- Пауза й продовження
- Перетягнути seek на розділ; перевірити, що лінія книги read-only

Очікувано: плеєр грає книгу, показує начитку й загальний час; помилка джерела називає причину

Фактично: сесія стоїть у BUFFERING на 34:15 (buffered 34:15, 0 прогресу 60+ с після «Ponów»), до того ERROR(7) «Unexpected runtime error»: джерело Sound-Books не віддає файл. UI каже «Nie udało się wznowić odtwarzania» / «Znajdź w іншому джерелі» і не називає причину. Начитки немає («Wersja lektorska: nie podano lektora»), загального часу книги немає (розділ 34:15 / 37:17)

Доказ: ~/manual-qa/evidence/main-player.png, ~/manual-qa/evidence/main-player-session.txt, ~/manual-qa/evidence/main-player-full.logcat.txt, ~/manual-qa/evidence/user-report-player.png

## series — Серії: індекс і сторінка серії

Екран: SeriesScreen
Версія: 1.4.2+main.aecd80c2 (36)

Кроки:
- Відкрити «Серії»
- Відкрити серію й перевірити порядок книг
- Перевірити продовження серії на картці книги

Очікувано: «Serie» показує серії з каталогу (466 книжок, 24 розділи в книги)

Фактично: «0 serii» і «Serie pojawią się po wczytaniu katalogu», хоч каталог завантажений (466 книжок) і мережа є

Доказ: ~/manual-qa/evidence/main-series-net.png, ~/manual-qa/evidence/main-series-net.ui.xml

