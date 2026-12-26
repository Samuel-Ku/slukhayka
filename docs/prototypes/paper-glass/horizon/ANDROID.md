# Обрій на Android · 32 стани

Порядок відповідає [маршрутам макета](DESIGN.md#маршрути). Нативні переходи звірено з [MainActivity.kt](../../../../app/src/main/java/com/slukhayka/audiobooks/MainActivity.kt) та [екранами Compose](../../../../app/src/main/java/com/slukhayka/audiobooks/ui/screens). Назва стану відкриває макет, посилання PNG — наявний еталон Roborazzi. Риска означає, що окремого кадру стану серед [знімків](../../../../app/src/test/snapshots) не знайдено. Кадр компонента показує лише зазначену частину. Знімки не доводять роботу переходів, аудіо або TalkBack на пристрої.

| № | Стан макета | Де шукати в Android | Що видно на PNG або чого бракує |
| --- | --- | --- | --- |
| 1 | [Слухати](index.html#listen) | `ListenScreen` | Картка [listen_hero_card.png](../../../../app/src/test/snapshots/listen_hero_card.png) і [listen_block_shelf_progress.png](../../../../app/src/test/snapshots/listen_block_shelf_progress.png) |
| 2 | [Огляд](index.html#explore) | `HomeScreen` | [catalog_overview_all_phone.png](../../../../app/src/test/snapshots/catalog_overview_all_phone.png) |
| 3 | [Мої книги](index.html#library) | `LibraryScreen` | [library_redesign_browsing.png](../../../../app/src/test/snapshots/library_redesign_browsing.png) |
| 4 | [Друзі](index.html#friends) | `FriendsScreen` | [friends_feed_empty.png](../../../../app/src/test/snapshots/friends_feed_empty.png). Допис у [friends_feed_post.png](../../../../app/src/test/snapshots/friends_feed_post.png) тестовий. Контакти й запити без кадру |
| 5 | [Сторінка книжки](index.html#book/art1) | `BookDetailScreen` | Частини сторінки [book_detail_hero_compact.png](../../../../app/src/test/snapshots/book_detail_hero_compact.png) і [book_detail_actions_paper.png](../../../../app/src/test/snapshots/book_detail_actions_paper.png) |
| 6 | [Плеєр](index.html#player) | `PlayerScreen` | [player_redesign_dark.png](../../../../app/src/test/snapshots/player_redesign_dark.png) і [large-player-pane.png](../../../../app/src/test/snapshots/large-player-pane.png). Від 840 dp у меню є «На весь екран». Окремого кадру розгорнутої черги немає |
| 7 | [Розділи](index.html#contents/art1) | `ChapterBottomSheet` у плеєрі, розділи в деталях | [book_detail_chapter_rows_paper.png](../../../../app/src/test/snapshots/book_detail_chapter_rows_paper.png) показує рядки книжки. Панель відкрито й закрито на OnePlus 8 Pro. Для технічних імен файлів показуємо номер розділу |
| 8 | [Пошук](index.html#search) | Пошук у `HomeScreen` | Поле [home_search_typed_dark.png](../../../../app/src/test/snapshots/home_search_typed_dark.png) і рядок [global_search_result_multi.png](../../../../app/src/test/snapshots/global_search_result_multi.png) |
| 9 | [Жанри](index.html#genres) | `WorkFeedFilterSheet` в огляді | [work_feed_filter_sheet.png](../../../../app/src/test/snapshots/work_feed_filter_sheet.png) |
| 10 | [Книжки жанру](index.html#genre/%D0%A4%D0%B0%D0%BD%D1%82%D0%B0%D1%81%D1%82%D0%B8%D0%BA%D0%B0) | `GenreScreen` | — |
| 11 | [Серії](index.html#series) | `SeriesIndexScreen` | [series_index_grid.png](../../../../app/src/test/snapshots/series_index_grid.png) |
| 12 | [Книжки серії](index.html#cycle/%D0%95%D0%BF%D0%BE%D1%85%D0%B0%20%D0%B1%D0%BE%D0%B6%D0%B5%D0%B2%D1%96%D0%BB%D0%BB%D1%8F) | `SeriesScreen` | — |
| 13 | [Колекції](index.html#collections) | `CollectionsIndexScreen` | [collections_index_populated.png](../../../../app/src/test/snapshots/collections_index_populated.png) |
| 14 | [Книжки добірки](index.html#collection/%D0%9C%D1%96%D0%B6%20%D1%81%D0%B2%D1%96%D1%82%D0%B0%D0%BC%D0%B8) | `DiscoveryCollectionScreen` | — |
| 15 | [Топ 100](index.html#top) | `LibraryRatingScreen` | — Локальний рейтинг медіатеки |
| 16 | [Автори](index.html#people) | `AuthorsIndexScreen` | Верхня частина [canonical_author_page.png](../../../../app/src/test/snapshots/canonical_author_page.png) |
| 17 | [Виконавці](index.html#voices) | `PeopleScreen` з `NARRATORS` | — |
| 18 | [Книжки автора](index.html#person/%D0%9C%D0%B8%D1%85%D0%B0%D0%B9%D0%BB%D0%BE%20%D0%9A%D0%BE%D1%86%D1%8E%D0%B1%D0%B8%D0%BD%D1%81%D1%8C%D0%BA%D0%B8%D0%B9) | `PersonBooksScreen` | — Нижня частина [canonical_author_page.png](../../../../app/src/test/snapshots/canonical_author_page.png) показує інший компонент, `CanonicalAuthorScreen` |
| 19 | [Сторінка друга](index.html#friend/0) | Контакти → вибір людини у `FriendsScreen` | — Поки немає джерела дописів, видно порожній стан |
| 20 | [Профіль](index.html#profile) | Аватар на головних вкладках → `ProfileScreen` | — |
| 21 | [Статистика](index.html#stats) | `ListeningStatsCard` у профілі, медіатеці й на «Слухати» | Картка [library_stats_card_populated.png](../../../../app/src/test/snapshots/library_stats_card_populated.png) |
| 22 | [Досягнення](index.html#achievements) | `AchievementsScreen` | [achievements_with_showcase.png](../../../../app/src/test/snapshots/achievements_with_showcase.png) |
| 23 | [Мої оцінки](index.html#rating) | `ProfileRatings` у профілі | — Власні оцінки з локального кешу |
| 24 | [Налаштування](index.html#settings) | Шестерня на головних вкладках → `SettingsScreen` | [settings_screen_dark.png](../../../../app/src/test/snapshots/settings_screen_dark.png) |
| 25 | [Мова застосунку](index.html#language) | `AppLocaleScreen` | — |
| 26 | [Мови книжок](index.html#content) | `ContentLanguageScreen` | — [content_language_chip_states.png](../../../../app/src/test/snapshots/content_language_chip_states.png) показує лише перемикач у каталозі |
| 27 | [Рекомендації](index.html#recommend) | `RecommendationSettingsScreen` | — |
| 28 | [Мережа й приватність](index.html#network) | `NetworkPrivacyScreen` | — |
| 29 | [Завантаження](index.html#downloads) | `DownloadManagerScreen` | [download_manager_populated.png](../../../../app/src/test/snapshots/download_manager_populated.png) |
| 30 | [Місце збереження](index.html#storage) | `StorageDestinationPane` у завантаженнях | [storage_destination.png](../../../../app/src/test/snapshots/storage_destination.png) показує керування пам’яттю. Доступні повторне сканування й очищення. Зміни папки завантажень у застосунку немає |
| 31 | [Джерела аудіо](index.html#sources) | `SourceAudioRefusalScreen` | — |
| 32 | [Перегляд джерела](index.html#web/dune) | `WebSourceBrowserScreen` | — Кадр входу в джерело не підтверджує вміст браузера |
