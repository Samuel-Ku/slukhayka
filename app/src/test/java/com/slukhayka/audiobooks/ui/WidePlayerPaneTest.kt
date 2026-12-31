package com.slukhayka.audiobooks.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Insets
import android.view.WindowInsets
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.AudiobookApp
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.ui.library.ListenComposer.BlockId
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import androidx.compose.ui.test.performClick
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * #1205 — the two placements of the player, and the mini-player's column, on
 * the REAL composition root.
 *
 * The frames in `LargeScreenSnapshotTest` show what the boundary looks like;
 * this class pins the WIRING behind them, which a frame only mirrors: it renders
 * [AudiobookApp] itself, on a window of exactly 840 dp and of exactly 839 dp, so
 * a `rememberShowsPlayerPane(...)` that is read but not used — or a pane drawn
 * on the wrong side of the line — fails here.
 *
 * The window is the only thing that differs between the two player tests: the
 * same book, the same open player, 840 dp versus 839. That is the boundary the
 * owner's decision (issue #1205, 2026-10-10) draws, and there is deliberately no
 * height condition to trip it (decision 3).
 *
 * Audio is a real (silent) local PCM file, the recipe `AchievementNoticeLifecycleTest`
 * uses: preparation then stays off the network, and the player has a book to
 * show without a source fetch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "uk-rUA-w840dp-h1000dp-420dpi", sdk = [36])
class WidePlayerPaneTest {

    @get:Rule
    val compose = createComposeRule()

    /**
     * #1711/#1712 — the host Activity the rule composes into. Held so a test
     * can hand Compose the system-bar insets a phone would report; Robolectric
     * draws no real bars, so without this the edge-to-edge contract would only
     * be asserted at zero and pass vacuously.
     */
    private lateinit var hostActivity: Activity
    private lateinit var backDispatcher: OnBackPressedDispatcher

    private val book = AudiobookEntity(
        id = "wide-pane-book",
        title = "Нейромант",
        author = "Вільям Гібсон",
        narrator = "Олександр Завальський",
        description = "",
        coverDrawableRes = 0,
        genre = "Кіберпанк",
        sourceUrl = "https://example.invalid/book",
        isDownloaded = true,
        totalDurationSeconds = 30L,
        totalChapters = 1
    )
    private val chapter = ChapterEntity(
        id = "wide-pane-chapter",
        bookId = book.id,
        chapterIndex = 0,
        title = "Розділ 1. Зустріч у Чіба-сіті",
        durationSeconds = 30L
    )

    /**
     * #1857 — the book the listener OPENS, while the player is on [book]. It is
     * a materialized PERSONAL library row so the book page resolves from Room
     * exactly as it does after a tap on a library card.
     */
    private val pageBook = AudiobookEntity(
        id = "wide-pane-page-book",
        title = "Дюна",
        author = "Френк Герберт",
        narrator = "Олександр Завальський",
        description = "",
        coverDrawableRes = 0,
        genre = "Фантастика",
        sourceUrl = "",
        isDownloaded = true,
        totalDurationSeconds = 60L,
        totalChapters = 1
    )
    private val pageChapter = ChapterEntity(
        id = "wide-pane-page-chapter",
        bookId = pageBook.id,
        chapterIndex = 0,
        title = "Розділ 1. Арракіс",
        durationSeconds = 60L
    )

