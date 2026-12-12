package com.slukhayka.audiobooks.data.ingest

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerifiedSubmissionProvenanceStoreTest {
    private val tempFiles = mutableListOf<File>()

    private fun tempFile(): File {
        val f = File.createTempFile("verified-submissions", ".properties")
        f.delete()
        tempFiles += f
        return f
    }

    @After
    fun tearDown() {
        tempFiles.forEach { it.delete() }
    }

    @Test
    fun `a verdict written through one store instance is read back by a fresh instance`() {
        val file = tempFile()
        val sourceId = "src-${System.nanoTime()}"
        FileVerifiedSubmissionProvenanceStore(file).record(sourceId, 1_234L)

        val restarted = FileVerifiedSubmissionProvenanceStore(file)
        assertEquals(1_234L, restarted.verifiedAt(sourceId))
    }

    @Test
    fun `an absent verdict stays absent across a fresh instance`() {
        val file = tempFile()
        val restarted = FileVerifiedSubmissionProvenanceStore(file)
        assertNull(restarted.verifiedAt("never-played-${System.nanoTime()}"))
    }

    @Test
    fun `an existing verdict is never overwritten`() {
        val file = tempFile()
        val sourceId = "src-${System.nanoTime()}"
        val store = FileVerifiedSubmissionProvenanceStore(file)
        store.record(sourceId, 100L)
        store.record(sourceId, 200L)
        assertEquals(100L, FileVerifiedSubmissionProvenanceStore(file).verifiedAt(sourceId))
    }

    @Test
    fun `in-memory store keeps the same contract`() {
        val sourceId = "mem-${System.nanoTime()}"
        InMemoryVerifiedSubmissionProvenanceStore.record(sourceId, 55L)
        assertEquals(55L, InMemoryVerifiedSubmissionProvenanceStore.verifiedAt(sourceId))
    }
}