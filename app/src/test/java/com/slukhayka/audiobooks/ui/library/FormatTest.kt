package com.slukhayka.audiobooks.ui.library

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Spec-27 (#184) — the formatting helpers: the Ukrainian plural rules
 * (BUG-006), the locale-aware byte-size formatter and the exact-scope copy of
 * the clear-cache confirm dialog (BUG-001).
 *
 * #1870 — the formatter and the destructive sentences are resources now, so
 * every case names its locale explicitly instead of pinning the Ukrainian
 * literals in whatever locale the test host happens to run under.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class FormatTest {

    private fun resources(language: String): Resources {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        }
        return context.createConfigurationContext(configuration).resources
    }

    // --- ukPlural (BUG-006) -------------------------------------------------

    @Test
    fun `ukrainian plurals - one few many with the 11-14 exception`() {
        assertEquals("книга", ukPlural(1, "книга", "книги", "книг"))
        assertEquals("книги", ukPlural(2, "книга", "книги", "книг"))
        assertEquals("книги", ukPlural(4, "книга", "книги", "книг"))
        assertEquals("книг", ukPlural(5, "книга", "книги", "книг"))
        assertEquals("книг", ukPlural(10, "книга", "книги", "книг"))
        // 11–14 are many even though they end in 1–4.
        assertEquals("книг", ukPlural(11, "книга", "книги", "книг"))
        assertEquals("книг", ukPlural(14, "книга", "книги", "книг"))
        // 21+ return to the one/few forms.
        assertEquals("книга", ukPlural(21, "книга", "книги", "книг"))
        assertEquals("книги", ukPlural(22, "книга", "книги", "книг"))
        assertEquals("книг", ukPlural(25, "книга", "книги", "книг"))
        // 101 behaves like 1, 111–114 like 11–14.
        assertEquals("книга", ukPlural(101, "книга", "книги", "книг"))
        assertEquals("книг", ukPlural(111, "книга", "книги", "книг"))
        assertEquals("книг", ukPlural(114, "книга", "книги", "книг"))
        assertEquals("книг", ukPlural(0, "книга", "книги", "книг"))
    }

    // --- formatBytes (BUG-001 exact scope, #1870 locale) --------------------

    @Test
    fun `bytes format - ukrainian units and decimal comma`() {
        val uk = resources("uk")
        assertEquals("0 МБ", formatBytes(0, uk))
        assertEquals("0 МБ", formatBytes(-5, uk))
        assertEquals("1 МБ", formatBytes(1024 * 1024, uk))
        assertEquals("350 МБ", formatBytes(350L * 1024 * 1024, uk))
        assertEquals("1023 МБ", formatBytes(1023L * 1024 * 1024, uk))
        assertEquals("1,0 ГБ", formatBytes(1024L * 1024 * 1024, uk))
        assertEquals("2,3 ГБ", formatBytes(2_469_396_397L, uk)) // ≈ 2.3 GiB
        assertEquals("16,5 ГБ", formatBytes(16L * 1024 * 1024 * 1024 + 512L * 1024 * 1024, uk))
    }

    @Test
    fun `bytes format - english gigabytes use a period`() {
        val en = resources("en")
        assertEquals("0 MB", formatBytes(0, en))
        assertEquals("0 MB", formatBytes(-5, en))
        assertEquals("1 MB", formatBytes(1024 * 1024, en))
        assertEquals("350 MB", formatBytes(350L * 1024 * 1024, en))
        assertEquals("1023 MB", formatBytes(1023L * 1024 * 1024, en))
        assertEquals("1.0 GB", formatBytes(1024L * 1024 * 1024, en))
        assertEquals("2.3 GB", formatBytes(2_469_396_397L, en))
        assertEquals("16.5 GB", formatBytes(16L * 1024 * 1024 * 1024 + 512L * 1024 * 1024, en))
    }

    @Test
    fun `bytes format - polish gigabytes use a decimal comma`() {
        val pl = resources("pl")
        assertEquals("0 MB", formatBytes(0, pl))
        assertEquals("0 MB", formatBytes(-5, pl))
        assertEquals("1 MB", formatBytes(1024 * 1024, pl))
        assertEquals("350 MB", formatBytes(350L * 1024 * 1024, pl))
        assertEquals("1023 MB", formatBytes(1023L * 1024 * 1024, pl))
        assertEquals("1,0 GB", formatBytes(1024L * 1024 * 1024, pl))
        assertEquals("2,3 GB", formatBytes(2_469_396_397L, pl))
        assertEquals("16,5 GB", formatBytes(16L * 1024 * 1024 * 1024 + 512L * 1024 * 1024, pl))
    }

    @Test
    fun `bytes format - only the ukrainian resources carry cyrillic units`() {
        val cyrillic = Regex("[А-Яа-яІіЇїЄєҐґ]")
        val en = resources("en")
        val pl = resources("pl")
        listOf(0L, 350L * 1024 * 1024, 2_469_396_397L).forEach { bytes ->
            assertEquals(false, cyrillic.containsMatchIn(formatBytes(bytes, en)))
            assertEquals(false, cyrillic.containsMatchIn(formatBytes(bytes, pl)))
        }
    }

    // --- clearCacheConfirmText (BUG-001) ------------------------------------

    @Test
    fun `confirm copy quotes the exact book count and size`() {
        val text = clearCacheConfirmText(12, 2_469_396_397L, resources("uk"))
        assertEquals(
            "Видалити 12 завантажених книг, 2,3 ГБ? " +
                "Книги залишаться в медіатеці — доведеться завантажити знову. " +
                "Локальні копії лишаються.",
            text
        )
    }

    @Test
    fun `confirm copy takes the proper plural for one and few`() {
        // #1163 — the copy names what SURVIVES the clear: the download goes, the
        // private copy of a local import does not.
        val uk = resources("uk")
        val tail = " Книги залишаться в медіатеці — доведеться завантажити знову. Локальні копії лишаються."
        assertEquals("Видалити 1 завантажену книгу, 350 МБ?$tail", clearCacheConfirmText(1, 350L * 1024 * 1024, uk))
        assertEquals("Видалити 3 завантажені книги, 350 МБ?$tail", clearCacheConfirmText(3, 350L * 1024 * 1024, uk))
        assertEquals("Видалити 21 завантажену книгу, 350 МБ?$tail", clearCacheConfirmText(21, 350L * 1024 * 1024, uk))
        assertEquals("Видалити 11 завантажених книг, 350 МБ?$tail", clearCacheConfirmText(11, 350L * 1024 * 1024, uk))
    }

    @Test
    fun `clear-cache confirmation is a complete english sentence`() {
        val en = resources("en")
        assertEquals(
            "Delete 1 downloaded book, 1.1 GB? Books stay in the library — " +
                "you will have to download them again. Local copies stay.",
            clearCacheConfirmText(1, 1_200_000_000L, en)
        )
        assertEquals(
            "Delete 3 downloaded books, 1.1 GB? Books stay in the library — " +
                "you will have to download them again. Local copies stay.",
            clearCacheConfirmText(3, 1_200_000_000L, en)
        )
    }

    @Test
    fun `clear-cache confirmation is a complete polish sentence`() {
        val pl = resources("pl")
        assertEquals(
            "Usunąć 1 pobraną książkę, 1,1 GB? Książki pozostaną w bibliotece — " +
                "trzeba będzie pobrać je ponownie. Lokalne kopie pozostaną.",
            clearCacheConfirmText(1, 1_200_000_000L, pl)
        )
        assertEquals(
            "Usunąć 5 pobranych książek, 1,1 GB? Książki pozostaną w bibliotece — " +
                "trzeba będzie pobrać je ponownie. Lokalne kopie pozostaną.",
            clearCacheConfirmText(5, 1_200_000_000L, pl)
        )
    }

    // --- #899 download manager copy -----------------------------------------

    @Test
    fun `memory summary quotes occupied, free and the offline count`() {
        assertEquals(
            "1,0 ГБ зайнято · 8,0 ГБ вільно · 5 аудіокниг офлайн",
            downloadMemorySummaryText(
                occupiedBytes = 1024L * 1024 * 1024,
                freeBytes = 8L * 1024 * 1024 * 1024,
                offlineBookCount = 5,
                resources = resources("uk")
            )
        )
        assertEquals(
            "1.0 GB used · 8.0 GB free · 5 audiobooks offline",
            downloadMemorySummaryText(
                occupiedBytes = 1024L * 1024 * 1024,
                freeBytes = 8L * 1024 * 1024 * 1024,
                offlineBookCount = 5,
                resources = resources("en")
            )
        )
        assertEquals(
            "1,0 GB zajęte · 8,0 GB wolne · 5 audiobooków offline",
            downloadMemorySummaryText(
                occupiedBytes = 1024L * 1024 * 1024,
                freeBytes = 8L * 1024 * 1024 * 1024,
                offlineBookCount = 5,
                resources = resources("pl")
            )
        )
    }

    @Test
    fun `memory summary takes the proper plural and an honest zero`() {
        val uk = resources("uk")
        assertEquals(
            "0 МБ зайнято · 0 МБ вільно · 1 аудіокнига офлайн",
            downloadMemorySummaryText(0L, 0L, 1, uk)
        )
        assertEquals(
            "0 МБ зайнято · 0 МБ вільно · 3 аудіокниги офлайн",
            downloadMemorySummaryText(0L, 0L, 3, uk)
        )
        assertEquals(
            "0 MB used · 0 MB free · 1 audiobook offline",
            downloadMemorySummaryText(0L, 0L, 1, resources("en"))
        )
        assertEquals(
            "0 MB zajęte · 0 MB wolne · 3 audiobooki offline",
            downloadMemorySummaryText(0L, 0L, 3, resources("pl"))
        )
    }

    @Test
    fun `queue detail quotes size and chapter progress`() {
        val uk = resources("uk")
        assertEquals(
            "350 МБ · 4 з 10 розділів",
            downloadQueueDetailText(4, 10, 350L * 1024 * 1024, uk)
        )
        // After «з» the noun is genitive: 1 → «розділу».
        assertEquals("350 МБ · 0 з 1 розділу", downloadQueueDetailText(0, 1, 350L * 1024 * 1024, uk))
    }

    @Test
    fun `queue detail follows english and polish quantity forms`() {
        assertEquals(
            "350 MB · 4 of 10 chapters",
            downloadQueueDetailText(4, 10, 350L * 1024 * 1024, resources("en"))
        )
        assertEquals(
            "350 MB · 0 of 1 chapter",
            downloadQueueDetailText(0, 1, 350L * 1024 * 1024, resources("en"))
        )
        assertEquals(
            "350 MB · 4 z 10 rozdziałów",
            downloadQueueDetailText(4, 10, 350L * 1024 * 1024, resources("pl"))
        )
        assertEquals(
            "350 MB · 0 z 1 rozdziału",
            downloadQueueDetailText(0, 1, 350L * 1024 * 1024, resources("pl"))
        )
    }

    @Test
    fun `queue detail shows only the size when the source exposes no tracks`() {
        assertEquals("0 МБ", downloadQueueDetailText(0, 0, 0L, resources("uk")))
        assertEquals("0 MB", downloadQueueDetailText(0, 0, 0L, resources("en")))
        assertEquals("0 MB", downloadQueueDetailText(0, 0, 0L, resources("pl")))
    }

    @Test
    fun `remove-completed copy quotes the plural of the removed count`() {
        val uk = resources("uk")
        assertEquals(
            "Прибрати 1 завершене завантаження? Завантажені файли буде видалено з пристрою.",
            removeCompletedConfirmText(1, uk)
        )
        assertEquals(
            "Прибрати 3 завершені завантаження? Завантажені файли буде видалено з пристрою.",
            removeCompletedConfirmText(3, uk)
        )
        assertEquals(
            "Прибрати 5 завершених завантажень? Завантажені файли буде видалено з пристрою.",
            removeCompletedConfirmText(5, uk)
        )
    }

    @Test
    fun `remove-completed copy is complete in english and polish`() {
        assertEquals(
            "Remove 1 completed download? Downloaded files will be deleted from the device.",
            removeCompletedConfirmText(1, resources("en"))
        )
        assertEquals(
            "Remove 3 completed downloads? Downloaded files will be deleted from the device.",
            removeCompletedConfirmText(3, resources("en"))
        )
        assertEquals(
            "Usunąć 1 ukończone pobranie? Pobrane pliki zostaną usunięte z urządzenia.",
            removeCompletedConfirmText(1, resources("pl"))
        )
        assertEquals(
            "Usunąć 5 ukończonych pobrań? Pobrane pliki zostaną usunięte z urządzenia.",
            removeCompletedConfirmText(5, resources("pl"))
        )
    }
}
