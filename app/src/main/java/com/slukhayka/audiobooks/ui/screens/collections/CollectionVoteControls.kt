package com.slukhayka.audiobooks.ui.screens.collections

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.collections.PublishedCollection
import com.slukhayka.audiobooks.ui.collections.ListenerCollectionVotes
import kotlinx.coroutines.flow.first

internal data class CollectionVoteControls(val stars: Int?, val onVote: (Int) -> Unit)

@Composable
internal fun collectionVoteControls(
    votes: ListenerCollectionVotes,
    collection: PublishedCollection,
    uid: String?,
    bookId: String? = null,
): CollectionVoteControls = key(votes, uid, collection.documentId) {
    // Replace the Compose state too, so the first frame cannot show the previous stars.
    val vote = remember { votes.forCollection(uid, collection) }
    val stars by vote.stars.collectAsState()
    LaunchedEffect(vote) { vote.load() }
    CollectionVoteControls(stars) { vote.save(it, collection.title, bookId) }
}

@Composable
internal fun CollectionVoteFeedback(
    votes: ListenerCollectionVotes,
    uid: String?,
    snackbarHostState: SnackbarHostState,
    hostVisible: Boolean = true,
) {
    val context = LocalContext.current
    val visible by rememberUpdatedState(hostVisible)
    LaunchedEffect(votes, uid, snackbarHostState, context) {
        votes.failures(uid).collect { title ->
            // The phone player can cover the entire root scaffold during navigation.
            snapshotFlow { visible }.first { it }
            snackbarHostState.showSnackbar(context.getString(R.string.collection_vote_error, title))
        }
    }
}
