package com.slukhayka.audiobooks.ui.library

import com.slukhayka.audiobooks.data.downloads.OfflineDownloads
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.imports.LocalAccessRecoveryReport
import com.slukhayka.audiobooks.data.imports.LocalCopyMigration
import com.slukhayka.audiobooks.data.imports.LocalImportResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure JVM tests for the ADR-0008 outcome messages (no Robolectric). The
 * matrices below pin every branch of the download / import / rescan strings
 * table-style — the same strings the ViewModel's orchestration used before
 * the extraction, so behaviour is byte-identical (#153/#155).
 */
class OutcomeMessagesTest {

    @Test
    fun `partial import outcomes report additions rejections and unreadable files together`() {
        assertEquals(
            "Пересканування завершено: +1 глав — додано в кінець · структурну зміну відхилено — підтвердьте новий перелік розділів · 1 файлів не вдалося перевірити",
            OutcomeMessages.rescanOutcome(LibraryImport.RescanReport("content://tree", newChapters = 1, structuralChangeRejected = true, skippedFiles = 1))
        )
        assertEquals(
            "Пересканування завершено: перевірено частково · 1 файлів не вдалося перевірити",
            OutcomeMessages.rescanOutcome(LibraryImport.RescanReport("content://tree", skippedFiles = 1))
        )
        assertEquals(
            "Додано 2 файлів до наявних книг · 3 дублікатів пропущено · 1 файлів не вдалося додати",
            OutcomeMessages.importOutcome(LocalImportResult(booksImported = 0, filesImported = 2, duplicateFiles = 3, skippedFiles = 1))
        )
        assertEquals(
            "Імпорт завершено · 3 дублікатів пропущено · 2 файлів не вдалося додати",
            OutcomeMessages.importOutcome(LocalImportResult(booksImported = 0, filesImported = 0, duplicateFiles = 3, skippedFiles = 2))
        )
    }

    // --- one-time copy migration (#1185 T4) --------------------------------

    @Test
    fun `copy migration report names the freed space and the copies kept`() {
        assertEquals(
            "Звільнено 1 МБ: копії локальних книг переїхали на оригінальні теки · 2 копій лишено",
            OutcomeMessages.localCopyMigration(
                LocalCopyMigration.Report(freedBytes = 1_572_864L, keptTracks = 2),
                freedBytes = "1 МБ"
            )
        )
        assertEquals(
            "Звільнено 0 МБ: копії локальних книг переїхали на оригінальні теки",
            OutcomeMessages.localCopyMigration(LocalCopyMigration.Report(), freedBytes = "0 МБ")
        )
    }

    // --- local-access recovery (#1230) -------------------------------------

    @Test
    fun `local access recovery only claims success after exact bytes matched`() {
        assertEquals(
            "Доступ відновлено: 2 файлів цієї книги · 1 чужих файлів не додано",
            OutcomeMessages.localAccessRecovery(
                LocalAccessRecoveryReport(identityProven = true, relinkedTracks = 2, unprovenFiles = 1)
            )
        )
        assertEquals(
            "Ці файли не належать книзі за вмістом — нічого не змінено. Іншу начитку виберіть явно.",
            OutcomeMessages.localAccessRecovery(
                LocalAccessRecoveryReport(identityProven = false, unprovenFiles = 1)
            )
        )
    }

    @Test
    fun `local access recovery reports skipped files without claiming a full recovery`() {
        // AC-4 — a success that could not read some picks names the caveats,
        // and a clean success claims only the tracks it actually relinked.
        assertEquals(
            "Доступ відновлено: 3 файлів цієї книги · 1 чужих файлів не додано · 2 не вдалося прочитати",
            OutcomeMessages.localAccessRecovery(
                LocalAccessRecoveryReport(
                    identityProven = true,
                    relinkedTracks = 3,
                    unprovenFiles = 1,
                    skippedFiles = 2
                )
            )
        )
        assertEquals(
            "Доступ відновлено: 3 файлів цієї книги",
            OutcomeMessages.localAccessRecovery(
                LocalAccessRecoveryReport(identityProven = true, relinkedTracks = 3)
            )
        )
    }

    @Test
    fun `a failed recovery door asks for the file or folder again`() {
        assertEquals(
            "Не вдалося відновити доступ — виберіть файл або теку заново.",
            OutcomeMessages.localAccessRecoveryFailed()
        )
    }

    // --- download outcomes (table-driven matrix) ---------------------------

    /**
     * The four download branches — no audio / every chapter failed / partial /
     * complete — as one table, so a new outcome can never be added without
     * pinning its string.
     */
    @Test
    fun `download outcome matrix`() {
        val cases = listOf(
            // (downloadedChapters, totalChapters, expected)
            Triple(0, 0, "Не вдалося знайти аудіо для завантаження. Перевірте з'єднання."),
            Triple(0, 12, "Не вдалося завантажити книгу. Спробуйте пізніше."),
            Triple(7, 12, "Завантажено 7 з 12 глав"),
            Triple(1, 1, "Книгу завантажено для офлайн-прослуховування"),
            Triple(12, 12, "Книгу завантажено для офлайн-прослуховування")
        )
        cases.forEach { (downloaded, total, expected) ->
            assertEquals(
                "downloadOutcome(downloaded=$downloaded, total=$total)",
                expected,
                OutcomeMessages.downloadOutcome(
                    OfflineDownloads.OfflineDownloadResult(downloaded, total)
                )
            )
        }
    }

    @Test
    fun `download - failure string is stable`() {
        assertEquals("Не вдалося завантажити книгу", OutcomeMessages.downloadFailure())
    }

    // --- import outcomes (table-driven matrix) ------------------------------

    private data class ImportCase(
        val books: Int,
        val files: Int,
        val skipped: Int,
        val duplicates: Int,
        val expected: String
    )

    @Test
    fun `import outcome matrix`() {
        val cases = listOf(
            ImportCase(
                3, 25, 2, 4,
                "Імпортовано 3 книг (25 файлів) · 4 дублікатів пропущено · 2 файлів не вдалося додати"
            ),
            ImportCase(1, 5, 0, 0, "Імпортовано 1 книг (5 файлів)"),
            ImportCase(0, 0, 0, 6, "Всі файли вже в бібліотеці (6 дублікатів пропущено)"),
            ImportCase(0, 0, 0, 0, "Імпорт завершено")
        )
        cases.forEach { (books, files, skipped, duplicates, expected) ->
            val result = LocalImportResult(
                booksImported = books,
                filesImported = files,
                skippedFiles = skipped,
                duplicateFiles = duplicates
            )
            assertEquals(
                "importOutcome(books=$books, files=$files, skipped=$skipped, duplicates=$duplicates)",
                expected,
                OutcomeMessages.importOutcome(result)
            )
        }
    }

    // --- rescan outcomes (table-driven matrix) ------------------------------

    private fun rescan(
        newChapters: Int = 0,
        newBooks: Int = 0,
        missingFiles: Int = 0,
        movedFiles: Int = 0,
        duplicateFiles: Int = 0,
        structuralChangeRejected: Boolean = false
    ) = LibraryImport.RescanReport(
        treeUri = "content://tree",
        newChapters = newChapters,
        newBooks = newBooks,
        missingFiles = missingFiles,
        movedFiles = movedFiles,
        duplicateFiles = duplicateFiles,
        structuralChangeRejected = structuralChangeRejected
    )

    private data class RescanCase(
        val newChapters: Int,
        val newBooks: Int,
        val missing: Int,
        val moved: Int,
        val duplicates: Int,
        val expected: String,
        val rejected: Boolean = false
    )

    @Test
    fun `rescan outcome matrix`() {
        val cases = listOf(
            RescanCase(
                4, 1, 2, 1, 3,
                "Пересканування завершено: +4 глав (1 нових книг) · 2 файлів зникло · 1 перейменовано · 3 дублікатів пропущено"
            ),
            RescanCase(2, 0, 0, 0, 0, "Пересканування завершено: +2 глав — додано в кінець"),
            RescanCase(0, 0, 0, 0, 0, "Пересканування завершено — змін не знайдено"),
            RescanCase(0, 0, 1, 0, 0, "Пересканування завершено — змін не знайдено · 1 файлів зникло"),
            RescanCase(0, 0, 0, 2, 0, "Пересканування завершено — змін не знайдено · 2 перейменовано"),
            RescanCase(
                0, 0, 0, 0, 0,
                "Пересканування завершено: структурну зміну відхилено — підтвердьте новий перелік розділів",
                rejected = true
            )
        )
        cases.forEach { (newChapters, newBooks, missing, moved, duplicates, expected, rejected) ->
            val totals = rescan(
                newChapters = newChapters,
                newBooks = newBooks,
                missingFiles = missing,
                movedFiles = moved,
                duplicateFiles = duplicates,
                structuralChangeRejected = rejected
            )
            assertEquals(
                "rescanOutcome(newChapters=$newChapters, newBooks=$newBooks, missing=$missing, moved=$moved, duplicates=$duplicates, rejected=$rejected)",
                expected,
                OutcomeMessages.rescanOutcome(totals)
            )
        }
    }
}
