package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.data.db.PersonBookmarkKey
import com.slukhayka.audiobooks.data.personbookmarks.PersonBookmarks
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.IndexScreenScaffold
import com.slukhayka.audiobooks.ui.library.PersonWorkRow
import com.slukhayka.audiobooks.ui.theme.AppDimens
import kotlinx.coroutines.launch

/**
 * spec-54 T07 (#874) — the ONE page for a person, whatever role they play here.
 *
 * It shows **Works**, not books: an author and a narrator are the same entity
 * seen in different roles, and the role changes what the page SAYS about them,
 * never the address it lives at nor the shape of its list. A Work keeps its own
 * narrations inside the row, and «у Медіатеці» is marked for both roles.
 *
 * spec-46 T05 (#566): the rows themselves are the canonical [BookRow] — the
 * screen no longer carries a row dialect of its own.
 */
@Composable
fun PersonBooksScreen(
    viewModel: MainViewModel,
    personBookmarks: PersonBookmarks,
    onBackClick: () -> Unit,
    onBookClick: (String) -> Unit,
    restoreFocusBookId: String? = null,
    onBookFocusRestored: (String) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    onOpenCatalogueWork: (PersonWorkRow) -> Unit = viewModel::openCataloguePersonWork
) {
    val person by viewModel.selectedPerson.collectAsState()
    val catalogActionState by viewModel.catalogCardActionState.collectAsState()
    val works by viewModel.personWorks.collectAsState()
    val isLoading by viewModel.isPersonLoading.collectAsState()
    val loadFailed by viewModel.personLoadFailed.collectAsState()

    val currentPerson = person ?: return
    val identity = remember(currentPerson) {
        personBookmarks.identity(currentPerson.role, currentPerson.name)
    }
    val bookmarkFlow = remember(identity) {
        personBookmarks.observePersonBookmark(identity.role.storageValue, identity.id)
    }
    val bookmark by bookmarkFlow.collectAsState(initial = null)
    val scope = rememberCoroutineScope()

    IndexScreenScaffold(
        title = currentPerson.name,
        // Spec-27 (#204) BUG-006: правильна множина — «1 твір», «2 твори».
        // spec-46 T16 (#577) / T05 (#566): the count is chrome — EN reads
        // «1 work» / «2 works».
        subtitle = pluralStringResource(R.plurals.person_works_count, works.size, works.size),
        onBackClick = onBackClick,
        actions = {
            PersonBookmarkButton(
                isBookmarked = bookmark != null,
                notifyEnabled = bookmark?.notifyEnabled ?: true,
                personName = currentPerson.name,
                onToggle = {
                    scope.launch { personBookmarks.toggle(identity) }
                },
                onToggleNotify = { enabled ->
                    scope.launch {
                        personBookmarks.setNotifyEnabled(
                            PersonBookmarkKey(identity.role, identity.id),
                            enabled
                        )
                    }
                }
            )
        }
    ) { padding ->
        PersonWorksContent(
            works = works,
            isLoading = isLoading,
            loadFailed = loadFailed,
            onBookClick = onBookClick,
            onOpenCatalogueWork = onOpenCatalogueWork,
            actionState = catalogActionState,
            onOpenBrowser = viewModel::openCatalogBrowserRequired,
            listState = listState,
            restoreFocusBookId = restoreFocusBookId,
            onBookFocusRestored = onBookFocusRestored,
            modifier = Modifier.padding(padding)
        )
    }
}

/**
 * The person page's Work list: the canonical flat [BookRow]s (a 64 dp cover
 * and a trailing divider) instead of the screen's own `ListItem` twin, or the
 * loading/empty state while the Works are still on their way. Public and
 * stateless (pure `@Composable` inputs — no ViewModel) so the EN-chrome and
 * snapshot seams pin it from fixture data.
 *
 * A Work the app cannot play (no narration of ours) stays visible but is not
 * clickable — the honest row is still a row, never a dead tap target.
 */
