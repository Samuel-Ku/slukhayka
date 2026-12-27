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
}
