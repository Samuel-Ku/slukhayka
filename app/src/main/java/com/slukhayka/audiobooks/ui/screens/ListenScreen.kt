package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.adaptive.rememberIsLandscapePhoneWindow
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.AppTabHeader
import com.slukhayka.audiobooks.ui.components.BookCoverImage
import com.slukhayka.audiobooks.ui.components.BookCoverSemantics
import com.slukhayka.audiobooks.ui.components.PosterCard
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.EmptyStatePanel
import com.slukhayka.audiobooks.ui.components.EmptyStatePrimaryAction
import com.slukhayka.audiobooks.ui.components.EmptyStateQuietAction
import com.slukhayka.audiobooks.ui.components.RestoreFocusAfterModal
import com.slukhayka.audiobooks.ui.components.formatRowDuration
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkBookRow
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkHeroCard
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkPosterCard
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkSectionHeader
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkTabHeader
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.displayAuthor
import com.slukhayka.audiobooks.ui.library.LibraryBook
import com.slukhayka.audiobooks.ui.library.ListenComposer
import com.slukhayka.audiobooks.ui.library.ListenContent
import com.slukhayka.audiobooks.ui.library.ListenShelvesModule
import com.slukhayka.audiobooks.ui.library.RemainingTimeUnits
import com.slukhayka.audiobooks.ui.library.stringRemainingTimeUnits
import com.slukhayka.audiobooks.ui.library.formatRemainingTime
import com.slukhayka.audiobooks.ui.theme.*

