package com.slukhayka.audiobooks.audio

import android.app.Application
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.withTransaction
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.slukhayka.audiobooks.MainActivity
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.entries.LibraryEntryOrigin
import fi.iki.elonen.NanoHTTPD
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertTrue
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.player.AudioPlayerManager
import com.slukhayka.audiobooks.player.PlaybackStarted
import com.slukhayka.audiobooks.ui.MainViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * End-to-end audio playback smoke test for an Android emulator.
 *
 * Ticket: https://github.com/Samuel-Ku/4read-audiobooks-player/issues/7
 *
 * What this exercises:
 *  1. The Library tab renders an `OfflineBookItem` whose audio chapter we
 *     deterministically seed in this test's `@Before`.
 *  2. Tapping that book navigates to `BookDetailScreen`.
 *  3. Tapping a chapter row triggers `playAudiobook(...)` and shows the
 *     full-screen `PlayerScreen` overlay.
 *  4. `AudioPlayerManager.playerState.isPlaying` flips to `true` within a
 *     bounded wait once the chapter has been prepared.
 *
 * Why this is an instrumented Espresso test, not a Robolectric test:
 *  - `AudioPlayerManager` builds a real ExoPlayer (`Player` interface) and
 *    drives it via Media3's `Player.Listener`. Media3 audio decoding is
 *    implemented by platform code on the device; a JVM unit test cannot
 *    actually emit samples or read the playback state through the same
 *    pathways.
 *  - The fixture MP3 ships at `androidTest/assets/fixture_short.mp3` so the
 *    test never depends on the network or on 4read.org reachability.
 *
 * Why the deterministic seed in `@Before` matters:
 *  - `MainViewModel`'s composition root performs an explicit catalogue sync on
 *    `init` that syncs the catalogue from 4read.org and writes
 *    hardcoded rows pointing at archive.org MP3s. Reusing those rows would
 *    (a) couple the test to network reachability, (b) fail the
 *    `assert playerState.isPlaying == true` assertion once the
 *    archive.org fetch stalls. The fixture row shipped here sidesteps both.
 *  - We copy the asset MP3 into the test app's `filesDir` and point the
 *    seeded Source TRACK's `localFilePath` at that file (ADR-0007: the
 *    physical playback data lives on the tracks). `AudioPlayerManager` then
 *    picks the local-file branch in `prepareChapter` and never makes a
 *    network call.
 *
 * Test tags this test depends on:
 *  - `tab_library`              — Library NavigationBarItem (MainActivity)
 *  - `library_book_item_<id>`   — added by ticket #7 in LibraryScreen
 *                                 `OfflineBookItem` (file:line noted in PR)
 *  - `book_detail_chapter_<id>` — added by ticket #7 in BookDetailScreen
 *                                 `ChapterRowItem`
 *  - `full_player_screen`       — PlayerScreen scaffold column
 *  - `player_play_pause_button` — PlayerScreen play/pause IconButton
 *
 * Local execution: requires an Android emulator (no emulator is installed on
 * this workstation). CI invocation is documented in
 * `docs/wayfinder/ADR-002-emulator-audio-scenario.md`.
 */
@RunWith(AndroidJUnit4::class)
class AudioPlaybackEspressoTest {

