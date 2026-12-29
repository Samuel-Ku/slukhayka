/**
 * spec-45 (#405) T14 (#502) — the web UI stops hardcoding Ukrainian:
 * every user-visible string lives here in uk/en variants (mirror of the
 * Android `values/` + `values-en/` resource sets). `Strings` is the uk
 * record's type, so the en record is compile-time forced to the SAME key
 * set — key coverage parity is a type error, not a runtime surprise.
 *
 * Interpolation: `translate(locale, 'openBookAria', { title })` replaces
 * `{title}` tokens; a missing param renders the token verbatim (a visible
 * bug, never a crash).
 */

export type UiLocale = "uk" | "en";

const uk = {
  // app chrome — #583 W1.1: the four-tab bar mirrors Android's SelectedTab
  // verbatim (Слухати / Огляд / Медіатека / Налаштування); «Профіль» is a
  // Налаштування direction, not a tab.
  tabListen: "Слухати",
  tabCatalog: "Огляд",
  tabLibrary: "Медіатека",
  tabSettings: "Налаштування",
  back: "← Назад",
  appSubtitle: "аудіокниги українською · веб",
  docTitle: "Слухайка — аудіокниги українською",
  langSwitchAria: "Перемкнути мову інтерфейсу",
  stubInProgress: "{title} ще в роботі.",
  // profile (the Налаштування direction, not a tab — #583 W1.1)
  profileTitle: "Профіль",
  profileStubWhat: "Профіль з’явиться разом із першим запуском.",
  firebaseNotConfigured: "Firebase не налаштовано на цьому деплої",
  restoreFailed: "Не вдалося відновити — перевірте код і з’єднання",
  nickLabel: "Нік",
  profileLabel: "Профіль",
  restoreCodeLabel: "Код відновлення з телефону",
  restoring: "Відновлюємо…",
  restoreProfile: "Відновити профіль",
  enterCodeHint:
    "Введіть код з ⚙️ Профіль на телефоні, щоб побачити свій нік і відгуки тут.",
  boundHint: "Профіль прив’язано — ваш нік і відгуки тепер тут.",
  syncTitle: "Синхронізація прогресу",
  syncSaveError: "Не вдалося змінити налаштування синхронізації. Спробуйте ще раз.",
  syncDescription:
    "Коли ввімкнено, позиція дзеркалиться між телефоном і браузером (останній запис виграє). Вимкніть — дзеркалення зупиниться одразу, локальний прогрес лишиться.",
  unboundHint:
    "Поки профіль не прив’язано, браузер не надсилає нічого особистого — прогрес лишається лише тут.",
  storageLoading: "Відновлюємо ваші дані…",
  storageEvictedTitle: "Браузер звільнив сховище",
  storageEvictedHint:
    "Ваші позначки позицій було видалено браузером. Щоб дані повернулися самі, прив’яжіть код відновлення з телефону.",
  // library — #584 W1.2, ported from Android's LibraryModel labels
  libFilterNew: "Нові",
  libraryDetailProgress: "Прослухано {percent}%",
  libraryDetailNoSource:
    "Джерело цієї книги не збережене на вебі. Відкрийте її в Огляді, щоб слухати або побачити повну сторінку.",
  libFilterListening: "Слухаю",
  libFilterCompleted: "Завершені",
  libSortLabel: "Сортування",
  libSortRecentlyListened: "Нещодавно слухані",
  libSortRecentlyAdded: "Нещодавно додані",
  libSortTitle: "За назвою",
  libSortAuthor: "За автором",
  libEmptyTitle: "Медіатека порожня",
  libEmptyHint:
    "Натисніть «Зберегти» на картці в Огляді — книга з’явиться тут. Після прив’язки кодом відновлення тут буде й обране з телефона.",
  libFilterEmpty: "У цьому фільтрі нічого.",
  saveAria: "Зберегти: {title}",
  saveDone: "Збережено",
  libSaveFailed: "Не вдалося зберегти книгу. Спробуйте ще раз.",
  libDeleteFailed: "Не вдалося видалити книгу. Спробуйте ще раз.",
  libCleanupFailed: "Книгу прибрано, але частина даних залишилася на пристрої.",
  libSyncFailed: "Зміни збережено на пристрої, але не вдалося синхронізувати їх.",
  libActionsAria: "Дії з книгою: {title}",
  libDeletedNotice: "«{title}» видалено з Медіатеки.",
  // deletion — #584 W1.3, Android's BookDeleteOptionsSheet + confirm dialog
  deleteOptionsTitle: "Видалити «{title}»",
  deleteOptionsHint: "Оберіть, що саме видалити",
  deleteOptionsCloseAria: "Закрити вікно видалення",
  deleteRemoveLibrary: "Прибрати «{title}» з медіатеки",
  deleteRemoveLibraryConsequence: "Книга зникне зі списку.",
  deleteRemoveLibraryConsequenceFiles:
    "Книга зникне зі списку, файли на пристрої лишаться.",
  deleteDeleteDownload: "Видалити завантажену копію «{title}»",
  deleteDeleteDownloadConsequence:
    "Книга лишиться в медіатеці, але без офлайн-копії.",
  deleteDeleteEverything: "Видалити «{title}» та файли з пристрою",
  deleteDeleteEverythingConsequence:
    "Повністю видалить книгу і всі її дані. Дію не можна скасувати.",
  deleteDeleteEverythingConsequenceFiles:
    "Повністю видалить книгу й аудіофайли. Дію не можна скасувати.",
  deleteConfirmTitle: "Видалити «{title}»?",
  deleteConfirmBody:
    "Буде видалено «{title}» разом із {list}. {files} Дію не можна скасувати.",
  deleteConfirmBodyPlain:
    "Буде видалено «{title}». {files} Дію не можна скасувати.",
  deleteScopeAnd: "і",
  deleteScopeChapters: "розділами",
  deleteScopeBookmarks: "закладками",
  deleteScopeProgress: "прогресом",
  deleteScopeDownloads: "завантаженими файлами",
  deleteScopeFilesNone: "Завантажених файлів немає.",
  deleteScopeFilesWithSize: "Завантажені файли: {files} ({size}).",
  deleteScopeFileOne: "файл",
  deleteScopeFileFew: "файли",
  deleteScopeFileMany: "файлів",
  deleteConfirmAction: "Видалити",
  // listen shelves — #585 W2.1, ported from Android's ListenComposer (ADR-0015)
  listenHeroTitle: "Продовжити слухати",
  listenAlmostDoneTitle: "Майже дочитали",
  listenAlmostDoneReason: "До кінця {time}",
  listenReturnTitle: "Поверніться",
  listenReturnReason: "Ви слухали {days} тому",
  listenNextInSeriesTitle: "Продовжити серію",
  listenTravelTitle: "Готово до поїздки",
  listenTravelReason: "Завантажено · працює офлайн",
  listenShortTitle: "Щось коротке",
  listenShortReason: "~{hours} год прослуховування",
  listenShortReasonUnderHour: "менше години прослуховування",
  listenFavoriteAuthorsTitle: "Улюблені автори",
  listenFavoriteAuthorsReason: "Ви часто слухаєте цього автора",
  listenRecentlyAddedTitle: "Нещодавно додані",
  listenRecentlyAddedReason: "Додано цього тижня",
  listenEmptyTitle: "Тут з’являться ваші полиці",
  listenEmptyHint:
    "Збережіть книгу в Огляді й почніть слухати — полиці «що я слухаю?» заповняться самі.",
  // #1997 — the two non-fresh empty states, Android's
  // listen_all_shelves_hidden_* / listen_no_matching_shelves_* verbatim.
  listenAllHiddenTitle: "Усі полиці приховано",
  listenAllHiddenHint:
    "Ваші книги на місці — поверніть потрібну полицю, і вона знову з’явиться тут.",
  listenNoMatchingTitle: "Поки немає жодної полиці",
  listenNoMatchingHint:
    "У медіатеці є книжки, але жодна не підходить під поточні полиці. Загляньте в «Огляд» або змініть полиці.",
  listenLoadFailed: "Не вдалося завантажити ваші полиці.",
  listenManageAria: "Керувати полицями",
  manageTitle: "Керувати полицями",
  manageHint:
    "Порядок, сховання і повернення полиць. Схована полиця лишається обчисленою, але не показується.",
  manageMoveUpAria: "Перемістити полицію вище: {title}",
  manageMoveDownAria: "Перемістити полицію нижче: {title}",
  manageHideAria: "Сховати полицію: {title}",
  manageRestoreAria: "Повернути полицію: {title}",
  manageHiddenHeading: "Сховані",
  manageDone: "Готово",
  // not interested — #586 W2.2, Android's a11y_not_interested_work + the
  // Recommendation Preference dictionary (HIDE_WORK/REDUCE_SIMILAR/HIDE_AUTHOR)
  notInterestedAria: "Не цікаво: {title}",
  recommendationsTitle: "Персональні рекомендації",
  recommendationsHiddenHeading: "Приховане вами",
  recommendationsRestoreDescription: "Повернути: {title}",
  actionRestore: "Повернути",
  feedbackHideWork: "Не рекомендувати цю книгу",
  feedbackReduceSimilar: "Менше схожих",
  feedbackHideAuthor: "Не рекомендувати цього автора",
  recommendationsEmptyTitle: "Нічого не приховано",
  recommendationsEmptyHint:
    "Книги, позначені «Не цікаво» на полицях, з’являться тут — і їх можна повернути.",
  // W6.1 — #592 participation switch (Settings → Рекомендації), the honest
  // web wording of Android's recommendations_shared_switch: the consent
  // is real, the transmission stays disabled until the server layer
  // passes the privacy/security/legal gates (ADR-0030 implementation
  // pending; ADR-0031: absent graph never blocks Огляд).
  recommendationParticipationTitle:
    "Допомагати покращувати спільні рекомендації",
  recommendationParticipationDescription:
    "Ваша згода стосується майбутнього серверного профілю рекомендацій (ADR-0030). Передавання технічно вимкнене до перевірки приватності, безпеки та юридичних умов; книги й історія не надсилатимуться. Відкликання зупиняє внески й залишає локальні рекомендації.",
  recommendationParticipationOn: "Згоду збережено локально",
  recommendationParticipationOff: "Не беру участі",
  // W6.1 — #592 the «Для вас» group on Огляд: Android's feed_for_you /
  // feed_recommended_for_you / home_no_personal_picks / home_personal_picks_loading
  // and the reason dictionary («Схоже на X», «За твоїм інтересом до …»).
  feedForYou: "Для вас",
  feedRecommendedForYou: "Рекомендовано для вас",
  homeNoPersonalPicks: "Персональних добірок поки немає.",
  homePersonalPicksLoading: "Готуємо персональні добірки…",
  recommendReasonSimilar: "Схоже на «{title}»",
  recommendReasonGenre: "За твоїм інтересом до {genre}",
  recommendReasonCollective: "Подобається слухачам, яким сподобалася «{title}»",
  inLibrary: "У медіатеці",
  // catalog
  searchPlaceholder: "Пошук…",
  searchAria: "Пошук",
  closeSearchAria: "Закрити пошук",
  allSources: "Усі джерела",
  searching: "Шукаємо…",
  nothingFound: "Нічого не знайшли.",
  sourceFailed: "Джерело не відповіло — спробуйте пізніше.",
  partialSourcesFailed:
    "Частина джерел не відповіла. Показано доступні результати.",
  loadingCatalog: "Завантажуємо об’єднаний каталог…",
  cachedCatalogNotice:
    "Показуємо останній збережений каталог від {date}. Оновлення тимчасово недоступне.",
  appendFailed:
    "Не вдалося оновити каталог. Уже завантажені книги залишилися тут.",
  loading: "Завантажуємо…",
  retry: "Спробувати ще раз",
  showMore: "Показати більше",
  // W3.1 — Огляд shelves
  shelfNewArrivals: "Новинки",
  shelfCycles: "Цикли",
  shelfCollections: "Колекції",
  shelfGroupNew: "Відкрити нове",
  refreshCatalog: "Оновити",
  refreshCatalogAria: "Оновити каталог",
  openBookPosterAria: "Відкрити книгу: {title}",
  openCycleAria: "Відкрити цикл: {title}",
  // W3.2 — indexes (spec-28 #198/#189/#190): the «Швидкі переходи» nav row
  // and the four pushed index screens.
  quickTransitions: "Швидкі переходи",
  navTop100: "ТОП 100",
  navPerformers: "Виконавці",
  navAuthors: "Автори",
  navSeries: "Серії",
  navCollections: "Колекції",
  seriesIndexEmpty: "Серії з’являться після завантаження каталогу.",
  collectionsIndexEmpty: "Колекції з’являться після завантаження каталогу.",
  top100IndexEmpty: "ТОП 100 з’явиться після завантаження каталогу.",
  peopleIndexEmpty: "Список з’явиться після завантаження каталогу.",
  seriesIndexFailed: "Не вдалося завантажити серії.",
  top100IndexFailed: "Не вдалося завантажити ТОП 100.",
  peopleIndexFailed: "Не вдалося завантажити список.",
  openPersonAria: "Відкрити сторінку: {name}",
  openRankedAria: "Відкрити книгу: {title}",
  peopleBookOne: "книга",
  peopleBookFew: "книги",
  peopleBookMany: "книг",
  // #582 W0.4 — person bookmarks: the library block and the byline controls.
  yourPeople: "Ваші виконавці/автори",
  personRoleAuthor: "Автор",
  personRolePerformer: "Виконавець",
  personBookmarkAddAria: "Закласти {name}",
  personBookmarkRemoveAria: "Прибрати з закладок: {name}",
  // W3.3 — the feed filters (spec-42 T1 #302): sticky toolbar + sheet.
  feedFilters: "Фільтри",
  feedFiltersAria: "Фільтри каталогу",
  feedFiltersCloseAria: "Закрити фільтри",
  feedGenres: "Жанри",
  feedDuration: "Тривалість",
  feedResetAll: "Скинути все",
  feedDone: "Готово",
  durationBucketunder_5h: "До 5 год",
  durationBucket5h_to_10h: "5–10 год",
  durationBucket10h_to_20h: "10–20 год",
  durationBucket20h_plus: "Понад 20 год",
  narrationSelect: "Начитка",
  chooseNarrationAria: "Обрати начитку: {title}",
  unknownNarrator: "Невідомий диктор",
  languageFilterLabel: "Мова:",
  all: "Усі",
  firstLanguageChoiceTitle: "Якими мовами показувати книжки?",
  firstLanguageChoiceBody:
    "Обери мови озвучення — потім це можна змінити в налаштуваннях. Книжки з невідомою мовою залишаються видимими.",
  firstLanguageChoiceUkOnly: "Лише українські",
  firstLanguageChoiceAll: "Усі",
  firstLanguageChoiceDone: "Готово",
  openBookAria: "Відкрити книгу: {title}",
  bookRowProgress: "Прослухано {percent}%",
  listenAria: "Слухати: {title}",
  cancelCheckAria: "Скасувати перевірку: {title}",
  cancel: "Скасувати",
  checking: "Перевіряємо доступність…",
  noNetwork: "Немає мережі. Перевірте з’єднання та повторіть.",
  temporaryFailure: "Джерело тимчасово не відповідає. Спробуйте пізніше.",
  audioMissing: "Джерело не віддає аудіо для цієї книги.",
  sessionRequired: "Це джерело потребує сесії на своєму сайті.",
  openSourceLabel: "Відкрити {label}",
  // book page
  bookFailed: "Книга недоступна — джерело не відповіло.",
  loadingBook: "Завантажуємо книгу…",
  cachedBookNotice:
    "Показуємо збережені дані книги. Оновлення каталогу тимчасово недоступне.",
  sessionCheckHint:
    "Щоб перевірити доступ до аудіо, відкрийте джерело у браузері й пройдіть перевірку, якщо воно її попросить.",
  openSourcePage: "Відкрити сторінку джерела",
  readBy: " · читає {narrator}",
  chapters: "Розділи",
  noChapters: "Розділів не знайшли — джерело не віддає аудіо для цієї книги.",
  listenChapterAria: "Слухати: {title}",
  otherNarrations: "Інші начитки",
  // W4.1 — the full book page: series + related rows and the reviews block
  // (spec-40 #277-#282; the «Можливо, Тебе зацікавить» heading is Android's
  // book_detail_maybe_interest, «У серії» is book_detail_in_series).
  maybeInterest: "Можливо, Тебе зацікавить",
  inSeries: "У серії",
  reviewsTitle: "Відгуки",
  writeReview: "Написати відгук",
  reviewsCountOne: "{count} відгук",
  reviewsCountFew: "{count} відгуки",
  reviewsCountMany: "{count} відгуків",
  reviewsEmpty: "Ще немає відгуків — станьте першим",
  reviewsCombinedSummary: "{value} із 5, {count} оцінок, джерела і слухачі",
  reviewsCombinedAria: "{value} із 5, {count} оцінок, джерела і слухачі",
  reviewRatingSummary: "{rating} із 5",
  reviewNarrationChip: "Начитка: {tag}",
  reviewEdit: "Змінити",
  listenerFallback: "Слухач",
  reviewEditAria: "Змінити ваш відгук про «{title}», оцінка {rating} із 5",
  reviewDeleteAria: "Видалити ваш відгук про «{title}», оцінка {rating} із 5",
  reviewAuthorActions: "Дії з відгуком автора {name}",
  reviewHideAuthor: "Приховувати відгуки автора {name}",
  reviewPending: "надішлемо при мережі",
  reviewFormPane: "Відгук про «{title}»",
  reviewNewTitle: "Ваш відгук",
  reviewEditTitle: "Редагувати відгук",
  reviewRatingLabel: "Оцінка",
  reviewEditionLabel: "Начитка",
  reviewBodyLabel: "Текст відгуку (необов’язково)",
  reviewPublish: "Опублікувати",
  reviewSave: "Зберегти",
  reviewSaving: "Зберігаємо…",
  reviewSavedNotice: "Відгук опубліковано.",
  reviewSaveError: "Не вдалося зберегти відгук. Спробуйте ще раз.",
  reviewDeletePane: "Видалення відгуку",
  reviewDeleteTitle: "Видалити відгук?",
  reviewDeleteConsequenceWithText:
    "Буде видалено ваш відгук про «{title}»: оцінка {rating} із 5 і текст відгуку. Дію не можна скасувати.",
  reviewDeleteConsequenceWithoutText:
    "Буде видалено ваш відгук про «{title}»: оцінка {rating} із 5. Дію не можна скасувати.",
  reviewDeleteConfirm: "Видалити",
  editionTagNone: "Не вказувати",
  narrationRatingLabel: "Начитка:",
  narrationRatingAsk: "Оцінити начитку",
  narrationRatingDeleteAria: "Видалити оцінку начитки",
  narrationRatingAverage: "{value} · {count}",
  // spec-51 (#697, T9) — listener collections: the web reads the shared
  // documents and renders the block, the rail and the collection screen.
  collectionsWithBookTitle: "Добірки з цією книгою",
  collectionsRailTitle: "Добірки слухачів",
  collectionByPseudonym: "добірка слухача {pseudonym}",
  collectionNoRatings: "Ще без оцінок",
  collectionVotes: "{count} оцінок",
  collectionBooksCount: "Книг у добірці: {count}",
  collectionItemUnknown: "Книга поза локальною бібліотекою",
  collectionOpenAria: "Відкрити добірку: {title} — {pseudonym}",
  collectionPane: "Добірка: {title}",
  // #694/#696 — the vote and the complaint; the texts are Android's
  // `collection_your_rating` / `collection_vote_error` / `collection_report`
  // / `collection_report_error` verbatim (values/strings.xml:200-205).
  collectionYourRating: "Ваша оцінка",
  collectionVoteError: "Не вдалося зберегти оцінку. Спробуйте ще раз.",
  collectionReport: "Поскаржитись",
  collectionReportError: "Не вдалося надіслати скаргу. Спробуйте ще раз.",
  // player
  miniChapter: "Розділ {n} · {time}",
  miniOpenPlayer: "Відкрити плеєр",
  miniPlay: "Грати",
  miniPause: "Пауза",
  // #1910 — play/pause accessible names carry Work + Chapter context.
  miniPlayPause: "Грати. {work}, {chapter}",
  miniPlayPauseChapter: "Грати. {chapter}",
  miniPlayAria: "Грати. {work}, {chapter}",
  miniPauseAria: "Пауза. {work}, {chapter}",
  playerPlayPause: "{action}. {work}, {chapter}",
  playerPlayPauseChapter: "{action}. {chapter}",
  playPauseAria: "{action}. {work}, {chapter}",
  playPauseChapterAria: "{action}. {chapter}",
  miniSeekForward: "Перемотати вперед на 15 секунд",
  close: "✕ Закрити",
  completed: "Завершено",
  chapter: "Розділ {n}",
  // #1842 — the OS media surface's chapter counter (chrome text; the Work
  // and Chapter names themselves are content and never localized).
  chapterOfTotal: "Розділ {n} з {total}",
  position: "Позиція: {time}",
  playbackPosition: "Позиція відтворення",
  prev: "‹ Попередній",
  next: "Наступний ›",
  speed: "Швидкість:",
  speedExact: "Точна швидкість",
  bookUnavailable: "Книга недоступна",
  // player extras — W5.1 (ticket 12: chapters, sleep timer, bookmarks)
  chaptersCount: "Розділи ({n})",
  bookmarksCount: "Закладки ({n})",
  addBookmark: "Додати закладку",
  noBookmarks: "Для цієї книги ще немає закладок.",
  durationUnknown: "Тривалість невідома",
  sleepTimerPane: "Таймер сну",
  timerOff: "Вимкнено",
  timerUntilChapterEnd: "До кінця розділу",
  timerMinutes: "{n} хвилин",
  timerActive: "Таймер активний",
  timerRemainingCountdown: "Залишилось: {time}",
  timerUntilChapterEndCountdown: "До кінця розділу: {time}",
  timerExtend: "Додати 15 хвилин до таймера",
  timerExtended: "Додано 15 хвилин. Залишилось {time}.",
  bookmarkPane: "Додати закладку",
  bookmarkTimestamp: "Позиція: {time}",
  bookmarkNoteLabel: "Нотатка або важлива цитата (необов’язково)",
  bookmarkNoteHint: "Наприклад, важлива думка з цього розділу",
  bookmarkSave: "Зберегти закладку",
  bookmarkSaved: "Закладку збережено: {chapter}, {time}",
  bookmarkSaveError: "Не вдалося зберегти закладку. Спробуйте ще раз.",
  bookmarkDefaultNote: "Закладка на {time}",
  bookmarkDeleteTitle: "Видалити закладку?",
  bookmarkDeleteQuestion:
    "Видалити закладку у «{title}», розділ «{chapter}», {time}?",
  bookmarkDeleteConsequence:
    "Нотатку «{note}» буде видалено без можливості відновлення.",
  bookmarkDeleteConsequenceNoNote:
    "Закладку буде видалено без можливості відновлення.",
  bookmarkDeleteConfirm: "Видалити",
  bookmarkDeleted: "Закладку видалено.",
  bookmarkDeleteError: "Не вдалося видалити закладку. Спробуйте ще раз.",
  bookmarkJumpAria:
    "Перейти до закладки у «{title}», розділ «{chapter}», {time}",
  bookmarkDeleteAria:
    "Видалити закладку у «{title}», розділ «{chapter}», {time}",
  // offline — W6.2 (#593)
  offline: "Офлайн",
  playingFromCache: "Офлайн — грає з кешу",
  cachedBadge: "у кеші",
  // settings directions — #591 W5.2
  storageTitle: "Сховище",
  networkTitle: "Приватність",
  storageUsageHeading: "Використання",
  storageUsageTotal: "Використано {used} з {quota}",
  storageEstimateUnavailable: "Оцінка сховища недоступна",
  storageAudioCacheLabel: "Кеш аудіо",
  storageAudioCacheEmpty: "Кешу аудіо немає",
  storageSnapshotsLabel: "Позиції прослуховування",
  storageDangerHeading: "Небезпечна зона",
  storageClearAudioTitle: "Очистити кеш аудіо",
  storageClearAudioQuestion: "Очистити кеш аудіо?",
  storageClearAudioConsequence:
    "Нещодавно слухані розділи зникнуть з офлайн-доступу. Позиції, закладки та бібліотека залишаться.",
  storageClearAudioConfirm: "Очистити",
  storageClearAudioDone: "Кеш аудіо очищено",
  storageResetSnapshotsTitle: "Скинути позиції прослуховування",
  storageResetSnapshotsQuestion: "Скинути позиції прослуховування?",
  storageResetSnapshotsConsequence:
    "Кожна книга почнеться з початку: позиції, позначки завершення й швидкість на цьому пристрої буде видалено. Закладки та бібліотека залишаться.",
  storageResetSnapshotsConfirm: "Скинути",
  storageResetSnapshotsDone: "Позиції скинуто",
  storageClearError: "Не вдалося очистити. Спробуйте ще раз.",
  networkPagesTitle: "Сторінки джерел",
  networkPagesDescription:
    "Їх читає воркер застосунку — браузер не відкриває джерела напряму.",
  networkAudioTitle: "Аудіо",
  networkAudioDescription:
    "Грає напряму з джерела; коли джерело блокує пряме відтворення — через реле застосунку.",
  networkRouteTitle: "Приватний маршрут",
  networkRouteDescription:
    "Проксі чи Tor на web немає: аудіо-запити виходять із вашого браузера, запити сторінок — з воркера.",
};

