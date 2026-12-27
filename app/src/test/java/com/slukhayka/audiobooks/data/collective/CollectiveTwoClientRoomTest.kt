package com.slukhayka.audiobooks.data.collective

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** In-process clients, not two phones or a live Firestore transport. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CollectiveTwoClientRoomTest {
    private fun block(context: String, titles: List<String>, revision: Long = 1L): CollectiveFeedBlock {
        val url = "https://sound-books.net/collections/$context"
        return CollectiveFeedBlock(
            blockKey = collectiveBlockKey("soundbooks", CollectiveBlockKind.COLLECTIONS, url),
            sourceId = "soundbooks",
            kind = CollectiveBlockKind.COLLECTIONS,
            name = context,
            provenanceUrl = url,
            cards = titles.mapIndexed { index, title ->
                CollectiveBlockCard("soundbooks", "https://sound-books.net/$context/$index", title, "Автор")
            },
            fetchedAt = 1_000L,
            staleAfter = 100_000L,
            version = revision,
            lastAttempt = CollectiveAttempt(1_000L, CollectiveAttemptStatus.SUCCESS),
            revision = revision
        )
    }

    private class SharedDocuments {
        val documents = sortedMapOf<String, String>()

        fun publish(id: String, block: CollectiveFeedBlock) {
            documents[id] = CollectiveFeedBlockCodec.encode(block)
        }

        fun connection(interruptAfter: String? = null): CollectiveBlockStore = object : CollectiveBlockStore {
            private var interrupted = false

            override suspend fun getBlocksPage(after: CollectiveBlockCursor?, limit: Int): CollectiveBlockPage {
                if (!interrupted && interruptAfter != null && after?.documentId == interruptAfter) {
                    interrupted = true
                    throw java.io.IOException("interrupted metadata transfer")
                }
                val remaining = documents.entries.filter { after == null || it.key > after.documentId }
                val page = remaining.take(limit)
                val blocks = page.map { checkNotNull(CollectiveFeedBlockCodec.decode(it.value)) }
                return CollectiveBlockPage(
                    blocks,
                    page.lastOrNull()?.let { CollectiveBlockCursor(blocks.last().revision, it.key) },
                    endReached = remaining.size <= limit
                )
            }
        }
    }

    @Test
    fun `independent Room clients converge after interrupted retry update and card removal`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val databases = List(2) {
            Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
                .allowMainThreadQueries().build()
        }
        try {
            val first = RoomCollectiveFeedBlockStore(databases[0].audiobookDao())
            val second = RoomCollectiveFeedBlockStore(databases[1].audiobookDao())
            val firstCursor = InMemoryCollectiveBlockSyncCursorStore()
            val secondCursor = InMemoryCollectiveBlockSyncCursorStore()
            val shared = SharedDocuments()
            val original = block("first", listOf("Залишається", "Вилучається"))
            val sibling = block("second", listOf("Інша добірка"))
            shared.publish("a", original)
            shared.publish("b", sibling)
            val firstConnection = shared.connection()
            val secondConnection = shared.connection(interruptAfter = "a")

            assertEquals(2, CollectiveBlockSync(firstConnection, first, firstCursor).syncOnce(pageSize = 1))
            assertNull(second.active(original.blockKey))
            assertEquals(1, CollectiveBlockSync(secondConnection, second, secondCursor).syncOnce(pageSize = 1))
            assertEquals(original, second.active(original.blockKey))
            assertNull(second.active(sibling.blockKey))
            assertEquals(CollectiveBlockCursor(1L, "a"), secondCursor.load())

            // A new synchronizer resumes this client's consumed page, without replaying it.
            assertEquals(1, CollectiveBlockSync(secondConnection, second, secondCursor).syncOnce(pageSize = 1))
            assertNull(secondCursor.load())
            assertEquals(sibling, second.active(sibling.blockKey))
            assertEquals(0, CollectiveBlockSync(secondConnection, second, secondCursor).syncOnce(pageSize = 1))

            // Removal means omission from a newer non-empty snapshot, not a tombstone.
            val updated = original.copy(
                cards = listOf(original.cards.first().copy(title = "Оновлена назва")),
                revision = 2L,
                version = 2L
            )
            shared.publish("a", updated)
            assertEquals(1, CollectiveBlockSync(secondConnection, second, secondCursor).syncOnce(pageSize = 1))
            assertEquals(original, first.active(original.blockKey))
            assertEquals(listOf("Оновлена назва"), second.active(original.blockKey)!!.cards.map { it.title })
            assertEquals(sibling, second.active(sibling.blockKey))

            assertEquals(1, CollectiveBlockSync(firstConnection, first, firstCursor).syncOnce(pageSize = 1))
            for (key in listOf(original.blockKey, sibling.blockKey)) {
                assertEquals(first.active(key), second.active(key))
            }
            assertEquals(updated, first.active(original.blockKey))
            assertEquals(0, CollectiveBlockSync(firstConnection, first, firstCursor).syncOnce(pageSize = 1))
        } finally {
            databases.forEach { it.close() }
        }
    }
    @Test
    fun `persisted clients retain missing documents and resume removal updates after reopening`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val names = List(2) { "collective-restart-${java.util.UUID.randomUUID()}.db" }
        val clients = names.map { name ->
            object : android.content.ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(key: String, mode: Int): android.content.SharedPreferences =
                    context.getSharedPreferences("$name-$key", mode)
            }
        }
        fun open(index: Int) = Room.databaseBuilder(context, AudiobookDatabase::class.java, names[index])
            .allowMainThreadQueries().build()
        var databases = names.indices.map(::open)
        try {
            val shared = SharedDocuments()
            val original = block("restart", listOf("Залишається", "Вилучається"))
            val sibling = block("sibling", listOf("Інша добірка"))
            shared.publish("a", original)
            shared.publish("b", sibling)
            for (index in names.indices) {
                val cursor = SharedPreferencesCollectiveBlockSyncCursorStore(clients[index])
                assertNull(cursor.load())
                assertEquals(1, CollectiveBlockSync(shared.connection(),
                    RoomCollectiveFeedBlockStore(databases[index].audiobookDao()), cursor, maxPages = 1).syncOnce(1))
                assertEquals(CollectiveBlockCursor(1L, "a"), cursor.load())
            }
            databases.forEach { it.close() }
            databases = names.indices.map(::open)
            for (index in names.indices) {
                val local = RoomCollectiveFeedBlockStore(databases[index].audiobookDao())
                val cursor = SharedPreferencesCollectiveBlockSyncCursorStore(clients[index])
                assertEquals(original, local.active(original.blockKey))
                assertEquals(CollectiveBlockCursor(1L, "a"), cursor.load())
                assertEquals(1, CollectiveBlockSync(shared.connection(), local, cursor).syncOnce(1))
                assertNull(cursor.load())
            }
            // Even a confirmed end cannot turn an absent document into a deletion.
            shared.documents.remove("a")
            for (index in names.indices) {
                val local = RoomCollectiveFeedBlockStore(databases[index].audiobookDao())
                CollectiveBlockSync(shared.connection(), local,
                    SharedPreferencesCollectiveBlockSyncCursorStore(clients[index])).syncOnce(1)
                assertEquals(original, local.active(original.blockKey))
                assertEquals(sibling, local.active(sibling.blockKey))
            }
            val removed = original.copy(cards = original.cards.take(1), revision = 2L, version = 2L)
            shared.publish("a", removed)
            for (index in names.indices) {
                val local = RoomCollectiveFeedBlockStore(databases[index].audiobookDao())
                val cursor = SharedPreferencesCollectiveBlockSyncCursorStore(clients[index])
                assertEquals(1, CollectiveBlockSync(shared.connection(), local, cursor).syncOnce(1))
                assertEquals(removed, local.active(original.blockKey))
                // A late old publication cannot resurrect the removed card.
                shared.publish("a", original)
                assertEquals(0, CollectiveBlockSync(shared.connection(), local, cursor).syncOnce(1))
                assertEquals(removed, local.active(original.blockKey))
                shared.publish("a", removed)
            }
        } finally {
            databases.forEach { it.close() }
            names.forEach { context.deleteDatabase(it) }
            clients.forEach {
                it.getSharedPreferences(SharedPreferencesCollectiveBlockSyncCursorStore.PREFS_NAME,
                    Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

}
