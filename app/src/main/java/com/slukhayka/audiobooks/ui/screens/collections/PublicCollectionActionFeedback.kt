package com.slukhayka.audiobooks.ui.screens.collections

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import com.slukhayka.audiobooks.R
import kotlinx.coroutines.flow.Flow

/** A stored report closes the page and offers to undo only the local hide. */
@Composable
fun PublicCollectionActionFeedback(
    /** documentId -> stored; false is the same honest refusal. */
    reportResults: Flow<Pair<String, Boolean>>,
    snackbarHostState: SnackbarHostState,
    /** Closes the page a stored report was raised from. */
    onReported: () -> Unit,
    /** Reverses the local hide of that document; the complaint stands. */
    onUndoLocalHide: (String) -> Unit
) {
    val reportedMessage = stringResource(R.string.collection_reported)
    val reportUndoLabel = stringResource(R.string.collection_report_undo)
    val reportErrorMessage = stringResource(R.string.collection_report_error)

    // Spec-51 (#696) — the reporter's collection leaves their surfaces at
    // once; the page closes and only that local hide is reversible.
    LaunchedEffect(reportResults, snackbarHostState, reportedMessage) {
        reportResults.collect { (documentId, stored) ->
            if (!stored) {
                snackbarHostState.showSnackbar(reportErrorMessage)
                return@collect
            }
            onReported()
            val action = snackbarHostState.showSnackbar(
                message = reportedMessage,
                actionLabel = reportUndoLabel
            )
            if (action == SnackbarResult.ActionPerformed) onUndoLocalHide(documentId)
        }
    }
}