    // Declared BEFORE the compose rule so the grant happens before
    // MainActivity launches. A fresh install shows the Android 13+
    // POST_NOTIFICATIONS dialog on first launch, and the system window races
    // the Compose root registration — observed on-device as an intermittent
    // "No compose hierarchies found" failure on a cold start.
    @get:Rule
    val notificationPermission: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    // JUnit creates one instance per method; the runner's database and App
    // survive all four methods. SmartRetryMemo.shared also retains verdicts
    // by bookId across Activities. Each instance owns a separate fixture graph.
    private val fixtureId = UUID.randomUUID().toString()
    private val fixtureBookId = "espresso-fixture-book-$fixtureId"
    private val fixtureChapterId = "espresso-fixture-chapter-$fixtureId"
    private val siblingId = "espresso-fixture-sibling-$fixtureId"
    private val siblingChapterId = "espresso-sibling-chapter-$fixtureId"
    private val siblingTrackId = "espresso-sibling-track-$fixtureId"
    private val fixtureWorkKey = "emulator fixture audiobook $fixtureId|4read test harness"
    private val fixtureAudio: File
        get() = File(app.filesDir, "fixture_short-$fixtureId.mp3")
    private val fixtureBookTitle: String = "Emulator Fixture Audiobook $fixtureId"
    private var failingAudio: NanoHTTPD? = null
    private val failedAudioRequests = AtomicInteger()

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    /** Remove only this method's graph from the invocation-scoped scratch DB. */
    @After
    fun removeFixtureAudio() {
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val manager = (app as App).playerManager
                manager.stopAndClear()
                // stopAndClear stops the engine but retains its Media3 queue.
                manager.player.clearMediaItems()
                assertEmptyPlayer("after")
            }
            runBlocking {
                val database = AudiobookDatabase.getDatabase(app)
                val dao = database.audiobookDao()
                database.withTransaction {
                    for (bookId in listOf(fixtureBookId, siblingId)) {
                        dao.deletePlaybackProgressForBook(bookId)
                        dao.deleteBookmarksForBook(bookId)
                        dao.deletePlaybackEventsForBook(bookId)
                        dao.deleteTracksForBook(bookId)
                        dao.deleteSourcesForBook(bookId)
                        dao.deleteChaptersForBook(bookId)
                        dao.deleteEditionsForWork(bookId)
                        dao.deleteLibraryEntry(bookId)
                        dao.deleteAudiobook(bookId)
                    }
                    for (bookId in listOf(fixtureBookId, siblingId)) {
                        check(dao.getAudiobookById(bookId) == null)
                        check(dao.getPlaybackProgressSync(bookId) == null)
                    }
                    dao.deleteWorkSearchRows(fixtureWorkKey)
                    dao.deleteWork(fixtureWorkKey)
                }
            }
        } finally {
            failingAudio?.stop()
            fixtureAudio.delete()
        }
    }

    private fun assertEmptyPlayer(phase: String) {
        val manager = (app as App).playerManager
        val player = manager.player
        check(manager.playerState.value.currentBook == null) { "Previous book restored at $phase" }
        check(player.mediaItemCount == 0 && player.currentMediaItem == null) { "Queue retained at $phase" }
        android.util.Log.i("AudioFixture", "$phase $fixtureId book=null queue=0")
    }

    @Before
    fun seedDeterministicLibrary() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertEmptyPlayer("before")
            val manager = (app as App).playerManager
            manager.stopAndClear()
            manager.player.clearMediaItems()
        }
        val target = fixtureAudio
        // Always re-copy the fixture from the test APK's assets: the asset is
        // the source of truth, and a stale on-device copy (e.g. from a build
        // whose fixture was corrupted) must not survive an upgrade. The asset
        // lives in the *test* APK, not the app APK, so it must be read through
        // the instrumentation context's AssetManager
        // (`ApplicationProvider.getApplicationContext()` returns the target
        // app, whose assets do NOT include test-only files).
        InstrumentationRegistry.getInstrumentation()
            .context
            .assets
            .open("fixture_short.mp3")
            .use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }

        runBlocking {
            val dao = AudiobookDatabase.getDatabase(app).audiobookDao()
            val book = AudiobookEntity(
                id = fixtureBookId,
                title = fixtureBookTitle,
                author = "4read Test Harness",
                narrator = "Emulator Test Narrator",
                description = "Deterministic fixture row seeded by " +
                    "AudioPlaybackEspressoTest; not user content.",
                coverDrawableRes = 0,
                coverImageUrl = null,
                genre = "Test",
                sourceUrl = "https://sound-books.net/fixtures/$fixtureBookId.html",
                isDownloaded = true,
                totalDurationSeconds = 1L,
                totalChapters = 1,
                rating = 5.0f
            ).also {
                // ADR-0009: downloadProgress/isFavorite are projections read
                // from library_entries, not constructor columns.
                it.downloadProgress = 1.0f
                it.isFavorite = true
            }
            // ADR-0007: one domain Edition owns the logical chapter list; the
            // 4read Source gets its physical tracks (1:1 by index). The local
            // copy and download flag live on the TRACK row, never the chapter.
            val editionId = com.slukhayka.audiobooks.data.EditionId.forBook("", fixtureBookId)
            val chapter = ChapterEntity(
                id = fixtureChapterId,
                bookId = fixtureBookId,
                editionId = editionId,
                chapterIndex = 0,
                title = "Глава 01: Silent Fixture",
                durationSeconds = 1L
            )
            val source = com.slukhayka.audiobooks.data.db.SourceEntity(
                id = "soundbooks-$editionId",
                bookId = fixtureBookId,
                editionId = editionId,
                // #764-follow-up: a NON-scam source id — a 4read row would be
                // purged at startup and the edition (with its chapters) with it.
                type = "soundbooks",
                url = "https://sound-books.net/fixtures/$fixtureBookId.html",
                streamOnly = false
            )
            val track = com.slukhayka.audiobooks.data.db.SourceTrackEntity(
                id = "soundbooks-$editionId-tr-1",
                sourceId = source.id,
                trackIndex = 0,
                // Keeping `url` to a fixed, deterministic value so that a
                // future regression where `localFilePath` is dropped falls
                // back to this placeholder instead of leaking the production
                // archive.org URL into the test.
                url = "asset:///fixture_short.mp3",
                localFilePath = target.absolutePath,
                isDownloaded = true
            )
            dao.insertAudiobooks(listOf(book))
            // ADR-0063 — the library shows PERSONAL links only. The fixture is
            // the listener's own saved book, so it carries the explicit link;
            // a technical anchor would be invisible here.
            dao.upsertLibraryEntry(
                id = fixtureBookId,
                workId = fixtureBookId,
                isFavorite = true,
                createdAt = 1L,
                downloadProgress = 1f
            )
            dao.insertEdition(
                com.slukhayka.audiobooks.data.db.EditionEntity(
                    id = editionId,
                    workId = fixtureBookId,
                    narrator = book.narrator,
                    totalChapters = 1,
                    totalDurationSeconds = 1L
                )
            )
            dao.insertChapters(listOf(chapter))
            dao.insertSources(listOf(source))
            dao.insertTracks(listOf(track))
        }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun taps_library_to_player_and_asserts_isPlaying_within_fifteen_seconds() {
        openFixtureChapterFromLibrary()

        // #765 — separate (a) the tap never reaches onPlayClick from (b)
        // playback started but currentBook was not set: after the tap the
        // ViewModel MUST have chosen the book AND raised the player flag.
        val vm = ViewModelProvider(composeTestRule.activity).get(MainViewModel::class.java)
        // Preparation is asynchronous, so WAIT (bounded) rather than assert on
        // the instant after the tap.
        composeTestRule.waitUntil(NAV_TIMEOUT_MS) {
            vm.playerState.value.currentBook?.id == fixtureBookId
        }

        // 4. Sanity: the Player scaffold is on screen.
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("full_player_screen"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule
            .onNodeWithTag("full_player_screen")
            .assertIsDisplayed()
        composeTestRule
            .onNodeWithTag("player_play_pause_button")
            .assertIsDisplayed()

        composeTestRule.waitUntil(timeoutMillis = PLAY_TIMEOUT_MS) {
            currentIsPlaying()
        }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun dead_chapter_tries_same_language_and_voice_sibling() {
        seedSiblingFallback("uk")
        val manager = (app as com.slukhayka.audiobooks.App).playerManager
        val observedPlaybackStarts = java.util.concurrent.ConcurrentLinkedQueue<PlaybackStarted>()
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val collectorJob = collectorScope.launch {
            manager.playbackStarted.collect { observedPlaybackStarts.add(it) }
        }
        try {
            openFixtureChapterFromLibrary()
            val vm = ViewModelProvider(composeTestRule.activity).get(MainViewModel::class.java)
            composeTestRule.waitUntil(PLAY_TIMEOUT_MS) {
                val state = vm.playerState.value
                state.isPlaying || state.lastErrorMsg.isNotBlank()
            }
            assertTrue("The real player requested the failing primary audio", failedAudioRequests.get() > 0)
            // Engine-level proof: wait for the engine's factual playbackStarted
            // for the sibling's media before trusting the optimistic isPlaying flag.
            composeTestRule.waitUntil(PLAY_TIMEOUT_MS) {
                observedPlaybackStarts.any { it.mediaUrl.contains("fixture_short") }
            }
            assertTrue("Engine must have reported playbackStarted for the sibling track",
                observedPlaybackStarts.any { it.mediaUrl.contains("fixture_short") })
            assertTrue("A failed stream should continue with the same-language, same-voice sibling", currentIsPlaying())
            // Position growth across two ticks proves real playback, not a stalled flag.
            val firstPosition = vm.playerState.value.currentPositionMs
            Thread.sleep(1200L)
            val secondPosition = vm.playerState.value.currentPositionMs
            assertTrue("Playback position must grow between two ticks ($firstPosition -> $secondPosition)",
                secondPosition > firstPosition)
            composeTestRule.onNodeWithTag("full_player_screen").assertIsDisplayed()
        } finally {
            collectorJob.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun dead_chapter_does_not_switch_to_another_language() {
        assertSiblingLanguageIsRefused("en")
    }

    @Test
    fun dead_chapter_does_not_switch_to_an_unknown_language() {
        assertSiblingLanguageIsRefused("")
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun dead_chapter_fails_when_both_addresses_return_an_error() {
        seedSiblingFallback("uk", siblingAudioFails = true)
        openFixtureChapterFromLibrary()
        val vm = ViewModelProvider(composeTestRule.activity).get(MainViewModel::class.java)
        composeTestRule.waitUntil(PLAY_TIMEOUT_MS) {
            val state = vm.playerState.value
            state.isPlaying || state.lastErrorMsg.isNotBlank()
        }
        assertTrue("The real player requested the failing primary audio", failedAudioRequests.get() > 0)
        assertTrue("Playback must not start when both addresses fail", !currentIsPlaying())
        composeTestRule.waitUntilExactlyOneExists(hasTestTag("player_recovery_failed"), timeoutMillis = NAV_TIMEOUT_MS)
        composeTestRule.onNodeWithTag("player_recovery_failed").assertIsDisplayed()
        assertTrue("Recovery must keep playback stopped", !currentIsPlaying())
        composeTestRule.onNodeWithTag("full_player_screen").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    private fun assertSiblingLanguageIsRefused(language: String) {
        seedSiblingFallback(language)
        openFixtureChapterFromLibrary()
        val vm = ViewModelProvider(composeTestRule.activity).get(MainViewModel::class.java)
        composeTestRule.waitUntil(PLAY_TIMEOUT_MS) {
            val state = vm.playerState.value
            state.isPlaying || state.lastErrorMsg.isNotBlank()
        }
        assertTrue("The real player requested the failing primary audio", failedAudioRequests.get() > 0)
        assertTrue("A UK rendition must not continue in a different or unknown language", !currentIsPlaying())
        composeTestRule.waitUntilExactlyOneExists(hasTestTag("player_recovery_failed"), timeoutMillis = NAV_TIMEOUT_MS)
        composeTestRule.onNodeWithTag("player_recovery_failed").assertIsDisplayed()
        assertTrue("Recovery must preserve the selected rendition", !currentIsPlaying())
        composeTestRule.onNodeWithTag("full_player_screen").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    private fun openFixtureChapterFromLibrary() {
        // 1. Switch to the Library tab (default landing tab is Explore).
        // A fresh cold start on a physical device can outpace Compose's first
        // frame registration ("No compose hierarchies found"), so wait for
        // each node explicitly instead of assuming it exists after idle.
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("tab_library"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule.onNodeWithTag("tab_library").performClick()
        composeTestRule.waitForIdle()

        // #765 — isolate RESOLUTION from the UI: if this list is empty the
        // player can never render (PlayerScreen early-returns on a null
        // currentBook), and the timeout below is a resolution bug, not a UI one.
        val resolved = runBlocking {
            (app as com.slukhayka.audiobooks.App).sourceCatalog.getPlayableChapters(fixtureBookId)
        }
        org.junit.Assert.assertTrue(
            "resolution returned ${resolved.size} playable chapters for the seeded book",
            resolved.isNotEmpty()
        )

        // 2. Tap the seeded fixture book; navigates into BookDetailScreen.
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("library_book_item_$fixtureBookId"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule
            .onNodeWithTag("library_book_item_$fixtureBookId")
            .performClick()
        composeTestRule.waitForIdle()

        // 3. Tap the chapter row; this fires `playAudiobook(...)` AND
        //    `setShowFullPlayer(true)` in `BookDetailScreen.kt`, which opens
        //    the PlayerScreen overlay (animated).
        // #765 follow-up — the chapter row is a LazyColumn item, and an item
        // below the fold is NEVER composed: waiting for its tag to "exist"
        // times out no matter how long you wait (the book page grew with the
        // v1.5 redesign and pushed the list further down). Scroll the page
        // until the row is composed, exactly as the accessibility journey
        // does; only then is it real and clickable.
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("book_detail_screen"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule.onNodeWithTag("book_detail_screen")
            .performScrollToNode(hasTestTag("book_detail_chapter_$fixtureChapterId"))
        composeTestRule
            .onNodeWithTag("book_detail_chapter_$fixtureChapterId")
            .performScrollTo()
            .assertIsDisplayed()
            // The chapter can move when other renditions finish loading.
            // Invoke the displayed row's own action once, without a stale touch coordinate.
            .performSemanticsAction(SemanticsActions.OnClick) { click ->
                check(click()) { "Chapter rejected the click" }
            }
        composeTestRule.waitForIdle()

    }

    private fun seedSiblingFallback(language: String, siblingAudioFails: Boolean = false) {
        failedAudioRequests.set(0)
        val server = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response {
                if (session.uri != "/expired.mp3") {
                    return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "No fixture page")
                }
                failedAudioRequests.incrementAndGet()
                return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "Expired audio")
            }
        }
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        failingAudio = server
        val primaryPage = "http://127.0.0.1:" + server.listeningPort + "/book"
        val primaryAudio = "http://127.0.0.1:" + server.listeningPort + "/expired.mp3"
        val primaryEdition = EditionId.forBook("", fixtureBookId)
        val siblingEdition = EditionId.forBook("", siblingId)
        val workKey = fixtureWorkKey
        runBlocking {
            val dao = AudiobookDatabase.getDatabase(app).audiobookDao()
            val original = requireNotNull(dao.getAudiobookById(fixtureBookId)).toAudiobookEntity()
            dao.insertAudiobooks(listOf(
                original.copy(sourceUrl = primaryPage, isDownloaded = false),
                original.copy(id = siblingId, sourceUrl = "https://librivox.org/fixture-audio/", isDownloaded = true),
            ))
            dao.upsertWork(WorkEntity(workKey, workKey, original.title, original.author))
            dao.upsertLibraryEntry(fixtureBookId, workKey, true, 1L, 0f)
            dao.upsertLibraryEntry(siblingId, workKey, false, 1L, 1f,
                origin = LibraryEntryOrigin.TECHNICAL_OPEN.name)
            dao.insertEdition(EditionEntity(primaryEdition, fixtureBookId, "uk", original.narrator, 1, 1L))
            dao.insertEdition(EditionEntity(siblingEdition, siblingId, language, original.narrator, 1, 1L))
            dao.insertChapters(listOf(
                ChapterEntity(fixtureChapterId, fixtureBookId, 0, "Глава 01: Silent Fixture", 1L, primaryEdition),
                ChapterEntity(siblingChapterId, siblingId, 0, "Глава 01: Silent Fixture", 1L, siblingEdition),
            ))
            val primarySource = "soundbooks-" + primaryEdition
            val siblingSource = "librivox-" + siblingEdition
            dao.insertSources(listOf(
                SourceEntity(primarySource, fixtureBookId, primaryEdition, "soundbooks", primaryPage),
                SourceEntity(siblingSource, siblingId, siblingEdition, "librivox", "https://librivox.org/fixture-audio/"),
            ))
            dao.insertTracks(listOf(
                SourceTrackEntity("soundbooks-" + primaryEdition + "-tr-1", primarySource, 0, primaryAudio),
                SourceTrackEntity(siblingTrackId, siblingSource, 0,
                    if (siblingAudioFails) primaryAudio else "asset:///fixture_short.mp3",
                    localFilePath = if (siblingAudioFails) null else fixtureAudio.absolutePath,
                    isDownloaded = !siblingAudioFails),
            ))
            val selected = (app as App).sourceCatalog.getPlayableChapters(fixtureBookId)
            assertTrue("The selected UK rendition starts on the remote primary, not the sibling", selected.single().sourceId == "soundbooks" && selected.single().track?.localFilePath == null)
        }
    }

    /**
     * Reads [MainViewModel.playerState.value.isPlaying] from the activity's
     * ViewModelStore. `StateFlow.value` is non-blocking and thread-safe; we
     * only need to surface it onto the test thread for the [waitUntil] guard.
     */
    private fun currentIsPlaying(): Boolean {
        val activity = composeTestRule.activity
        val viewModel = ViewModelProvider(activity)
            .get(MainViewModel::class.java)
        return viewModel.playerState.value.isPlaying
    }

    companion object {
        /**
         * Budget for `playerState.isPlaying == true` after the chapter tap.
         *
         * #1066 — was 3_000L, and that was the flake: this leg starts ExoPlayer
         * AND resolves the source on a loaded emulator, which can exceed three
         * seconds — so the assertion failed for a reason that had nothing to do
         * with the product. The wait is a BUDGET, not a requirement: nothing in
         * the specs or #765 promises playback within three seconds, and the
         * assertion itself (isPlaying must become true) is unchanged. Matching
         * the navigation budget keeps the check strict while removing the
         * timing assumption that made the leg red at random.
         */
        private const val PLAY_TIMEOUT_MS: Long = 15_000L

        /** Budget for navigation nodes to appear after launch/navigation. */
        private const val NAV_TIMEOUT_MS: Long = 15_000L
    }
}