@Composable
fun PersonWorksContent(
    works: List<PersonWorkRow>,
    isLoading: Boolean,
    loadFailed: Boolean,
    onBookClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    onOpenCatalogueWork: ((PersonWorkRow) -> Unit)? = null,
    actionState: com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState = com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState.Idle,
    onOpenBrowser: () -> Unit = {},
    restoreFocusBookId: String? = null,
    onBookFocusRestored: (String) -> Unit = {}
) {
    val requester = remember { FocusRequester() }
    val target = remember(works, restoreFocusBookId) {
        val token = restoreFocusBookId
        if (token.isNullOrEmpty()) {
            -1
        } else {
            // #1235 — a catalogue-only Work has no narration and returns by
            // its work id; a Work with narrations returns by its narration id.
            // Match the narration first so a colliding work id cannot steal
            // the row that a narration token names.
            works.indexOfFirst { row -> row.narrations.any { it.id == token } }
                .takeIf { it >= 0 }
                ?: works.indexOfFirst { row -> row.workId == token }
        }
    }
    LaunchedEffect(restoreFocusBookId, target, listState, isLoading) {
        if (restoreFocusBookId == null || target < 0 || isLoading) return@LaunchedEffect
        listState.scrollToItem(target)
        withFrameNanos { }
        if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
            onBookFocusRestored(restoreFocusBookId)
        }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("person_books_screen")
    ) {
        when {
            isLoading && works.isEmpty() -> CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .testTag("person_books_loading")
            )

            works.isEmpty() -> EmptyState(
                // spec-46 T16 (#577): the residual person-page state is the
                // canonical full EmptyState — icon, message and the error
                // flavour announcing itself, never a bare Text.
                icon = if (loadFailed) {
                    PaperInkIcons.Alert
                } else {
                    PaperInkIcons.Book
                },
                title = stringResource(
                    if (loadFailed) {
                        R.string.secondary_person_books_error
                    } else {
                        R.string.secondary_person_books_empty
                    }
                ),
                body = "",
                stateDescription = if (loadFailed) {
                    stringResource(R.string.secondary_state_error)
                } else {
                    null
                },
                modifier = Modifier
                    .align(Alignment.Center)
                    .testTag("person_books_empty")
            )

            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(works, key = { _, row -> row.workId.ifBlank { row.title } }) { index, row ->
                    // spec-46 T05 (#566): the slot mapping the canonical row
                    // asks for — the people line, the known narration count and
                    // the ownership badge; BookRow owns cover, divider and a11y.
                    val people = listOfNotNull(row.author, row.narrator)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(" · ")
                    BookRow(
                        modifier = if (index == target) Modifier.focusRequester(requester) else Modifier,
                        title = row.title,
                        coverUrl = row.coverUrl,
                        author = people.takeIf { it.isNotBlank() },
                        stats = if (row.hasSeveralNarrations) {
                            pluralStringResource(
                                R.plurals.person_narrations_count,
                                row.narrations.size,
                                row.narrations.size
                            )
                        } else {
                            null
                        },
                        badges = {
                            if (row.ownedInLibrary) {
                                Spacer(modifier = Modifier.width(AppDimens.SpaceXs))
                                Text(
                                    text = stringResource(R.string.person_work_in_library),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        },
                        // Tapping the row opens the rendition the row speaks
                        // for; a Work with no narration of ours stays honest
                        // and simply is not tappable.
                        onClick = row.narrations.firstOrNull()?.let { narration ->
                            { onBookClick(narration.id) }
                        } ?: onOpenCatalogueWork?.takeIf { row.workId.isNotBlank() }?.let { open -> { open(row) } },
                        footnote = { CatalogCardStatus(row.workId, actionState, onOpenBrowser) },
                        testTag = "person_work_${row.workId}"
                    )
                }
            }
        }
    }
}