@Composable
internal fun ListenScreen(
    shelves: ListenShelvesModule,
    onHeroChanged: (AudiobookEntity?) -> Unit,
    onBookClick: (String) -> Unit,
    onPlayClick: (AudiobookEntity) -> Unit,
    onBrowseClick: () -> Unit,
    onImportClick: () -> Unit,
    /**
     * #1703 — «Не цікаво» is only an INTENT here: the root `AudiobookApp`
     * pairs it with the «Повернути» snackbar (and scopes it past a tab
     * switch), so this screen stays a pure renderer of the shelf action.
     */
    onDismissBook: (String) -> Unit,
    /** ADR-0049 / #860 — the gear opens Settings from THIS root. */
    onOpenSettings: () -> Unit = {},
    playingBookId: String? = null,
    onHeroPause: (String) -> Unit = {},
) {
    val state = shelves.state.collectAsState().value
    LaunchedEffect(state.heroBook?.id) {
        onHeroChanged(state.heroBook)
    }

    // #962 — a landscape phone is wide but short; the header drops to its name
    // and actions on one line there, exactly as the other three roots do.
    val landscapePhone = rememberIsLandscapePhoneWindow()

    // #1766 — the fresh install is a PAGE, not a one-item scroll. The header
    // and the empty state share a Column, so the panel centres in the height
    // BELOW the header (half a header under the window's geometric centre)
    // instead of a viewport-sized lazy item that starts below the header and
    // therefore ends one whole header past the bottom. The same shape Медіатека
    // and «Досягнення» use for their empty states.
    if (state.content == ListenContent.FreshInstall) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .horizonBackground()
                .testTag("listen_screen")
        ) {
            ListenTabHeader(landscapePhone = landscapePhone, onOpenSettings = onOpenSettings)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                // The state owns exactly the height left under the header.
                ListenEmptyState(
                    onBrowseClick = onBrowseClick,
                    onImportClick = onImportClick
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .horizonBackground()
            .testTag("listen_screen"),
        // Міні-плеєр на цьому екрані сховано (є hero-картка «Продовжити
        // слухати»), тож резервувати під нього 120 dp нема сенсу. Нижній
        // проміжок дає сама кнопка «Керувати полицями» — рівно такий, як над
        // нею, тож список не додає нічого.
        contentPadding = PaddingValues(bottom = 0.dp)
    ) {
        // v1.4 C5 (#568) — the LAST tab to get the one header model. It used to
        // render a bare gear in a Row: no title, so «Слухати» was the only root
        // that did not name itself, and its gear sat on a line of its own
        // instead of beside the name as on Огляд, Мої книги and Друзі.
        //
        // The title comes from the SAME resource the bottom bar uses
        // (spec-54 T06 / #873), so a literal here cannot drift from the tab.
        item { ListenTabHeader(landscapePhone = landscapePhone, onOpenSettings = onOpenSettings) }

        if (state.content == ListenContent.Loading) return@LazyColumn

        for (block in state.displayBlocks) {
            when (block.id) {
                ListenComposer.BlockId.HERO -> {
                    val hero = block.books.first()
                    item(key = "block-hero") {
                        ListenHeroCard(
                            book = hero.book,
                            progress = hero.progress!!,
                            // The hero shows the BOOK-level percent/remaining:
                            // the in-chapter position alone would read as 0 %
                            // for anyone early in a long chapter. The
                            // cumulative wall-clock position comes from the
                            // LibraryBook (the same effectiveChapterDurations
                            // rule the library cards use).
                            cumulativePositionSeconds = hero.cumulativePositionSeconds,
                            isPlaying = playingBookId == hero.book.id,
                            onPauseClick = { onHeroPause(hero.book.id) },
                            onResumeClick = { onPlayClick(hero.book) },
                            onBookClick = { onBookClick(hero.book.id) }
                        )
                    }
                }
                else -> {
                    item(key = "block-${block.id.name}") {
                        ListenBlockHeading(
                            title = block.title,
                            subtitle = block.reason,
                            testTag = "listen_block_heading_${block.id.name}"
                        )
                    }
                    item(key = "block-${block.id.name}-shelf") {
                        ListenBlockShelf(
                            books = block.books,
                            onBookClick = onBookClick,
                            // #1703 — every dismissal is answered by the
                            // root «Повернути» snackbar; the tab only reports
                            // the intent.
                            onNotInterested = onDismissBook,
                            // spec-28 (#201): the «Далі у серії» shelf restores
                            // the series context — each card names which part
                            // is next. No one-tap play triangle (ADR-0018).
                            captionFor = { block.partCaption }
                        )
                    }
                }
            }
        }

        // #885 (wave 3) — every shelf hidden (or emptied by dedup) is a
        // STATE, not a blank screen. Before this the tab rendered only its
        // header and the manage door, so a listener who hid all shelves saw
        // what looked like a broken screen rather than a choice they had made.
        // The door below stays visible either way — it is the way back.
        if (state.content == ListenContent.AllShelvesHidden) {
            item(key = "all-shelves-hidden") {
                EmptyState(
                    icon = Icons.Outlined.VisibilityOff,
                    title = stringResource(R.string.listen_all_shelves_hidden_title),
                    body = stringResource(R.string.listen_all_shelves_hidden_body)
                )
            }
        }
        if (state.content == ListenContent.NoMatchingShelves) {
            item(key = "no-matching-shelves") {
                EmptyState(
                    title = stringResource(R.string.listen_no_matching_shelves_title),
                    body = stringResource(R.string.listen_no_matching_shelves_body),
                    modifier = Modifier.testTag("listen_no_matching_shelves"),
                    actions = {
                        EmptyStatePrimaryAction(
                            text = stringResource(R.string.listen_no_matching_shelves_action),
                            onClick = onBrowseClick,
                            testTag = "listen_no_matching_shelves_action",
                        )
                    }
                )
            }
        }

        // A first listen can exhaust the local queue. Keep discovery within reach.
        if (state.displayBlocks.singleOrNull()?.id == ListenComposer.BlockId.HERO) {
            item(key = "find-next-book") {
                TextButton(
                    onClick = onBrowseClick,
                    modifier = Modifier
                        .padding(horizontal = ListenPageInset)
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .testTag("listen_find_next_book"),
                    contentPadding = PaddingValues(vertical = PaperInkDimens.SpaceMd),
                ) {
                    Icon(PaperInkIcons.Compass, null, modifier = Modifier.size(PaperInkIconSizes.Chrome))
                    Spacer(Modifier.width(PaperInkDimens.SpaceMd))
                    Text(
                        text = stringResource(R.string.profile_view_catalogue),
                        style = PaperInkType.BodyStrong,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(PaperInkIcons.ArrowRight, null, modifier = Modifier.size(PaperInkIconSizes.Chrome))
                }
            }
        }

        // v1.4 E1 / UI: the ONE shelf-management door — always the LAST
        // element of the tab, after every shelf. Раніше воно стояло одразу
        // під hero, через що внизу лишалася порожня чорна смуга, а сама
        // кнопка сприймалась як частина картки «Продовжити слухати».
        item(key = "block-manage") {
            // v1.4 E1 (#570): the door owns the sheet AND the focus contract —
            // the trigger and the sheet's focus-return target are the same
            // requester by construction.
            ListenShelvesManageDoor(
                blocks = state.managementBlocks,
                hiddenIds = state.hiddenBlockIds,
                onSwap = shelves::swapAdjacent,
                onHide = shelves::hideBlock,
                onUnhide = shelves::unhideBlock,
                onRestoreAll = shelves::restoreHiddenBlocks
            )
        }

    }
}

/**
 * #1766 — the tab's header, in ONE place.
 *
 * The fresh-install page and the ordinary LazyColumn render the very same
 * composable with the same parameters, so the two branches cannot drift in
 * title, compact rule or gear while their empty-state anchoring differs.
 */
@Composable
private fun ListenTabHeader(
    landscapePhone: Boolean,
    onOpenSettings: () -> Unit
) {
    // v1.4 C5 (#568) — the LAST tab to get the one header model. It used to
    // render a bare gear in a Row: no title, so «Слухати» was the only root
    // that did not name itself, and its gear sat on a line of its own instead
    // of beside the name as on Огляд, Мої книги and Друзі.
    //
    // The title comes from the SAME resource the bottom bar uses (spec-54 T06 /
    // #873), so a literal here cannot drift from the tab.
    PaperInkTabHeader(
        title = stringResource(R.string.nav_listen),
        headingTestTag = "listen_heading",
        brandAsTitle = true,
        compact = landscapePhone,
        onSettingsClick = onOpenSettings,
    )
}

/**
 * v1.4 E1 — the single «Керувати полицями» door (tab header or after-hero
 * per the spec): opens the shelf-management sheet. The eight per-block ⋮
 * menus are gone; the blocks themselves render the canonical
 * [AppSectionHeader] (no action slot).
 */
@Composable
fun ListenShelvesManageEntry(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    TextButton(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            // Рівні проміжки зверху і знизу: кнопка сама дає обидва, тож
            // відступ над нею (до полиці) дорівнює відступу під нею (до панелі).
            .padding(horizontal = ListenPageInset, vertical = 16.dp)
            .testTag("listen_manage_shelves")
    ) {
        Icon(PaperInkIcons.Filter, contentDescription = null, modifier = Modifier.size(PaperInkIconSizes.Inline))
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.listen_manage_shelves))
    }
}