export type Strings = typeof uk;

const en: Strings = {
  // app chrome — #583 W1.1: the four-tab bar mirrors Android's SelectedTab
  // verbatim (Listen / Catalog / Library / Settings); Profile is a Settings
  // direction, not a tab.
  tabListen: "Listen",
  tabCatalog: "Explore",
  tabLibrary: "Library",
  tabSettings: "Settings",
  back: "← Back",
  appSubtitle: "audiobooks in Ukrainian · web",
  docTitle: "Слухайка — audiobooks in Ukrainian",
  langSwitchAria: "Switch interface language",
  stubInProgress: "{title} is still a work in progress.",
  // profile (the Settings direction, not a tab — #583 W1.1)
  profileTitle: "Profile",
  profileStubWhat: "Profile will appear after the first launch.",
  firebaseNotConfigured: "Firebase is not configured on this deployment",
  restoreFailed: "Could not restore — check the code and your connection",
  nickLabel: "Nickname",
  profileLabel: "Profile",
  restoreCodeLabel: "Recovery code from your phone",
  restoring: "Restoring…",
  restoreProfile: "Restore profile",
  enterCodeHint:
    "Enter the code from ⚙️ Profile on your phone to see your nickname and reviews here.",
  boundHint: "Profile bound — your nickname and reviews are here now.",
  syncTitle: "Progress sync",
  syncSaveError: "Could not change the sync setting. Try again.",
  syncDescription:
    "When on, position mirrors between phone and browser (the latest write wins). Turn it off and mirroring stops immediately; local progress stays.",
  unboundHint:
    "Until the profile is bound, the browser sends nothing personal — progress stays here only.",
  storageLoading: "Restoring your data…",
  storageEvictedTitle: "The browser cleared its storage",
  storageEvictedHint:
    "Your listening positions were removed by the browser. Bind the recovery code from your phone and your data will return on its own.",
  // library — #584 W1.2, ported from Android's LibraryModel labels
  libFilterNew: "New",
  libraryDetailProgress: "Listened {percent}%",
  libraryDetailNoSource:
    "This book has no saved Source URL on the web. Open it in Explore to listen or see the full page.",
  libFilterListening: "Listening",
  libFilterCompleted: "Finished",
  libSortLabel: "Sort",
  libSortRecentlyListened: "Recently listened",
  libSortRecentlyAdded: "Recently added",
  libSortTitle: "By title",
  libSortAuthor: "By author",
  libEmptyTitle: "The Library is empty",
  libEmptyHint:
    "Press «Save» on a card in Explore and the book appears here. After binding the recovery code, your phone’s favorites appear here too.",
  libFilterEmpty: "Nothing under this filter.",
  saveAria: "Save: {title}",
  saveDone: "Saved",
  libSaveFailed: "Couldn’t save the book. Try again.",
  libDeleteFailed: "Couldn’t remove the book. Try again.",
  libCleanupFailed: "Book removed. Some data remains on this device.",
  libSyncFailed: "Changes saved on this device. Sync failed.",
  libActionsAria: "Book actions: {title}",
  libDeletedNotice: "“{title}” was removed from the Library.",
  // deletion — #584 W1.3, Android's BookDeleteOptionsSheet + confirm dialog
  // (en wording mirrors the Android values-en resource set).
  deleteOptionsTitle: "Delete “{title}”",
  deleteOptionsHint: "Choose what exactly to delete",
  deleteOptionsCloseAria: "Close the deletion dialog",
  deleteRemoveLibrary: "Remove “{title}” from the library",
  deleteRemoveLibraryConsequence: "The book will disappear from the list.",
  deleteRemoveLibraryConsequenceFiles:
    "The book will disappear from the list; files on the device stay.",
  deleteDeleteDownload: "Delete the downloaded copy of “{title}”",
  deleteDeleteDownloadConsequence:
    "The book stays in the library but without the offline copy.",
  deleteDeleteEverything: "Delete “{title}” and its files from the device",
  deleteDeleteEverythingConsequence:
    "Completely deletes the book and all of its data. This cannot be undone.",
  deleteDeleteEverythingConsequenceFiles:
    "Completely deletes the book and audio files. This cannot be undone.",
  deleteConfirmTitle: "Delete “{title}”?",
  deleteConfirmBody:
    "“{title}” will be deleted along with {list}. {files} This cannot be undone.",
  deleteConfirmBodyPlain:
    "“{title}” will be deleted. {files} This cannot be undone.",
  deleteScopeAnd: "and",
  deleteScopeChapters: "chapters",
  deleteScopeBookmarks: "bookmarks",
  deleteScopeProgress: "progress",
  deleteScopeDownloads: "downloaded files",
  deleteScopeFilesNone: "There are no downloaded files.",
  deleteScopeFilesWithSize: "Downloaded files: {files} ({size}).",
  deleteScopeFileOne: "file",
  deleteScopeFileFew: "files",
  deleteScopeFileMany: "files",
  deleteConfirmAction: "Delete",
  // listen shelves — #585 W2.1, ported from Android's ListenComposer (ADR-0015)
  listenHeroTitle: "Continue listening",
  listenAlmostDoneTitle: "Almost done",
  listenAlmostDoneReason: "{time} left",
  listenReturnTitle: "Come back to it",
  listenReturnReason: "You listened {days} ago",
  listenNextInSeriesTitle: "Continue the series",
  listenTravelTitle: "Ready for the trip",
  listenTravelReason: "Downloaded · works offline",
  listenShortTitle: "Something short",
  listenShortReason: "~{hours} h of listening",
  listenShortReasonUnderHour: "under an hour of listening",
  listenFavoriteAuthorsTitle: "Favorite authors",
  listenFavoriteAuthorsReason: "You often listen to this author",
  listenRecentlyAddedTitle: "Recently added",
  listenRecentlyAddedReason: "Added this week",
  listenEmptyTitle: "Your shelves will appear here",
  listenEmptyHint:
    "Save a book in Explore and start listening — the “what am I listening to?” shelves fill themselves.",
  listenAllHiddenTitle: "All shelves are hidden",
  listenAllHiddenHint:
    "Your books are still here — bring a shelf back and it appears here again.",
  listenNoMatchingTitle: "No shelf yet",
  listenNoMatchingHint:
    "Your library has books, but none fits the current shelves. Explore or manage your shelves.",
  listenLoadFailed: "Could not load your shelves.",
  listenManageAria: "Manage shelves",
  manageTitle: "Manage shelves",
  manageHint:
    "Order, hiding and restoring. A hidden shelf stays computed but unrendered.",
  manageMoveUpAria: "Move shelf up: {title}",
  manageMoveDownAria: "Move shelf down: {title}",
  manageHideAria: "Hide shelf: {title}",
  manageRestoreAria: "Restore shelf: {title}",
  manageHiddenHeading: "Hidden",
  manageDone: "Done",
  // not interested — #586 W2.2, Android's a11y_not_interested_work + the
  // Recommendation Preference dictionary (HIDE_WORK/REDUCE_SIMILAR/HIDE_AUTHOR)
  notInterestedAria: "Not interested: {title}",
  recommendationsTitle: "Personal recommendations",
  recommendationsHiddenHeading: "Hidden by you",
  recommendationsRestoreDescription: "Restore: {title}",
  actionRestore: "Restore",
  feedbackHideWork: "Don't recommend this book",
  feedbackReduceSimilar: "Fewer like these",
  feedbackHideAuthor: "Don't recommend this author",
  recommendationsEmptyTitle: "Nothing hidden",
  recommendationsEmptyHint:
    "Books marked “Not interested” on the shelves appear here — and can be restored.",
  // W6.1 — #592 participation switch (Settings → Recommendations), the
  // honest web wording of Android's recommendations_shared_switch: the
  // consent is real, the transmission stays disabled until the server
  // layer passes the privacy/security/legal gates (ADR-0030 pending).
  recommendationParticipationTitle: "Help improve shared recommendations",
  recommendationParticipationDescription:
    "Your consent concerns the future server recommendation profile (ADR-0030). Transmission is technically disabled until the privacy, security and legal checks pass; books and history will not be sent. Revoking stops contributions and keeps local recommendations.",
  recommendationParticipationOn: "Consent saved locally",
  recommendationParticipationOff: "Not participating",
  // W6.1 — #592 the «For you» group on Explore: Android's
  // feed_for_you / feed_recommended_for_you / home_no_personal_picks /
  // home_personal_picks_loading and the reason dictionary
  // («Similar to X», «Based on your interest in …»).
  feedForYou: "For you",
  feedRecommendedForYou: "Recommended for you",
  homeNoPersonalPicks: "No personal picks yet.",
  homePersonalPicksLoading: "Preparing personal picks…",
  recommendReasonSimilar: "Similar to “{title}”",
  recommendReasonGenre: "Based on your interest in {genre}",
  recommendReasonCollective: "Liked by listeners who enjoyed “{title}”",
  inLibrary: "In your library",
  // catalog
  searchPlaceholder: "Search…",
  searchAria: "Search",
  closeSearchAria: "Close search",
  allSources: "All sources",
  searching: "Searching…",
  nothingFound: "Nothing found.",
  sourceFailed: "The source did not answer — try later.",
  partialSourcesFailed:
    "Some sources did not answer. Showing the results that are available.",
  loadingCatalog: "Loading the combined catalog…",
  cachedCatalogNotice:
    "Showing the last saved catalog from {date}. Updating is temporarily unavailable.",
  appendFailed: "Could not update the catalog. Already loaded books stay here.",
  loading: "Loading…",
  retry: "Try again",
  showMore: "Show more",
  // W3.1 — Explore shelves
  shelfNewArrivals: "New arrivals",
  shelfCycles: "Cycles",
  shelfCollections: "Collections",
  shelfGroupNew: "Discover something new",
  refreshCatalog: "Refresh",
  refreshCatalogAria: "Refresh catalog",
  openBookPosterAria: "Open book: {title}",
  openCycleAria: "Open cycle: {title}",
  // W3.2 — indexes
  quickTransitions: "Quick transitions",
  navTop100: "Top 100",
  navPerformers: "Performers",
  navAuthors: "Authors",
  navSeries: "Series",
  navCollections: "Collections",
  seriesIndexEmpty: "Series will appear after the catalog loads.",
  collectionsIndexEmpty: "Collections will appear after the catalog loads.",
  top100IndexEmpty: "Top 100 will appear after the catalog loads.",
  peopleIndexEmpty: "The list will appear after the catalog loads.",
  seriesIndexFailed: "Could not load series.",
  top100IndexFailed: "Could not load Top 100.",
  peopleIndexFailed: "Could not load the list.",
  openPersonAria: "Open page: {name}",
  openRankedAria: "Open book: {title}",
  peopleBookOne: "book",
  peopleBookFew: "books",
  peopleBookMany: "books",
  // #582 W0.4 — person bookmarks: the library block and the byline controls.
  yourPeople: "Your authors & performers",
  personRoleAuthor: "Author",
  personRolePerformer: "Performer",
  personBookmarkAddAria: "Bookmark {name}",
  personBookmarkRemoveAria: "Remove bookmark: {name}",
  // W3.3 — the feed filters
  feedFilters: "Filters",
  feedFiltersAria: "Catalog filters",
  feedFiltersCloseAria: "Close filters",
  feedGenres: "Genres",
  feedDuration: "Duration",
  feedResetAll: "Reset all",
  feedDone: "Done",
  durationBucketunder_5h: "Up to 5 h",
  durationBucket5h_to_10h: "5–10 h",
  durationBucket10h_to_20h: "10–20 h",
  durationBucket20h_plus: "Over 20 h",
  narrationSelect: "Narration",
  chooseNarrationAria: "Choose narration: {title}",
  unknownNarrator: "Unknown narrator",
  languageFilterLabel: "Language:",
  all: "All",
  firstLanguageChoiceTitle: "Which languages should show books?",
  firstLanguageChoiceBody:
    "Choose narration languages — you can change this later in settings. Books with an unknown language stay visible.",
  firstLanguageChoiceUkOnly: "Ukrainian only",
  firstLanguageChoiceAll: "All",
  firstLanguageChoiceDone: "Done",
  openBookAria: "Open book: {title}",
  bookRowProgress: "Listened {percent}%",
  listenAria: "Listen: {title}",
  cancelCheckAria: "Cancel check: {title}",
  cancel: "Cancel",
  checking: "Checking availability…",
  noNetwork: "No network. Check your connection and try again.",
  temporaryFailure: "The source is temporarily unresponsive. Try later.",
  audioMissing: "The source serves no audio for this book.",
  sessionRequired: "This source requires a session on its site.",
  openSourceLabel: "Open {label}",
  // book page
  bookFailed: "Book unavailable — the source did not answer.",
  loadingBook: "Loading the book…",
  cachedBookNotice:
    "Showing saved book data. Updating the catalog is temporarily unavailable.",
  sessionCheckHint:
    "To check audio access, open the source in your browser and pass its check if it asks.",
  openSourcePage: "Open the source page",
  readBy: " · read by {narrator}",
  chapters: "Chapters",
  noChapters: "No chapters found — the source serves no audio for this book.",
  listenChapterAria: "Listen: {title}",
  otherNarrations: "Other narrations",
  // W4.1 — the full book page: series + related rows and the reviews block
  maybeInterest: "You may also like",
  inSeries: "In the series",
  reviewsTitle: "Reviews",
  writeReview: "Write a review",
  reviewsCountOne: "{count} review",
  reviewsCountFew: "{count} reviews",
  reviewsCountMany: "{count} reviews",
  reviewsEmpty: "No reviews yet — be the first",
  reviewsCombinedSummary:
    "{value} out of 5, {count} ratings, sources and listeners",
  reviewsCombinedAria:
    "{value} out of 5, {count} ratings, sources and listeners",
  reviewRatingSummary: "{rating} out of 5",
  reviewNarrationChip: "Narration: {tag}",
  reviewEdit: "Edit",
  listenerFallback: "Listener",
  reviewEditAria: "Edit your review of “{title}”, rating {rating} out of 5",
  reviewDeleteAria: "Delete your review of “{title}”, rating {rating} out of 5",
  reviewAuthorActions: "Actions for author {name}'s reviews",
  reviewHideAuthor: "Hide reviews by author {name}",
  reviewPending: "we'll send it once the network is available",
  reviewFormPane: "Review of “{title}”",
  reviewNewTitle: "Your review",
  reviewEditTitle: "Edit review",
  reviewRatingLabel: "Rating",
  reviewEditionLabel: "Narration",
  reviewBodyLabel: "Review text (optional)",
  reviewPublish: "Publish",
  reviewSave: "Save",
  reviewSaving: "Saving…",
  reviewSavedNotice: "Review published.",
  reviewSaveError: "Couldn't save the review. Try again.",
  reviewDeletePane: "Deleting a review",
  reviewDeleteTitle: "Delete the review?",
  reviewDeleteConsequenceWithText:
    "Your review of “{title}” will be deleted: rating {rating} out of 5 and the review text. This cannot be undone.",
  reviewDeleteConsequenceWithoutText:
    "Your review of “{title}” will be deleted: rating {rating} out of 5. This cannot be undone.",
  reviewDeleteConfirm: "Delete",
  editionTagNone: "Do not specify",
  narrationRatingLabel: "Narration:",
  narrationRatingAsk: "Rate the narration",
  narrationRatingDeleteAria: "Delete the narration rating",
  narrationRatingAverage: "{value} · {count}",
  // spec-51 (#697, T9) — listener collections: the web reads the shared
  // documents and renders the block, the rail and the collection screen.
  collectionsWithBookTitle: "Collections with this book",
  collectionsRailTitle: "Listener collections",
  collectionByPseudonym: "a collection by {pseudonym}",
  collectionNoRatings: "No ratings yet",
  collectionVotes: "{count} ratings",
  collectionBooksCount: "Books in the collection: {count}",
  collectionItemUnknown: "Book outside the local library",
  collectionOpenAria: "Open collection: {title} by {pseudonym}",
  collectionPane: "Collection: {title}",
  // #694/#696 — Android's `values-en/strings.xml:194-199` verbatim.
  collectionYourRating: "Your rating",
  collectionVoteError: "Couldn't save your rating. Try again.",
  collectionReport: "Report",
  collectionReportError: "Couldn't send the report. Try again.",
  // player
  miniChapter: "Chapter {n} · {time}",
  miniOpenPlayer: "Open player",
  miniPlay: "Play",
  miniPause: "Pause",
  miniPlayPause: "Play. {work}, {chapter}",
  miniPlayPauseChapter: "Play. {chapter}",
  miniPlayAria: "Play. {work}, {chapter}",
  miniPauseAria: "Pause. {work}, {chapter}",
  playerPlayPause: "{action}. {work}, {chapter}",
  playerPlayPauseChapter: "{action}. {chapter}",
  playPauseAria: "{action}. {work}, {chapter}",
  playPauseChapterAria: "{action}. {chapter}",
  miniSeekForward: "Skip forward 15 seconds",
  close: "✕ Close",
  completed: "Completed",
  chapter: "Chapter {n}",
  chapterOfTotal: "Chapter {n} of {total}",
  position: "Position: {time}",
  playbackPosition: "Playback position",
  prev: "‹ Previous",
  next: "Next ›",
  speed: "Speed:",
  speedExact: "Exact speed",
  bookUnavailable: "Book unavailable",
  // player extras — W5.1 (ticket 12: chapters, sleep timer, bookmarks)
  chaptersCount: "Chapters ({n})",
  bookmarksCount: "Bookmarks ({n})",
  addBookmark: "Add bookmark",
  noBookmarks: "No bookmarks for this book yet.",
  durationUnknown: "Duration unknown",
  sleepTimerPane: "Sleep timer",
  timerOff: "Off",
  timerUntilChapterEnd: "Until chapter end",
  timerMinutes: "{n} minutes",
  timerActive: "Timer active",
  timerRemainingCountdown: "Remaining: {time}",
  timerUntilChapterEndCountdown: "Until chapter end: {time}",
  timerExtend: "Add 15 minutes to the timer",
  timerExtended: "Added 15 minutes. {time} remaining.",
  bookmarkPane: "Add bookmark",
  bookmarkTimestamp: "Position: {time}",
  bookmarkNoteLabel: "Note or an important quote (optional)",
  bookmarkNoteHint: "For example, an important thought from this chapter",
  bookmarkSave: "Save bookmark",
  bookmarkSaved: "Bookmark saved: {chapter}, {time}",
  bookmarkSaveError: "Could not save the bookmark. Try again.",
  bookmarkDefaultNote: "Bookmark at {time}",
  bookmarkDeleteTitle: "Delete bookmark?",
  bookmarkDeleteQuestion:
    "Delete the bookmark in “{title}”, chapter “{chapter}”, {time}?",
  bookmarkDeleteConsequence: "The note “{note}” will be deleted permanently.",
  bookmarkDeleteConsequenceNoNote: "The bookmark will be deleted permanently.",
  bookmarkDeleteConfirm: "Delete",
  bookmarkDeleted: "Bookmark deleted.",
  bookmarkDeleteError: "Could not delete the bookmark. Try again.",
  bookmarkJumpAria:
    "Jump to the bookmark in “{title}”, chapter “{chapter}”, {time}",
  bookmarkDeleteAria:
    "Delete the bookmark in “{title}”, chapter “{chapter}”, {time}",
  // offline — W6.2 (#593)
  offline: "Offline",
  playingFromCache: "Offline — playing from cache",
  cachedBadge: "cached",
  // settings directions — #591 W5.2
  storageTitle: "Storage",
  networkTitle: "Privacy",
  storageUsageHeading: "Usage",
  storageUsageTotal: "{used} of {quota} used",
  storageEstimateUnavailable: "Storage estimate unavailable",
  storageAudioCacheLabel: "Audio cache",
  storageAudioCacheEmpty: "No audio cache",
  storageSnapshotsLabel: "Listening positions",
  storageDangerHeading: "Danger zone",
  storageClearAudioTitle: "Clear the audio cache",
  storageClearAudioQuestion: "Clear the audio cache?",
  storageClearAudioConsequence:
    "Recently listened chapters will leave the offline cache. Positions, bookmarks and the library stay.",
  storageClearAudioConfirm: "Clear",
  storageClearAudioDone: "Audio cache cleared",
  storageResetSnapshotsTitle: "Reset listening positions",
  storageResetSnapshotsQuestion: "Reset listening positions?",
  storageResetSnapshotsConsequence:
    "Every book will restart from the beginning: positions, completion marks and speed on this device will be deleted. Bookmarks and the library stay.",
  storageResetSnapshotsConfirm: "Reset",
  storageResetSnapshotsDone: "Positions reset",
  storageClearError: "Could not clear. Try again.",
  networkPagesTitle: "Source pages",
  networkPagesDescription:
    "The app worker reads them — the browser never opens sources directly.",
  networkAudioTitle: "Audio",
  networkAudioDescription:
    "Plays directly from the source; when a source blocks direct playback — through the app relay.",
  networkRouteTitle: "Private route",
  networkRouteDescription:
    "There is no proxy or Tor on the web: audio requests leave your browser, page requests leave the worker.",
};

export const STRINGS: Record<UiLocale, Strings> = { uk, en };

export type StringKey = keyof Strings;

/** `translate('uk', 'openBookAria', { title })` — `{token}` interpolation. */
export function translate(
  locale: UiLocale,
  key: StringKey,
  params: Readonly<Record<string, string | number>> = {}
): string {
  let out: string = STRINGS[locale][key];
  for (const [name, value] of Object.entries(params)) {
    out = out.replaceAll(`{${name}}`, String(value));
  }
  return out;
}
