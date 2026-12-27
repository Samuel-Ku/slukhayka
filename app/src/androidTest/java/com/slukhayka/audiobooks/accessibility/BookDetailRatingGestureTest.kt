package com.slukhayka.audiobooks.accessibility

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.slukhayka.audiobooks.AppBottomBar
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.testing.TestHostActivity
import com.slukhayka.audiobooks.ui.SelectedTab
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.screens.*
import com.slukhayka.audiobooks.ui.screens.bookdetail.*
import com.slukhayka.audiobooks.ui.theme.*
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Exercise the real book controls without a signed-in account or a network write. */
class BookDetailRatingGestureTest {
    @get:Rule val rule = createAndroidComposeRule<TestHostActivity>()

    @Test fun bookmarkAndRatingAreIndependent() {
        val artwork = File(rule.activity.filesDir, "book-art.png").takeIf { it.isFile }
        val book = AudiobookEntity(
            id = "book-rating-test", title = "Ведмідь, миша та гарбуз", author = "Українські казки",
            narrator = "Willow", genre = "Казка", coverDrawableRes = 0, coverImageUrl = artwork?.absolutePath,
            description = "Це повчальна історія про дружбу, хитрість і справедливість. " +
                "Ведмідь разом з мишкою виростили великий гарбуз, але коли настав час ділити врожай, " +
                "ведмідь вирішив обхитрити маленьку подругу. Він запропонував хитрий план, щоб " +
                "забрати собі все. Чи вдасться мишці знайти спосіб повернути своє?",
            totalChapters = 1, totalDurationSeconds = 310L, sourceUrl = ""
        ).apply { language = "uk" }
        val presentation = bookDetailPresentation(book, emptyList(), emptyList())
        var narratorSaved by mutableStateOf(false)
        var rating by mutableStateOf<Int?>(null)
        val writes = mutableListOf<Int>()
        var loaded by mutableStateOf(false)
        rule.setContent {
            PaperInkTheme(darkTheme = true) {
                var accent by remember { mutableStateOf(com.slukhayka.audiobooks.ui.components.paperink.horizonCoverAccent(book.title)) }
                Scaffold(
                    modifier = Modifier.horizonBackground(accent),
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    topBar = {
                        BookDetailTopBar {
                            FavoriteButton(false, {}, book.title)
                            IconButton(onClick = {}) { Icon(PaperInkIcons.More, stringResource(R.string.book_detail_more_actions)) }
                        }
                    },
                    bottomBar = { AppBottomBar(SelectedTab.EXPLORE, bookDetailOpen = true, onSelect = {}) }
                ) { insets ->
                    Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())) {
                        BookDetailIdentityHeader(
                            book = book,
                            presentation = presentation,
                            canRateNarration = true,
                            ownNarrationRating = rating,
                            onRateNarration = { writes.add(it); rating = it },
                            onDeleteNarrationRating = rating?.let { { rating = null } },
                            onGenreClick = {},
                            narratorBookmark = PersonBookmarkControl(
                                isBookmarked = narratorSaved,
                                onToggle = { narratorSaved = !narratorSaved }
                            ),
                            artworkAccent = accent,
                            onArtworkLoaded = { accent = extractArtworkAccent(it) ?: accent; loaded = true },
                            playbackActions = {
                                Column {
                                    BookDetailPrimaryActions(
                                        book.title, stringResource(R.string.book_detail_play_start),
                                        false, BookDetailDownloadAction.Start, 0f, {}, {}, {}
                                    )
                                    BookDetailCollectionRow({}, BookDetailSizeLine.Estimated(7, false))
                                }
                            }
                        )
                        Column(Modifier.padding(horizontal = PaperInkDimens.SpacePage)) {
                            BookDetailDescription(presentation)
                        }
                    }
                }
            }
        }
        if (artwork != null) rule.waitUntil(15_000) { loaded }
        rule.waitForIdle()
        capture("book-detail")
        val narrator = rule.onNodeWithTag("book_detail_narrator_bookmark")
        narrator.performClick()
        rule.runOnIdle { assertEquals(true, narratorSaved); assertEquals(null, rating) }
        val scale = rule.onNodeWithTag("narration_rating_own_stars").performScrollTo()
        scale.performTouchInput {
            down(Offset(width * .1f, centerY))
            advanceEventTime(600)
            moveTo(Offset(width * .9f, centerY))
            moveTo(Offset(width * .7f, centerY))
        }
        rule.runOnIdle { assertEquals(emptyList<Int>(), writes) }
        capture("book-drag")
        scale.performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf(4), writes); assertEquals(true, narratorSaved) }
        capture("book-rated")
        narrator.performClick()
        rule.runOnIdle { assertEquals(false, narratorSaved); assertEquals(4, rating) }
        rule.onNodeWithTag("book_detail_description_toggle").performScrollTo().performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.book_detail_less)).performScrollTo().assertIsDisplayed()
        capture("book-expanded")
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("bookScreens") != "true") return
        rule.waitForIdle()
        android.os.SystemClock.sleep(500)
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(rule.activity.filesDir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