/**
 * v1.4 E1 (#570) — the «Керувати полицями» door and the sheet it opens as ONE
 * component. The door is the tab's focus owner: opening the sheet hands focus
 * to its heading, and the [RestoreFocusAfterModal] contract gives it back to
 * the exact trigger on the sheet's visible→closed transition — never on an
 * in-sheet edit (↑↓, hide/restore), which must keep focus inside the sheet.
 * Keeping both ends of that contract in one composable means the trigger and
 * the return target cannot drift apart: they are the same requester.
 */
@Composable
fun ListenShelvesManageDoor(
    blocks: List<ListenComposer.Block>,
    hiddenIds: Set<ListenComposer.BlockId>,
    onSwap: (above: ListenComposer.BlockId, below: ListenComposer.BlockId) -> Unit,
    onHide: (ListenComposer.BlockId) -> Unit,
    onUnhide: (ListenComposer.BlockId) -> Unit,
    onRestoreAll: () -> Unit
) {
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    val doorFocusRequester = remember { FocusRequester() }

    RestoreFocusAfterModal(
        modalVisible = sheetOpen,
        returnFocusRequester = doorFocusRequester
    )

    ListenShelvesManageEntry(
        onClick = { sheetOpen = true },
        modifier = Modifier.focusRequester(doorFocusRequester)
    )

    if (sheetOpen) {
        ListenShelvesSheet(
            blocks = blocks,
            hiddenIds = hiddenIds,
            onSwap = onSwap,
            onHide = onHide,
            onUnhide = onUnhide,
            onRestoreAll = onRestoreAll,
            onDismiss = { sheetOpen = false }
        )
    }
}

