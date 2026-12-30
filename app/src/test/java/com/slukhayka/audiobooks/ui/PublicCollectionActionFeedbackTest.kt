package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.collections.InMemorySharedCollections
import com.slukhayka.audiobooks.data.collections.ListenerCollection
import com.slukhayka.audiobooks.data.collections.ListenerCollectionItem
import com.slukhayka.audiobooks.data.collections.PublicCollectionsGate
import com.slukhayka.audiobooks.data.collections.PublishedCollection
import com.slukhayka.audiobooks.ui.collections.ListenerCollectionVotes
import com.slukhayka.audiobooks.ui.screens.collections.CollectionVoteFeedback
import com.slukhayka.audiobooks.ui.screens.collections.collectionVoteControls
import com.slukhayka.audiobooks.ui.screens.collections.CollectionPage
import com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionActionFeedback
import com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionContent
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Votes are answered by the app host. Reports keep the page's undo action. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA", sdk = [36])
class PublicCollectionActionFeedbackTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val collection = PublishedCollection(
        authorId = "a".repeat(64),
        collectionId = "c1",
        pseudonym = "Слухач",
        title = "Магія",
        description = "",
        bookIds = listOf("book-1"),
        publishedAt = 1L
    )

    private lateinit var reportResults: MutableSharedFlow<Pair<String, Boolean>>
    private var undone: String? = null
    private var reportTaps = 0
    private var pageCloses = 0
    private var hostVisible by mutableStateOf(true)

    private fun setContent(
        online: Boolean = true,
        reportOutcome: Boolean? = null
    ) {
        val store = InMemorySharedCollections()
        runBlocking {
            store.publish(
                ListenerCollection(collection.collectionId, collection.title, "", 1L,
                    listOf(ListenerCollectionItem("book-1", "", 1L))),
                collection.authorId, collection.pseudonym,
            )
        }
        store.online = online
        reportResults = MutableSharedFlow(extraBufferCapacity = 8)
        compose.setContent {
            var open by remember { mutableStateOf(true) }
            val snackbarHost = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()
            val votes = remember {
                ListenerCollectionVotes(scope, PublicCollectionsGate(store), { "viewer" }, {}, Dispatchers.Main.immediate)
            }
            CollectionVoteFeedback(votes, "viewer", snackbarHost, hostVisible)
            PaperInkTheme(darkTheme = true) {
                Box(modifier = Modifier.fillMaxSize()) {
                    PublicCollectionActionFeedback(
                        reportResults = reportResults,
                        snackbarHostState = snackbarHost,
                        onReported = {
                            open = false
                            pageCloses++
                        },
                        onUndoLocalHide = { documentId -> undone = documentId }
                    )
                    if (open) {
                        CollectionPage(
                            title = collection.title,
                            onClose = { open = false },
                            testTag = "public_collection_page"
                        ) {
                            val vote = collectionVoteControls(votes, collection, "viewer")
                            PublicCollectionContent(
                                collection = collection,
                                originalAvailableLocally = true,
                                onSaveForYou = {},
                                myStars = vote.stars,
                                onVote = vote.onVote,
                                onReport = {
                                    reportTaps++
                                    reportOutcome?.let { reportResults.tryEmit("doc-1" to it) }
                                }
                            )
                        }
                    }
                    SnackbarHost(
                        hostState = snackbarHost,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        }
    }

    @Test
    fun `a refused vote says so instead of staying silent`() {
        setContent(online = false)

        compose.onNodeWithTag("rating_star_4").performScrollTo().performClick()

        compose.onNodeWithText(context.getString(R.string.collection_vote_error, collection.title))
            .assertIsDisplayed()
    }

    @Test
    fun `a refusal survives a covered host and names the collection after its page closes`() {
        hostVisible = false
        setContent(online = false)
        val message = context.getString(R.string.collection_vote_error, collection.title)
        compose.onNodeWithTag("rating_star_4").performScrollTo().performClick()
        compose.onNodeWithTag("public_collection_page_back").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText(message).assertDoesNotExist()
        compose.runOnIdle { hostVisible = true }
        compose.onNodeWithText(message).assertIsDisplayed()
    }

    @Test
    fun `a stored vote is announced by the stars and adds no refusal line`() {
        setContent()

        compose.onNodeWithTag("rating_star_4").performScrollTo().performClick()

        compose.onNodeWithTag("rating_star_4").assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.collection_vote_error, collection.title))
            .assertDoesNotExist()
    }

    @Test
    fun `a refused report says why and keeps the page open`() {
        setContent(reportOutcome = false)

        compose.onNodeWithTag("public_collection_report").performScrollTo().performClick()

        compose.onNodeWithText(context.getString(R.string.collection_report_error))
            .assertIsDisplayed()
        compose.onNodeWithTag("public_collection_page").assertIsDisplayed()
        assertEquals("a refusal closes nothing", 0, pageCloses)
    }

    @Test
    fun `a stored report closes the page and offers undo of the local hide`() {
        setContent(reportOutcome = true)

        compose.onNodeWithTag("public_collection_report").performScrollTo().performClick()

        compose.onNodeWithTag("public_collection_page").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.collection_reported))
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.collection_report_undo))
            .assertIsDisplayed()
        assertEquals("the reported page closes exactly once", 1, pageCloses)
        assertNull("the undo must not fire before its action", undone)

        compose.onNodeWithText(context.getString(R.string.collection_report_undo)).performClick()

        assertEquals("the action reverses the hide of the same document", "doc-1", undone)
    }

    /**
     * The complaint itself is de-duplicated by the shared store's transaction
     * (one report document per reporter and collection), and the page leaves
     * the screen on success — so a second tap has nothing left to send.
     */
    @Test
    fun `a stored report leaves no report control for a second tap`() {
        setContent(reportOutcome = true)

        compose.onNodeWithTag("public_collection_report").performScrollTo().performClick()

        compose.onNodeWithTag("public_collection_report").assertDoesNotExist()
        compose.onNodeWithTag("public_collection_page").assertDoesNotExist()
        assertEquals("the first tap sent exactly one report", 1, reportTaps)
        assertFalse(undone != null)
    }
}
