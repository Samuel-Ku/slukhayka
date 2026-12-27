package com.slukhayka.audiobooks.data.metadata

import com.slukhayka.audiobooks.data.source.SourceAccessCandidate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedSourceProfilePublisherTest {

    @Test
    fun `explicit content evidence gates only its source Edition without erasing a good profile`() = runBlocking {
        val entry = SharedProfileEntry(profile(), 1_000L, ProfileProvenance.SOURCE_VERIFIED)
        for (finding in SourceContentFinding.values()) {
            for (confidence in SourceContentConfidence.values()) {
                val evidence = SourceContentAssessment("soundbooks", "edition-a", finding, confidence,
                    1_000L, "Controlled fixture reviewed against the complete recording")
                val lookup = SourceContentAssessmentLookup { _, _ -> evidence }
                val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
                val outcome = VerifiedSourceProfileReader(EntryStore(entry), probe, contentAssessments = lookup, nowMillis = { 1_001L })
                    .read("soundbooks", "edition-a")
                val expected = when {
                    evidence.confirmedMismatch -> VerifiedProfileReadOutcome.Missing
                    evidence.needsRecheck -> VerifiedProfileReadOutcome.BrowserRequired
                    else -> VerifiedProfileReadOutcome.Ready(entry)
                }
                assertEquals("$finding $confidence", expected, outcome)
                assertEquals(if (evidence.confirmedMismatch || evidence.needsRecheck) 0 else 1, probe.calls)
                val writes = RecordingStore()
                assertEquals(if (evidence.confirmedMismatch || evidence.needsRecheck) ProfilePublication.LOCAL_ONLY else ProfilePublication.PUBLISHED,
                    VerifiedSourceProfilePublisher(writes, RecordingProbe(CleanProfileProbeVerdict.PLAYABLE), contentAssessments = lookup, nowMillis = { 1_001L })
                        .publish(verified(playerOpened = true)))
                assertEquals(if (evidence.confirmedMismatch || evidence.needsRecheck) 0 else 1, writes.writes)
                // The same evidence cannot suppress a different Edition.
                assertEquals(VerifiedProfileReadOutcome.Ready(entry),
                    VerifiedSourceProfileReader(EntryStore(entry), RecordingProbe(CleanProfileProbeVerdict.PLAYABLE), contentAssessments = lookup, nowMillis = { 1_001L })
                        .read("soundbooks", "another-edition"))
            }
        }
    }

    @Test
    fun `publishes only after player verdict and cookie free probe`() = runBlocking {
        val store = RecordingStore()
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        val outcome = VerifiedSourceProfilePublisher(store, probe, nowMillis = { 123L }).publish(
            VerifiedSourceProfile(
                sourceId = "soundbooks",
                editionId = "edition-a",
                playerOpened = true,
                source = SourceAccessCandidate("soundbooks", url = "https://sound-books.net/book"),
                profile = profile()
            )
        )

        assertEquals(ProfilePublication.PUBLISHED, outcome)
        assertEquals("edition-a", store.editionId)
        assertEquals(ProfileProvenance.SOURCE_VERIFIED, store.provenance?.source)
        assertEquals(123L, store.provenance?.resolvedAt)
        assertEquals(mapOf("Referer" to "https://sound-books.net/"), probe.headers)
    }

    @Test
    fun `cookie bound or stale candidate stays local without refreshing profile`() = runBlocking {
        val store = RecordingStore()
        val publisher = VerifiedSourceProfilePublisher(
            store,
            RecordingProbe(CleanProfileProbeVerdict.BLOCKED),
            nowMillis = { 999L }
        )

        val outcome = publisher.publish(verified(playerOpened = true))

        assertEquals(ProfilePublication.LOCAL_ONLY, outcome)
        assertEquals(0, store.writes)
    }

    @Test
    fun `firebase absence or failed write never changes successful local recovery`() = runBlocking {
        val absent = VerifiedSourceProfilePublisher(null, RecordingProbe(CleanProfileProbeVerdict.PLAYABLE))
        assertEquals(ProfilePublication.LOCAL_ONLY, absent.publish(verified(playerOpened = true)))

        val failed = VerifiedSourceProfilePublisher(FailingStore(), RecordingProbe(CleanProfileProbeVerdict.PLAYABLE))
        assertEquals(ProfilePublication.LOCAL_ONLY, failed.publish(verified(playerOpened = true)))
    }

    @Test
    fun `no player verdict never probes or publishes`() = runBlocking {
        val store = RecordingStore()
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)

        assertEquals(
            ProfilePublication.LOCAL_ONLY,
            VerifiedSourceProfilePublisher(store, probe).publish(verified(playerOpened = false))
        )
        assertEquals(0, probe.calls)
        assertTrue(store.writes == 0)
    }

    @Test
    fun `reader rejects stale or blocked verified shortcut with browser outcome`() = runBlocking {
        val old = System.currentTimeMillis() - ProfileFreshness.FRESHNESS_MILLIS
        val store = EntryStore(SharedProfileEntry(profile(), old, ProfileProvenance.SOURCE_VERIFIED))

        assertEquals(
            VerifiedProfileReadOutcome.BrowserRequired,
            VerifiedSourceProfileReader(store, RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)).read("soundbooks", "edition-a")
        )

        val fresh = EntryStore(SharedProfileEntry(profile(), System.currentTimeMillis(), ProfileProvenance.SOURCE_VERIFIED))
        assertEquals(
            VerifiedProfileReadOutcome.BrowserRequired,
            VerifiedSourceProfileReader(fresh, RecordingProbe(CleanProfileProbeVerdict.BLOCKED)).read("soundbooks", "edition-a")
        )
    }

    @Test
    fun `verified shortcut is stale at the exact twenty four hour boundary`() = runBlocking {
        val observedAt = 5_000L
        val entry = SharedProfileEntry(profile(), observedAt, ProfileProvenance.SOURCE_VERIFIED)
        val store = EntryStore(entry)
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)

        assertTrue(
            VerifiedSourceProfileReader(
                store,
                probe,
                nowMillis = { observedAt + VerifiedSourceProfileFreshness.FRESHNESS_MILLIS - 1 }
            ).read("soundbooks", "edition-a") is VerifiedProfileReadOutcome.Ready
        )
        assertEquals(
            VerifiedProfileReadOutcome.BrowserRequired,
            VerifiedSourceProfileReader(
                store,
                probe,
                nowMillis = { observedAt + VerifiedSourceProfileFreshness.FRESHNESS_MILLIS }
            ).read("soundbooks", "edition-a")
        )
    }

    @Test
    fun `signed chapter urls are never published`() = runBlocking {
        val store = RecordingStore()
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        val outcome = VerifiedSourceProfilePublisher(store, probe, nowMillis = { 1L }).publish(
            verified(playerOpened = true).copy(
                profile = BookProfile(
                    chapters = listOf(ProfileChapter("1", "https://cdn.redirectto.cc/x.mp3?expire=1"))
                )
            )
        )

        assertEquals(ProfilePublication.LOCAL_ONLY, outcome)
        assertEquals(0, store.writes)
    }

    @Test
    fun `an unchanged verified record is not rewritten`() = runBlocking {
        val entry = SharedProfileEntry(profile(), 5L, ProfileProvenance.SOURCE_VERIFIED)
        val store = EntryStore(entry)
        val outcome = VerifiedSourceProfilePublisher(
            store,
            RecordingProbe(CleanProfileProbeVerdict.PLAYABLE),
            nowMillis = { 999L }
        ).publish(verified(playerOpened = true))

        assertEquals(ProfilePublication.PUBLISHED, outcome)
        assertEquals(0, store.writes)
        assertEquals(5L, store.getProfileEntry("soundbooks", "edition-a").resolvedAt)
    }

    @Test
    fun `a changed verified profile is rewritten with a fresh stamp`() = runBlocking {
        val entry = SharedProfileEntry(profile(), 5L, ProfileProvenance.SOURCE_VERIFIED)
        val store = EntryStore(entry)
        val changed = verified(playerOpened = true).copy(
            profile = BookProfile(
                chapters = listOf(ProfileChapter("1", "https://s1.reasd.org/book-v2.mp3", 60L))
            )
        )
        val outcome = VerifiedSourceProfilePublisher(
            store,
            RecordingProbe(CleanProfileProbeVerdict.PLAYABLE),
            nowMillis = { 7L }
        ).publish(changed)

        assertEquals(ProfilePublication.PUBLISHED, outcome)
        assertEquals(1, store.writes)
        assertEquals(7L, store.provenance?.resolvedAt)
    }

    @Test
    fun `confirmed substitution never publishes even after successful audio playback`() = runBlocking {
        val store = RecordingStore()
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        val publisher = VerifiedSourceProfilePublisher(store, probe)
        val candidate = verified(true)
        assertEquals(ProfilePublication.LOCAL_ONLY, publisher.publish(candidate.copy(sourceId = "4read")))
        assertEquals(ProfilePublication.LOCAL_ONLY, publisher.publish(candidate.copy(source = SourceAccessCandidate("4read"))))
        assertEquals(ProfilePublication.LOCAL_ONLY, publisher.publish(candidate.copy(
            sourceId = "4read", source = SourceAccessCandidate("4read")
        )))
        assertEquals(0, probe.calls)
        assertEquals(0, store.writes)
        // The independent, legitimate source of the same Edition remains usable.
        assertEquals(ProfilePublication.PUBLISHED, publisher.publish(candidate))
        assertEquals(1, store.writes)
    }

    @Test
    fun `fresh legacy verified substitution is refused without network probe`() = runBlocking {
        val entry = SharedProfileEntry(profile(), 5000L, ProfileProvenance.SOURCE_VERIFIED)
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        val reader = VerifiedSourceProfileReader(EntryStore(entry), probe, nowMillis = { 5001L })
        assertEquals(VerifiedProfileReadOutcome.Missing, reader.read("4read", "edition-a"))
        assertEquals(0, probe.calls)
        assertTrue(reader.read("soundbooks", "edition-a") is VerifiedProfileReadOutcome.Ready)
        assertEquals(1, probe.calls)
    }

    @Test
    fun `different legitimate source identities never certify one another`() = runBlocking {
        val store = RecordingStore()
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        val publisher = VerifiedSourceProfilePublisher(store, probe)
        val mixed = verified(true).copy(source = SourceAccessCandidate("sluhayua"))

        assertEquals(ProfilePublication.LOCAL_ONLY, publisher.publish(mixed))
        assertEquals(0, probe.calls)
        assertEquals(0, store.writes)
    }

    @Test
    fun `a safe first chapter cannot certify a refused or signed later chapter`() = runBlocking {
        val refusedOrPrivate = listOf(
            "https://s1.reasd.org/notice/announcement.mp3",
            "https://4read.org/book.mp3",
            "https://cdn.example.org/book.mp3?expire=123"
        )
        for (url in refusedOrPrivate) {
            val mixed = profile().copy(chapters = profile().chapters + ProfileChapter("2", url))
            val store = RecordingStore()
            val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
            assertEquals(
                url, ProfilePublication.LOCAL_ONLY,
                VerifiedSourceProfilePublisher(store, probe).publish(verified(true).copy(profile = mixed))
            )
            val reader = VerifiedSourceProfileReader(
                EntryStore(SharedProfileEntry(mixed, 5000L, ProfileProvenance.SOURCE_VERIFIED)),
                probe, nowMillis = { 5001L }
            )
            assertEquals(url, VerifiedProfileReadOutcome.BrowserRequired, reader.read("soundbooks", "edition-a"))
            assertEquals(url, 0, probe.calls)
            assertEquals(url, 0, store.writes)
        }
    }

    @Test
    fun `legitimate multi CDN profile remains publishable and readable`() = runBlocking {
        // Sharing a CDN host does not identify a source or prove substitution.
        val legitimate = profile().copy(chapters = profile().chapters +
            ProfileChapter("2", "https://cdn.example.org/other-chapter.mp3"))
        val store = RecordingStore()
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        assertEquals(
            ProfilePublication.PUBLISHED,
            VerifiedSourceProfilePublisher(store, probe).publish(verified(true).copy(profile = legitimate))
        )
        val reader = VerifiedSourceProfileReader(
            EntryStore(SharedProfileEntry(legitimate, 5000L, ProfileProvenance.SOURCE_VERIFIED)),
            probe, nowMillis = { 5001L }
        )
        assertTrue(reader.read("soundbooks", "edition-a") is VerifiedProfileReadOutcome.Ready)
        assertEquals(1, store.writes)
        assertEquals(2, probe.calls)
    }

    @Test
    fun `repeated physical audio requires recheck and cannot overwrite a good profile`() = runBlocking {
        val good = profile()
        val store = EntryStore(SharedProfileEntry(good, 5000L, ProfileProvenance.SOURCE_VERIFIED))
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        val publisher = VerifiedSourceProfilePublisher(store, probe)
        // Fragments are not sent in HTTP requests; default port and host case
        // also cannot turn the same recording into another chapter.
        for (repeatedUrl in listOf(
            "https://s1.reasd.org/book.mp3",
            "https://S1.REASD.ORG:443/book.mp3#chapter-two"
        )) {
            val repeated = good.copy(chapters = good.chapters + ProfileChapter("Розділ 2", repeatedUrl))
            assertEquals(ProfileRecheckReason.DUPLICATE_AUDIO, profileRecheckReason(repeated))
            assertEquals(
                ProfilePublication.LOCAL_ONLY,
                publisher.publish(verified(true).copy(profile = repeated))
            )
            val reader = VerifiedSourceProfileReader(
                EntryStore(SharedProfileEntry(repeated, 5000L, ProfileProvenance.SOURCE_VERIFIED)),
                probe, nowMillis = { 5001L }
            )
            assertEquals(VerifiedProfileReadOutcome.BrowserRequired, reader.read("soundbooks", "edition-a"))
        }
        assertEquals(0, probe.calls)
        assertEquals(0, store.writes)
        assertEquals(good, store.getProfileEntry("soundbooks", "edition-a").profile)
        assertTrue(
            VerifiedSourceProfileReader(store, probe, nowMillis = { 5001L })
                .read("soundbooks", "edition-a") is VerifiedProfileReadOutcome.Ready
        )
    }

    @Test
    fun `distinct query selected recordings and repeated titles remain valid`() = runBlocking {
        val legitimate = BookProfile(chapters = listOf(
            ProfileChapter("Розділ", "https://cdn.example.org/audio?id=1"),
            ProfileChapter("Розділ", "https://cdn.example.org/audio?id=2")
        ))
        val store = RecordingStore()
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        assertEquals(
            ProfilePublication.PUBLISHED,
            VerifiedSourceProfilePublisher(store, probe).publish(verified(true).copy(profile = legitimate))
        )
        assertEquals(1, probe.calls)
        assertEquals(1, store.writes)
    }

    @Test
    fun `explicit chapter gap requires recheck without replacing a good copy`() = runBlocking {
        val good = profile()
        val store = EntryStore(SharedProfileEntry(good, 5000L, ProfileProvenance.SOURCE_VERIFIED))
        val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
        for (titles in listOf(
            listOf("Розділ 1", "Розділ 3"),
            listOf("Chapter 01", "Chapter 02", "Chapter 04"),
            listOf("Rozdział 1.", "Rozdział 3.")
        )) {
            val incomplete = BookProfile(chapters = titles.mapIndexed { index, title ->
                ProfileChapter(title, "https://cdn.example.org/$index.mp3")
            })
            assertEquals(ProfileRecheckReason.MISSING_CHAPTER, profileRecheckReason(incomplete))
            assertEquals(
                ProfilePublication.LOCAL_ONLY,
                VerifiedSourceProfilePublisher(store, probe).publish(verified(true).copy(profile = incomplete))
            )
            val reader = VerifiedSourceProfileReader(
                EntryStore(SharedProfileEntry(incomplete, 5000L, ProfileProvenance.SOURCE_VERIFIED)),
                probe, nowMillis = { 5001L }
            )
            assertEquals(VerifiedProfileReadOutcome.BrowserRequired, reader.read("soundbooks", "edition-a"))
        }
        assertEquals(0, probe.calls)
        assertEquals(0, store.writes)
        assertEquals(good, store.getProfileEntry("soundbooks", "edition-a").profile)
        assertTrue(
            VerifiedSourceProfileReader(store, probe, nowMillis = { 5001L })
                .read("soundbooks", "edition-a") is VerifiedProfileReadOutcome.Ready
        )
    }

    @Test
    fun `dates parts and unnumbered titles do not invent missing chapters`() = runBlocking {
        for (titles in listOf(
            listOf("Chapter 1", "Chapter 2", "Chapter 3"),
            listOf("2024-01-01", "2024-01-03"),
            listOf("Chapter 2024", "Chapter 2026"),
            listOf("1", "3"),
            listOf("Part 1", "Part 3"),
            listOf("Chapter 1.1", "Chapter 1.3"),
            listOf("Розділ 1 — 2024-01-01", "Розділ 3 — 2024-01-03"),
            listOf("Chapter 1", "Epilogue"),
            listOf("Introduction", "Conclusion")
        )) {
            val legitimate = BookProfile(chapters = titles.mapIndexed { index, title ->
                ProfileChapter(title, "https://cdn.example.org/$index.mp3")
            })
            val store = RecordingStore()
            val probe = RecordingProbe(CleanProfileProbeVerdict.PLAYABLE)
            assertEquals(titles.toString(), null, profileRecheckReason(legitimate))
            assertEquals(
                titles.toString(), ProfilePublication.PUBLISHED,
                VerifiedSourceProfilePublisher(store, probe).publish(verified(true).copy(profile = legitimate))
            )
            assertTrue(
                titles.toString(), VerifiedSourceProfileReader(
                    EntryStore(SharedProfileEntry(legitimate, 5000L, ProfileProvenance.SOURCE_VERIFIED)),
                    probe, nowMillis = { 5001L }
                ).read("soundbooks", "edition-a") is VerifiedProfileReadOutcome.Ready
            )
            assertEquals(1, store.writes)
            assertEquals(2, probe.calls)
        }
    }

    private fun verified(playerOpened: Boolean) = VerifiedSourceProfile(
        sourceId = "soundbooks",
        editionId = "edition-a",
        playerOpened = playerOpened,
        source = SourceAccessCandidate("soundbooks", url = "https://sound-books.net/book"),
        profile = profile()
    )

    private fun profile() = BookProfile(
        chapters = listOf(ProfileChapter("Розділ 1", "https://s1.reasd.org/book.mp3", 60L))
    )

    private class RecordingProbe(private val result: CleanProfileProbeVerdict) : CleanProfileProber {
        var calls = 0
        var headers: Map<String, String> = emptyMap()
        override suspend fun probe(url: String, headers: Map<String, String>): CleanProfileProbeVerdict {
            calls++
            this.headers = headers
            return result
        }
    }

    private open class RecordingStore : SharedBookMetaStore {
        var writes = 0
        var editionId: String? = null
        var provenance: ProfileProvenance? = null
        override suspend fun getDuration(editionId: String): Long? = null
        override suspend fun getDurations(editionIds: List<String>): Map<String, Long> = emptyMap()
        override suspend fun putDuration(editionId: String, durationSeconds: Long, provenance: DurationProvenance) = Unit
        override suspend fun getProfile(sourceId: String, editionId: String): BookProfile? = null
        override suspend fun getProfileEntry(sourceId: String, editionId: String): SharedProfileEntry? = null
        override suspend fun putProfile(sourceId: String, editionId: String, profile: BookProfile, provenance: ProfileProvenance) {
            writes++
            this.editionId = editionId
            this.provenance = provenance
        }
        override suspend fun getCover(mergeKey: String): String? = null
        override suspend fun getCovers(mergeKeys: List<String>): Map<String, String> = emptyMap()
        override suspend fun putCover(mergeKey: String, coverUrl: String, provenance: CoverProvenance) = Unit
    }

    private class FailingStore : RecordingStore() {
        override suspend fun putProfile(sourceId: String, editionId: String, profile: BookProfile, provenance: ProfileProvenance) {
            error("firebase unavailable")
        }
    }

    private class EntryStore(private val entry: SharedProfileEntry) : RecordingStore() {
        override suspend fun getProfileEntry(sourceId: String, editionId: String): SharedProfileEntry = entry
    }
}
