package com.slukhayka.audiobooks.data.ingest

import com.slukhayka.audiobooks.data.metadata.RejectedSubmission
import com.slukhayka.audiobooks.data.metadata.SubmissionAccessMode
import com.slukhayka.audiobooks.testing.FakeSharedBookMetaStore
import com.slukhayka.audiobooks.data.metadata.SharedBookMetaStore
import com.slukhayka.audiobooks.data.metadata.SubmissionCandidate
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR-0035 / #605/#607 — the publication door, fixture-tested: a bare link
 * insert with NO real playback verdict publishes NOTHING; a verified
 * submission publishes the honest observed claims and consumes one daily
 * budget slot; the same normalized URL is refused honestly on a repeat; the
 * store keys by the URL so one link lives once.
 */
class SubmissionPublisherTest {

    private val store = FakeSharedBookMetaStore()
    private var now = 10_000L
    private val verification = SubmissionVerification { now }
    private val policy = SubmissionPolicy(store, verification) { now }
    private val publisher = SubmissionPublisher(store, policy) { now }

    private val kingPlaylistJson = """
        {
          "_type": "playlist",
          "id": "PLking1",
          "title": "Стівен Кінг - Острів Дума",
          "entries": [
            {"_type": "url", "ie_key": "Youtube", "id": "6XIPkMFZf-0", "url": "https://www.youtube.com/watch?v=6XIPkMFZf-0", "title": "Острів Дума. Розділ 1"},
            {"_type": "url", "ie_key": "Youtube", "id": "biwxkjI06KA", "url": "https://www.youtube.com/watch?v=biwxkjI06KA", "title": "Острів Дума. Розділ 2"}
          ]
        }
    """.trimIndent()

    private val playlistUrl = "https://www.youtube.com/playlist?list=PLking1"
    private val sourceId = "youtube-ed1-abc"

    @Test
    fun `concurrent publishers cannot both spend the final slot`() = runBlocking {
        repeat(SubmissionPolicy.DAILY_SUBMISSION_LIMIT.toInt() - 1) { policy.consume("device-1") }
        verification.record(sourceId, actualPlaybackStarted = true)
        val slowStore = object : SharedBookMetaStore by store {
            override suspend fun enqueueCandidate(candidate: SubmissionCandidate): Boolean {
                yield()
                return store.enqueueCandidate(candidate)
            }
        }
        val first = async {
            SubmissionPublisher(slowStore, policy) { now }
                .publish(playlistUrl, kingPlaylistJson, "@channel", sourceId, "device-1")
        }
        val second = async {
            publisher.publishTgMetadata("https://t.me/channel/42", "Книга", null, null, null, null, "device-1")
        }
        assertEquals(SubmissionPublisher.Result.PUBLISHED, first.await())
        assertEquals(SubmissionPublisher.Result.DAILY_LIMIT_REACHED, second.await())
        assertEquals(1, store.candidatePuts.size)
    }

    @Test
    fun `bare link insert without a verdict publishes nothing`() = runBlocking {
        val result = publisher.publish(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-1")
        assertEquals(SubmissionPublisher.Result.NOT_VERIFIED, result)
        assertTrue("nothing was handed to the shared store", store.submissionPuts.isEmpty())
        assertEquals("no budget slot was consumed", 0L, store.getSubmissionCount("device-1", "0"))
    }

    @Test
    fun `verified submission publishes the honest observed claims and consumes one slot`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        val result = publisher.publish(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-1")
        assertEquals(SubmissionPublisher.Result.PUBLISHED, result)

        val publication = store.submissionPuts.single()
        assertEquals(playlistUrl, publication.sourceUrl)
        assertEquals(SubmissionAccessMode.YOUTUBE, publication.accessMode)
        assertEquals("Стівен Кінг", publication.author)
        assertEquals("Острів Дума", publication.title)
        // Moderation T1 (#834) — the CANDIDATE carries the observed chapter
        // COUNT; per-chapter watch URLs ride inside metadataJson, so the queue
        // document itself can never carry a signed or fabricated URL.
        val candidate = store.candidatePuts.single()
        assertEquals(2, candidate.chaptersCount)
        assertTrue(
            "the queued link is canonical, never a signed one",
            candidate.canonicalUrl.startsWith("https://") && !candidate.canonicalUrl.contains("signature=")
        )
        assertEquals("the verdict moment rides the document", 10_000L, publication.verifiedAt)
        assertEquals("the write moment is the clock", 10_000L, publication.submittedAt)
        val queued = store.candidatePuts.single()
        assertEquals("the queue carries the submitter HASH", 64, queued.submitterHash.length)
        assertTrue("the raw device id never reaches the queue", queued.submitterHash != "device-1")
        assertEquals("the publish consumed one daily slot", 1L, store.getSubmissionCount("device-1", "0"))
    }

    @Test
    fun `single-video metadata carries the observed duration`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        val singleJson = """{"id": "6XIPkMFZf-0", "title": "Стівен Кінг - Острів Дума", "duration": 5400}"""
        assertEquals(
            SubmissionPublisher.Result.PUBLISHED,
            publisher.publish("https://youtu.be/6XIPkMFZf-0", singleJson, "@stivenkingua", sourceId, "device-1")
        )
        assertEquals(5_400L, store.submissionPuts.single().durationSeconds)
    }

