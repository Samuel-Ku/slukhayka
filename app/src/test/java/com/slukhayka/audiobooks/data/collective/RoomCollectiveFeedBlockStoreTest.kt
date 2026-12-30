package com.slukhayka.audiobooks.data.collective

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.FeedSnapshotEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #523 — the persisted block over `feed_snapshots`: one deterministic row per
 * block, an empty snapshot never activates, a recorded attempt never touches
 * the active cards or version, and a broken document is a miss.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomCollectiveFeedBlockStoreTest {

    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var store: RoomCollectiveFeedBlockStore

    private val key = collectiveBlockKey("soundbooks", CollectiveBlockKind.NEW_ARRIVALS)

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        store = RoomCollectiveFeedBlockStore(dao)
    }

    @After
    fun tearDown() = db.close()

    private fun block(
        cards: List<CollectiveBlockCard> = listOf(
            CollectiveBlockCard("soundbooks", "https://sound-books.net/kobzar", "Кобзар", "Шевченко")
        ),
        version: Long = 1L,
        status: CollectiveAttemptStatus = CollectiveAttemptStatus.SUCCESS
    ) = CollectiveFeedBlock(
        blockKey = key,
        sourceId = "soundbooks",
        kind = CollectiveBlockKind.NEW_ARRIVALS,
        name = "Новинки Sound-Books",
        provenanceUrl = "https://sound-books.net/new",
        cards = cards,
        fetchedAt = 1_000L,
        staleAfter = 1_000L + CollectiveBlockPolicy.NEW_ARRIVALS_TTL_MS,
        version = version,
        lastAttempt = CollectiveAttempt(1_000L, status)
    )

    @Test
    fun `legacy coverless shared blocks refresh even while their time TTL is fresh`() = runBlocking {
        for (source in listOf("lihtar", "audiobookmp3")) {
            val oldCard = if (source == "lihtar") {
                CollectiveBlockCard(source, "https://lihtar.in.ua/biblioteka/khudozhnja-literatura/ja-kamin-1", "Ja kamin 1", "")
            } else {
                CollectiveBlockCard(source, "https://audiobook-mp3.com/uk-audio-5523-jak-priborkati-drakona", "Як приборкати дракона", "Як приборкати дракона")
            }
            val legacy = block(cards = listOf(oldCard)).copy(sourceId = source, blockKey = newArrivalsBlockKey(source))
            store.activate(legacy)
            var calls = 0
            val fixed = oldCard.copy(title = "Справжня назва", author = "Автор", coverUrl = "https://covers.example/book.jpg")
            val refresh = CollectiveFeedRefresh(store, InMemoryCollectiveRefreshLease(), fetch = {
                calls++
                CollectiveRefreshOutcome.Success(legacy.copy(cards = listOf(fixed)))
            }, clock = { 2000L })
            assertEquals(listOf(fixed), refresh.read(legacy.blockKey)!!.cards)
            assertEquals(1, calls)
            assertEquals(listOf(fixed), refresh.read(legacy.blockKey)!!.cards)
            assertEquals("good metadata is reused", 1, calls)
        }
    }

    @Test
    fun `an activated block is read back whole`() = runBlocking {
        assertTrue(store.activate(block()))

        val active = store.active(key)
        assertEquals(block(), active)
        assertEquals(listOf("Кобзар"), active!!.cards.map { it.title })
    }

    @Test
    fun `an empty snapshot never activates`() = runBlocking {
        assertFalse(store.activate(block(cards = emptyList())))
        assertNull(store.active(key))
    }

    @Test
    fun `a recorded attempt keeps the cards and the version`() = runBlocking {
        store.activate(block(version = 4L))

        store.recordAttempt(key, CollectiveAttempt(2_000L, CollectiveAttemptStatus.TIMEOUT))

        val active = store.active(key)!!
        assertEquals(4L, active.version)
        assertEquals(1_000L, active.fetchedAt)
        assertEquals(listOf("Кобзар"), active.cards.map { it.title })
        assertEquals(CollectiveAttemptStatus.TIMEOUT, active.lastAttempt.status)
        assertEquals(2_000L, active.lastAttempt.at)
    }

    @Test
    fun `a broken stored document is a miss`() = runBlocking {
        dao.upsertFeedSnapshot(
            com.slukhayka.audiobooks.data.db.FeedSnapshotEntity(
                sourceId = "soundbooks",
                feedKey = collectiveFeedKey(CollectiveBlockKind.NEW_ARRIVALS),
                pageCursor = "",
                fetchedAt = 1_000L,
                cardsJson = "{not a block}"
            )
        )

        assertNull(store.active(key))
    }

    @Test
    fun `a different source never reads this block`() = runBlocking {
        store.activate(block())

        assertNull(store.active(collectiveBlockKey("sluhayua", CollectiveBlockKind.NEW_ARRIVALS)))
    }

    private fun collectionBlock(
        key: String,
        provenanceUrl: String,
        title: String,
        revision: Long = 0L
    ) = block().copy(
        blockKey = key,
        kind = CollectiveBlockKind.COLLECTIONS,
        provenanceUrl = provenanceUrl,
        cards = listOf(
            CollectiveBlockCard("soundbooks", "https://sound-books.net/$title", title, "Автор")
        ),
        revision = revision
    )

    @Test
    fun `two related collections keep separate Room rows`() = runBlocking {
        val a = collectiveBlockKey(
            "soundbooks",
            CollectiveBlockKind.COLLECTIONS,
            "https://sound-books.net/collections/do-a"
        )
        val b = collectiveBlockKey(
            "soundbooks",
            CollectiveBlockKind.COLLECTIONS,
            "https://sound-books.net/collections/do-b"
        )

        assertTrue(store.activate(collectionBlock(a, "https://sound-books.net/collections/do-a", "А")))
        assertTrue(store.activate(collectionBlock(b, "https://sound-books.net/collections/do-b", "Б")))

        assertEquals(listOf("А"), store.active(a)!!.cards.map { it.title })
        assertEquals(listOf("Б"), store.active(b)!!.cards.map { it.title })
    }

    @Test
    fun `a context-bearing key reads the legacy row as its last good block`() = runBlocking {
        val legacy = collectionBlock(
            collectiveBlockKey("soundbooks", CollectiveBlockKind.COLLECTIONS),
            "https://sound-books.net/collections/old",
            "Легасі"
        )
        dao.upsertFeedSnapshot(
            FeedSnapshotEntity(
                sourceId = "soundbooks",
                feedKey = collectiveFeedKey(CollectiveBlockKind.COLLECTIONS),
                pageCursor = "",
                fetchedAt = legacy.fetchedAt,
                cardsJson = CollectiveFeedBlockCodec.encode(legacy)
            )
        )

        val contextual = collectiveBlockKey(
            "soundbooks",
            CollectiveBlockKind.COLLECTIONS,
            "https://sound-books.net/collections/do-a"
        )

        assertEquals(listOf("Легасі"), store.active(contextual)!!.cards.map { it.title })
    }

    @Test
    fun `the server revision is recorded without touching cards or version`() = runBlocking {
        store.activate(block(version = 4L))
        val attempt = CollectiveAttempt(2_000L, CollectiveAttemptStatus.EMPTY)
        store.recordAttempt(key, attempt)
        store.recordRevision(block(version = 4L), revision = 7L)

        val active = store.active(key)!!
        assertEquals(attempt, active.lastAttempt)
        assertEquals(7L, active.revision)
        assertEquals(4L, active.version)
        assertEquals(listOf("Кобзар"), active.cards.map { it.title })
    }

    @Test
    fun `another device can replace the cards with the same local version while publishing`() = runBlocking {
        val local = block()
        val remote = local.copy(cards = listOf(local.cards.single().copy(title = "Other")), revision = 5L)
        for (target in listOf(store, InMemoryCollectiveFeedBlockStore())) {
            assertTrue(target.activate(local))
            assertTrue(target.activateIfNewer(remote))
            target.recordRevision(local, revision = 6L)
            assertEquals(remote, target.active(key))
        }
    }

    @Test
    fun `a late revision for an older activation is ignored`() = runBlocking {
        store.activate(block(version = 4L))
        store.recordRevision(block(version = 4L), revision = 7L)

        store.recordRevision(block(version = 3L), revision = 9L)

        assertEquals(7L, store.active(key)!!.revision)
    }

    @Test
    fun `canonical activation retires a legacy row and its revoked cards`() = runBlocking {
        val legacyKey = collectiveBlockKey("soundbooks", CollectiveBlockKind.COLLECTIONS)
        val legacy = collectionBlock(
            legacyKey,
            "https://sound-books.net/collections/old",
            "Стара"
        ).copy(cards = listOf(
            CollectiveBlockCard("soundbooks", "https://sound-books.net/old-a", "Стара A", "Автор"),
            CollectiveBlockCard("soundbooks", "https://sound-books.net/old-b", "Відкликана B", "Автор")
        ))
        val canonicalKey = collectiveBlockKey(
            "soundbooks",
            CollectiveBlockKind.COLLECTIONS,
            "https://sound-books.net/collections/do-a"
        )
        val canonical = collectionBlock(
            canonicalKey,
            "https://sound-books.net/collections/do-a",
            "Нова A"
        ).copy(
            fetchedAt = 2_000L,
            staleAfter = 2_000L + CollectiveBlockPolicy.DEFAULT_TTL_MS,
            version = 2L,
            lastAttempt = CollectiveAttempt(2_000L, CollectiveAttemptStatus.SUCCESS)
        )

        assertTrue(store.activate(legacy))
        assertTrue(store.activate(canonical))

        assertNull(dao.getFeedSnapshot("soundbooks", collectiveFeedKey(CollectiveBlockKind.COLLECTIONS)))
        assertNull(store.active(legacyKey))
        assertEquals(canonical, store.active(canonicalKey))
        assertEquals(listOf(canonicalKey), store.keys("soundbooks", CollectiveBlockKind.COLLECTIONS))
        assertEquals(listOf(canonical), CollectiveOverviewBlocks(store).read(listOf("soundbooks")))
    }

    @Test
    fun `pre-existing legacy and canonical rows never duplicate or resurrect revoked cards`() = runBlocking {
        val legacyKey = collectiveBlockKey("soundbooks", CollectiveBlockKind.COLLECTIONS)
        val legacy = collectionBlock(
            legacyKey,
            "https://sound-books.net/collections/old",
            "Стара"
        ).copy(cards = listOf(
            CollectiveBlockCard("soundbooks", "https://sound-books.net/old-a", "Стара A", "Автор"),
            CollectiveBlockCard("soundbooks", "https://sound-books.net/old-b", "Відкликана B", "Автор")
        ))
        val canonicalKey = collectiveBlockKey(
            "soundbooks",
            CollectiveBlockKind.COLLECTIONS,
            "https://sound-books.net/collections/do-a"
        )
        val canonical = collectionBlock(
            canonicalKey,
            "https://sound-books.net/collections/do-a",
            "Нова A"
        ).copy(
            fetchedAt = 2_000L,
            staleAfter = 2_000L + CollectiveBlockPolicy.DEFAULT_TTL_MS,
            version = 2L,
            lastAttempt = CollectiveAttempt(2_000L, CollectiveAttemptStatus.SUCCESS)
        )
        val legacyFeedKey = collectiveFeedKey(CollectiveBlockKind.COLLECTIONS)
        for (seeded in listOf(legacy, canonical)) {
            val ref = parseCollectiveBlockKey(seeded.blockKey)!!
            dao.upsertFeedSnapshot(
                FeedSnapshotEntity(
                    sourceId = seeded.sourceId,
                    feedKey = collectiveFeedKey(ref),
                    pageCursor = "",
                    fetchedAt = seeded.fetchedAt,
                    cardsJson = CollectiveFeedBlockCodec.encode(seeded)
                )
            )
        }
        val siblingB = collectiveBlockKey(
            "soundbooks",
            CollectiveBlockKind.COLLECTIONS,
            "https://sound-books.net/collections/do-b"
        )
        val legacyRowBefore = dao.getFeedSnapshot("soundbooks", legacyFeedKey)!!

        assertNull("legacy identity is shadowed by the canonical row", store.active(legacyKey))
        assertFalse(store.hasStoredRow(legacyKey))
        assertFalse("retired legacy identity cannot activate", store.activate(legacy))
        assertFalse("retired legacy identity cannot admit newer", store.activateIfNewer(legacy))
        assertFalse("retired legacy identity cannot replace", store.activateIfUnchanged(legacy, legacy))
        assertEquals(canonical, store.active(canonicalKey))
        assertNull("a new sibling must not fall back to the legacy row", store.active(siblingB))
        assertEquals(listOf(canonicalKey), store.keys("soundbooks", CollectiveBlockKind.COLLECTIONS))
        assertEquals(listOf(canonical), CollectiveOverviewBlocks(store).read(listOf("soundbooks")))

        store.recordAttempt(siblingB, CollectiveAttempt(3_000L, CollectiveAttemptStatus.TIMEOUT))
        assertEquals(
            "an attempt for an absent sibling leaves the legacy row untouched",
            legacyRowBefore,
            dao.getFeedSnapshot("soundbooks", legacyFeedKey)
        )
    }

    @Test
    fun `a corrupt canonical row still shadows the legacy row`() = runBlocking {
        val legacyKey = collectiveBlockKey("soundbooks", CollectiveBlockKind.COLLECTIONS)
        val legacy = collectionBlock(
            legacyKey,
            "https://sound-books.net/collections/old",
            "Стара"
        )
        dao.upsertFeedSnapshot(
            FeedSnapshotEntity(
                sourceId = legacy.sourceId,
                feedKey = collectiveFeedKey(CollectiveBlockKind.COLLECTIONS),
                pageCursor = "",
                fetchedAt = legacy.fetchedAt,
                cardsJson = CollectiveFeedBlockCodec.encode(legacy)
            )
        )
        val canonicalKey = collectiveBlockKey(
            "soundbooks",
            CollectiveBlockKind.COLLECTIONS,
            "https://sound-books.net/collections/do-a"
        )
        dao.upsertFeedSnapshot(
            FeedSnapshotEntity(
                sourceId = "soundbooks",
                feedKey = collectiveFeedKey(parseCollectiveBlockKey(canonicalKey)!!),
                pageCursor = "",
                fetchedAt = 2_000L,
                cardsJson = "{not a block}"
            )
        )

        assertNull(store.active(legacyKey))
        assertNull(store.active(canonicalKey))
        assertEquals(emptyList<String>(), store.keys("soundbooks", CollectiveBlockKind.COLLECTIONS))
        assertEquals(emptyList<CollectiveFeedBlock>(), CollectiveOverviewBlocks(store).read(listOf("soundbooks")))
    }
}
