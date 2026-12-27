package com.slukhayka.audiobooks.data.listening

import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirestoreListeningTimestampTest {
    @Test
    fun `server timestamp becomes milliseconds for both listening codecs`() {
        val stamp = Timestamp(12L, 345_000_000)
        val progress = mapOf<String, Any>(
            "editionId" to "edition", "chapterIndex" to 1, "positionSeconds" to 40L,
            "isCompleted" to false, "updatedAt" to stamp
        )
        val relationship = mapOf<String, Any>(
            "mergeKey" to "title|author", "state" to "entry", "title" to "Title",
            "author" to "Author", "uid" to "listener", "updatedAt" to stamp
        )
        assertEquals(12_345L, ProgressSyncCodec.fromDocument(
            confirmedListeningDocument(progress, false))?.updatedAtServerMs)
        assertEquals(12_345L, WorkRelationshipsCodec.fromDocument(
            confirmedListeningDocument(relationship, false))?.updatedAtServerMs)
    }

    @Test
    fun `legacy numeric timestamps stay compatible`() {
        for (stamp in listOf<Number>(12_345L, 12_345)) {
            assertEquals(12_345L, confirmedListeningDocument(
                mapOf("updatedAt" to stamp), false)?.get("updatedAt"))
        }
    }

    @Test
    fun `pending local writes never supply ordering stamps`() {
        for (stamp in listOf(Timestamp(12L, 0), 12_000L)) {
            assertNull(confirmedListeningDocument(mapOf("updatedAt" to stamp), true))
        }
    }

    @Test
    fun `missing invalid and nonpositive stamps are rejected`() {
        assertNull(confirmedListeningDocument(null, false))
        assertNull(confirmedListeningDocument(emptyMap(), false))
        for (stamp in listOf("12345", 0L, -1L, Timestamp(0L, 0))) {
            assertNull(confirmedListeningDocument(mapOf("updatedAt" to stamp), false))
        }
    }
    @Test
    fun `acknowledgement compares the complete payload with Firestore numeric widening`() {
        val fields = mapOf<String, Any>("uid" to "listener", "chapterIndex" to 1, "preferredSpeed" to 1.25f)
        val document = mapOf<String, Any>("uid" to "listener", "chapterIndex" to 1L,
            "preferredSpeed" to 1.25, "updatedAt" to 1000L)
        assertEquals(1000L, confirmedListeningWriteStamp(document, fields))
        assertNull(confirmedListeningWriteStamp(document + ("chapterIndex" to 2L), fields))
        assertNull(confirmedListeningWriteStamp(document + ("unexpected" to true), fields))
        assertNull(confirmedListeningWriteStamp(document - "preferredSpeed", fields))
    }

}
