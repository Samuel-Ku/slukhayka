package com.slukhayka.audiobooks.data.metadata

import java.io.InputStream

/** Negative transport check only. Passing does not establish audio identity or decodability. */
internal fun cleanProfilePayloadPresent(stream: InputStream): Boolean = try {
    val bytes = ByteArray(512)
    var size = 0
    while (size < bytes.size) {
        val next = stream.read(bytes, size, bytes.size - size)
        if (next < 0) break
        if (next == 0) break
        size += next
    }
    val prefix = String(bytes, 0, size, Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
    size > 0 && prefix.isNotEmpty() &&
        !prefix.startsWith("<!doctype html", ignoreCase = true) &&
        !prefix.startsWith("<html", ignoreCase = true) &&
        !prefix.startsWith("<?xml", ignoreCase = true) &&
        !prefix.startsWith("{") && !prefix.startsWith("[")
} catch (_: java.io.IOException) {
    false
}
