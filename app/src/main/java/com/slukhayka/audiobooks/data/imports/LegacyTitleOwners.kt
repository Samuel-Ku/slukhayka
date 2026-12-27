package com.slukhayka.audiobooks.data.imports

import com.slukhayka.audiobooks.data.db.BookRow

/** One sequential rescan. Only build the index if no physical claim matched. */
internal class LegacyTitleOwners(books: List<BookRow>, memory: List<LocalFolderLineage>) {
    private val byTitle: Map<String, Set<String>> by lazy(LazyThreadSafetyMode.NONE) {
        val remembered = memory.mapTo(hashSetOf()) { it.bookId }
        val owners = mutableMapOf<String, MutableSet<String>>()
        for (book in books) {
            if (book.id in remembered) continue
            // Keep every distinct owner so a title collision still requires a choice.
            owners.getOrPut(book.title) { mutableSetOf() }.add(book.id)
        }
        owners
    }

    operator fun get(title: String): Set<String> = byTitle[title].orEmpty()
}
