package com.slukhayka.audiobooks.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.LanguageCode
import com.slukhayka.audiobooks.data.facets.FacetIdentity
import com.slukhayka.audiobooks.data.facets.GenreIdentity
import com.slukhayka.audiobooks.data.metadata.EditionDurationPolicy
import com.slukhayka.audiobooks.data.metadata.EditionDurationSummary
import com.slukhayka.audiobooks.data.metadata.FacetDurationBucket
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState
import com.slukhayka.audiobooks.ui.isRealPersonName
import com.slukhayka.audiobooks.ui.isBrandPlaceholderAuthor
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.IndexScreenScaffold
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.formatRowDuration
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.theme.AppDimens
import java.util.Locale

/** Confirmed facts stay correlated to the Edition that owns them. */
data class DiscoveryCollectionEdition(
    val editionId: String,
    val language: String? = null,
    val durationSeconds: Long? = null,
    val narrator: String? = null,
)

/** One existing catalogue card with the confirmed metadata used by its collection. */
data class DiscoveryCollectionBook(
    val result: GlobalSearchResult,
    val genres: Set<String> = emptySet(),
    val languages: Set<String> = (result.sources.map { it.language } + result.language)
        .filter(String::isNotBlank).toSet(),
    val completed: Boolean = false,
    val editions: List<DiscoveryCollectionEdition> = emptyList(),
    val memberKey: String? = null,
    val libraryBook: AudiobookEntity? = null,
) {
    val key: String get() = memberKey ?: result.key
}

