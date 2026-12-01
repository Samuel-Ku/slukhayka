package com.slukhayka.audiobooks.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LibrarySavedHeaderInkSourceTest {

    private val sourceRoot: File =
        listOf(
            File(System.getProperty("user.dir"), "src/main/java/com/slukhayka/audiobooks"),
            File(System.getProperty("user.dir"), "app/src/main/java/com/slukhayka/audiobooks")
        ).first { it.isDirectory }

    private fun libraryScreen(): String =
        File(sourceRoot, "ui/screens/LibraryScreen.kt").readText()

    @Test
    fun `both saved headings use canonical AppSectionHeader`() {
        val library = libraryScreen()
        assertTrue(library.contains("AppSectionHeader("))
        assertTrue(library.contains("library_saved_people_header"))
        assertTrue(library.contains("library_saved_bookmarks_header"))
        assertTrue(!library.contains("LibrarySavedSectionHeader"))
    }
}