/**
 * v1.4 E1 — the shelf-management sheet: every block listed in display order
 * with ↑↓ reorder, hide and per-row restore, plus a restore-all footer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListenShelvesSheet(
    blocks: List<ListenComposer.Block>,
    hiddenIds: Set<ListenComposer.BlockId>,
    onSwap: (above: ListenComposer.BlockId, below: ListenComposer.BlockId) -> Unit,
    onHide: (ListenComposer.BlockId) -> Unit,
    onUnhide: (ListenComposer.BlockId) -> Unit,
    onRestoreAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val headingFocusRequester = remember { FocusRequester() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // fix(accessibility): #371 — the decorative drag handle must not
        // create an extra TalkBack focus stop (same ruling as the library
        // filter sheet).
        dragHandle = { BottomSheetDefaults.DragHandle(modifier = Modifier.clearAndSetSemantics {}) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.accessibilityPane(stringResource(R.string.a11y_listen_shelves_pane))
    ) {
        ListenShelvesSheetContent(
            blocks = blocks,
            hiddenIds = hiddenIds,
            onSwap = onSwap,
            onHide = onHide,
            onUnhide = onUnhide,
            onRestoreAll = onRestoreAll,
            onClose = onDismiss,
            headingFocusRequester = headingFocusRequester,
            includePaneSemantics = false
        )
    }
}

/**
 * The sheet body, extracted so the snapshot harness pins it without hosting
 * a `ModalBottomSheet` window (the library filter sheet's pattern).
 */
