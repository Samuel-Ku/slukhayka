package com.slukhayka.audiobooks.ui.catalog

import com.slukhayka.audiobooks.data.catalog.CatalogAvailabilityPolicy
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.source.SourceSelectionCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class CatalogCardAction { OPEN, PLAY }

data class CatalogCardTarget(
    val workId: String,
    val title: String,
    val author: String = "",
    val narrator: String = "",
    val coverImageUrl: String? = null,
    val preferredEditionId: String? = null,
    val mergeKey: String = "",
    val sources: List<CatalogCardSource> = emptyList(),
    val cardKey: String = workId,
    val fromGlobalSearch: Boolean = false,
    val selectedEditionId: String? = null,
    val seriesTitle: String? = null,
    val recommendationId: String? = null,
    val changingEdition: Boolean = false
)

data class CatalogCardSource(
    val sourceId: String,
    val url: String,
    val editionId: String? = null,
    val streamOnly: Boolean = false
)

/**
 * Keeps automatic Source fallback inside an explicitly known Edition.
 * Legacy browse rows can lack an Edition. Without evidence that two sources
 * share a narration, only the capability-first source participates.
 */
fun editionScopedCatalogSources(
    preferredEditionId: String?,
    sources: List<CatalogCardSource>
): List<CatalogCardSource> {
    if (sources.isEmpty()) return emptyList()
    val selected = preferredEditionId?.takeIf { it.isNotBlank() }
    if (selected != null) {
        sources.filter { it.editionId == selected }.takeIf { it.isNotEmpty() }?.let { return it }
    }
    val assertedEditionIds = sources.mapNotNull { it.editionId?.takeIf(String::isNotBlank) }.distinct()
    return if (assertedEditionIds.size == 1) {
        sources.filter { it.editionId == assertedEditionIds.single() }
    } else {
        listOf(sources.first())
    }
}

enum class CatalogCardFailure {
    EMPTY_SOURCES,

    /** ADR-0037 — every audio Source of the card is refused: intentional, not a failure. */
    AUDIO_REFUSED,
    RESOLVE_FAILED,
    IMPORT_FAILED,
    ACTION_FAILED
}

sealed interface CatalogCardActionState {
    data object Idle : CatalogCardActionState
    data class Checking(val target: CatalogCardTarget, val action: CatalogCardAction) : CatalogCardActionState
    data class Completed(val target: CatalogCardTarget, val action: CatalogCardAction) : CatalogCardActionState
    data class BrowserRequired(
        val target: CatalogCardTarget,
        val action: CatalogCardAction,
        val source: SourceEntity
    ) : CatalogCardActionState
    data class Failed(
        val target: CatalogCardTarget,
        val action: CatalogCardAction,
        val reason: CatalogCardFailure
    ) : CatalogCardActionState
    data class Cancelled(val target: CatalogCardTarget, val action: CatalogCardAction) : CatalogCardActionState
}

/**
 * The application boundary used by [CatalogCardActionCoordinator]. Source
 * ordering stays in [SourceSelectionCoordinator]; this boundary only exposes
 * the side effects that differ between Android production and JVM tests.
 */
interface CatalogCardActionGateway<Book> {
    /** The imported rendition carrying the most relevant Listening State, when present. */
    suspend fun savedBook(target: CatalogCardTarget): Book?
    suspend fun sourceCandidates(target: CatalogCardTarget): List<SourceSelectionCoordinator.SourceCandidate>
    suspend fun sourceCandidates(
        target: CatalogCardTarget,
        savedBook: Book?
    ): List<SourceSelectionCoordinator.SourceCandidate> = sourceCandidates(target)
    suspend fun import(target: CatalogCardTarget, source: SourceEntity): Book?
    fun preparationBudgetMs(source: SourceEntity): Long? = null
    suspend fun open(book: Book): Boolean
    suspend fun prepare(book: Book, source: SourceEntity?): Boolean = true
    suspend fun play(book: Book, source: SourceEntity?): Boolean
    /** Local Edition verdict; implementations must keep this best-effort. */
    suspend fun recordAvailability(book: Book, available: Boolean) = Unit