    @Test
    fun `garbage metadata publishes nothing`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        assertEquals(
            SubmissionPublisher.Result.METADATA_FAILED,
            publisher.publish(playlistUrl, "not json", "@stivenkingua", sourceId, "device-1")
        )
        assertTrue(store.submissionPuts.isEmpty())
    }

    @Test
    fun `the same url is refused honestly on a repeat`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        assertEquals(SubmissionPublisher.Result.PUBLISHED, publisher.publish(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-1"))
        assertEquals(
            "the repeat is refused, not silently duplicated",
            SubmissionPublisher.Result.ALREADY_PUBLISHED,
            publisher.publish(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-2")
        )
        assertEquals("one document, one put", 1, store.submissionPuts.size)
        assertEquals(1, store.getSubmissionPage(null, 100).publications.size)
        assertEquals("the refused repeat consumed no slot", 1L, store.getSubmissionCount("device-1", "0"))
    }

    // ---------------------------------------------------------------------
    // The TG door (ADR-0035 п. 13 / #606) — metadata-only by the RED verdict
    // ---------------------------------------------------------------------

    private val tgPostUrl = "https://t.me/stivenkingua/168"

    @Test
    fun `a tg post publishes as metadata-only with no verdict and no chapters`() = runBlocking {
        val result = publisher.publishTgMetadata(
            url = tgPostUrl,
            title = "Джералдова гра",
            author = null,
            narrator = "Alex Nekrasov",
            coverUrl = "https://cdn4.telesco.pe/file/cover.jpg",
            description = "Опис: Цей відпочинок у віддаленому літньому будиночку…",
            submitterId = "device-1"
        )
        assertEquals(SubmissionPublisher.Result.PUBLISHED, result)

        val publication = store.submissionPuts.single()
        assertEquals(tgPostUrl, publication.sourceUrl)
        assertEquals(SubmissionAccessMode.TG_PREVIEW, publication.accessMode)
        assertEquals("Джералдова гра", publication.title)
        assertEquals(null, publication.author)
        assertEquals("Alex Nekrasov", publication.narrator)
        assertTrue("no chapters - the honest unavailable state", publication.chapters.isEmpty())
        assertEquals("no duration is claimed", null, publication.durationSeconds)
        assertEquals(
            "verifiedAt is honestly 0 - no playback verdict ever fired",
            0L,
            publication.verifiedAt
        )
        assertEquals("the metadata publish consumed one daily slot", 1L, store.getSubmissionCount("device-1", "0"))
    }

    @Test
    fun `a blank-title tg post publishes nothing`() = runBlocking {
        assertEquals(
            SubmissionPublisher.Result.METADATA_FAILED,
            publisher.publishTgMetadata(tgPostUrl, title = "   ", author = null, narrator = null, coverUrl = null, description = null, submitterId = "device-1")
        )
        assertTrue(store.submissionPuts.isEmpty())
    }

    @Test
    fun `a repeated tg url is refused honestly and consumes nothing`() = runBlocking {
        assertEquals(
            SubmissionPublisher.Result.PUBLISHED,
            publisher.publishTgMetadata(tgPostUrl, title = "Джералдова гра", author = null, narrator = null, coverUrl = null, description = null, submitterId = "device-1")
        )
        assertEquals(
            SubmissionPublisher.Result.ALREADY_PUBLISHED,
            publisher.publishTgMetadata(tgPostUrl, title = "Джералдова гра", author = null, narrator = null, coverUrl = null, description = null, submitterId = "device-2")
        )
        assertEquals(1, store.submissionPuts.size)
        assertEquals(1L, store.getSubmissionCount("device-1", "0"))
        assertEquals("the refused repeat consumed nothing", 0L, store.getSubmissionCount("device-2", "0"))
    }

    // ---------------------------------------------------------------------
    // The curator door (ADR-0035 п. 12 / #608) — the seeder mode
    // ---------------------------------------------------------------------

    @Test
    fun `curator publish is verified and never consumes the daily budget`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        assertEquals(
            SubmissionPublisher.Result.PUBLISHED,
            publisher.publishCurator(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-curator")
        )
        assertEquals(1, store.submissionPuts.size)
        assertEquals("the curator has no daily budget", 0L, store.getSubmissionCount("device-curator", "0"))
        assertEquals(playlistUrl, store.submissionPuts.single().sourceUrl)
    }

    @Test
    fun `curator publish without a verdict publishes nothing`() = runBlocking {
        assertEquals(
            SubmissionPublisher.Result.NOT_VERIFIED,
            publisher.publishCurator(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-curator")
        )
        assertTrue(store.submissionPuts.isEmpty())
        assertEquals(0L, store.getSubmissionCount("device-curator", "0"))
    }

    @Test
    fun `curator repeat of a published url is refused`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        assertEquals(
            SubmissionPublisher.Result.PUBLISHED,
            publisher.publishCurator(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-curator")
        )
        assertEquals(
            SubmissionPublisher.Result.ALREADY_PUBLISHED,
            publisher.publishCurator(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-curator")
        )
        assertEquals(1, store.submissionPuts.size)
    }

    @Test
    fun `curator garbage metadata publishes nothing`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        assertEquals(
            SubmissionPublisher.Result.METADATA_FAILED,
            publisher.publishCurator(playlistUrl, "not json", "@stivenkingua", sourceId, "device-curator")
        )
        assertTrue(store.submissionPuts.isEmpty())
    }

    @Test
    fun `the tg url dedups against a youtube publication of the same link`() = runBlocking {
        // One shared base: the URL hash is the key regardless of mode.
        store.seedSubmission(
            com.slukhayka.audiobooks.data.metadata.SubmissionPublication(
                sourceUrl = tgPostUrl,
                accessMode = SubmissionAccessMode.YOUTUBE,
                title = "Джералдова гра",
                chapters = emptyList(),
                verifiedAt = 1_000L,
                submittedAt = 1_000L,
                submitterId = "device-0"
            )
        )
        assertEquals(
            SubmissionPublisher.Result.ALREADY_PUBLISHED,
            publisher.publishTgMetadata(tgPostUrl, title = "Джералдова гра", author = null, narrator = null, coverUrl = null, description = null, submitterId = "device-1")
        )
        assertEquals("only the direct put landed", 1, store.submissionPuts.size)
        assertEquals(0L, store.getSubmissionCount("device-1", "0"))
    }

    // --- Spec-53 T12: the deferred publication ------------------------------

    private suspend fun spendTheDay(deviceId: String) {
        repeat(SubmissionPolicy.DAILY_SUBMISSION_LIMIT.toInt()) {
            store.incrementSubmissionCount(deviceId, SubmissionPolicy.dayKeyOf(now))
        }
    }

    @Test
    fun `a spent day defers the publication and writes nothing`() = runBlocking {
        spendTheDay("device-1")

        val result = publisher.publishDeferred(
            playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-1", verifiedAt = 5_000L
        )

        assertEquals(SubmissionPublisher.Result.DAILY_LIMIT_REACHED, result)
        assertTrue("the limit is respected, never bypassed", store.submissionPuts.isEmpty())
    }

    @Test
    fun `the next day publishes the stored verdict without a second playback`() = runBlocking {
        spendTheDay("device-1")

        // Tomorrow: a fresh budget, and the verdict stamp from yesterday.
        now += 86_400_000L
        val result = publisher.publishDeferred(
            playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-1", verifiedAt = 5_000L
        )

        assertEquals(SubmissionPublisher.Result.PUBLISHED, result)
        val publication = store.submissionPuts.single()
        assertEquals("Стівен Кінг", publication.author)
        assertEquals("Острів Дума", publication.title)
        assertEquals("the original verdict moment is kept honestly", 5_000L, publication.verifiedAt)
        assertEquals(
            "the new day spends its own slot",
            1L,
            store.getSubmissionCount("device-1", SubmissionPolicy.dayKeyOf(now))
        )
    }

    @Test
    fun `a deferred publication honours a document another device already published`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        publisher.publish(playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-2")

        now += 86_400_000L
        val result = publisher.publishDeferred(
            playlistUrl, kingPlaylistJson, "@stivenkingua", sourceId, "device-1", verifiedAt = 5_000L
        )

        assertEquals(SubmissionPublisher.Result.ALREADY_PUBLISHED, result)
        assertEquals("no duplicate document", 1, store.submissionPuts.size)
    }
    @Test
    fun `a rejected canonical link never queues a candidate, in any URL shape`() = runBlocking {
        verification.record(sourceId, actualPlaybackStarted = true)
        val canonical = SubmissionUrlCanonicalizer.canonicalOrSelf("https://youtu.be/6XIPkMFZf-0")
        store.rejected[canonical] =
            RejectedSubmission(canonical, "неаудіокнига", 1L, "curator-bot")
        val singleJson = """{"id": "6XIPkMFZf-0", "title": "Стівен Кінг - Острів Дума", "duration": 5400}"""

        for (variant in listOf(
            "https://youtu.be/6XIPkMFZf-0",
            "https://m.youtube.com/watch?v=6XIPkMFZf-0&t=10"
        )) {
            assertEquals(
                "«$variant» is the SAME canonical link, so the bot's rejection holds",
                SubmissionPublisher.Result.REJECTED,
                publisher.publish(variant, singleJson, "@stivenkingua", sourceId, "device-1")
            )
        }

        assertTrue("no candidate was queued", store.candidatePuts.isEmpty())
        assertTrue("nothing reached the old publication door", store.submissionPuts.isEmpty())
        assertEquals(
            "a rejected link spends no daily budget",
            0L,
            store.getSubmissionCount("device-1", "0")
        )
    }
}
