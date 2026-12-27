# Ноктюрн на Android · 32 стани

Назви ведуть до початкових [макетів](DESIGN.md#маршрути). У правій колонці наведено нативні кадри Roborazzi на тестових даних. Для вкладених станів знято відповідну панель або компонент. Знімки не доводять роботу звуку, переходів на пристрої чи зовнішніх сервісів.

| № | Стан макета | Де шукати в Android | Що видно на PNG або чого бракує |
| --- | --- | --- | --- |
| 1 | [Слухати](index.html#listen) | `ListenScreen` | [route_listen.png](../../../../app/src/test/snapshots/route_listen.png) · Поточна книжка і наступна полиця |
| 2 | [Відкривати](index.html#explore) | `HomeScreen` | [catalog_overview_all_phone.png](../../../../app/src/test/snapshots/catalog_overview_all_phone.png) · Усі книжки. Окремо перевірено добірки й прокручування |
| 3 | [Бібліотека](index.html#library) | `LibraryScreen` | [library_redesign_grid.png](../../../../app/src/test/snapshots/library_redesign_grid.png) · Сітка, перемикач списку, пошук і фільтри. Полиці та збережене доступні через меню |
| 4 | [Друзі](index.html#friends) | `FriendsScreen` | [friends_feed_empty.png](../../../../app/src/test/snapshots/friends_feed_empty.png) · Порожня стрічка. Додаткові стани наведено нижче |
| 5 | [Сторінка книжки](index.html#book/art1) | `BookDetailScreen` | [route_book.png](../../../../app/src/test/snapshots/route_book.png) · Книжка з медіатеки, кнопки слухання та список розділів |
| 6 | [Плеєр](index.html#player) | `PlayerScreen` | [player_redesign_dark.png](../../../../app/src/test/snapshots/player_redesign_dark.png) · Портретний плеєр. Шкала показує час у розділі |
| 7 | [Розділи](index.html#contents/art1) | `ChapterBottomSheet` у плеєрі, розділи в деталях | [route_chapters.png](../../../../app/src/test/snapshots/route_chapters.png) · Вибір поточного розділу поверх плеєра |
| 8 | [Пошук](index.html#search) | Пошук у `HomeScreen` | [route_search.png](../../../../app/src/test/snapshots/route_search.png) · Локальні результати для однієї літери без мережевого пошуку |
| 9 | [Жанри](index.html#genres) | `WorkFeedFilterSheet` в огляді | [work_feed_filter_sheet.png](../../../../app/src/test/snapshots/work_feed_filter_sheet.png) · Фільтр жанру, походження й тривалості |
| 10 | [Книжки жанру](index.html#genre/%D0%A4%D0%B0%D0%BD%D1%82%D0%B0%D1%81%D1%82%D0%B8%D0%BA%D0%B0) | `GenreScreen` | [discovery_genre_books.png](../../../../app/src/test/snapshots/discovery_genre_books.png) · Завантажений список жанру без запиту до провайдера |
| 11 | [Серії](index.html#series) | `SeriesIndexScreen` | [series_index_grid.png](../../../../app/src/test/snapshots/series_index_grid.png) · Одноколонковий список серій |
| 12 | [Книжки серії](index.html#cycle/%D0%95%D0%BF%D0%BE%D1%85%D0%B0%20%D0%B1%D0%BE%D0%B6%D0%B5%D0%B2%D1%96%D0%BB%D0%BB%D1%8F) | `SeriesScreen` | [discovery_series_books.png](../../../../app/src/test/snapshots/discovery_series_books.png) · Книжки циклу з локальної бази |
| 13 | [Колекції](index.html#collections) | `CollectionsIndexScreen` | [discovery_collections.png](../../../../app/src/test/snapshots/discovery_collections.png) · Колекції з переходом назад |
| 14 | [Книжки добірки](index.html#collection/%D0%9C%D1%96%D0%B6%20%D1%81%D0%B2%D1%96%D1%82%D0%B0%D0%BC%D0%B8) | `DiscoveryCollectionScreen` | [discovery_collection_books.png](../../../../app/src/test/snapshots/discovery_collection_books.png) · Книжки добірки та локальний пошук |
| 15 | [Топ 100](index.html#top) | `LibraryRatingScreen` | [discovery_library_ranking.png](../../../../app/src/test/snapshots/discovery_library_ranking.png) · Локальний рейтинг медіатеки за доступними оцінками |
| 16 | [Автори](index.html#people) | `AuthorsIndexScreen` | [discovery_authors.png](../../../../app/src/test/snapshots/discovery_authors.png) · Імена й кількість творів у темній темі |
| 17 | [Виконавці](index.html#voices) | `PeopleScreen` з `NARRATORS` | [discovery_narrators.png](../../../../app/src/test/snapshots/discovery_narrators.png) · Список виконавців з локальної бази |
| 18 | [Книжки автора](index.html#person/%D0%9C%D0%B8%D1%85%D0%B0%D0%B9%D0%BB%D0%BE%20%D0%9A%D0%BE%D1%86%D1%8E%D0%B1%D0%B8%D0%BD%D1%81%D1%8C%D0%BA%D0%B8%D0%B9) | `PersonBooksScreen` | [discovery_author_books.png](../../../../app/src/test/snapshots/discovery_author_books.png) · Твори вибраного автора |
| 19 | [Сторінка друга](index.html#friend/0) | Контакти → вибір людини у `FriendsScreen` | [friend_detail.png](../../../../app/src/test/snapshots/friend_detail.png) · Порожня сторінка контакту без вигаданих публікацій |
| 20 | [Профіль](index.html#profile) | Аватар на головних вкладках → `ProfileScreen` | [profile_overview.png](../../../../app/src/test/snapshots/profile_overview.png) · Профіль слухача з тижневою статистикою |
| 21 | [Статистика](index.html#stats) | `ListeningStatsCard` у профілі й медіатеці | [library_stats_card_populated.png](../../../../app/src/test/snapshots/library_stats_card_populated.png) · Блок у медіатеці. Скорочений варіант видно у профілі |
| 22 | [Досягнення](index.html#achievements) | `AchievementsScreen` | [achievements_with_showcase.png](../../../../app/src/test/snapshots/achievements_with_showcase.png) · Вітрина й отримані відзнаки |
| 23 | [Мої оцінки](index.html#rating) | `ProfileRatings` у профілі | [profile_ratings.png](../../../../app/src/test/snapshots/profile_ratings.png) · Розгорнуті оцінки в профілі |
| 24 | [Налаштування](index.html#settings) | Аватар → Профіль → Налаштування → `SettingsScreen` | [settings_screen_dark.png](../../../../app/src/test/snapshots/settings_screen_dark.png) · Темна тема. Є окремий кадр світлої теми |
| 25 | [Мова застосунку](index.html#language) | `AppLocaleScreen` | [settings_app_locale.png](../../../../app/src/test/snapshots/settings_app_locale.png) · Системна мова й явний вибір мови |
| 26 | [Мови книжок](index.html#content) | `ContentLanguageScreen` | [settings_content_languages.png](../../../../app/src/test/snapshots/settings_content_languages.png) · Вибрано українську й польську |
| 27 | [Рекомендації](index.html#recommend) | `RecommendationSettingsScreen` | [settings_recommendations.png](../../../../app/src/test/snapshots/settings_recommendations.png) · Окремі перемикачі для локальних і спільних рекомендацій |
| 28 | [Мережа й приватність](index.html#network) | `NetworkPrivacyScreen` | [settings_network_privacy.png](../../../../app/src/test/snapshots/settings_network_privacy.png) · Варіанти мережевого підключення та приватність |
| 29 | [Завантаження](index.html#downloads) | `DownloadManagerScreen` | [settings_downloads.png](../../../../app/src/test/snapshots/settings_downloads.png) · Активне завантаження й блок пам’яті |
| 30 | [Місце збереження](index.html#storage) | `StorageDestinationPane` у завантаженнях | [settings_storage_local.png](../../../../app/src/test/snapshots/settings_storage_local.png) · Приватні копії без завантажень. Зміни папки у застосунку немає |
| 31 | [Джерела аудіо](index.html#sources) | `SourceAudioRefusalScreen` | [settings_source_audio.png](../../../../app/src/test/snapshots/settings_source_audio.png) · Локальні правила джерел без публікації |
| 32 | [Перегляд джерела](index.html#web/dune) | `WebSourceBrowserScreen` | [web_source_browser_route_failure.png](../../../../app/src/test/snapshots/web_source_browser_route_failure.png) · Нативне відновлення після помилки маршруту. Вміст сайту у WebView не перевірений |

## Додаткові стани

- [friends_contacts.png](../../../../app/src/test/snapshots/friends_contacts.png)
- [friends_requests.png](../../../../app/src/test/snapshots/friends_requests.png)
- [friends_feed_post.png](../../../../app/src/test/snapshots/friends_feed_post.png)
- [settings_screen_light.png](../../../../app/src/test/snapshots/settings_screen_light.png)
- [library_current_ink_200.png](../../../../app/src/test/snapshots/library_current_ink_200.png)
- [player_tight_viewport.png](../../../../app/src/test/snapshots/player_tight_viewport.png)
- [large-player-pane.png](../../../../app/src/test/snapshots/large-player-pane.png)
- [large-navigation-rail.png](../../../../app/src/test/snapshots/large-navigation-rail.png)
- [catalog_overview_collections_phone.png](../../../../app/src/test/snapshots/catalog_overview_collections_phone.png)