    /**
     * The unmerged tree on purpose: the tags this class reads (`player_pane`,
     * `mini_player_bar`) sit on plain layout nodes, and an unmerged lookup finds
     * them whatever their ancestors merge.
     */
    private fun awaitTag(tag: String) {
        compose.waitUntil(20_000) {
            runCatching {
                compose.onAllNodesWithTag(tag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }.getOrDefault(false)
        }
    }

    // A transient overlay can own a second root. Measure the window containing
    // the control under test, keeping the uniqueness and inset assertions intact.
    private fun windowContaining(tag: String) = compose.onNode(
        isRoot() and hasAnyDescendant(hasTestTag(tag)),
        useUnmergedTree = true
    ).getUnclippedBoundsInRoot()

    private fun awaitGone(tag: String) {
        compose.waitUntil(20_000) {
            runCatching {
                compose.onAllNodesWithTag(tag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isEmpty()
            }.getOrDefault(false)
        }
    }

    /**
     * #1857 — the book page's row in Room, written the way the app writes a
     * saved book. The page reads [AudiobookDatabase] through `selectedBook`, so
     * without the row the screen would render nothing and a missing mini-player
     * would prove nothing.
     */
    private fun seedPageBook() {
        runBlocking {
            val dao = AudiobookDatabase.getDatabase(
                ApplicationProvider.getApplicationContext<App>()
            ).audiobookDao()
            dao.insertAudiobooks(listOf(pageBook))
            dao.insertChapters(listOf(pageChapter))
            dao.upsertLibraryEntry(pageBook.id, pageBook.id, false, 1L, 0f)
        }
    }

    @Test
    @Config(qualifiers = "uk-rUA-w839dp-h1000dp-420dpi", sdk = [36])
    fun `wide queue keeps the newest narration and opens its page without starting playback`() {
        seedPageBook()
        val dao = AudiobookDatabase.getDatabase(ApplicationProvider.getApplicationContext<App>())
            .audiobookDao()
        val alternate = book.copy(id = "current-alt", title = "Нейромант в іншому озвученні")
        val older = pageBook.copy(id = "page-alt", title = "Дюна в іншому озвученні")
        book.mergeKey = "нейромант|гібсон"
        val newest = PlaybackProgressEntity(pageBook.id, pageBook.id, lastListenedAt = 30L)
        val previous = PlaybackProgressEntity(older.id, older.id, lastListenedAt = 20L)
        runBlocking {
            dao.insertAudiobooks(listOf(book, alternate, older))
            for ((original, other) in listOf(book to alternate, pageBook to older)) {
                val key = if (original == book) book.mergeKey else "дюна|герберт"
                dao.upsertWork(WorkEntity(key, key, original.title, original.author))
                dao.upsertLibraryEntry(original.id, key, false, 1L, 0f)
                dao.upsertLibraryEntry(other.id, key, false, 1L, 0f)
            }
            dao.savePlaybackProgress(PlaybackProgressEntity(alternate.id, alternate.id, lastListenedAt = 40L))
            dao.savePlaybackProgress(previous)
            dao.savePlaybackProgress(newest)
        }

        val viewModel = composeRootWithAPausedBook()
        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("full_player_screen")
        // The library underneath the overlay can contain the same titles.
        fun card(title: String) = hasAnyAncestor(hasTestTag("full_player_screen")) and hasText(title)
        val target = card(pageBook.title)
        compose.waitUntil(20_000) { compose.onAllNodes(target).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(card(alternate.title)).assertDoesNotExist()
        compose.onNode(card(older.title)).assertDoesNotExist()

        // The older narration was eligible, but lost to the more recent one.
        runBlocking { dao.savePlaybackProgress(newest.copy(isCompleted = true)) }
        val fallback = card(older.title)
        compose.waitUntil(20_000) { compose.onAllNodes(fallback).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(target).assertDoesNotExist()

        // Observe the last eligible card disappearing, past the initial empty emission.
        runBlocking { dao.savePlaybackProgress(previous.copy(isCompleted = true)) }
        compose.waitUntil(20_000) { compose.onAllNodes(fallback).fetchSemanticsNodes().isEmpty() }
        compose.onNode(target).assertDoesNotExist()
        compose.onNodeWithTag("full_player_screen").assertExists()
        compose.onNode(card(alternate.title)).assertDoesNotExist()

        runBlocking { dao.savePlaybackProgress(newest) }
        compose.waitUntil(20_000) { compose.onAllNodes(target).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(target).assertIsDisplayed().performClick()
        awaitTag("book_detail_screen")
        compose.runOnIdle {
            assertEquals(pageBook.id, viewModel.selectedBookId.value)
            assertEquals(book.id, viewModel.playerState.value.currentBook?.id)
            assertFalse(viewModel.playerState.value.isPlaying)
        }
    }

    /** Opens the page over whichever root is showing, as a card tap does. */
    private fun openBookPage(viewModel: MainViewModel) {
        compose.runOnIdle { viewModel.selectBook(pageBook.id) }
        awaitTag("book_detail_screen")
        compose.onNodeWithTag("book_detail_screen", useUnmergedTree = true).assertExists()
    }

    private fun closeBookPage(viewModel: MainViewModel) {
        compose.runOnIdle { viewModel.selectBook(null) }
        awaitGone("book_detail_screen")
    }

    /**
     * The real root, on the LIBRARY tab, with a paused book loaded in the
     * player: the state both the mini-player's bar and the full player read.
     *
     * #1711 — [statusBarDp] and [navigationBarDp] hand Compose the insets a
     * phone reports; Robolectric has no real bars, so the edge-to-edge
     * assertions would otherwise test all-zero insets and prove nothing.
     */
    private fun composeRootWithAPausedBook(
        statusBarDp: Int = 0,
        navigationBarDp: Int = 0,
        imeDp: Int = 0,
        initialPositionSeconds: Long = 0L
    ): MainViewModel {
        val app = ApplicationProvider.getApplicationContext<App>()
        val viewModel = MainViewModel(app)
        backDispatcher = OnBackPressedDispatcher()

        val audio = app.filesDir.resolve("wide-player-pane.wav")
        audio.writeBytes(silentWav(seconds = 2))

        compose.setContent {
            val host = LocalActivity.current
            hostActivity = requireNotNull(host) {
                "the compose test host must be an Activity, was $host"
            }
            val lifecycleOwner = LocalLifecycleOwner.current
            CompositionLocalProvider(
                LocalOnBackPressedDispatcherOwner provides remember(backDispatcher) {
                    object : OnBackPressedDispatcherOwner {
                        override val onBackPressedDispatcher: OnBackPressedDispatcher =
                            backDispatcher
                        override val lifecycle: Lifecycle = lifecycleOwner.lifecycle
                    }
                }
            ) {
                AudiobookTheme(darkTheme = true) {
                    AudiobookApp(viewModel = viewModel)
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            viewModel.selectTab(SelectedTab.LIBRARY)
            viewModel.playerManager.loadAndPlayBook(
                book = book,
                chapters = listOf(chapter),
                initialPositionSeconds = initialPositionSeconds,
                playable = listOf(
                    SourceCatalog.PlayableChapter(
                        chapter = chapter,
                        track = SourceTrackEntity(
                            id = "wide-pane-track",
                            sourceId = "wide-pane-source",
                            trackIndex = 0,
                            url = audio.absolutePath,
                            localFilePath = audio.absolutePath
                        )
                    )
                ),
                autoPlay = false
            )
        }
        compose.waitUntil(20_000) {
            viewModel.playerState.value.currentBook?.id == book.id
        }
        if (statusBarDp > 0 || navigationBarDp > 0 || imeDp > 0) {
            applySystemBars(statusBarDp, navigationBarDp, imeDp)
        }
        compose.waitForIdle()
        return viewModel
    }

    /**
     * #1711 — dispatches the system-bar insets a 3-button device reports onto
     * the host window, so the real root composes with them exactly as it does
     * on a device.
     */
    @SuppressLint("NewApi") // The class runs on sdk = [36]; the builder is API 29+.
    private fun applySystemBars(statusBarDp: Int, navigationBarDp: Int, imeDp: Int = 0) {
        compose.runOnUiThread {
            val window = hostActivity.window
            // Production runs edge-to-edge (MainActivity.enableEdgeToEdge());
            // the bare test host must opt in before the insets are dispatched.
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val density = hostActivity.resources.displayMetrics.density
            val statusBarPx = (statusBarDp * density).roundToInt()
            val navigationBarPx = (navigationBarDp * density).roundToInt()
            val imePx = (imeDp * density).roundToInt()
            val builder = WindowInsets.Builder()
                .setInsets(
                    WindowInsets.Type.systemBars(),
                    Insets.of(0, statusBarPx, 0, navigationBarPx)
                )
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, statusBarPx, 0, 0))
                .setInsets(
                    WindowInsets.Type.navigationBars(),
                    Insets.of(0, 0, 0, navigationBarPx)
                )
                .setVisible(WindowInsets.Type.statusBars(), true)
                .setVisible(WindowInsets.Type.navigationBars(), true)
            if (imePx > 0) {
                builder
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, imePx))
                    .setVisible(WindowInsets.Type.ime(), true)
            }
            window.decorView.dispatchApplyWindowInsets(builder.build())
        }
        compose.waitForIdle()
    }

    private fun silentWav(seconds: Int): ByteArray {
        val dataSize = 8_000 * seconds * 2
        val wav = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1.toShort()).putShort(1.toShort()).putInt(8_000)
            .putInt(16_000).putShort(2.toShort()).putShort(16.toShort())
            .put("data".toByteArray()).putInt(dataSize)
        return wav.array()
    }

    // ------------------------------------------------- the player at 840 dp

    /**
     * The criterion, stated as geometry: on a window past the line the player
     * takes a pane on the RIGHT — it neither starts at the window's left edge
     * nor fills its width — and the content it was opened from is still drawn
     * beside it.
     */
    @Test
    fun `a listener can expand the side player without changing the book`() {
        val viewModel = composeRootWithAPausedBook()
        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("player_pane")
        val id = compose.runOnIdle { viewModel.playerState.value.currentBook!!.id }
        compose.onNodeWithTag("player_actions_button").performClick()
        compose.onNodeWithTag("expand_player").performClick()
        awaitGone("player_pane")
        awaitTag("full_player_screen")
        compose.runOnIdle { assertTrue(viewModel.playerState.value.currentBook?.id == id) }
    }

    @Test
    fun `at 840 dp the open player takes the side pane and the content stays`() {
        val viewModel = composeRootWithAPausedBook()

        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("player_pane")

        compose.onNodeWithTag("player_pane", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("navigation_rail", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("library_screen", useUnmergedTree = true).assertIsDisplayed()

        val window = windowContaining("player_pane")
        val player = compose.onNodeWithTag("full_player_screen", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val content = compose.onNodeWithTag("library_screen", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertTrue(
            "the player must not start at the window's left edge: $player",
            player.left.value > 0f
        )
        val windowWidth = window.right.value - window.left.value
        val playerWidth = player.right.value - player.left.value
        assertTrue(
            "the player must NOT replace the screen: its width is " +
                "$playerWidth dp of $windowWidth dp",
            playerWidth < windowWidth
        )
        assertTrue("the player pane was not laid out: $player", playerWidth > 0f)
        assertTrue(
            "the content must keep the leading share beside the player " +
                "(content right=${content.right}, player left=${player.left})",
            content.right.value <= player.left.value + 1f
        )
        // The pane IS the player here: the bar has no slot at all at this width
        // (a strip under the pane would be the full-width layout decision 2
        // moved away from, and would take its ≈76 dp off the pane's height).
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(
            "the pane must have the window's whole height",
            window.bottom.value - window.top.value,
            player.bottom.value - player.top.value,
            1f
        )
    }

    /**
     * The same book, the same open player, ONE dp below the line: the player is
     * the full-screen surface it has always been — no pane, and it covers the
     * window it is drawn in. 600–839 dp is exactly where the owner kept it.
     */
    @Test
    @Config(qualifiers = "uk-rUA-w839dp-h1000dp-420dpi", sdk = [36])
    fun `at 839 dp the open player still fills the window`() {
        val viewModel = composeRootWithAPausedBook()

        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("full_player_screen")

        compose.onNodeWithTag("player_pane", useUnmergedTree = true).assertDoesNotExist()

        val window = windowContaining("full_player_screen")
        val player = compose.onNodeWithTag("full_player_screen", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertEquals(
            "the full-screen player must start at the window's left edge",
            0f,
            player.left.value,
            1f
        )
        assertEquals(
            "the full-screen player must fill the window",
            window.right.value - window.left.value,
            player.right.value - player.left.value,
            1f
        )
    }

    @Test
    @Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
    fun `Back closes the player before leaving the saved section`() {
        val viewModel = composeRootWithAPausedBook()
        awaitTag("library_sections_menu")
        compose.onNodeWithTag("library_sections_menu").performClick()
        awaitTag("library_section_saved")
        compose.onNodeWithTag("library_section_saved").performClick()
        awaitTag("library_saved_people_header")
        compose.onNodeWithTag("library_section_back", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("full_player_screen")
        compose.runOnIdle { backDispatcher.onBackPressed() }
        awaitGone("full_player_screen")
        compose.runOnIdle {
            assertFalse(viewModel.showFullPlayer.value)
            assertEquals(SelectedTab.LIBRARY, viewModel.selectedTab.value)
        }
        compose.onNodeWithTag("library_saved_people_header", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { backDispatcher.onBackPressed() }
        awaitGone("library_saved_people_header")
        awaitTag("library_search")
    }

    @Test
    @Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
    fun `hiding and restoring the Listen hero keeps one transport`() {
        val dao = AudiobookDatabase.getDatabase(ApplicationProvider.getApplicationContext<App>())
            .audiobookDao()
        runBlocking {
            dao.insertAudiobooks(listOf(book))
            dao.insertChapters(listOf(chapter))
            dao.upsertWork(WorkEntity(book.id, book.id, book.title, book.author))
            dao.upsertLibraryEntry(book.id, book.id, false, 1L, 0f)
            dao.savePlaybackProgress(PlaybackProgressEntity(book.id, book.id, currentPositionSeconds = 5L))
        }
        val viewModel = composeRootWithAPausedBook()
        compose.runOnIdle { viewModel.selectTab(SelectedTab.LISTEN) }
        awaitTag("listen_hero_panel")
        awaitGone("mini_player_bar")
        compose.runOnIdle { viewModel.listenShelves.hideBlock(BlockId.HERO) }
        awaitGone("listen_hero_panel")
        awaitTag("mini_player_bar")
        compose.onAllNodesWithTag("mini_player_bar", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithTag("mini_player_play_pause", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { viewModel.listenShelves.unhideBlock(BlockId.HERO) }
        awaitTag("listen_hero_panel")
        awaitGone("mini_player_bar")
    }

    /**
     * #2056 / #1975 — hiding the Listen hero, pressing system Back out of the
     * full player and switching roots must keep the loaded transport and the
     * playback position. The hidden hero must not come back on the Listen root.
     */
    @Test
    @Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
    fun `hidden Listen hero keeps position and transport through Back and tab switches`() {
        val dao = AudiobookDatabase.getDatabase(ApplicationProvider.getApplicationContext<App>())
            .audiobookDao()
        runBlocking {
            dao.insertAudiobooks(listOf(book))
            dao.insertChapters(listOf(chapter))
            dao.upsertWork(WorkEntity(book.id, book.id, book.title, book.author))
            dao.upsertLibraryEntry(book.id, book.id, false, 1L, 0f)
            dao.savePlaybackProgress(PlaybackProgressEntity(book.id, book.id, currentPositionSeconds = 5L))
        }
        val viewModel = composeRootWithAPausedBook(initialPositionSeconds = 12L)
        compose.runOnIdle { viewModel.selectTab(SelectedTab.LISTEN) }
        awaitTag("listen_hero_panel")
        awaitGone("mini_player_bar")

        compose.runOnIdle { viewModel.listenShelves.hideBlock(BlockId.HERO) }
        awaitGone("listen_hero_panel")
        awaitTag("mini_player_bar")
        compose.runOnIdle {
            assertEquals(12_000L, viewModel.playerState.value.currentPositionMs)
        }
        compose.onNodeWithTag("mini_player_play_pause", useUnmergedTree = true).assertIsDisplayed()

        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("full_player_screen")
        compose.runOnIdle { backDispatcher.onBackPressed() }
        awaitGone("full_player_screen")
        compose.runOnIdle {
            assertFalse(viewModel.showFullPlayer.value)
            assertEquals(SelectedTab.LISTEN, viewModel.selectedTab.value)
            assertEquals(book.id, viewModel.playerState.value.currentBook?.id)
            assertEquals(12_000L, viewModel.playerState.value.currentPositionMs)
        }
        compose.onNodeWithTag("listen_hero_panel", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini_player_play_pause", useUnmergedTree = true).assertIsDisplayed()

        for (tab in listOf(SelectedTab.EXPLORE, SelectedTab.LIBRARY)) {
            compose.runOnIdle { viewModel.selectTab(tab) }
            awaitTag(if (tab == SelectedTab.EXPLORE) "home_screen" else "library_screen")
            awaitTag("mini_player_bar")
            compose.onNodeWithTag("mini_player_play_pause", useUnmergedTree = true).assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(tab, viewModel.selectedTab.value)
                assertEquals(book.id, viewModel.playerState.value.currentBook?.id)
                assertEquals(12_000L, viewModel.playerState.value.currentPositionMs)
            }
        }

        compose.runOnIdle { viewModel.selectTab(SelectedTab.LISTEN) }
        awaitTag("listen_screen")
        awaitTag("mini_player_bar")
        compose.onNodeWithTag("listen_hero_panel", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("mini_player_play_pause", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(SelectedTab.LISTEN, viewModel.selectedTab.value)
            assertEquals(12_000L, viewModel.playerState.value.currentPositionMs)
        }
    }

    /**
     * The figure the owner's decision 3 names on its own: a PHONE IN LANDSCAPE,
     * 905 × 411 dp (OnePlus 8 Pro, measured in #962). It is past the 840 dp line
     * by WIDTH and well under any height line the app might be tempted to add —
     * and there is none: the pane answers by width alone, exactly as the
     * decision says («умови на висоту немає»).
     *
     * The pane is 0.6 × (905 − 80) ≈ 494 dp wide and only 411 dp tall, so this
     * is the tightest window the pane ever gets. Since #1708 the player picks
     * its two-column layout from its OWN width (not the window's), so this
     * pane deliberately gets the ONE-column layout: the two-column split left
     * its control column ~262 dp against the 288 dp transport row, and the
     * targets overlapped by 7–11 dp. That column is still too tall for 411 dp
     * minus the top bar, so it scrolls; the assertion is that every control is
     * LAID OUT (a non-zero box) and reachable inside the window, never clipped
     * off the bottom edge.
     */
    @Test
    @Config(qualifiers = "uk-rUA-w905dp-h411dp-560dpi", sdk = [36])
    fun `at 905x411 the player pane lays out every control inside the window`() {
        val viewModel = composeRootWithAPausedBook()

        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("player_pane")

        compose.onNodeWithTag("player_pane", useUnmergedTree = true).assertIsDisplayed()
        val window = windowContaining("player_pane")

        listOf(
            "player_play_pause_button",
            "speed_chip",
            "sleep_timer_chip",
            "add_bookmark_chip",
            "chapters_chip"
        ).forEach { tag ->
            // #1708 — this pane is too narrow for two columns and too short
            // for the one-screen portrait column, so the player scrolls: the
            // control is reachable, which is what "laid out inside the pane"
            // means here (and the scroll is the fix, not a workaround).
            val node = compose.onNodeWithTag(tag, useUnmergedTree = true)
            node.performScrollTo()
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue(
                "$tag was never laid out in the 905 × 411 pane: bounds=" +
                    "[${bounds.left},${bounds.top}][${bounds.right},${bounds.bottom}]",
                (bounds.right.value - bounds.left.value) > 0f &&
                    (bounds.bottom.value - bounds.top.value) > 0f
            )
            assertTrue(
                "$tag falls outside the landscape window: bounds=$bounds, window=$window",
                bounds.bottom.value <= window.bottom.value + 1f &&
                    bounds.right.value <= window.right.value + 1f
            )
        }
    }

    /**
     * #1708 — the criterion the 905 × 411 case above did not state: the five
     * transport targets must not COLLIDE in the real pane. The pane is
     * `0.6 × (905 − 80) − 1 dp hairline ≈ 494 dp`; the old window-wide
     * decision still ran the two columns here, left the control column at
     * ~262 dp and `Arrangement.SpaceBetween` drew the 52 dp targets over one
     * another. One column gives the row its 288 dp, so this asserts the
     * geometry rather than only that each target has a box.
     */
    @Test
    @Config(qualifiers = "uk-rUA-w905dp-h411dp-560dpi", sdk = [36])
    fun `the real 494 dp pane keeps the transport targets apart`() {
        val viewModel = composeRootWithAPausedBook()

        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("player_pane")

        // The player root IS the right-hand pane's content (PlayerPane puts it
        // in WideDetailPane's 0.6 detail slot), and `player_pane` tags the
        // whole content area — so measure the surface the controls live in.
        val pane = compose.onNodeWithTag("full_player_screen", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val order = listOf(
            "player_previous_button",
            "player_rewind_button",
            "player_play_pause_button",
            "player_forward_button",
            "player_next_button"
        )
        val targets = order.map { tag ->
            tag to compose.onNodeWithTag(tag, useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        }
        targets.forEach { (tag, bounds) ->
            assertTrue(
                "$tag was never laid out in the 494 dp pane: $bounds",
                bounds.right.value - bounds.left.value > 0f &&
                    bounds.bottom.value - bounds.top.value > 0f
            )
            assertTrue(
                "$tag is outside the pane: $bounds, pane=$pane",
                bounds.left.value >= pane.left.value - 1f &&
                    bounds.right.value <= pane.right.value + 1f
            )
        }
        targets.zipWithNext { (tag, left), (nextTag, right) ->
            assertTrue(
                "the transport targets overlap in the " +
                    "${pane.right.value - pane.left.value} dp pane: " +
                    "$tag ends at ${left.right}, $nextTag starts at ${right.left}",
                right.left.value >= left.right.value - 0.5f
            )
        }
    }

    // ------------------------------------------- the mini-player's slot

    /**
     * #1205 decision 2 — with room beside the content, the bar drops the
     * full-width strip under the rail and sits IN the leading column instead:
     * below the rail, left of the content. The bottom bar is gone there anyway
     * (the rail replaced it), which is what makes this slot the only one.
     */
    @Test
    fun `at 840 dp the mini-player sits in the leading column under the rail`() {
        composeRootWithAPausedBook()

        awaitTag("mini_player_bar")

        compose.onNodeWithTag("bottom_navigation_bar", useUnmergedTree = true)
            .assertDoesNotExist()

        val rail = compose.onNodeWithTag("navigation_rail", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val bar = compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val content = compose.onNodeWithTag("library_screen", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertTrue(
            "the bar must sit UNDER the rail (rail bottom=${rail.bottom}, " +
                "bar top=${bar.top})",
            bar.top.value >= rail.bottom.value - 1f
        )
        assertTrue(
            "the bar must sit in the leading column, left of the content " +
                "(bar right=${bar.right}, content left=${content.left})",
            bar.right.value <= content.left.value + 1f
        )
        assertTrue("the bar was not laid out: $bar", (bar.bottom.value - bar.top.value) > 0f)
    }

    /**
     * The phone contract, on the same real root: below the line the bar is the
     * full-width strip in the Scaffold's `bottomBar` it has always been, over
     * the bottom navigation bar — nothing about the phone route moved.
     */
    @Test
    @Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
    fun `on a phone the mini-player keeps the bottom strip`() {
        composeRootWithAPausedBook()

        awaitTag("mini_player_bar")

        compose.onNodeWithTag("bottom_navigation_bar", useUnmergedTree = true)
            .assertExists()

        val window = windowContaining("mini_player_bar")
        val bar = compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        val windowHeight = window.bottom.value - window.top.value
        assertTrue(
            "the phone bar must stay in the LOWER half of the window, not in a " +
                "leading column: bar top=${bar.top}, window bottom=${window.bottom}",
            bar.top.value > windowHeight / 2f
        )
    }

    // ----------------------------------------------- #1711 the lost inset

    /**
     * #1711 — on EXPANDED the rail replaces the bottom bar, and the Scaffold
     * must still hand the content the navigation-bar inset: the empty
     * `bottomBar` Column used to make bottomBarHeight 0, so the last list line
     * ended up under a 3-button navigation bar. The leading mini-player is
     * outside that padded box and must carry the same inset itself.
     */
    @Test
    fun `expanded content and the leading mini-player end above the navigation bar`() {
        composeRootWithAPausedBook(statusBarDp = 28, navigationBarDp = 48)

        awaitTag("mini_player_bar")

        val window = windowContaining("mini_player_bar")
        val navigationBarTop = window.bottom.value - 48f
        val content = compose.onNodeWithTag("library_screen", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val bar = compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertEquals(
            "the injected status-bar inset must reach the content — otherwise " +
                "this test proves nothing",
            28f,
            content.top.value,
            1f
        )
        assertEquals(
            "the last content line must end above the navigation bar " +
                "(content bottom=${content.bottom}, nav top=$navigationBarTop)",
            navigationBarTop,
            content.bottom.value,
            1f
        )
        assertTrue(
            "the leading mini-player must end above the navigation bar " +
                "(bar bottom=${bar.bottom}, nav top=$navigationBarTop)",
            bar.bottom.value <= navigationBarTop + 1f
        )
        assertTrue(
            "the mini-player must sit at the bottom of the column, not float " +
                "away from it: bar bottom=${bar.bottom}, nav top=$navigationBarTop",
            bar.bottom.value >= navigationBarTop - 12f
        )
    }

    /**
     * #1711 — the SAME window class, the other mini-player slot: at 600–839 dp
     * the rail is already there but is not widened, so the bar keeps the
     * Scaffold's `bottomBar`. With `AppBottomBar` gone that strip is the last
     * line and must carry the navigation-bar inset itself.
     */
    @Test
    @Config(qualifiers = "uk-rUA-w700dp-h1000dp-420dpi", sdk = [36])
    fun `in the 600-839 band the bottom mini-player ends above the navigation bar`() {
        composeRootWithAPausedBook(statusBarDp = 28, navigationBarDp = 48)

        awaitTag("mini_player_bar")

        val window = windowContaining("mini_player_bar")
        val navigationBarTop = window.bottom.value - 48f
        val bar = compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        compose.onNodeWithTag("bottom_navigation_bar", useUnmergedTree = true)
            .assertDoesNotExist()
        assertTrue(
            "the bottom-strip mini-player must end above the navigation bar " +
                "(bar bottom=${bar.bottom}, nav top=$navigationBarTop)",
            bar.bottom.value <= navigationBarTop + 1f
        )
        assertTrue(
            "the bottom-strip mini-player must not float away from the bar " +
                "(bar bottom=${bar.bottom}, nav top=$navigationBarTop)",
            bar.bottom.value >= navigationBarTop - 12f
        )
    }

    /**
     * #1712 — the IME inset reaches the window content: the host's single
     * `imePadding` lifts the whole content above the keyboard instead of
     * letting the focused field sit under it.
     */
    @Test
    fun `expanded content rises above the keyboard`() {
        composeRootWithAPausedBook(statusBarDp = 28, navigationBarDp = 48, imeDp = 300)

        awaitTag("library_screen")

        val window = windowContaining("library_screen")
        val keyboardTop = window.bottom.value - 300f
        val content = compose.onNodeWithTag("library_screen", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertTrue(
            "the content must end above the keyboard (content bottom=" +
                "${content.bottom}, keyboard top=$keyboardTop)",
            content.bottom.value <= keyboardTop + 1f
        )
    }

    /**
     * #1711 — the player pane lives INSIDE the host content, which already pays
     * the status-bar inset. Its own `PlayerTopBar` must therefore see that inset
     * as consumed: adding `statusBarsPadding` a second time pushed the header
     * one status bar lower than the pane it belongs to.
     */
    @Test
    fun `the expanded player pane header is not offset twice by the status bar`() {
        val viewModel = composeRootWithAPausedBook(statusBarDp = 28, navigationBarDp = 48)

        compose.runOnIdle { viewModel.setShowFullPlayer(true) }
        awaitTag("player_pane")
        awaitTag("player_top_bar")

        val pane = compose.onNodeWithTag("player_pane", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val topBar = compose.onNodeWithTag("player_top_bar", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertEquals(
            "the pane must start below the injected status bar",
            28f,
            pane.top.value,
            1f
        )
        assertEquals(
            "the player header must not add the status bar a second time " +
                "(pane top=${pane.top}, header top=${topBar.top})",
            pane.top.value,
            topBar.top.value,
            1f
        )
    }

    // ------------------------------------------------ #1857 the book page

    /**
     * Spec «Папір і голос» (2026-10-26) §4 — the book page has its own main
     * action, so the floating mini-player must not stand beside it as a second
     * transport. #1857: the bar was gated on the TAB («Слухати»), not on the
     * SCREEN, so a page opened over «Медіатека», «Огляд» or «Друзі» kept the bar
     * while the same page opened from «Слухати» hid it by accident.
     *
     * The matrix's origin tabs run on ONE real root: every cell asserts the UI
     * tree, not a flag, and returning to the root must bring the bar back under
     * the usual rules. «Слухати» keeps its older ban on both the root and the
     * page.
     */
    @Test
    @Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
    fun `on a phone the book page hides the mini-player from every root tab`() {
        seedPageBook()
        val viewModel = composeRootWithAPausedBook()
        awaitTag("mini_player_bar")

        for (tab in listOf(SelectedTab.LIBRARY, SelectedTab.EXPLORE, SelectedTab.FRIENDS)) {
            compose.runOnIdle { viewModel.selectTab(tab) }
            awaitTag(
                when (tab) {
                    SelectedTab.EXPLORE -> "home_screen"
                    SelectedTab.FRIENDS -> "friends_screen"
                    else -> "library_screen"
                }
            )
            openBookPage(viewModel)
            compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true)
                .assertDoesNotExist()
            closeBookPage(viewModel)
            awaitTag("mini_player_bar")
            compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertExists()
        }

        compose.runOnIdle { viewModel.selectTab(SelectedTab.LISTEN) }
        awaitTag("listen_screen")
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertDoesNotExist()
        openBookPage(viewModel)
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertDoesNotExist()
        closeBookPage(viewModel)
        awaitTag("listen_screen")
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertDoesNotExist()
    }

    /**
     * The wide window's second slot: past 840 dp the bar lives in the leading
     * column under the rail, and the book page must empty that column too —
     * otherwise the phase's «на широких вікнах гейт той самий» stays false.
     */
    @Test
    fun `at 840 dp the book page leaves the leading column without a mini-player`() {
        seedPageBook()
        val viewModel = composeRootWithAPausedBook()
        // The bar really is in that column before the page opens; without this
        // the absence below would pass on an empty column.
        awaitTag("mini_player_bar")
        compose.onNodeWithTag("navigation_rail", useUnmergedTree = true).assertExists()

        openBookPage(viewModel)
        compose.onNodeWithTag("library_screen", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertDoesNotExist()

        closeBookPage(viewModel)
        awaitTag("mini_player_bar")
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertExists()
    }

    /**
     * The dismissal rule survives the new gate: a bar the listener swiped away
     * is not resurrected by a book-page visit and return.
     */
    @Test
    @Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
    fun `a dismissed mini-player stays dismissed through a book-page visit`() {
        seedPageBook()
        val viewModel = composeRootWithAPausedBook()
        awaitTag("mini_player_bar")

        compose.runOnIdle { viewModel.dismissMiniPlayer() }
        awaitGone("mini_player_bar")

        openBookPage(viewModel)
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertDoesNotExist()
        closeBookPage(viewModel)
        awaitTag("library_screen")
        compose.onNodeWithTag("mini_player_bar", useUnmergedTree = true).assertDoesNotExist()
    }
}