@Composable
fun ListenShelvesSheetContent(
    blocks: List<ListenComposer.Block>,
    hiddenIds: Set<ListenComposer.BlockId>,
    onSwap: (above: ListenComposer.BlockId, below: ListenComposer.BlockId) -> Unit,
    onHide: (ListenComposer.BlockId) -> Unit,
    onUnhide: (ListenComposer.BlockId) -> Unit,
    onRestoreAll: () -> Unit,
    onClose: (() -> Unit)? = null,
    headingFocusRequester: FocusRequester? = null,
    includePaneSemantics: Boolean = true
) {
    val localHeadingFocusRequester = remember { FocusRequester() }
    val effectiveHeadingFocusRequester = headingFocusRequester ?: localHeadingFocusRequester
    LaunchedEffect(effectiveHeadingFocusRequester) {
        withFrameNanos { }
        effectiveHeadingFocusRequester.requestFocus()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (includePaneSemantics) {
                    Modifier.accessibilityPane(stringResource(R.string.a11y_listen_shelves_pane))
                } else {
                    Modifier
                }
            )
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 32.dp)
            .testTag("listen_shelves_sheet_content")
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.listen_manage_shelves),
                style = PaperInkType.Heading.Sub,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(effectiveHeadingFocusRequester)
                    .focusable()
                    .semantics { heading() }
                    .testTag("listen_shelves_sheet_heading")
            )
            if (onClose != null) {
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = PaperInkIcons.Close,
                        contentDescription = stringResource(R.string.a11y_listen_shelves_close)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        blocks.forEachIndexed { index, block ->
            val previous = blocks.getOrNull(index - 1)?.id?.takeUnless { it == ListenComposer.BlockId.HERO }
            val next = blocks.getOrNull(index + 1)?.id?.takeUnless { block.id == ListenComposer.BlockId.HERO }
            ListenShelfRow(
                block = block,
                hidden = block.id in hiddenIds,
                canMoveUp = previous != null,
                canMoveDown = next != null,
                onMoveUp = { previous?.let { onSwap(it, block.id) } },
                onMoveDown = { next?.let { onSwap(block.id, it) } },
                onToggleVisibility = { if (block.id in hiddenIds) onUnhide(block.id) else onHide(block.id) }
            )
        }
        // #1858 / AC-5: restore-all is offered only when a composed row is
        // actually hidden. Persisted hidden ids whose shelf no longer composes
        // restore nothing the listener can see, so the button would claim a
        // remedy the sheet cannot show.
        if (blocks.any { it.id in hiddenIds }) {
            TextButton(
                onClick = onRestoreAll,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("listen_shelves_restore_all")
            ) {
                Icon(
                    imageVector = Icons.Outlined.SettingsBackupRestore,
                    contentDescription = null,
                    modifier = Modifier.size(PaperInkIconSizes.Inline)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.listen_shelves_restore_all))
            }
        }
    }
}

/** One sheet row: the block's title (+ reason or «Приховано»), ↑↓ and the hide/show toggle. */
@Composable
private fun ListenShelfRow(
    block: ListenComposer.Block,
    hidden: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleVisibility: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("listen_shelf_row_${block.id.name}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = block.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (hidden) stringResource(R.string.listen_shelves_hidden) else (block.reason ?: ""),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(
            onClick = onMoveUp,
            enabled = canMoveUp,
            modifier = Modifier
                .size(AppDimens.TouchTarget)
                .testTag("listen_shelf_up_${block.id.name}")
        ) {
            Icon(
                imageVector = PaperInkIcons.ArrowUp,
                contentDescription = stringResource(R.string.a11y_listen_shelf_move_up, block.title)
            )
        }
        IconButton(
            onClick = onMoveDown,
            enabled = canMoveDown,
            modifier = Modifier
                .size(AppDimens.TouchTarget)
                .testTag("listen_shelf_down_${block.id.name}")
        ) {
            Icon(
                imageVector = PaperInkIcons.ArrowDown,
                contentDescription = stringResource(R.string.a11y_listen_shelf_move_down, block.title)
            )
        }
        IconButton(
            onClick = onToggleVisibility,
            modifier = Modifier
                .size(AppDimens.TouchTarget)
                .testTag("listen_shelf_toggle_${block.id.name}")
        ) {
            Icon(
                imageVector = if (hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                contentDescription = stringResource(
                    if (hidden) R.string.a11y_listen_shelf_show else R.string.a11y_listen_shelf_hide,
                    block.title
                )
            )
        }
    }
}

/**
 * spec-28 (#191) — one Listen block as a horizontal shelf of compact posters,
 * now on the «Папір і голос» card: 132×198 cover, UI-sans title, 3 dp progress
 * and the «слухаєш» pill. No one-tap play triangle (ADR-0018): the hero is the
 * resume CTA, a poster opens the book page.
 *
 * The reversible «Не цікаво» action stays, but it is NOT a cross over the
 * artwork (the reference design removed that): it is a quiet 32 dp disc inside
 * a 48 dp target (#1703) at the end of the meta line, named after the book for
 * a screen reader, and paired with the «Повернути» snackbar by the tab.
 */
