package com.slukhayka.audiobooks.accessibility

import android.app.Application
import android.util.Log
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityViewCheckException
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import org.hamcrest.BaseMatcher
import org.hamcrest.Description
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.MainActivity
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.SelectedTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.ExternalResource
import com.slukhayka.audiobooks.AppLocale
import com.slukhayka.audiobooks.AppLocalePrefs
import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Release-gate tracer through one real, fully local listener journey. The
 * test generates its deterministic WAV locally, so accessibility checks never
 * depend on a catalogue server or an audio CDN.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class MainActivityAccessibilityTest {

    // This journey asserts Ukrainian labels. A fresh install now follows
    // the device language, so select the test locale before Activity launch.
    @get:Rule(order = 0)
    val locale = object : ExternalResource() {
        private var previous = AppLocale.SYSTEM
        override fun before() {
            val prefs = AppLocalePrefs(app)
            previous = prefs.locale
            prefs.locale = AppLocale.UKRAINIAN
        }
        override fun after() { AppLocalePrefs(app).locale = previous }
    }

    @get:Rule(order = 1)
    val notificationPermission: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 2)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    private val fixtureBookId = "accessibility-fixture-book"
    private val fixtureChapterId = "accessibility-fixture-chapter-1"
    private val fixtureTitle = "Лісова пісня"
    private val fixtureAuthor = "Леся Українка"
    private val fixtureNarrator = "Тестова оповідачка"

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    /**
     * The database is the runner's own scratch file
     * ([com.slukhayka.audiobooks.IsolatedDatabaseTestRunner]), so nothing of
     * the listener's is ever at risk here — only the generated audio needs
     * removing so a device run leaves no artefacts behind.
     */
    @After
    fun removeGeneratedFixtureAudio() {
        File(app.filesDir, FIXTURE_AUDIO_NAME).delete()
    }

    @Before
    fun seedDeterministicLocalJourney() {
        val localAudio = File(app.filesDir, FIXTURE_AUDIO_NAME)
        writeSilentWav(localAudio, durationSeconds = FIXTURE_DURATION_SECONDS.toInt())

        runBlocking(Dispatchers.IO) {
            val database = AudiobookDatabase.getDatabase(app)
            database.clearAllTables()
            val dao = database.audiobookDao()
            val mergeKey = MergeKey.keyFor(fixtureTitle, fixtureAuthor)
            val editionId = EditionId.forBook(
                mergeKey = mergeKey,
                bookId = fixtureBookId,
                narrator = fixtureNarrator
            )
            val source = SourceEntity(
                id = "local-$editionId",
                bookId = fixtureBookId,
                editionId = editionId,
                type = "local",
                url = "",
                streamOnly = false,
                addedAt = 1L
            )

            dao.insertAudiobooks(
                listOf(
                    AudiobookEntity(
                        id = fixtureBookId,
                        title = fixtureTitle,
                        author = fixtureAuthor,
                        narrator = fixtureNarrator,
                        description = "Локальна книга для перевірки доступності.",
                        coverDrawableRes = 0,
                        coverImageUrl = null,
                        genre = "Класика",
                        sourceUrl = "",
                        isDownloaded = true,
                        totalDurationSeconds = FIXTURE_DURATION_SECONDS,
                        totalChapters = 1,
                        rating = 5f
                    )
                )
            )
            dao.upsertWork(
                WorkEntity(
                    id = mergeKey,
                    mergeKey = mergeKey,
                    title = fixtureTitle,
                    author = fixtureAuthor,
                    addedAt = 1L
                )
            )
            dao.upsertLibraryEntry(
                id = fixtureBookId,
                workId = mergeKey,
                isFavorite = true,
                createdAt = 1L,
                downloadProgress = 1f
            )
            dao.insertEdition(
                EditionEntity(
                    id = editionId,
                    workId = fixtureBookId,
                    narrator = fixtureNarrator,
                    totalChapters = 1,
                    totalDurationSeconds = FIXTURE_DURATION_SECONDS
                )
            )
            dao.insertChapters(
                listOf(
                    ChapterEntity(
                        id = fixtureChapterId,
                        bookId = fixtureBookId,
                        editionId = editionId,
                        chapterIndex = 0,
                        title = "Дія перша",
                        durationSeconds = FIXTURE_DURATION_SECONDS
                    )
                )
            )
            dao.insertSources(listOf(source))
            dao.insertTracks(
                listOf(
                    SourceTrackEntity(
                        id = "${source.id}-tr-1",
                        sourceId = source.id,
                        trackIndex = 0,
                        url = localAudio.absolutePath,
                        localFilePath = localAudio.absolutePath,
                        isDownloaded = true
                    )
                )
            )
            dao.savePlaybackProgress(
                PlaybackProgressEntity(
                    editionId = editionId,
                    bookId = fixtureBookId,
                    currentChapterIndex = 0,
                    currentPositionSeconds = 0L,
                    lastListenedAt = 1L
                )
            )
        }
        composeTestRule.activity.runOnUiThread {
            ViewModelProvider(composeTestRule.activity)[MainViewModel::class.java].apply {
                playerManager.stopAndClear()
                setShowFullPlayer(false)
                selectBook(null)
                selectTab(SelectedTab.LISTEN)
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun seededLibraryBookChapterPlayerRoundTripPassesAccessibilityGate() {
        assertEquals(
            "uk",
            composeTestRule.activity.resources.configuration.locales[0].language
        )
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("listen_screen"),
            timeoutMillis = NAV_TIMEOUT_MS
        )

        // #766 — a CLEAN install shows the first-run language sheet, which
        // covers «Слухати» with a framework scrim (clickable «Dismiss», no
        // label). Auditing through a dialog is meaningless: answer it the way
        // a listener does, then audit the real screen.
        // The sheet may not have composed yet when we look — previously that
        // made this block a silent no-op and the sheet then covered the first
        // check (flaky: passed via workflow_dispatch, failed on the PR run,
        // same code). Wait for the sheet to APPEAR first.
        runCatching {
            composeTestRule.waitUntil(NAV_TIMEOUT_MS) {
                runCatching {
                    composeTestRule.onAllNodesWithText("Готово").fetchSemanticsNodes().isNotEmpty()
                }.getOrDefault(false)
            }
        }
        runCatching {
            val done = composeTestRule.onAllNodesWithText("Готово").fetchSemanticsNodes()
            if (done.isNotEmpty()) {
                composeTestRule.onAllNodesWithText("Готово")[0].performClick()
                // CI proved the sheet (its unlabeled «Dismiss» scrim) can still
                // be on screen at the first check — wait until it is GONE.
                composeTestRule.waitUntil(NAV_TIMEOUT_MS) {
                    runCatching {
                        composeTestRule.onAllNodesWithTag("first_language_choice")
                            .fetchSemanticsNodes().isEmpty()
                    }.getOrDefault(false)
                }
            }
        }
        composeTestRule.waitForIdle()

        // listen_screen exists even while the database is loading. Wait for
        // the seeded book before locating the last action in the lazy list.
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("listen_hero_panel"), timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule.onNodeWithTag("listen_screen")
            .performScrollToNode(hasTestTag("listen_manage_shelves"))
        val manage = composeTestRule.onNodeWithTag("listen_manage_shelves")
        manage.performScrollTo()
        composeTestRule.waitForIdle()
        manage.assertIsDisplayed().assert(SemanticsMatcher("fully visible shelf action") {
            it.boundsInRoot.height >= it.size.height - 1f
        })
        awaitAccessibleWindow()

        // The accessibility framework walks EVERY window, including the
        // system navigation/status bars, and then reports THEIR touch targets
        // as the app's. On a gesture-navigation phone that surfaced as
        // «View with bounds [0,3084][1440,3168]: height is 24dp» — a region
        // BELOW the app window (mAppBounds ends at 3084), owned by the system,
        // not by us (the app's own bottom navigation is 92 dp and was never
        // the target). The same run is green on the CI emulator, where that
        // window is absent.
        //
        // Dialogs and ModalBottomSheets have their own decor. Keep those
        // roots and results of unknown ownership in the audit.
        val systemUi = object : BaseMatcher<Any>() {
            override fun matches(item: Any?): Boolean {
                val view = (item as? AccessibilityViewCheckResult)?.view
                return view?.rootView?.context?.packageName == "com.android.systemui"
            }

            override fun describeTo(description: Description) {
                description.appendText("a window owned by Android System UI")
            }
        }
        composeTestRule.enableAccessibilityChecks(
            AccessibilityValidator().setSuppressingResultMatcher(systemUi)
        )
        auditWindow()

        // #1066 — the same blind-tap trap as the speed chip: the bottom bar
        // is composed asynchronously, so clicking it before it exists switches
        // no tab, and the timeout then blames the BOOK for never appearing.
        // Wait for the tab, then tap it.
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("tab_library"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule.onNodeWithTag("tab_library").performClick()
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("library_book_item_$fixtureBookId"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        // Recompose the full, populated library in both directions. An
        // isolated switch cannot catch focus-owner slot changes in the route.
        repeat(2) {
            composeTestRule.onNodeWithTag("library_toggle_layout").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("library_book_item_$fixtureBookId").assertIsDisplayed()
        }
        auditWindow()
        composeTestRule.onNodeWithTag("library_book_item_$fixtureBookId")
            .assertIsDisplayed()
            .performClick()

        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("book_detail_screen"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule.onNodeWithTag("book_detail_screen")
            .performScrollToNode(hasTestTag("book_detail_chapter_$fixtureChapterId"))
        val chapter = composeTestRule.onNodeWithTag("book_detail_chapter_$fixtureChapterId")
        chapter.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        // #1066 — settle the frame BEFORE the accessibility pass.
        //
        // The failure this guards against is
        // `IllegalArgumentException: performMeasureAndLayout called during
        // measure layout`: a re-entrant measurement, which happens when a
        // layout is requested while Compose is already measuring.
        // `tryPerformAccessibilityChecks` walks and can request layout, and the
        // scroll above may still have a frame in flight — so the pass had a
        // chance to land mid-measure. An idle barrier between the two removes
        // that window without weakening a single assertion: the check, the
        // click and everything after it are unchanged.
        composeTestRule.waitForIdle()
        auditWindow()
        composeTestRule.waitForIdle()
        // A late rendition update can move the chapter after the audit. Wait
        // for its visible bounds to settle, then inject one real touch.
        chapter.performScrollTo()
        var previous = chapter.fetchSemanticsNode().boundsInRoot
        var stableFrames = 0
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            val current = chapter.fetchSemanticsNode().boundsInRoot
            stableFrames = if (!current.isEmpty && current == previous) stableFrames + 1 else 0
            previous = current
            stableFrames >= 3
        }
        chapter.assertIsDisplayed().performTouchInput { click(center) }

        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("full_player_screen"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag("player_context")
                .fetchSemanticsNodes()
                .singleOrNull()
                ?.config
                ?.getOrNull(SemanticsProperties.Focused) == true
        }
        composeTestRule.onNodeWithTag("player_context").assertIsFocused()
        composeTestRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Програвач"),
            useUnmergedTree = true
        ).assertCountEquals(1)
        composeTestRule.onNodeWithTag("app_background", useUnmergedTree = true)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.HideFromAccessibility,
                    Unit
                )
            )

        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            currentViewModel().playerState.value.run {
                isPlaying && durationMs >= FIXTURE_DURATION_SECONDS * 1_000L
            }
        }
        val playPause = composeTestRule.onNodeWithTag("player_play_pause_button")
        playPause
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Відтворюється"
                )
            )
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        composeTestRule.waitUntil(timeoutMillis = PLAYBACK_TIMEOUT_MS) {
            !currentViewModel().playerState.value.isPlaying
        }
        playPause.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "Призупинено"
            )
        )

        val progress = composeTestRule.onNodeWithTag("player_progress_slider")
        progress
            .assertContentDescriptionEquals("Позиція в поточному розділі")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                setProgress(0.5f)
            }
        composeTestRule.waitUntil(timeoutMillis = PLAYBACK_TIMEOUT_MS) {
            currentViewModel().playerState.value.currentPositionMs in 14_500L..15_500L
        }
        progress.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "00:15 із 00:30"
            )
        )
        auditWindow()

        // #1066 — wait for the trigger to EXIST before tapping it, the way
        // every other interaction in this file does. Tapping blind was the one
        // place that skipped the discipline: on a loaded CI runner the chip is
        // not composed yet, the click lands on nothing, and the sheet it should
        // have opened never appears — which surfaces as
        // `ComposeTimeoutException: ... 'speed_sheet' still not satisfied`,
        // blaming the sheet for a tap that never happened.
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("speed_chip"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        val speedTrigger = composeTestRule.onNodeWithTag("speed_chip")
        speedTrigger.performClick()
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("speed_sheet"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        waitUntilFocused("speed_sheet_heading")
        composeTestRule.onNodeWithTag("speed_sheet").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.PaneTitle,
                "Швидкість відтворення"
            )
        )
        composeTestRule.onNodeWithTag("speed_preset_1.0")
            .assertIsSelected()
        composeTestRule.onNodeWithTag("speed_preset_1.25")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .assertContentDescriptionEquals("Швидкість 1,25 раза")
            .performClick()
            .assertIsSelected()
        composeTestRule.waitUntil(timeoutMillis = PLAYBACK_TIMEOUT_MS) {
            kotlin.math.abs(currentViewModel().playerState.value.playbackSpeed - 1.25f) < 0.01f
        }
        auditWindow()
        composeTestRule.onNodeWithContentDescription("Закрити налаштування швидкості")
            .performClick()
        waitUntilGone("speed_sheet")
        waitUntilFocused("speed_chip")

        val timerTrigger = composeTestRule.onNodeWithTag("sleep_timer_chip")
        timerTrigger.performClick()
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("sleep_timer_sheet"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        waitUntilFocused("sleep_timer_heading")
        composeTestRule.onNodeWithTag("sleep_timer_heading")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Вимкнено"
                )
            )
        composeTestRule.onNodeWithTag("sleep_timer_option_0")
            .assertIsSelected()
        auditWindow()
        composeTestRule.onNodeWithTag("sleep_timer_option_5")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        composeTestRule.waitUntil(timeoutMillis = PLAYBACK_TIMEOUT_MS) {
            currentViewModel().playerState.value.run {
                sleepTimerMinutes == 5 && sleepTimerRemainingSeconds > 0
            }
        }
        waitUntilGone("sleep_timer_sheet")
        waitUntilFocused("sleep_timer_chip")
        auditWindow()

        val bookmarkTrigger = composeTestRule.onNodeWithTag("add_bookmark_chip")
        bookmarkTrigger.performClick()
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("bookmark_sheet"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        waitUntilFocused("bookmark_sheet_heading")
        composeTestRule.onNodeWithTag("bookmark_sheet").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.PaneTitle,
                "Додати закладку"
            )
        )
        composeTestRule.onNodeWithTag("bookmark_position_context")
            .assert(
                SemanticsMatcher("bookmark chapter and formatted position") { node ->
                    node.config.getOrNull(SemanticsProperties.ContentDescription)
                        ?.singleOrNull()
                        ?.matches(
                            Regex("Закладка в розділі «Дія перша» на позиції \\d{2}:\\d{2}")
                        ) == true
                }
            )
        auditWindow()
        composeTestRule.onNodeWithTag("save_bookmark_button")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        waitUntilGone("bookmark_sheet")
        waitUntilFocused("add_bookmark_chip")
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            composeTestRule.onAllNodes(
                SemanticsMatcher("bookmark confirmation") { node ->
                    node.config.getOrNull(SemanticsProperties.Text)
                        ?.any { it.text.startsWith("Закладку додано на") } == true
                }
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Закладку додано на", substring = true)
            .assertIsDisplayed()
        auditWindow()

        composeTestRule.onNodeWithTag("close_player_button")
            .performClick()
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag("full_player_screen")
                .fetchSemanticsNodes()
                .isEmpty()
        }
        try {
            composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
                composeTestRule.onAllNodesWithTag("book_detail_chapter_$fixtureChapterId")
                    .fetchSemanticsNodes()
                    .singleOrNull()
                    ?.config
                    ?.getOrNull(SemanticsProperties.Focused) == true
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            // This gate uses a generated fixture in an isolated emulator.
            // Preserve the actual tree when focus restoration fails;
            // the assertion still fails unchanged.
            Log.e("AccessibilityFocusReturn", composeTestRule.onRoot(useUnmergedTree = true).printToString())
            throw failure
        }
        composeTestRule.waitForIdle()
        chapter.assertIsFocused()
        awaitAccessibleWindow()
        chapter.assertIsFocused()
        chapter.assert(SemanticsMatcher("restored chapter is fully visible in the list") { node ->
            node.boundsInRoot.height >= node.size.height - 1f
        })
        composeTestRule.onNodeWithTag("app_background", useUnmergedTree = true)
            .assert(
                SemanticsMatcher("is visible to accessibility") { node ->
                    node.config.getOrNull(SemanticsProperties.HideFromAccessibility) == null
                }
            )
        auditWindow()

        composeTestRule.onNodeWithTag("book_detail_back_button").assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag("library_book_item_$fixtureBookId")
                .fetchSemanticsNodes()
                .singleOrNull()
                ?.config
                ?.getOrNull(SemanticsProperties.Focused) == true
        }
        composeTestRule.onNodeWithTag("library_book_item_$fixtureBookId")
            .assertIsFocused()
        auditWindow()

        // v1.8 (#865/#860) + #898: Settings is not a bottom-bar tab — the bar is
        // «Слухати / Огляд / Мої книги / Друзі» and every root header carries
        // the gear. The journey still looked for the removed `tab_settings` tag.
        composeTestRule.onNodeWithTag("open_profile").performClick()
        composeTestRule.waitUntilExactlyOneExists(
            hasTestTag("profile_settings"),
            timeoutMillis = NAV_TIMEOUT_MS
        )
        composeTestRule.waitForIdle()
        awaitAccessibleWindow()
        composeTestRule.onNodeWithTag("profile_settings").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("settings_Profile")
            .performClick()
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag("profile_screen_heading", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .singleOrNull()
                ?.config
                ?.getOrNull(SemanticsProperties.Focused) == true
        }
        composeTestRule.onNodeWithTag("profile_screen_heading", useUnmergedTree = true)
            .assertIsFocused()
        composeTestRule.runOnUiThread { composeTestRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag("settings_Profile")
                .fetchSemanticsNodes()
                .singleOrNull()
                ?.config
                ?.getOrNull(SemanticsProperties.Focused) == true
        }
        composeTestRule.onNodeWithTag("settings_Profile")
            .assertIsFocused()
        auditWindow()
    }

    private fun awaitAccessibleWindow() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.waitForIdle(300L, NAV_TIMEOUT_MS)
        // Achievements earned while the modal was open are shown one by one
        // through the root SnackbarHost. Between two notices the tree is
        // briefly empty while the next row is claimed from Room, so waiting
        // only for an empty Snackbar tree can miss the next queued notice; it
        // then covers a touch target on the next screen and ATF reports only
        // the exposed strip (the profile nickname field at [42,1769][1038,1810]
        // failed TouchTargetSizeCheck at 16 dp). `claimNotice` marks seenAt
        // before composing a notice, so wait until the tree is empty AND every
        // earned notice has been claimed, then settle any final composition.
        val snackbar = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and
            SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)
        val notices = composeTestRule.onAllNodes(snackbar, useUnmergedTree = true)
        val visible = notices.fetchSemanticsNodes()
        if (visible.isNotEmpty()) {
            Log.i("AccessibilityJourney", "Snackbar bounds: ${visible.map { it.boundsInWindow }}")
        }
        do {
            composeTestRule.waitUntil(timeoutMillis = NOTICE_TIMEOUT_MS) {
                notices.fetchSemanticsNodes().isEmpty() &&
                    runBlocking(Dispatchers.IO) {
                        App.instance.achievementStore.earned().all { it.seenAt != null }
                    }
            }
            composeTestRule.waitForIdle()
            automation.waitForIdle(300L, NAV_TIMEOUT_MS)
        } while (notices.fetchSemanticsNodes().isNotEmpty())
        notices.assertCountEquals(0)
        automation.clearCache()
    }

    @OptIn(ExperimentalTestApi::class)
    private fun auditWindow() {
        try {
            composeTestRule.onRoot().tryPerformAccessibilityChecks()
        } catch (failure: AccessibilityViewCheckException) {
            // Use the failing ATF snapshot, not a second read of a changing window.
            val targets = failure.results.joinToString("\n") { result ->
                val node = result.element ?: return@joinToString result.message.toString()
                val parent = node.parentView ?: node
                buildString {
                    appendLine("${node.packageName} ${node.className} ${node.boundsInScreen}")
                    appendLine("Parent ${parent.className} ${parent.boundsInScreen} scroll=${parent.isScrollable}")
                    for (i in 0 until parent.childViewCount) {
                        val child = parent.getChildView(i)
                        appendLine("  ${child.boundsInScreen} ${child.className} ${child.contentDescription ?: child.text}")
                        if (child == node) {
                            for (j in 0 until child.childViewCount) {
                                val leaf = child.getChildView(j)
                                appendLine("    ${leaf.boundsInScreen} ${leaf.contentDescription ?: leaf.text}")
                            }
                        }
                    }
                }
            }
            val actions = composeTestRule.onAllNodes(hasClickAction(), useUnmergedTree = true)
                .fetchSemanticsNodes().joinToString("\n") { action ->
                    val tag = action.config.getOrNull(SemanticsProperties.TestTag)
                    val label = action.config.getOrNull(SemanticsProperties.ContentDescription)
                    "$tag $label ${action.boundsInWindow} size=${action.size}"
                }
            throw AssertionError("Accessibility targets:\n$targets\nCompose actions:\n$actions", failure)
        }
    }

    private fun currentViewModel(): MainViewModel =
        ViewModelProvider(composeTestRule.activity)[MainViewModel::class.java]

    private fun waitUntilFocused(testTag: String) {
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag(testTag)
                .fetchSemanticsNodes()
                .singleOrNull()
                ?.config
                ?.getOrNull(SemanticsProperties.Focused) == true
        }
        composeTestRule.onNodeWithTag(testTag).assertIsFocused()
    }

    private fun waitUntilGone(testTag: String) {
        composeTestRule.waitUntil(timeoutMillis = NAV_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag(testTag)
                .fetchSemanticsNodes()
                .isEmpty()
        }
    }

    private fun writeSilentWav(target: File, durationSeconds: Int) {
        val sampleRate = 8_000
        val channelCount = 1
        val bitsPerSample = 16
        val bytesPerSample = bitsPerSample / 8
        val dataSize = sampleRate * durationSeconds * channelCount * bytesPerSample
        target.outputStream().buffered().use { output ->
            output.writeAscii("RIFF")
            output.writeLittleEndianInt(36 + dataSize)
            output.writeAscii("WAVE")
            output.writeAscii("fmt ")
            output.writeLittleEndianInt(16)
            output.writeLittleEndianShort(1)
            output.writeLittleEndianShort(channelCount)
            output.writeLittleEndianInt(sampleRate)
            output.writeLittleEndianInt(sampleRate * channelCount * bytesPerSample)
            output.writeLittleEndianShort(channelCount * bytesPerSample)
            output.writeLittleEndianShort(bitsPerSample)
            output.writeAscii("data")
            output.writeLittleEndianInt(dataSize)

            val silence = ByteArray(8_192)
            var remaining = dataSize
            while (remaining > 0) {
                val count = minOf(remaining, silence.size)
                output.write(silence, 0, count)
                remaining -= count
            }
        }
    }

    private fun OutputStream.writeAscii(value: String) {
        write(value.toByteArray(StandardCharsets.US_ASCII))
    }

    private fun OutputStream.writeLittleEndianInt(value: Int) {
        write(value and 0xff)
        write(value ushr 8 and 0xff)
        write(value ushr 16 and 0xff)
        write(value ushr 24 and 0xff)
    }

    private fun OutputStream.writeLittleEndianShort(value: Int) {
        write(value and 0xff)
        write(value ushr 8 and 0xff)
    }

    companion object {
        private const val FIXTURE_DURATION_SECONDS = 30L
        private const val FIXTURE_AUDIO_NAME = "accessibility_fixture_stable.wav"
        private const val NAV_TIMEOUT_MS = 20_000L
        // Several four-second achievement notices can be queued in one journey.
        private const val NOTICE_TIMEOUT_MS = 60_000L
        private const val PLAYBACK_TIMEOUT_MS = 5_000L
    }

    /** #766 B — a file-backed semantics dump (logcat evicted the real one). */
    private var a11yDumpIndex = 0

    private fun dumpA11yTree() {
        val text = runCatching { composeTestRule.onRoot().printToString() }.getOrNull() ?: return
        // External app storage: adb pull can read it even though the app is
        // not run-as debuggable.
        val dir = File(
            composeTestRule.activity.getExternalFilesDir(null) ?: composeTestRule.activity.filesDir,
            "a11y_dumps"
        ).apply { mkdirs() }
        runCatching { File(dir, "tree-${a11yDumpIndex++}.txt").writeText(text) }
    }
}
