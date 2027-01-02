package com.slukhayka.audiobooks.data.db

import androidx.paging.PagingSource
import androidx.room.*
import com.slukhayka.audiobooks.data.facets.EditionAvailabilityPolicy
import com.slukhayka.audiobooks.data.authors.AuthorSummary
import com.slukhayka.audiobooks.data.collective.CollectiveAttempt
import com.slukhayka.audiobooks.data.collective.CollectiveFeedBlock
import com.slukhayka.audiobooks.data.collective.isNewerThan
import com.slukhayka.audiobooks.data.collective.CollectiveFeedBlockCodec
import com.slukhayka.audiobooks.data.search.SearchIndexNormalize
import com.slukhayka.audiobooks.data.entries.LibraryEntryOrigin
import com.slukhayka.audiobooks.data.entries.LibraryEntryOriginPolicy
import com.slukhayka.audiobooks.data.entries.PERSONAL_ORIGIN_SQL_LIST
import com.slukhayka.audiobooks.data.source.SourceRegistry
import com.slukhayka.audiobooks.data.source.SourceAccessMode
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.flow.Flow
import com.slukhayka.audiobooks.data.imports.ChapterOrder
import com.slukhayka.audiobooks.data.imports.ChapterReorderResult

@Dao
interface AudiobookDao {
    companion object {
        // A YouTube import can anchor its Edition to the Work instead of the entry.
        // Only its own Source then proves which library copy carries that voice.
        private const val OWNED_EDITION_JOIN = """
            JOIN editions e ON e.workId = le.id OR (e.workId = le.workId AND EXISTS (
                SELECT 1 FROM sources s WHERE s.bookId = le.id AND s.editionId = e.id
            ))
        """
        private const val BOOK_CHAPTER_ORDER = "SELECT c.*, (SELECT value FROM corrections WHERE kind = 'FIELD' AND mergeKey = 'chapter-order:' || c.bookId ORDER BY updatedAt DESC LIMIT 1) AS orderMemory FROM chapters c WHERE c.bookId = :bookId ORDER BY c.chapterIndex"

        // #2053: one Edition must satisfy language, duration and a fresh
        // positive availability assertion. Page queries and count share it.
        // A TTL belongs to the Edition. When several sites carry it, the
        // observation cannot establish which site was reachable.
        private const val UNAMBIGUOUS_AVAILABILITY_SOURCE = """
            AND ((SELECT active FROM source_filter)=0 OR NOT EXISTS (
                SELECT 1 FROM work_sources carrier
                LEFT JOIN sources physical ON physical.editionId=carrier.editionId
                WHERE carrier.workId=ef.workId AND carrier.editionId=ef.editionId
                GROUP BY carrier.workId HAVING COUNT(DISTINCT carrier.sourceId)>1
                    OR MAX(physical.type<>carrier.sourceId)=1
            ))
        """
        private const val FRESH_EDITION_AVAILABILITY = """
            ef.availabilityAvailable=1
            $UNAMBIGUOUS_AVAILABILITY_SOURCE
            AND ef.availabilityObservedAtMillis>=0
            AND ef.availabilityObservedAtMillis<=:availabilityNowMillis
            AND ef.availabilityTtlSeconds BETWEEN 1 AND ${EditionAvailabilityPolicy.MAX_TTL_SECONDS}
            AND :availabilityNowMillis-ef.availabilityObservedAtMillis<ef.availabilityTtlSeconds*1000
        """
        private const val EDITION_RENDITION_FILTER = """
            AND (:unabridgedOnly=0 OR ef.isAbridged=0)
            AND (:narratorActive=0 OR (ef.narratorId IS NOT NULL AND ef.narratorId!='' AND ef.narratorId IN (:narratorIds)))
        """
        private const val EDITION_LANGUAGE_FILTER = """
            AND (:langActive=0 OR COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IN (:languages) OR COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IS NULL OR COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId))='')
        """
        private const val EDITION_CATALOG_LANGUAGE_FILTER = """
            AND (:catalogLanguageActive=0 OR COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IN (:catalogLanguages) OR (:includeUnknown=1 AND (COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IS NULL OR COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId))='')))
        """
        private const val EDITION_DURATION_FILTER = """
            AND (:durationActive=0 OR ef.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef.durationBucketId IS NULL))
        """
        private const val SOURCE_FILTER_CTE = """
        WITH source_filter(active) AS (SELECT :sourceActive), selected_sources AS (
            SELECT * FROM work_sources WHERE sourceId IN (:sourceIds)
        ), source_editions AS (
            SELECT DISTINCT ws.workId, e.id AS editionId
            FROM selected_sources ws JOIN editions e ON e.id=ws.editionId
            WHERE ws.editionEvidenceConflict=0 AND (e.workId=ws.workId OR EXISTS (
                SELECT 1 FROM library_entries le WHERE le.id=e.workId AND le.workId=ws.workId
            ))
        )
        """
        private const val EDITION_SOURCE_FILTER = """
            AND (:sourceActive=0 OR EXISTS (
                SELECT 1 FROM source_editions se WHERE se.workId=w.id AND se.editionId=ef.editionId
            ))
        """
        private const val LEGACY_EDITION_SOURCE_FILTER = """
            AND (:sourceActive=0 OR EXISTS (
                SELECT 1 FROM source_editions se WHERE se.workId=w.id AND se.editionId=e.id
            ))
        """
        private const val MATCHING_EDITION_FILTER = """
            $EDITION_RENDITION_FILTER
            $EDITION_LANGUAGE_FILTER
            $EDITION_CATALOG_LANGUAGE_FILTER
            $EDITION_DURATION_FILTER
            $EDITION_SOURCE_FILTER
        """
        private const val REQUIRED_MATCHING_EDITION = """
          AND ((:playableNow=0 AND :narratorActive=0 AND :unabridgedOnly=0
                AND (:sourceActive=0 OR (:catalogLanguageActive=0 AND :durationActive=0))) OR EXISTS (
              SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id
                AND (:playableNow=0 OR ($FRESH_EDITION_AVAILABILITY))
                $EDITION_RENDITION_FILTER
                AND ((:sourceActive=1 AND :playableNow=0 AND :narratorActive=0 AND :unabridgedOnly=0)
                    OR (1=1 $EDITION_LANGUAGE_FILTER))
                $EDITION_CATALOG_LANGUAGE_FILTER
                $EDITION_DURATION_FILTER
                $EDITION_SOURCE_FILTER
          ) OR (:sourceActive=1 AND :playableNow=0 AND :narratorActive=0 AND :unabridgedOnly=0 AND EXISTS (
              SELECT 1 FROM source_editions se JOIN editions e ON e.id=se.editionId
              WHERE se.workId=w.id
                AND NOT EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.editionId=e.id)
                AND (:durationActive=0 OR :includeUnknown=1)
                AND (:catalogLanguageActive=0 OR e.language IN (:catalogLanguages)
                    OR (:includeUnknown=1 AND (e.language IS NULL OR e.language='')))
          )))
        """

        // Editions can point to the work or to one of its library entries.
        // Look up both sets of keys through the editions.workId index.
        private const val WORK_FEED_FILTER = """
        WHERE EXISTS (SELECT 1 FROM work_sources ws0 WHERE ws0.workId = w.id)
          AND (:sourceActive=0 OR EXISTS (SELECT 1 FROM selected_sources ss WHERE ss.workId=w.id))
          AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=w.id)
          -- #831 AC3 — «Лише зі спільної бібліотеки». `:sharedLibraryOnly = 0`
          -- is INACTIVE, the same contract as the language dimension: off
          -- never means "hide foreign entries", it means "do not narrow".
          AND (:sharedLibraryOnly = 0 OR EXISTS (
              SELECT 1 FROM work_sources ws3
              WHERE ws3.workId = w.id
                AND ws3.sourceUrl IS NOT NULL
                AND LOWER(RTRIM(ws3.sourceUrl, '/')) IN (
                    'https://t.me/slukhayka', 'http://t.me/slukhayka',
                    't.me/slukhayka'
                )
          ))
          AND (:genreActive = 0 OR EXISTS (SELECT 1 FROM work_genres wg WHERE wg.workId=w.id AND wg.genreId IN (:genreIds)) OR (:includeUnknown=1 AND NOT EXISTS (SELECT 1 FROM work_genres wg WHERE wg.workId=w.id)))
          AND (:durationActive = 0 OR EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id AND ef.durationBucketId IN (:durationBucketIds)) OR (:includeUnknown=1 AND (NOT EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id) OR EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id AND ef.durationBucketId IS NULL))))
          AND (:authorActive = 0 OR EXISTS (SELECT 1 FROM work_facets wf WHERE wf.workId=w.id AND wf.canonicalAuthorId IN (:authorIds)))
          AND (
              :langActive = 0
              -- Spec-45 (#405) R4 (#511): a Work is hidden only when it has
              -- KNOWN language signals, none of them is selected, AND no
              -- unknown-language signal either. Unknown signals ("" / no row)
              -- are neutral but never hide a Work (US17): a Work with an en
              -- Edition and a language-less Edition stays visible under a
              -- uk-only selection. The ORs inside this dimension compose with
              -- AND against the genre/duration/author dimensions above.
              OR EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id AND (ef.language IS NULL OR ef.language = ''))
              OR EXISTS (SELECT 1 FROM editions e JOIN library_entries le ON le.id=e.workId WHERE le.workId=w.id AND (e.language IS NULL OR e.language = ''))
              OR EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id AND ef.language IN (:languages))
              OR EXISTS (SELECT 1 FROM editions e JOIN library_entries le ON le.id=e.workId WHERE le.workId=w.id AND e.language IN (:languages))
          )
          AND (:unplayedOnly=0 OR (
              NOT EXISTS (SELECT 1 FROM playback_progress pp WHERE
                  pp.bookId IN (SELECT w.id UNION ALL SELECT le.id FROM library_entries le WHERE le.workId=w.id)
                  OR pp.editionId IN (SELECT e.id FROM editions e WHERE e.workId IN (SELECT w.id UNION ALL SELECT le.id FROM library_entries le WHERE le.workId=w.id))
                  OR pp.editionId IN (SELECT ef.editionId FROM edition_facets ef WHERE ef.workId=w.id))
              AND NOT EXISTS (SELECT 1 FROM readthroughs rt WHERE rt.finishedAt IS NOT NULL AND (
                  rt.workId IN (SELECT w.id UNION ALL SELECT le.id FROM library_entries le WHERE le.workId=w.id)
                  OR rt.libraryEntryId IN (SELECT le.id FROM library_entries le WHERE le.workId=w.id)))
              AND w.id NOT IN (
                  SELECT e.workId FROM readthroughs rt JOIN editions e ON e.id=rt.editionId WHERE rt.finishedAt IS NOT NULL
                  UNION ALL SELECT le.workId FROM readthroughs rt JOIN editions e ON e.id=rt.editionId JOIN library_entries le ON le.id=e.workId WHERE rt.finishedAt IS NOT NULL
                  UNION ALL SELECT ef.workId FROM readthroughs rt JOIN edition_facets ef ON ef.editionId=rt.editionId WHERE rt.finishedAt IS NOT NULL
              )
          ))
          AND (:hideFinished=0 OR NOT EXISTS (SELECT 1 FROM readthroughs rt WHERE rt.workId=w.id AND rt.finishedAt IS NOT NULL))
          AND (:catalogLanguageActive=0
              OR EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id AND COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IN (:catalogLanguages))
              OR EXISTS (SELECT 1 FROM editions e WHERE e.workId IN (SELECT w.id UNION ALL SELECT le.id FROM library_entries le WHERE le.workId=w.id) AND e.language IN (:catalogLanguages))
              OR (:includeUnknown=1 AND (
                  EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id AND (COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IS NULL OR COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId))=''))
                  OR EXISTS (SELECT 1 FROM editions e WHERE e.workId IN (SELECT w.id UNION ALL SELECT le.id FROM library_entries le WHERE le.workId=w.id) AND (e.language IS NULL OR e.language=''))
                  OR (NOT EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id) AND NOT EXISTS (SELECT 1 FROM editions e WHERE e.workId IN (SELECT w.id UNION ALL SELECT le.id FROM library_entries le WHERE le.workId=w.id)))
              )))
          AND (:catalogLanguageActive=0 OR :durationActive=0
              OR EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id AND COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IN (:catalogLanguages) AND ef.durationBucketId IN (:durationBucketIds))
              OR (:includeUnknown=1 AND (
                  EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id AND (COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IN (:catalogLanguages) OR COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId)) IS NULL OR COALESCE(NULLIF(ef.language,''), (SELECT ed.language FROM editions ed WHERE ed.id=ef.editionId))='') AND (ef.durationBucketId IN (:durationBucketIds) OR ef.durationBucketId IS NULL))
                  OR NOT EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.workId=w.id)
              )))
        """

        /**
         * ADR-0009 — the read projection of the split book row. Every DAO read
         * of [AudiobookEntity] joins the Work / Library Entry / Listening State
         * rows and fills the @Ignore projections: series + workId + mergeKey
         * from `works`, isFavorite/createdAt/downloadProgress from
         * `library_entries`, preferredSpeed from `playback_progress` (the
         * Listening State row). The scalar subquery for preferredSpeed never
         * multiplies rows (one progress row per Edition today).
         */
        private const val BOOK_COLUMNS = """
            SELECT a.*,
                   w.seriesTitle AS seriesTitle, w.seriesUrl AS seriesUrl, w.seriesIndex AS seriesIndex,
                   w.id AS workId, w.mergeKey AS mergeKey,
                   le.isFavorite AS isFavorite, le.createdAt AS createdAt, le.downloadProgress AS downloadProgress,
                   COALESCE(le.downloadState, 'IDLE') AS downloadState,
                   (SELECT pp.preferredSpeed FROM playback_progress pp
                      JOIN editions e ON e.id = pp.editionId
                     WHERE e.workId = a.id LIMIT 1) AS preferredSpeed,
                   COALESCE((SELECT e.language FROM editions e WHERE e.workId = a.id AND e.language IS NOT NULL AND e.language != '' LIMIT 1), '') AS language
        """

        private const val BOOK_SELECT = BOOK_COLUMNS + """
            FROM audiobooks a
            LEFT JOIN library_entries le ON le.id = a.id
            LEFT JOIN works w ON w.id = le.workId
        """

        /**
         * #1002 — the search-index invariant, evaluated on the write door
         * itself: a Work may hold a `works_fts` row only while at least one of
         * its persisted Source claims is not a scam source. 4read's scam Work
         * carries an ordinary mergeable identity, so without this the door
         * would index it and only the enumeration callers would keep it out —
         * the guarantee would live in the wrong place. A Work with no claim at
         * all is no discovery surface's to publish (ADR-0041: a claim-less Work
         * can never be opened or played), so it is not indexed either.
         */
        fun isIndexableWork(claims: List<WorkSourceEntity>): Boolean =
            claims.any { !SourceRegistry.isScam(it.sourceId) }
    }

    /**
     * ADR-0009 — every read returns the JOINed [BookRow]; Room does not
     * hydrate `@Ignore` projections, so the modules map the row back to
     * [AudiobookEntity] at their read boundary.
     *
     * ADR-0063 — this projection is the PERSONAL library: only links the
     * listener began with Personal Intent are "my books". A technical
     * materialization or an automatic catalogue row keeps its anchor but never
     * renders here. The origin names come from the ONE SQL constant beside
     * [com.slukhayka.audiobooks.data.entries.LibraryEntryOriginPolicy].
     */
    @Query(BOOK_SELECT + " WHERE le.origin IN ($PERSONAL_ORIGIN_SQL_LIST) ORDER BY a.title ASC")
    fun getPersonalAudiobooks(): Flow<List<BookRow>>

    /**
     * Every materialized book, personal or not — the DAO's honest "all" read:
     * import/merge tests, the merge-suggestion pool and the detail screen's
     * sibling narrations need it. Library surfaces must use
     * [getPersonalAudiobooks] instead (ADR-0063).
     */
    @Query(BOOK_SELECT + " ORDER BY a.title ASC")
    fun getAllAudiobooks(): Flow<List<BookRow>>

    /** ADR-0063 §5 — the personal corpus for the smart collections. */
    @Query(BOOK_SELECT + " WHERE le.origin IN ($PERSONAL_ORIGIN_SQL_LIST) ORDER BY a.title ASC")
    suspend fun getPersonalAudiobooksOnce(): List<BookRow>

    /** One-shot read of every book — the #54 merge-suggestion pool. */
    @Query(BOOK_SELECT)
    suspend fun getAllAudiobooksOnce(): List<BookRow>

    // Preserve the old table scan order explicitly. Filter before LIMIT so local
    // imports never take a slot, even when their URL contains only whitespace.
    @Query(
        BOOK_SELECT + """
        WHERE (a.totalDurationSeconds <= 0 OR a.totalDurationSeconds = :legacySeconds)
          AND trim(a.sourceUrl, :whitespace) != ''
        ORDER BY a.rowid LIMIT :limit
        """
    )
    suspend fun durationCandidates(legacySeconds: Long, whitespace: String, limit: Int): List<BookRow>

    // A nonblank key requires both links. Keep the old audiobook scan order
    // because equal source IDs resolve through the first matching row.
    @Query(
        BOOK_COLUMNS + """
            FROM works w
            JOIN library_entries le ON le.workId = w.id
            JOIN audiobooks a ON a.id = le.id
            WHERE w.mergeKey = :mergeKey AND a.id != :failedBookId
            ORDER BY a.rowid
        """
    )
    suspend fun getPlaybackSiblings(mergeKey: String, failedBookId: String): List<BookRow>

    // Start from works so only linked books can match either identity.
    @Query(
        BOOK_COLUMNS + """
            FROM works w
            JOIN library_entries le ON le.workId = w.id
            JOIN audiobooks a ON a.id = le.id
            WHERE w.id = :workId OR w.mergeKey = :mergeKey
        """
    )
    suspend fun getResumeCandidates(workId: String, mergeKey: String?): List<BookRow>

