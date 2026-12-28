package com.slukhayka.audiobooks.data.identity

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the startup migration with synthetic profiles and a local document store. */
class DeviceBindingStartupTest {
    @Test
    fun `a generated nickname keeps the same binding credentials`() {
        val previous = StoredCredentials(uid = "listener", email = "fixture@example.com",
            password = "fixture", nickname = null)
        assertTrue(sameBindingCredentials(previous, previous.copy(nickname = "Слухач")))
        assertFalse(sameBindingCredentials(previous, previous.copy(password = "changed")))
        assertFalse(sameBindingCredentials(previous, previous.copy(uid = "other")))
        assertFalse(sameBindingCredentials(previous, null))
    }

    private val device = "synthetic-startup-device"
    private val code = RecoveryCodec.encode("synthetic@slukhayka.local", "synthetic-only-password")

    private class Documents : DeviceBindingDocuments {
        val stored = mutableMapOf<String, Map<String, Any?>>()
        var creates = 0
        var ordinaryWrites = 0
        var reads = 0
        var beforeCreate: () -> Unit = {}
        override suspend fun read(documentId: String): Map<String, Any?>? {
            reads++
            return stored[documentId]
        }
        override suspend fun write(documentId: String, values: Map<String, Any?>) {
            ordinaryWrites++
            error("automatic startup must not overwrite through ordinary write")
        }
        override suspend fun createIfAbsent(
            documentId: String, values: Map<String, Any?>, stillCurrent: () -> Boolean
        ): Boolean {
            creates++
            beforeCreate()
            if (!stillCurrent()) return false
            if (documentId in stored) return true
            stored[documentId] = values.toMap()
            return true
        }
    }

    @Test
    fun `missing binding is created once and both same and other owner remain untouched`() = runBlocking {
        val documents = Documents()
        val id = DeviceBindingDocumentId.of(device)!!
        val binding = FirestoreDeviceBindings(documents) { device }
        binding.ensureBoundIfAbsent("synthetic-A", code) { true }
        val original = documents.stored.getValue(id).toMap()
        assertEquals("synthetic-A", original["uid"])
        binding.ensureBoundIfAbsent("synthetic-A", code) { true }
        assertTrue("same owner must preserve original bytes", original == documents.stored[id])
        binding.ensureBoundIfAbsent("synthetic-B", code) { true }
        assertTrue("different owner must preserve original bytes", original == documents.stored[id])
        assertEquals(0, documents.ordinaryWrites)
        assertEquals(0, documents.reads)
    }

    @Test
    fun `mismatched session and late session switch cannot create a binding`() = runBlocking {
        val documents = Documents()
        val binding = FirestoreDeviceBindings(documents) { device }
        binding.ensureBoundIfAbsent("synthetic-A", code) { false }
        assertTrue(documents.stored.isEmpty())
        var current = true
        documents.beforeCreate = { current = false }
        binding.ensureBoundIfAbsent("synthetic-A", code) { current }
        assertTrue("commit guard must be passed into the conditional transport", documents.stored.isEmpty())
        assertEquals(0, documents.ordinaryWrites)
    }

    @Test
    fun `missing device id does not read or attempt a write`() = runBlocking {
        val documents = Documents()
        FirestoreDeviceBindings(documents) { null }
            .ensureBoundIfAbsent("synthetic-A", code) { true }
        assertEquals(0, documents.creates)
        assertEquals(0, documents.reads)
        assertEquals(0, documents.ordinaryWrites)
    }

    @Test
    fun `failed startup attempt remains retryable on next startup`() = runBlocking {
        val documents = Documents()
        documents.beforeCreate = { throw IllegalStateException("synthetic network unavailable") }
        FirestoreDeviceBindings(documents) { device }
            .ensureBoundIfAbsent("synthetic-A", code) { true }
        assertTrue(documents.stored.isEmpty())
        documents.beforeCreate = {}
        FirestoreDeviceBindings(documents) { device }
            .ensureBoundIfAbsent("synthetic-A", code) { true }
        assertEquals(2, documents.creates)
        assertEquals(1, documents.stored.size)
        assertEquals("synthetic-A", documents.stored.values.single()["uid"])
        assertEquals(0, documents.ordinaryWrites)
    }

