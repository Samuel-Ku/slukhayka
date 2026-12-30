package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.annotation.StringRes
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.data.catalog.CatalogPerson
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.theme.PaperInkPalette
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.IndexScreenScaffold
import com.slukhayka.audiobooks.ui.PeopleKind
import com.slukhayka.audiobooks.ui.PeopleKindType
import com.slukhayka.audiobooks.ui.theme.*

/** v1.4 E6 (ADR-0033): the people-tab count in the scaffold's subtitle. */
@Composable
private fun peopleCountLabel(kind: PeopleKind, size: Int): String =
    pluralStringResource(
        // spec-46 T16 (#577): the discriminant is the stable kind, never the
        // localized title — the title now comes from the resources.
        if (kind.type == PeopleKindType.NARRATORS) R.plurals.performer_count else R.plurals.author_count,
        size,
        size
    )

@StringRes
private fun peopleTitleRes(kind: PeopleKind): Int = when (kind.type) {
    PeopleKindType.NARRATORS -> R.string.people_narrators_title
    PeopleKindType.AUTHORS -> R.string.author_index_title
}

/**
 * Full-screen Виконавці (`/readers.html`) or Автори (`/avtors.html`) index:
 * an alphabetical list of people with their book counts. Tapping a person
 * opens their books list ([PersonBooksScreen]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleScreen(
    viewModel: MainViewModel,
    onBackClick: () -> Unit,
    onBookClick: (String) -> Unit,
    onPersonClick: (CatalogPerson) -> Unit,
    restoreFocusPersonPath: String? = null,
    onPersonFocusRestored: (String) -> Unit = {},
    listState: LazyListState = rememberLazyListState()
) {
    val kind by viewModel.selectedPeopleKind.collectAsState()
    val people by viewModel.peopleEntries.collectAsState()
    val isLoading by viewModel.isPeopleLoading.collectAsState()
    val loadFailed by viewModel.peopleLoadFailed.collectAsState()
    // #559 — індекс ще добудовується: список людей ростиме ще хвилини.
    val indexBackfillPending by viewModel.authorIndexBackfillPending.collectAsState()

    val currentKind = kind ?: return

    // v1.4 E6 (ADR-0033): the count rides the scaffold's subtitle (R10),
    // never a free-standing list row.
    IndexScreenScaffold(
        title = stringResource(peopleTitleRes(currentKind)),
        onBackClick = onBackClick,
        subtitle = peopleCountLabel(currentKind, people.size)
    ) { padding ->
        PeopleContent(
            people = people,
            isLoading = isLoading,
            loadFailed = loadFailed,
            indexBackfillPending = indexBackfillPending,
            onPersonClick = onPersonClick,
            restoreFocusPersonPath = restoreFocusPersonPath,
            onPersonFocusRestored = onPersonFocusRestored,
            listState = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        )
    }
}

@Composable
fun PeopleContent(
    people: List<CatalogPerson>,
    isLoading: Boolean,
    loadFailed: Boolean,
    onPersonClick: (CatalogPerson) -> Unit,
    modifier: Modifier = Modifier,
    // #559 — the local people index is still backfilling: the list grows for
    // a few minutes, so the count row says so instead of posing as complete.
    indexBackfillPending: Boolean = false,
    restoreFocusPersonPath: String? = null,
    onPersonFocusRestored: (String) -> Unit = {},
    listState: LazyListState = rememberLazyListState()
) {
    val returnFocusRequester = remember { FocusRequester() }

    LaunchedEffect(restoreFocusPersonPath, people, isLoading, loadFailed) {
        val path = restoreFocusPersonPath ?: return@LaunchedEffect
        if (isLoading || loadFailed) return@LaunchedEffect
        val personIndex = people.indexOfFirst { it.path == path }
        if (personIndex < 0) return@LaunchedEffect
        // The notice row (if the index is still backfilling) is item
        // zero; people start at item one without it.
        listState.scrollToItem(personIndex + if (indexBackfillPending) 1 else 0)
        withFrameNanos { }
        if (runCatching { returnFocusRequester.requestFocus() }.getOrDefault(false)) {
            onPersonFocusRestored(path)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.testTag("people_screen"),
        contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer, top = 8.dp)
    ) {
        when {
            isLoading -> {
                item {
                    val loadingLabel = stringResource(R.string.secondary_loading)
                    EmptyState(
                        icon = PaperInkIcons.Info,
                        title = loadingLabel,
                        body = "",
                        iconContent = {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .size(28.dp)
                                    .semantics { contentDescription = loadingLabel }
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(48.dp)
                    )
                }
            }

            loadFailed -> {
                item {
                    EmptyState(
                        icon = PaperInkIcons.Alert,
                        title = stringResource(R.string.secondary_people_error),
                        body = "",
                        stateDescription = stringResource(R.string.secondary_state_error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(48.dp)
                    )
                }
            }

            people.isEmpty() -> {
                item {
                    EmptyState(
                        icon = PaperInkIcons.Info,
                        title = stringResource(R.string.secondary_people_empty),
                        body = "",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(48.dp)
                    )
                }
            }

            else -> {
                // #559 + v1.4 E6: the count rides the scaffold's subtitle;
                // while the local index is still backfilling, a notice row
                // says so instead of posing as complete.
                if (indexBackfillPending) {
                    item {
                        Text(
                            // v1.4 E6 (#575): index chrome comes from the
                            // resources — the English run reads it in English.
                            text = stringResource(R.string.people_index_backfill),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                }
                // Ключ не має бути порожнім і не має повторюватись: два
                // записи з порожнім `path` валять список
                // («Key "" was already used»). Індекс гарантує унікальність.
                itemsIndexed(
                    people,
                    key = { index, person -> person.path.ifBlank { "person-$index" } }
                ) { _, person ->
                    // v1.4 C3 (ADR-0033): the canonical flat row — avatar in
                    // the leading slot, count in the trailing slot, divider
                    // instead of a card border.
                    BookRow(
                        title = person.name,
                        onClick = { onPersonClick(person) },
                        leading = {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                PaperInkPalette.CatalogGlow.copy(alpha = 0.34f),
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                                            )
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = PaperInkIcons.Person,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(PaperInkIconSizes.Inline)
                                )
                            }
                        },
                        trailing = {
                            Text(
                                // v1.4 E6 (#575): the row count is chrome too —
                                // the shared plural keeps the English twin.
                                text = pluralStringResource(
                                    R.plurals.book_count,
                                    person.bookCount,
                                    person.bookCount
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = PaperInkIcons.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(PaperInkIconSizes.Inline)
                            )
                        },
                        testTag = "person_${person.path.hashCode()}",
                        modifier = if (person.path == restoreFocusPersonPath) {
                            Modifier.focusRequester(returnFocusRequester)
                        } else {
                            Modifier
                        }
                    )
                }
            }
        }
    }
}