    /**
     * #469 (spec #462 ID7), generalized by ADR-0037 (spec-49 T2) — the
     * tap-time replacement mapping, reached by the coordinator at exactly one
     * of two doors: right before the browser door of a browser-only card, or
     * once on a card whose every audio Source is refused. The resolver maps
     * the Work (title + author, matched by [MergeKey][com.slukhayka.audiobooks.data.merge.MergeKey])
     * onto a DIRECT source — union/search-cache first, then at most one
     * parallel search volley. Returns the matched direct SourceEntity (only
     * `type`/`url` are consumed — the caller imports it through [import],
     * whose Edition derivation keeps progress when narrators agree), or null
     * when nothing matches and the honest door stays (browser or refusal).
     * Implementations serve a cached verdict without a request (the same TTL
     * discipline as the Edition Availability Assertion), issue at most one
     * request volley per call and never crawl in the background.
     */
    suspend fun crossResolveDirectSource(target: CatalogCardTarget): SourceEntity? = null

    /**
     * #477 — one best-effort direct page fetch of a BROWSER source, reached
     * by the coordinator ONLY right before the browser door (the cross-resolve
     * missed): the page is fetched once through the shared transport and
     * imported through the same MergeKey/upsert door when it carries a
     * non-empty playlist. Challenge/403/empty parse → null and the honest
     * browser door stays; never a hidden WebView. Default null keeps existing
     * gateways unchanged.
     */
    suspend fun importBrowserSourceDirect(target: CatalogCardTarget, source: SourceEntity): Book? = null
}

/**
 * One cancellable Open/Play contract for every catalogue Work card (#453).
 * A generation guard makes even cancellation-ignoring gateways harmless:
 * late results cannot navigate or reach the Player.
 */