@Composable
fun ListenBlockShelf(
    books: List<LibraryBook>,
    onBookClick: (String) -> Unit,
    onNotInterested: (String) -> Unit,
    // spec-28 (#201): an optional per-book context caption — only the
    // «Далі у серії» shelf passes one (which part is next); every other
    // shelf keeps the bare canonical card.
    captionFor: ((LibraryBook) -> String?)? = null
) {
    PaperInkThemedContent {
        LazyRow(
            contentPadding = PaddingValues(horizontal = ListenPageInset),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.testTag("listen_block_shelf")
        ) {
            // Ключ не має бути порожнім: дві книжки з порожнім id валять список
            // («Key "" was already used»). Індекс гарантує унікальність.
            itemsIndexed(books, key = { index, entry -> entry.book.id.ifBlank { "shelf-$index" } }) { _, entry ->
                val book = entry.book
                val progressDescription = entry.percent
                    .takeIf { it > 0f }
                    ?.let { percent -> stringResource(R.string.a11y_listened_percent, (percent * 100).toInt()) }
                val availability = if (book.isDownloaded || book.sourceUrl.isBlank()) {
                    stringResource(R.string.a11y_available_offline)
                } else {
                    stringResource(R.string.a11y_connection_required)
                }
                val workState = listOfNotNull(progressDescription, availability).joinToString(". ")
                val caption = captionFor?.invoke(entry)
                    ?: entry.totalDurationSeconds
                        .takeIf { it > 0L }
                        ?.let { formatRowDuration(it) }
                        .orEmpty()
                // Unslop audit 2026-11-01 (U16): the shelf now shows the Work's
                // real artwork when it has one, the same shared Coil route the
                // hero uses. A Work without art keeps the paper letter, so the
                // fallback branch does not move.
                val shelfCover: (@Composable () -> Unit)? =
                    if (!book.coverImageUrl.isNullOrBlank()) {
                        {
                            BookCoverImage(
                                book = book,
                                semantics = BookCoverSemantics.Decorative,
                                modifier = Modifier.fillMaxSize(),
                                // A shelf tile states title/author UNDER the
                                // cover, so a typographic fallback would print
                                // the same words twice.
                                typographicFallback = false,
                            )
                        }
                    } else {
                        null
                    }
                PaperInkPosterCard(
                    title = book.title,
                    author = book.displayAuthor,
                    meta = caption,
                    cover = shelfCover,
                    progress = entry.percent,
                    onClick = { onBookClick(book.id) },
                    onNotInterested = { onNotInterested(book.id) },
                    dismissContentDescription = stringResource(
                        R.string.a11y_not_interested_work,
                        book.title
                    ),
                    dismissTestTag = "not_interested_${book.id}",
                    stateDescription = workState,
                    testTag = "compact_book_${book.id}",
                    progressTestTag = "compact_book_progress_${book.id}",
                )
            }
        }
    }
}

/**
 * The big "Продовжити слухати" hero: cover, title, author, current chapter,
 * % progress and remaining time, a large resume button and a small action to
 * open the book page.
 */
