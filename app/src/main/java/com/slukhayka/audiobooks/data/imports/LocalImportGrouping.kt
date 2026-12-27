package com.slukhayka.audiobooks.data.imports

/** The same physical grouping is used by the preview and folder rescans. */
internal object LocalImportGrouping {
    const val ROOT_BOOK = "root-folder"

    fun key(fileName: String, parentFolder: String?, grouping: LocalFolderGrouping): String =
        if (!parentFolder.isNullOrBlank()) "folder:$parentFolder"
        else if (grouping == LocalFolderGrouping.ONE_BOOK) ROOT_BOOK else "root:$fileName"

    fun fileKey(fileName: String, parentFolder: String?): String =
        "${parentFolder.orEmpty()}/$fileName"

    fun group(entries: List<LocalAudioEntry>, grouping: LocalFolderGrouping): Map<String, List<LocalAudioEntry>> {
        val keyed = entries.mapTo(ArrayList(entries.size)) { entry ->
            NaturalKey(fileKey(entry.fileName, entry.parentFolder)) to entry
        }
        keyed.sortWith { a, b -> compareKeys(a.first, b.first) }
        return keyed.groupBy(
            keySelector = { (_, entry) -> key(entry.fileName, entry.parentFolder, grouping) },
            valueTransform = { it.second }
        )
    }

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
