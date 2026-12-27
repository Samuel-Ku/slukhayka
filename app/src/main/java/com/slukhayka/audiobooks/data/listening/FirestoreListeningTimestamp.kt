package com.slukhayka.audiobooks.data.listening

import com.google.firebase.Timestamp

/** Pending writes have no acknowledged server ordering stamp. */
internal fun confirmedListeningDocument(
    document: Map<String, Any>?,
    hasPendingWrites: Boolean
): Map<String, Any>? {
    if (hasPendingWrites || document == null) return null
    val stamp = when (val value = document[ProgressSyncCodec.FIELD_UPDATED_AT]) {
        is Timestamp -> value.toDate().time
        is Number -> value.toLong()
        else -> return null
    }
    if (stamp <= 0L) return null
    return document + (ProgressSyncCodec.FIELD_UPDATED_AT to stamp)
}

/** A later writer's stamp must not acknowledge a payload this device never applied. */
internal fun confirmedListeningWriteStamp(document: Map<String, Any>?, expectedFields: Map<String, Any>): Long? {
    if (document == null) return null
    val timestampKey = ProgressSyncCodec.FIELD_UPDATED_AT
    if (document.keys - timestampKey != expectedFields.keys) return null
    for ((key, expected) in expectedFields) {
        val actual = document[key]
        val matches = when {
            expected is Float && actual is Number -> expected == actual.toFloat()
            expected is Number && actual is Number -> expected.toDouble() == actual.toDouble()
            else -> expected == actual
        }
        if (!matches) return null
    }
    return (document[timestampKey] as? Number)?.toLong()?.takeIf { it > 0L }
}