/** Full membership; shortened overview previews never feed this page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiscoveryCollectionScreen(
    title: String,
    books: List<DiscoveryCollectionBook>,
    onBackClick: () -> Unit,
    onBookClick: (GlobalSearchResult) -> Unit,
    onSearchAll: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    collectionId: String = title,
    onHideCompletedChange: (Boolean) -> Unit = {},
    onOpenEdition: ((GlobalSearchResult, String) -> Unit)? = null,
    actionState: CatalogCardActionState = CatalogCardActionState.Idle,
    onOpenBrowser: () -> Unit = {},
    onOpenMember: ((DiscoveryCollectionBook, String?) -> Unit)? = null,
) {
    DiscoveryCollectionBody(
        title = title,
        books = books,
        onBookClick = { onBookClick(it.result) },
        onSearchAll = onSearchAll,
        collectionId = collectionId,
        onHideCompletedChange = onHideCompletedChange,
        onOpenEdition = onOpenEdition,
        actionState = actionState,
        onOpenBrowser = onOpenBrowser,
        onOpenMember = onOpenMember,
        frame = { shown, total, content ->
            IndexScreenScaffold(
                title = title, onBackClick = onBackClick,
                subtitle = stringResource(R.string.collection1826_results, shown, total),
            ) { padding ->
                Box(modifier.fillMaxSize().padding(padding)) { content() }
            }
        },
    )
}

/** Shared membership controls; each host retains its own title and collection actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiscoveryCollectionBody(
    title: String,
    books: List<DiscoveryCollectionBook>,
    onBookClick: ((DiscoveryCollectionBook) -> Unit)?,
    onSearchAll: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    collectionId: String = title,
    onHideCompletedChange: (Boolean) -> Unit = {},
    onOpenEdition: ((GlobalSearchResult, String) -> Unit)? = null,
    actionState: CatalogCardActionState = CatalogCardActionState.Idle,
    onOpenBrowser: () -> Unit = {},
    onOpenMember: ((DiscoveryCollectionBook, String?) -> Unit)? = null,
    canOpenBook: (DiscoveryCollectionBook) -> Boolean = { true },
    headerContent: (@Composable () -> Unit)? = null,
    footerContent: (@Composable () -> Unit)? = null,
    emptyContent: (@Composable () -> Unit)? = null,
    rowContent: (@Composable (DiscoveryCollectionBook, (() -> Unit)?, String?, Boolean, CatalogCardActionState) -> Unit)? = null,
    frame: @Composable (Int, Int, @Composable () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("catalog_overview", Context.MODE_PRIVATE) }
    var query by rememberSaveable(collectionId) { mutableStateOf("") }
    var genreSelection by rememberSaveable(collectionId) { mutableStateOf("") }
    var languageSelection by rememberSaveable(collectionId) { mutableStateOf("") }
    var durationSelection by rememberSaveable(collectionId) { mutableStateOf("") }
    var hideCompleted by rememberSaveable(collectionId) {
        mutableStateOf(preferences.getBoolean("hide_finished", false))
    }
    DisposableEffect(preferences, collectionId) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { current, key ->
            if (key == "hide_finished") hideCompleted = current.getBoolean("hide_finished", false)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        // The shared choice is authoritative over an older saved page state.
        hideCompleted = preferences.getBoolean("hide_finished", false)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var showFilters by rememberSaveable(collectionId) { mutableStateOf(false) }
    var includeUnknown by rememberSaveable(collectionId, genreSelection, languageSelection, durationSelection) {
        mutableStateOf(false)
    }
    val genres = genreSelection.toSelection()
    val languages = languageSelection.toSelection()
    val durations = durationSelection.toSelection()
    val allBooks = remember(books) { books.distinctBy { it.key } }
    val normalizedQuery = remember(query) { FacetIdentity.normalizedText(query).orEmpty() }
    val candidates = remember(allBooks, normalizedQuery, hideCompleted) {
        allBooks.filter { book ->
            (!hideCompleted || !book.completed) &&
                (normalizedQuery.isBlank() || run {
                    val narrators = (listOf(book.result.narrator) + book.result.narrators +
                        book.editions.mapNotNull { it.narrator }).filter(::isRealPersonName)
                    val searchable = FacetIdentity.normalizedText((listOf(book.result.title,
                        book.result.author.takeUnless(::isBrandPlaceholderAuthor).orEmpty()) + narrators)
                        .joinToString(" ")).orEmpty()
                    normalizedQuery.split(Regex("\\s+")).all { it in searchable }
                })
        }
    }
    val matches = remember(candidates, genreSelection, languageSelection, durationSelection) {
        candidates.groupBy { collectionMatch(it, genres, languages, durations) }
    }
    val confirmed = matches[CollectionFactMatch.MATCH].orEmpty()
    val unknown = matches[CollectionFactMatch.UNKNOWN].orEmpty()
    val visible = confirmed + if (includeUnknown) unknown else emptyList()
    val genreOptions = remember(allBooks) {
        allBooks.flatMap { it.genres }.flatMap(GenreIdentity::fromSourceText)
            .distinctBy { it.id }.sortedBy { it.label }
    }
    val languageOptions = remember(allBooks) {
        allBooks.flatMap { book -> book.languages + book.editions.mapNotNull { it.language } }
            .mapNotNull(LanguageCode::normalize).distinct().sorted()
    }
    val locale = LocalConfiguration.current.locales[0]
    fun changeHideCompleted(value: Boolean) {
        hideCompleted = value
        preferences.edit().putBoolean("hide_finished", value).apply()
        onHideCompletedChange(value)
    }
    fun resetFilters() {
        genreSelection = ""
        languageSelection = ""
        durationSelection = ""
        includeUnknown = false
        changeHideCompleted(false)
    }
    val active = genres.isNotEmpty() || languages.isNotEmpty() || durations.isNotEmpty() || hideCompleted
    val listState = rememberLazyListState()
    val controls = listOf(query, genreSelection, languageSelection, durationSelection,
        hideCompleted.toString(), includeUnknown.toString())
    var previousControls by rememberSaveable(collectionId) { mutableStateOf(ArrayList(controls)) }
    LaunchedEffect(controls) {
        if (previousControls != controls) {
            // New controls show results, not an old footer position. An
            // unchanged restored page keeps its saved position on Book → Back.
            val firstResult = if (headerContent != null && (query.isNotBlank() || active)) 1 else 0
            previousControls = ArrayList(controls)
            listState.scrollToItem(firstResult)
        }
    }
    frame(visible.size, allBooks.size) {
        Column(modifier.fillMaxSize()) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text(stringResource(R.string.collection1826_search_within)) },
                singleLine = true,
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { query = "" }) {
                        Icon(PaperInkIcons.Close, contentDescription = stringResource(R.string.collection1826_clear_search))
                    } }
                } else null,
                modifier = Modifier.fillMaxWidth().padding(horizontal = AppDimens.PageSides)
                    .testTag("discovery_collection_search"),
            )
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                TextButton(
                    onClick = { showFilters = true },
                    modifier = Modifier.testTag("discovery_collection_filters"),
                ) {
                    Text(if (active) stringResource(
                        R.string.collection1826_filters_count,
                        genres.size + languages.size + durations.size + if (hideCompleted) 1 else 0,
                    ) else stringResource(R.string.collection1826_filters), maxLines = 1, softWrap = false)
                }
                if (active) {
                    IconButton(onClick = ::resetFilters, modifier = Modifier.testTag("collection_filter_reset")) {
                        Icon(PaperInkIcons.FilterOff, contentDescription = stringResource(R.string.collection1826_reset))
                    }
                }
                if (onSearchAll != null) {
                    TextButton(
                        onClick = { onSearchAll(query) },
                        modifier = Modifier.testTag("discovery_collection_search_all"),
                    ) { Text(stringResource(R.string.collection1826_search_all), maxLines = 1, softWrap = false,
                        modifier = Modifier.horizontalScroll(rememberScrollState())) }
                }
            }
            if (active) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = AppDimens.PageSides),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().testTag("discovery_collection_active_filters"),
                ) {
                    items(genres.toList(), key = { "genre_$it" }) { genreId ->
                        FilterChip(
                            selected = true, onClick = { genreSelection = genreSelection.toggled(genreId) },
                            label = { Text(genreOptions.firstOrNull { it.id == genreId }?.label
                                ?: stringResource(R.string.collection1826_genres), maxLines = 1, softWrap = false,
                                modifier = Modifier.horizontalScroll(rememberScrollState())) },
                        )
                    }
                    items(languages.toList(), key = { "language_$it" }) { language ->
                        FilterChip(selected = true, onClick = { languageSelection = languageSelection.toggled(language) },
                            label = { Text(languageLabel(language, locale), maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())) })
                    }
                    items(FacetDurationBucket.entries.filter { it.wireName in durations }, key = { it.wireName }) { duration ->
                        FilterChip(selected = true, onClick = { durationSelection = durationSelection.toggled(duration.wireName) },
                            label = { Text(durationLabel(duration), maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())) })
                    }
                    if (hideCompleted) {
                        item(key = "hide_completed") {
                            FilterChip(selected = true, onClick = { changeHideCompleted(false) },
                                label = { Text(stringResource(R.string.collection1826_hide_completed), maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())) })
                        }
                    }
                }
            }
            if (unknown.isNotEmpty()) {
                TextButton(
                    onClick = { includeUnknown = !includeUnknown },
                    modifier = Modifier.padding(horizontal = 8.dp).testTag("discovery_collection_include_unknown"),
                ) {
                    Text(stringResource(
                        if (includeUnknown) R.string.collection1826_hide_unknown else R.string.collection1826_show_unknown,
                        unknown.size,
                    ), maxLines = 1, softWrap = false,
                        modifier = Modifier.horizontalScroll(rememberScrollState()))
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).testTag("discovery_collection_list"),
                contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer),
            ) {
                if (headerContent != null) item(key = "collection_header") { headerContent() }
                if (visible.isEmpty()) {
                    item {
                        if (emptyContent != null) emptyContent() else EmptyState(
                            icon = PaperInkIcons.Search,
                            title = stringResource(R.string.collection1826_empty), body = "",
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                        )
                    }
                }
                items(visible, key = { it.key }) { book ->
                    val details = listOfNotNull(
                        book.editions.filter {
                            val match = collectionEditionMatch(it, languages, durations)
                            match == CollectionFactMatch.MATCH ||
                                (includeUnknown && match == CollectionFactMatch.UNKNOWN)
                        }.mapNotNull { it.narrator?.takeIf(::isRealPersonName) }.distinct()
                            .joinToString(" · ").ifBlank {
                                if (languages.isEmpty() && durations.isEmpty()) {
                                    (listOf(book.result.narrator) + book.result.narrators)
                                        .filter(::isRealPersonName).distinct().joinToString(" · ")
                                } else ""
                            }.takeIf(String::isNotBlank),
                        collectionDurationLabel(book, languages, durations, includeUnknown),
                    )
                    val preferredEdition = if (languages.isNotEmpty() || durations.isNotEmpty()) {
                        val knownEditions = book.editions.filter { it.editionId.isNotBlank() }
                        knownEditions.firstOrNull {
                            collectionEditionMatch(it, languages, durations) == CollectionFactMatch.MATCH
                        } ?: knownEditions.firstOrNull {
                            includeUnknown && collectionEditionMatch(it, languages, durations) == CollectionFactMatch.UNKNOWN
                        }
                    } else null
                    val openingBook = if (preferredEdition != null) book.copy(result = book.result.copy(
                        narrator = preferredEdition.narrator.orEmpty(),
                        narrators = listOfNotNull(preferredEdition.narrator?.takeIf(String::isNotBlank)),
                        language = preferredEdition.language.orEmpty(),
                        durationSeconds = preferredEdition.durationSeconds,
                    )) else book
                    val open: (() -> Unit)? = when {
                        !canOpenBook(book) -> null
                        onOpenMember != null -> { { onOpenMember(openingBook, preferredEdition?.editionId) } }
                        preferredEdition != null && onOpenEdition != null ->
                            { { onOpenEdition(openingBook.result, preferredEdition.editionId) } }
                        onBookClick != null -> { { onBookClick(openingBook) } }
                        else -> null
                    }
                    val actionTarget = when (actionState) {
                        is CatalogCardActionState.Checking -> actionState.target
                        is CatalogCardActionState.Completed -> actionState.target
                        is CatalogCardActionState.BrowserRequired -> actionState.target
                        is CatalogCardActionState.Failed -> actionState.target
                        is CatalogCardActionState.Cancelled -> actionState.target
                        CatalogCardActionState.Idle -> null
                    }
                    val rowActionState = if (actionTarget != null && actionTarget.cardKey == book.result.key &&
                        actionTarget.selectedEditionId == preferredEdition?.editionId) actionState
                        else CatalogCardActionState.Idle
                    val detailLabel = details.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                    // A Work may own a cached recording in another language.
                    // Without explicit ownership, do not attach that fact to a
                    // language/duration-constrained rendition.
                    val availableOffline = book.libraryBook?.isDownloaded == true &&
                        languages.isEmpty() && durations.isEmpty()
                    if (rowContent != null) {
                        rowContent(book, open, detailLabel, availableOffline, rowActionState)
                    } else {
                        BookRow(
                            title = book.result.title.ifBlank { stringResource(R.string.collection_item_unknown) },
                            book = book.libraryBook,
                            author = book.result.author.takeUnless(::isBrandPlaceholderAuthor),
                            coverUrl = book.result.coverImageUrl,
                            genre = book.genres.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                            stats = detailLabel,
                            badges = if (book.completed) {
                                { MetadataChip(text = stringResource(R.string.collection1826_completed)) }
                            } else null,
                            stateDescription = if (book.completed) stringResource(R.string.collection1826_completed) else null,
                            onClick = open,
                            footnote = {
                                CollectionAvailability(availableOffline)
                                CatalogCardStatus(book.result.key, rowActionState, onOpenBrowser)
                            },
                            testTag = "discovery_collection_book_${book.key}",
                        )
                    }
                }
                if (footerContent != null) item(key = "collection_footer") { footerContent() }
            }
        }
    }
    if (showFilters) {
        AlertDialog(
            onDismissRequest = { showFilters = false },
            title = { Text(stringResource(R.string.collection1826_filters)) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.collection1826_genres), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        genreOptions.forEach { genre ->
                            FilterChip(
                                selected = genre.id in genres,
                                onClick = { genreSelection = genreSelection.toggled(genre.id) },
                                label = { Text(genre.label, maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())) },
                                modifier = Modifier.testTag("collection_filter_genre_${genre.id}"),
                            )
                        }
                    }
                    Text(stringResource(R.string.collection1826_languages), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        languageOptions.forEach { language ->
                            FilterChip(
                                selected = language in languages,
                                onClick = { languageSelection = languageSelection.toggled(language) },
                                label = { Text(languageLabel(language, locale), maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())) },
                                modifier = Modifier.testTag("collection_filter_language_$language"),
                            )
                        }
                    }
                    Text(stringResource(R.string.collection1826_duration), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FacetDurationBucket.entries.forEach { duration ->
                            FilterChip(
                                selected = duration.wireName in durations,
                                onClick = { durationSelection = durationSelection.toggled(duration.wireName) },
                                label = { Text(durationLabel(duration), maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())) },
                                modifier = Modifier.testTag("collection_filter_duration_${duration.wireName}"),
                            )
                        }
                    }
                    FilterChip(
                        selected = hideCompleted, onClick = { changeHideCompleted(!hideCompleted) },
                        label = { Text(stringResource(R.string.collection1826_hide_completed), maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())) },
                        modifier = Modifier.testTag("collection_filter_hide_completed"),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showFilters = false }, modifier = Modifier.testTag("collection_filter_done")) {
                    Text(stringResource(R.string.collection1826_done), maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState()))
                }
            },
            dismissButton = {
                TextButton(onClick = ::resetFilters) { Text(stringResource(R.string.collection1826_reset), maxLines = 1, softWrap = false,
                                    modifier = Modifier.horizontalScroll(rememberScrollState())) }
            },
        )
    }
}

private fun String.toSelection(): Set<String> = split('|').filter(String::isNotBlank).toSet()
private fun String.toggled(value: String): String = toSelection().let { selected ->
    (if (value in selected) selected - value else selected + value).joinToString("|")
}

private enum class CollectionFactMatch { MATCH, UNKNOWN, MISMATCH }

private fun combineFacts(vararg facts: CollectionFactMatch): CollectionFactMatch = when {
    CollectionFactMatch.MISMATCH in facts -> CollectionFactMatch.MISMATCH
    CollectionFactMatch.UNKNOWN in facts -> CollectionFactMatch.UNKNOWN
    else -> CollectionFactMatch.MATCH
}

private fun collectionMatch(
    book: DiscoveryCollectionBook,
    genres: Set<String>, languages: Set<String>, durations: Set<String>,
): CollectionFactMatch {
    val knownGenres = book.genres.flatMap(GenreIdentity::fromSourceText).map { it.id }.toSet()
    val genreMatch = when {
        genres.isEmpty() || knownGenres.any { it in genres } -> CollectionFactMatch.MATCH
        knownGenres.isEmpty() -> CollectionFactMatch.UNKNOWN
        else -> CollectionFactMatch.MISMATCH
    }
    if (languages.isEmpty() && durations.isEmpty()) return genreMatch
    val editionMatches = collectionEditions(book).map { collectionEditionMatch(it, languages, durations) }
    val editionMatch = when {
        CollectionFactMatch.MATCH in editionMatches -> CollectionFactMatch.MATCH
        CollectionFactMatch.UNKNOWN in editionMatches -> CollectionFactMatch.UNKNOWN
        else -> CollectionFactMatch.MISMATCH
    }
    return combineFacts(genreMatch, editionMatch)
}

private fun collectionEditions(book: DiscoveryCollectionBook): List<DiscoveryCollectionEdition> =
    if (book.editions.isNotEmpty()) book.editions else {
        // Work-level scalars do not prove that language and duration belong
        // to the same Edition. Explicit rendition tuples above are the proof.
        listOf(DiscoveryCollectionEdition("", null, book.result.durationSeconds)) +
            (book.languages + book.result.language).mapNotNull(LanguageCode::normalize).distinct()
                .map { DiscoveryCollectionEdition("", it, null) }
    }

private fun collectionEditionMatch(
    edition: DiscoveryCollectionEdition, languages: Set<String>, durations: Set<String>,
): CollectionFactMatch {
        val language = LanguageCode.normalize(edition.language)
        val duration = edition.durationSeconds?.let(EditionDurationPolicy::bucketFor)?.wireName
        return combineFacts(
            when {
                languages.isEmpty() -> CollectionFactMatch.MATCH
                language == null -> CollectionFactMatch.UNKNOWN
                language in languages -> CollectionFactMatch.MATCH
                else -> CollectionFactMatch.MISMATCH
            },
            when {
                durations.isEmpty() -> CollectionFactMatch.MATCH
                duration == null -> CollectionFactMatch.UNKNOWN
                duration in durations -> CollectionFactMatch.MATCH
                else -> CollectionFactMatch.MISMATCH
            },
        )
    }

private fun collectionDurationLabel(
    book: DiscoveryCollectionBook, languages: Set<String>, durations: Set<String>, includeUnknown: Boolean,
): String? {
    val eligible = collectionEditions(book).filter {
        when (collectionEditionMatch(it, languages, durations)) {
            CollectionFactMatch.MATCH -> true
            CollectionFactMatch.UNKNOWN -> includeUnknown
            CollectionFactMatch.MISMATCH -> false
        }
    }
    return when (val summary = EditionDurationPolicy.summarize(eligible.mapNotNull { it.durationSeconds })) {
        is EditionDurationSummary.Single -> formatRowDuration(summary.seconds)
        is EditionDurationSummary.Range ->
            "${formatRowDuration(summary.shortestSeconds)}–${formatRowDuration(summary.longestSeconds)}"
        null -> null
    }
}

private fun languageLabel(code: String, locale: Locale): String =
    Locale.forLanguageTag(code).getDisplayLanguage(locale)

@Composable
private fun durationLabel(bucket: FacetDurationBucket): String = stringResource(when (bucket) {
    FacetDurationBucket.UNDER_FIVE_HOURS -> R.string.discovery_duration_under_five
    FacetDurationBucket.FIVE_TO_TEN_HOURS -> R.string.discovery_duration_five_ten
    FacetDurationBucket.TEN_TO_TWENTY_HOURS -> R.string.discovery_duration_ten_twenty
    FacetDurationBucket.TWENTY_HOURS_OR_MORE -> R.string.discovery_duration_over_twenty
})
