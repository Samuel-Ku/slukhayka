package com.slukhayka.audiobooks.data.imports

import java.util.IdentityHashMap

/** The same physical grouping is used by the preview and folder rescans. */
internal object LocalImportGrouping {
    const val ROOT_BOOK = "root-folder"

    fun key(fileName: String, parentFolder: String?, grouping: LocalFolderGrouping): String =
        if (!parentFolder.isNullOrBlank()) "folder:$parentFolder"
        else if (grouping == LocalFolderGrouping.ONE_BOOK) ROOT_BOOK else "root:$fileName"

    fun fileKey(fileName: String, parentFolder: String?): String =
        "${parentFolder.orEmpty()}/$fileName"

    fun group(entries: List<LocalAudioEntry>, grouping: LocalFolderGrouping): Map<String, List<LocalAudioEntry>> {
        val keys = SortKeys()
        return entries.sortedWith { a, b -> compareKeys(keys[a], keys[b]) }
            .groupBy { key(it.fileName, it.parentFolder, grouping) }
    }

    // TimSort reuses nearby entries. Bound both the entry count and the total path
    // length so a large scan or many digit runs cannot retain every split path.
    private class SortKeys {
        private val keys = IdentityHashMap<LocalAudioEntry, NaturalKey>()
        private var chars = 0

        operator fun get(entry: LocalAudioEntry): NaturalKey {
            keys[entry]?.let { return it }
            val path = fileKey(entry.fileName, entry.parentFolder)
            val key = NaturalKey(path)
            if (path.length > MAX_CHARS) return key
            if (keys.size >= MAX_KEYS || chars + path.length > MAX_CHARS) {
                keys.clear()
                chars = 0
            }
            keys[entry] = key
            chars += path.length
            return key
        }
    }

    private const val MAX_KEYS = 512
    private const val MAX_CHARS = 32 * 1024

    private class NaturalKey(val path: String) {
        val chunks = CHUNKS.findAll(path.lowercase()).map { it.value }.toList()
    }

    fun compareNatural(a: String, b: String): Int = compareKeys(NaturalKey(a), NaturalKey(b))

    private fun compareKeys(a: NaturalKey, b: NaturalKey): Int {
        val chunksA = a.chunks
        val chunksB = b.chunks
        for (i in 0 until minOf(chunksA.size, chunksB.size)) {
            val ca = chunksA[i]
            val cb = chunksB[i]
            val cmp = if (ca.first().isDigit() && cb.first().isDigit()) {
                val na = ca.trimStart('0').ifEmpty { "0" }
                val nb = cb.trimStart('0').ifEmpty { "0" }
                na.length.compareTo(nb.length).takeIf { it != 0 } ?: na.compareTo(nb)
            } else ca.compareTo(cb)
            if (cmp != 0) return cmp
        }
        return (chunksA.size - chunksB.size).takeIf { it != 0 } ?: a.path.compareTo(b.path)
    }
    private val CHUNKS = Regex("\\d+|\\D+")
}
