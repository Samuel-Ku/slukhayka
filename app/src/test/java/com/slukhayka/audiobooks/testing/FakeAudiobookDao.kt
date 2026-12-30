package com.slukhayka.audiobooks.testing

import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.facets.EditionAvailabilityPolicy
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.BookRow
import com.slukhayka.audiobooks.data.db.BookNameRow
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.ChapterOrderRow
import com.slukhayka.audiobooks.data.db.CorrectionEntity
import com.slukhayka.audiobooks.data.db.PopularityAssertionEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.HiddenReviewerEntity
import com.slukhayka.audiobooks.data.db.RecommendationPreferenceEntity
import com.slukhayka.audiobooks.data.db.LibraryEntryEntity
import com.slukhayka.audiobooks.data.db.ListeningStatEntity
import com.slukhayka.audiobooks.data.db.toBookRow
import com.slukhayka.audiobooks.data.db.PlaybackEventEntity
import com.slukhayka.audiobooks.data.db.PlaybackSessionEntity
import com.slukhayka.audiobooks.data.db.PlaybackFailureEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.SeriesEntity
import com.slukhayka.audiobooks.data.db.SeriesIndexRow
import com.slukhayka.audiobooks.data.db.SeriesMemberEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.EmbeddingVectorEntity
import com.slukhayka.audiobooks.data.db.BookDownloadCount
import com.slukhayka.audiobooks.data.db.TrackPath
import com.slukhayka.audiobooks.data.db.DescriptionRow
import com.slukhayka.audiobooks.data.db.PersonNameRow
import com.slukhayka.audiobooks.data.db.TitleRow
import com.slukhayka.audiobooks.data.db.UniverseEntity
import com.slukhayka.audiobooks.data.db.TombstoneEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkFeedRow
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import com.slukhayka.audiobooks.data.db.WorkSearchFtsEntity
import com.slukhayka.audiobooks.data.db.WorkFacetEntity
import com.slukhayka.audiobooks.data.people.NarratorSummary
import com.slukhayka.audiobooks.data.db.WorkFacetSeriesEntity
import com.slukhayka.audiobooks.data.db.GenreFacetEntity
import com.slukhayka.audiobooks.data.db.WorkGenreEntity
import com.slukhayka.audiobooks.data.db.GenreAssertionEntity
import com.slukhayka.audiobooks.data.db.GenreAssertionStateEntity
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.data.db.EditionFacetEntity
import com.slukhayka.audiobooks.data.db.AuthorFacetEntity
import com.slukhayka.audiobooks.data.db.AuthorAliasEntity
import com.slukhayka.audiobooks.data.db.PersonBookmarkEntity
import com.slukhayka.audiobooks.data.db.FeedSnapshotEntity
import com.slukhayka.audiobooks.data.authors.AuthorSummary
import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory [AudiobookDao] for JVM unit tests (GitHub issue #6).
 *
 * Chosen over `Room.inMemoryDatabaseBuilder` for tests that only need a
 * persistence boundary, not SQL semantics: no Robolectric SQLite native
 * library, no schema migration, no shared singleton state between test classes.
 * DAO-level tests that genuinely need to exercise the `@Query` strings belong
 * on in-memory Room instead.
 *
 * All writes are copy-on-write over [MutableStateFlow], so concurrent access
 * from `Dispatchers.IO` (which `AudioPlayerManager` uses to persist progress) is
 * safe without locking.
 *
 * ADR-0007 mirror: the fake keeps source tracks and editions as first-class
 * state alongside books/chapters/sources/progress.
 */
class FakeAudiobookDao(
    books: List<AudiobookEntity> = emptyList(),
    chapters: List<ChapterEntity> = emptyList()
) : AudiobookDao {
    private companion object {
        val PERSONAL_ORIGINS = setOf("EXPLICIT_SAVE", "EXPLICIT_IMPORT")
    }


    private val popularityState = MutableStateFlow(emptyList<PopularityAssertionEntity>())
    private val booksState = MutableStateFlow(books)
    private val chaptersState = MutableStateFlow(chapters)
    private val tracksState = MutableStateFlow(emptyList<SourceTrackEntity>())
    private val editionsState = MutableStateFlow(emptyList<EditionEntity>())
    private val bookmarksState = MutableStateFlow(emptyList<BookmarkEntity>())
    private val progressState = MutableStateFlow(emptyList<PlaybackProgressEntity>())
    private val sourcesState = MutableStateFlow(emptyList<SourceEntity>())
    private val statsState = MutableStateFlow(emptyList<ListeningStatEntity>())
    // #1173 (T9): the session rows the single recorder keeps.
    private val sessionsState = MutableStateFlow(emptyList<PlaybackSessionEntity>())
    private val failuresState = MutableStateFlow(emptyList<PlaybackFailureEntity>())
    private val eventsState = MutableStateFlow(emptyList<PlaybackEventEntity>())
    private val tombstonesState = MutableStateFlow(emptyList<TombstoneEntity>())
    private val correctionsState = MutableStateFlow(emptyList<CorrectionEntity>())
    // Spec-40 (#281): the local reviewer mute.
    private val hiddenReviewersState = MutableStateFlow(emptyList<HiddenReviewerEntity>())
    private val recommendationPreferencesState = MutableStateFlow(emptyList<RecommendationPreferenceEntity>())
    private val worksState = MutableStateFlow(emptyList<WorkEntity>())
    private val workSourcesState = MutableStateFlow(emptyList<WorkSourceEntity>())
    private val libraryEntriesState = MutableStateFlow(emptyList<LibraryEntryEntity>())
    // Spec-25 (#171): the universe resolution cache.
    private val universesState = MutableStateFlow(emptyList<UniverseEntity>())
    private val seriesState = MutableStateFlow(emptyList<SeriesEntity>())
    private val seriesMembersState = MutableStateFlow(emptyList<SeriesMemberEntity>())
    private val workFacetsState = MutableStateFlow(emptyList<WorkFacetEntity>())
    private val workFacetSeriesState = MutableStateFlow(emptyList<WorkFacetSeriesEntity>())
    private val genreFacetsState = MutableStateFlow(emptyList<GenreFacetEntity>())
    private val workGenresState = MutableStateFlow(emptyList<WorkGenreEntity>())
    private val genreAssertionsState = MutableStateFlow(emptyList<GenreAssertionEntity>())
    private val genreAssertionStatesState = MutableStateFlow(emptyList<GenreAssertionStateEntity>())
    private val editionFacetsState = MutableStateFlow(emptyList<EditionFacetEntity>())
    private val authorFacetsState = MutableStateFlow(emptyList<AuthorFacetEntity>())
    private val authorAliasesState = MutableStateFlow(emptyList<AuthorAliasEntity>())
    private val personBookmarksState = MutableStateFlow(emptyList<PersonBookmarkEntity>())

    /** Snapshot of the recorded playback failures, for assertions. */
    val savedFailures: List<PlaybackFailureEntity> get() = failuresState.value

    /** Snapshot of the persisted playback progress, for assertions. */
    val savedProgress: List<PlaybackProgressEntity> get() = progressState.value

    /** Snapshot of the persisted bookmarks, for assertions. */
    val savedBookmarks: List<BookmarkEntity> get() = bookmarksState.value

    /** Snapshot of the persisted listening statistics, for assertions. */
    val savedListeningStats: List<ListeningStatEntity> get() = statsState.value

    /** Snapshot of the persisted sessions (#1173), for assertions. */
    val savedPlaybackSessions: List<PlaybackSessionEntity> get() = sessionsState.value

    /** Snapshot of the persisted source rows, for assertions. */
    val savedSources: List<SourceEntity> get() = sourcesState.value

    /** Snapshot of the persisted source-track rows, for assertions. */
    val savedTracks: List<SourceTrackEntity> get() = tracksState.value

    /** Snapshot of the persisted edition rows, for assertions. */
    val savedEditions: List<EditionEntity> get() = editionsState.value

    /** Snapshot of the persisted playback events, for assertions. */
    val savedPlaybackEvents: List<PlaybackEventEntity> get() = eventsState.value

    /** Snapshot of the persisted tombstones, for assertions. */
    val savedTombstones: List<TombstoneEntity> get() = tombstonesState.value

    /** Snapshot of the persisted correction memory, for assertions. */
    val savedCorrections: List<CorrectionEntity> get() = correctionsState.value

    /** Snapshot of the persisted person bookmarks, for assertions. */
    val savedPersonBookmarks: List<PersonBookmarkEntity> get() = personBookmarksState.value

    /** Snapshot of the persisted library-entry rows (ADR-0009), for assertions. */
    val savedLibraryEntries: List<LibraryEntryEntity> get() = libraryEntriesState.value

    // --- Audiobooks (ADR-0009: the fake returns the JOINed [BookRow] shape) -

    override fun getPersonalAudiobooks(): Flow<List<BookRow>> =
        // combine, not a snapshot: an entry-only change (save / origin
        // upgrade) must re-emit the personal projection.
        kotlinx.coroutines.flow.combine(booksState, libraryEntriesState) { books, entries ->
            val personal = entries
                .filter { it.origin in PERSONAL_ORIGINS }
                .mapTo(mutableSetOf()) { it.id }
            books.filter { it.id in personal }.sortedBy { it.title }.map { it.toBookRow() }
        }

    override fun getAllAudiobooks(): Flow<List<BookRow>> =
        booksState.map { books -> books.sortedBy { it.title }.map { it.toBookRow() } }

    override suspend fun hasLibraryCopy(workId: String): Boolean =
        booksState.value.any { it.workId == workId }

    override suspend fun getAllAudiobooksOnce(): List<BookRow> = booksState.value.map { it.toBookRow() }

    override suspend fun durationCandidates(legacySeconds: Long, whitespace: String, limit: Int): List<BookRow> =
        booksState.value.asSequence()
            .filter { it.totalDurationSeconds <= 0 || it.totalDurationSeconds == legacySeconds }
            .filter { book -> book.sourceUrl.any { it !in whitespace } }
            .take(limit)
            .map { it.toBookRow() }
            .toList()

    override suspend fun getPlaybackSiblings(mergeKey: String, failedBookId: String): List<BookRow> =
        getAllAudiobooksOnce().filter { it.mergeKey == mergeKey && it.id != failedBookId }

    override suspend fun getResumeCandidates(workId: String, mergeKey: String?): List<BookRow> =
        getAllAudiobooksOnce().filter { it.workId == workId || (mergeKey != null && it.mergeKey == mergeKey) }

    override suspend fun getPersonalAudiobooksOnce(): List<BookRow> {
        val personal = libraryEntriesState.value
            .filter { it.origin in PERSONAL_ORIGINS }
            .mapTo(mutableSetOf()) { it.id }
        return booksState.value.filter { it.id in personal }.sortedBy { it.title }.map { it.toBookRow() }
    }

    override fun getDownloadedAudiobooks(): Flow<List<BookRow>> =
        booksState.map { books -> books.filter { it.isDownloaded }.sortedBy { it.title }.map { it.toBookRow() } }

    override fun getFavoriteAudiobooks(): Flow<List<BookRow>> =
        booksState.map { books -> books.filter { it.isFavorite }.sortedBy { it.title }.map { it.toBookRow() } }

    override suspend fun getAudiobookById(id: String): BookRow? =
        booksState.value.firstOrNull { it.id == id }?.toBookRow()

    override fun observeAudiobookById(id: String): Flow<BookRow?> =
        booksState.map { books -> books.firstOrNull { it.id == id }?.toBookRow() }

    override suspend fun updateBookSourceTree(bookId: String, treeUri: String?) {
        booksState.update { current ->
            current.map { book -> if (book.id == bookId) book.copy(sourceTreeUri = treeUri) else book }
        }
    }

    override suspend fun insertAudiobooks(books: List<AudiobookEntity>) {
        val incomingIds = books.map { it.id }.toSet()
        booksState.update { current -> current.filterNot { it.id in incomingIds } + books }
    }

    override suspend fun updateDownloadState(bookId: String, isDownloaded: Boolean, progress: Float) {
        // ADR-0009: isDownloaded stays on the audiobooks row, downloadProgress
        // belongs to the Library Entry row — the fake mirrors both (the book
        // copy keeps the projection in sync for in-memory reads).
        booksState.update { current ->
            current.map { book ->
                if (book.id == bookId) {
                    // ADR-0009: downloadProgress is an @Ignore projection.
                    book.copy(isDownloaded = isDownloaded).also { it.downloadProgress = progress }
                } else {
                    book
                }
            }
        }
        upsertEntryDownloadProgress(bookId, progress)
    }

    override suspend fun updateBookDownloadState(bookId: String, isDownloaded: Boolean) {
        booksState.update { current ->
            current.map { book -> if (book.id == bookId) book.copy(isDownloaded = isDownloaded) else book }
        }
    }

    override suspend fun upsertEntryDownloadProgress(bookId: String, progress: Float) {
        libraryEntriesState.update { current ->
            val existing = current.firstOrNull { it.id == bookId }
            if (existing != null) {
                current.map { if (it.id == bookId) it.copy(downloadProgress = progress) else it }
            } else {
                current + LibraryEntryEntity(
                    id = bookId, workId = bookId, isFavorite = false,
                    createdAt = System.currentTimeMillis(), downloadProgress = progress
                )
            }
        }
    }

    /** Mirrors the @Transaction: book flag + entry progress + state enum. */
    override suspend fun updateDownloadStateWithState(
        bookId: String,
        isDownloaded: Boolean,
        progress: Float,
        state: String
    ) {
        updateBookDownloadState(bookId, isDownloaded)
        upsertEntryDownloadProgress(bookId, progress)
        updateDownloadStateValue(bookId, state)
        // The JOINed read serves downloadProgress from the entry; the
        // in-memory entity keeps its @Ignore projection in sync (same as
        // updateDownloadState above).
        // NB: mutate in place like updateDownloadStateValue — copy()
        // demonstrably loses @Ignore body vars on this toolchain.
        booksState.update { current ->
            current.forEach { if (it.id == bookId) it.downloadProgress = progress }
            current
        }
    }

    override suspend fun updateDownloadStateValue(bookId: String, state: String) {
        booksState.update { current ->
            current.map { book ->
                if (book.id == bookId) {
                    book.downloadState = state
                    book
                } else book
            }
        }
        libraryEntriesState.update { current ->
            current.map { if (it.id == bookId) it.copy(downloadState = state) else it }
        }
    }

    override suspend fun updateSeriesFieldValues(bookId: String, seriesTitle: String?, seriesUrl: String?, seriesIndex: Int?) {
        // ADR-0009: series persists on the Work row; the book copy keeps the
        // projection in sync for in-memory reads.
        val workId = libraryEntriesState.value.firstOrNull { it.id == bookId }?.workId
        worksState.update { current ->
            current.map {
                if (it.id == workId) it.copy(seriesTitle = seriesTitle, seriesUrl = seriesUrl, seriesIndex = seriesIndex) else it
            }
        }
        booksState.update { current ->
            current.map {
                // ADR-0009: series fields are @Ignore projections.
                if (it.id == bookId) {
                    it.copy().also { b ->
                        b.seriesTitle = seriesTitle
                        b.seriesUrl = seriesUrl
                        b.seriesIndex = seriesIndex
                    }
                } else {
                    it
                }
            }
        }
    }

    override suspend fun getEditionIdForBook(bookId: String): String? =
        editionsState.value.firstOrNull { it.workId == bookId }?.id

    override suspend fun setProgressPreferredSpeed(editionId: String, speed: Float?) {
        progressState.update { current ->
            current.map { if (it.editionId == editionId) it.copy(preferredSpeed = speed) else it }
        }
    }

    override suspend fun updatePreferredSpeed(bookId: String, speed: Float?) {
        // ADR-0009: the preference lives on the Listening State row.
        val editionId = getEditionIdForBook(bookId) ?: return
        setProgressPreferredSpeed(editionId, speed)
    }

    override suspend fun updatePausedAt(bookId: String, pausedAt: Long?) {
        progressState.update { current ->
            current.map { if (it.bookId == bookId) it.copy(lastPausedAtEpochMs = pausedAt) else it }
        }
    }

    override suspend fun setFavorite(bookId: String, isFavorite: Boolean) {
        // ADR-0009: favourite lives on the Library Entry row.
        libraryEntriesState.update { current ->
            val existing = current.firstOrNull { it.id == bookId }
            if (existing != null) {
                current.map { if (it.id == bookId) it.copy(isFavorite = isFavorite) else it }
            } else {
                current + LibraryEntryEntity(
                    id = bookId, workId = bookId, isFavorite = isFavorite,
                    createdAt = System.currentTimeMillis(), downloadProgress = 0f
                )
            }
        }
        booksState.update { current ->
            current.map {
                // ADR-0009: isFavorite is an @Ignore projection.
                if (it.id == bookId) it.copy().also { b -> b.isFavorite = isFavorite } else it
            }
        }
    }

    override suspend fun updateCoverImageUrl(bookId: String, coverUrl: String) {
        booksState.update { current ->
            current.map { if (it.id == bookId) it.copy(coverImageUrl = coverUrl) else it }
        }
    }

    // `SELECT coverImageUrl FROM audiobooks WHERE sourceUrl = :sourceUrl LIMIT 1`
    override suspend fun coverForSourceUrl(sourceUrl: String): String? =
        booksState.value.firstOrNull { it.sourceUrl == sourceUrl }?.coverImageUrl

    override suspend fun resetEntryDownloadProgress(bookId: String) {
        libraryEntriesState.update { current ->
            current.map { if (it.id == bookId) it.copy(downloadProgress = 0f) else it }
        }
    }

    override suspend fun markBookNotDownloaded(bookId: String) {
        updateDownloadState(bookId, isDownloaded = false, progress = 0f)
    }

    // #1163 — the global clear trio (markAllNotDownloaded /
    // clearAllBookDownloadState / resetAllEntryDownloadProgress /
    // clearAllTracksDownloadState) is gone from the DAO: it reset local imports
    // too. The scoped destructive clear goes through
    // OfflineDownloads.clearAllAudioCache, which this fake serves with the
    // per-book methods below.

    // --- Chapters ---------------------------------------------------------

    override fun getChaptersForBook(bookId: String): Flow<List<ChapterEntity>> =
        chaptersState.map { chapters ->
            chapters.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }
        }

    override suspend fun getChaptersListForBook(bookId: String): List<ChapterEntity> =
        chaptersState.value.filter { it.bookId == bookId }.sortedBy { it.chapterIndex }

    override suspend fun getChaptersListForEdition(editionId: String): List<ChapterEntity> =
        chaptersState.value.filter { it.editionId == editionId }.sortedBy { it.chapterIndex }

    override fun getAllChapters(): Flow<List<ChapterEntity>> =
        chaptersState.map { chapters -> chapters.sortedWith(compareBy({ it.bookId }, { it.chapterIndex })) }

    // #528 — the one-shot snapshot the duration repair reads.
    override suspend fun getAllChaptersOnce(): List<ChapterEntity> =
        chaptersState.value.sortedWith(compareBy({ it.bookId }, { it.chapterIndex }))

    // #528 — tracks live under the composite id `$type-$editionId`.
    override suspend fun countDistinctTracksForEdition(editionId: String): Int =
        tracksState.value.filter { it.sourceId.endsWith(editionId) }.map { it.url }.distinct().size

    // Spec-24 T8 (#169): the chapter-duration probe's candidate pool — every
    // book with at least one unknown-duration chapter (0 is the placeholder).
    override suspend fun getBookIdsWithUnknownChapterDurations(): List<String> =
        chaptersState.value.filter { it.durationSeconds <= 0L }.map { it.bookId }.distinct()

    override suspend fun insertChapters(chapters: List<ChapterEntity>) {
        val incomingIds = chapters.map { it.id }.toSet()
        chaptersState.update { current -> current.filterNot { it.id in incomingIds } + chapters }
    }

    override suspend fun updateChapterDuration(chapterId: String, durationSeconds: Long) {
        chaptersState.update { current ->
            current.map { chapter ->
                if (chapter.id == chapterId) chapter.copy(durationSeconds = durationSeconds) else chapter
            }
        }
    }

    override suspend fun updateBookStats(bookId: String, totalChapters: Int, totalDurationSeconds: Long) {
        booksState.update { current ->
            current.map { book ->
                if (book.id == bookId) book.copy(totalChapters = totalChapters, totalDurationSeconds = totalDurationSeconds) else book
            }
        }
    }

    override suspend fun updateBookSourceUrl(bookId: String, url: String) {
        booksState.update { current ->
            current.map { book -> if (book.id == bookId) book.copy(sourceUrl = url) else book }
        }
    }

    override suspend fun updateBookMetadataValues(
        bookId: String,
        author: String?,
        narrator: String?,
        genre: String?,
        rating: Float?
    ) {        booksState.update { current ->
            current.map { book ->
                if (book.id == bookId) {
                    book.copy(
                        author = author ?: book.author,
                        narrator = narrator ?: book.narrator,
                        genre = genre ?: book.genre,
                        rating = rating ?: book.rating
                    )
                } else {
                    book
                }
            }
        }
    }

    // Spec-53 T7 — the listener's explicit correction (display-only).
    override suspend fun correctBookMetadata(
        bookId: String,
        title: String,
        author: String,
        narrator: String
    ) {
        booksState.update { current ->
            current.map { book ->
                if (book.id == bookId) {
                    book.copy(title = title, author = author, narrator = narrator)
                } else {
                    book
                }
            }
        }
    }

    // --- Source tracks (ADR-0007) -----------------------------------------

    override fun getTracksForSource(sourceId: String): Flow<List<SourceTrackEntity>> =
        tracksState.map { tracks ->
            tracks.filter { it.sourceId == sourceId }.sortedBy { it.trackIndex }
        }

    override suspend fun getTracksForSourceSync(sourceId: String): List<SourceTrackEntity> =
        tracksState.value.filter { it.sourceId == sourceId }.sortedBy { it.trackIndex }

    override suspend fun getTrackLocalFilePath(bookId: String, trackId: String): String? {
        val track = tracksState.value.firstOrNull { it.id == trackId } ?: return null
        return track.localFilePath.takeIf {
            sourcesState.value.any { it.id == track.sourceId && it.bookId == bookId }
        }
    }

    override suspend fun bookIdsWithLocalPaths(): List<String> {
        val withPaths = tracksState.value.filter { it.localFilePath != null }.map { it.sourceId }.toSet()
        val books = booksState.value.map { it.id }.toSet()
        return sourcesState.value.filter { it.id in withPaths && it.bookId in books }.map { it.bookId }.distinct()
    }

    override suspend fun trackPathsForBook(bookId: String): List<TrackPath> =
        getTracksForBookSync(bookId).map { TrackPath(it.sourceId, it.localFilePath) }

    override suspend fun getTracksForBookSync(bookId: String): List<SourceTrackEntity> {
        val sourceIds = sourcesState.value.filter { it.bookId == bookId }.map { it.id }.toSet()
        return tracksState.value.filter { it.sourceId in sourceIds }.sortedBy { it.trackIndex }
    }

    override fun getTracksForBook(bookId: String): Flow<List<SourceTrackEntity>> =
        tracksState.map { tracks ->
            val sourceIds = sourcesState.value.filter { it.bookId == bookId }.map { it.id }.toSet()
            tracks.filter { it.sourceId in sourceIds }.sortedBy { it.trackIndex }
        }

    override fun observeBookDownloadCounts(): Flow<List<BookDownloadCount>> =
        combine(tracksState, sourcesState) { tracks, sources ->
            val bookBySource = sources.associate { it.id to it.bookId }
            tracks.groupBy { bookBySource[it.sourceId] }
                .filterKeys { it != null }
                .map { (bookId, bookTracks) ->
                    BookDownloadCount(
                        bookId = bookId!!,
                        total = bookTracks.size,
                        downloaded = bookTracks.count { it.isDownloaded }
                    )
                }
        }

    override suspend fun insertSourceTrackRows(tracks: List<SourceTrackEntity>) {
        val incomingIds = tracks.map { it.id }.toSet()
        tracksState.update { current -> current.filterNot { it.id in incomingIds } + tracks }
    }

    override suspend fun updateTrackDownloadState(trackId: String, isDownloaded: Boolean, filePath: String?) {
        tracksState.update { current ->
            current.map { track ->
                if (track.id == trackId) {
                    track.copy(isDownloaded = isDownloaded, localFilePath = filePath)
                } else {
                    track
                }
            }
        }
    }

    override suspend fun getTrackByContentHash(hash: String): SourceTrackEntity? =
        tracksState.value.firstOrNull { it.contentHash == hash }

    override suspend fun getTrackById(trackId: String): SourceTrackEntity? =
        tracksState.value.firstOrNull { it.id == trackId }

    override suspend fun getAllTrackContentHashes(): List<String> =
        tracksState.value.mapNotNull { it.contentHash }

    // Spec-37 T2 (#251): URL-based reuse + hash bookkeeping — the same
    // projections the real DAO serves.
    override suspend fun getDownloadedTrackByUrl(url: String): SourceTrackEntity? =
        tracksState.value.firstOrNull { it.url == url && it.isDownloaded && it.localFilePath != null }

    override suspend fun updateTrackContentHash(trackId: String, hash: String?) {
        tracksState.update { current ->
            current.map { if (it.id == trackId) it.copy(contentHash = hash) else it }
        }
    }

    override suspend fun getTracksByFilePath(path: String): List<SourceTrackEntity> =
        tracksState.value.filter { it.localFilePath == path && it.isDownloaded }

    override suspend fun clearTrackContentHashesForBook(bookId: String) {
        val sourceIds = sourcesState.value.filter { it.bookId == bookId }.map { it.id }.toSet()
        tracksState.update { current ->
            current.map { tr -> if (tr.sourceId in sourceIds) tr.copy(contentHash = null) else tr }
        }
    }

    override suspend fun clearTracksDownloadStateForBook(bookId: String) {
        val sourceIds = sourcesState.value.filter { it.bookId == bookId }.map { it.id }.toSet()
        tracksState.update { current ->
            current.map { tr -> if (tr.sourceId in sourceIds) tr.copy(isDownloaded = false, localFilePath = null) else tr }
        }
    }

    override suspend fun deleteTracksForBook(bookId: String) {
        val sourceIds = sourcesState.value.filter { it.bookId == bookId }.map { it.id }.toSet()
        tracksState.update { current -> current.filterNot { it.sourceId in sourceIds } }
    }

    override suspend fun deleteTracksForSource(sourceId: String) {
        tracksState.update { current -> current.filterNot { it.sourceId == sourceId } }
    }

    // --- Domain Editions (ADR-0007) ---------------------------------------

    override suspend fun replaceEdition(edition: EditionEntity) {
        editionsState.update { current -> current.filterNot { it.id == edition.id } + edition }
    }

    override suspend fun getEditionById(editionId: String): EditionEntity? =
        editionsState.value.firstOrNull { it.id == editionId }

    override suspend fun getEditionsByIds(editionIds: List<String>): List<EditionEntity> =
        editionsState.value.filter { it.id in editionIds }

    override suspend fun getEditionForWork(bookId: String): EditionEntity? =
        editionsState.value.firstOrNull { it.workId == bookId }
            ?: editionsState.value.firstOrNull { edition -> chaptersState.value.any { it.bookId == bookId && it.editionId == edition.id } || sourcesState.value.any { it.bookId == bookId && it.editionId == edition.id } }

    // Spec-51 (#742): mirror of the DAO probes — the First Language Choice
    // fires only when some rendition exists, and it offers exactly the
    // languages the catalogue holds.
    override suspend fun knownEditionLanguages(): List<String> =
        (editionsState.value.map { it.language } + editionFacetsState.value.mapNotNull { it.language })
            .filter { it.isNotBlank() }
            .distinct()

    override fun observeKnownEditionLanguages(): Flow<List<String>> =
        combine(editionsState, editionFacetsState) { editions, facets ->
            (editions.map { it.language } + facets.mapNotNull { it.language })
                .filter { it.isNotBlank() }
                .distinct()
        }

    override fun observeEditions(): Flow<List<EditionEntity>> = editionsState

    // --- Bookmarks --------------------------------------------------------

    override suspend fun getBookmarkById(bookmarkId: Long): BookmarkEntity? = bookmarksState.value.firstOrNull { it.id == bookmarkId }

    override fun getBookmarksForBook(bookId: String): Flow<List<BookmarkEntity>> =
        bookmarksState.map { bookmarks ->
            bookmarks.filter { it.bookId == bookId }.sortedBy { it.timestampSeconds }
        }

    override suspend fun getBookmarksForBookSync(bookId: String): List<BookmarkEntity> =
        bookmarksState.value.filter { it.bookId == bookId }

    override fun getBookmarksForEdition(editionId: String): Flow<List<BookmarkEntity>> =
        bookmarksState.map { bookmarks ->
            bookmarks.filter { it.editionId == editionId }.sortedBy { it.timestampSeconds }
        }

    override fun getAllBookmarks(): Flow<List<BookmarkEntity>> =
        bookmarksState.map { bookmarks -> bookmarks.sortedByDescending { it.createdAt } }

    override suspend fun insertBookmark(bookmark: BookmarkEntity) {
        bookmarksState.update { current ->
            val assigned = if (bookmark.id == 0L) {
                bookmark.copy(id = (current.maxOfOrNull { it.id } ?: 0L) + 1L)
            } else {
                bookmark
            }
            current.filterNot { it.id == assigned.id } + assigned
        }
    }

    override suspend fun deleteBookmark(bookmarkId: Long) {
        bookmarksState.update { current -> current.filterNot { it.id == bookmarkId } }
    }

    // --- Sources (spec-10 T2; re-parented to editionId in ADR-0007) --------

    override suspend fun findByMergeKey(mergeKey: String): BookRow? =
        booksState.value.firstOrNull { it.mergeKey == mergeKey && it.mergeKey.isNotEmpty() }?.toBookRow()

    // Spec-30 T3 (#218): the coverless library rows with a Work identity.
    override suspend fun getLibraryRowsMissingCovers(limit: Int): List<BookRow> =
        booksState.value
            .filter { it.coverImageUrl.isNullOrBlank() && !it.mergeKey.isNullOrBlank() }
            .sortedBy { it.title }
            .take(limit)
            .map { it.toBookRow() }

    // ADR-0011: the card of a rendition — resolve the edition's owner book.
    override suspend fun findBookByEditionId(editionId: String): BookRow? {
        val bookId = editionsState.value.firstOrNull { it.id == editionId }?.workId ?: return null
        return booksState.value.firstOrNull { it.id == bookId }?.toBookRow()
    }

    override suspend fun findBooksBySourceUrl(sourceUrl: String): List<BookRow> =
        booksState.value.filter { it.sourceUrl == sourceUrl }.map { it.toBookRow() }

    // Wayfinder #42: re-scan diff queries.
    override suspend fun getAudiobooksBySourceTree(treeUri: String): List<BookRow> =
        booksState.value.filter { it.sourceTreeUri == treeUri }.map { it.toBookRow() }

    override suspend fun getImportedSourceTrees(): List<String> =
        booksState.value.mapNotNull { it.sourceTreeUri }
            .filter { it.isNotBlank() }
            .distinct()

    override suspend fun hasAudiobookRow(bookId: String): Boolean =
        booksState.value.any { it.id == bookId }

    override suspend fun updateSourceFingerprint(sourceId: String, fingerprint: String?) {
        sourcesState.update { current ->
            current.map { source ->
                if (source.id == sourceId) source.copy(lastScanFingerprint = fingerprint) else source
            }
        }
    }

    override fun getSourcesForBook(bookId: String): Flow<List<SourceEntity>> =
        sourcesState.map { sources -> sources.filter { it.bookId == bookId }.sortedBy { it.addedAt } }

    override suspend fun getSourceById(sourceId: String): SourceEntity? =
        sourcesState.value.firstOrNull { it.id == sourceId }

    override suspend fun getSourceByUrl(url: String): SourceEntity? =
        sourcesState.value.firstOrNull { it.url == url }

    override suspend fun getSourcesForBookSync(bookId: String): List<SourceEntity> =
        sourcesState.value.filter { it.bookId == bookId }.sortedBy { it.addedAt }

    override suspend fun getSourcesForEditionSync(editionId: String): List<SourceEntity> =
        sourcesState.value.filter { it.editionId == editionId }.sortedBy { it.addedAt }

    override suspend fun getSourcesByTypes(types: List<String>): List<SourceEntity> =
        sourcesState.value.filter { it.type in types }

    override suspend fun insertSources(sources: List<SourceEntity>) {
        val incomingIds = sources.map { it.id }.toSet()
        sourcesState.update { current -> current.filterNot { it.id in incomingIds } + sources }
    }

    override suspend fun deleteSourcesForBook(bookId: String) {
        sourcesState.update { current -> current.filterNot { it.bookId == bookId } }
    }

    override suspend fun deleteSourceById(sourceId: String) {
        sourcesState.update { current -> current.filterNot { it.id == sourceId } }
    }

    override suspend fun deleteWorkSourcesForWorkRaw(workId: String) {
        workSourcesState.update { current -> current.filterNot { it.workId == workId } }
    }

    override suspend fun deleteWorkSourceClaimRaw(id: String) {
        workSourcesState.update { rows -> rows.filterNot { it.id == id } }
    }

    override suspend fun deleteWorkSourceForUrlRaw(workId: String, sourceUrl: String) {
        workSourcesState.update { current -> current.filterNot { it.workId == workId && it.sourceUrl == sourceUrl } }
    }

    override suspend fun deleteWorkSourceTypesForWorksRaw(types: List<String>, workIds: List<String>) {
        workSourcesState.update { current -> current.filterNot { it.sourceId in types && it.workId in workIds } }
    }

    override suspend fun workIdForSourceClaim(id: String): String? =
        workSourcesState.value.firstOrNull { it.id == id }?.workId

    override suspend fun workIdsForSourceTypesPage(types: List<String>, afterWorkId: String, limit: Int): List<String> =
        workSourcesState.value.asSequence().filter { it.sourceId in types && it.workId > afterWorkId }
            .map { it.workId }.distinct().sorted().take(limit).toList()

    override suspend fun getBookIdBySourceId(sourceId: String): String? =
        sourcesState.value.firstOrNull { it.id == sourceId }?.bookId

    // --- Cascade deletion (spec #8 ticket T2) ------------------------------

    override suspend fun deleteChaptersForBook(bookId: String) {
        chaptersState.update { current -> current.filterNot { it.bookId == bookId } }
    }

    override suspend fun deleteBookmarksForBook(bookId: String) {
        bookmarksState.update { current -> current.filterNot { it.bookId == bookId } }
    }

    override suspend fun deletePlaybackProgressForBook(bookId: String) {
        progressState.update { current -> current.filterNot { it.bookId == bookId } }
    }

    override suspend fun deleteChaptersForEdition(editionId: String) {
        chaptersState.update { current -> current.filterNot { it.editionId == editionId } }
    }

    override suspend fun deleteBookmarksForEdition(editionId: String) {
        bookmarksState.update { current -> current.filterNot { it.editionId == editionId } }
    }

    override suspend fun deletePlaybackProgressForEdition(editionId: String) {
        progressState.update { current -> current.filterNot { it.editionId == editionId } }
    }

    // #1101 — the orphan repair. "Resolves to no book" is the whole predicate,
    // so the fake applies exactly that and nothing else.
    override suspend fun deleteOrphanBookmarks(): Int {
        val bookIds = booksState.value.map { it.id }.toSet()
        val before = bookmarksState.value.size
        bookmarksState.update { current -> current.filter { it.bookId in bookIds } }
        return before - bookmarksState.value.size
    }

    override suspend fun deleteOrphanPlaybackProgress(): Int {
        val bookIds = booksState.value.map { it.id }.toSet()
        val before = progressState.value.size
        progressState.update { current -> current.filter { it.bookId in bookIds } }
        return before - progressState.value.size
    }

    override suspend fun deleteOrphanPlaybackEvents(): Int {
        val bookIds = booksState.value.map { it.id }.toSet()
        val before = eventsState.value.size
        eventsState.update { current -> current.filter { it.bookId in bookIds } }
        return before - eventsState.value.size
    }

    override suspend fun countOrphanBookmarks(): Int {
        val bookIds = booksState.value.map { it.id }.toSet()
        return bookmarksState.value.count { it.bookId !in bookIds }
    }

    override suspend fun countOrphanPlaybackProgress(): Int {
        val bookIds = booksState.value.map { it.id }.toSet()
        return progressState.value.count { it.bookId !in bookIds }
    }

    override suspend fun countOrphanPlaybackEvents(): Int {
        val bookIds = booksState.value.map { it.id }.toSet()
        return eventsState.value.count { it.bookId !in bookIds }
    }

    override suspend fun deleteAudiobook(bookId: String) {
        booksState.update { current -> current.filterNot { it.id == bookId } }
    }

    // Spec-27 (#184) BUG-002: the duplicate-Work merge's cleanup — the loser's
    // works row (cascade-removing its original work_sources in the real DAO)
    // and its edition rows (dropped after progress/bookmarks/sources moved).
    override suspend fun deleteWork(workId: String) {
        worksState.update { current -> current.filterNot { it.id == workId } }
        workSourcesState.update { current -> current.filterNot { it.workId == workId } }
    }

    override suspend fun deleteEditionRowsForWork(workId: String) {
        editionsState.update { current -> current.filterNot { it.workId == workId } }
    }

    override suspend fun deleteEditionRowById(editionId: String) {
        editionsState.update { current -> current.filterNot { it.id == editionId } }
    }

    override suspend fun upsertLibraryEntry(
        id: String,
        workId: String,
        isFavorite: Boolean,
        createdAt: Long,
        downloadProgress: Float,
        downloadState: String,
        preserveExistingDownloads: Boolean,
        origin: String
    ) {
        libraryEntriesState.update { current ->
            val existing = current.firstOrNull { it.id == id }
            if (existing != null) {
                // True upsert, mirroring the production SQL: only the link and
                // progress update on an existing row (isFavorite/createdAt
                // never reset on re-sync), and ONLY an incoming personal origin
                // may change the stored origin — an automatic pass never
                // rewrites a row it did not create (ADR-0063 §2/§9).
                current.map {
                    if (it.id != id) it else it.copy(
                        workId = workId,
                        downloadProgress = if (preserveExistingDownloads) it.downloadProgress else downloadProgress,
                        downloadState = if (preserveExistingDownloads) it.downloadState else downloadState,
                        origin = if (origin in PERSONAL_ORIGINS) origin else it.origin
                    )
                }
            } else {
                current + LibraryEntryEntity(
                    id = id, workId = workId, isFavorite = isFavorite,
                    createdAt = createdAt, downloadProgress = downloadProgress,
                    downloadState = downloadState, origin = origin
                )
            }
        }
    }

    override suspend fun deleteLibraryEntry(bookId: String) {
        libraryEntriesState.update { current -> current.filterNot { it.id == bookId } }
    }

    override fun observeLibraryEntries(): Flow<List<LibraryEntryEntity>> = libraryEntriesState

    override suspend fun countLibraryEntries(): Int = libraryEntriesState.value.size

    // --- Playback progress (ADR-0007: keyed by Edition) --------------------

    override fun getPlaybackProgress(bookId: String): Flow<PlaybackProgressEntity?> =
        progressState.map { progress -> progress.filter { it.bookId == bookId }.maxByOrNull { it.lastListenedAt } }

    override fun getPlaybackProgressByEdition(editionId: String): Flow<PlaybackProgressEntity?> =
        progressState.map { progress -> progress.firstOrNull { it.editionId == editionId } }

    override suspend fun getPlaybackProgressSync(bookId: String): PlaybackProgressEntity? =
        progressState.value.filter { it.bookId == bookId }.maxByOrNull { it.lastListenedAt }

    override suspend fun getPlaybackProgressSyncByEdition(editionId: String): PlaybackProgressEntity? =
        progressState.value.firstOrNull { it.editionId == editionId }

    override fun getAllPlaybackProgress(): Flow<List<PlaybackProgressEntity>> =
        progressState.map { progress -> progress.sortedByDescending { it.lastListenedAt } }

    override suspend fun savePlaybackProgress(progress: PlaybackProgressEntity) {
        progressState.update { current ->
            current.filterNot { it.editionId == progress.editionId } + progress
        }
    }

    // --- Listening stats --------------------------------------------------

    override fun getAllListeningStats(): Flow<List<ListeningStatEntity>> =
        statsState.map { stats -> stats.sortedByDescending { it.dateIso } }

    override suspend fun getListeningStatForDate(dateIso: String): ListeningStatEntity? =
        statsState.value.firstOrNull { it.dateIso == dateIso }

    override suspend fun saveListeningStat(stat: ListeningStatEntity) {
        statsState.update { current -> current.filterNot { it.dateIso == stat.dateIso } + stat }
    }

    // --- #1173 (T9) sessions ------------------------------------------------

    override suspend fun insertPlaybackSession(session: PlaybackSessionEntity): Long {
        val id = (sessionsState.value.maxOfOrNull { it.id } ?: 0L) + 1L
        sessionsState.update { current -> current + session.copy(id = id) }
        return id
    }

    override suspend fun updatePlaybackSession(
        id: Long,
        endedAt: Long,
        verifiedMillis: Long,
        offlineMillis: Long,
        castMillis: Long
    ) {
        sessionsState.update { current ->
            current.map { if (it.id == id) it.copy(
                endedAt = endedAt, verifiedMillis = verifiedMillis,
                offlineMillis = offlineMillis, castMillis = castMillis) else it }
        }
    }

    override suspend fun getPlaybackSession(id: Long): PlaybackSessionEntity? =
        sessionsState.value.firstOrNull { it.id == id }

    override suspend fun getAllPlaybackSessions(): List<PlaybackSessionEntity> =
        sessionsState.value.sortedWith(compareBy({ it.startedAt }, { it.id }))

    override suspend fun insertPlaybackFailure(failure: PlaybackFailureEntity) {
        failuresState.update { current -> current + failure }
    }

    override suspend fun getRecentPlaybackFailures(limit: Int): List<PlaybackFailureEntity> =
        failuresState.value.sortedByDescending { it.timestamp }.take(limit)

    override suspend fun deletePlaybackFailure(id: Long) {
        failuresState.update { current -> current.filterNot { it.id == id } }
    }

    // --- Playback events (spec-16; ADR-0007 rows carry sourceKey "") --------

    override suspend fun insertPlaybackEvent(event: PlaybackEventEntity) {
        eventsState.update { current ->
            val assigned = if (event.id == 0L) {
                event.copy(id = (current.maxOfOrNull { it.id } ?: 0L) + 1L)
            } else {
                event
            }
            current + assigned
        }
    }

    override suspend fun getLatestUndoCandidate(bookId: String, sourceKey: String): PlaybackEventEntity? =
        eventsState.value
            .filter { it.bookId == bookId && it.sourceKey == sourceKey &&
                (it.kind == "SEEK" || it.kind == "SOURCE_SWITCH") && it.fromPositionSeconds != null }
            .sortedWith(compareByDescending<PlaybackEventEntity> { it.timestamp }.thenByDescending { it.id })
            .firstOrNull()

    override suspend fun getPlaybackEventsForBookSource(bookId: String, sourceKey: String): List<PlaybackEventEntity> =
        eventsState.value
            .filter { it.bookId == bookId && it.sourceKey == sourceKey }
            .sortedWith(compareByDescending<PlaybackEventEntity> { it.timestamp }.thenByDescending { it.id })

    override suspend fun deletePlaybackEvents(ids: List<Long>) {
        eventsState.update { current -> current.filterNot { it.id in ids } }
    }

    override suspend fun deletePlaybackEventsForBook(bookId: String) {
        eventsState.update { current -> current.filterNot { it.bookId == bookId } }
    }

    // --- Tombstones (wayfinder #55 Q8, stage-2 S1) --------------------------

    override suspend fun insertTombstone(tombstone: TombstoneEntity) {
        tombstonesState.update { current -> current.filterNot { it.bookId == tombstone.bookId } + tombstone }
    }

    override suspend fun getTombstoneBookIds(): List<String> =
        tombstonesState.value.map { it.bookId }

    override suspend fun isBookTombstoned(bookId: String): Boolean =
        tombstonesState.value.any { it.bookId == bookId }

    // ADR-0005 mirror: the catalog insert is a no-op for a tombstoned Work.
    override suspend fun insertCatalogBookIfNotTombstoned(
        id: String,
        title: String,
        author: String,
        narrator: String,
        description: String,
        coverDrawableRes: Int,
        coverImageUrl: String?,
        genre: String,
        sourceUrl: String,
        isDownloaded: Boolean,
        totalDurationSeconds: Long,
        totalChapters: Int,
        rating: Float,
        sourceTreeUri: String?
    ): Long {
        if (tombstonesState.value.any { it.bookId == id }) return 0L
        val book = AudiobookEntity(
            id = id, title = title, author = author, narrator = narrator, description = description,
            coverDrawableRes = coverDrawableRes, coverImageUrl = coverImageUrl, genre = genre,
            sourceUrl = sourceUrl, isDownloaded = isDownloaded,
            totalDurationSeconds = totalDurationSeconds, totalChapters = totalChapters, rating = rating,
            sourceTreeUri = sourceTreeUri
        )
        booksState.update { current -> current.filterNot { it.id == book.id } + book }
        return 1L
    }

    override suspend fun deleteTombstone(bookId: String) {
        tombstonesState.update { current -> current.filterNot { it.bookId == bookId } }
    }

    override suspend fun updateChapterIndex(id: String, index: Int) {
        chaptersState.update { rows -> rows.map { if (it.id == id) it.copy(chapterIndex = index) else it } }
    }
    override suspend fun updateTrackIndex(id: String, index: Int) {
        tracksState.update { rows -> rows.map { if (it.id == id) it.copy(trackIndex = index) else it } }
    }
    override suspend fun updateHealedTrackUrl(id: String, expectedUrl: String, url: String): Int {
        val matched = tracksState.value.any { it.id == id && it.url == expectedUrl }
        tracksState.update { rows -> rows.map { if (it.id == id && it.url == expectedUrl) it.copy(url = url) else it } }
        return if (matched) 1 else 0
    }

    private fun chapterOrderRows(chapters: List<ChapterEntity>, corrections: List<CorrectionEntity>): List<ChapterOrderRow> =
        chapters.sortedWith(compareBy({ it.bookId }, { it.chapterIndex })).map { chapter ->
            ChapterOrderRow(chapter, corrections.filter { it.kind == "FIELD" && it.mergeKey == "chapter-order:${chapter.bookId}" }.maxByOrNull { it.updatedAt }?.value)
        }

    override fun observeChapterOrderRows(): Flow<List<ChapterOrderRow>> =
        kotlinx.coroutines.flow.combine(chaptersState, correctionsState, ::chapterOrderRows)

    override fun observeChapterOrderRowsForBook(bookId: String): Flow<List<ChapterOrderRow>> =
        kotlinx.coroutines.flow.combine(chaptersState, correctionsState) { chapters, corrections ->
            chapterOrderRows(chapters.filter { it.bookId == bookId }, corrections)
        }

    override suspend fun getChapterOrderRows(bookId: String): List<ChapterOrderRow> =
        chapterOrderRows(chaptersState.value.filter { it.bookId == bookId }, correctionsState.value)

    // --- Corrections (wayfinder #54 Q9, stage-2 S1) ------------------------

    override suspend fun upsertCorrection(correction: CorrectionEntity) {
        correctionsState.update { current ->
            current.filterNot { it.mergeKey == correction.mergeKey && it.kind == correction.kind && it.value == correction.value } + correction
        }
    }

    override suspend fun getCorrectionsForMergeKey(mergeKey: String): List<CorrectionEntity> =
        correctionsState.value.filter { it.mergeKey == mergeKey }.sortedByDescending { it.updatedAt }

    override suspend fun getLocalFolderCorrections(): List<CorrectionEntity> =
        correctionsState.value.filter { it.kind == "FIELD" && it.mergeKey.startsWith("local-folder:") }
            .sortedByDescending { it.updatedAt }

    override suspend fun getNeverMatchPairs(mergeKey: String): List<CorrectionEntity> =
        correctionsState.value
            .filter { it.kind == "NEVER_MATCH" && (it.mergeKey == mergeKey || it.value == mergeKey) }
            .sortedByDescending { it.updatedAt }

    override suspend fun deleteCorrection(mergeKey: String, kind: String) {
        correctionsState.update { current -> current.filterNot { it.mergeKey == mergeKey && it.kind == kind } }
    }

    // --- Local reviewer mute (spec-40 #281) ---------------------------------

    override suspend fun hideAuthor(author: HiddenReviewerEntity) {
        hiddenReviewersState.update { current -> current.filterNot { it.authorName == author.authorName } + author }
    }

    override suspend fun unhideAuthor(authorName: String) {
        hiddenReviewersState.update { current -> current.filterNot { it.authorName == authorName } }
    }

    override suspend fun hiddenAuthors(): List<HiddenReviewerEntity> =
        hiddenReviewersState.value.sortedBy { it.authorName }

    override suspend fun upsertRecommendationPreference(preference: RecommendationPreferenceEntity) {
        recommendationPreferencesState.update { current ->
            current.filterNot { it.kind == preference.kind && it.targetKey == preference.targetKey } + preference
        }
    }

    override suspend fun deleteRecommendationPreference(kind: String, targetKey: String) {
        recommendationPreferencesState.update { current ->
            current.filterNot { it.kind == kind && it.targetKey == targetKey }
        }
    }

    override fun observeRecommendationPreferences(): Flow<List<RecommendationPreferenceEntity>> =
        recommendationPreferencesState

    override suspend fun clearRecommendationPreferences() {
        recommendationPreferencesState.value = emptyList()
    }

    // --- Persisted catalogue: Works + Sources (spec-23 T1, ADR-0007) --------

    override suspend fun findWorkByMergeKey(mergeKey: String): WorkEntity? =
        worksState.value.firstOrNull { it.mergeKey == mergeKey && it.mergeKey.isNotEmpty() }

    override suspend fun getWorkById(workId: String): WorkEntity? =
        worksState.value.firstOrNull { it.id == workId }

    override suspend fun upsertWork(work: WorkEntity) {
        worksState.update { current -> current.filterNot { it.id == work.id } + work }
    }

    override suspend fun editionsForAnchor(workId: String): List<EditionEntity> =
        editionsState.value.filter { it.workId == workId }

    override suspend fun reparentWorkSourceEditions(oldId: String, newId: String?) {
        workSourcesState.update { rows -> rows.map { if (it.editionId == oldId) it.copy(editionId = newId) else it } }
    }

    override suspend fun getWorkSourceById(id: String): WorkSourceEntity? =
        workSourcesState.value.firstOrNull { it.id == id }

    override suspend fun getWorkSourcesForCarrier(workId: String, sourceId: String, sourceUrl: String): List<WorkSourceEntity> =
        workSourcesState.value.filter { it.workId == workId && it.sourceId == sourceId && it.sourceUrl == sourceUrl }

    override suspend fun getEditionForDomainWork(editionId: String, workId: String): EditionEntity? =
        editionsState.value.firstOrNull { it.id == editionId }?.takeIf { edition ->
            edition.workId == workId || libraryEntriesState.value.any { it.id == edition.workId && it.workId == workId }
        }

    override suspend fun replaceWorkSource(workSource: WorkSourceEntity) {
        workSourcesState.update { current -> current.filterNot { it.id == workSource.id } + workSource }
    }

    override suspend fun upsertWorkWithSource(work: WorkEntity, workSource: WorkSourceEntity) {
        upsertWork(work)
        upsertWorkSource(workSource)
    }

    override suspend fun safeUpsertWorkSource(workSource: WorkSourceEntity): Boolean {
        if (worksState.value.none { it.id == workSource.workId }) return false
        return try {
            upsertWorkSource(workSource)
            true
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    // --- Пошуковий індекс (#823): in-memory mirror, no SQL semantics --------
    // The write doors above intentionally stay index-free here (the fake
    // covers the persistence boundary, not SQL doors — Room tests prove the
    // write-through). Tests drive these doors directly or via the inherited
    // refreshWorkSearchIndex/ensureWorkSearchBackfilled, which run against
    // the state below.

    private val workSearchState = MutableStateFlow(emptyMap<String, WorkSearchFtsEntity>())

    override suspend fun workSearchRepairIds(afterWorkId: String, limit: Int): List<String> =
        worksState.value.map { it.id }.filter { it > afterWorkId }.sorted().take(limit)

    override suspend fun insertWorkSearchRow(workId: String, title: String, author: String, series: String, narrator: String) {
        workSearchState.update { current -> current + (workId to WorkSearchFtsEntity(workId, title, author, series, narrator)) }
    }

    override suspend fun deleteWorkSearchRows(workId: String): Int {
        val removed = if (workSearchState.value.containsKey(workId)) 1 else 0
        workSearchState.update { current -> current - workId }
        return removed
    }

    override suspend fun matchWorkSearch(match: String, limit: Int, offset: Int): List<String> {
        val tokens = match.split(' ').map { it.trim('"').trimEnd('*') }.filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        return workSearchState.value.values.filter { row ->
            val words = "${row.title} ${row.author} ${row.series} ${row.narrator}".split(' ').filter { it.isNotBlank() }
            tokens.all { token -> words.any { word -> word.startsWith(token) } }
        }.map { it.workId }.drop(offset).take(limit.coerceAtLeast(0))
    }

    override suspend fun exactWorkSearch(title: String, limit: Int): List<String> =
        workSearchState.value.values.filter { it.title == title }.map { it.workId }.take(limit)

    override suspend fun workSearchDocuments(ids: List<String>): List<WorkSearchFtsEntity> =
        ids.mapNotNull { workSearchState.value[it] }

    override suspend fun workSearchCorrectionCandidates(a: String, b: String, c: String, limit: Int, afterRowId: Long): List<com.slukhayka.audiobooks.data.db.WorkSearchCandidateRow> =
        workSearchState.value.values.mapIndexed { index, row ->
            com.slukhayka.audiobooks.data.db.WorkSearchCandidateRow(
                index.toLong() + 1, row.workId, row.title, row.author, row.series,
                row.narrator + " " + workSearchNarrators(row.workId).joinToString(" ")
            )
        }.filter { row ->
            val text = "${row.title} ${row.author} ${row.series} ${row.narrator}"
            listOf(a, b, c).any { text.contains(it.trim('%')) } ||
                workSearchNarrators(row.workId).size > 1
        }.filter { it.rowId > afterRowId }.take(limit)

    override suspend fun workSearchRowCount(): Int = workSearchState.value.size

    override suspend fun missingWorkSearchIds(): List<String> =
        worksState.value.filter { it.mergeKey.isNotBlank() && it.id !in workSearchState.value }.map { it.id }

    override suspend fun workSearchNarrators(workId: String): List<String> =
        (editionsState.value.filter { edition ->
            (libraryEntriesState.value.firstOrNull { it.id == edition.workId }?.workId ?: edition.workId) == workId
        }.map { it.narrator }.filter { it.isNotBlank() } +
            editionFacetsState.value.filter { it.workId == workId }.mapNotNull { it.narratorId?.takeIf(String::isNotBlank) }).distinct()

    override suspend fun firstEditionNarrator(workId: String): String? =
        editionsState.value.firstOrNull { it.workId == workId && it.narrator.isNotBlank() }?.narrator

    override suspend fun firstFacetNarrator(workId: String): String? =
        editionFacetsState.value.firstOrNull { it.workId == workId && !it.narratorId.isNullOrBlank() }?.narratorId

    // --- Spec-25 (#171): the universe resolution cache ---------------------

    override suspend fun upsertUniverse(universe: UniverseEntity) {
        universesState.update { current -> current.filterNot { it.id == universe.id } + universe }
    }

    override suspend fun upsertSeries(series: SeriesEntity) {
        seriesState.update { current -> current.filterNot { it.id == series.id } + series }
    }

    override suspend fun upsertSeriesMember(member: SeriesMemberEntity) {
        seriesMembersState.update { current -> current.filterNot { it.workId == member.workId && it.seriesId == member.seriesId } + member }
    }

    override suspend fun getUniverseById(id: String): UniverseEntity? =
        universesState.value.firstOrNull { it.id == id }

    override suspend fun getSeriesInUniverse(universeId: String): List<SeriesEntity> =
        seriesState.value.filter { it.universeId == universeId }.sortedBy { it.positionInUniverse }

    override suspend fun getAllSeries(): List<SeriesEntity> = seriesState.value

    /** #734 — the fake's owned-only series index mirrors the SQL union. */
    override suspend fun ownedSeriesIndexRows(): List<SeriesIndexRow> {
        val owned = libraryEntriesState.value.map { it.workId }.toSet()
        val fromWorks = worksState.value
            .filter { it.id in owned && !it.seriesTitle.isNullOrBlank() }
            .map { SeriesIndexRow(it.seriesTitle!!, it.seriesUrl) }
        val ownedSeriesIds = seriesMembersState.value.filter { it.workId in owned }.map { it.seriesId }.toSet()
        val fromSeries = seriesState.value
            .filter { it.id in ownedSeriesIds && it.title.isNotBlank() }
            .map { SeriesIndexRow(it.title, it.url) }
        return (fromWorks + fromSeries)
            .distinctBy { it.url ?: it.title }
            .sortedBy { it.title.lowercase() }
    }

    override suspend fun libraryBooksForSeries(title: String): List<BookRow> {
        val seriesIds = seriesState.value.filter { it.title == title }.map { it.id }.toSet()
        val memberWorkIds = seriesMembersState.value.filter { it.seriesId in seriesIds }.map { it.workId }.toSet()
        val matching = worksState.value.filter { it.seriesTitle == title || it.id in memberWorkIds }.associateBy { it.id }
        return booksState.value.mapNotNull { book ->
            val entry = libraryEntriesState.value.firstOrNull { it.id == book.id && it.origin in PERSONAL_ORIGINS } ?: return@mapNotNull null
            val work = matching[entry.workId] ?: return@mapNotNull null
            book.toBookRow().copy(workId = work.id, mergeKey = work.mergeKey, seriesTitle = work.seriesTitle, seriesIndex = work.seriesIndex, seriesUrl = work.seriesUrl)
        }.sortedWith(compareBy({ it.title.lowercase() }, { it.id }))
    }

    override suspend fun mirrorNeighboursForSeries(title: String, requireSource: Boolean): List<WorkEntity> {
        val owned = libraryEntriesState.value.filter { it.origin in PERSONAL_ORIGINS }.map { it.workId }.toSet()
        val seriesIds = seriesState.value.filter { it.title == title }.map { it.id }.toSet()
        val memberWorkIds = seriesMembersState.value.filter { it.seriesId in seriesIds }.map { it.workId }.toSet()
        return worksState.value.filter { (it.seriesTitle == title || it.id in memberWorkIds) && it.id !in owned && (!requireSource || workSourcesState.value.any { source -> source.workId == it.id }) && tombstonesState.value.none { tombstone -> tombstone.bookId == it.id } }
            .sortedWith(compareBy({ it.title.lowercase() }, { it.id }))
    }

    override suspend fun getSeriesMembersForWork(workId: String): List<SeriesMemberEntity> =
        seriesMembersState.value.filter { it.workId == workId }

    override suspend fun getAllSeriesMembers(): List<SeriesMemberEntity> = seriesMembersState.value
    override suspend fun seriesMembersForTitle(title: String): List<SeriesMemberEntity> = seriesMembersState.value.filter { member -> seriesState.value.any { it.id == member.seriesId && it.title == title } }.sortedWith(compareBy<SeriesMemberEntity> { it.position }.thenBy { it.workId }.thenBy { it.seriesId })

    override suspend fun deleteSeriesMembersForWork(workId: String) {
        seriesMembersState.update { current -> current.filterNot { it.workId == workId } }
    }

    /** Snapshot of the cached universes, for assertions. */
    val savedUniverses: List<UniverseEntity> get() = universesState.value

    /** Snapshot of the cached series rows, for assertions. */
    val savedSeries: List<SeriesEntity> get() = seriesState.value

    /** Snapshot of the cached series memberships, for assertions. */
    val savedSeriesMembers: List<SeriesMemberEntity> get() = seriesMembersState.value

    override fun observeWorkSourcesForWork(workId: String): Flow<List<WorkSourceEntity>> =
        workSourcesState.map { list -> list.filter { it.workId == workId }.sortedBy { it.addedAt } }

    override suspend fun getWorkSourcesForWorkSync(workId: String): List<WorkSourceEntity> =
        workSourcesState.value.filter { it.workId == workId }.sortedBy { it.addedAt }

    override suspend fun getWorkSourcesForWorksSync(workIds: List<String>): List<WorkSourceEntity> =
        workSourcesState.value.filter { it.workId in workIds && tombstonesState.value.none { t -> t.bookId == it.workId } }
            .sortedWith(compareBy({ it.workId }, { it.addedAt }))

    override suspend fun getWorkSourcesForUrlsSync(urls: List<String>): List<WorkSourceEntity> =
        workSourcesState.value.filter { it.sourceUrl in urls }.sortedBy { it.addedAt }

    override suspend fun ownedNarratorSearchRows(afterRowId: Long, limit: Int): List<com.slukhayka.audiobooks.data.db.OwnedNarratorSearchRow> =
        editionsState.value.mapIndexedNotNull { index, edition ->
            val entry = libraryEntriesState.value.firstOrNull { it.id == edition.workId }
            if (entry == null || edition.narrator.isBlank()) null else
                com.slukhayka.audiobooks.data.db.OwnedNarratorSearchRow(index.toLong() + 1, entry.workId, edition.narrator)
        }.filter { it.rowId > afterRowId }.take(limit)

    override fun observeWorks(): Flow<List<WorkEntity>> = worksState

    /** #484 — the fake owns no entry facts; the pool honestly has none. */
    override fun observeRefusedOnlyWorkKeys(refused: List<String>): Flow<List<String>> =
        combine(worksState, workSourcesState) { works, sources ->
            val byWork = sources.groupBy { it.workId }
            works.mapNotNull { work ->
                val carriers = byWork[work.id] ?: return@mapNotNull null
                work.mergeKey.ifBlank { work.id }.takeIf { carriers.all { it.sourceId in refused } }
            }.distinct()
        }

    override fun observeWorkFacts(withDescriptions: Boolean): Flow<List<com.slukhayka.audiobooks.data.db.WorkFacts>> =
        kotlinx.coroutines.flow.flowOf(emptyList())

    /** ADR-0041 — the discovery pool: only Works with at least one claim. */
    override fun observeDiscoverableWorks(): Flow<List<WorkEntity>> =
        combine(worksState, workSourcesState) { works, claims ->
            val claimedWorkIds = claims.mapTo(mutableSetOf()) { it.workId }
            works.filter { it.id in claimedWorkIds }
        }

    // Spec-24 T1: the stored-title scrub reads through the same projection
    // the real DAO serves.
    override suspend fun getAllBookTitleRows(): List<TitleRow> =
        booksState.value.map { TitleRow(it.id, it.title, it.author) }

    override suspend fun getAllWorkTitleRows(): List<TitleRow> =
        worksState.value.map { TitleRow(it.id, it.title, it.author) }

    override suspend fun updateBookTitle(id: String, title: String) {
        booksState.update { current -> current.map { if (it.id == id) it.copy(title = title) else it } }
    }

    override suspend fun updateWorkTitle(id: String, title: String) {
        worksState.update { current -> current.map { if (it.id == id) it.copy(title = title) else it } }
    }

    // #264: the stored-description scrub reads through the same projection
    // the real DAO serves.
    override suspend fun getAllBookDescriptionRows(): List<DescriptionRow> =
        booksState.value.map { DescriptionRow(it.id, it.description) }

    override suspend fun updateBookDescriptionValue(id: String, description: String) {
        booksState.update { current -> current.map { if (it.id == id) it.copy(description = description) else it } }
    }

    // #964 follow-up: the stored person-name scrub reads/writes through the
    // same projections and name columns the real DAO serves.
    override suspend fun getAllBookNameRows(): List<BookNameRow> =
        booksState.value.map { BookNameRow(it.id, it.author, it.narrator) }

    override suspend fun getAllWorkAuthorRows(): List<PersonNameRow> =
        worksState.value.map { PersonNameRow(it.id, it.author) }

    override suspend fun getAllEditionNarratorRows(): List<PersonNameRow> =
        editionsState.value.map { PersonNameRow(it.id, it.narrator) }

    override suspend fun updateBookNames(id: String, author: String, narrator: String) {
        booksState.update {
            current -> current.map { if (it.id == id) it.copy(author = author, narrator = narrator) else it }
        }
    }

    override suspend fun updateWorkAuthor(id: String, author: String) {
        worksState.update { current -> current.map { if (it.id == id) it.copy(author = author) else it } }
    }

    override suspend fun updateEditionNarrator(id: String, narrator: String) {
        editionsState.update { current -> current.map { if (it.id == id) it.copy(narrator = narrator) else it } }
    }

    override suspend fun countWorks(): Int = worksState.value.size

    override suspend fun countWorkSources(): Int = workSourcesState.value.size

    override fun pagedWorksFeedRecent(
        genreIds: List<String>, genreActive: Int,
        durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int,
        languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int, hideFinished: Int, catalogLanguages: List<String>, catalogLanguageActive: Int, includeUnknown: Int,
        playableNow: Int, availabilityNowMillis: Long, narratorIds: List<String>, narratorActive: Int, unabridgedOnly: Int, unplayedOnly: Int, sourceIds: List<String>, sourceActive: Int
    ): PagingSource<Int, WorkFeedRow> =
        fakeFeed(genreIds, genreActive, durationBucketIds, durationActive, authorIds, authorActive, languages, langActive, sharedLibraryOnly, hideFinished, catalogLanguages, catalogLanguageActive, includeUnknown, playableNow, availabilityNowMillis, narratorIds, narratorActive, unabridgedOnly, unplayedOnly, sourceIds, sourceActive, sortByTitle = false)

    override fun pagedWorksFeedByTitle(
        genreIds: List<String>, genreActive: Int,
        durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int,
        languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int, hideFinished: Int, catalogLanguages: List<String>, catalogLanguageActive: Int, includeUnknown: Int,
        playableNow: Int, availabilityNowMillis: Long, narratorIds: List<String>, narratorActive: Int, unabridgedOnly: Int, unplayedOnly: Int, sourceIds: List<String>, sourceActive: Int
    ): PagingSource<Int, WorkFeedRow> =
        fakeFeed(genreIds, genreActive, durationBucketIds, durationActive, authorIds, authorActive, languages, langActive, sharedLibraryOnly, hideFinished, catalogLanguages, catalogLanguageActive, includeUnknown, playableNow, availabilityNowMillis, narratorIds, narratorActive, unabridgedOnly, unplayedOnly, sourceIds, sourceActive, sortByTitle = true)

    override fun observeCatalogWorks(): Flow<List<WorkEntity>> = combine(worksState, workSourcesState, tombstonesState) { works, sources, tombstones ->
        works.filter { work -> sources.any { it.workId == work.id } && tombstones.none { it.bookId == work.id } }
    }
    override fun observeCatalogWorkCount(): Flow<Int> = combine(worksState, workSourcesState) { works, sources ->
        works.count { work -> sources.any { it.workId == work.id } && tombstonesState.value.none { it.bookId == work.id } }
    }
    override fun observeCatalogLanguages(): Flow<List<com.slukhayka.audiobooks.data.db.CatalogLanguageOption>> =
        combine(worksState, editionFacetsState, editionsState, workSourcesState) { works, facets, editions, sources ->
            (facets.map { it.workId to it.language.orEmpty() } + editions.map { it.workId to it.language })
                .filter { (workId, language) -> language.isNotBlank() && sources.any { it.workId == workId } }
                .groupBy { it.second }.map { (language, rows) -> com.slukhayka.audiobooks.data.db.CatalogLanguageOption(language, rows.map { it.first }.distinct().size) }.sortedBy { it.code }
        }
    override fun observeWorkGenreFacets(workId: String): Flow<List<GenreFacetOption>> =
        combine(genreFacetsState, workGenresState) { genres, memberships -> genres.filter { genre ->
            memberships.any { it.workId == workId && it.genreId == genre.id }
        }.map { GenreFacetOption(it.id, it.displayName, 1) }.sortedBy { it.label } }
    override fun observeFilteredWorkCount(
        genreIds: List<String>, genreActive: Int, durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int, languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int, hideFinished: Int, catalogLanguages: List<String>, catalogLanguageActive: Int, includeUnknown: Int,
        playableNow: Int, availabilityNowMillis: Long, narratorIds: List<String>, narratorActive: Int, unabridgedOnly: Int, unplayedOnly: Int, sourceIds: List<String>, sourceActive: Int
    ): Flow<Int> = combine(worksState, workSourcesState, workGenresState, editionFacetsState, readthroughs) { _, _, _, _, _ -> Unit }.combine(progressState) { _, _ -> Unit }
        .combine(sourcesState) { _, _ -> Unit }.combine(libraryEntriesState) { _, _ -> Unit }.combine(editionsState) { _, _ -> Unit }.map {
        val page = fakeFeed(genreIds, genreActive, durationBucketIds, durationActive, authorIds, authorActive,
            languages, langActive, sharedLibraryOnly, hideFinished, catalogLanguages, catalogLanguageActive, includeUnknown, playableNow, availabilityNowMillis, narratorIds, narratorActive, unabridgedOnly, unplayedOnly, sourceIds, sourceActive, false)
            .load(PagingSource.LoadParams.Refresh(null, Int.MAX_VALUE, false))
        (page as PagingSource.LoadResult.Page).data.size
    }

    /** In-memory PagingSource over the same state the fake DAO owns. */
    private fun fakeFeed(
        genreIds: List<String>, genreActive: Int,
        durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int,
        languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int,
        hideFinished: Int = 0, catalogLanguages: List<String> = emptyList(), catalogLanguageActive: Int = 0, includeUnknown: Int = 0,
        playableNow: Int, availabilityNowMillis: Long,
        narratorIds: List<String>, narratorActive: Int, unabridgedOnly: Int, unplayedOnly: Int, sourceIds: List<String>, sourceActive: Int, sortByTitle: Boolean
    ): PagingSource<Int, WorkFeedRow> {
        // Spec-45 (#405) T4 (#492): mirrors the real feed SQL — a Work hides
        // only when it carries a known language signal and none is selected;
        // unknown signals ("" / none) are neutral (US17).
        val editionLanguagesOf: (WorkEntity) -> List<String> = { work ->
            editionFacetsState.value.filter { it.workId == work.id }.map { it.language.orEmpty() }
        }
        val knownLanguagesOf: (WorkEntity) -> Set<String> = { work ->
            val facet = editionLanguagesOf(work)
            val edition = booksState.value.firstOrNull { it.workId == work.id }
                ?.let { book -> editionsState.value.filter { it.workId == book.id }.map { it.language } }
                .orEmpty()
            (facet + edition).filter { it.isNotBlank() }.toSet()
        }
        val rows = worksState.value.mapNotNull { work ->
            if (workSourcesState.value.none { it.workId == work.id } || tombstonesState.value.any { it.bookId == work.id }) return@mapNotNull null
            if (sourceActive != 0 && workSourcesState.value.none { it.workId == work.id && it.sourceId in sourceIds }) return@mapNotNull null
            val sourceStrict = sourceActive != 0 && (catalogLanguageActive != 0 || durationActive != 0)
            val narratorEditions = if (narratorActive != 0 || unabridgedOnly != 0 || sourceActive != 0) editionFacetsState.value.filter { facet ->
                facet.workId == work.id && editionMatchesFeedFilter(facet, languages,
                    if (sourceActive != 0 && playableNow == 0 && narratorActive == 0 && unabridgedOnly == 0) 0 else langActive,
                    catalogLanguages, catalogLanguageActive, durationBucketIds, durationActive, includeUnknown, narratorIds, narratorActive, unabridgedOnly, sourceIds, sourceActive)
            } else emptyList()
            if ((narratorActive != 0 || unabridgedOnly != 0 || sourceStrict) && narratorEditions.isEmpty()) {
                val legacyMatch = narratorActive == 0 && unabridgedOnly == 0 && playableNow == 0 && sourceActive != 0 &&
                    editionsState.value.any { edition ->
                        sourceOwnsEdition(work.id, edition.id, sourceIds, sourceActive) &&
                            editionFacetsState.value.none { it.editionId == edition.id } &&
                            (durationActive == 0 || includeUnknown != 0) &&
                            (catalogLanguageActive == 0 || edition.language in catalogLanguages || (includeUnknown != 0 && edition.language.isEmpty()))
                    }
                if (!legacyMatch) return@mapNotNull null
            }
            val playableEdition = if (playableNow != 0) {
                editionFacetsState.value.filter { facet ->
                    facet.workId == work.id && hasSourceAvailability(facet, sourceActive) &&
                        facet.availabilityObservedAtMillis?.let { observedAt ->
                            facet.availabilityTtlSeconds?.let { ttl ->
                                EditionAvailabilityPolicy.isFresh(observedAt, ttl, availabilityNowMillis)
                            }
                        } == true &&
                        editionMatchesFeedFilter(facet, languages, langActive, catalogLanguages,
                            catalogLanguageActive, durationBucketIds, durationActive, includeUnknown, narratorIds, narratorActive, unabridgedOnly, sourceIds, sourceActive)
                }.sortedWith(compareByDescending<EditionFacetEntity> { it.updatedAt }.thenBy { it.editionId })
                    .firstOrNull()
            } else null
            if (playableNow != 0 && playableEdition == null) return@mapNotNull null
            if (catalogLanguageActive != 0 && durationActive != 0) {
                val facets = editionFacetsState.value.filter { it.workId == work.id }
                val matches = facets.any { facet ->
                    (facet.language in catalogLanguages || (includeUnknown != 0 && facet.language.isNullOrBlank())) &&
                        (facet.durationBucketId in durationBucketIds || (includeUnknown != 0 && facet.durationBucketId == null))
                }
                if (!matches && !(includeUnknown != 0 && facets.isEmpty())) return@mapNotNull null
            }
            if (unplayedOnly != 0) {
                val entryIds = libraryEntriesState.value.filter { it.workId == work.id }.map { it.id }.toSet()
                val keys = entryIds + work.id
                val editionIds = editionsState.value.filter { it.workId in keys }.map { it.id }.toSet() +
                    editionFacetsState.value.filter { it.workId == work.id }.map { it.editionId }
                if (progressState.value.any { it.bookId in keys || it.editionId in editionIds } ||
                    readthroughs.value.values.any { it.finishedAt != null &&
                        (it.workId in keys || it.libraryEntryId in entryIds || it.editionId in editionIds) }) return@mapNotNull null
            }
            if (hideFinished != 0 && readthroughs.value.values.any { it.workId == work.id && it.finishedAt != null }) return@mapNotNull null
            if (catalogLanguageActive != 0 && knownLanguagesOf(work).none { it in catalogLanguages } && !(includeUnknown != 0 && knownLanguagesOf(work).isEmpty())) return@mapNotNull null
            if (genreActive != 0 && workGenresState.value.none { it.workId == work.id && it.genreId in genreIds } && !(includeUnknown != 0 && workGenresState.value.none { it.workId == work.id })) {
                return@mapNotNull null
            }
            if (durationActive != 0 && editionFacetsState.value.none { it.workId == work.id && it.durationBucketId in durationBucketIds } && !(includeUnknown != 0 && editionFacetsState.value.none { it.workId == work.id && it.durationBucketId != null })) return@mapNotNull null
            if (authorActive != 0 && workFacetsState.value.none { it.workId == work.id && it.canonicalAuthorId in authorIds }) return@mapNotNull null
            if (langActive != 0) {
                val known = knownLanguagesOf(work)
                val hidden = known.isNotEmpty() && known.none { it in languages }
                if (hidden) return@mapNotNull null
            }
            // #831 AC3 — mirrors the real feed SQL: `0` is INACTIVE, and when
            // active only Works whose Source carries the registered community
            // group's link survive.
            if (sharedLibraryOnly != 0) {
                val fromGroup = workSourcesState.value.any { source ->
                    source.workId == work.id &&
                        source.sourceUrl.lowercase().trimEnd('/') in
                        setOf("https://t.me/slukhayka", "http://t.me/slukhayka", "t.me/slukhayka")
                }
                if (!fromGroup) return@mapNotNull null
            }
            val libraryBook = booksState.value.firstOrNull { it.workId == work.id }
            val libraryGenre = workGenresState.value.firstOrNull { it.workId == work.id }
                ?.let { relation -> genreFacetsState.value.firstOrNull { it.id == relation.genreId }?.displayName }
            // Spec-24 T1: mirrors the real feed SQL — the Work's duration is
            // the linked library copy's Edition total (the Edition owns the
            // listening totals, ADR-0010); null until one exists.
            val durationSeconds = libraryBook?.let { book ->
                editionsState.value.firstOrNull { it.workId == book.id }?.totalDurationSeconds
            }
            val narratorDurations = narratorEditions.filter { facet ->
                playableNow == 0 || (hasSourceAvailability(facet, sourceActive) &&
                    facet.availabilityObservedAtMillis?.let { observed ->
                        facet.availabilityTtlSeconds?.let { ttl ->
                            EditionAvailabilityPolicy.isFresh(observed, ttl, availabilityNowMillis)
                        }
                    } == true)
            }.mapNotNull { facet ->
                facet.durationSeconds ?: editionsState.value.firstOrNull { it.id == facet.editionId }
                    ?.totalDurationSeconds?.takeIf { it > 0L }
            }
            WorkFeedRow(
                workId = work.id,
                mergeKey = work.mergeKey,
                title = work.title,
                author = work.author,
                seriesTitle = work.seriesTitle,
                seriesIndex = work.seriesIndex,
                coverImageUrl = work.coverImageUrl,
                addedAt = work.addedAt,
                sourceCount = workSourcesState.value.count { it.workId == work.id },
                genre = libraryGenre,
                durationSeconds = if (narratorActive != 0 || unabridgedOnly != 0 || sourceActive != 0) narratorDurations.minOrNull() else durationSeconds,
                durationMaxSeconds = if (narratorActive != 0 || unabridgedOnly != 0 || sourceActive != 0) narratorDurations.maxOrNull() else null,
                matchingEditionId = playableEdition?.editionId ?: narratorEditions.sortedWith(compareByDescending<EditionFacetEntity> { it.updatedAt }.thenBy { it.editionId }).firstOrNull()?.editionId
            )
        }
        val sorted = if (sortByTitle) {
            rows.sortedWith(compareBy({ it.title.lowercase() }, { -it.addedAt }))
        } else {
            rows.sortedByDescending { it.addedAt }
        }
        return object : PagingSource<Int, WorkFeedRow>() {
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, WorkFeedRow> {
                val offset = params.key ?: 0
                val page = sorted.drop(offset).take(params.loadSize)
                return LoadResult.Page(
                    data = page,
                    prevKey = if (offset == 0) null else (offset - params.loadSize).coerceAtLeast(0),
                    nextKey = if (offset + page.size < sorted.size) offset + page.size else null
                )
            }

            override fun getRefreshKey(state: PagingState<Int, WorkFeedRow>): Int? = null
        }
    }

    /** Snapshot of the persisted catalogue works, for assertions. */
    val savedWorks: List<WorkEntity> get() = worksState.value

    /** Snapshot of the persisted catalogue work-sources, for assertions. */
    val savedWorkSources: List<WorkSourceEntity> get() = workSourcesState.value

    override suspend fun mergeWorkFacet(workId: String, authorId: String?, updatedAt: Long) {
        val current = workFacetsState.value.firstOrNull { it.workId == workId }
        val merged = WorkFacetEntity(
            workId,
            when {
                current?.canonicalAuthorId == null -> authorId
                authorId != null && updatedAt > current.updatedAt -> authorId
                else -> current.canonicalAuthorId
            },
            maxOf(updatedAt, current?.updatedAt ?: 0)
        )
        workFacetsState.update { rows -> rows.filterNot { it.workId == workId } + merged }
    }

    override suspend fun insertWorkFacetSeries(rows: List<WorkFacetSeriesEntity>) {
        workFacetSeriesState.update { current -> (current + rows).distinctBy { it.workId to it.seriesId } }
    }

    override suspend fun insertGenreFacets(rows: List<GenreFacetEntity>) {
        genreFacetsState.update { current -> current.filterNot { old -> rows.any { it.id == old.id } } + rows }
    }

    override suspend fun insertWorkGenres(rows: List<WorkGenreEntity>) {
        workGenresState.update { current -> (current + rows).distinctBy { Triple(it.workId, it.genreId, it.sourceId) } }
    }

    override suspend fun insertGenreAssertions(rows: List<GenreAssertionEntity>) {
        genreAssertionsState.update { current -> current.filterNot { old -> rows.any { it.id == old.id } } + rows }
    }

    override suspend fun genreSourceState(workId: String, sourceId: String): GenreAssertionStateEntity? =
        genreAssertionStatesState.value.firstOrNull { it.workId == workId && it.sourceId == sourceId }

    override suspend fun deleteWorkGenresForSource(workId: String, sourceId: String) {
        workGenresState.update { rows -> rows.filterNot { it.workId == workId && it.sourceId == sourceId } }
    }

    override suspend fun deleteGenreAssertionsForSource(workId: String, sourceId: String) {
        genreAssertionsState.update { rows -> rows.filterNot { it.workId == workId && it.sourceId == sourceId } }
    }

    override suspend fun deleteEditionFacet(editionId: String) {
        editionFacetsState.update { current -> current.filterNot { it.editionId == editionId } }
    }

    override suspend fun getEditionFacet(editionId: String): EditionFacetEntity? =
        editionFacetsState.value.firstOrNull { it.editionId == editionId }

    override suspend fun upsertGenreAssertionState(row: GenreAssertionStateEntity) {
        genreAssertionStatesState.update { rows -> rows.filterNot { it.workId == row.workId && it.sourceId == row.sourceId } + row }
    }

    override suspend fun mergeEditionFacet(
        editionId: String,
        workId: String,
        narratorId: String?,
        language: String?,
        durationSeconds: Long?,
        durationBucketId: String?,
        chapterCount: Int?,
        isAbridged: Boolean?,
        availabilityAvailable: Boolean?,
        availabilityObservedAtMillis: Long?,
        availabilityTtlSeconds: Long?,
        updatedAt: Long
    ) {
        val current = editionFacetsState.value.firstOrNull { it.editionId == editionId }
        val currentObservedAt = current?.availabilityObservedAtMillis
        val acceptAvailability = availabilityObservedAtMillis != null &&
            (currentObservedAt == null || availabilityObservedAtMillis > currentObservedAt)
        val merged = EditionFacetEntity(
            editionId, workId, narratorId ?: current?.narratorId, language ?: current?.language,
            durationSeconds ?: current?.durationSeconds, durationBucketId ?: current?.durationBucketId,
            chapterCount ?: current?.chapterCount, isAbridged ?: current?.isAbridged,
            if (acceptAvailability) availabilityAvailable else current?.availabilityAvailable,
            if (acceptAvailability) availabilityObservedAtMillis else current?.availabilityObservedAtMillis,
            if (acceptAvailability) availabilityTtlSeconds else current?.availabilityTtlSeconds,
            maxOf(updatedAt, current?.updatedAt ?: 0)
        )
        editionFacetsState.update { rows -> rows.filterNot { it.editionId == editionId } + merged }
    }

    override suspend fun mergeAuthorFacet(id: String, displayName: String, normalizedName: String, updatedAt: Long) {
        authorFacetsState.update { current ->
            val old = current.firstOrNull { it.id == id }
            val merged = if (old == null || updatedAt > old.updatedAt) {
                AuthorFacetEntity(id, displayName, normalizedName, updatedAt)
            } else {
                old
            }
            current.filterNot { it.id == id } + merged
        }
    }

    override suspend fun insertAuthorAliases(rows: List<AuthorAliasEntity>) {
        authorAliasesState.update { current -> (current + rows).distinctBy { Triple(it.authorId, it.normalizedAlias, it.sourceId) } }
    }

    override fun observeAuthorIndex(): Flow<List<AuthorSummary>> =
        combine(authorFacetsState, workFacetsState) { authors, workFacets ->
            authors.mapNotNull { author ->
                val count = workFacets.count { it.canonicalAuthorId == author.id }
                author.takeIf { count > 0 }?.let {
                    AuthorSummary(it.id, it.displayName, it.normalizedName, count)
                }
            }.sortedWith(compareBy(AuthorSummary::normalizedName, AuthorSummary::id))
        }

    /** #736 — the fake's owned-only people index mirrors the SQL EXISTS join. */
    override fun observeLibraryAuthorIndex(): Flow<List<AuthorSummary>> =
        combine(authorFacetsState, workFacetsState, libraryEntriesState) { authors, workFacets, entries ->
            val ownedWorkIds = entries.map { it.workId }.toSet()
            authors.mapNotNull { author ->
                val count = workFacets.count {
                    it.canonicalAuthorId == author.id && it.workId in ownedWorkIds
                }
                author.takeIf { count > 0 }?.let {
                    AuthorSummary(it.id, it.displayName, it.normalizedName, count)
                }
            }.sortedWith(compareBy(AuthorSummary::normalizedName, AuthorSummary::id))
        }

    override suspend fun searchAuthors(
        lowerBound: String,
        upperBound: String,
        limit: Int
    ): List<AuthorSummary> {
        val matchingIds = authorAliasesState.value
            .filter { it.normalizedAlias >= lowerBound && it.normalizedAlias < upperBound }
            .map { it.authorId }
            .toSet()
        return authorFacetsState.value.mapNotNull { author ->
            val count = workFacetsState.value.count { it.canonicalAuthorId == author.id }
            author.takeIf { it.id in matchingIds && count > 0 }?.let {
                AuthorSummary(it.id, it.displayName, it.normalizedName, count)
            }
        }.sortedWith(compareBy(AuthorSummary::normalizedName, AuthorSummary::id)).take(limit)
    }

    /** Test seeding: one Work plus the Edition that names its narrator. */
    fun seedNarratedWork(work: WorkEntity, narrator: String) {
        worksState.update { current -> current.filterNot { it.id == work.id } + work }
        editionsState.update { current ->
            current.filterNot { it.id == "edition-${work.id}" } +
                EditionEntity(id = "edition-${work.id}", workId = work.id, narrator = narrator)
        }
    }

    override suspend fun narrationsForWork(workId: String): List<AudiobookEntity> {
        val ids = libraryEntriesState.value.filter { it.workId == workId }.map { it.id }.toSet()
        return booksState.value.filter { it.id in ids }
            .sortedWith(compareBy({ it.title.lowercase() }, { it.id }))
    }

    override suspend fun worksForNarrator(narrator: String): List<WorkEntity> {
        val ids = editionsState.value
            .filter { it.narrator.equals(narrator, ignoreCase = true) }
            .map { it.workId }
            .toSet()
        return worksState.value.filter { it.id in ids }
            .sortedWith(compareBy(WorkEntity::title, WorkEntity::id))
    }

    override suspend fun worksForAuthor(authorId: String): List<WorkEntity> {
        val ids = workFacetsState.value.filter { it.canonicalAuthorId == authorId }.map { it.workId }.toSet()
        return worksState.value.filter { it.id in ids }.sortedWith(compareBy(WorkEntity::title, WorkEntity::id))
    }

    /** #736 — the owned Work ids of one author. */
    override suspend fun ownedWorkIdsForAuthor(authorId: String): List<String> {
        val owned = libraryEntriesState.value.map { it.workId }.toSet()
        return workFacetsState.value
            .filter { it.canonicalAuthorId == authorId && it.workId in owned }
            .map { it.workId }
            .distinct()
    }

    /** #874 — the fake's owned-work ids for a narrator mirrors the SQL join. */
    override suspend fun ownedWorkIdsForNarrator(narrator: String): List<String> {
        val owned = libraryEntriesState.value.map { it.workId }.toSet()
        return editionsState.value
            .filter { it.narrator.equals(narrator, ignoreCase = true) && it.workId in owned }
            .map { it.workId }
            .distinct()
    }

    /** #736 — the fake's owned-only narrator index mirrors the SQL join. */
    override fun observeLibraryNarrators(): Flow<List<NarratorSummary>> =
        combine(editionsState, libraryEntriesState) { editions, entries ->
            val ownedWorkIds = entries.map { it.workId }.toSet()
            editions
                .filter { it.workId in ownedWorkIds && it.narrator.isNotBlank() }
                .groupBy { it.narrator }
                .map { (narrator, rows) -> NarratorSummary(narrator, rows.map { it.workId }.distinct().size) }
                .sortedBy { it.displayName.lowercase() }
        }

    override suspend fun libraryBooksForNarrator(narrator: String): List<AudiobookEntity> {
        val ownedWorkIds = libraryEntriesState.value.map { it.workId }.toSet()
        val workIds = editionsState.value
            .filter { it.narrator == narrator && it.workId in ownedWorkIds }
            .map { it.workId }
            .toSet()
        return booksState.value
            .filter { it.id in workIds }
            .sortedWith(compareBy({ it.title.lowercase() }, { it.id }))
    }

    override suspend fun authorForWork(workId: String): AuthorSummary? {
        val authorId = workFacetsState.value.firstOrNull { it.workId == workId }?.canonicalAuthorId ?: return null
        val author = authorFacetsState.value.firstOrNull { it.id == authorId } ?: return null
        return AuthorSummary(
            author.id,
            author.displayName,
            author.normalizedName,
            workFacetsState.value.count { it.canonicalAuthorId == authorId }
        )
    }

    override suspend fun worksMissingCanonicalAuthor(limit: Int): List<WorkEntity> {
        val indexed = workFacetsState.value.filter { it.canonicalAuthorId != null }.map { it.workId }.toSet()
        return worksState.value.filterNot { it.id in indexed }.sortedBy(WorkEntity::id).take(limit)
    }

    override fun observeGenreFacetOptions(): Flow<List<GenreFacetOption>> =
        combine(genreFacetsState, workGenresState) { genres, memberships ->
            genres.map { genre ->
                GenreFacetOption(
                    genre.id,
                    genre.displayName,
                    memberships.filter { it.genreId == genre.id }.map { it.workId }.distinct().size
                )
            }.filter { it.workCount > 0 }.sortedWith(compareBy({ it.label.lowercase() }, { it.id }))
        }

    override fun observeCatalogAuthorIndex(): Flow<List<AuthorSummary>> = combine(observeAuthorIndex(), workFacetsState, workSourcesState, tombstonesState) { authors, facets, sources, tombstones ->
        authors.mapNotNull { author ->
            val count = facets.filter { it.canonicalAuthorId == author.id && sources.any { source -> source.workId == it.workId } && tombstones.none { tombstone -> tombstone.bookId == it.workId } }.map { it.workId }.distinct().size
            if (count == 0) null else author.copy(workCount = count)
        }
    }
    override suspend fun catalogueWorksForAuthor(authorId: String): List<WorkEntity> = worksForAuthor(authorId).filter { work ->
        workSourcesState.value.any { it.workId == work.id } && tombstonesState.value.none { it.bookId == work.id }
    }
    override suspend fun narrationsForWorks(workIds: List<String>): List<BookRow> = booksState.value.mapNotNull { book ->
        val entry = libraryEntriesState.value.firstOrNull { it.id == book.id && it.workId in workIds } ?: return@mapNotNull null
        val work = worksState.value.firstOrNull { it.id == entry.workId } ?: return@mapNotNull null
        book.toBookRow().copy(workId = work.id, mergeKey = work.mergeKey)
    }
    override suspend fun catalogIdentityWorks(ids: List<String>): List<WorkEntity> =
        worksState.value.filter { it.id in ids }

    override suspend fun catalogIdentityTombstones(ids: List<String>): List<String> =
        tombstonesState.value.map { it.bookId }.filter { it in ids }

    override suspend fun catalogueWorksByIds(ids: List<String>): List<WorkEntity> = worksState.value.filter { it.id in ids }
    override suspend fun catalogueSourcesByWorkIds(ids: List<String>): List<WorkSourceEntity> = workSourcesState.value.filter { it.workId in ids }
    override suspend fun catalogWorkLookup(keys: List<String>): List<com.slukhayka.audiobooks.data.db.CatalogWorkLookup> =
        worksState.value.flatMap { work ->
            val urls: List<String?> = workSourcesState.value.filter { it.workId == work.id }.map { it.sourceUrl }.ifEmpty { listOf(null) }
            urls.flatMap { url ->
                val entries = libraryEntriesState.value.filter { it.workId == work.id }.map { it.id }.ifEmpty { listOf(null) }
                entries.filter { work.id in keys || work.mergeKey in keys || (url != null && url in keys) || (it != null && it in keys) }.map {
                    com.slukhayka.audiobooks.data.db.CatalogWorkLookup(work.id, work.mergeKey, url, it)
                }
            }
        }.distinct()
    override suspend fun catalogEditionMetadataForKeys(keys: List<String>): List<com.slukhayka.audiobooks.data.db.CatalogEditionMetadata> =
        observeCatalogEditionMetadata().first().filter { it.workId in keys || it.mergeKey in keys }
    override fun observeAvailabilityBoundaries(
        genreIds: List<String>, genreActive: Int, durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int, languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int, hideFinished: Int, catalogLanguages: List<String>, catalogLanguageActive: Int,
        includeUnknown: Int, availabilityNowMillis: Long, narratorIds: List<String>, narratorActive: Int, unabridgedOnly: Int, unplayedOnly: Int, sourceIds: List<String>, sourceActive: Int
    ): Flow<List<Long>> = combine(editionFacetsState, workSourcesState, tombstonesState,
        observeFilteredWorkCount(genreIds, genreActive, durationBucketIds, durationActive, authorIds, authorActive,
            languages, langActive, sharedLibraryOnly, hideFinished, catalogLanguages, catalogLanguageActive,
            includeUnknown, 0, availabilityNowMillis, narratorIds, narratorActive, unabridgedOnly, unplayedOnly, sourceIds, sourceActive)) { facets, sources, tombstones, _ ->
        val eligible = fakeFeed(genreIds, genreActive, durationBucketIds, durationActive, authorIds, authorActive,
            languages, langActive, sharedLibraryOnly, hideFinished, catalogLanguages, catalogLanguageActive,
            includeUnknown, 0, availabilityNowMillis, narratorIds, narratorActive, unabridgedOnly, unplayedOnly, sourceIds, sourceActive, false)
            .load(PagingSource.LoadParams.Refresh(null, Int.MAX_VALUE, false)) as PagingSource.LoadResult.Page
        val workIds = eligible.data.map { it.workId }.toSet()
        facets.filter { facet ->
            facet.workId in workIds && hasSourceAvailability(facet, sourceActive) &&
                sources.any { it.workId == facet.workId } && tombstones.none { it.bookId == facet.workId } &&
                editionMatchesFeedFilter(facet, languages, langActive, catalogLanguages, catalogLanguageActive,
                    durationBucketIds, durationActive, includeUnknown, narratorIds, narratorActive, unabridgedOnly, sourceIds, sourceActive)
        }.flatMap { facet ->
            val observed = facet.availabilityObservedAtMillis
            val ttl = facet.availabilityTtlSeconds
            if (observed != null && ttl != null && observed >= 0L && ttl in 1L..2_592_000L &&
                observed <= Long.MAX_VALUE - ttl * 1_000L) listOf(observed, observed + ttl * 1_000L)
            else emptyList()
        }.filter { it > availabilityNowMillis }.distinct().sorted()
    }

    private fun hasSourceAvailability(facet: EditionFacetEntity, sourceActive: Int): Boolean =
        facet.availabilityAvailable == true && (sourceActive == 0 || (
            workSourcesState.value.filter { it.workId == facet.workId && it.editionId == facet.editionId }
                .map { it.sourceId } + sourcesState.value.filter { it.editionId == facet.editionId }.map { it.type }
            ).distinct().size <= 1)

    private fun sourceOwnsEdition(workId: String, editionId: String, sourceIds: List<String>, sourceActive: Int): Boolean {
        if (sourceActive == 0) return true
        val edition = editionsState.value.firstOrNull { it.id == editionId } ?: return false
        val ownerMatches = edition.workId == workId || libraryEntriesState.value.any { it.id == edition.workId && it.workId == workId }
        return ownerMatches && workSourcesState.value.any { it.workId == workId && it.sourceId in sourceIds &&
            !it.editionEvidenceConflict && it.editionId == editionId }
    }

    private fun editionMatchesFeedFilter(
        facet: EditionFacetEntity, languages: List<String>, langActive: Int,
        catalogLanguages: List<String>, catalogLanguageActive: Int,
        durationBucketIds: List<String>, durationActive: Int, includeUnknown: Int,
        narratorIds: List<String>, narratorActive: Int, unabridgedOnly: Int, sourceIds: List<String>, sourceActive: Int
    ): Boolean {
        val language = facet.language?.takeIf { it.isNotEmpty() }
            ?: editionsState.value.firstOrNull { it.id == facet.editionId }?.language
        return sourceOwnsEdition(facet.workId, facet.editionId, sourceIds, sourceActive) && (unabridgedOnly == 0 || facet.isAbridged == false) &&
            (narratorActive == 0 || (!facet.narratorId.isNullOrEmpty() && facet.narratorId in narratorIds)) &&
            (langActive == 0 || language.isNullOrEmpty() || language in languages) &&
            (catalogLanguageActive == 0 || language in catalogLanguages || (includeUnknown != 0 && language.isNullOrEmpty())) &&
            (durationActive == 0 || facet.durationBucketId in durationBucketIds || (includeUnknown != 0 && facet.durationBucketId == null))
    }
    override fun observeCatalogEditionMetadata(): Flow<List<com.slukhayka.audiobooks.data.db.CatalogEditionMetadata>> =
        combine(worksState, editionFacetsState, editionsState, libraryEntriesState) { works, facets, editions, entries ->
            facets.mapNotNull { facet -> works.firstOrNull { it.id == facet.workId }?.let {
                com.slukhayka.audiobooks.data.db.CatalogEditionMetadata(it.id, it.mergeKey, facet.editionId, facet.language, facet.durationSeconds)
            } } + editions.filter { edition -> facets.none { it.editionId == edition.id } }.mapNotNull { edition ->
                val workId = entries.firstOrNull { it.id == edition.workId }?.workId ?: edition.workId
                works.firstOrNull { it.id == workId }?.let { com.slukhayka.audiobooks.data.db.CatalogEditionMetadata(it.id, it.mergeKey, edition.id, edition.language, edition.totalDurationSeconds.takeIf { seconds -> seconds > 0 }) }
            }
        }
    override fun observeCatalogGenreFacetOptions(): Flow<List<GenreFacetOption>> =
        combine(genreFacetsState, workGenresState, workSourcesState) { genres, memberships, sources ->
            genres.mapNotNull { genre ->
                val count = memberships.filter { it.genreId == genre.id && sources.any { source -> source.workId == it.workId } }.map { it.workId }.distinct().size
                if (count == 0) null else GenreFacetOption(genre.id, genre.displayName, count)
            }.sortedBy { it.label }
        }
    override fun observeCatalogWorkSources(): Flow<List<WorkSourceEntity>> = workSourcesState
    override fun observeCatalogGenreMemberships(): Flow<List<com.slukhayka.audiobooks.data.db.CatalogGenreMembership>> = combine(worksState, workGenresState, genreFacetsState, workSourcesState) { works, memberships, genres, sources ->
        memberships.mapNotNull { member ->
            val work = works.firstOrNull { it.id == member.workId && sources.any { source -> source.workId == it.id } }
            val genre = genres.firstOrNull { it.id == member.genreId }
            if (work == null || genre == null || tombstonesState.value.any { it.bookId == work.id }) null
            else com.slukhayka.audiobooks.data.db.CatalogGenreMembership(work.id,work.mergeKey,genre.displayName)
        }
    }
    override suspend fun catalogGenresForKeys(keys: List<String>): List<com.slukhayka.audiobooks.data.db.CatalogGenreMembership> =
        worksState.value.filter { it.id in keys || it.mergeKey in keys }.flatMap { work ->
            workGenresState.value.filter { it.workId == work.id }.mapNotNull { member ->
                genreFacetsState.value.firstOrNull { it.id == member.genreId }?.let {
                    com.slukhayka.audiobooks.data.db.CatalogGenreMembership(work.id, work.mergeKey, it.displayName)
                }
            }
        }.distinct()

    override suspend fun genreAssertionsForWork(workId: String): List<GenreAssertionEntity> =
        genreAssertionsState.value.filter { it.workId == workId }.sortedBy { it.id }

    override fun observeGenreAssertionsForWork(workId: String): Flow<List<GenreAssertionEntity>> =
        genreAssertionsState.map { rows -> rows.filter { it.workId == workId }.sortedWith(
            compareByDescending<GenreAssertionEntity> { it.observedAt }.thenBy { it.sourceId }
                .thenBy { it.assertionId }.thenBy { it.id }
        ) }

    // --- Person Bookmarks (#399) ------------------------------------------

    override fun getPersonBookmarksByKind(kind: String): Flow<List<PersonBookmarkEntity>> =
        personBookmarksState.map { bookmarks ->
            bookmarks.filter { it.kind == kind }.sortedByDescending { it.createdAt }
        }

    override fun getAllPersonBookmarks(): Flow<List<PersonBookmarkEntity>> =
        personBookmarksState.map { bookmarks -> bookmarks.sortedByDescending { it.createdAt } }

    override suspend fun getPersonBookmark(kind: String, id: String): PersonBookmarkEntity? =
        personBookmarksState.value.firstOrNull { it.kind == kind && it.id == id }

    override fun observePersonBookmark(kind: String, id: String): Flow<PersonBookmarkEntity?> =
        personBookmarksState.map { bookmarks -> bookmarks.firstOrNull { it.kind == kind && it.id == id } }

    override suspend fun upsertPersonBookmark(bookmark: PersonBookmarkEntity) {
        personBookmarksState.update { current ->
            current.filterNot { it.kind == bookmark.kind && it.id == bookmark.id } + bookmark
        }
    }

    override suspend fun deletePersonBookmark(kind: String, id: String) {
        personBookmarksState.update { current -> current.filterNot { it.kind == kind && it.id == id } }
    }

    override suspend fun updatePersonBookmarkNotifyEnabled(kind: String, id: String, enabled: Boolean, updatedAt: Long) {
        personBookmarksState.update { current ->
            current.map { if (it.kind == kind && it.id == id) it.copy(notifyEnabled = enabled, updatedAt = updatedAt) else it }
        }
    }

    override suspend fun updatePersonBookmarkLastSeen(kind: String, id: String, lastSeenAt: Long, updatedAt: Long) {
        personBookmarksState.update { current ->
            current.map { if (it.kind == kind && it.id == id) it.copy(lastSeenAt = lastSeenAt, updatedAt = updatedAt) else it }
        }
    }

    override suspend fun updatePersonBookmarkLastNotified(kind: String, id: String, lastNotifiedAt: Long, lastNotifiedCount: Int) {
        personBookmarksState.update { current ->
            current.map { if (it.kind == kind && it.id == id) it.copy(lastNotifiedAt = lastNotifiedAt, lastNotifiedCount = lastNotifiedCount, updatedAt = lastNotifiedAt) else it }
        }
    }

    // --- Feed snapshots (spec #462 ID6, #467) ------------------------------

    private val feedSnapshotsState = MutableStateFlow(emptyList<FeedSnapshotEntity>())

    override suspend fun upsertFeedSnapshot(snapshot: FeedSnapshotEntity) {
        feedSnapshotsState.update { current ->
            current.filterNot {
                it.sourceId == snapshot.sourceId && it.feedKey == snapshot.feedKey && it.pageCursor == snapshot.pageCursor
            } + snapshot
        }
    }

    override suspend fun getFeedSnapshot(sourceId: String, feedKey: String, pageCursor: String): FeedSnapshotEntity? =
        feedSnapshotsState.value.firstOrNull {
            it.sourceId == sourceId && it.feedKey == feedKey && it.pageCursor == pageCursor
        }

    override suspend fun getFeedSnapshots(sourceId: String, feedKey: String): List<FeedSnapshotEntity> =
        feedSnapshotsState.value
            .filter { it.sourceId == sourceId && it.feedKey == feedKey }
            .sortedBy { it.pageCursor }

    override fun observeCollectiveSourceSnapshots(sourceIds: List<String>): Flow<List<FeedSnapshotEntity>> =
        feedSnapshotsState.map { rows -> rows.filter {
            it.pageCursor.isEmpty() && it.sourceId in sourceIds && it.feedKey.startsWith("collective-")
        }.sortedWith(compareBy<FeedSnapshotEntity> { it.sourceId }.thenBy { it.feedKey }) }

    override suspend fun getCollectiveSourceSnapshots(sourceId: String): List<FeedSnapshotEntity> =
        feedSnapshotsState.value.filter {
            it.pageCursor.isEmpty() && it.sourceId == sourceId && it.feedKey.startsWith("collective-")
        }.sortedBy { it.feedKey }

    override suspend fun clearFeedSnapshots(sourceId: String, feedKey: String) {
        feedSnapshotsState.update { current ->
            current.filterNot { it.sourceId == sourceId && it.feedKey == feedKey }
        }
    }

    override suspend fun upsertPopularityAssertions(assertions: List<PopularityAssertionEntity>) {
        popularityState.update { current ->
            (current.associateBy { it.id } + assertions.associateBy { it.id }).values.toList()
        }
    }

    override suspend fun popularityAssertions(kind: String): List<PopularityAssertionEntity> =
        popularityState.value.filter { it.kind == kind }

    // --- Embedding vectors (#482) -------------------------------------------

    private val embeddingVectorsState = MutableStateFlow(emptyList<EmbeddingVectorEntity>())

    override suspend fun embeddingVectors(workIds: List<String>): List<EmbeddingVectorEntity> =
        embeddingVectorsState.value.filter { it.workId in workIds }

    override suspend fun allEmbeddingVectors(): List<EmbeddingVectorEntity> = embeddingVectorsState.value

    override suspend fun upsertEmbeddingVectors(rows: List<EmbeddingVectorEntity>) {
        val byId = rows.associateBy { it.workId }
        embeddingVectorsState.update { current -> current.filterNot { it.workId in byId.keys } + rows }
    }

    // Spec-53 T3 (#710) — the persistent submission states, in-memory.
    val submissionStates = LinkedHashMap<String, com.slukhayka.audiobooks.data.db.SubmissionStateEntity>()

    override suspend fun upsertSubmissionState(row: com.slukhayka.audiobooks.data.db.SubmissionStateEntity) {
        submissionStates[row.sourceId] = row
    }

    override suspend fun submissionStateBySourceId(
        sourceId: String
    ): com.slukhayka.audiobooks.data.db.SubmissionStateEntity? = submissionStates[sourceId]

    override suspend fun submissionStateByBookId(
        bookId: String
    ): com.slukhayka.audiobooks.data.db.SubmissionStateEntity? =
        submissionStates.values.filter { it.bookId == bookId }.maxByOrNull { it.updatedAt }

    override suspend fun awaitingSubmissionStates(): List<com.slukhayka.audiobooks.data.db.SubmissionStateEntity> =
        submissionStates.values.filter { it.state == "AWAITING_PLAY" }

    override suspend fun submissionStatesByState(
        state: String
    ): List<com.slukhayka.audiobooks.data.db.SubmissionStateEntity> =
        submissionStates.values.filter { it.state == state }

    /** #837 — the rows a book card's honest submission badge derives from. */
    override suspend fun badgeSubmissionStates(): List<com.slukhayka.audiobooks.data.db.SubmissionStateEntity> =
        submissionStates.values.filter {
            it.state in setOf("PENDING_MODERATION", "PUBLISHED", "REFUSED")
        }

    // ADR-0046 / #863 — the Readthrough carrier.
    private val readthroughs = MutableStateFlow(emptyMap<String, com.slukhayka.audiobooks.data.db.ReadthroughEntity>())

    override suspend fun upsertReadthrough(entity: com.slukhayka.audiobooks.data.db.ReadthroughEntity) {
        readthroughs.update { it + (entity.id to entity) }
    }

    override suspend fun readthroughsForWork(
        workId: String
    ): List<com.slukhayka.audiobooks.data.db.ReadthroughEntity> =
        readthroughs.value.values.filter { it.workId == workId }.sortedByDescending { it.startedAt }

    override suspend fun readthroughsForEntry(
        libraryEntryId: String
    ): List<com.slukhayka.audiobooks.data.db.ReadthroughEntity> =
        readthroughs.value.values.filter { it.libraryEntryId == libraryEntryId }.sortedByDescending { it.startedAt }

    override suspend fun readthroughById(
        id: String
    ): com.slukhayka.audiobooks.data.db.ReadthroughEntity? = readthroughs.value[id]

    override suspend fun allReadthroughs(): List<com.slukhayka.audiobooks.data.db.ReadthroughEntity> =
        readthroughs.value.values.toList()

    /**
     * #1469 — mirrors the DAO's `SELECT DISTINCT workId … WHERE finishedAt IS
     * NOT NULL`: the state is read through [map], not snapshotted, so a pass
     * finished during a test moves the «Прослухані» shelf in the same run.
     */
    override fun observeFinishedWorkIds(): Flow<List<String>> =
        readthroughs.map { passes ->
            passes.values.filter { it.finishedAt != null }.map { it.workId }.distinct()
        }

    /** #1174 — the abandoned AUDIO passes, exactly as the Room query reads them. */
    override fun observeAbandonedAudioPasses(): Flow<List<String>> =
        readthroughs.map { rows ->
            rows.values
                .filter { it.format == "AUDIO" && it.state == "ABANDONED" }
                .map { it.libraryEntryId }
        }

    override suspend fun deleteReadthrough(id: String) {
        readthroughs.update { it - id }
    }

    override suspend fun insertLibraryEntryWithOrigin(
        id: String,
        workId: String,
        origin: String,
        createdAt: Long
    ) {
        val entry = com.slukhayka.audiobooks.data.db.LibraryEntryEntity(
            id = id, workId = workId, createdAt = createdAt, origin = origin
        )
        libraryEntriesState.update { current -> current.filterNot { it.id == id } + entry }
    }

    /** Test seeding for the «Імпортоване» queue (#867). */
    fun seedLibraryEntry(entry: com.slukhayka.audiobooks.data.db.LibraryEntryEntity) {
        libraryEntriesState.update { current -> current.filterNot { it.id == entry.id } + entry }
    }

    // ADR-0047 / #867 — the «Імпортоване» queue over the fake's REAL entry state.
    override suspend fun libraryEntriesWithOrigin(
        origin: String
    ): List<com.slukhayka.audiobooks.data.db.LibraryEntryEntity> =
        libraryEntriesState.value.filter { it.origin == origin }.sortedByDescending { it.createdAt }

    override suspend fun updateLibraryEntryOrigin(bookId: String, origin: String) {
        libraryEntriesState.update { current ->
            current.map { if (it.id == bookId) it.copy(origin = origin) else it }
        }
    }

    override suspend fun libraryEntryById(
        bookId: String
    ): com.slukhayka.audiobooks.data.db.LibraryEntryEntity? =
        libraryEntriesState.value.firstOrNull { it.id == bookId }

    override fun observeLibraryEntryById(
        bookId: String
    ): Flow<com.slukhayka.audiobooks.data.db.LibraryEntryEntity?> =
        libraryEntriesState.map { rows -> rows.firstOrNull { it.id == bookId } }

    override suspend fun triageRowsWithOrigin(origin: String): List<com.slukhayka.audiobooks.data.db.TriageRow> =
        libraryEntriesState.value.filter { it.origin == origin }.sortedByDescending { it.createdAt }
            .map { entry ->
                com.slukhayka.audiobooks.data.db.TriageRow(
                    bookId = entry.id,
                    title = booksState.value.firstOrNull { it.id == entry.id }?.title.orEmpty()
                )
            }

    // Spec-53 T8 (#715) — drops one deferred row.
    override suspend fun deleteSubmissionState(sourceId: String) {
        submissionStates.remove(sourceId)
    }

    override suspend fun updateSubmissionState(
        sourceId: String, state: String, reason: String?, updatedAt: Long
    ) {
        submissionStates[sourceId]?.let { existing ->
            submissionStates[sourceId] = existing.copy(state = state, reason = reason, updatedAt = updatedAt)
        }
    }
}
