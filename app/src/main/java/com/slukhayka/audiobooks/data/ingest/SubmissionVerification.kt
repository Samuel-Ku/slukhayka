package com.slukhayka.audiobooks.data.ingest

import java.util.concurrent.ConcurrentHashMap

class SubmissionVerification(
    private val provenance: VerifiedSubmissionProvenanceStore = InMemoryVerifiedSubmissionProvenanceStore,
    private val onVerified: ((sourceId: String, sourceUrl: String?, verifiedAt: Long) -> Unit)? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val verifiedAtBySource = ConcurrentHashMap<String, Long>()

    fun isVerified(sourceId: String): Boolean = verifiedAt(sourceId) != null

    fun verifiedAt(sourceId: String): Long? = verifiedAtBySource[sourceId] ?: provenance.verifiedAt(sourceId)

    fun record(sourceId: String, actualPlaybackStarted: Boolean, sourceUrl: String? = null) {
        if (!actualPlaybackStarted) return
        val at = verifiedAt(sourceId) ?: clock()
        val first = verifiedAtBySource.putIfAbsent(sourceId, at) == null
        if (first) provenance.record(sourceId, at)
        if (first) onVerified?.invoke(sourceId, sourceUrl, at)
    }
}