    /** BOOK_SELECT projects w.id only through both joins. Technical copies also count. */
    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM audiobooks a
            JOIN library_entries le ON le.id = a.id
            JOIN works w ON w.id = le.workId
            WHERE w.id = :workId
        )
    """)
    suspend fun hasLibraryCopy(workId: String): Boolean

    @Query(
        BOOK_SELECT + " WHERE a.isDownloaded = 1 " +
            "AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST) ORDER BY a.title ASC"
    )
    fun getDownloadedAudiobooks(): Flow<List<BookRow>>

    @Query(BOOK_SELECT + " WHERE a.id = :id")
    suspend fun getAudiobookById(id: String): BookRow?

    @Query(BOOK_SELECT + " WHERE a.id = :id")
    fun observeAudiobookById(id: String): Flow<BookRow?>

    // Spec-10 T2: Work-level dedup — one library row per normalized merge key
    // (the key lives on the linked `works` row since ADR-0009).
    @Query(BOOK_SELECT + " WHERE w.mergeKey = :mergeKey AND w.mergeKey != '' LIMIT 1")
    suspend fun findByMergeKey(mergeKey: String): BookRow?

    // ADR-0011: the library card of a given RENDITION — the Edition id is the
    // rendition identity (`hash(mergeKey|narrator|language)`), so this is the
    // narration-aware dedup lookup: the same narration of a Work resolves to
    // its card, a different narration resolves to nothing (a new card).
    @Query(BOOK_SELECT + " JOIN editions e ON e.workId = a.id WHERE e.id = :editionId LIMIT 1")
    suspend fun findBookByEditionId(editionId: String): BookRow?

    @Query(BOOK_SELECT + " WHERE a.sourceUrl = :sourceUrl")
    suspend fun findBooksBySourceUrl(sourceUrl: String): List<BookRow>

    /** Pairing must never mix chapters read before reorder with tracks read after it. */
    @Transaction
    suspend fun getChapterPlaybackSnapshot(bookId: String): ChapterPlaybackSnapshot {
        val edition = getEditionForWork(bookId)
        val chapters = getChaptersListForBook(bookId)
        val sources = (getSourcesForBookSync(bookId) +
            edition?.let { getSourcesForEditionSync(it.id) }.orEmpty()).distinctBy { it.id }
        return ChapterPlaybackSnapshot(
            chapters, edition?.let { getChaptersListForEdition(it.id) }.orEmpty(), edition,
            sources, sources.flatMap { getTracksForSourceSync(it.id) },
            ChapterOrder.originalIds(this, bookId, chapters).orEmpty()
        )
    }

    // --- Sources (spec-10 T2; re-parented to editionId in ADR-0007) ---

    @Query("SELECT * FROM sources WHERE bookId = :bookId ORDER BY addedAt ASC")
    fun getSourcesForBook(bookId: String): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources WHERE bookId = :bookId ORDER BY addedAt ASC")
    suspend fun getSourcesForBookSync(bookId: String): List<SourceEntity>

    /** Every source that can play one Edition (ADR-0007). */
    @Query("SELECT * FROM sources WHERE editionId = :editionId ORDER BY addedAt ASC")
    suspend fun getSourcesForEditionSync(editionId: String): List<SourceEntity>

    /** Every source row of the given types — the scam purge's entry query. */
    @Query("SELECT * FROM sources WHERE type IN (:types)")
    suspend fun getSourcesByTypes(types: List<String>): List<SourceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSources(sources: List<SourceEntity>)

    /** A deduplicated Source is visible only with its complete initial track set. */
    @Transaction
    suspend fun insertSourceWithTracksIfAbsent(source: SourceEntity, tracks: List<SourceTrackEntity>): Boolean {
        require(tracks.all { it.sourceId == source.id })
        if (getSourceByUrl(source.url) != null) return false
        var allocatedId = source.id
        var suffix = 0
        while (getSourceById(allocatedId) != null) {
            suffix++
            allocatedId = "${source.id}-$suffix"
        }
        insertSources(listOf(if (allocatedId == source.id) source else source.copy(id = allocatedId)))
        insertTracks(if (allocatedId == source.id) tracks else tracks.map { track ->
            track.copy(sourceId = allocatedId,
                id = com.slukhayka.audiobooks.data.metadata.MetadataAssertions.trackId(allocatedId, track.trackIndex))
        })
        return true
    }

    @Transaction
    suspend fun insertMissingSubmissionTracks(
        source: SourceEntity, expectedNarrator: String, chapterTitles: List<String>, trackUrls: List<String>
    ): Boolean {
        if (chapterTitles.isEmpty() || chapterTitles.size != trackUrls.size || trackUrls.any { it.isBlank() } ||
            source.type != "youtube" || getSourceById(source.id) != source ||
            getWorkById(source.bookId) == null || isBookTombstoned(source.bookId)
        ) return false
        val edition = source.editionId?.let { getEditionById(it) } ?: return false
        if (edition.workId != source.bookId || edition.narrator != expectedNarrator ||
            edition.totalChapters != chapterTitles.size ||
            getCorrectionsForMergeKey(ChapterOrder.key(source.bookId)).any { it.kind == "FIELD" }
        ) return false
        val chapters = getChaptersListForEdition(edition.id)
        if (chapters.size != chapterTitles.size || chapters.map { it.chapterIndex } != chapterTitles.indices.toList() ||
            chapters.any { it.bookId != source.bookId } || chapters.map { it.title } != chapterTitles
        ) return false
        val tracks = getTracksForSourceSync(source.id)
        if (tracks.map { it.trackIndex }.distinct().size != tracks.size ||
            tracks.any { it.trackIndex !in trackUrls.indices || it.url != trackUrls[it.trackIndex] }
        ) return false
        val existingIndices = tracks.map { it.trackIndex }.toSet()
        val missing = trackUrls.indices.filterNot { it in existingIndices }.map { index ->
            SourceTrackEntity(
                id = com.slukhayka.audiobooks.data.metadata.MetadataAssertions.trackId(source.id, index),
                sourceId = source.id, trackIndex = index, url = trackUrls[index]
            )
        }
        if (missing.isEmpty() || missing.any { getTrackById(it.id) != null }) return false
        insertTracks(missing)
        return true
    }

    /** The book a source belongs to — the dedupe lookup of an existing track's owner. */
    @Query("SELECT bookId FROM sources WHERE id = :sourceId LIMIT 1")
    suspend fun getBookIdBySourceId(sourceId: String): String?

    @Query("DELETE FROM sources WHERE bookId = :bookId")
    suspend fun deleteSourcesForBook(bookId: String)

    // Wayfinder #42: every local book imported from one SAF tree — the re-scan
    // diff groups the live tree against these books' chapters.
    @Query(BOOK_SELECT + " WHERE a.sourceTreeUri = :treeUri")
    suspend fun getAudiobooksBySourceTree(treeUri: String): List<BookRow>

    // Wayfinder #42: the distinct trees ever imported — the re-scan-all entry.
    @Query("SELECT DISTINCT sourceTreeUri FROM audiobooks WHERE sourceTreeUri IS NOT NULL AND sourceTreeUri != ''")
    suspend fun getImportedSourceTrees(): List<String>

    /** Checks the storage row without requiring its Work/Library Entry join. */
    @Query("SELECT EXISTS(SELECT 1 FROM audiobooks WHERE id = :bookId)")
    suspend fun hasAudiobookRow(bookId: String): Boolean

    @Query("UPDATE sources SET lastScanFingerprint = :fingerprint WHERE id = :sourceId")
    suspend fun updateSourceFingerprint(sourceId: String, fingerprint: String?)

    /**
     * #1230 — the local book now lives under another SAF tree (the listener
     * re-picked a moved folder). Only the physical origin changes: the Work,
     * Edition, Chapters, Listening State and bookmarks stay untouched.
     */
    @Query("UPDATE audiobooks SET sourceTreeUri = :treeUri WHERE id = :bookId")
    suspend fun updateBookSourceTree(bookId: String, treeUri: String?)

    @Query("SELECT * FROM source_tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: String): SourceTrackEntity?

    /**
     * #1230 — one compare-and-set write for local-access recovery. Expected
     * rows are re-read inside the transaction: a concurrent import/rescan
     * changed the truth, so the recovery refuses instead of overwriting it.
     * Chapters, Edition and progress are deliberately absent from the write.
     */
    @Transaction
    suspend fun applyLocalTrackRelinks(
        expected: List<SourceTrackEntity>,
        updated: List<SourceTrackEntity>,
        bookId: String,
        treeUri: String?
    ): Boolean {
        if (expected.isEmpty() || expected.size != updated.size) return false
        if (expected.map { getTrackById(it.id) } != expected) return false
        insertSourceTrackRows(updated)
        if (treeUri != null) updateBookSourceTree(bookId, treeUri)
        return true
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAudiobooks(books: List<AudiobookEntity>)

    // --- Library Entry writes (ADR-0009): download state splits across the
    // two rows — isDownloaded stays on audiobooks (metadata), downloadProgress
    // belongs to the Library Entry row.

    @Query("UPDATE audiobooks SET isDownloaded = :isDownloaded WHERE id = :bookId")
    suspend fun updateBookDownloadState(bookId: String, isDownloaded: Boolean)

    // Room uses separate insert/update statements on platform SQLite before 3.24.
    @Upsert
    suspend fun storeLibraryEntry(row: LibraryEntryEntity)

    @Transaction
    suspend fun upsertEntryDownloadProgress(bookId: String, progress: Float) {
        val existing = libraryEntryById(bookId) ?: LibraryEntryEntity(bookId, bookId, createdAt = 0L)
        storeLibraryEntry(existing.copy(downloadProgress = progress))
    }

    @Query("UPDATE library_entries SET downloadState = :state WHERE id = :bookId")
    suspend fun updateDownloadStateValue(bookId: String, state: String)

    @Transaction
    suspend fun updateDownloadState(bookId: String, isDownloaded: Boolean, progress: Float) {
        updateBookDownloadState(bookId, isDownloaded)
        upsertEntryDownloadProgress(bookId, progress)
    }

    @Transaction
    suspend fun updateDownloadStateWithState(
        bookId: String,
        isDownloaded: Boolean,
        progress: Float,
        state: String
    ) {
        updateBookDownloadState(bookId, isDownloaded)
        upsertEntryDownloadProgress(bookId, progress)
        updateDownloadStateValue(bookId, state)
    }

    /**
     * Series belongs to the Work (ADR-0009): resolved through the book's
     * Library Entry link so callers keep passing the book id.
     */
    @Query(
        "UPDATE works SET seriesTitle = :seriesTitle, seriesUrl = :seriesUrl, seriesIndex = :seriesIndex " +
            "WHERE id = (SELECT le.workId FROM library_entries le WHERE le.id = :bookId)"
    )
    suspend fun updateSeriesFieldValues(bookId: String, seriesTitle: String?, seriesUrl: String?, seriesIndex: Int?)

    @Transaction
    suspend fun updateSeriesFields(bookId: String, seriesTitle: String?, seriesUrl: String?, seriesIndex: Int?) {
        updateSeriesFieldValues(bookId, seriesTitle, seriesUrl, seriesIndex)
        getAudiobookById(bookId)?.workId?.let { refreshWorkSearchIndex(it) }
    }

    @Query("SELECT id FROM editions WHERE workId = :bookId LIMIT 1")
    suspend fun getEditionIdForBook(bookId: String): String?

    @Query("UPDATE playback_progress SET preferredSpeed = :speed WHERE editionId = :editionId")
    suspend fun setProgressPreferredSpeed(editionId: String, speed: Float?)

    /**
     * Per-book preferred speed lives on the Listening State row (ADR-0009):
     * the Edition's progress row carries it. A no-op when the book has no
     * progress row yet (the preference simply applies for the current session;
     * the next save during playback persists it).
     */
    @Transaction
    suspend fun updatePreferredSpeed(bookId: String, speed: Float?) {
        val editionId = getEditionIdForBook(bookId) ?: return
        setProgressPreferredSpeed(editionId, speed)
    }

    @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC")
    fun getChaptersForBook(bookId: String): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE bookId = :bookId ORDER BY chapterIndex ASC")
    suspend fun getChaptersListForBook(bookId: String): List<ChapterEntity>

    /** The logical chapter list of one Edition (ADR-0007). */
    @Query("SELECT * FROM chapters WHERE editionId = :editionId ORDER BY chapterIndex ASC")
    suspend fun getChaptersListForEdition(editionId: String): List<ChapterEntity>

    // Wayfinder #39: every chapter of every book, so the library can compute
    // cumulative positions and real total durations for its cards and sorts.
    @Query("SELECT * FROM chapters")
    fun getAllChapters(): Flow<List<ChapterEntity>>

    /**
     * #528 — the one-shot snapshot the duration repair reads. A pass needs a
     * moment, not a stream, so this sits beside the Flow exactly as
     * [getTracksForSourceSync] sits beside [getTracksForSource].
     */
    @Query("SELECT * FROM chapters")
    suspend fun getAllChaptersOnce(): List<ChapterEntity>

    /**
     * #528 — how many DISTINCT files an Edition's tracks point at. The repair
     * compares that with the chapter durations: one shared duration over many
     * different files is the trace a short interstitial leaves.
     */
    @Query("SELECT COUNT(DISTINCT t.url) FROM source_tracks t JOIN sources s ON s.id=t.sourceId WHERE s.editionId=:editionId")
    suspend fun countDistinctTracksForEdition(editionId: String): Int

    /**
     * Spec-24 T8 (#169) — the candidate pool of the chapter-duration probe:
     * every book with at least one unknown-duration chapter (0 is the
     * unknown placeholder written at import). The pass filters on top by the
     * probe target it has: a stream URL for a streamed book, a local reader
     * plus a file path for a local import (#1187).
     */
    @Query("SELECT DISTINCT bookId FROM chapters WHERE durationSeconds <= 0")
    suspend fun getBookIdsWithUnknownChapterDurations(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChapters(chapters: List<ChapterEntity>)

    /** Real chapter duration discovered during playback (replaces placeholder 0). */
    @Query("UPDATE chapters SET durationSeconds = :durationSeconds WHERE id = :chapterId")
    suspend fun updateChapterDuration(chapterId: String, durationSeconds: Long)

    /** Real chapter/duration counts once the book's chapters are known. */
    @Query("UPDATE audiobooks SET totalChapters = :totalChapters, totalDurationSeconds = :totalDurationSeconds WHERE id = :bookId")
    suspend fun updateBookStats(bookId: String, totalChapters: Int, totalDurationSeconds: Long)

    /** Recheck after the network read. A new measurement or Edition may already own the row. */
    @Transaction
    suspend fun fillMissingBookDuration(
        expected: BookRow,
        seconds: Long,
        measuredChapterCount: Int? = null
    ): Boolean {
        val current = getAudiobookById(expected.id) ?: return false
        if (current.mergeKey != expected.mergeKey || current.narrator != expected.narrator ||
            current.language != expected.language || current.sourceUrl != expected.sourceUrl ||
            com.slukhayka.audiobooks.data.duration.DurationBuckets.hasKnownDuration(current.totalDurationSeconds)
        ) return false
        updateBookStats(current.id, measuredChapterCount ?: current.totalChapters, seconds)
        return true
    }

    /** The purge's card reset: a scam book keeps its card but loses the fake page URL. */
    @Query("UPDATE audiobooks SET sourceUrl = :url WHERE id = :bookId")
    suspend fun updateBookSourceUrl(bookId: String, url: String)

    /**
     * Back-fills the real page metadata (author, narrator, genre, rating)
     * onto a catalogue book once its page has been fetched, replacing the
     * seeded placeholders. Nulls keep the stored value. Series is NOT here
     * anymore — it belongs to the Work ([updateSeriesFields]).
     */
    @Query(
        "UPDATE audiobooks SET " +
            "author = COALESCE(:author, author), " +
            "narrator = COALESCE(:narrator, narrator), " +
            "genre = COALESCE(:genre, genre), " +
            "rating = COALESCE(:rating, rating) " +
            "WHERE id = :bookId"
    )
    suspend fun updateBookMetadataValues(
        bookId: String,
        author: String?,
        narrator: String?,
        genre: String?,
        rating: Float?
    )

    @Transaction
    suspend fun updateBookMetadata(bookId: String, author: String?, narrator: String?, genre: String?, rating: Float?) {
        updateBookMetadataValues(bookId, author, narrator, genre, rating)
        getAudiobookById(bookId)?.workId?.let { refreshWorkSearchIndex(it) }
    }

    /**
     * Spec-53 T7 — the listener's explicit correction of a badly parsed book.
     * Unconditional (a cleared author must really clear), display-only: the
     * Work mergeKey and the Edition id are other tables and stay untouched, so
     * identity survives the fix.
     */
    @Query("UPDATE audiobooks SET title = :title, author = :author, narrator = :narrator WHERE id = :bookId")
    suspend fun correctBookMetadata(bookId: String, title: String, author: String, narrator: String)

    // --- Source tracks (ADR-0007): the physical playback data of a Source ---

    @Query("SELECT * FROM source_tracks WHERE sourceId = :sourceId ORDER BY trackIndex ASC")
    fun getTracksForSource(sourceId: String): Flow<List<SourceTrackEntity>>

    @Query("SELECT * FROM source_tracks WHERE sourceId = :sourceId ORDER BY trackIndex ASC")
    suspend fun getTracksForSourceSync(sourceId: String): List<SourceTrackEntity>

    // Start with a scan of paths. Joining before DISTINCT can make SQLite walk
    // every book and look up its tracks even when there are no local copies.
    @Query("""
        SELECT DISTINCT s.bookId FROM sources s JOIN audiobooks a ON a.id = s.bookId
        WHERE s.id IN (SELECT sourceId FROM source_tracks WHERE localFilePath IS NOT NULL)
    """)
    suspend fun bookIdsWithLocalPaths(): List<String>

    // Keep nulls here. A single missing path disqualifies the whole source.
    @Query("""
        SELECT st.sourceId, st.localFilePath FROM source_tracks st
        JOIN sources s ON s.id = st.sourceId WHERE s.bookId = :bookId
    """)
    suspend fun trackPathsForBook(bookId: String): List<TrackPath>

    /** The tracks of every source of a book — for download state reads. */
    @Query(
        "SELECT st.* FROM source_tracks st JOIN sources s ON s.id = st.sourceId " +
            "WHERE s.bookId = :bookId ORDER BY st.trackIndex ASC"
    )
    suspend fun getTracksForBookSync(bookId: String): List<SourceTrackEntity>

    @Query(
        "SELECT st.localFilePath FROM source_tracks st JOIN sources s ON s.id = st.sourceId " +
            "WHERE st.id = :trackId AND s.bookId = :bookId"
    )
    suspend fun getTrackLocalFilePath(bookId: String, trackId: String): String?

    /** The tracks of every source of a book as a Flow — per-chapter offline state (#397). */
    @Query(
        "SELECT st.* FROM source_tracks st JOIN sources s ON s.id = st.sourceId " +
            "WHERE s.bookId = :bookId ORDER BY st.trackIndex ASC"
    )
    fun getTracksForBook(bookId: String): Flow<List<SourceTrackEntity>>

    /**
     * #397 — one row per book with its Source Track totals, for the honest
     * partial-offline badge («Офлайн (N/M)»). Full offline stays
     * `downloaded == total`.
     */
    @Query(
        "SELECT s.bookId AS bookId, COUNT(st.id) AS total, " +
            "SUM(CASE WHEN st.isDownloaded THEN 1 ELSE 0 END) AS downloaded " +
            "FROM source_tracks st JOIN sources s ON s.id = st.sourceId " +
            "GROUP BY s.bookId"
    )
    fun observeBookDownloadCounts(): Flow<List<BookDownloadCount>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSourceTrackRows(tracks: List<SourceTrackEntity>)

    /** Existing ids retain their current slot; new tracks arrive in provider order.
     * The projection and write share the reorder transaction boundary, including
     * background downloads, publication updates and recovery rollback. */
    @Transaction
    suspend fun insertTracks(tracks: List<SourceTrackEntity>) {
        val projected = tracks.groupBy { it.sourceId }.flatMap { (sourceId, incoming) ->
            val existing = getTracksForSourceSync(sourceId).associateBy { it.id }
            val bookId = getBookIdBySourceId(sourceId)
            val fresh = if (bookId != null) ChapterOrder.projectTracks(this, bookId, incoming) else incoming
            fresh.map { track -> track.copy(trackIndex = existing[track.id]?.trackIndex ?: track.trackIndex) }
        }
        insertSourceTrackRows(projected)
    }

    /**
     * Download state lives on the TRACK rows (ADR-0007): chapter rows never
     * change on download.
     */
    @Query("UPDATE source_tracks SET isDownloaded = :isDownloaded, localFilePath = :filePath WHERE id = :trackId")
    suspend fun updateTrackDownloadState(trackId: String, isDownloaded: Boolean, filePath: String?)

    /**
     * First track that already holds the given content hash (wayfinder #48):
     * a re-import of the same file is a duplicate and must not consume
     * storage again. NULL when no track has ever imported this file.
     */
    @Query("SELECT * FROM source_tracks WHERE contentHash = :hash LIMIT 1")
    suspend fun getTrackByContentHash(hash: String): SourceTrackEntity?

    /** Every stored content hash — the library-wide re-scan dedupe pool. */
    @Query("SELECT contentHash FROM source_tracks WHERE contentHash IS NOT NULL")
    suspend fun getAllTrackContentHashes(): List<String>

    // Spec-37 T2: content hash of a downloaded track — computed after a
    // successful download with the same SHA-256 infra as local imports.
    @Query("UPDATE source_tracks SET contentHash = :hash WHERE id = :trackId")
    suspend fun updateTrackContentHash(trackId: String, hash: String?)

    // Spec-37 T2: URL-based reuse — a chapter whose stream URL already has a
    // downloaded copy reuses that file without a network request.
    @Query("SELECT * FROM source_tracks WHERE url = :url AND isDownloaded = 1 AND localFilePath IS NOT NULL LIMIT 1")
    suspend fun getDownloadedTrackByUrl(url: String): SourceTrackEntity?

    // Spec-37 T2: file-sharing reference counting — a file is deleted only when
    // no downloaded track still points at it.
    @Query("SELECT * FROM source_tracks WHERE localFilePath = :path AND isDownloaded = 1")
    suspend fun getTracksByFilePath(path: String): List<SourceTrackEntity>

    /**
     * Forget the content hashes of a book's tracks (wayfinder #48 + #50):
     * when an offline copy is removed from disk, its hash must not block a
     * future re-import — the file is gone, so copying it again is legitimate.
     */
    @Query(
        "UPDATE source_tracks SET contentHash = NULL WHERE sourceId IN " +
            "(SELECT id FROM sources WHERE bookId = :bookId AND type != 'local')"
    )
    suspend fun clearTrackContentHashesForBook(bookId: String)

    @Query(
        "UPDATE source_tracks SET isDownloaded = 0, localFilePath = NULL WHERE sourceId IN " +
            "(SELECT id FROM sources WHERE bookId = :bookId AND type != 'local')"
    )
    suspend fun clearTracksDownloadStateForBook(bookId: String)

    @Query(
        "DELETE FROM source_tracks WHERE sourceId IN " +
            "(SELECT id FROM sources WHERE bookId = :bookId)"
    )
    suspend fun deleteTracksForBook(bookId: String)

    @Query("DELETE FROM source_tracks WHERE sourceId = :sourceId")
    suspend fun deleteTracksForSource(sourceId: String)

    /** ADR-0035 / #607 — removes ONE source's rows (shared-tombstone consumption). */
    @Query("DELETE FROM sources WHERE id = :sourceId")
    suspend fun deleteSourceById(sourceId: String)

    @Query("DELETE FROM work_sources WHERE workId = :workId")
    suspend fun deleteWorkSourcesForWorkRaw(workId: String)

    @Query("DELETE FROM work_sources WHERE id = :id")
    suspend fun deleteWorkSourceClaimRaw(id: String)

    @Query("DELETE FROM work_sources WHERE workId = :workId AND sourceUrl = :sourceUrl")
    suspend fun deleteWorkSourceForUrlRaw(workId: String, sourceUrl: String)

    @Query("DELETE FROM work_sources WHERE sourceId IN (:types) AND workId IN (:workIds)")
    suspend fun deleteWorkSourceTypesForWorksRaw(types: List<String>, workIds: List<String>)

    @Query("SELECT workId FROM work_sources WHERE id = :id LIMIT 1")
    suspend fun workIdForSourceClaim(id: String): String?

    @Query("SELECT DISTINCT workId FROM work_sources WHERE sourceId IN (:types) AND workId > :afterWorkId ORDER BY workId LIMIT :limit")
    suspend fun workIdsForSourceTypesPage(types: List<String>, afterWorkId: String, limit: Int): List<String>

    /** Claim removal and its searchable projection become visible together. */
    @Transaction
    suspend fun deleteWorkSourcesForWork(workId: String) {
        deleteWorkSourcesForWorkRaw(workId)
        deleteWorkSearchRows(workId)
    }

    @Transaction
    suspend fun deleteWorkSourceClaim(id: String) {
        val workId = workIdForSourceClaim(id) ?: return
        deleteWorkSourceClaimRaw(id)
        refreshWorkSearchIndex(workId)
    }

    @Transaction
    suspend fun deleteWorkSourceForUrl(workId: String, sourceUrl: String) {
        deleteWorkSourceForUrlRaw(workId, sourceUrl)
        refreshWorkSearchIndex(workId)
    }

    /** Bound transaction size; refresh each affected Work once, not once per physical claim. */
    @Transaction
    suspend fun deleteWorkSourceTypesPage(types: List<String>, afterWorkId: String): List<String> {
        val ids = workIdsForSourceTypesPage(types, afterWorkId, 100)
        if (ids.isNotEmpty()) {
            deleteWorkSourceTypesForWorksRaw(types, ids)
            ids.forEach { refreshWorkSearchIndex(it) }
        }
        return ids
    }

    /** The scam purge retains searchable mixed-source Works and yields between bounded pages. */
    suspend fun deleteWorkSourcesBySourceIds(types: List<String>) {
        if (types.isEmpty()) return
        var after = ""
        while (true) {
            val ids = deleteWorkSourceTypesPage(types, after)
            if (ids.isEmpty()) return
            after = ids.last()
            kotlinx.coroutines.yield()
        }
    }

    @Query("SELECT * FROM sources WHERE id = :sourceId LIMIT 1")
    suspend fun getSourceById(sourceId: String): SourceEntity?

    @Query("SELECT * FROM sources WHERE url = :url LIMIT 1")
    suspend fun getSourceByUrl(url: String): SourceEntity?

    // --- Domain Editions (ADR-0007) ---

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replaceEdition(edition: EditionEntity)

    /**
     * Records the first time an Edition is discovered and never moves that
     * timestamp during later catalogue refreshes.
     */
    @Transaction
    suspend fun insertEdition(edition: EditionEntity) {
        val firstSeenAt = getEditionById(edition.id)?.addedAt?.takeIf { it > 0L }
            ?: edition.addedAt.takeIf { it > 0L }
            ?: System.currentTimeMillis()
        replaceEdition(edition.copy(addedAt = firstSeenAt))
    }

    @Query("SELECT * FROM editions WHERE id = :editionId")
    suspend fun getEditionById(editionId: String): EditionEntity?

    @Query("SELECT * FROM editions WHERE id IN (:editionIds)")
    suspend fun getEditionsByIds(editionIds: List<String>): List<EditionEntity>

    /** The single rendition of a library book (one edition per book today). */
    @Query("SELECT * FROM editions WHERE workId = :bookId OR id IN (SELECT editionId FROM chapters WHERE bookId = :bookId) OR id IN (SELECT editionId FROM sources WHERE bookId = :bookId) ORDER BY CASE WHEN workId = :bookId THEN 0 ELSE 1 END LIMIT 1")
    suspend fun getEditionForWork(bookId: String): EditionEntity?

    /**
     * Spec-51 (#742) T1/T2 — every content language the catalogue actually
     * holds: the Edition rows and the facet rows the T1 write-through fills.
     * The First Language Choice offers exactly this list (a language nobody
     * has a rendition in is never offered), and an empty answer means no
     * sync has written anything yet — the question waits. Codes are stored
     * normalized (BCP-47).
     */
    @Query(
        """
        SELECT DISTINCT language FROM edition_facets WHERE language != ''
        UNION
        SELECT DISTINCT language FROM editions WHERE language != ''
        """
    )
    suspend fun knownEditionLanguages(): List<String>

    /** The Room flow twin of [knownEditionLanguages] for the settings screen. */
    @Query(
        """
        SELECT DISTINCT language FROM edition_facets WHERE language != ''
        UNION
        SELECT DISTINCT language FROM editions WHERE language != ''
        """
    )
    fun observeKnownEditionLanguages(): Flow<List<String>>

    /** Every known rendition, for local projections such as person-bookmark news. */
    @Query("SELECT * FROM editions ORDER BY addedAt DESC")
    fun observeEditions(): Flow<List<EditionEntity>>

    // --- Spec-24 T1: the one-time stored-title scrub -----------------------
    // The startup pass reads every stored title (audiobooks + works), applies
    // the pure normalizeTitle rule in Kotlin, and rewrites only the rows that
    // change — idempotent by construction (a second run matches nothing).

    @Query("SELECT id, title, author FROM audiobooks")
    suspend fun getAllBookTitleRows(): List<TitleRow>

    @Query("SELECT id, title, author FROM works")
    suspend fun getAllWorkTitleRows(): List<TitleRow>

    @Query("UPDATE audiobooks SET title = :title WHERE id = :id")
    suspend fun updateBookTitle(id: String, title: String)

    @Query("UPDATE works SET title = :title WHERE id = :id")
    suspend fun updateWorkTitle(id: String, title: String)

    // --- #264: the stored-description scrub (same pass, same contract) -----

    @Query("SELECT id, description FROM audiobooks")
    suspend fun getAllBookDescriptionRows(): List<DescriptionRow>

    @Query("UPDATE audiobooks SET description = :description WHERE id = :id")
    suspend fun updateBookDescriptionValue(id: String, description: String)

    @Transaction
    suspend fun updateBookDescription(id: String, description: String) {
        updateBookDescriptionValue(id, description)
        getAudiobookById(id)?.workId?.let { refreshWorkSearchIndex(it) }
    }

    // --- #964 / #972 follow-up: the stored person-name scrub ----------------
    // Same pass, same contract as the title scrub above: read every stored
    // author/narrator name column (audiobooks + works.author + editions.narrator),
    // decode the source's HTML entity with the shared decodeEntities in Kotlin,
    // rewrite only the rows that change. Identity columns (`works.mergeKey`,
    // `editions.id`, the facet ids) are deliberately NOT part of this pass —
    // re-keying them is the separate identity decision (#968).

    @Query("SELECT id, author, narrator FROM audiobooks")
    suspend fun getAllBookNameRows(): List<BookNameRow>

    @Query("SELECT id, author AS name FROM works")
    suspend fun getAllWorkAuthorRows(): List<PersonNameRow>

    @Query("SELECT id, narrator AS name FROM editions")
    suspend fun getAllEditionNarratorRows(): List<PersonNameRow>

    @Query("UPDATE audiobooks SET author = :author, narrator = :narrator WHERE id = :id")
    suspend fun updateBookNames(id: String, author: String, narrator: String)

    @Query("UPDATE works SET author = :author WHERE id = :id")
    suspend fun updateWorkAuthor(id: String, author: String)

    @Query("UPDATE editions SET narrator = :narrator WHERE id = :id")
    suspend fun updateEditionNarrator(id: String, narrator: String)

    // --- Persisted catalogue: Works + Sources (spec-23 T1, ADR-0007) -------

    /** One Work per normalized merge key — the merge-on-write lookup. */
    @Query("SELECT * FROM works WHERE mergeKey = :mergeKey AND mergeKey != '' LIMIT 1")
    suspend fun findWorkByMergeKey(mergeKey: String): WorkEntity?

    // REPLACE deletes the parent first, cascading to every known source.
    @androidx.room.Upsert
    suspend fun upsertWork(work: WorkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replaceWorkSource(workSource: WorkSourceEntity)

    @Query("SELECT * FROM work_sources WHERE id = :id LIMIT 1")
    suspend fun getWorkSourceById(id: String): WorkSourceEntity?

    @Query("SELECT * FROM work_sources WHERE workId = :workId AND sourceId = :sourceId AND sourceUrl = :sourceUrl")
    suspend fun getWorkSourcesForCarrier(workId: String, sourceId: String, sourceUrl: String): List<WorkSourceEntity>

    @Query("SELECT e.* FROM editions e WHERE e.id = :editionId AND (e.workId = :workId OR " +
        "EXISTS (SELECT 1 FROM library_entries le WHERE le.id = e.workId AND le.workId = :workId))")
    suspend fun getEditionForDomainWork(editionId: String, workId: String): EditionEntity?

    /** Missing evidence preserves a known link; contradictory evidence clears it. */
    @Transaction
    suspend fun upsertWorkSource(workSource: WorkSourceEntity) {
        val previous = getWorkSourceById(workSource.id)
        require(previous == null || (previous.workId == workSource.workId &&
            previous.sourceId == workSource.sourceId && previous.sourceUrl == workSource.sourceUrl)) {
            "WorkSource ID belongs to another carrier: ${workSource.id}"
        }
        val priorEdition = previous?.editionId?.let { getEditionForDomainWork(it, workSource.workId) }
        val claimedEdition = if (workSource.editionId == previous?.editionId) priorEdition
            else workSource.editionId?.let { getEditionForDomainWork(it, workSource.workId) }
        val editionId = when {
            claimedEdition == null -> priorEdition?.id
            priorEdition == null || priorEdition.id == claimedEdition.id -> claimedEdition.id
            priorEdition.narrator.isNotBlank() && claimedEdition.narrator.isNotBlank() &&
                priorEdition.narrator != claimedEdition.narrator -> null
            priorEdition.language.isNotBlank() && claimedEdition.language.isNotBlank() &&
                priorEdition.language != claimedEdition.language -> null
            // A partial repeat cannot erase a voice or language already proved by this carrier.
            (priorEdition.narrator.isNotBlank() && claimedEdition.narrator.isBlank()) ||
                (priorEdition.language.isNotBlank() && claimedEdition.language.isBlank()) -> priorEdition.id
            priorEdition.narrator.isBlank() && claimedEdition.narrator.isNotBlank() ||
                priorEdition.language.isBlank() && claimedEdition.language.isNotBlank() -> claimedEdition.id
            else -> null
        }
        val conflict = previous?.editionEvidenceConflict == true || workSource.editionEvidenceConflict ||
            (priorEdition != null && claimedEdition != null && editionId == null)
        replaceWorkSource(workSource.copy(editionId = editionId.takeUnless { conflict }, editionEvidenceConflict = conflict))
    }

    /** Update only this carrier after its physical Source has been materialized. */
    @Transaction
    suspend fun linkWorkSourceEdition(workId: String, sourceId: String, sourceUrl: String, editionId: String) {
        getWorkSourcesForCarrier(workId, sourceId, sourceUrl).forEach { upsertWorkSource(it.copy(editionId = editionId)) }
    }

    /** Conflicting observations invalidate this page's proof, not its stored playback graph. */
    @Transaction
    suspend fun invalidateWorkSourceEdition(workId: String, sourceId: String, sourceUrl: String) {
        getWorkSourcesForCarrier(workId, sourceId, sourceUrl).forEach { replaceWorkSource(it.copy(editionId = null, editionEvidenceConflict = true)) }
    }

    @Query("UPDATE work_sources SET editionId = :newId WHERE editionId = :oldId")
    suspend fun reparentWorkSourceEditions(oldId: String, newId: String?)

    /** Preserve catalogue identity when its personal anchor leaves the library. */
    @Transaction
    suspend fun retainCatalogEditionsForRemovedEntry(bookId: String) {
        val entry = libraryEntryById(bookId) ?: return
        if (getWorkById(entry.workId) == null) return
        val proven = getWorkSourcesForWorkSync(entry.workId).mapNotNull { it.editionId }.toSet()
        editionsForAnchor(bookId).filter { it.id in proven }.forEach { moveEditionToWork(it, entry.workId) }
    }

    @Transaction
    suspend fun moveEditionToWork(edition: EditionEntity, workId: String) {
        insertEdition(edition.copy(workId = workId))
        getEditionFacet(edition.id)?.let { f ->
            mergeEditionFacet(f.editionId, workId, f.narratorId, f.language, f.durationSeconds,
                f.durationBucketId, f.chapterCount, f.isAbridged, f.availabilityAvailable,
                f.availabilityObservedAtMillis, f.availabilityTtlSeconds, f.updatedAt)
        }
    }

    /**
     * #388 — transactional work+source pair. The `work_sources` FK requires
     * the parent `works` row to exist; a bare `upsertWorkSource` with a
     * missing `workId` throws `SQLITE_CONSTRAINT_FOREIGNKEY` and crashes the
     * process (observed on «Сни» by Лесь Курбас). Wrapping both upserts in
     * one Room transaction makes the pair atomic and prevents interleaving
     * deletes from creating a dangling child.
     */
    @Transaction
    suspend fun upsertWorkWithSource(work: WorkEntity, workSource: WorkSourceEntity) {
        storeWorkWithSource(work, workSource, indexRowAbsent = false)
    }

    /** Only for a new Work checked against works_fts in the same snapshot transaction. */
    @Transaction
    suspend fun upsertUnindexedSnapshotWork(work: WorkEntity, workSource: WorkSourceEntity) {
        storeWorkWithSource(work, workSource, indexRowAbsent = true)
    }

    @Query("""
        SELECT EXISTS(SELECT 1 FROM library_entries WHERE workId = :workId)
           AND NOT EXISTS(SELECT 1 FROM works WHERE id = :workId)
    """)
    suspend fun hasBookOnlyEntryForCatalogWork(workId: String): Boolean

    private suspend fun storeWorkWithSource(
        work: WorkEntity, workSource: WorkSourceEntity, indexRowAbsent: Boolean
    ) {
        // A Book-only anchor may use its Book ID without a matching Work.
        // Creating a Work at that ID would reattach the entry through the join.
        check(!hasBookOnlyEntryForCatalogWork(work.id)) { "Catalog Work conflicts with an existing library entry" }
        upsertWork(work)
        upsertWorkSource(workSource)
        // #823 — the new Work joins the search index in the same transaction.
        rewriteWorkSearchIndex(work.id, indexRowAbsent)
    }

    /**
     * #388 — safe work_source upsert. If the parent Work does not exist
     * (blank-key book, tombstoned Work, or race), the FK would fail. We check
     * existence first and skip gracefully instead of crashing; callers that
     * need the source must ensure the Work exists.
     */
    @Transaction
    suspend fun safeUpsertWorkSource(workSource: WorkSourceEntity): Boolean {
        return try {
            if (getWorkById(workSource.workId) == null) {
                android.util.Log.w(
                    "AudiobookDao",
                    "safeUpsertWorkSource skipped: work ${workSource.workId} not found for source ${workSource.id}"
                )
                return false
            }
            upsertWorkSource(workSource)
            // #823 — an existing Work re-enumerated: its index row is
            // rewritten idempotently in the same transaction.
            refreshWorkSearchIndex(workSource.workId)
            true
        } catch (e: Exception) {
            android.util.Log.w("AudiobookDao", "safeUpsertWorkSource failed for ${workSource.id}: ${e.message}")
            false
        }
    }

    /** Publishes a catalogue claim without replacing an unrelated URL on an ID collision. */
    @Transaction
    suspend fun upsertSubmissionWorkSource(source: WorkSourceEntity): Boolean {
        val sameUrl = getWorkSourcesForCarrier(source.workId, source.sourceId, source.sourceUrl).firstOrNull()
        if (sameUrl != null) return safeUpsertWorkSource(source.copy(id = sameUrl.id))
        var id = source.id
        var suffix = 0
        while (getWorkSourceById(id) != null) {
            suffix++
            id = "${source.id}-$suffix"
        }
        return safeUpsertWorkSource(source.copy(id = id))
    }

    // --- Пошуковий індекс: FTS4 projection of the mirror (#822, #823) ------
    //
    // One row per mergeable Work, folded by SearchIndexNormalize on BOTH
    // sides (write folds here, read folds the query before MATCH). The index
    // is maintained only through these doors — never written directly by a
    // feature — so it can never drift from works/editions/edition_facets.

    @Query("INSERT INTO works_fts(workId, title, author, series, narrator) VALUES(:workId, :title, :author, :series, :narrator)")
    suspend fun insertWorkSearchRow(workId: String, title: String, author: String, series: String, narrator: String)

    @Query("DELETE FROM works_fts WHERE workId = :workId")
    suspend fun deleteWorkSearchRows(workId: String): Int

    /** Prefix-token MATCH over folded fields; rowid order = insertion order. */
    @Query("SELECT workId FROM works_fts WHERE works_fts MATCH :match ORDER BY rowid LIMIT :limit OFFSET :offset")
    suspend fun matchWorkSearch(match: String, limit: Int, offset: Int = 0): List<String>

    @Query("SELECT workId FROM works_fts WHERE title = :title ORDER BY rowid LIMIT :limit")
    suspend fun exactWorkSearch(title: String, limit: Int): List<String>

    @Query("SELECT workId, title, author, series, narrator FROM works_fts WHERE workId IN (:ids)")
    suspend fun workSearchDocuments(ids: List<String>): List<WorkSearchFtsEntity>

    /**
     * Bounded reads of the same index for one-edit recovery. Grouping is cheaper on
     * a miss. Keep it through the first page-sized rowid range: if every initial row
     * matched an anchor, the first query skipped grouping and the tail may be a miss.
     * Beyond that range probe both indexes only for unanchored works. Both branches
     * require two distinct nonempty names across editions and facets.
     */
    @Query(
        "SELECT rowid AS rowId, workId, title, author, series, narrator || ' ' || " +
            "COALESCE((SELECT GROUP_CONCAT(e.narrator, ' ') FROM editions e WHERE " +
            "(e.workId=works_fts.workId AND NOT EXISTS (SELECT 1 FROM library_entries le WHERE le.id=e.workId)) " +
            "OR e.workId IN (SELECT le.id FROM library_entries le WHERE le.workId=works_fts.workId)), '') || ' ' || " +
            "COALESCE((SELECT GROUP_CONCAT(f.narratorId, ' ') FROM edition_facets f WHERE f.workId = works_fts.workId), '') AS narrator " +
            "FROM works_fts WHERE rowid > :afterRowId AND (" +
            "title LIKE :a OR title LIKE :b OR title LIKE :c OR " +
            "author LIKE :a OR author LIKE :b OR author LIKE :c OR " +
            "series LIKE :a OR series LIKE :b OR series LIKE :c OR " +
            "narrator LIKE :a OR narrator LIKE :b OR narrator LIKE :c OR " +
            "CASE WHEN :afterRowId <= :limit THEN workId IN (" +
            "SELECT workId FROM (SELECT workId, narrator AS name FROM editions WHERE narrator != '' " +
            "UNION ALL SELECT workId, narratorId AS name FROM edition_facets WHERE narratorId != '') " +
            "GROUP BY workId HAVING MIN(name) != MAX(name)) " +
            "ELSE (SELECT COUNT(DISTINCT name) FROM (" +
            "SELECT narrator AS name FROM editions WHERE workId = works_fts.workId AND narrator != '' " +
            "UNION ALL SELECT narratorId AS name FROM edition_facets WHERE workId = works_fts.workId AND narratorId != ''" +
            ")) > 1 END " +
            ") ORDER BY rowid LIMIT :limit"
    )
    suspend fun workSearchCorrectionCandidates(a: String, b: String, c: String, limit: Int, afterRowId: Long): List<WorkSearchCandidateRow>

    @Query("SELECT COUNT(*) FROM works_fts")
    suspend fun workSearchRowCount(): Int

    @Query("SELECT id FROM works WHERE mergeKey != '' AND id NOT IN (SELECT workId FROM works_fts)")
    suspend fun missingWorkSearchIds(): List<String>

    @Query("SELECT id FROM works WHERE id > :afterWorkId ORDER BY id LIMIT :limit")
    suspend fun workSearchRepairIds(afterWorkId: String, limit: Int): List<String>

    /**
     * Split only identity supported by a full saved title or a freshly observed
     * source URL. Edition ids and their listening dependants stay untouched.
     * Unidentified claims remain on the legacy Work until their source returns.
     */
    @Transaction
    suspend fun reconcileCatalogVolume(work: WorkEntity, sourceId: String? = null, sourceUrl: String? = null) {
        val legacyKey = com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(work.title, work.author)
        if (work.mergeKey.isBlank() || work.mergeKey == legacyKey) return
        val legacy = findWorkByMergeKey(legacyKey) ?: return
        if (isBookTombstoned(legacy.id) || isBookTombstoned(work.id)) return
        if (getWorkById(work.id) == null) upsertWork(work)
        val owned = narrationsForWork(legacy.id).filter { book ->
            !isBookTombstoned(book.id) &&
                com.slukhayka.audiobooks.data.merge.MergeKey.catalogKeyFor(book.title, book.author, work.seriesTitle) == work.mergeKey
        }
        val knownCarriers = owned.flatMap { book ->
            getSourcesForBookSync(book.id).map { it.type to it.url } + listOf(
                com.slukhayka.audiobooks.data.source.sourceIdForUrl(book.sourceUrl) to book.sourceUrl
            )
        }.filter { it.second.isNotBlank() }.toSet()
        val movedEditions = mutableSetOf<String>()
        val movedClaimIds = mutableSetOf<String>()
        for (claim in getWorkSourcesForWorkSync(legacy.id)) {
            if (!((claim.sourceId to claim.sourceUrl) in knownCarriers ||
                    (claim.sourceId == sourceId && claim.sourceUrl == sourceUrl))) continue
            val baseId = "${work.id}|${claim.sourceId}|${Integer.toHexString(claim.sourceUrl.hashCode())}"
            var targetId = baseId
            var target = getWorkSourceById(targetId)
            var suffix = 0
            while (target != null && (target.workId != work.id || target.sourceId != claim.sourceId ||
                    target.sourceUrl != claim.sourceUrl)) {
                suffix++
                targetId = "$baseId-$suffix"
                target = getWorkSourceById(targetId)
            }
            // Retain newer metadata only when the occupied ID names this exact carrier.
            val transferred = if (target == null) {
                claim.copy(id = targetId, workId = work.id)
            } else {
                target.copy(editionEvidenceConflict = target.editionEvidenceConflict || claim.editionEvidenceConflict ||
                    (target.editionId != null && claim.editionId != null && target.editionId != claim.editionId),
                    editionId = when {
                    target.editionEvidenceConflict || claim.editionEvidenceConflict -> null
                    target.editionId == null -> claim.editionId
                    claim.editionId == null || claim.editionId == target.editionId -> target.editionId
                    else -> null
                })
            }
            replaceWorkSource(transferred)
            movedClaimIds += transferred.id
            transferred.editionId?.let { movedEditions += it }
            if (claim.id != targetId) deleteWorkSourceClaim(claim.id)
        }
        for (editionId in movedEditions) {
            val edition = getEditionById(editionId) ?: continue
            if (edition.workId != legacy.id) continue
            if (getWorkSourcesForWorkSync(legacy.id).any { it.editionId == editionId }) {
                // A fused catalogue Edition still serves another volume. It is not proof for this one.
                getWorkSourcesForWorkSync(work.id).filter { it.id in movedClaimIds && it.editionId == editionId }.forEach {
                    replaceWorkSource(it.copy(editionId = null, editionEvidenceConflict = true))
                }
            } else {
                moveEditionToWork(edition, work.id)
            }
        }
        for (book in owned) {
            val entry = libraryEntryById(book.id) ?: continue
            upsertLibraryEntry(entry.id, work.id, entry.isFavorite, entry.createdAt, entry.downloadProgress,
                entry.downloadState, preserveExistingDownloads = true, origin = entry.origin)
            getEditionForWork(book.id)?.id?.let { editionId ->
                getEditionFacet(editionId)?.let { f ->
                    mergeEditionFacet(f.editionId, work.id, f.narratorId, f.language, f.durationSeconds,
                        f.durationBucketId, f.chapterCount, f.isAbridged, f.availabilityAvailable,
                        f.availabilityObservedAtMillis, f.availabilityTtlSeconds, f.updatedAt)
                }
            }
        }
        refreshWorkSearchIndex(legacy.id)
        refreshWorkSearchIndex(work.id)
    }

    /** Stored audiobook titles survive a fused catalogue row; missing titles do not. */
    @Transaction
    suspend fun reconcileStoredCatalogVolumes(workId: String) {
        val legacy = getWorkById(workId) ?: return
        if (isBookTombstoned(workId)) return
        for (book in narrationsForWork(workId)) {
            val key = com.slukhayka.audiobooks.data.merge.MergeKey.catalogKeyFor(book.title, book.author, legacy.seriesTitle)
            if (key.isBlank() || key == legacy.mergeKey) continue
            reconcileCatalogVolume(legacy.copy(
                id = key, mergeKey = key, title = book.title, author = book.author,
                seriesIndex = legacy.seriesIndex.takeIf { book.title == legacy.title },
                coverImageUrl = book.coverImageUrl
            ))
        }
    }

    /** Local projection repair. Call successive pages outside the search path. */
    @Transaction
    suspend fun repairWorkSearchPage(afterWorkId: String = "", limit: Int = 100): List<String> {
        val ids = workSearchRepairIds(afterWorkId, limit.coerceIn(1, 500))
        ids.forEach {
            reconcileStoredCatalogVolumes(it)
            refreshWorkSearchIndex(it)
        }
        return ids
    }

    @Query("SELECT DISTINCT e.narrator FROM editions e WHERE e.narrator != '' AND (" +
        "(e.workId=:workId AND NOT EXISTS (SELECT 1 FROM library_entries le WHERE le.id=e.workId)) " +
        "OR e.workId IN (SELECT le.id FROM library_entries le WHERE le.workId=:workId)) " +
        "UNION SELECT narratorId FROM edition_facets WHERE workId=:workId AND narratorId IS NOT NULL AND narratorId != ''")
    suspend fun workSearchNarrators(workId: String): List<String>

    /** Owned Editions anchor to Library Entry ids rather than directly to Works. */
    @Query("SELECT e.rowid AS rowId, le.workId AS workId, e.narrator AS narrator " +
        "FROM editions e JOIN library_entries le ON le.id=e.workId " +
        "WHERE e.rowid>:afterRowId AND e.narrator!='' ORDER BY e.rowid LIMIT :limit")
    suspend fun ownedNarratorSearchRows(afterRowId: Long, limit: Int): List<OwnedNarratorSearchRow>

    @Query("SELECT narrator FROM editions WHERE workId = :workId AND narrator != '' LIMIT 1")
    suspend fun firstEditionNarrator(workId: String): String?

    @Query("SELECT narratorId FROM edition_facets WHERE workId = :workId AND narratorId IS NOT NULL AND narratorId != '' LIMIT 1")
    suspend fun firstFacetNarrator(workId: String): String?

    /**
     * Rewrites one Work's index row from the owning rows. Idempotent:
     * re-writing an unchanged Work yields the same row. Works without an
     * identity (blank mergeKey) are never indexed — a leftover row is
     * removed instead. ADR-0005: a tombstoned Work is never resurrected,
     * including through the index — its row is purged here, on every write
     * door that funnels through this refresh.
     *
     * #1002: the same purge refuses scam here, not in the callers — a Work
     * with no non-scam Source claim ([isIndexableWork]) is removed instead of
     * indexed. A new write path into the index therefore inherits the
     * invariant, and a row that slipped in through an older door is dropped
     * on the next refresh.
     */
    @Transaction
    suspend fun refreshWorkSearchIndex(workId: String) {
        rewriteWorkSearchIndex(workId, indexRowAbsent = false)
    }

    private suspend fun rewriteWorkSearchIndex(workId: String, indexRowAbsent: Boolean) {
        val work = getWorkById(workId) ?: return
        val sourceClaims = getWorkSourcesForWorkSync(workId)
        if (work.mergeKey.isBlank() || isBookTombstoned(work.id) ||
            !isIndexableWork(sourceClaims)
        ) {
            deleteWorkSearchRows(workId)
            return
        }
        val narrator = workSearchNarrators(workId).joinToString(" ")
        val knownEntries = narrationsForWork(workId)
        // A public claim may contribute text only while its Source row exists.
        // Account/session-backed and local descriptions cannot lend a hidden
        // match to a different public Source of the same Work.
        val catalogDescriptions = sourceClaims.asSequence().filter { claim ->
            !SourceRegistry.isScam(claim.sourceId) && claim.sourceId != "local" &&
                SourceRegistry.modeFor(claim.sourceId) == SourceAccessMode.DIRECT &&
                claim.sourceUrl.toHttpUrlOrNull()?.let { it.username.isEmpty() && it.password.isEmpty() } == true
        }.mapNotNull { it.catalogDescription?.take(4000)?.takeIf(String::isNotBlank) }.toList()
        // The FTS series column is secondary search text only. Actual series
        // display and membership continue to read works/series_members.
        val secondary = (listOfNotNull(work.seriesTitle, work.seriesIndex?.toString()) +
            catalogGenresForKeys(listOf(workId)).map { it.label } +
            knownEntries.flatMap { listOf(it.genre, it.description) } + catalogDescriptions)
            .filter { it.isNotBlank() }.distinct().joinToString(" ")
        if (!indexRowAbsent) deleteWorkSearchRows(workId)
        insertWorkSearchRow(
            workId = workId,
            title = SearchIndexNormalize.searchableTitleField(work.title),
            author = SearchIndexNormalize.personField(work.author),
            series = SearchIndexNormalize.searchableTitleField(secondary),
            narrator = SearchIndexNormalize.personField(narrator)
        )
    }

    /**
     * One-shot Kotlin backfill (tests, and any row the 47→48 migration
     * could not fold — the plan first numbered it 44→45): indexes every
     * mergeable Work missing from the FTS table. The
     * fold needs Kotlin, so SQL alone cannot do this — hence a door, not a
     * migration INSERT. Safe to replay; returns the number of rows indexed.
     */
    @Transaction
    suspend fun ensureWorkSearchBackfilled(): Int {
        val missing = missingWorkSearchIds()
        missing.forEach { refreshWorkSearchIndex(it) }
        return missing.size
    }

    // --- Spec-25: series universes (the lazy resolution cache) -------------
    // The universe rows, the series rows (with their universe anchor + order)
    // and the book→series memberships are the cache of the lazy resolution;
    // upserts are idempotent, so re-resolution is a no-op by construction.

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUniverse(universe: UniverseEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSeries(series: SeriesEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSeriesMember(member: SeriesMemberEntity)

    @Query("SELECT * FROM universes WHERE id = :id")
    suspend fun getUniverseById(id: String): UniverseEntity?

    /** Every cached series row — the context read matches across providers. */
    @Query("SELECT * FROM series")
    suspend fun getAllSeries(): List<SeriesEntity>

    /**
     * #734 / ADR-0041 — the «Серії» index corpus: only cycles the listener
     * actually has a book in, from BOTH the Work's own series fields and the
     * resolved series memberships. An enumerated-only cycle never appears.
     */
    @Query(
        "SELECT DISTINCT title, url FROM (" +
            "SELECT w.seriesTitle AS title, w.seriesUrl AS url " +
            "FROM works w JOIN library_entries le ON le.workId = w.id " +
            "WHERE w.seriesTitle IS NOT NULL AND w.seriesTitle != '' " +
            "AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST) " +
            "UNION " +
            "SELECT s.title AS title, s.url AS url " +
            "FROM series s " +
            "JOIN series_members sm ON sm.seriesId = s.id " +
            "JOIN library_entries le ON le.workId = sm.workId " +
            "WHERE s.title != '' AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST)" +
            ") ORDER BY title COLLATE NOCASE ASC"
    )
    suspend fun ownedSeriesIndexRows(): List<SeriesIndexRow>

    /** Owned series cards carry the joined Work identity for one-card-per-Work presentation. */
    @Query(BOOK_SELECT + " WHERE (w.seriesTitle=:title OR EXISTS (SELECT 1 FROM series_members sm JOIN series s ON s.id=sm.seriesId WHERE sm.workId=w.id AND s.title=:title)) AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST) ORDER BY w.seriesIndex IS NULL, w.seriesIndex ASC, w.title COLLATE NOCASE ASC, w.id ASC")
    suspend fun libraryBooksForSeries(title: String): List<BookRow>

    /**
     * #734 — the Дзеркало neighbours of one series: known Works the listener
     * does NOT own, offered as finds on the series page (import on tap).
     */
    @Query(
        "SELECT DISTINCT w.* FROM works w " +
            "LEFT JOIN series_members sm ON sm.workId = w.id " +
            "LEFT JOIN series s ON s.id = sm.seriesId " +
            "WHERE (w.seriesTitle = :title OR s.title = :title) " +
            "AND NOT EXISTS (SELECT 1 FROM library_entries le WHERE le.workId = w.id AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST)) " +
            "AND (:requireSource = 0 OR EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId=w.id)) " +
            "AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=w.id) " +
            "ORDER BY w.seriesIndex IS NULL, w.seriesIndex ASC, w.title COLLATE NOCASE ASC, w.id ASC"
    )
    suspend fun mirrorNeighboursForSeries(title: String, requireSource: Boolean = false): List<WorkEntity>

    /** The ordered series of one universe — precedes/follows come from neighbors. */
    @Query("SELECT * FROM series WHERE universeId = :universeId ORDER BY positionInUniverse ASC")
    suspend fun getSeriesInUniverse(universeId: String): List<SeriesEntity>

    @Query("SELECT * FROM series_members WHERE workId = :workId")
    suspend fun getSeriesMembersForWork(workId: String): List<SeriesMemberEntity>

    /** Drops every membership of one work — a re-resolution that moves the
     *  book to a different series replaces the old membership (spec-26 T9: a
     *  corrected universe must not leave the stale one behind). */
    @Query("DELETE FROM series_members WHERE workId = :workId")
    suspend fun deleteSeriesMembersForWork(workId: String)

    /**
     * Spec-26 T7 — all book→series memberships (the background refresh pass
     * enumerates the stale ones over the tier rule and re-resolves them by
     * priority).
     */
    @Query("SELECT * FROM series_members")
    suspend fun getAllSeriesMembers(): List<SeriesMemberEntity>

    @Query("SELECT sm.* FROM series_members sm JOIN series s ON s.id=sm.seriesId WHERE s.title=:title ORDER BY sm.position,sm.workId,sm.seriesId")
    suspend fun seriesMembersForTitle(title: String): List<SeriesMemberEntity>

    /** The work row by id — the background refresh pass re-resolves a stale
     *  membership straight from the work (title/author/series) without a
     *  library book. */
    @Query("SELECT * FROM works WHERE id = :workId LIMIT 1")
    suspend fun getWorkById(workId: String): WorkEntity?

    /** Every source carrying a Work, for the «Джерела» section (spec-23 T5). */
    @Query("SELECT * FROM work_sources WHERE workId = :workId ORDER BY addedAt ASC")
    fun observeWorkSourcesForWork(workId: String): Flow<List<WorkSourceEntity>>

    @Query("SELECT * FROM work_sources WHERE workId = :workId ORDER BY addedAt ASC")
    suspend fun getWorkSourcesForWorkSync(workId: String): List<WorkSourceEntity>

    @Query("SELECT * FROM work_sources WHERE workId IN (:workIds) " +
        "AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=work_sources.workId) " +
        "ORDER BY workId, addedAt ASC")
    suspend fun getWorkSourcesForWorksSync(workIds: List<String>): List<WorkSourceEntity>

    /** URL ownership is read as a fact, never inferred from title or missing author. */
    @Query("SELECT * FROM work_sources WHERE sourceUrl IN (:urls) ORDER BY addedAt ASC")
    suspend fun getWorkSourcesForUrlsSync(urls: List<String>): List<WorkSourceEntity>


    @Query("SELECT * FROM works ORDER BY addedAt DESC")
    fun observeWorks(): Flow<List<WorkEntity>>

    /**
     * ADR-0041 — the discovery pool of the Catalog Mirror: only Works that
     * still carry at least one Source claim in `work_sources`. Removing a
     * source (the scam purge, a shared tombstone) deletes its claims but keeps
     * the Work as the merge anchor; a claim-less Work can never be opened or
     * played, so no discovery surface may publish it as a card. A Work that
     * regains a claim reappears by itself.
     */
    @Query(
        """
        SELECT * FROM works
        WHERE EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId = works.id)
          AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId = works.id)
        ORDER BY addedAt DESC
        """
    )
    fun observeDiscoverableWorks(): Flow<List<WorkEntity>>

    @Query("SELECT * FROM works w WHERE EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId=w.id) AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=w.id) ORDER BY w.addedAt DESC,w.id ASC")
    fun observeCatalogWorks(): Flow<List<WorkEntity>>

    /** Only explicit refusals count. An unrecognised carrier remains a possible alternative. */
    @Query(
        """
        SELECT DISTINCT COALESCE(NULLIF(w.mergeKey, ''), w.id)
        FROM work_sources blocked JOIN works w ON w.id = blocked.workId
        WHERE blocked.sourceId IN (:refused)
          AND NOT EXISTS (
              SELECT 1 FROM work_sources other
              WHERE other.workId = w.id AND other.sourceId NOT IN (:refused)
          )
        """
    )
    fun observeRefusedOnlyWorkKeys(refused: List<String>): Flow<List<String>>

    /** Mirror genres are available before import. Keep personal descriptions bounded. */
    @Query(
        """
        SELECT COALESCE(NULLIF(w.mergeKey, ''), w.id) AS mergeKey,
               COALESCE(facets.genre, personal.genre) AS genre,
               COALESCE(NULLIF(TRIM(personal.description), ''), public.description) AS description
        FROM works w
        LEFT JOIN (
            SELECT workId, GROUP_CONCAT(displayName, ' · ') AS genre
            FROM (
                SELECT DISTINCT wg.workId, gf.displayName
                FROM work_genres wg JOIN genre_facets gf ON gf.id = wg.genreId
                WHERE TRIM(gf.displayName) != ''
                ORDER BY wg.workId, gf.displayName
            )
            GROUP BY workId
        ) facets ON facets.workId = w.id
        LEFT JOIN (
            SELECT le.workId, MAX(a.genre) AS genre,
                   MAX(CASE WHEN :withDescriptions THEN SUBSTR(a.description, 1, 1200) END) AS description
            FROM library_entries le JOIN audiobooks a ON a.id = le.id
            WHERE le.origin IN ($PERSONAL_ORIGIN_SQL_LIST)
            GROUP BY le.workId
        ) personal ON personal.workId = w.id
        LEFT JOIN (
            SELECT workId, MAX(SUBSTR(catalogDescription, 1, 1200)) AS description
            FROM work_sources WHERE :withDescriptions AND catalogDescription IS NOT NULL GROUP BY workId
        ) public ON public.workId = w.id
        WHERE facets.workId IS NOT NULL OR personal.workId IS NOT NULL OR public.description IS NOT NULL
        """
    )
    fun observeWorkFacts(withDescriptions: Boolean = true): Flow<List<WorkFacts>>

    @Query("SELECT COUNT(*) FROM works")
    suspend fun countWorks(): Int

    @Query("SELECT COUNT(*) FROM work_sources")
    suspend fun countWorkSources(): Int

    // --- Endless merged feed (spec-23 T4) --------------------------------

    /**
     * The endless feed's paging source: one row per Work with its source
     * count, newest first. Facet dimensions compose with AND and selected
     * values within one dimension compose with OR. Every predicate uses an
     * indexed projection relation; raw assertion text is never searched.
     */
    @Query(
        """
        $SOURCE_FILTER_CTE
        SELECT w.id AS workId, w.mergeKey, w.title, w.author, w.seriesTitle, w.seriesIndex,
               w.coverImageUrl, w.addedAt,
               (SELECT COUNT(*) FROM work_sources ws WHERE ws.workId = w.id) AS sourceCount,
               (SELECT GROUP_CONCAT(displayName, ' · ') FROM (SELECT DISTINCT gf.displayName FROM work_genres wg JOIN genre_facets gf ON gf.id=wg.genreId WHERE wg.workId=w.id ORDER BY gf.displayName ASC)) AS genre,
               COALESCE((SELECT GROUP_CONCAT(DISTINCT lang) FROM (
                   SELECT ef.language AS lang FROM edition_facets ef WHERE ef.workId=w.id AND ef.language IS NOT NULL AND ef.language != ''
                   UNION
                   SELECT e.language AS lang FROM editions e JOIN library_entries le ON le.id=e.workId WHERE le.workId=w.id AND e.language IS NOT NULL AND e.language != ''
               )), '') AS languages,
               COALESCE(
                   (SELECT MIN(COALESCE(ef.durationSeconds, CASE WHEN (:narratorActive=1 OR :unabridgedOnly=1) THEN
                       (SELECT ed.totalDurationSeconds FROM editions ed WHERE ed.id=ef.editionId AND ed.totalDurationSeconds>0)
                   END)) FROM edition_facets ef WHERE ef.workId=w.id
                     $EDITION_RENDITION_FILTER
                     $EDITION_SOURCE_FILTER
                     AND (:sourceActive=0 OR :playableNow=0 OR ($FRESH_EDITION_AVAILABILITY))
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND (:sourceActive=0 OR :playableNow=0)) OR ((:playableNow=0 OR ($FRESH_EDITION_AVAILABILITY)) $EDITION_LANGUAGE_FILTER))
                     $EDITION_CATALOG_LANGUAGE_FILTER
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND :catalogLanguageActive=0 AND :sourceActive=0) OR :durationActive=0 OR ef.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef.durationBucketId IS NULL))),
                   (SELECT MIN(e.totalDurationSeconds) FROM editions e JOIN library_entries le2 ON le2.id=e.workId WHERE le2.workId=w.id $LEGACY_EDITION_SOURCE_FILTER AND (:sourceActive=0 OR :playableNow=0) AND (:narratorActive=0 AND :unabridgedOnly=0) AND e.totalDurationSeconds > 0 AND (:catalogLanguageActive=0 OR COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,'')) IN (:catalogLanguages) OR (:includeUnknown=1 AND (COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,'')) IS NULL OR COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,''))=''))) AND (:catalogLanguageActive=0 OR :durationActive=0 OR EXISTS (SELECT 1 FROM edition_facets ef2 WHERE ef2.editionId=e.id AND (ef2.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef2.durationBucketId IS NULL))) OR (:includeUnknown=1 AND NOT EXISTS (SELECT 1 FROM edition_facets ef2 WHERE ef2.editionId=e.id))))
               ) AS durationSeconds,
               COALESCE(
                   (SELECT MAX(COALESCE(ef.durationSeconds, CASE WHEN (:narratorActive=1 OR :unabridgedOnly=1) THEN
                       (SELECT ed.totalDurationSeconds FROM editions ed WHERE ed.id=ef.editionId AND ed.totalDurationSeconds>0)
                   END)) FROM edition_facets ef WHERE ef.workId=w.id
                     $EDITION_RENDITION_FILTER
                     $EDITION_SOURCE_FILTER
                     AND (:sourceActive=0 OR :playableNow=0 OR ($FRESH_EDITION_AVAILABILITY))
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND (:sourceActive=0 OR :playableNow=0)) OR ((:playableNow=0 OR ($FRESH_EDITION_AVAILABILITY)) $EDITION_LANGUAGE_FILTER))
                     $EDITION_CATALOG_LANGUAGE_FILTER
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND :catalogLanguageActive=0 AND :sourceActive=0) OR :durationActive=0 OR ef.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef.durationBucketId IS NULL))),
                   (SELECT MAX(e.totalDurationSeconds) FROM editions e JOIN library_entries le2 ON le2.id=e.workId WHERE le2.workId=w.id $LEGACY_EDITION_SOURCE_FILTER AND (:sourceActive=0 OR :playableNow=0) AND (:narratorActive=0 AND :unabridgedOnly=0) AND e.totalDurationSeconds > 0 AND (:catalogLanguageActive=0 OR COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,'')) IN (:catalogLanguages) OR (:includeUnknown=1 AND (COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,'')) IS NULL OR COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,''))=''))) AND (:catalogLanguageActive=0 OR :durationActive=0 OR EXISTS (SELECT 1 FROM edition_facets ef2 WHERE ef2.editionId=e.id AND (ef2.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef2.durationBucketId IS NULL))) OR (:includeUnknown=1 AND NOT EXISTS (SELECT 1 FROM edition_facets ef2 WHERE ef2.editionId=e.id))))
               ) AS durationMaxSeconds,
               -- #831 AC2/AC3 — the shared-library origin, resolved IN the
               -- page query. `CommunityOriginClassifier` is the policy; this
               -- is only the fact it classifies: does ANY of the Work's
               -- Sources carry the registered community group's link? The
               -- comparison is canonical (lower-case, no trailing slash), the
               -- same shape `isRegisteredGroupLink` accepts, so the two never
               -- disagree about what "the group link" means.
               EXISTS (
                   SELECT 1 FROM work_sources ws2
                   WHERE ws2.workId = w.id
                     AND ws2.sourceUrl IS NOT NULL
                     AND LOWER(RTRIM(ws2.sourceUrl, '/')) IN (
                         'https://t.me/slukhayka', 'http://t.me/slukhayka',
                         't.me/slukhayka'
                     )
               ) AS fromSharedLibrary,
               CASE WHEN :sourceActive=1 OR :narratorActive=1 OR :unabridgedOnly=1 OR :durationActive=1 OR :catalogLanguageActive=1 OR :playableNow=1 THEN COALESCE((
                   SELECT ef.editionId FROM edition_facets ef
                   WHERE ef.workId=w.id
                     $EDITION_RENDITION_FILTER
                     $EDITION_SOURCE_FILTER
                     AND (:playableNow=0 OR ($FRESH_EDITION_AVAILABILITY))
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND :playableNow=0) OR (1=1 $EDITION_LANGUAGE_FILTER))
                     $EDITION_CATALOG_LANGUAGE_FILTER
                     $EDITION_DURATION_FILTER
                   ORDER BY ef.updatedAt DESC, ef.editionId ASC LIMIT 1
               ), (
                   SELECT e.id FROM editions e
                   WHERE e.workId IN (SELECT w.id UNION ALL SELECT le.id FROM library_entries le WHERE le.workId=w.id)
                     $LEGACY_EDITION_SOURCE_FILTER
                     AND :playableNow=0 AND (:narratorActive=0 AND :unabridgedOnly=0)
                     AND NOT EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.editionId=e.id)
                     AND (:durationActive=0 OR :includeUnknown=1)
                     AND (:catalogLanguageActive=0 OR e.language IN (:catalogLanguages) OR (:includeUnknown=1 AND (e.language IS NULL OR e.language='')))
                   ORDER BY e.id ASC LIMIT 1
               )) ELSE NULL END AS matchingEditionId
        FROM works w
        -- ADR-0041: the endless feed is a discovery surface of the Catalog
        -- Mirror — a Work whose every Source claim was removed (scam purge,
        -- shared tombstone) can never be opened and is not publishable.
        $WORK_FEED_FILTER
          $REQUIRED_MATCHING_EDITION
        ORDER BY w.addedAt DESC, w.id ASC
        """
    )
    fun pagedWorksFeedRecent(
        genreIds: List<String>, genreActive: Int,
        durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int,
        languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int = 0,
        hideFinished: Int = 0,
        catalogLanguages: List<String> = emptyList(), catalogLanguageActive: Int = 0,
        includeUnknown: Int = 0,
        playableNow: Int = 0, availabilityNowMillis: Long = 0L,
        narratorIds: List<String> = emptyList(), narratorActive: Int = 0,
        unabridgedOnly: Int = 0, unplayedOnly: Int = 0,
        sourceIds: List<String> = emptyList(), sourceActive: Int = 0
    ): PagingSource<Int, WorkFeedRow>

    /** Same feed, sorted by title (stable tiebreak: addedAt DESC). */
    @Query(
        """
        $SOURCE_FILTER_CTE
        SELECT w.id AS workId, w.mergeKey, w.title, w.author, w.seriesTitle, w.seriesIndex,
               w.coverImageUrl, w.addedAt,
               (SELECT COUNT(*) FROM work_sources ws WHERE ws.workId = w.id) AS sourceCount,
               (SELECT GROUP_CONCAT(displayName, ' · ') FROM (SELECT DISTINCT gf.displayName FROM work_genres wg JOIN genre_facets gf ON gf.id=wg.genreId WHERE wg.workId=w.id ORDER BY gf.displayName ASC)) AS genre,
               COALESCE((SELECT GROUP_CONCAT(DISTINCT lang) FROM (
                   SELECT ef.language AS lang FROM edition_facets ef WHERE ef.workId=w.id AND ef.language IS NOT NULL AND ef.language != ''
                   UNION
                   SELECT e.language AS lang FROM editions e JOIN library_entries le ON le.id=e.workId WHERE le.workId=w.id AND e.language IS NOT NULL AND e.language != ''
               )), '') AS languages,
               COALESCE(
                   (SELECT MIN(COALESCE(ef.durationSeconds, CASE WHEN (:narratorActive=1 OR :unabridgedOnly=1) THEN
                       (SELECT ed.totalDurationSeconds FROM editions ed WHERE ed.id=ef.editionId AND ed.totalDurationSeconds>0)
                   END)) FROM edition_facets ef WHERE ef.workId=w.id
                     $EDITION_RENDITION_FILTER
                     $EDITION_SOURCE_FILTER
                     AND (:sourceActive=0 OR :playableNow=0 OR ($FRESH_EDITION_AVAILABILITY))
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND (:sourceActive=0 OR :playableNow=0)) OR ((:playableNow=0 OR ($FRESH_EDITION_AVAILABILITY)) $EDITION_LANGUAGE_FILTER))
                     $EDITION_CATALOG_LANGUAGE_FILTER
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND :catalogLanguageActive=0 AND :sourceActive=0) OR :durationActive=0 OR ef.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef.durationBucketId IS NULL))),
                   (SELECT MIN(e.totalDurationSeconds) FROM editions e JOIN library_entries le2 ON le2.id=e.workId WHERE le2.workId=w.id $LEGACY_EDITION_SOURCE_FILTER AND (:sourceActive=0 OR :playableNow=0) AND (:narratorActive=0 AND :unabridgedOnly=0) AND e.totalDurationSeconds > 0 AND (:catalogLanguageActive=0 OR COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,'')) IN (:catalogLanguages) OR (:includeUnknown=1 AND (COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,'')) IS NULL OR COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,''))=''))) AND (:catalogLanguageActive=0 OR :durationActive=0 OR EXISTS (SELECT 1 FROM edition_facets ef2 WHERE ef2.editionId=e.id AND (ef2.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef2.durationBucketId IS NULL))) OR (:includeUnknown=1 AND NOT EXISTS (SELECT 1 FROM edition_facets ef2 WHERE ef2.editionId=e.id))))
               ) AS durationSeconds,
               COALESCE(
                   (SELECT MAX(COALESCE(ef.durationSeconds, CASE WHEN (:narratorActive=1 OR :unabridgedOnly=1) THEN
                       (SELECT ed.totalDurationSeconds FROM editions ed WHERE ed.id=ef.editionId AND ed.totalDurationSeconds>0)
                   END)) FROM edition_facets ef WHERE ef.workId=w.id
                     $EDITION_RENDITION_FILTER
                     $EDITION_SOURCE_FILTER
                     AND (:sourceActive=0 OR :playableNow=0 OR ($FRESH_EDITION_AVAILABILITY))
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND (:sourceActive=0 OR :playableNow=0)) OR ((:playableNow=0 OR ($FRESH_EDITION_AVAILABILITY)) $EDITION_LANGUAGE_FILTER))
                     $EDITION_CATALOG_LANGUAGE_FILTER
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND :catalogLanguageActive=0 AND :sourceActive=0) OR :durationActive=0 OR ef.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef.durationBucketId IS NULL))),
                   (SELECT MAX(e.totalDurationSeconds) FROM editions e JOIN library_entries le2 ON le2.id=e.workId WHERE le2.workId=w.id $LEGACY_EDITION_SOURCE_FILTER AND (:sourceActive=0 OR :playableNow=0) AND (:narratorActive=0 AND :unabridgedOnly=0) AND e.totalDurationSeconds > 0 AND (:catalogLanguageActive=0 OR COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,'')) IN (:catalogLanguages) OR (:includeUnknown=1 AND (COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,'')) IS NULL OR COALESCE((SELECT NULLIF(ef2.language,'') FROM edition_facets ef2 WHERE ef2.editionId=e.id), NULLIF(e.language,''))=''))) AND (:catalogLanguageActive=0 OR :durationActive=0 OR EXISTS (SELECT 1 FROM edition_facets ef2 WHERE ef2.editionId=e.id AND (ef2.durationBucketId IN (:durationBucketIds) OR (:includeUnknown=1 AND ef2.durationBucketId IS NULL))) OR (:includeUnknown=1 AND NOT EXISTS (SELECT 1 FROM edition_facets ef2 WHERE ef2.editionId=e.id))))
               ) AS durationMaxSeconds,
               -- #831 AC2/AC3 — the shared-library origin, resolved IN the
               -- page query. `CommunityOriginClassifier` is the policy; this
               -- is only the fact it classifies: does ANY of the Work's
               -- Sources carry the registered community group's link? The
               -- comparison is canonical (lower-case, no trailing slash), the
               -- same shape `isRegisteredGroupLink` accepts, so the two never
               -- disagree about what "the group link" means.
               EXISTS (
                   SELECT 1 FROM work_sources ws2
                   WHERE ws2.workId = w.id
                     AND ws2.sourceUrl IS NOT NULL
                     AND LOWER(RTRIM(ws2.sourceUrl, '/')) IN (
                         'https://t.me/slukhayka', 'http://t.me/slukhayka',
                         't.me/slukhayka'
                     )
               ) AS fromSharedLibrary,
               CASE WHEN :sourceActive=1 OR :narratorActive=1 OR :unabridgedOnly=1 OR :durationActive=1 OR :catalogLanguageActive=1 OR :playableNow=1 THEN COALESCE((
                   SELECT ef.editionId FROM edition_facets ef
                   WHERE ef.workId=w.id
                     $EDITION_RENDITION_FILTER
                     $EDITION_SOURCE_FILTER
                     AND (:playableNow=0 OR ($FRESH_EDITION_AVAILABILITY))
                     AND ((:narratorActive=0 AND :unabridgedOnly=0 AND :playableNow=0) OR (1=1 $EDITION_LANGUAGE_FILTER))
                     $EDITION_CATALOG_LANGUAGE_FILTER
                     $EDITION_DURATION_FILTER
                   ORDER BY ef.updatedAt DESC, ef.editionId ASC LIMIT 1
               ), (
                   SELECT e.id FROM editions e
                   WHERE e.workId IN (SELECT w.id UNION ALL SELECT le.id FROM library_entries le WHERE le.workId=w.id)
                     $LEGACY_EDITION_SOURCE_FILTER
                     AND :playableNow=0 AND (:narratorActive=0 AND :unabridgedOnly=0)
                     AND NOT EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.editionId=e.id)
                     AND (:durationActive=0 OR :includeUnknown=1)
                     AND (:catalogLanguageActive=0 OR e.language IN (:catalogLanguages) OR (:includeUnknown=1 AND (e.language IS NULL OR e.language='')))
                   ORDER BY e.id ASC LIMIT 1
               )) ELSE NULL END AS matchingEditionId
        FROM works w
        -- ADR-0041: the endless feed is a discovery surface of the Catalog
        -- Mirror — a Work whose every Source claim was removed (scam purge,
        -- shared tombstone) can never be opened and is not publishable.
        $WORK_FEED_FILTER
          $REQUIRED_MATCHING_EDITION
        ORDER BY w.title COLLATE NOCASE ASC, w.addedAt DESC, w.id ASC
        """
    )
    fun pagedWorksFeedByTitle(
        genreIds: List<String>, genreActive: Int,
        durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int,
        languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int = 0,
        hideFinished: Int = 0,
        catalogLanguages: List<String> = emptyList(), catalogLanguageActive: Int = 0,
        includeUnknown: Int = 0,
        playableNow: Int = 0, availabilityNowMillis: Long = 0L,
        narratorIds: List<String> = emptyList(), narratorActive: Int = 0,
        unabridgedOnly: Int = 0, unplayedOnly: Int = 0,
        sourceIds: List<String> = emptyList(), sourceActive: Int = 0
    ): PagingSource<Int, WorkFeedRow>

    @Query("""
        $SOURCE_FILTER_CTE
        SELECT COUNT(*)
        FROM works w
        -- ADR-0041: the endless feed is a discovery surface of the Catalog
        -- Mirror — a Work whose every Source claim was removed (scam purge,
        -- shared tombstone) can never be opened and is not publishable.
        $WORK_FEED_FILTER
          $REQUIRED_MATCHING_EDITION
        """)
    fun observeFilteredWorkCount(genreIds: List<String>, genreActive: Int,
        durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int,
        languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int = 0, hideFinished: Int = 0,
        catalogLanguages: List<String> = emptyList(), catalogLanguageActive: Int = 0,
        includeUnknown: Int = 0,
        playableNow: Int = 0, availabilityNowMillis: Long = 0L,
        narratorIds: List<String> = emptyList(), narratorActive: Int = 0,
        unabridgedOnly: Int = 0, unplayedOnly: Int = 0,
        sourceIds: List<String> = emptyList(), sourceActive: Int = 0): Flow<Int>

    @Query("SELECT COUNT(*) FROM works w WHERE EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId=w.id) AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=w.id)")
    fun observeCatalogWorkCount(): Flow<Int>

    // Bookmarks (ADR-0007: anchored to the Edition)
    @Query("SELECT * FROM bookmarks WHERE id = :bookmarkId LIMIT 1")
    suspend fun getBookmarkById(bookmarkId: Long): BookmarkEntity?

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY timestampSeconds ASC")
    fun getBookmarksForBook(bookId: String): Flow<List<BookmarkEntity>>

    /** #470 — the auto-repair destructiveness precheck reads bookmarks once. */
    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId LIMIT 1")
    suspend fun getBookmarksForBookSync(bookId: String): List<BookmarkEntity>

    @Query("SELECT * FROM bookmarks WHERE editionId = :editionId ORDER BY timestampSeconds ASC")
    fun getBookmarksForEdition(editionId: String): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun getAllBookmarks(): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE id = :bookmarkId")
    suspend fun deleteBookmark(bookmarkId: Long)

    // Cascade book deletion (spec #8 ticket T2): the entities have no FK
    // constraints, so deletion is coordinated explicitly by the repository.
    @Query("DELETE FROM chapters WHERE bookId = :bookId")
    suspend fun deleteChaptersForBook(bookId: String)

    @Query("DELETE FROM bookmarks WHERE bookId = :bookId")
    suspend fun deleteBookmarksForBook(bookId: String)

    @Query("DELETE FROM playback_progress WHERE bookId = :bookId")
    suspend fun deletePlaybackProgressForBook(bookId: String)

    // --- The scam purge's Edition-scoped deletes (ADR-0007 keys) -----------

    @Query("DELETE FROM chapters WHERE editionId = :editionId")
    suspend fun deleteChaptersForEdition(editionId: String)

    @Query("DELETE FROM bookmarks WHERE editionId = :editionId")
    suspend fun deleteBookmarksForEdition(editionId: String)

    @Query("DELETE FROM playback_progress WHERE editionId = :editionId")
    suspend fun deletePlaybackProgressForEdition(editionId: String)

    /**
     * #445 — the explicitly confirmed repair door for a Chapter topology that
     * was imported incorrectly. All chapter-scoped state changes together, so
     * process death cannot leave a new Chapter list paired with old progress
     * or downloaded tracks. Work, Library Entry and Source rows are untouched.
     */
    @Transaction
    suspend fun replaceConfirmedChapterStructure(
        bookId: String,
        chapters: List<ChapterEntity>,
        tracks: List<SourceTrackEntity>,
        totalDurationSeconds: Long,
        edition: EditionEntity
    ) {
        deleteCorrection(ChapterOrder.key(bookId), "FIELD")
        deletePlaybackProgressForBook(bookId)
        deleteBookmarksForBook(bookId)
        deleteTracksForBook(bookId)
        deleteChaptersForBook(bookId)
        insertChapters(chapters)
        insertTracks(tracks)
        updateBookStats(bookId, chapters.size, totalDurationSeconds)
        replaceEdition(edition.copy(totalChapters = chapters.size, totalDurationSeconds = totalDurationSeconds))
        updateDownloadStateWithState(bookId, isDownloaded = false, progress = 0f, state = DownloadState.IDLE)
    }

    /**
     * Replace a single mis-imported navigation cue, retaining listener state.
     * Compare the full old topology inside the transaction: an import/download
     * racing the network fetch must never be overwritten by automatic repair.
     */
    @Transaction
    suspend fun repairNavigationOnlyChapter(
        source: SourceEntity,
        edition: EditionEntity,
        oldChapter: ChapterEntity,
        oldTrack: SourceTrackEntity,
        chapters: List<ChapterEntity>,
        tracks: List<SourceTrackEntity>,
        totalDurationSeconds: Long
    ): Boolean {
        val bookId = source.bookId
        if (getAudiobookById(bookId) == null || getEditionForWork(bookId) != edition ||
            getSourcesForBookSync(bookId) != listOf(source) ||
            getChaptersListForBook(bookId) != listOf(oldChapter) ||
            getTracksForSourceSync(source.id) != listOf(oldTrack)
        ) return false
        require(chapters.isNotEmpty() && chapters.size == tracks.size)
        require(chapters.first().id == oldChapter.id && tracks.first().id == oldTrack.id)
        require(chapters.map { it.chapterIndex } == chapters.indices.toList())
        require(tracks.map { it.trackIndex } == tracks.indices.toList())
        require(chapters.all { it.bookId == bookId && it.editionId == edition.id })
        require(tracks.all { it.sourceId == source.id })
        insertChapters(chapters)
        insertTracks(tracks)
        updateBookStats(bookId, chapters.size, totalDurationSeconds)
        replaceEdition(edition.copy(totalChapters = chapters.size, totalDurationSeconds = totalDurationSeconds))
        getEditionFacet(edition.id)?.let { facet ->
            // COALESCE-based normal enrichment cannot clear the click's false
            // duration/availability. Replace just this derived projection in
            // the same transaction, retaining its bibliographic fields.
            deleteEditionFacet(edition.id)
            mergeEditionFacet(
                editionId = facet.editionId, workId = facet.workId,
                narratorId = facet.narratorId, language = facet.language,
                durationSeconds = totalDurationSeconds.takeIf { it > 0 },
                durationBucketId = null, chapterCount = chapters.size,
                isAbridged = facet.isAbridged, availabilityAvailable = null,
                availabilityObservedAtMillis = null, availabilityTtlSeconds = null,
                updatedAt = System.currentTimeMillis()
            )
        }
        // Time spent hearing the click is not progress through the recording.
        getPlaybackProgressSyncByEdition(edition.id)?.let { progress ->
            savePlaybackProgress(progress.copy(currentChapterIndex = 0, currentPositionSeconds = 0L, isCompleted = false))
        }
        updateDownloadStateWithState(bookId, isDownloaded = false, progress = 0f, state = DownloadState.IDLE)
        return true
    }

    @Query("DELETE FROM audiobooks WHERE id = :bookId")
    suspend fun deleteAudiobook(bookId: String)

    // --- Spec-27 (#184) BUG-002: the one-time duplicate-Work merge ---------
    // The DuplicateWorkMerger collapses library rows that share a hardened
    // Work identity; these two deletes finish the loser row after its
    // progress/bookmarks/sources/entries have been re-pointed. Deleting the
    // works row also cascades its original work_sources rows (FK CASCADE).

    @Query("DELETE FROM works WHERE id = :workId")
    suspend fun deleteWork(workId: String)

    @Query("DELETE FROM editions WHERE workId = :workId")
    suspend fun deleteEditionRowsForWork(workId: String)

    @Transaction
    suspend fun deleteEditionsForWork(workId: String) {
        editionsForAnchor(workId).forEach { reparentWorkSourceEditions(it.id, null) }
        deleteEditionRowsForWork(workId)
    }

    @Query("SELECT * FROM editions WHERE workId = :workId")
    suspend fun editionsForAnchor(workId: String): List<EditionEntity>

    /**
     * ADR-0037 §4 (spec-49 T3) — the Narration Claim re-derives the Edition
     * id when the listener's claim fills the narrator (the id carries the
     * narrator); this drops the stale old-id row so one Edition owns the
     * rendition (chapters re-parent onto the new id by the caller).
     */
    @Query("DELETE FROM editions WHERE id = :editionId")
    suspend fun deleteEditionRowById(editionId: String)

    @Transaction
    suspend fun deleteEditionById(editionId: String) {
        reparentWorkSourceEditions(editionId, null)
        deleteEditionRowById(editionId)
    }

    // Playback Progress (ADR-0007: keyed by Edition; the bookId variants are
    // book-scoped conveniences over the kept expand column).
    @Query("SELECT * FROM playback_progress WHERE bookId = :bookId ORDER BY lastListenedAt DESC LIMIT 1")
    fun getPlaybackProgress(bookId: String): Flow<PlaybackProgressEntity?>

    @Query("SELECT * FROM playback_progress WHERE editionId = :editionId")
    fun getPlaybackProgressByEdition(editionId: String): Flow<PlaybackProgressEntity?>

    @Query("SELECT * FROM playback_progress WHERE bookId = :bookId ORDER BY lastListenedAt DESC LIMIT 1")
    suspend fun getPlaybackProgressSync(bookId: String): PlaybackProgressEntity?

    @Query("SELECT * FROM playback_progress WHERE editionId = :editionId")
    suspend fun getPlaybackProgressSyncByEdition(editionId: String): PlaybackProgressEntity?

    @Query("UPDATE playback_progress SET lastPausedAtEpochMs = :pausedAt WHERE bookId = :bookId")
    suspend fun updatePausedAt(bookId: String, pausedAt: Long?)

    @Query("SELECT * FROM playback_progress ORDER BY lastListenedAt DESC")
    fun getAllPlaybackProgress(): Flow<List<PlaybackProgressEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePlaybackProgress(progress: PlaybackProgressEntity)

    @Query(
        BOOK_SELECT + " WHERE le.isFavorite = 1 " +
            "AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST) ORDER BY a.title ASC"
    )
    fun getFavoriteAudiobooks(): Flow<List<BookRow>>

    @Query("UPDATE library_entries SET isFavorite = :isFavorite WHERE id = :bookId")
    suspend fun setFavorite(bookId: String, isFavorite: Boolean)

    // --- Library Entries (ADR-0009) ----------------------------------------

    /**
     * True upsert: on a fresh row everything lands; on an existing row the
     * link, the download columns and — for an incoming PERSONAL origin only —
     * the origin update, while the user's isFavorite and the original createdAt
     * never reset on a re-sync. Catalogue enrichment preserves download state
     * atomically, including concurrent queue writes.
     *
     * ADR-0063 — the "this book is in the library" write. Its default origin is
     * Personal Intent because the three doorways that call it
     * (submitted link, YouTube submission, local import) are explicit; the ONE
     * automatic caller (the catalogue-section mirror) passes
     * [com.slukhayka.audiobooks.data.entries.LibraryEntryOrigin.CATALOG_SYNC],
     * and the conflict arm below can never downgrade a personal row.
     */
    @Transaction
    suspend fun upsertLibraryEntry(
        id: String,
        workId: String,
        isFavorite: Boolean,
        createdAt: Long,
        downloadProgress: Float,
        downloadState: String = com.slukhayka.audiobooks.data.db.DownloadState.IDLE,
        preserveExistingDownloads: Boolean = false,
        origin: String = com.slukhayka.audiobooks.data.entries.LibraryEntryOrigin.EXPLICIT_SAVE.name
    ) {
        val existing = libraryEntryById(id)
        val personal = LibraryEntryOrigin.entries.any { it.name == origin && LibraryEntryOriginPolicy.isPersonal(it) }
        val downloads = existing?.takeIf { preserveExistingDownloads }
        storeLibraryEntry(
            LibraryEntryEntity(
                id = id, workId = workId,
                origin = if (existing == null || personal) origin else existing.origin,
                isFavorite = existing?.isFavorite ?: isFavorite,
                createdAt = existing?.createdAt ?: createdAt,
                downloadProgress = downloads?.downloadProgress ?: downloadProgress,
                downloadState = downloads?.downloadState ?: downloadState
            )
        )
    }

    @Query("DELETE FROM library_entries WHERE id = :bookId")
    suspend fun deleteLibraryEntry(bookId: String)

    // ADR-0047 / #867 — the «Імпортоване» queue: the links whose origin the
    // data does not recover, newest first.
    @Query("SELECT * FROM library_entries WHERE origin = :origin ORDER BY createdAt DESC")
    suspend fun libraryEntriesWithOrigin(origin: String): List<LibraryEntryEntity>

    /**
     * ADR-0047 §4 / ADR-0063 — the «Імпортоване» queue with the title the
     * screen renders, so the triage tab never reaches into the personal
     * library flow (which no longer contains these rows) for a label.
     */
    @Query(
        "SELECT le.id AS bookId, " +
            "COALESCE(NULLIF(w.title, ''), a.title, '') AS title " +
            "FROM library_entries le " +
            "LEFT JOIN works w ON w.id = le.workId " +
            "LEFT JOIN audiobooks a ON a.id = le.id " +
            "WHERE le.origin = :origin ORDER BY le.createdAt DESC"
    )
    suspend fun triageRowsWithOrigin(origin: String): List<TriageRow>

    @Query("UPDATE library_entries SET origin = :origin WHERE id = :bookId")
    suspend fun updateLibraryEntryOrigin(bookId: String, origin: String)

    @Query("SELECT * FROM library_entries WHERE id = :bookId LIMIT 1")
    suspend fun libraryEntryById(bookId: String): LibraryEntryEntity?

    /** ADR-0063 — does this book currently carry a personal link? */
    @Query("SELECT * FROM library_entries WHERE id = :bookId LIMIT 1")
    fun observeLibraryEntryById(bookId: String): Flow<LibraryEntryEntity?>

    // ADR-0047 / #870 — the origin MUST be recorded by the write that creates
    // the link (a manual add is an explicit action), so it cannot fall back to
    // the column's UNKNOWN default.
    @Query(
        "INSERT OR REPLACE INTO library_entries " +
            "(id, workId, isFavorite, createdAt, downloadProgress, origin) " +
            "VALUES (:id, :workId, 0, :createdAt, 0, :origin)"
    )
    suspend fun insertLibraryEntryWithOrigin(
        id: String,
        workId: String,
        origin: String,
        createdAt: Long
    )

    /**
     * Every materialized row, hidden technical anchors included. This is an
     * INFRASTRUCTURE read for the catalogue mirror (which Work owns which
     * card), never a personal shelf: «Мої книги» and every award metric go
     * through [getPersonalAudiobooks] and the
     * personal filters instead (ADR-0063).
     */
    @Query("SELECT * FROM library_entries")
    fun observeLibraryEntries(): Flow<List<LibraryEntryEntity>>

    @Query("SELECT COUNT(*) FROM library_entries")
    suspend fun countLibraryEntries(): Int

    @Query("UPDATE audiobooks SET coverImageUrl = :coverUrl WHERE id = :bookId")
    suspend fun updateCoverImageUrl(bookId: String, coverUrl: String)

    @Query("""
        UPDATE audiobooks SET coverImageUrl = :coverUrl
        WHERE id = :bookId AND TRIM(COALESCE(coverImageUrl, '')) = ''
          AND EXISTS (SELECT 1 FROM library_entries le JOIN works w ON w.id = le.workId
                      WHERE le.id = :bookId AND w.mergeKey = :mergeKey AND w.mergeKey != '')
          AND NOT EXISTS (SELECT 1 FROM corrections WHERE mergeKey = :mergeKey
                          AND kind = 'FIELD' AND value GLOB 'cover=*')
    """)
    suspend fun fillMissingCover(bookId: String, mergeKey: String, coverUrl: String): Int

    @Transaction
    suspend fun pinCover(bookId: String, coverUrl: String, correction: CorrectionEntity) {
        updateCoverImageUrl(bookId, coverUrl)
        upsertCorrection(correction)
    }

    /**
     * Spec-30 T3 (#218) — the library rows the cover resolver may fill: a
     * row whose cover is blank (never a listener's known cover) AND whose
     * Work identity is present (the key the shared canonical base is keyed
     * by). Bounded by [limit] — the resolver processes the visible library,
     * not the whole base. A row with a known cover is never returned, so the
     * write path can never clobber it.
     */
    @Query(
        BOOK_SELECT + """
        WHERE (a.coverImageUrl IS NULL OR a.coverImageUrl = '')
          AND w.mergeKey IS NOT NULL AND w.mergeKey != ''
        ORDER BY a.title ASC
        LIMIT :limit
        """
    )
    suspend fun getLibraryRowsMissingCovers(limit: Int): List<BookRow>

    @Query("UPDATE library_entries SET downloadProgress = 0 WHERE id = :bookId")
    suspend fun resetEntryDownloadProgress(bookId: String)

    @Transaction
    suspend fun markBookNotDownloaded(bookId: String) {
        updateBookDownloadState(bookId, false)
        resetEntryDownloadProgress(bookId)
    }

    // #1163 — the global «clear every download» pair (clearAllBookDownloadState /
    // resetAllEntryDownloadProgress / clearAllTracksDownloadState) is gone: it
    // reset local imports too, whose private copy is not a download. The one
    // destructive clear now scopes the reset per book in OfflineDownloads, by
    // the source its tracks belong to.

    // Listening Stats
    @Query("SELECT * FROM listening_stats ORDER BY dateIso DESC")
    fun getAllListeningStats(): Flow<List<ListeningStatEntity>>

    @Query("SELECT * FROM listening_stats WHERE dateIso = :dateIso")
    suspend fun getListeningStatForDate(dateIso: String): ListeningStatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveListeningStat(stat: ListeningStatEntity)

    /**
     * One recorder updates every field of the day row; fractional milliseconds
     * survive each checkpoint.
     *
     * #1173 (T9): the same atomic write also carries the session the interval
     * belongs to. [offlineMillis], [castMillis] and [nightMillis] are the parts
     * of [millis] that strong evidence attributed; they are subsets, never a
     * second total. [openSessionId] is the session already in progress — null
     * starts a new row, and the returned id is the open one either way.
     */
    @Transaction
    suspend fun addVerifiedListeningTime(
        dateIso: String,
        millis: Long,
        offlineMillis: Long,
        castMillis: Long,
        nightMillis: Long,
        session: PlaybackSessionEntity?,
        openSessionId: Long?
    ): Long? {
        if (millis <= 0L) return openSessionId
        val current = getListeningStatForDate(dateIso) ?: ListeningStatEntity(dateIso)
        val verified = current.verifiedListenedMillis + millis
        val wholeSeconds = verified / 1000L - current.verifiedListenedMillis / 1000L
        saveListeningStat(current.copy(
            verifiedListenedMillis = verified,
            listenedSeconds = current.listenedSeconds + wholeSeconds,
            offlineListenedMillis = current.offlineListenedMillis + offlineMillis.coerceAtLeast(0L),
            castListenedMillis = current.castListenedMillis + castMillis.coerceAtLeast(0L),
            nightListenedMillis = current.nightListenedMillis + nightMillis.coerceAtLeast(0L)
        ))
        if (session == null) return openSessionId
        val id = openSessionId ?: return insertPlaybackSession(session)
        updatePlaybackSession(id, session.endedAt, session.verifiedMillis, session.offlineMillis, session.castMillis)
        return id
    }

    // --- #1173 (T9) sessions ------------------------------------------------
    // One row per continuous listening session. Every observed tick advances
    // `endedAt` in place, so a killed process leaves the row closed at its last
    // observed tick, never at "now" (ADR-0014). Nothing prunes them.

    @Insert
    suspend fun insertPlaybackSession(session: PlaybackSessionEntity): Long

    @Query(
        "UPDATE playback_sessions SET endedAt = :endedAt, verifiedMillis = :verifiedMillis, " +
            "offlineMillis = :offlineMillis, castMillis = :castMillis WHERE id = :id"
    )
    suspend fun updatePlaybackSession(id: Long, endedAt: Long, verifiedMillis: Long, offlineMillis: Long, castMillis: Long)

    @Query("SELECT * FROM playback_sessions WHERE id = :id")
    suspend fun getPlaybackSession(id: Long): PlaybackSessionEntity?

    @Query("SELECT * FROM playback_sessions ORDER BY startedAt, id")
    suspend fun getAllPlaybackSessions(): List<PlaybackSessionEntity>

    @Insert
    suspend fun insertPlaybackFailure(failure: PlaybackFailureEntity)

    /** Most recent failures first (wayfinder #52): the durable error ledger. */
    @Query("SELECT * FROM playback_failures ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentPlaybackFailures(limit: Int): List<PlaybackFailureEntity>

    @Query("DELETE FROM playback_failures WHERE id = :id")
    suspend fun deletePlaybackFailure(id: Long)

    // --- Playback events (spec-16): the capped transition log --------------
    // ADR-0007: the log is HISTORY — new rows write sourceKey = "". The
    // (book, source) queries keep working over the kept column for old rows.

    @Insert
    suspend fun insertPlaybackEvent(event: PlaybackEventEntity)

    /**
     * The latest possible undo candidate for a book: the newest
     * SEEK / SOURCE_SWITCH carrying a from-position. The ≥ 5-min jump policy
     * is applied by the repository (PlaybackEventPolicy.isUndoCandidate) —
     * this query only narrows the kind.
     */
    @Query(
        "SELECT * FROM playback_events WHERE bookId = :bookId AND sourceKey = :sourceKey " +
            "AND kind IN ('SEEK', 'SOURCE_SWITCH') AND fromPositionSeconds IS NOT NULL " +
            "ORDER BY timestamp DESC, id DESC LIMIT 1"
    )
    suspend fun getLatestUndoCandidate(bookId: String, sourceKey: String): PlaybackEventEntity?

    /**
     * All events of one (book, source), newest first — the input of the pure
     * compaction policy (PlaybackEventPolicy.pruneIds).
     */
    @Query(
        "SELECT * FROM playback_events WHERE bookId = :bookId AND sourceKey = :sourceKey " +
            "ORDER BY timestamp DESC, id DESC"
    )
    suspend fun getPlaybackEventsForBookSource(bookId: String, sourceKey: String): List<PlaybackEventEntity>

    @Query("DELETE FROM playback_events WHERE id IN (:ids)")
    suspend fun deletePlaybackEvents(ids: List<Long>)

    /** Cascade: removing a book removes its event trail too. */
    @Query("DELETE FROM playback_events WHERE bookId = :bookId")
    suspend fun deletePlaybackEventsForBook(bookId: String)

    // --- #1101: the orphan repair ------------------------------------------

    /**
     * #1101 — the raw 4read purge in the v32→v42 migrations deleted
     * `audiobooks` rows without their dependants, and `bookmarks` /
     * Listening State / the event trail carry no foreign key, so those rows
     * outlive their book forever. The repair pass uses exactly these three
     * deletes and nothing else: a row goes only when its `bookId` resolves to
     * no book. The `count*` twins state the same predicate without acting on
     * it.
     */
    @Query("DELETE FROM bookmarks WHERE bookId NOT IN (SELECT id FROM audiobooks)")
    suspend fun deleteOrphanBookmarks(): Int

    @Query("DELETE FROM playback_progress WHERE bookId NOT IN (SELECT id FROM audiobooks)")
    suspend fun deleteOrphanPlaybackProgress(): Int

    @Query("DELETE FROM playback_events WHERE bookId NOT IN (SELECT id FROM audiobooks)")
    suspend fun deleteOrphanPlaybackEvents(): Int

    @Query("SELECT COUNT(*) FROM bookmarks WHERE bookId NOT IN (SELECT id FROM audiobooks)")
    suspend fun countOrphanBookmarks(): Int

    @Query("SELECT COUNT(*) FROM playback_progress WHERE bookId NOT IN (SELECT id FROM audiobooks)")
    suspend fun countOrphanPlaybackProgress(): Int

    @Query("SELECT COUNT(*) FROM playback_events WHERE bookId NOT IN (SELECT id FROM audiobooks)")
    suspend fun countOrphanPlaybackEvents(): Int

    // --- Tombstones (wayfinder #55 Q8, stage-2 S1) -------------------------

    /**
     * Marks a book as deleted. Written on delete/remove-from-library so the
     * 4read catalogue sync can never resurrect it; removed only when the user
     * explicitly imports the book again.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTombstone(tombstone: TombstoneEntity)

    /** Every deleted book id — the durable replacement of the in-memory set. */
    @Query("SELECT bookId FROM tombstones")
    suspend fun getTombstoneBookIds(): List<String>

    /**
     * #814 — збережена обкладинка за адресою книги.
     *
     * Картки блоку «Огляду» мають адресу книги, але не мають Work, тож пошук
     * за ключем твору ([findByMergeKey]) для них порожній. А обкладинка в
     * базі вже є — її зберіг імпорт.
     */
    @Query("SELECT coverImageUrl FROM audiobooks WHERE sourceUrl = :sourceUrl LIMIT 1")
    suspend fun coverForSourceUrl(sourceUrl: String): String?

    /** Whether one book is tombstoned (ADR-0005 — the guard lives here). */
    @Query("SELECT EXISTS(SELECT 1 FROM tombstones WHERE bookId = :bookId)")
    suspend fun isBookTombstoned(bookId: String): Boolean

    /**
     * ADR-0005 — the catalog write guard: inserts the row ONLY when its Work
     * is not tombstoned (a single insert-unless-tombstoned statement; the
     * caller confirms what landed via [getAudiobookById]). The tombstone check
     * lives here, in the persistence layer — no catalog fetch or upsert site
     * consults a tombstone set anymore. (This is the NEW-book insert path; an
     * existing row is guarded via [isBookTombstoned] by the caller.)
     */
    /**
     * ADR-0009: the audiobooks row is metadata only — the fused columns left
     * the row in the v15 contract step (series/workId/mergeKey → `works`,
     * isFavorite/createdAt/downloadProgress → `library_entries`, speed →
     * `playback_progress`). The caller ([LibraryImport.upsertCatalogBook])
     * writes those owning rows alongside this guarded insert.
     */
    @Query(
        """
        INSERT OR IGNORE INTO audiobooks (
            id, title, author, narrator, description, coverDrawableRes, coverImageUrl,
            genre, sourceUrl, isDownloaded, totalDurationSeconds,
            totalChapters, rating, sourceTreeUri
        )
        SELECT :id, :title, :author, :narrator, :description, :coverDrawableRes, :coverImageUrl,
               :genre, :sourceUrl, :isDownloaded, :totalDurationSeconds,
               :totalChapters, :rating, :sourceTreeUri
        WHERE NOT EXISTS (SELECT 1 FROM tombstones WHERE tombstones.bookId = :id)
        """
    )
    suspend fun insertCatalogBookIfNotTombstoned(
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
    ): Long

    /** Clears the tombstone when the user explicitly re-imports the book. */
    @Query("DELETE FROM tombstones WHERE bookId = :bookId")
    suspend fun deleteTombstone(bookId: String)

    @Query("UPDATE chapters SET chapterIndex = :index WHERE id = :id")
    suspend fun updateChapterIndex(id: String, index: Int)

    @Query("UPDATE source_tracks SET trackIndex = :index WHERE id = :id")
    suspend fun updateTrackIndex(id: String, index: Int)

    @Query("UPDATE source_tracks SET url = :url WHERE id = :id AND url = :expectedUrl")
    suspend fun updateHealedTrackUrl(id: String, expectedUrl: String, url: String): Int

    /** #1049: compare-and-swap over the complete logical order. */
    @Transaction
    suspend fun reorderChapterPairs(
        bookId: String, expectedIds: List<String>, newIds: List<String>
    ): ChapterReorderResult {
        val chapters = getChaptersListForBook(bookId)
        val edition = getEditionForWork(bookId) ?: return ChapterReorderResult.STALE
        if (chapters.map { it.id } != expectedIds || chapters.isEmpty()) return ChapterReorderResult.STALE
        if (newIds.size != chapters.size || newIds.toSet() != expectedIds.toSet()) return ChapterReorderResult.INVALID_ORDER
        if (newIds == expectedIds) return ChapterReorderResult.UNCHANGED
        if (chapters.map { it.chapterIndex } != chapters.indices.toList() ||
            chapters.any { it.editionId != edition.id } ||
            getChaptersListForEdition(edition.id).map { it.id } != expectedIds
        ) return ChapterReorderResult.INVALID_ORDER
        val sources = (getSourcesForEditionSync(edition.id) + getSourcesForBookSync(bookId)).distinctBy { it.id }
        if (sources.any { it.editionId != null && it.editionId != edition.id }) return ChapterReorderResult.INVALID_TRACKS
        val tracks = sources.flatMap { getTracksForSourceSync(it.id) }
        if (tracks.any { it.trackIndex !in chapters.indices } ||
            tracks.groupBy { it.sourceId }.any { (_, rows) -> rows.map { it.trackIndex }.distinct().size != rows.size }
        ) return ChapterReorderResult.INVALID_TRACKS
        val originalIds = ChapterOrder.originalIds(this, bookId, chapters) ?: return ChapterReorderResult.INVALID_ORDER
        val indices = newIds.withIndex().associate { it.value to it.index }
        val newIndexByOld = chapters.map { indices.getValue(it.id) }
        chapters.forEach { updateChapterIndex(it.id, newIndexByOld[it.chapterIndex]) }
        tracks.forEach { updateTrackIndex(it.id, newIndexByOld[it.trackIndex]) }
        deleteCorrection(ChapterOrder.key(bookId), "FIELD")
        upsertCorrection(CorrectionEntity(mergeKey = ChapterOrder.key(bookId), kind = "FIELD", value = ChapterOrder.encode(originalIds), origin = "USER_MADE"))
        return ChapterReorderResult.APPLIED
    }

    /** A fetch started before an edit cannot heal a different Chapter afterwards. */
    @Transaction
    suspend fun healTrackUrl(
        bookId: String, expectedChapterIds: List<String>, track: SourceTrackEntity, freshUrl: String
    ): Boolean {
        if (getChaptersListForBook(bookId).map { it.id } != expectedChapterIds ||
            getTracksForSourceSync(track.sourceId).firstOrNull { it.trackIndex == track.trackIndex }?.id != track.id
        ) return false
        return updateHealedTrackUrl(track.id, track.url, freshUrl) == 1
    }

    /** All recovered URLs change atomically without replacing download fields. */
    @Transaction
    suspend fun refreshTrackUrls(bookId: String, expectedIds: List<String>, tracks: List<SourceTrackEntity>, urls: List<String>): Boolean {
        if (tracks.isEmpty() || tracks.size != urls.size || getChaptersListForBook(bookId).map { it.id } != expectedIds) return false
        val current = getTracksForSourceSync(tracks.first().sourceId)
        if (current != tracks) return false
        tracks.zip(urls).forEach { (track, url) -> check(updateHealedTrackUrl(track.id, track.url, url) == 1) }
        return true
    }

    @Query("SELECT c.*, (SELECT value FROM corrections WHERE kind = 'FIELD' AND mergeKey = 'chapter-order:' || c.bookId ORDER BY updatedAt DESC LIMIT 1) AS orderMemory FROM chapters c ORDER BY c.bookId, c.chapterIndex")
    fun observeChapterOrderRows(): Flow<List<ChapterOrderRow>>

    @Query(BOOK_CHAPTER_ORDER)
    fun observeChapterOrderRowsForBook(bookId: String): Flow<List<ChapterOrderRow>>

    @Query(BOOK_CHAPTER_ORDER)
    suspend fun getChapterOrderRows(bookId: String): List<ChapterOrderRow>

    // --- Corrections (wayfinder #54 Q9, stage-2 S1) ------------------------

    /**
     * Upserts one synced correction-memory row (MERGE / SPLIT / NEVER_MATCH /
     * FIELD). PK is (mergeKey, kind, value) — re-answering the same question
     * overwrites, never duplicates.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCorrection(correction: CorrectionEntity)

    /** Every correction pinned to one Work, for the #54 review pipeline. */
    @Query("SELECT * FROM corrections WHERE mergeKey = :mergeKey ORDER BY updatedAt DESC")
    suspend fun getCorrectionsForMergeKey(mergeKey: String): List<CorrectionEntity>

    /** Physical local-folder owners, for re-anchoring a listener's narration claim. */
    @Query("SELECT * FROM corrections WHERE kind = 'FIELD' AND mergeKey LIKE 'local-folder:%' ORDER BY updatedAt DESC")
    suspend fun getLocalFolderCorrections(): List<CorrectionEntity>

    /** The NEVER_MATCH pairs involving one Work, newest first. */
    @Query(
        "SELECT * FROM corrections WHERE kind = 'NEVER_MATCH' AND (mergeKey = :mergeKey OR value = :mergeKey) " +
            "ORDER BY updatedAt DESC"
    )
    suspend fun getNeverMatchPairs(mergeKey: String): List<CorrectionEntity>

    /** Drops every correction of one kind pinned to one Work (spec-26 T9 —
     *  the «wrong universe» verdict clears the complaint). */
    @Query("DELETE FROM corrections WHERE mergeKey = :mergeKey AND kind = :kind")
    suspend fun deleteCorrection(mergeKey: String, kind: String)

    // --- Local reviewer mute (spec-40 #281) ---------------------------------
    // The listener's own hidden-author list: reviews of a muted author leave
    // THIS listener's feed; unhiding removes the row. REPLACE keeps re-hiding
    // idempotent — one row per author, the stamp refreshed.

    /** Mutes one reviewer (upsert — a re-hide refreshes [HiddenReviewerEntity.hiddenAt]). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun hideAuthor(author: HiddenReviewerEntity)

    /** Un-mutes one reviewer — hiding is reversible (settings, US-15). */
    @Query("DELETE FROM hidden_reviewers WHERE authorName = :authorName")
    suspend fun unhideAuthor(authorName: String)

    /** The muted authors, alphabetical — the settings list and feed filters. */
    @Query("SELECT * FROM hidden_reviewers ORDER BY authorName ASC")
    suspend fun hiddenAuthors(): List<HiddenReviewerEntity>

    // --- Explicit recommendation feedback (#290) --------------------------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecommendationPreference(preference: RecommendationPreferenceEntity)

    @Query("DELETE FROM recommendation_preferences WHERE kind = :kind AND targetKey = :targetKey")
    suspend fun deleteRecommendationPreference(kind: String, targetKey: String)

    @Query("SELECT * FROM recommendation_preferences ORDER BY createdAt DESC")
    fun observeRecommendationPreferences(): Flow<List<RecommendationPreferenceEntity>>

    /** Scoped reset: never touches Library Entry, progress or playback events. */
    @Query("DELETE FROM recommendation_preferences")
    suspend fun clearRecommendationPreferences()

    // --- Local catalogue facets (spec-42 #304, frozen Wave-3 seam) -------

    @Query("SELECT * FROM work_facets WHERE workId=:workId")
    suspend fun getWorkFacet(workId: String): WorkFacetEntity?

    @Upsert
    suspend fun storeWorkFacet(row: WorkFacetEntity)

    @Transaction
    suspend fun mergeWorkFacet(workId: String, authorId: String?, updatedAt: Long) {
        val old = getWorkFacet(workId)
        val author = if (old?.canonicalAuthorId == null || (authorId != null && updatedAt > old.updatedAt)) {
            authorId
        } else old.canonicalAuthorId
        storeWorkFacet(WorkFacetEntity(workId, author, maxOf(updatedAt, old?.updatedAt ?: updatedAt)))
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWorkFacetSeries(rows: List<WorkFacetSeriesEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGenreFacets(rows: List<GenreFacetEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWorkGenres(rows: List<WorkGenreEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGenreAssertions(rows: List<GenreAssertionEntity>)

    @Query("SELECT * FROM genre_assertion_states WHERE workId=:workId AND sourceId=:sourceId")
    suspend fun genreSourceState(workId: String, sourceId: String): GenreAssertionStateEntity?

    @Query("DELETE FROM work_genres WHERE workId=:workId AND sourceId=:sourceId")
    suspend fun deleteWorkGenresForSource(workId: String, sourceId: String)

    /** The scam purge — removes the Edition's facet projection with it. */
    @Query("DELETE FROM edition_facets WHERE editionId = :editionId")
    suspend fun deleteEditionFacet(editionId: String)

    @Query("SELECT * FROM edition_facets WHERE editionId = :editionId LIMIT 1")
    suspend fun getEditionFacet(editionId: String): com.slukhayka.audiobooks.data.db.EditionFacetEntity?

    @Query("DELETE FROM genre_assertions WHERE workId=:workId AND sourceId=:sourceId")
    suspend fun deleteGenreAssertionsForSource(workId: String, sourceId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGenreAssertionState(row: GenreAssertionStateEntity)

    @Upsert
    suspend fun storeEditionFacet(row: EditionFacetEntity)

    @Transaction
    suspend fun mergeEditionFacet(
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
        val old = getEditionFacet(editionId)
        val observed = old?.availabilityObservedAtMillis
        val fresh = old == null || (availabilityObservedAtMillis != null &&
            (observed == null || availabilityObservedAtMillis > observed))
        storeEditionFacet(
            EditionFacetEntity(
                editionId, workId, narratorId ?: old?.narratorId, language ?: old?.language,
                durationSeconds ?: old?.durationSeconds, durationBucketId ?: old?.durationBucketId,
                chapterCount ?: old?.chapterCount, isAbridged ?: old?.isAbridged,
                if (fresh) availabilityAvailable else old?.availabilityAvailable,
                if (fresh) availabilityObservedAtMillis else observed,
                if (fresh) availabilityTtlSeconds else old?.availabilityTtlSeconds,
                maxOf(updatedAt, old?.updatedAt ?: updatedAt)
            )
        )
    }

    @Query("SELECT * FROM author_facets WHERE id=:id")
    suspend fun getAuthorFacet(id: String): AuthorFacetEntity?

    @Upsert
    suspend fun storeAuthorFacet(row: AuthorFacetEntity)

    @Transaction
    suspend fun mergeAuthorFacet(id: String, displayName: String, normalizedName: String, updatedAt: Long) {
        val old = getAuthorFacet(id)
        if (old == null || updatedAt > old.updatedAt) {
            storeAuthorFacet(AuthorFacetEntity(id, displayName, normalizedName, updatedAt))
        }
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAuthorAliases(rows: List<AuthorAliasEntity>)

    @Transaction
    suspend fun applyAuthorIndexRows(
        authors: List<AuthorFacetEntity>,
        aliases: List<AuthorAliasEntity>,
        works: List<WorkFacetEntity>
    ) {
        authors.forEach { mergeAuthorFacet(it.id, it.displayName, it.normalizedName, it.updatedAt) }
        insertAuthorAliases(aliases)
        works.forEach { mergeWorkFacet(it.workId, it.canonicalAuthorId, it.updatedAt) }
    }

    @Query(
        "SELECT a.id, a.displayName, a.normalizedName, COUNT(DISTINCT wf.workId) AS workCount " +
            "FROM author_facets a JOIN work_facets wf ON wf.canonicalAuthorId=a.id " +
            "GROUP BY a.id, a.displayName, a.normalizedName " +
            "ORDER BY a.normalizedName ASC, a.id ASC"
    )
    fun observeAuthorIndex(): Flow<List<AuthorSummary>>

    @Query("SELECT a.id, a.displayName, a.normalizedName, COUNT(DISTINCT wf.workId) AS workCount FROM author_facets a JOIN work_facets wf ON wf.canonicalAuthorId=a.id WHERE EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId=wf.workId) AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=wf.workId) GROUP BY a.id,a.displayName,a.normalizedName ORDER BY a.normalizedName ASC,a.id ASC")
    fun observeCatalogAuthorIndex(): Flow<List<AuthorSummary>>

    @Query("SELECT w.* FROM works w JOIN work_facets wf ON wf.workId=w.id WHERE wf.canonicalAuthorId=:authorId AND EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId=w.id) AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=w.id) ORDER BY w.title COLLATE NOCASE ASC,w.id ASC")
    suspend fun catalogueWorksForAuthor(authorId: String): List<WorkEntity>

    @Query(BOOK_SELECT + " WHERE w.id IN (:workIds) ORDER BY w.id ASC,a.id ASC")
    suspend fun narrationsForWorks(workIds: List<String>): List<BookRow>


    /**
     * #736 / ADR-0041 — the people the listener actually has in the Медіатека:
     * only authors with at least one owned (Library Entry) Work, counted over
     * those owned Works. The full [observeAuthorIndex] stays for search, so a
     * non-owned author is still discoverable — the index SCREEN is library-only.
     */
    @Query(
        "SELECT a.id, a.displayName, a.normalizedName, COUNT(DISTINCT wf.workId) AS workCount " +
            "FROM author_facets a JOIN work_facets wf ON wf.canonicalAuthorId=a.id " +
            "WHERE EXISTS (SELECT 1 FROM library_entries le WHERE le.workId = wf.workId " +
            "AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST)) " +
            "GROUP BY a.id, a.displayName, a.normalizedName " +
            "ORDER BY a.normalizedName ASC, a.id ASC"
    )
    fun observeLibraryAuthorIndex(): Flow<List<AuthorSummary>>

    // IN collapses matching aliases before counting. work_facets has one row per workId.
    @Query(
        "SELECT a.id, a.displayName, a.normalizedName, " +
            "(SELECT COUNT(*) FROM work_facets wf WHERE wf.canonicalAuthorId=a.id) AS workCount " +
            "FROM author_facets a WHERE a.id IN (" +
            "SELECT aa.authorId FROM author_aliases aa INDEXED BY index_author_aliases_normalizedAlias " +
            "WHERE aa.normalizedAlias >= :lowerBound AND aa.normalizedAlias < :upperBound) " +
            "AND EXISTS (SELECT 1 FROM work_facets wf WHERE wf.canonicalAuthorId=a.id) " +
            "ORDER BY a.normalizedName ASC, a.id ASC LIMIT :limit"
    )
    suspend fun searchAuthors(lowerBound: String, upperBound: String, limit: Int): List<AuthorSummary>

    @Query(
        "SELECT w.* FROM works w JOIN work_facets wf ON wf.workId=w.id " +
            "WHERE wf.canonicalAuthorId=:authorId ORDER BY w.title COLLATE NOCASE ASC, w.id ASC"
    )
    suspend fun worksForAuthor(authorId: String): List<WorkEntity>

    /**
     * #874 — the NARRATOR twin of [worksForAuthor]: every Work this person
     * narrates. An Edition carries the narrator as written and there is no
     * canonical narrator id, so the match is case-insensitive on the stored
     * string — the same real fact, not an invented identity. DISTINCT because
     * a Work may carry several Editions by the same narrator.
     */
    @Query(
        "SELECT DISTINCT w.* FROM works w JOIN editions e ON e.workId = w.id " +
            "WHERE e.narrator = :narrator COLLATE NOCASE " +
            "ORDER BY w.title COLLATE NOCASE ASC, w.id ASC"
    )
    suspend fun worksForNarrator(narrator: String): List<WorkEntity>

    /**
     * #874 — the narrations of ONE Work, as the playable cards the person page
     * shows inside a Work's row. The author branch of that page needs them: a
     * Work it knows about (`worksForAuthor`) may have several renditions, and
     * each keeps its own progress, bookmarks, downloads and speed.
     *
     * #2275 — this returns the bare [AudiobookEntity], whose only columns are
     * the 14 persisted `a.*` fields. The shared [BOOK_SELECT] additionally
     * projects the joined `series*`, `workId`, `mergeKey`, `isFavorite`,
     * `createdAt`, `downloadProgress`/`downloadState`, `preferredSpeed` and
     * `language`; all of them are `@Ignore` body properties that Room never
     * hydrates for an entity result (the full JOIN maps to [BookRow]), so that
     * constant made Room compute the correlated speed/language subqueries for
     * nothing and emitted the QUERY_MISMATCH warning. Selecting `a.*` keeps
     * the same joins, predicate and order — the joins still carry the
     * `w.id = :workId` filter. Every consumer reads only persisted columns:
     * language lives in `editions`, library flags/downloads in
     * `library_entries`, and `preferredSpeed`/progress in `playback_progress`
     * (the person page gets those through [narrationsForWorks] -> [BookRow]).
     */
    @Query(
        "SELECT a.* FROM audiobooks a " +
            "LEFT JOIN library_entries le ON le.id = a.id " +
            "LEFT JOIN works w ON w.id = le.workId " +
            "WHERE w.id = :workId ORDER BY a.title COLLATE NOCASE ASC, a.id ASC"
    )
    suspend fun narrationsForWork(workId: String): List<AudiobookEntity>

    /**
     * #736 — which of an author's Works the listener owns. The person page
     * shows every known Work (Медіатека + Дзеркало neighbours) and uses this
     * set to mark the owned ones first and the mirror neighbours as finds.
     */
    @Query(
        "SELECT w.id FROM works w JOIN work_facets wf ON wf.workId=w.id " +
            "JOIN library_entries le ON le.workId=w.id " +
            "WHERE wf.canonicalAuthorId=:authorId " +
            "AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST)"
    )
    suspend fun ownedWorkIdsForAuthor(authorId: String): List<String>

    /**
     * #874 — the NARRATOR twin of [ownedWorkIdsForAuthor]: which of the Works
     * this person narrates the listener already owns. Without it the merged
     * person page could mark ownership for authors only, which is exactly the
     * asymmetry the single page must remove.
     */
    @Query(
        "SELECT DISTINCT le.workId FROM library_entries le " + OWNED_EDITION_JOIN +
            "WHERE e.narrator = :narrator COLLATE NOCASE " +
            "AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST)"
    )
    suspend fun ownedWorkIdsForNarrator(narrator: String): List<String>

    /**
     * #736 / ADR-0041 — the narrators the listener actually has: only the
     * narration of an owned Edition, counted over owned Works. The «Виконавці»
     * index reads this instead of a provider page.
     */
    @Query(
        "SELECT e.narrator AS displayName, COUNT(DISTINCT le.workId) AS workCount " +
            "FROM library_entries le " + OWNED_EDITION_JOIN +
            "WHERE e.narrator IS NOT NULL AND e.narrator != '' " +
            "AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST) " +
            "GROUP BY e.narrator ORDER BY e.narrator COLLATE NOCASE ASC"
    )
    fun observeLibraryNarrators(): Flow<List<com.slukhayka.audiobooks.data.people.NarratorSummary>>

    /** #736 — the listener's owned books of one narrator, for the person page. */
    @Query(
        BOOK_SELECT + " WHERE a.id IN (SELECT le.id FROM library_entries le " + OWNED_EDITION_JOIN +
            "WHERE e.narrator = :narrator COLLATE NOCASE " +
            "AND le.origin IN ($PERSONAL_ORIGIN_SQL_LIST)) " +
            "ORDER BY a.title COLLATE NOCASE ASC, a.id ASC"
    )
    suspend fun libraryBooksForNarrator(narrator: String): List<BookRow>

    @Query(
        "SELECT a.id, a.displayName, a.normalizedName, COUNT(DISTINCT allWf.workId) AS workCount " +
            "FROM work_facets selected " +
            "JOIN author_facets a ON a.id=selected.canonicalAuthorId " +
            "JOIN work_facets allWf ON allWf.canonicalAuthorId=a.id " +
            "WHERE selected.workId=:workId GROUP BY a.id, a.displayName, a.normalizedName LIMIT 1"
    )
    suspend fun authorForWork(workId: String): AuthorSummary?

    // Keep an index range even on the first page. Only exclude the boundary for a non-null cursor.
    @Query(
        "SELECT w.* FROM works w LEFT JOIN work_facets wf ON wf.workId=w.id " +
            "WHERE wf.canonicalAuthorId IS NULL " +
            "AND w.id >= COALESCE(:afterId, '') AND w.id IS NOT :afterId " +
            "ORDER BY w.id ASC LIMIT :limit"
    )
    suspend fun worksMissingCanonicalAuthor(limit: Int, afterId: String? = null): List<WorkEntity>

    @Transaction
    suspend fun applyFacetRows(
        works: List<WorkFacetEntity>,
        workSeries: List<WorkFacetSeriesEntity>,
        genreSources: List<GenreSourceFacetRows>,
        editions: List<EditionFacetEntity>,
        authors: List<AuthorFacetEntity>,
        aliases: List<AuthorAliasEntity>
    ) {
        works.forEach { mergeWorkFacet(it.workId, it.canonicalAuthorId, it.updatedAt) }
        insertWorkFacetSeries(workSeries)
        genreSources.forEach { sourceRows ->
            // ADR-0040 — rank before time: an enumeration document always
            // supersedes a search document for the same (Work, Source); equal
            // ranks keep the strictly-newer documentUpdatedAt rule.
            val current = genreSourceState(sourceRows.workId, sourceRows.sourceId)
            val incoming = GenreAssertionProvenance.fromWireName(sourceRows.provenance)
            val currentProvenance = current?.let { GenreAssertionProvenance.fromWireName(it.provenance) }
            val replaces = current == null ||
                incoming.rank > currentProvenance!!.rank ||
                (incoming.rank == currentProvenance.rank && sourceRows.documentUpdatedAt > current.documentUpdatedAt)
            if (replaces) {
                deleteWorkGenresForSource(sourceRows.workId, sourceRows.sourceId)
                deleteGenreAssertionsForSource(sourceRows.workId, sourceRows.sourceId)
                insertGenreFacets(sourceRows.genres)
                insertWorkGenres(sourceRows.memberships)
                insertGenreAssertions(sourceRows.assertions)
                upsertGenreAssertionState(
                    GenreAssertionStateEntity(
                        sourceRows.workId,
                        sourceRows.sourceId,
                        sourceRows.documentUpdatedAt,
                        sourceRows.provenance
                    )
                )
            }
        }
        genreSources.map { it.workId }.distinct().forEach { refreshWorkSearchIndex(it) }
        editions.forEach {
            mergeEditionFacet(
                it.editionId, it.workId, it.narratorId, it.language, it.durationSeconds,
                it.durationBucketId, it.chapterCount, it.isAbridged, it.availabilityAvailable,
                it.availabilityObservedAtMillis, it.availabilityTtlSeconds, it.updatedAt
            )
            // #823 — the narrator is the only index field facets can change.
            if (!it.narratorId.isNullOrBlank()) {
                refreshWorkSearchIndex(it.workId)
            }
        }
        authors.forEach { mergeAuthorFacet(it.id, it.displayName, it.normalizedName, it.updatedAt) }
        insertAuthorAliases(aliases)
    }

    @Query(
        "SELECT g.id AS id, g.displayName AS label, COUNT(DISTINCT wg.workId) AS workCount " +
            "FROM genre_facets g JOIN work_genres wg ON wg.genreId=g.id " +
            "GROUP BY g.id, g.displayName ORDER BY g.displayName COLLATE NOCASE ASC, g.id ASC"
    )
    fun observeGenreFacetOptions(): Flow<List<GenreFacetOption>>

    @Query("SELECT g.id AS id, g.displayName AS label, COUNT(DISTINCT wg.workId) AS workCount FROM genre_facets g JOIN work_genres wg ON wg.genreId=g.id WHERE EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId=wg.workId) AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=wg.workId) GROUP BY g.id, g.displayName ORDER BY g.displayName COLLATE NOCASE ASC, g.id ASC")
    fun observeCatalogGenreFacetOptions(): Flow<List<GenreFacetOption>>

    @Query("SELECT DISTINCT gf.id AS id, gf.displayName AS label, 1 AS workCount FROM work_genres wg JOIN genre_facets gf ON gf.id=wg.genreId WHERE wg.workId=:workId ORDER BY gf.displayName ASC")
    fun observeWorkGenreFacets(workId: String): Flow<List<GenreFacetOption>>

    @Query("""SELECT language AS code, COUNT(DISTINCT workId) AS workCount FROM (
        SELECT workId, language FROM edition_facets WHERE language IS NOT NULL AND language != ''
        UNION SELECT COALESCE(le.workId,e.workId) AS workId, e.language FROM editions e LEFT JOIN library_entries le ON le.id=e.workId WHERE e.language IS NOT NULL AND e.language != ''
        ) signals WHERE EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId=signals.workId)
        AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=signals.workId)
        GROUP BY language ORDER BY language""")
    fun observeCatalogLanguages(): Flow<List<CatalogLanguageOption>>

    @Query("SELECT DISTINCT w.id AS workId, w.mergeKey, ws.sourceUrl, le.id AS libraryEntryId FROM works w LEFT JOIN work_sources ws ON ws.workId=w.id LEFT JOIN library_entries le ON le.workId=w.id WHERE w.id IN (:keys) OR w.mergeKey IN (:keys) OR ws.sourceUrl IN (:keys) OR le.id IN (:keys)")
    suspend fun catalogWorkLookup(keys: List<String>): List<CatalogWorkLookup>

    /** Identity evidence includes hidden Works so sparse cards cannot bypass tombstones. */
    @Query("SELECT * FROM works WHERE id IN (:ids)")
    suspend fun catalogIdentityWorks(ids: List<String>): List<WorkEntity>

    @Query("SELECT bookId FROM tombstones WHERE bookId IN (:ids)")
    suspend fun catalogIdentityTombstones(ids: List<String>): List<String>

    @Query("SELECT * FROM works w WHERE w.id IN (:ids) AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=w.id)")
    suspend fun catalogueWorksByIds(ids: List<String>): List<WorkEntity>

    @Query("SELECT * FROM work_sources WHERE workId IN (:ids)")
    suspend fun catalogueSourcesByWorkIds(ids: List<String>): List<WorkSourceEntity>

    @Query("SELECT DISTINCT w.id AS workId, w.mergeKey, gf.displayName AS label FROM works w JOIN work_genres wg ON wg.workId=w.id JOIN genre_facets gf ON gf.id=wg.genreId WHERE w.id IN (:keys) OR w.mergeKey IN (:keys)")
    suspend fun catalogGenresForKeys(keys: List<String>): List<CatalogGenreMembership>

    @Query("SELECT ws.* FROM work_sources ws WHERE NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=ws.workId)")
    fun observeCatalogWorkSources(): Flow<List<WorkSourceEntity>>

    @Query("SELECT DISTINCT w.id AS workId,w.mergeKey,g.displayName AS label FROM works w JOIN work_genres wg ON wg.workId=w.id JOIN genre_facets g ON g.id=wg.genreId WHERE EXISTS (SELECT 1 FROM work_sources ws WHERE ws.workId=w.id) AND NOT EXISTS (SELECT 1 FROM tombstones t WHERE t.bookId=w.id) ORDER BY g.displayName,w.id")
    fun observeCatalogGenreMemberships(): Flow<List<CatalogGenreMembership>>

    @Query("""SELECT w.id AS workId, w.mergeKey, ef.editionId, COALESCE(NULLIF(ef.language,''), NULLIF(e.language,'')) AS language,
            COALESCE(ef.durationSeconds, CASE WHEN e.totalDurationSeconds>0 THEN e.totalDurationSeconds ELSE NULL END) AS durationSeconds, COALESCE(NULLIF(e.narrator,''), NULLIF(ef.narratorId,'')) AS narrator
        FROM edition_facets ef JOIN works w ON w.id=ef.workId LEFT JOIN editions e ON e.id=ef.editionId
        UNION
        SELECT w.id AS workId, w.mergeKey, e.id AS editionId, e.language,
            CASE WHEN e.totalDurationSeconds>0 THEN e.totalDurationSeconds ELSE NULL END AS durationSeconds, NULLIF(e.narrator,'') AS narrator
        FROM editions e LEFT JOIN library_entries le ON le.id=e.workId
        JOIN works w ON w.id=COALESCE(le.workId, e.workId)
        WHERE NOT EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.editionId=e.id)""")
    fun observeCatalogEditionMetadata(): Flow<List<CatalogEditionMetadata>>

    /** Same work/rendition filters as paging; only future local state boundaries. */
    @Query("""
        $SOURCE_FILTER_CTE
        SELECT DISTINCT CASE WHEN edge.expiry=0 THEN ef.availabilityObservedAtMillis
            ELSE ef.availabilityObservedAtMillis + ef.availabilityTtlSeconds * 1000 END AS boundary
        FROM works w JOIN edition_facets ef ON ef.workId=w.id
        CROSS JOIN (SELECT 0 AS expiry UNION ALL SELECT 1) edge
        $WORK_FEED_FILTER
        $MATCHING_EDITION_FILTER
        $UNAMBIGUOUS_AVAILABILITY_SOURCE
          AND ef.availabilityAvailable=1 AND ef.availabilityObservedAtMillis>=0
          AND ef.availabilityTtlSeconds BETWEEN 1 AND 2592000
          AND ef.availabilityObservedAtMillis <= 9223372036854775807 - ef.availabilityTtlSeconds * 1000
          AND (CASE WHEN edge.expiry=0 THEN ef.availabilityObservedAtMillis
               ELSE ef.availabilityObservedAtMillis + ef.availabilityTtlSeconds * 1000 END) > :availabilityNowMillis
        ORDER BY boundary""")
    fun observeAvailabilityBoundaries(genreIds: List<String>, genreActive: Int,
        durationBucketIds: List<String>, durationActive: Int,
        authorIds: List<String>, authorActive: Int,
        languages: List<String>, langActive: Int,
        sharedLibraryOnly: Int = 0, hideFinished: Int = 0,
        catalogLanguages: List<String> = emptyList(), catalogLanguageActive: Int = 0,
        includeUnknown: Int = 0,
        availabilityNowMillis: Long = 0L,
        narratorIds: List<String> = emptyList(), narratorActive: Int = 0,
        unabridgedOnly: Int = 0, unplayedOnly: Int = 0,
        sourceIds: List<String> = emptyList(), sourceActive: Int = 0): Flow<List<Long>>


    // Start each UNION arm with at most one row. An empty table skips even a
    // blank key matching every work, without suppressing the other arm.
    // A library entry shadows a direct work id even if it points to another work.
    @Query("""
        WITH selected AS (
            SELECT id, mergeKey FROM works WHERE id IN (:keys) OR mergeKey IN (:keys)
        )
        SELECT w.id AS workId, w.mergeKey, ef.editionId, COALESCE(NULLIF(ef.language,''), NULLIF(e.language,'')) AS language,
            COALESCE(ef.durationSeconds, CASE WHEN e.totalDurationSeconds>0 THEN e.totalDurationSeconds ELSE NULL END) AS durationSeconds, COALESCE(NULLIF(e.narrator,''), NULLIF(ef.narratorId,'')) AS narrator
        FROM (SELECT 1 FROM edition_facets LIMIT 1)
        CROSS JOIN selected w CROSS JOIN edition_facets ef ON ef.workId=w.id
        LEFT JOIN editions e ON e.id=ef.editionId
        UNION
        SELECT w.id AS workId, w.mergeKey, e.id AS editionId, e.language,
            CASE WHEN e.totalDurationSeconds>0 THEN e.totalDurationSeconds ELSE NULL END AS durationSeconds, NULLIF(e.narrator,'') AS narrator
        FROM (SELECT 1 FROM editions LIMIT 1)
        CROSS JOIN selected w CROSS JOIN editions e ON e.workId IN (
            SELECT w.id WHERE NOT EXISTS (SELECT 1 FROM library_entries le WHERE le.id=w.id)
            UNION ALL
            SELECT le.id FROM library_entries le WHERE le.workId=w.id
        )
        WHERE NOT EXISTS (SELECT 1 FROM edition_facets ef WHERE ef.editionId=e.id)""")
    suspend fun catalogEditionMetadataForKeys(keys: List<String>): List<CatalogEditionMetadata>


    @Query("SELECT * FROM genre_assertions WHERE workId=:workId ORDER BY id ASC")
    suspend fun genreAssertionsForWork(workId: String): List<GenreAssertionEntity>

    @Query("SELECT * FROM genre_assertions WHERE workId=:workId ORDER BY observedAt DESC, sourceId ASC, assertionId ASC, id ASC")
    fun observeGenreAssertionsForWork(workId: String): Flow<List<GenreAssertionEntity>>

    // --- Person Bookmarks (#399) ------------------------------------------

    /** Every bookmark of a given kind, newest first. */
    @Query("SELECT * FROM person_bookmarks WHERE kind = :kind ORDER BY createdAt DESC")
    fun getPersonBookmarksByKind(kind: String): Flow<List<PersonBookmarkEntity>>

    /** All bookmarked persons (both authors and narrators), newest first. */
    @Query("SELECT * FROM person_bookmarks ORDER BY createdAt DESC")
    fun getAllPersonBookmarks(): Flow<List<PersonBookmarkEntity>>

    /** One specific bookmark — null when the person is not bookmarked. */
    @Query("SELECT * FROM person_bookmarks WHERE kind = :kind AND id = :id LIMIT 1")
    suspend fun getPersonBookmark(kind: String, id: String): PersonBookmarkEntity?

    /** Observe one specific bookmark for real-time UI toggle. */
    @Query("SELECT * FROM person_bookmarks WHERE kind = :kind AND id = :id LIMIT 1")
    fun observePersonBookmark(kind: String, id: String): Flow<PersonBookmarkEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPersonBookmark(bookmark: PersonBookmarkEntity)

    /** A local edit while a cloud read was pending takes precedence over that response. */
    @Transaction
    suspend fun applyBookmarkIfUnchanged(
        expected: PersonBookmarkEntity?,
        incoming: PersonBookmarkEntity,
        pendingRemoval: () -> Boolean
    ) {
        if (getPersonBookmark(incoming.kind, incoming.id) == expected && !pendingRemoval()) {
            upsertPersonBookmark(incoming)
        }
    }

    /** Atomic read-modify-write door for a bookmark toggle. */
    @Transaction
    suspend fun togglePersonBookmark(bookmark: PersonBookmarkEntity): Boolean {
        val existing = getPersonBookmark(bookmark.kind, bookmark.id)
        return if (existing == null) {
            upsertPersonBookmark(bookmark)
            true
        } else {
            deletePersonBookmark(bookmark.kind, bookmark.id)
            false
        }
    }

    @Query("DELETE FROM person_bookmarks WHERE kind = :kind AND id = :id")
    suspend fun deletePersonBookmark(kind: String, id: String)

    @Query("UPDATE person_bookmarks SET notifyEnabled = :enabled, updatedAt = :updatedAt WHERE kind = :kind AND id = :id")
    suspend fun updatePersonBookmarkNotifyEnabled(kind: String, id: String, enabled: Boolean, updatedAt: Long)

    @Query("UPDATE person_bookmarks SET lastSeenAt = :lastSeenAt, updatedAt = :updatedAt WHERE kind = :kind AND id = :id")
    suspend fun updatePersonBookmarkLastSeen(kind: String, id: String, lastSeenAt: Long, updatedAt: Long)

    @Query("UPDATE person_bookmarks SET lastNotifiedAt = :lastNotifiedAt, lastNotifiedCount = :lastNotifiedCount, updatedAt = :lastNotifiedAt WHERE kind = :kind AND id = :id")
    suspend fun updatePersonBookmarkLastNotified(kind: String, id: String, lastNotifiedAt: Long, lastNotifiedCount: Int)
    // --- Feed snapshots (spec #462 ID6, #467) ------------------------------

    /** Upserts one feed snapshot row (REPLACE by sourceId + feedKey + pageCursor). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFeedSnapshot(snapshot: FeedSnapshotEntity)

    /** One snapshot row — the freshness decision (FeedSnapshotPolicy) is the caller's. */
    @Query(
        "SELECT * FROM feed_snapshots WHERE sourceId = :sourceId AND feedKey = :feedKey " +
            "AND pageCursor = :pageCursor LIMIT 1"
    )
    suspend fun getFeedSnapshot(sourceId: String, feedKey: String, pageCursor: String = ""): FeedSnapshotEntity?

    /** Replaces one collective row and retires a superseded legacy row atomically. */
    @Transaction
    suspend fun upsertCollectiveFeedSnapshot(candidate: FeedSnapshotEntity, legacyFeedKey: String? = null) {
        upsertFeedSnapshot(candidate)
        if (legacyFeedKey != null) clearFeedSnapshots(candidate.sourceId, legacyFeedKey)
    }

    /** Compares and replaces a collective block under the same Room write transaction. */
    @Transaction
    suspend fun activateCollectiveFeedIfUnchanged(
        expected: CollectiveFeedBlock?, candidate: FeedSnapshotEntity, fallbackFeedKey: String? = null
    ): Boolean {
        val row = getFeedSnapshot(candidate.sourceId, candidate.feedKey, candidate.pageCursor)
        val fallback = fallbackFeedKey?.takeIf { legacy ->
            getCollectiveSourceSnapshots(candidate.sourceId).none { it.feedKey.startsWith("$legacy-") }
        }
        val observedRow = row ?: fallback?.let { getFeedSnapshot(candidate.sourceId, it, candidate.pageCursor) }
        val current = observedRow?.let { CollectiveFeedBlockCodec.decode(it.cardsJson) }
        if (current != expected) return false
        upsertFeedSnapshot(candidate)
        if (fallbackFeedKey != null) clearFeedSnapshots(candidate.sourceId, fallbackFeedKey)
        return true
    }

    /** Admits the newest observed whole collective block in one Room write transaction. */
    @Transaction
    suspend fun activateCollectiveFeedIfNewer(candidate: FeedSnapshotEntity, fallbackFeedKey: String? = null): Boolean {
        val incoming = CollectiveFeedBlockCodec.decode(candidate.cardsJson) ?: return false
        if (incoming.cards.isEmpty()) return false
        val row = getFeedSnapshot(candidate.sourceId, candidate.feedKey, candidate.pageCursor)
        val fallback = fallbackFeedKey?.takeIf { legacy ->
            getCollectiveSourceSnapshots(candidate.sourceId).none { it.feedKey.startsWith("$legacy-") }
        }
        val observedRow = row ?: fallback?.let { getFeedSnapshot(candidate.sourceId, it, candidate.pageCursor) }
        val current = observedRow?.let { CollectiveFeedBlockCodec.decode(it.cardsJson) }
        if (!incoming.isNewerThan(current)) return false
        upsertFeedSnapshot(candidate)
        if (fallbackFeedKey != null) clearFeedSnapshots(candidate.sourceId, fallbackFeedKey)
        return true
    }

    /** Records an attempt on the latest valid collective row in one Room transaction. */
    @Transaction
    suspend fun recordCollectiveFeedAttempt(sourceId: String, feedKey: String, attempt: CollectiveAttempt, fallbackFeedKey: String? = null) {
        val fallback = fallbackFeedKey?.takeIf { legacy ->
            getCollectiveSourceSnapshots(sourceId).none { it.feedKey.startsWith("$legacy-") }
        }
        val row = getFeedSnapshot(sourceId, feedKey)
            ?: fallback?.let { getFeedSnapshot(sourceId, it) } ?: return
        val block = CollectiveFeedBlockCodec.decode(row.cardsJson) ?: return
        // Keep the latest row's cards, identity, version and time window.
        upsertFeedSnapshot(
            row.copy(cardsJson = CollectiveFeedBlockCodec.encode(block.copy(lastAttempt = attempt)))
        )
    }

    /** A late shared acknowledgement cannot relabel a concurrently activated row. */
    @Transaction
    suspend fun recordCollectiveFeedRevision(sourceId: String, feedKey: String, revision: Long, expected: CollectiveFeedBlock) {
        val row = getFeedSnapshot(sourceId, feedKey) ?: return
        val block = CollectiveFeedBlockCodec.decode(row.cardsJson) ?: return
        if (block.copy(lastAttempt = expected.lastAttempt) != expected || revision <= block.revision) return
        upsertFeedSnapshot(row.copy(cardsJson = CollectiveFeedBlockCodec.encode(block.copy(revision = revision))))
    }

    /** Every snapshot row of one feed, page order — a multi-page pull reads as one. */
    @Query(
        "SELECT * FROM feed_snapshots WHERE sourceId = :sourceId AND feedKey = :feedKey " +
            "ORDER BY pageCursor ASC"
    )
    suspend fun getFeedSnapshots(sourceId: String, feedKey: String): List<FeedSnapshotEntity>

    /** All collective identities of these sources, not only the legacy source/kind keys. */
    @Query("SELECT * FROM feed_snapshots WHERE pageCursor = '' AND sourceId IN (:sourceIds) " +
        "AND feedKey LIKE 'collective-%' ORDER BY sourceId, feedKey")
    fun observeCollectiveSourceSnapshots(sourceIds: List<String>): Flow<List<FeedSnapshotEntity>>

    @Query("SELECT * FROM feed_snapshots WHERE pageCursor = '' AND sourceId = :sourceId " +
        "AND feedKey LIKE 'collective-%' ORDER BY feedKey")
    suspend fun getCollectiveSourceSnapshots(sourceId: String): List<FeedSnapshotEntity>

    /** Drops one feed's snapshots (a changed page-cursor shape invalidates the old rows). */
    @Query("DELETE FROM feed_snapshots WHERE sourceId = :sourceId AND feedKey = :feedKey")
    suspend fun clearFeedSnapshots(sourceId: String, feedKey: String)

    /**
     * Spec-620 (#625) — atomically replaces one feed's snapshot rows: the clear
     * and the insert land in ONE Room transaction, so no reader ever observes a
     * half-replaced (momentarily empty) snapshot.
     */
    @Transaction
    suspend fun replaceFeedSnapshot(sourceId: String, feedKey: String, snapshot: FeedSnapshotEntity) {
        clearFeedSnapshots(sourceId, feedKey)
        upsertFeedSnapshot(snapshot)
    }

    // --- Popularity assertions (#485) ---------------------------------------

    /** Upserts source-signal assertions (REPLACE by id — a re-observation refreshes its row, never accumulates). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPopularityAssertions(assertions: List<PopularityAssertionEntity>)

    /** Every assertion of one kind — expiry is the caller's ([com.slukhayka.audiobooks.data.metadata.PopularityAssertionPolicy.isFresh]). */
    @Query("SELECT * FROM popularity_assertions WHERE kind = :kind")
    suspend fun popularityAssertions(kind: String): List<PopularityAssertionEntity>

    // --- Embedding vectors (#482) -------------------------------------------

    /** The cached vectors for the given Work ids (misses are simply absent). */
    @Query("SELECT * FROM embedding_vectors WHERE workId IN (:workIds)")
    suspend fun embeddingVectors(workIds: List<String>): List<EmbeddingVectorEntity>

    /** Every cached vector — the catalogue/signal pools read it in one pass. */
    @Query("SELECT * FROM embedding_vectors")
    suspend fun allEmbeddingVectors(): List<EmbeddingVectorEntity>

    /** Upserts vectors (REPLACE by workId — a changed text overwrites its row). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEmbeddingVectors(rows: List<EmbeddingVectorEntity>)

    // ------------------------------------------------------------------
    // Spec-53 T3 (#710) — persistent listener-submission states (restart-safe).
    // ------------------------------------------------------------------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSubmissionState(row: SubmissionStateEntity)

    @Query("SELECT * FROM submission_states WHERE sourceId = :sourceId LIMIT 1")
    suspend fun submissionStateBySourceId(sourceId: String): SubmissionStateEntity?

    /** Spec-53 T7 — the newest submission row of one library book. */
    @Query("SELECT * FROM submission_states WHERE bookId = :bookId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun submissionStateByBookId(bookId: String): SubmissionStateEntity?

    @Query("SELECT * FROM submission_states WHERE state = 'AWAITING_PLAY' ORDER BY createdAt")
    suspend fun awaitingSubmissionStates(): List<SubmissionStateEntity>

    /** Every row in one state — the watching cards (spec-53 T5) read it. */
    @Query("SELECT * FROM submission_states WHERE state = :state ORDER BY createdAt")
    suspend fun submissionStatesByState(state: String): List<SubmissionStateEntity>

    /** #837 — the rows a book card's honest submission badge derives from. */
    @Query(
        "SELECT * FROM submission_states " +
            "WHERE state IN ('PENDING_MODERATION', 'PUBLISHED', 'REFUSED')"
    )
    suspend fun badgeSubmissionStates(): List<SubmissionStateEntity>

    // ADR-0046 / spec-54 T13 (#863) — the Readthrough carrier. The APPEND-ONLY
    // journal lives inside the row (journalJson), so a pass is one write.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReadthrough(entity: ReadthroughEntity)

    @Query("SELECT * FROM readthroughs WHERE workId = :workId ORDER BY startedAt DESC")
    suspend fun readthroughsForWork(workId: String): List<ReadthroughEntity>

    @Query("SELECT * FROM readthroughs WHERE libraryEntryId = :libraryEntryId ORDER BY startedAt DESC")
    suspend fun readthroughsForEntry(libraryEntryId: String): List<ReadthroughEntity>

    @Query("SELECT * FROM readthroughs WHERE id = :id LIMIT 1")
    suspend fun readthroughById(id: String): ReadthroughEntity?

    /** #876 — every pass, for the reading journal and the yearly goal. */
    @Query("SELECT * FROM readthroughs")
    suspend fun allReadthroughs(): List<ReadthroughEntity>

    /**
     * #1469 — works with at least one FINISHED pass, newest-first shelf input.
     *
     * `finishedAt` is the completion mark, not `state`: a pass that was finished
     * and then superseded by a newer one keeps its timestamp, and the listener
     * did finish that book. Reading `state` instead would drop it the moment the
     * next pass starts.
     */
    @Query("SELECT DISTINCT workId FROM readthroughs WHERE finishedAt IS NOT NULL")
    fun observeFinishedWorkIds(): Flow<List<String>>

    /**
     * #1174 — the AUDIO passes the listener has abandoned, by Library Entry id.
     * The library badge and the book page read this ONE flow, so the mark shows
     * up on both surfaces the moment it is written.
     */
    @Query("SELECT libraryEntryId FROM readthroughs WHERE format = 'AUDIO' AND state = 'ABANDONED'")
    fun observeAbandonedAudioPasses(): Flow<List<String>>

    @Query("DELETE FROM readthroughs WHERE id = :id")
    suspend fun deleteReadthrough(id: String)

    /** Spec-53 T8 — drops one submission row (processed or discarded). */
    @Query("DELETE FROM submission_states WHERE sourceId = :sourceId")
    suspend fun deleteSubmissionState(sourceId: String)

    @Query(
        "UPDATE submission_states SET state = :state, reason = :reason, updatedAt = :updatedAt WHERE sourceId = :sourceId"
    )
    suspend fun updateSubmissionState(sourceId: String, state: String, reason: String?, updatedAt: Long)
}


/** ADR-0047 §4 / ADR-0063 — one «Імпортоване» row: the link id and its title. */
data class TriageRow(val bookId: String, val title: String)
