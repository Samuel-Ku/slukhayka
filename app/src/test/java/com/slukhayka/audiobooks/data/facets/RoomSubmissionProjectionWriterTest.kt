package com.slukhayka.audiobooks.data.facets

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.TombstoneEntity
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.imports.ChapterOrder
import com.slukhayka.audiobooks.data.metadata.MetadataAssertions
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.metadata.SubmissionAccessMode
import com.slukhayka.audiobooks.data.metadata.SubmissionChapter
import com.slukhayka.audiobooks.data.metadata.SubmissionPublication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ADR-0035 / #605 — the local projection of published submissions against an
 * in-memory Room database (the LibraryImportSubmissionTest harness): a
 * second install materializes the source in the CATALOG shape (Works +
 * WorkSource + Edition + Source + tracks — never an Audiobooks/library row),
 * the same narration dedups to ONE Work, a complete same URL is a no-op, a
 * metadata-only publication materializes identity with NO playable tracks
 * (honest unavailable), and a locally tombstoned Work stays blocked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomSubmissionProjectionWriterTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var writer: RoomSubmissionProjectionWriter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        writer = RoomSubmissionProjectionWriter(dao)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun publication(
        url: String,
        title: String = "Острів Дума",
        author: String? = "Стівен Кінг",
        narrator: String? = "Сергій Філатов",
        chapters: List<SubmissionChapter> = listOf(
            SubmissionChapter("Розділ 1", "https://www.youtube.com/watch?v=6XIPkMFZf-0"),
            SubmissionChapter("Розділ 2", "https://www.youtube.com/watch?v=biwxkjI06KA")
        ),
        accessMode: String = SubmissionAccessMode.YOUTUBE,
        submittedAt: Long = 1_000
    ) = SubmissionPublication(
        sourceUrl = url,
        accessMode = accessMode,
        title = title,
        author = author,
        narrator = narrator,
        chapters = chapters,
        verifiedAt = submittedAt - 100,
        submittedAt = submittedAt,
        submitterId = "device-1"
    )

    @Test
    fun `different narrators of one work retain their own chapters and tracks`() = runBlocking {
        val first = publication("https://www.youtube.com/playlist?list=PLfirstVoice")
        val second = publication(
            "https://www.youtube.com/playlist?list=PLsecondVoice",
            narrator = "Інший виконавець",
            chapters = listOf(SubmissionChapter("Інша начитка", "https://www.youtube.com/watch?v=biwxkjI06KA"))
        )
        writer.apply(listOf(first))
        val firstSource = dao.getSourceByUrl(first.sourceUrl)!!
        val firstEditionId = firstSource.editionId!!
        val firstChapters = dao.getChaptersListForEdition(firstEditionId)
        val firstTracks = dao.getTracksForSourceSync(firstSource.id)

        writer.apply(listOf(second))
        val secondSource = dao.getSourceByUrl(second.sourceUrl)!!
        val secondEditionId = secondSource.editionId!!
        val claims = dao.getWorkSourcesForWorkSync(firstSource.bookId).associateBy { it.sourceUrl }
        assertEquals(firstEditionId, claims.getValue(first.sourceUrl).editionId)
        assertEquals(secondEditionId, claims.getValue(second.sourceUrl).editionId)
        val secondChapters = dao.getChaptersListForEdition(secondEditionId)
        assertEquals(firstSource.bookId, secondSource.bookId)
        assertTrue(firstEditionId != secondEditionId)
        assertEquals(firstChapters, dao.getChaptersListForEdition(firstEditionId))
        assertEquals(first.chapters.map { it.title }, firstChapters.map { it.title })
        assertEquals(second.chapters.map { it.title }, secondChapters.map { it.title })
        assertTrue(firstChapters.map { it.id }.intersect(secondChapters.map { it.id }.toSet()).isEmpty())
        assertEquals(firstTracks, dao.getTracksForSourceSync(firstSource.id))
        assertEquals(second.chapters.map { it.watchUrl }, dao.getTracksForSourceSync(secondSource.id).map { it.url })
        assertEquals(2, dao.getEditionById(firstEditionId)!!.totalChapters)
        assertEquals(1, dao.getEditionById(secondEditionId)!!.totalChapters)

        writer.apply(listOf(first, second))
        assertEquals(firstChapters, dao.getChaptersListForEdition(firstEditionId))
        assertEquals(secondChapters, dao.getChaptersListForEdition(secondEditionId))
    }

    @Test
    fun `same URL with conflicting known voices withdraws proof and preserves playback state`() = runBlocking {
        val first = publication("https://www.youtube.com/playlist?list=PLsamePage")
        writer.apply(listOf(first))
        val source = dao.getSourceByUrl(first.sourceUrl)!!
        val edition = dao.getEditionById(source.editionId!!)!!
        val chapters = dao.getChaptersListForEdition(edition.id)
        val tracks = dao.getTracksForSourceSync(source.id)
        val progress = com.slukhayka.audiobooks.data.db.PlaybackProgressEntity(
            edition.id, source.bookId, currentPositionSeconds = 123, lastListenedAt = 42, preferredSpeed = 1.5f
        )
        dao.savePlaybackProgress(progress)
        val conflicting = first.copy(narrator = "Інший відомий голос")

        writer.apply(listOf(conflicting, conflicting, first))

        assertNull(dao.getWorkSourcesForWorkSync(source.bookId).single().editionId)
        assertEquals(source, dao.getSourceByUrl(first.sourceUrl))
        assertEquals(edition, dao.getEditionById(edition.id))
        assertEquals(chapters, dao.getChaptersListForEdition(edition.id))
        assertEquals(tracks, dao.getTracksForSourceSync(source.id))
        assertEquals(progress, dao.getPlaybackProgressSyncByEdition(edition.id))
    }

    @Test
    fun `extending a legacy edition retains its existing chapter identities`() = runBlocking {
        val first = publication("https://www.youtube.com/playlist?list=PLlegacyVoice")
        writer.apply(listOf(first))
        val source = dao.getSourceByUrl(first.sourceUrl)!!
        val editionId = source.editionId!!
        db.openHelper.writableDatabase.execSQL(
            "UPDATE chapters SET id = bookId || '-ch' || (chapterIndex + 1) WHERE editionId = ?",
            arrayOf(editionId)
        )
        val legacyChapters = dao.getChaptersListForEdition(editionId)
        assertEquals(listOf("${source.bookId}-ch1", "${source.bookId}-ch2"), legacyChapters.map { it.id })
        val extended = publication(
            "https://www.youtube.com/playlist?list=PLlegacyVoiceExtended",
            chapters = first.chapters + SubmissionChapter("Розділ 3", "https://www.youtube.com/watch?v=6XIPkMFZf-0")
        )
        writer.apply(listOf(extended))
        val chapters = dao.getChaptersListForEdition(editionId)
        assertEquals(legacyChapters, chapters.take(2))
        assertEquals(extended.chapters.map { it.title }, chapters.map { it.title })
        assertEquals(listOf(0, 1, 2), chapters.map { it.chapterIndex })
        writer.apply(listOf(first, extended))
        assertEquals(chapters, dao.getChaptersListForEdition(editionId))
    }

    @Test
    fun `colliding publication URL hashes keep separate sources tracks and retries`() = runBlocking {
        val firstUrl = "https://www.youtube.com/playlist?list=PLAa"
        val secondUrl = "https://www.youtube.com/playlist?list=PLBB"
        assertEquals(firstUrl.hashCode(), secondUrl.hashCode())
        val first = publication(firstUrl)
        val second = publication(secondUrl, chapters = listOf(
            SubmissionChapter("Інша копія", "https://www.youtube.com/watch?v=biwxkjI06KA")))
        writer.apply(listOf(first))
        val firstSource = dao.getSourceByUrl(firstUrl)!!
        val firstTracks = dao.getTracksForSourceSync(firstSource.id)
        writer.apply(listOf(second))
        val secondSource = dao.getSourceByUrl(secondUrl)!!
        assertTrue(firstSource.id != secondSource.id)
        assertEquals(firstSource.editionId, secondSource.editionId)
        assertEquals(firstSource, dao.getSourceByUrl(firstUrl))
        assertEquals(firstTracks, dao.getTracksForSourceSync(firstSource.id))
        val secondTracks = dao.getTracksForSourceSync(secondSource.id)
        assertEquals(second.chapters.map { it.watchUrl }, secondTracks.map { it.url })
        assertTrue(secondTracks.all { it.sourceId == secondSource.id })
        assertTrue(firstTracks.map { it.id }.intersect(secondTracks.map { it.id }.toSet()).isEmpty())
        writer.apply(listOf(first, second, publication("https://www.youtube.com/playlist?list=PLlater")))
        assertEquals(firstTracks, dao.getTracksForSourceSync(firstSource.id))
        assertEquals(secondTracks, dao.getTracksForSourceSync(secondSource.id))
        assertEquals(3, dao.getSourcesForBookSync(firstSource.bookId).size)
        val catalogueClaims = dao.getWorkSourcesForWorkSync(firstSource.bookId)
        assertEquals(3, catalogueClaims.size)
        assertEquals(setOf(firstUrl, secondUrl, "https://www.youtube.com/playlist?list=PLlater"),
            catalogueClaims.map { it.sourceUrl }.toSet())
    }

    @Test
    fun `track failure rolls back source and retry completes without duplicates`() = runBlocking {
        val url = "https://www.youtube.com/playlist?list=PLatomic"
        val publication = publication(url)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_second_track BEFORE INSERT ON source_tracks " +
                "WHEN NEW.trackIndex = 1 BEGIN SELECT RAISE(ABORT, 'controlled track failure'); END"
        )
        var failed = false
        try {
            writer.apply(listOf(publication))
        } catch (failure: Exception) {
            assertTrue("failure must come from the SQLite trigger",
                generateSequence<Throwable>(failure) { it.cause }.any { it.message?.contains("controlled track failure") == true })
            failed = true
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_second_track")
        }
        assertTrue("actual SQLite trigger must fail insertion", failed)
        assertNull("failed initial tracks must not leave the dedup shortcut armed", dao.getSourceByUrl(url))
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM source_tracks").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
        writer.apply(listOf(publication))
        val source = dao.getSourceByUrl(url)!!
        val tracks = dao.getTracksForSourceSync(source.id)
        assertEquals(2, tracks.size)
        assertEquals(publication.chapters.map { it.watchUrl }, tracks.sortedBy { it.trackIndex }.map { it.url })
        writer.apply(listOf(publication.copy(chapters = emptyList())))
        assertEquals(source, dao.getSourceByUrl(url))
        assertEquals(tracks, dao.getTracksForSourceSync(source.id))
    }

    @Test
    fun `a published source materializes in the catalog shape`() = runBlocking {
        writer.apply(listOf(publication("https://www.youtube.com/playlist?list=PLking1")))

        val work = dao.findWorkByMergeKey(MergeKey.keyFor("Острів Дума", "Стівен Кінг"))
        assertTrue("the Work exists by mergeKey", work != null)
        val workSources = dao.getWorkSourcesForWorkSync(work!!.id)
        assertEquals(1, workSources.size)
        assertEquals("https://www.youtube.com/playlist?list=PLking1", workSources.single().sourceUrl)

        val sources = dao.getSourcesForBookSync(work.id)
        assertEquals(1, sources.size)
        assertEquals("youtube", sources.single().type)
        assertEquals(2, dao.getTracksForSourceSync(sources.single().id).size)
        assertEquals(2, dao.getChaptersListForBook(work.id).size)
        assertTrue(
            "tracks carry canonical watch URLs — the resolver seam streams them",
            dao.getTracksForSourceSync(sources.single().id)
                .all { it.url!!.startsWith("https://www.youtube.com/watch?v=") }
        )
        assertTrue(
            "the consumer gets a CATALOG entry, never a silent library book",
            dao.getAllAudiobooksOnce().isEmpty()
        )
    }

    @Test
    fun `the same narration with another url lands as a second source of ONE work`() = runBlocking {
        writer.apply(
            listOf(
                publication("https://www.youtube.com/playlist?list=PLking1"),
                publication("https://www.youtube.com/playlist?list=PLking1-variant")
            )
        )

        val work = dao.findWorkByMergeKey(MergeKey.keyFor("Острів Дума", "Стівен Кінг"))!!
        // Both sources land under the SAME Work (mergeKey dedup — one Work, never two).
        assertEquals(2, dao.getWorkSourcesForWorkSync(work.id).size)
        assertEquals(2, dao.getSourcesForBookSync(work.id).size)
        assertTrue("both sources belong to the one Work", dao.getSourcesForBookSync(work.id).all { it.bookId == work.id })
        assertEquals("chapters never duplicate", 2, dao.getChaptersListForBook(work.id).size)
    }

    @Test
    fun `the same url re-arriving is a no-op`() = runBlocking {
        val doc = publication("https://www.youtube.com/playlist?list=PLking1")
        writer.apply(listOf(doc))
        writer.apply(listOf(doc))

        val work = dao.findWorkByMergeKey(MergeKey.keyFor("Острів Дума", "Стівен Кінг"))!!
        assertEquals(1, dao.getWorkSourcesForWorkSync(work.id).size)
        assertEquals(1, dao.getSourcesForBookSync(work.id).size)
        assertEquals(2, dao.getChaptersListForBook(work.id).size)
    }

    @Test
    fun `a metadata-only publication is honestly unavailable - no fabricated tracks`() = runBlocking {
        writer.apply(
            listOf(publication("https://t.me/archivesofabookua/123", chapters = emptyList()))
        )

        val work = dao.findWorkByMergeKey(MergeKey.keyFor("Острів Дума", "Стівен Кінг"))
        assertTrue("the identity still materializes", work != null)
        assertEquals(1, dao.getWorkSourcesForWorkSync(work!!.id).size)
        assertTrue("no source rows - playback finds nothing honest", dao.getSourcesForBookSync(work.id).isEmpty())
        assertTrue(dao.getChaptersListForBook(work.id).isEmpty())
    }

    @Test
    fun `a tg preview publication materializes identity with honest unavailable`() = runBlocking {
        // ADR-0035 п. 13 / #606 — the RED verdict: a TG post publishes as
        // metadata only; another install sees the Work + the telegram
        // WorkSource claim, but NO Source rows and NO tracks — playback
        // honestly finds nothing, never a fabricated stream.
        writer.apply(
            listOf(
                publication(
                    url = "https://t.me/stivenkingua/168",
                    accessMode = SubmissionAccessMode.TG_PREVIEW,
                    chapters = emptyList(),
                    title = "Джералдова гра",
                    author = null,
                    narrator = "Alex Nekrasov"
                )
            )
        )

        // No author claim → the blank-identity contract: the Work lives under
        // its own stable id, never under a mergeKey.
        val workId = "w-telegram-${Integer.toHexString("https://t.me/stivenkingua/168".hashCode())}"
        val workSources = dao.getWorkSourcesForWorkSync(workId)
        assertEquals(1, workSources.size)
        assertEquals(com.slukhayka.audiobooks.data.source.SourceIds.TELEGRAM, workSources.single().sourceId)
        assertEquals("https://t.me/stivenkingua/168", workSources.single().sourceUrl)
        assertTrue("no Source rows - the honest unavailable surface", dao.getSourcesForBookSync(workId).isEmpty())
        assertTrue(dao.getChaptersListForBook(workId).isEmpty())
        assertTrue("never a silent library book", dao.getAllAudiobooksOnce().isEmpty())
    }

    @Test
    fun `an unknown access mode is skipped entirely`() = runBlocking {
        writer.apply(
            listOf(
                publication("https://example.com/future", accessMode = "some-future-mode")
            )
        )
        // No Work, no source, nothing materialized — an old app never guesses.
        assertNull(dao.findWorkByMergeKey(MergeKey.keyFor("Острів Дума", "Стівен Кінг")))
    }

    @Test
    fun `a locally tombstoned work stays blocked`() = runBlocking {
        dao.insertTombstone(TombstoneEntity(bookId = MergeKey.keyFor("Острів Дума", "Стівен Кінг")))
        writer.apply(listOf(publication("https://www.youtube.com/playlist?list=PLking1")))

        assertNull(dao.findWorkByMergeKey(MergeKey.keyFor("Острів Дума", "Стівен Кінг")))
    }

    @Test
    fun `blank identity gets its own stable work and never merges`() = runBlocking {
        writer.apply(
            listOf(publication("https://www.youtube.com/watch?v=6XIPkMFZf-0", title = "Гаррі Поттер 1", author = null))
        )
        val works = dao.getWorkSourcesForWorkSync("w-youtube-${Integer.toHexString("https://www.youtube.com/watch?v=6XIPkMFZf-0".hashCode())}")
        assertEquals(1, works.size)
        assertNull(dao.findWorkByMergeKey(MergeKey.keyFor("Гаррі Поттер 1", "")))
    }

    @Test
    fun `the submitted edition keeps its narrator and observed chapter count`() = runBlocking {
        writer.apply(listOf(publication("https://www.youtube.com/playlist?list=PLking1").copy(durationSeconds = 780L)))
        val work = dao.findWorkByMergeKey(MergeKey.keyFor("Острів Дума", "Стівен Кінг"))!!
        val edition = dao.getEditionById(
            com.slukhayka.audiobooks.data.EditionId.forBook(
                MergeKey.keyFor("Острів Дума", "Стівен Кінг"),
                work.id,
                "Сергій Філатов"
            )
        )
        assertTrue(edition != null)
        assertEquals("Сергій Філатов", edition!!.narrator)
        assertEquals(2, edition.totalChapters)
        assertEquals(780L, edition.totalDurationSeconds)
        assertEquals(1_000L, edition.addedAt)
    }
    @Test
    fun `retry fills a missing track without replacing downloads or listening anchors`() = runBlocking {
        val doc = publication("https://www.youtube.com/playlist?list=PLrepair")
        writer.apply(listOf(doc))
        val source = dao.getSourceByUrl(doc.sourceUrl)!!
        val edition = dao.getEditionById(source.editionId!!)!!
        val chapters = dao.getChaptersListForEdition(edition.id)
        val work = dao.getWorkById(source.bookId)
        val claims = dao.getWorkSourcesForWorkSync(source.bookId)
        val first = dao.getTracksForSourceSync(source.id).first()
        dao.updateTrackDownloadState(first.id, true, "/private/downloaded-first.opus")
        dao.updateTrackContentHash(first.id, "known-content-hash")
        val downloaded = dao.getTrackById(first.id)!!
        val progress = PlaybackProgressEntity(editionId = edition.id, bookId = source.bookId,
            currentChapterIndex = 1, currentPositionSeconds = 43, lastListenedAt = 1234,
            lastPausedAtEpochMs = 1200, preferredSpeed = 1.25f)
        dao.savePlaybackProgress(progress)
        val bookmark = BookmarkEntity(id = 42, bookId = source.bookId, editionId = edition.id,
            chapterIndex = 1, chapterTitle = chapters[1].title, timestampSeconds = 30,
            note = "Збережене місце", createdAt = 1000)
        dao.insertBookmark(bookmark)
        db.openHelper.writableDatabase.execSQL(
            "DELETE FROM source_tracks WHERE sourceId = ? AND trackIndex = 1", arrayOf(source.id))

        writer.apply(listOf(doc))
        val repaired = dao.getTracksForSourceSync(source.id)
        assertEquals(doc.chapters.map { it.watchUrl }, repaired.map { it.url })
        assertEquals(downloaded, repaired.first())
        assertEquals(source, dao.getSourceByUrl(doc.sourceUrl))
        assertEquals(edition, dao.getEditionById(edition.id))
        assertEquals(chapters, dao.getChaptersListForEdition(edition.id))
        assertEquals(work, dao.getWorkById(source.bookId))
        assertEquals(claims, dao.getWorkSourcesForWorkSync(source.bookId))
        assertEquals(progress, dao.getPlaybackProgressSyncByEdition(edition.id))
        assertEquals(bookmark, dao.getBookmarkById(42))
        writer.apply(listOf(doc))
        assertEquals(repaired, dao.getTracksForSourceSync(source.id))
    }

    @Test
    fun `retry of an empty old source repairs atomically after a track write failure`() = runBlocking {
        val doc = publication("https://www.youtube.com/playlist?list=PLemptyRepair", author = null)
        writer.apply(listOf(doc))
        val source = dao.getSourceByUrl(doc.sourceUrl)!!
        val chapters = dao.getChaptersListForEdition(source.editionId!!)
        db.openHelper.writableDatabase.execSQL("DELETE FROM source_tracks WHERE sourceId = ?", arrayOf(source.id))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_repair_track BEFORE INSERT ON source_tracks " +
                "WHEN NEW.trackIndex = 1 BEGIN SELECT RAISE(ABORT, 'controlled repair failure'); END")
        var failed = false
        try {
            writer.apply(listOf(doc))
        } catch (failure: Exception) {
            assertTrue(generateSequence<Throwable>(failure) { it.cause }
                .any { it.message?.contains("controlled repair failure") == true })
            failed = true
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_repair_track")
        }
        assertTrue("actual SQLite trigger must fail repair", failed)
        assertTrue(dao.getTracksForSourceSync(source.id).isEmpty())
        assertEquals(source, dao.getSourceByUrl(doc.sourceUrl))
        assertEquals(chapters, dao.getChaptersListForEdition(source.editionId!!))
        writer.apply(listOf(doc))
        assertEquals(doc.chapters.map { it.watchUrl }, dao.getTracksForSourceSync(source.id).map { it.url })
        writer.apply(listOf(doc))
        assertEquals(2, dao.getTracksForSourceSync(source.id).size)
    }

    @Test
    fun `retry leaves an incomplete source unchanged when rendition evidence conflicts`() = runBlocking {
        for (case in listOf("narrator", "chapter count", "chapter title", "existing URL", "manual order",
            "chapter owner", "chapter index", "edition count", "edition narrator", "duplicate track index", "track id collision",
            "missing chapter", "missing edition", "empty publication", "tombstone", "source edition", "source type",
            "source work", "work identity")) {
            db.clearAllTables()
            var doc = publication("https://www.youtube.com/playlist?list=PLconflict")
            writer.apply(listOf(doc))
            val source = dao.getSourceByUrl(doc.sourceUrl)!!
            val chapters = dao.getChaptersListForEdition(source.editionId!!)
            db.openHelper.writableDatabase.execSQL(
                "DELETE FROM source_tracks WHERE sourceId = ? AND trackIndex = 1", arrayOf(source.id))
            when (case) {
                "narrator" -> doc = doc.copy(narrator = "Інший виконавець")
                "chapter count" -> doc = doc.copy(chapters = doc.chapters.take(1))
                "chapter title" -> doc = doc.copy(chapters = doc.chapters.map { it.copy(title = "Інша назва") })
                "existing URL" -> dao.insertTracks(listOf(dao.getTracksForSourceSync(source.id).single()
                    .copy(url = "https://www.youtube.com/watch?v=other")))
                "manual order" -> {
                    val ids = chapters.map { it.id }
                    dao.reorderChapterPairs(source.bookId, ids, ids.reversed())
                    dao.reorderChapterPairs(source.bookId, ids.reversed(), ids)
                    assertTrue(dao.getCorrectionsForMergeKey(ChapterOrder.key(source.bookId)).isNotEmpty())
                }
                "chapter owner" -> db.openHelper.writableDatabase.execSQL(
                    "UPDATE chapters SET bookId = 'different-work' WHERE id = ?", arrayOf(chapters[1].id))
                "chapter index" -> dao.updateChapterIndex(chapters[1].id, 3)
                "edition count" -> dao.replaceEdition(dao.getEditionById(source.editionId!!)!!.copy(totalChapters = 3))
                "edition narrator" -> dao.replaceEdition(dao.getEditionById(source.editionId!!)!!
                    .copy(narrator = "Змінений виконавець"))
                "duplicate track index" -> dao.insertTracks(listOf(dao.getTracksForSourceSync(source.id).single()
                    .copy(id = "duplicate-index")))
                "track id collision" -> {
                    val other = source.copy(id = "other-source", url = "https://www.youtube.com/playlist?list=PLother")
                    dao.insertSources(listOf(other))
                    dao.insertTracks(listOf(SourceTrackEntity(
                        id = MetadataAssertions.trackId(source.id, 1), sourceId = other.id,
                        trackIndex = 1, url = doc.chapters[1].watchUrl)))
                }
                "missing chapter" -> db.openHelper.writableDatabase.execSQL(
                    "DELETE FROM chapters WHERE id = ?", arrayOf(chapters[1].id))
                "missing edition" -> db.openHelper.writableDatabase.execSQL(
                    "DELETE FROM editions WHERE id = ?", arrayOf(source.editionId))
                "empty publication" -> doc = doc.copy(chapters = emptyList())
                "tombstone" -> dao.insertTombstone(TombstoneEntity(bookId = source.bookId))
                "source edition" -> dao.insertSources(listOf(source.copy(editionId = "missing-edition")))
                "source type" -> dao.insertSources(listOf(source.copy(type = "local")))
                "source work" -> dao.insertSources(listOf(source.copy(bookId = "different-work")))
                "work identity" -> doc = doc.copy(title = "Інший твір")
            }
            val beforeSource = dao.getSourceByUrl(doc.sourceUrl)
            val beforeChapters = dao.getChaptersListForEdition(source.editionId!!)
            val beforeTracks = dao.getTracksForBookSync(source.bookId)
            val beforeSourceTracks = dao.getTracksForSourceSync(source.id)
            writer.apply(listOf(doc))
            assertEquals(case, beforeSource, dao.getSourceByUrl(doc.sourceUrl))
            assertEquals(case, beforeChapters, dao.getChaptersListForEdition(source.editionId!!))
            assertEquals(case, beforeTracks, dao.getTracksForBookSync(source.bookId))
            assertEquals(case, beforeSourceTracks, dao.getTracksForSourceSync(source.id))
        }
    }

}