    @Test
    fun `cancellation propagates and leaves next startup free to retry`() = runBlocking {
        val documents = Documents()
        documents.beforeCreate = { throw CancellationException("synthetic cancellation") }
        var propagated = false
        try {
            FirestoreDeviceBindings(documents) { device }
                .ensureBoundIfAbsent("synthetic-A", code) { true }
        } catch (_: CancellationException) {
            propagated = true
        }
        assertTrue("cancellation must not be reported as ordinary best effort completion", propagated)
        assertTrue(documents.stored.isEmpty())
        documents.beforeCreate = {}
        FirestoreDeviceBindings(documents) { device }
            .ensureBoundIfAbsent("synthetic-A", code) { true }
        assertEquals(1, documents.stored.size)
        assertEquals(0, documents.ordinaryWrites)
    }

    private suspend fun withInstallationMarker(body: suspend (java.io.File) -> Unit) {
        val directory = java.nio.file.Files.createTempDirectory("binding-upgrade-fixture").toFile()
        try {
            body(java.io.File(directory, "upgrade-v1"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `installation completion suppresses repeated binding transport attempts`() = runBlocking {
        withInstallationMarker { marker ->
            val documents = Documents()
            val binding = FirestoreDeviceBindings(documents) { device }
            repeat(2) {
                migrateStartupBindingOnce(marker, true, { true }) {
                    binding.ensureBoundIfAbsent("synthetic-A", code) { true }
                }
            }
            assertTrue(marker.isFile)
            assertEquals(1, documents.creates)
            assertEquals(0, documents.reads)
        }
    }

    @Test
    fun `missing eligibility or current session leaves no completion and no attempt`() = runBlocking {
        withInstallationMarker { marker ->
            var attempts = 0
            migrateStartupBindingOnce(marker, false, { true }) { attempts++; true }
            migrateStartupBindingOnce(marker, true, { false }) { attempts++; true }
            assertEquals(0, attempts)
            assertTrue(!marker.exists())
        }
    }

    @Test
    fun `unresolved attempt retries next startup and existing binding completes once`() = runBlocking {
        withInstallationMarker { marker ->
            val documents = Documents()
            val id = DeviceBindingDocumentId.of(device)!!
            val original = mapOf<String, Any?>("uid" to "synthetic-B", "cred" to "synthetic-existing")
            documents.stored[id] = original
            documents.beforeCreate = { throw IllegalStateException("synthetic network unavailable") }
            val binding = FirestoreDeviceBindings(documents) { device }
            migrateStartupBindingOnce(marker, true, { true }) {
                binding.ensureBoundIfAbsent("synthetic-A", code) { true }
            }
            assertTrue(!marker.exists())
            assertTrue(original == documents.stored[id])
            documents.beforeCreate = {}
            repeat(2) {
                migrateStartupBindingOnce(marker, true, { true }) {
                    binding.ensureBoundIfAbsent("synthetic-A", code) { true }
                }
            }
            assertTrue(marker.isFile)
            assertEquals("failed attempt plus one resolving attempt only", 2, documents.creates)
            assertTrue(original == documents.stored[id])
        }
    }

    @Test
    fun `cancelled migration never marks completion and next startup can retry`() = runBlocking {
        withInstallationMarker { marker ->
            var propagated = false
            try {
                migrateStartupBindingOnce(marker, true, { true }) {
                    throw CancellationException("synthetic cancellation")
                }
            } catch (_: CancellationException) {
                propagated = true
            }
            assertTrue(propagated)
            assertTrue(!marker.exists())
            migrateStartupBindingOnce(marker, true, { true }) { true }
            assertTrue(marker.isFile)
        }
    }

    @Test
    fun `session changed during resolved attempt does not mark installation complete`() = runBlocking {
        withInstallationMarker { marker ->
            var current = true
            migrateStartupBindingOnce(marker, true, { current }) { current = false; true }
            assertTrue(!marker.exists())
        }
    }
}