class CatalogCardActionCoordinator<Book>(
    private val scope: CoroutineScope,
    private val gateway: CatalogCardActionGateway<Book>,
    private val sourceProbe: SourceSelectionCoordinator.SourceProbe,
    private val clock: SourceSelectionCoordinator.Clock = SourceSelectionCoordinator.DefaultClock,
    private val budgetMs: Long = CatalogAvailabilityPolicy.SOURCE_BUDGET_MS,
    /** ADR-0037 — the listener's Source Audio Refusal, a precondition on every automatic path. */
    private val refusedSourceIds: () -> Set<String> = { emptySet() }
) {
    private val _state = MutableStateFlow<CatalogCardActionState>(CatalogCardActionState.Idle)
    val state: StateFlow<CatalogCardActionState> = _state.asStateFlow()

    private val generation = AtomicLong(0L)
    private var job: Job? = null

    fun start(target: CatalogCardTarget, action: CatalogCardAction) {
        val requestGeneration = generation.incrementAndGet()
        job?.cancel()
        _state.value = CatalogCardActionState.Checking(target, action)
        job = scope.launch {
            try {
                // #469 — the cross-resolve runs at most once per tap (the
                // first time the action reaches the browser door). The null
                // «no match» verdict is memoized too: one action can never
                // issue a second search request.
                var crossResolved = false
                var crossSource: SourceEntity? = null
                suspend fun crossResolveOnce(): SourceEntity? {
                    if (!crossResolved) {
                        crossResolved = true
                        crossSource = try {
                            // A Work match alone cannot prove a selected narration.
                            gateway.crossResolveDirectSource(target)?.takeIf {
                                target.selectedEditionId == null || it.editionId == target.selectedEditionId
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                    return crossSource
                }

                // #477 — the direct page attempt runs at most once per tap,
                // like the cross-resolve above: one action can never issue a
                // second page request.
                var directAttempted = false
                var directBook: Book? = null
                suspend fun directImportOnce(browserSource: SourceEntity): Book? {
                    if (!directAttempted) {
                        directAttempted = true
                        directBook = try {
                            gateway.importBrowserSourceDirect(target, browserSource)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                    return directBook
                }

                val saved = gateway.savedBook(target)
                var lastPlayableBook = saved
                if (!isCurrent(requestGeneration)) return@launch
                if (saved != null) {
                    if (finishAction(requestGeneration, target, action, saved, null)) return@launch
                    if (!isCurrent(requestGeneration)) return@launch
                }

                val resolved = try {
                    gateway.sourceCandidates(target, saved)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failIfCurrent(requestGeneration, target, action, CatalogCardFailure.RESOLVE_FAILED)
                    return@launch
                }
                if (!isCurrent(requestGeneration)) return@launch
                // spec-49 T1 (648) — the refusal filters before every automatic
                // path (ADR-0037, inline rule): a refused-only card reads
                // AUDIO_REFUSED, never a browser door; undo restores the rows
                // with no re-import.
                val refused = refusedSourceIds()
                val candidates = if (refused.isEmpty()) resolved else resolved.filterNot { it.source.type in refused }
                if (candidates.isEmpty()) {
                    if (resolved.isNotEmpty()) {
                        // spec-49 T2 (649) — one replacement-mapping attempt
                        // before the honest refusal: a found direct Source
                        // imports and plays/opens through the ordinary doors.
                        // A miss keeps the T1 refusal; sourceless cards map
                        // nowhere (their watch story is T4). crossResolveOnce
                        // memoizes the single resolver call per tap.
                        val mapped = crossResolveOnce()
                        if (isCurrent(requestGeneration) && mapped != null) {
                            val imported = try {
                                gateway.import(target, mapped)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            if (isCurrent(requestGeneration) && imported != null) {
                                lastPlayableBook = imported
                                if (finishAction(requestGeneration, target, action, imported, mapped)) return@launch
                                if (!isCurrent(requestGeneration)) return@launch
                            }
                        }
                    }
                    if (action == CatalogCardAction.PLAY && lastPlayableBook != null) {
                        runCatching { gateway.recordAvailability(lastPlayableBook, false) }
                    }
                    failIfCurrent(
                        requestGeneration,
                        target,
                        action,
                        if (resolved.isNotEmpty()) CatalogCardFailure.AUDIO_REFUSED else CatalogCardFailure.EMPTY_SOURCES
                    )
                    return@launch
                }
                var lastFailure = CatalogCardFailure.RESOLVE_FAILED

                if (action == CatalogCardAction.PLAY) {
                    val browserFallback = candidates.firstOrNull {
                        it.category == SourceSelectionCoordinator.SourceCategory.BROWSER
                    }
                    val automatic = candidates.filterNot {
                        it.category == SourceSelectionCoordinator.SourceCategory.BROWSER
                    }
                    val preferredEdition = target.preferredEditionId
                        ?.takeIf(String::isNotBlank)
                        ?.takeIf { edition -> automatic.any { it.source.editionId == edition } }
                    val assertedEdition = preferredEdition ?: automatic
                        .mapNotNull { it.source.editionId?.takeIf(String::isNotBlank) }
                        .firstOrNull()
                    val eligible = if (assertedEdition != null) {
                        automatic.filter { it.source.editionId == assertedEdition }
                    } else {
                        // Browse-layer work_sources carry Work provenance only.
                        // Without an asserted Edition, trying a second row could
                        // silently switch narration, so only the ordered leader
                        // participates in this action.
                        automatic.take(1)
                    }.take(CatalogAvailabilityPolicy.MAX_PARALLEL_SOURCES)

                    if (eligible.isNotEmpty()) {
                        val raceEdition = assertedEdition ?: "catalog-single:${eligible.first().source.id}"
                        val byId = eligible.associateBy { it.source.id }
                        val importedBooks = ConcurrentHashMap<String, Book>()
                        val sawImportedBook = AtomicBoolean(false)
                        val raceResult = BoundedEditionPlaybackRace(budgetMs).racePrepared(
                            selectedEditionId = raceEdition,
                            preparationBudgetMs = { raceCandidate ->
                                gateway.preparationBudgetMs(byId.getValue(raceCandidate.sourceId).source)
                                    ?: budgetMs
                            },
                            candidates = eligible.map { candidate ->
                                EditionSourceCandidate(
                                    sourceId = candidate.source.id,
                                    editionId = candidate.source.editionId ?: raceEdition,
                                    url = candidate.source.url
                                )
                            },
                            prepare = { raceCandidate ->
                                val candidate = byId.getValue(raceCandidate.sourceId)
                                val imported = try {
                                    gateway.import(target, candidate.source)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    null
                                } ?: return@racePrepared SourceAttemptVerdict.TEMPORARY_FAILURE
                                if (!isCurrent(requestGeneration)) {
                                    return@racePrepared SourceAttemptVerdict.TEMPORARY_FAILURE
                                }
                                importedBooks[raceCandidate.sourceId] = imported
                                sawImportedBook.set(true)
                                if (gateway.prepare(imported, candidate.source)) {
                                    SourceAttemptVerdict.READY
                                } else {
                                    SourceAttemptVerdict.TEMPORARY_FAILURE
                                }
                            },
                            play = { raceCandidate ->
                                val candidate = byId.getValue(raceCandidate.sourceId)
                                val imported = importedBooks.getValue(raceCandidate.sourceId)
                                if (isCurrent(requestGeneration) && gateway.play(imported, candidate.source)) {
                                    SourceAttemptVerdict.PLAYING
                                } else {
                                    SourceAttemptVerdict.TEMPORARY_FAILURE
                                }
                            }
                        )
                        if (!isCurrent(requestGeneration)) return@launch
                        if (raceResult.verdict == SourceAttemptVerdict.PLAYING) {
                            val winningBook = raceResult.source?.sourceId?.let(importedBooks::get)
                            if (winningBook != null) {
                                recordAvailable(winningBook)
                            }
                            if (!isCurrent(requestGeneration)) return@launch
                            _state.value = CatalogCardActionState.Completed(target, action)
                            return@launch
                        }
                        lastPlayableBook = importedBooks.values.firstOrNull() ?: lastPlayableBook
                        lastFailure = if (sawImportedBook.get()) {
                            CatalogCardFailure.ACTION_FAILED
                        } else {
                            CatalogCardFailure.IMPORT_FAILED
                        }
                    }
                    if (browserFallback != null && isCurrent(requestGeneration)) {
                        // #469 — before the honest browser door, one sluhayua
                        // cross-resolve: a MergeKey match is imported and
                        // played from the direct source, no browser. A failed
                        // attempt still falls through to the browser door.
                        val cross = crossResolveOnce()
                        if (!isCurrent(requestGeneration)) return@launch
                        if (cross != null) {
                            val imported = try {
                                gateway.import(target, cross)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            if (!isCurrent(requestGeneration)) return@launch
                            if (imported != null) {
                                lastPlayableBook = imported
                                if (finishAction(requestGeneration, target, action, imported, cross)) {
                                    return@launch
                                }
                                if (!isCurrent(requestGeneration)) return@launch
                            }
                        }
                        // #477 — the cross-resolve missed: one best-effort
                        // direct page fetch before the honest door. A resolved
                        // page plays from its own source, no browser; a
                        // challenge/empty page falls through to the door.
                        val direct = directImportOnce(browserFallback.source)
                        if (!isCurrent(requestGeneration)) return@launch
                        if (direct != null) {
                            lastPlayableBook = direct
                            if (finishAction(requestGeneration, target, action, direct, browserFallback.source)) {
                                return@launch
                            }
                            if (!isCurrent(requestGeneration)) return@launch
                        }
                        _state.value = CatalogCardActionState.BrowserRequired(
                            target,
                            action,
                            browserFallback.source
                        )
                        return@launch
                    }
                    if (lastPlayableBook != null) {
                        runCatching { gateway.recordAvailability(lastPlayableBook, false) }
                    }
                    failIfCurrent(requestGeneration, target, action, lastFailure)
                    return@launch
                }

                // #470 — the OPEN tap auto-imports: the selected candidate is
                // imported through [CatalogCardActionGateway.import] (the
                // same MergeKey/upsert door PLAY uses — idempotent, never a
                // duplicate Work) BEFORE the book page opens, so one tap puts
                // the book in the library; no separate «Додати» action.
                val remaining = candidates.toMutableList()
                while (remaining.isNotEmpty() && isCurrent(requestGeneration)) {
                    when (val selection = SourceSelectionCoordinator.select(
                        operation = SourceSelectionCoordinator.OperationKind.PLAYBACK,
                        candidates = remaining,
                        probe = sourceProbe,
                        clock = clock,
                        budgetMs = budgetMs
                    )) {
                    is SourceSelectionCoordinator.SelectionResult.Selected -> {
                        if (!isCurrent(requestGeneration)) return@launch
                        val imported = try {
                            gateway.import(target, selection.candidate.source)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        if (!isCurrent(requestGeneration)) return@launch
                        if (imported == null) {
                            lastFailure = CatalogCardFailure.IMPORT_FAILED
                            remaining.remove(selection.candidate)
                        } else {
                            lastPlayableBook = imported
                            val succeeded = finishAction(
                                requestGeneration,
                                target,
                                action,
                                imported,
                                selection.candidate.source
                            )
                            if (succeeded || !isCurrent(requestGeneration)) return@launch
                            lastFailure = CatalogCardFailure.ACTION_FAILED
                            remaining.remove(selection.candidate)
                        }
                    }
                    is SourceSelectionCoordinator.SelectionResult.BrowserRequired -> {
                        if (isCurrent(requestGeneration)) {
                            // #469 — the same cross-resolve before the OPEN
                            // browser door: the matched direct edition is
                            // imported and its details opened instead of the
                            // browser; otherwise the door stays as before.
                            val cross = crossResolveOnce()
                            if (isCurrent(requestGeneration) && cross != null) {
                                val imported = try {
                                    gateway.import(target, cross)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    null
                                }
                                if (!isCurrent(requestGeneration)) return@launch
                                if (imported != null) {
                                    lastPlayableBook = imported
                                    if (finishAction(requestGeneration, target, action, imported, cross)) {
                                        return@launch
                                    }
                                }
                            }
                            // #477 — same best-effort direct page before the
                            // OPEN browser door: a resolved page opens its
                            // details instead of the browser.
                            if (isCurrent(requestGeneration)) {
                                val direct = directImportOnce(selection.candidate.source)
                                if (!isCurrent(requestGeneration)) return@launch
                                if (direct != null) {
                                    lastPlayableBook = direct
                                    if (finishAction(requestGeneration, target, action, direct, selection.candidate.source)) {
                                        return@launch
                                    }
                                    if (!isCurrent(requestGeneration)) return@launch
                                }
                            }
                            if (isCurrent(requestGeneration)) {
                                _state.value = CatalogCardActionState.BrowserRequired(
                                    target,
                                    action,
                                    selection.candidate.source
                                )
                            }
                        }
                        return@launch
                    }
                    SourceSelectionCoordinator.SelectionResult.Unavailable -> {
                        remaining.clear()
                    }
                    }
                }
                if (action == CatalogCardAction.PLAY && lastPlayableBook != null) {
                    runCatching { gateway.recordAvailability(lastPlayableBook, false) }
                }
                failIfCurrent(requestGeneration, target, action, lastFailure)
            } catch (cancelled: CancellationException) {
                // cancel() owns the visible terminal state. A replaced action
                // has already published its own Checking state.
                if (isCurrent(requestGeneration)) {
                    _state.value = CatalogCardActionState.Cancelled(target, action)
                }
            } catch (_: Exception) {
                failIfCurrent(requestGeneration, target, action, CatalogCardFailure.ACTION_FAILED)
            }
        }
    }

    fun cancel() {
        val current = _state.value
        generation.incrementAndGet()
        job?.cancel()
        job = null
        _state.value = when (current) {
            is CatalogCardActionState.Checking -> CatalogCardActionState.Cancelled(current.target, current.action)
            else -> current
        }
    }

    fun clearTerminalState() {
        if (_state.value !is CatalogCardActionState.Checking) _state.value = CatalogCardActionState.Idle
    }

    private suspend fun recordAvailable(book: Book) {
        try {
            gateway.recordAvailability(book, true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A cache write failure cannot undo successful playback.
        }
    }

    private suspend fun finishAction(
        requestGeneration: Long,
        target: CatalogCardTarget,
        action: CatalogCardAction,
        book: Book,
        source: SourceEntity?
    ): Boolean {
        if (!isCurrent(requestGeneration)) return false
        val succeeded = try {
            when (action) {
                CatalogCardAction.OPEN -> gateway.open(book)
                CatalogCardAction.PLAY -> gateway.prepare(book, source) &&
                    isCurrent(requestGeneration) && gateway.play(book, source)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!isCurrent(requestGeneration)) return false
        if (succeeded) {
            if (action == CatalogCardAction.PLAY) {
                recordAvailable(book)
                if (!isCurrent(requestGeneration)) return false
            }
            _state.value = CatalogCardActionState.Completed(target, action)
        }
        return succeeded
    }

    private fun failIfCurrent(
        requestGeneration: Long,
        target: CatalogCardTarget,
        action: CatalogCardAction,
        failure: CatalogCardFailure
    ) {
        if (isCurrent(requestGeneration)) {
            _state.value = CatalogCardActionState.Failed(target, action, failure)
        }
    }

    private fun isCurrent(requestGeneration: Long): Boolean = generation.get() == requestGeneration
}
