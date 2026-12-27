package com.slukhayka.audiobooks.data.imports

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class LocalImportGroupingTest {
    @Test
    fun preparedKeysPreserveGroupAndTrackOrderIncludingDuplicatePaths() {
        val names = listOf(
            "2.mp3", "02.mp3", "000.mp3", "0.mp3", "10.mp3", "9".repeat(40) + ".mp3",
            "Їжак2.mp3", "їжак02.mp3", "İ2.mp3", "٢.mp3", "２０.mp3", "a2b10", "a02b2"
        )
        val entries = listOf(null, "", " ", "Книга2", "Книга10", "A/Том1", "B/Том1").flatMap { folder ->
            (names + names.first()).mapIndexed { index, name ->
                LocalAudioEntry(name, folder, uri = "content://test/$folder/$index") { error("Opened audio") }
            }
        }.shuffled(Random(42))

        val sorted = entries.sortedWith { a, b ->
            LocalImportGrouping.compareNatural(
                LocalImportGrouping.fileKey(a.fileName, a.parentFolder),
                LocalImportGrouping.fileKey(b.fileName, b.parentFolder)
            )
        }
        for (mode in LocalFolderGrouping.entries) {
            val expected = sorted.groupBy { LocalImportGrouping.key(it.fileName, it.parentFolder, mode) }
            assertEquals(expected.toList(), LocalImportGrouping.group(entries, mode).toList())
        }
    }

    @Test
    fun largeScanKeepsNaturalOrderAcrossCacheClearsAndOversizedPaths() {
        val folder = "Том01/".repeat(30)
        val chapters = (1..1200).map { number ->
            LocalAudioEntry("Розділ $number.mp3", folder) { error("Opened audio") }
        }
        val longName = LocalAudioEntry("Я".repeat(33_000), folder) { error("Opened audio") }
        val input = (chapters + longName + chapters.first()).shuffled(Random(42))

        val actual = LocalImportGrouping.group(input, LocalFolderGrouping.ONE_BOOK)

        assertEquals(listOf(chapters.first()) + chapters + longName, actual.values.single())
    }
}