@Composable
fun ListenHeroCard(
    book: AudiobookEntity,
    progress: PlaybackProgressEntity,
    cumulativePositionSeconds: Long,
    onResumeClick: () -> Unit,
    onBookClick: () -> Unit,
    isPlaying: Boolean = false,
    onPauseClick: () -> Unit = {},
) {
    val totalSec = book.totalDurationSeconds
    val positionSec = cumulativePositionSeconds.coerceAtLeast(0L)
    // Local imports have no duration metadata: percent/remaining would be
    // meaningless (0/1 -> 100%), so show the cumulative listening time instead.
    val hasDuration = totalSec > 0
    val progressFraction = if (hasDuration) {
        (positionSec.toFloat() / totalSec.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val percent = if (hasDuration) (positionSec.coerceAtMost(totalSec) * 100.0 / totalSec).toInt() else null
    val listenedLabel = if (percent != null) {
        stringResource(R.string.lib_progress_percent, percent)
    } else {
        val elapsed = if (positionSec < 60) {
            stringResource(R.string.listen_elapsed_seconds, positionSec)
        } else {
            formatRemainingTime(positionSec, stringRemainingTimeUnits())
        }
        stringResource(R.string.listen_elapsed, elapsed)
    }

    // #885 (wave 3) — the accessible name of the primary action carries the
    // WORK, not just the verb: a screen reader must not hear the same
    // «Слухати далі» on every hero in the app.
    val actionDescription = stringResource(
        if (isPlaying) R.string.a11y_pause_work else R.string.a11y_resume_work,
        book.title,
    )

    // Use the shelf's Coil path. A corrupt local drawable can crash
    // painterResource (#997), so imports without a URL keep the fallback.
    var accent by remember(book.id, book.coverImageUrl) { mutableStateOf<Color?>(null) }
    val heroCover: (@Composable () -> Unit)? =
        if (!book.coverImageUrl.isNullOrBlank()) {
            {
                BookCoverImage(
                    book = book,
                    semantics = BookCoverSemantics.Decorative,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    onImageLoaded = { accent = extractArtworkAccent(it) },
                    // The hero states title/author below the art; a typographic
                    // fallback there would repeat them (and collide at 200 %).
                    typographicFallback = false,
                )
            }
        } else {
            null
        }

    PaperInkThemedContent {
        PaperInkHeroCard(
            title = book.title,
            author = book.displayAuthor,
            narrator = if (book.narrator.isNotBlank()) {
                stringResource(R.string.book_detail_narrator_label, book.narrator)
            } else {
                ""
            },
            chapterLabel = if (book.totalChapters > 0) {
                stringResource(
                    R.string.listen_chapter_of,
                    progress.currentChapterIndex + 1,
                    book.totalChapters
                )
            } else {
                stringResource(R.string.a11y_chapter_number, progress.currentChapterIndex + 1)
            },
            remainingLabel = if (hasDuration) {
                formatRemainingLocalized((totalSec - positionSec).coerceAtLeast(0L))
            } else {
                ""
            },
            progress = progressFraction.takeIf { hasDuration },
            isPlaying = isPlaying,
            onPlayClick = if (isPlaying) onPauseClick else onResumeClick,
            modifier = Modifier
                .padding(horizontal = ListenPageInset, vertical = PaperInkDimens.SpaceMd)
                .testTag("listen_hero_panel"),
            progressLabel = listenedLabel,
            shortProgressLabel = percent?.let { stringResource(R.string.listen_progress_percent, it) },
            progressDescription = stringResource(R.string.listen_book_progress, listenedLabel),
            onClick = onBookClick,
            playContentDescription = actionDescription,
            cardContentDescription = stringResource(R.string.a11y_open_work, book.title),
            eyebrow = stringResource(R.string.listen_hero_overline),
            eyebrowHeading = true,
            artworkAccent = accent,
            cover = heroCover
        )
    }
}

/** One recently-listened book with its resume progress. */
@Composable
fun RecentlyListenedRow(
    book: AudiobookEntity,
    progress: PlaybackProgressEntity,
    cumulativePositionSeconds: Long,
    onClick: () -> Unit,
    onPlayClick: () -> Unit
) {
    val totalSec = book.totalDurationSeconds
    val positionSec = cumulativePositionSeconds.coerceAtLeast(0L)
    // #1353 — duration-less local imports keep a bare position and no bar.
    val hasDuration = totalSec > 0
    val progressFraction = if (hasDuration) {
        (positionSec.toFloat() / totalSec.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val chapterPosition = stringResource(
        R.string.listen_chapter_position,
        progress.currentChapterIndex + 1,
        MainViewModel.formatTime(positionSec)
    )

    PaperInkThemedContent {
        PaperInkBookRow(
            title = book.title,
            author = book.displayAuthor,
            series = chapterPosition,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 5.dp)
                .testTag("recently_listened_${book.id}"),
            progress = progressFraction.takeIf { hasDuration },
            showDivider = false,
            onClick = onClick,
            onPlayClick = onPlayClick,
            playContentDescription = stringResource(R.string.a11y_play_work, book.title)
        )
    }
}

/**
 * The tab's page inset — the SAME [PaperInkDimens.SpacePage] the tab header and
 * the other roots use (#1724). The hero panel, the shelf `contentPadding` and
 * the «Керувати полицями» door all sit on it; a block heading that starts at
 * x=0 or on another inset is the device regression this seam pins (#1615).
 */
internal val ListenPageInset = PaperInkDimens.SpacePage

/**
 * One shelf heading: the canonical [PaperInkSectionHeader] with [ListenPageInset]
 * applied. The header component deliberately carries no horizontal padding of
 * its own (a shelf owns its inset through `contentPadding`), so the heading
 * takes it here, next to the shelf it heads — and the snapshot test captures
 * THIS composable, not a hand-built copy of it.
 */
@Composable
internal fun ListenBlockHeading(
    title: String,
    subtitle: String?,
    testTag: String,
) {
    PaperInkSectionHeader(
        title = title,
        subtitle = subtitle,
        modifier = Modifier
            .padding(
                start = ListenPageInset,
                end = ListenPageInset,
                top = PaperInkDimens.SpaceLg,
                bottom = PaperInkDimens.SpaceMd,
            )
            .testTag(testTag),
    )
}

@Composable
fun ListenEmptyState(
    onBrowseClick: () -> Unit,
    onImportClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // The fresh install is not an error state: a quiet paper page, one Literata
    // line and the two honest next steps — a circle-less, glyph-less statement
    // of the absence (2026 direction §4, #1766) with ONE primary action and the
    // import path demoted to a quiet text link.
    PaperInkThemedContent {
        EmptyStatePanel(
            title = stringResource(R.string.listen_empty_title),
            body = stringResource(R.string.listen_empty_body),
            modifier = modifier,
            action = {
                // #1775 (unslop U1) — the primary CTA is the shared primitive:
                // one radius (24 dp), one height, the paper primary pair. This
                // screen used to hand-roll a full pill, the fourth form of the
                // same action.
                EmptyStatePrimaryAction(
                    text = stringResource(R.string.profile_view_catalogue),
                    onClick = onBrowseClick,
                    icon = PaperInkIcons.Compass,
                )
            },
            quietAction = {
                // #1766 review — the quiet path is the SAME control on all three
                // surfaces. #1775 gave it its own primitive, so its 16 dp radius
                // and 48 dp target no longer depend on the ambient M3 shape set.
                EmptyStateQuietAction(
                    text = stringResource(R.string.profile_import_from_device),
                    onClick = onImportClick,
                )
            },
        )
    }
}

/** Localized remaining-time label for the hero card (v1.4, ADR-0033). */
@Composable
internal fun formatRemainingLocalized(totalSeconds: Long): String {
    // v1.4: the same bucket logic as the library — the «Залишилося …» phrasing
    // lives in its own listen_remaining_* EN/UK pair (it prefixes, the
    // library's library_remaining wraps). Templates resolve eagerly in this
    // composable body; the units impl does plain formatting.
    val hm = stringResource(R.string.listen_remaining_hm)
    val h = stringResource(R.string.listen_remaining_h)
    val m = stringResource(R.string.listen_remaining_m)
    val single = stringResource(R.string.listen_remaining_less_than_minute)
    return formatRemainingTime(totalSeconds, object : RemainingTimeUnits {
        override fun hoursMinutes(hours: Long, minutes: Long) = String.format(hm, hours, minutes)
        override fun hours(hours: Long) = String.format(h, hours)
        override fun minutes(minutes: Long) = String.format(m, minutes)
        override fun singleMinute() = single
    })
}
