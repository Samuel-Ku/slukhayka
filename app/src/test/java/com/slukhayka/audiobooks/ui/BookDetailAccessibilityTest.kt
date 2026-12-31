package com.slukhayka.audiobooks.ui

import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.player.BookListeningTime
import com.slukhayka.audiobooks.ui.screens.bookdetail.BookDetailIdentityHeader
import com.slukhayka.audiobooks.ui.screens.bookdetail.BookDetailCanonicalSummary
import com.slukhayka.audiobooks.ui.screens.BookDetailLinkOrigin
import com.slukhayka.audiobooks.ui.screens.bookdetail.BookDetailPrimaryActions
import com.slukhayka.audiobooks.ui.screens.bookdetail.BookDetailDownloadAction
import com.slukhayka.audiobooks.ui.screens.bookdetail.bookDetailDownloadAction
import com.slukhayka.audiobooks.ui.screens.bookdetail.FavoriteButton
import com.slukhayka.audiobooks.ui.screens.bookdetail.WorkSourceRowCard
import com.slukhayka.audiobooks.ui.screens.bookDetailPresentation
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BookDetailAccessibilityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val book = AudiobookEntity(
        id = "book-detail-a11y",
        title = "Трохи ненависті",
        author = "Джо Аберкромбі",
        narrator = "Pik CAH4E3",
        description = "Опис",
        coverDrawableRes = 0,
        coverImageUrl = null,
        genre = "Фентезі",
        sourceUrl = "https://4read.org/trohy-nenavysti",
        totalChapters = 4,
        totalDurationSeconds = 3_600
    )

    @Test
    @Config(sdk = [35], qualifiers = "uk")
    fun primaryActionNamesTheSelectedNarrationAndItsResumeChapter() {
        var played: String? = null
        var selected by mutableStateOf(book.copy(id = "selected-narration", narrator = "Олександра").apply { language = "uk" })
        composeTestRule.setContent {
            AudiobookTheme {
                BookDetailPrimaryActions(
                    workTitle = selected.title,
                    playLabel = "Продовжити з 05:00",
                    streamOnly = true,
                    downloadAction = BookDetailDownloadAction.Start,
                    downloadProgress = 0f,
                    onPlay = { played = selected.id },
                    onDownload = {},
                    onAddBookmark = {},
                    editionBook = selected,
                    heroEditionId = book.id,
                    resumeChapterLabel = "Розділ 2 із 4",
                )
            }
        }
        composeTestRule.onNodeWithTag("book_detail_playback_edition")
            .assertTextContains("Озвучує: Олександра", substring = true)
            .assertTextContains("Українська", substring = true)
            .assertTextContains("1:00:00", substring = true)
        composeTestRule.onNodeWithText("Розділ 2 із 4").assertIsDisplayed()
        composeTestRule.onNodeWithText("Продовжити з 05:00").performClick()
        composeTestRule.runOnIdle {
            assertEquals("selected-narration", played)
            selected = book.copy(
                id = "another-narration", narrator = "Інший голос", totalDurationSeconds = 1800,
            ).apply { language = "en" }
        }
        composeTestRule.onNodeWithTag("book_detail_playback_edition")
            .assertTextContains("Озвучує: Інший голос", substring = true)
            .assertTextContains("English", substring = true)
            .assertTextContains("30:00", substring = true)
        composeTestRule.onNodeWithText("Продовжити з 05:00").performClick()
        composeTestRule.runOnIdle {
            assertEquals("another-narration", played)
            selected = book.copy().apply { language = "uk" }
        }
        composeTestRule.onNodeWithTag("book_detail_playback_edition").assertTextEquals("Українська")
    }

    @Test
    fun wholeBookTimeShowsKnownTotalAndSpeedAdjustedRemaining() {
        val presentation = bookDetailPresentation(book, emptyList(), emptyList())
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                BookDetailCanonicalSummary(
                    presentation = presentation,
                    listeningTime = BookListeningTime(
                        totalSeconds = 990,
                        remainingSeconds = 530,
                        hasUnknownChapterDurations = false
                    )
                )
            }
        }
        composeTestRule.onNodeWithTag("book_detail_playback_edition")
            .assertTextContains("4 розділи", substring = true)
            .assertTextContains("16:30", substring = true)
            .assertTextContains("Залишилось 8 хв", substring = true)
    }

    @Test
    fun unknownWholeBookTimeIsNamedInsteadOfZero() {
        val presentation = bookDetailPresentation(book.copy(totalDurationSeconds = 0), emptyList(), emptyList())
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                BookDetailCanonicalSummary(presentation = presentation)
            }
        }
        composeTestRule.onNodeWithTag("book_detail_playback_edition")
            .assertTextContains("Тривалість невідома", substring = true)
        composeTestRule.onAllNodesWithText("00:00", substring = true).assertCountEquals(0)
    }

    @Test
    fun identityHeaderReadsWorkTitleOnceAndMarksItAsHeading() {
        val presentation = bookDetailPresentation(book, emptyList(), emptyList())

        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface {
                    BookDetailIdentityHeader(book = book, presentation = presentation)
                }
            }
        }

        composeTestRule.onAllNodesWithText(book.title, substring = false)
            .assertCountEquals(1)
        composeTestRule.onNodeWithText(book.title)
            .assertIsFocused()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
        composeTestRule.onNodeWithContentDescription(book.title, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun changingToASameTitleEditionRefocusesTheBookHeading() {
        val presentation = bookDetailPresentation(book, emptyList(), emptyList())
        var editionId by mutableStateOf("edition-a")

        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Column {
                    BookDetailCanonicalSummary(
                        presentation = presentation,
                        entryFocusKey = editionId
                    )
                    Button(
                        onClick = {},
                        modifier = Modifier.testTag("outside_book_heading")
                    ) {
                        Text("Інша дія")
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("outside_book_heading")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()

        composeTestRule.runOnUiThread { editionId = "edition-b" }

        composeTestRule.onNodeWithTag("book_detail_title").assertIsFocused()
    }

    @Test
    fun recomposingIdentityHeaderDoesNotRepeatItsInitialFocus() {
        val presentation = bookDetailPresentation(book, emptyList(), emptyList())
        var showHeader by mutableStateOf(true)
        var initialFocusPending by mutableStateOf(true)

        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Column {
                    if (showHeader) {
                        BookDetailCanonicalSummary(
                            presentation = presentation,
                            requestInitialFocus = initialFocusPending,
                            onInitialFocusHandled = { initialFocusPending = false }
                        )
                    }
                    Button(
                        onClick = {},
                        modifier = Modifier.testTag("outside_recomposed_heading")
                    ) {
                        Text("Інша дія")
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("book_detail_title").assertIsFocused()
        composeTestRule.onNodeWithTag("outside_recomposed_heading")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()

        composeTestRule.runOnUiThread { showHeader = false }
        composeTestRule.runOnUiThread { showHeader = true }

        composeTestRule.onNodeWithTag("outside_recomposed_heading").assertIsFocused()
    }

    @Test
    fun childRoutesReturnFocusToTheExactLaunchingBookLink() {
        val seriesBook = book.copy().also {
            it.seriesTitle = "Перший закон"
            it.seriesUrl = "https://4read.org/series/first-law"
        }
        val presentation = bookDetailPresentation(
            seriesBook,
            emptyList(),
            emptyList()
        )
        var returnOrigin by mutableStateOf<BookDetailLinkOrigin?>(null)
        var openedOrigin: BookDetailLinkOrigin? = null
        var restoredOrigin: BookDetailLinkOrigin? = null

        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Column {
                    BookDetailCanonicalSummary(
                        presentation = presentation,
                        entryFocusKey = book.id,
                        returnFocusOrigin = returnOrigin,
                        onChildRouteOpened = { openedOrigin = it },
                        onReturnFocusRestored = { restoredOrigin = it }
                    )
                    Button(
                        onClick = {},
                        modifier = Modifier.testTag("outside_book_links")
                    ) {
                        Text("Інша дія")
                    }
                }
            }
        }

        listOf(
            BookDetailLinkOrigin.AUTHOR to "book_detail_author_link",
            BookDetailLinkOrigin.NARRATOR to "book_detail_narrator_link",
            BookDetailLinkOrigin.SERIES to "book_detail_series_pill"
        ).forEach { (origin, tag) ->
            composeTestRule.runOnUiThread {
                openedOrigin = null
                restoredOrigin = null
            }
            composeTestRule.onNodeWithTag(tag).performClick()
            composeTestRule.runOnIdle { assertEquals(origin, openedOrigin) }

            composeTestRule.onNodeWithTag("outside_book_links")
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused()
            composeTestRule.runOnUiThread { returnOrigin = origin }

            composeTestRule.onNodeWithTag(tag).assertIsFocused()
            composeTestRule.runOnIdle { assertEquals(origin, restoredOrigin) }
            composeTestRule.runOnUiThread { returnOrigin = null }
        }
    }

    @Test
    fun personBookmarksStayBesideTheirNamesAndSeriesDoesNotStretchMetadataRow() {
        val seriesBook = book.copy().also {
            it.seriesTitle = "Перший закон — довга назва циклу"
            it.seriesUrl = "https://4read.org/series/first-law"
        }
        val presentation = bookDetailPresentation(seriesBook, emptyList(), emptyList())

        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface {
                    Column(modifier = Modifier.width(320.dp)) {
                        BookDetailCanonicalSummary(presentation = presentation, universeName = "Перший закон")
                    }
                }
            }
        }

        val authorBookmark = composeTestRule.onNodeWithTag("book_detail_author_bookmark")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val narratorBookmark = composeTestRule.onNodeWithTag("book_detail_narrator_bookmark")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val author = composeTestRule.onNodeWithTag("book_detail_author_link").fetchSemanticsNode().boundsInRoot
        val narrator = composeTestRule.onNodeWithTag("book_detail_narrator_link").fetchSemanticsNode().boundsInRoot
        assertEquals(author.right, authorBookmark.left, 0.01f)
        assertEquals(narrator.right, narratorBookmark.left, 0.01f)
        composeTestRule.onNodeWithText("Всесвіт: «Перший закон»").assertExists()
        composeTestRule.onAllNodesWithText("Всесвіт неправильний?", useUnmergedTree = true).assertCountEquals(0)
        listOf("book_detail_author_link", "book_detail_narrator_link",
            "book_detail_author_bookmark", "book_detail_narrator_bookmark").forEach { tag ->
            composeTestRule.onNodeWithTag(tag).assertHeightIsAtLeast(24.dp)
        }

        val metadataBottom = composeTestRule.onNodeWithTag("book_detail_metadata_chips")
            .fetchSemanticsNode().boundsInRoot.bottom
        val seriesTop = composeTestRule.onNodeWithTag("book_detail_series_row")
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue("series must have its own row: top=$seriesTop bottom=$metadataBottom", seriesTop >= metadataBottom)
        composeTestRule.onNodeWithTag("book_detail_series_pill")
            .assertHeightIsAtLeast(24.dp)
    }

    @Test
    fun favoriteActionExposesCurrentStateAndContextualNextAction() {
        var clicked = false
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                FavoriteButton(
                    isFavorite = false,
                    bookTitle = book.title,
                    onToggle = { clicked = true }
                )
            }
        }

        composeTestRule.onNodeWithTag("favorite_toggle_button")
            .assertContentDescriptionEquals("Додати «${book.title}» до улюблених")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Не в улюблених"
                )
            )
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        assertTrue(clicked)
    }

    @Test
    fun currentSourceExposesSelectionAndAlternativeSourceExposesContextualAction() {
        val presentation = bookDetailPresentation(
            book = book,
            sourceProfiles = emptyList(),
            playableSources = listOf(
                SourceCatalog.WorkSourceRow(
                    sourceId = "4read",
                    sourceName = "4read",
                    url = book.sourceUrl,
                    streamOnly = false
                ),
                SourceCatalog.WorkSourceRow(
                    sourceId = "sluhay",
                    sourceName = "Sluhay",
                    url = "https://sluhay.example/book",
                    streamOnly = true
                )
            )
        )
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface {
                    Column {
                        WorkSourceRowCard(
                            source = presentation.sources[0],
                            workTitle = book.title
                        )
                        WorkSourceRowCard(
                            source = presentation.sources[1],
                            workTitle = book.title
                        )
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("work_source_4read")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Selected,
                    true
                )
            )
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Поточне джерело"
                )
            )
        composeTestRule.onAllNodesWithText("Потрібен браузер", useUnmergedTree = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Поточна", useUnmergedTree = true).assertCountEquals(1)
        composeTestRule.onNodeWithTag("work_source_sluhay")
            .assertContentDescriptionEquals("Джерело Sluhay для «${book.title}»")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Інше джерело, тільки стрімінг"
                )
            )
            .assertHeightIsAtLeast(24.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test
    fun primaryActionsRemainReachableAtTwoHundredPercentFontScale() {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                    Surface {
                        BookDetailPrimaryActions(
                            workTitle = book.title,
                            playLabel = "Слухати",
                            streamOnly = false,
                            downloadAction = BookDetailDownloadAction.Start,
                            downloadProgress = 0f,
                            onPlay = {},
                            onDownload = {},
                            onAddBookmark = {},
                            modifier = Modifier.width(320.dp)
                        )
                    }
                }
            }
        }

        listOf("play_book_button", "download_offline_button", "bookmark_button").forEach { tag ->
            composeTestRule.onNodeWithTag(tag)
                .assertExists()
                .assertHeightIsAtLeast(24.dp)
        }
    }

    @Test
    fun bookmarkActionIsUnavailableWithReasonWhenPositionIsMissing() {
        var bookmarkClicks = 0
        var available by mutableStateOf(false)
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface {
                    BookDetailPrimaryActions(
                        workTitle = book.title,
                        playLabel = "Слухати",
                        streamOnly = false,
                        downloadAction = BookDetailDownloadAction.Start,
                        downloadProgress = 0f,
                        onPlay = {},
                        onDownload = {},
                        onAddBookmark = { bookmarkClicks += 1 },
                        bookmarkAvailable = available,
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("bookmark_button")
            .assertIsNotEnabled()
            .assertContentDescriptionEquals("Додати закладку для «${book.title}»")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Недоступно: у цієї книги ще немає збереженої позиції. Почніть слухати, щоб додати закладку."
                )
            )
            .performClick()
        composeTestRule.runOnIdle { assertEquals(0, bookmarkClicks) }

        composeTestRule.runOnIdle { available = true }
        composeTestRule.onNodeWithTag("bookmark_button")
            .assertIsEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            .performClick()
        composeTestRule.runOnIdle { assertEquals(1, bookmarkClicks) }
    }

    @Test
    @Config(sdk = [35])
    fun activeDownloadCanBeCancelledFromTheBookActions() {
        var downloadClicks = 0
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface {
                    BookDetailPrimaryActions(
                        workTitle = book.title,
                        playLabel = "Слухати",
                        streamOnly = false,
                        downloadAction = BookDetailDownloadAction.Cancel,
                        downloadProgress = 0.42f,
                        onPlay = {},
                        onDownload = { downloadClicks += 1 },
                        onAddBookmark = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("download_offline_button")
            .assertIsEnabled()
            .assertContentDescriptionEquals(
                "Скасувати завантаження «${book.title}»: 42%"
            )
            .assertTextContains("Скасувати · 42%")
            .performClick()
        composeTestRule.runOnIdle { assertEquals(1, downloadClicks) }
    }

    @Test
    @Config(sdk = [35])
    fun cancelledDownloadOffersAnExplicitContinueAction() {
        var downloadClicks = 0
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface {
                    BookDetailPrimaryActions(
                        workTitle = book.title,
                        playLabel = "Слухати",
                        streamOnly = false,
                        downloadAction = BookDetailDownloadAction.Continue,
                        downloadProgress = 0.42f,
                        onPlay = {},
                        onDownload = { downloadClicks += 1 },
                        onAddBookmark = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("download_offline_button")
            .assertIsEnabled()
            .assertContentDescriptionEquals(
                "Продовжити завантаження «${book.title}»: 42% готово"
            )
            .assertTextContains("Продовжити")
            .performClick()
        composeTestRule.runOnIdle { assertEquals(1, downloadClicks) }
    }

    @Test
    fun downloadStateRoutesToExactlyOneUserAction() {
        assertEquals(
            BookDetailDownloadAction.Cancel,
            bookDetailDownloadAction(isDownloading = true, isPaused = false, isDownloaded = false)
        )
        assertEquals(
            BookDetailDownloadAction.Continue,
            bookDetailDownloadAction(isDownloading = false, isPaused = true, isDownloaded = false)
        )
        assertEquals(
            BookDetailDownloadAction.Remove,
            bookDetailDownloadAction(isDownloading = false, isPaused = false, isDownloaded = true)
        )
        assertEquals(
            BookDetailDownloadAction.Start,
            bookDetailDownloadAction(isDownloading = false, isPaused = false, isDownloaded = false)
        )
    }
}
