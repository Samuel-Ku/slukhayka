package com.slukhayka.audiobooks.data.ingest

import java.io.File
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * #831 AC-2 — the persisted half of a listener's playback verdict.
 *
 * `SubmissionVerification` used to keep its verdict only in a per-process map,
 * so restarting the app erased every «Від слухачів» mark. This store is the
 * write-back/read-back seam: the player-verdict path records the moment once,
 * and a fresh verification instance reads it back after a restart. A source
 * with no entry has no verdict — absence stays honest (ADR-0035).
 */
interface VerifiedSubmissionProvenanceStore {
    /** The moment a real `playing` event fired for [sourceId], or null. */
    fun verifiedAt(sourceId: String): Long?

    /** Records a verdict; an existing verdict is never overwritten. */
    fun record(sourceId: String, verifiedAtMs: Long)
}

/** Process-local carrier for JVM tests and store-less composition. */
object InMemoryVerifiedSubmissionProvenanceStore : VerifiedSubmissionProvenanceStore {
    private val bySource = ConcurrentHashMap<String, Long>()

    override fun verifiedAt(sourceId: String): Long? = bySource[sourceId]

    override fun record(sourceId: String, verifiedAtMs: Long) {
        bySource.putIfAbsent(sourceId, verifiedAtMs)
    }
}

/**
 * The production carrier: one app-private file, written at the verdict seam
 * and loaded by the next process. No schema change and no dependency added.
 */
class FileVerifiedSubmissionProvenanceStore(private val file: File) : VerifiedSubmissionProvenanceStore {
    private val lock = Any()
    private val bySource = ConcurrentHashMap<String, Long>()

    init {
        if (file.exists()) {
            runCatching {
                Properties().apply { file.inputStream().use { load(it) } }.forEach { (key, value) ->
                    (value as? String)?.toLongOrNull()?.let { bySource[key.toString()] = it }
                }
            }
        }
    }

    override fun verifiedAt(sourceId: String): Long? = bySource[sourceId]

    override fun record(sourceId: String, verifiedAtMs: Long) {
        synchronized(lock) {
            if (bySource.putIfAbsent(sourceId, verifiedAtMs) == null) flushLocked()
        }
    }

    private fun flushLocked() {
        file.parentFile?.mkdirs()
        val properties = Properties()
        bySource.forEach { (sourceId, at) -> properties.setProperty(sourceId, at.toString()) }
        file.outputStream().use { properties.store(it, "# #831 verified playback verdicts") }
    }
}
