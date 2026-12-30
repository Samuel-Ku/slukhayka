package com.slukhayka.audiobooks.ui.icons

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * #1778 — batch B of the icon-size migration: every surface batch A did not
 * reach (player, settings and storage, the speed/sleep-timer/chapter sheets,
 * the book page, the web-source search, people, posters, shared paperink
 * chrome, the debug overlay and the remaining rows).
 *
 * [IconSizeTokenGuardTest] keeps the per-file budget shrink-only, but a file
 * that is absent from the guard's allowance is indistinguishable from a file
 * nobody migrated. This test pins the batch-B surfaces by NAME, so the question
 * it answers is "are THESE surfaces still free of literal icon sizes?" even if
 * somebody re-adds a budget to the guard.
 *
 * The scan is [IconSizeGuard]'s own (comments, strings and raw strings already
 * masked; `PaperInkIconSizes` tokens already ignored) — this test adds the
 * named-file pin, not a second copy of the scanner.
 */
class IconSizeMigrationBatchBTest {

    private val sourceRoot: File by lazy {
        // Gradle runs unit tests with cwd = app/.
        val candidates = listOf(
            File(System.getProperty("user.dir"), "src/main/java/com/slukhayka/audiobooks"),
            File(System.getProperty("user.dir"), "app/src/main/java/com/slukhayka/audiobooks"),
        )
        candidates.firstOrNull { it.isDirectory }
            ?: error("source root not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `every remaining production surface sizes its icons from a PaperInkIconSizes role`() {
        // A renamed or deleted surface would otherwise make the pin below pass by
        // scanning nothing at all: the list names files, it must find them.
        val missing = MIGRATED.filterNot { File(sourceRoot, it).isFile }
        assertEquals(
            "These are the surfaces #1778 migrated. A rename must update this list, " +
                "not make the pin vacuous. Not found under $sourceRoot: ",
            emptyList<String>(),
            missing,
        )

        val budget = IconSizeGuard.offendersByFile(sourceRoot)
        val regressions = MIGRATED.mapNotNull { file ->
            budget[file]?.let { "$file: $it literal-sized icon call site(s)" }
        }
        assertEquals(
            "#1778 replaced every literal icon size in these surfaces with a " +
                "PaperInkIconSizes role. A dp literal here is the rhythm drift the scale " +
                "exists to stop. Still literal: ",
            emptyList<String>(),
            regressions,
        )
    }

    @Test
    fun `no migrated surface mixes Material Filled glyphs with the family`() {
        // The direction's rule (audit 2026-10-28 §5.4.7) is one optical weight
        // per row: a family stroke or an Outlined glyph, never a filled M3
        // "blob" beside a thin contour. A family glyph is preferred; where the
        // family has none, Outlined is the temporary stand-in.
        val filled = Regex("""\bIcons\.(?:Filled|Default)\.\w+""")
        val offenders = MIGRATED.flatMap { file ->
            val source = File(sourceRoot, file)
            filled.findAll(IconSizeGuard.maskedSource(source))
                .map { "$file: ${it.value}" }
                .toList()
        }
        assertEquals(
            "#1778 migrated these surfaces to the family's weight. A Material Filled " +
                "or Default glyph here mixes a solid blob into a row of thin contours; " +
                "use a PaperInkIcons glyph, or Icons.Outlined where the family has none. " +
                "Found: ",
            emptyList<String>(),
            offenders,
        )
    }

    @Test
    fun `role-specific sizes keep the measured literals they replaced`() {
        // The frozen design keeps the current geometry: every token added for
        // a size with no existing rung must equal the literal it replaced, so
        // the affected snapshots do not move. The existing rungs stay as they
        // were too.
        assertEquals("DismissBadge", 12f, PaperInkIconSizes.DismissBadge.value, 0f)
        assertEquals("Meta", 14f, PaperInkIconSizes.Meta.value, 0f)
        assertEquals("BrandMark", 15f, PaperInkIconSizes.BrandMark.value, 0f)
        assertEquals("CompactDisclosure", 16f, PaperInkIconSizes.CompactDisclosure.value, 0f)
        assertEquals("CompactAction", 18f, PaperInkIconSizes.CompactAction.value, 0f)
        assertEquals("Inline", 20f, PaperInkIconSizes.Inline.value, 0f)
        assertEquals("MiniTransport", 21f, PaperInkIconSizes.MiniTransport.value, 0f)
        assertEquals("Chrome", 22f, PaperInkIconSizes.Chrome.value, 0f)
        assertEquals("Navigation", 23f, PaperInkIconSizes.Navigation.value, 0f)
        assertEquals("Header", 24f, PaperInkIconSizes.Header.value, 0f)
        assertEquals("RowPlay", 26f, PaperInkIconSizes.RowPlay.value, 0f)
        assertEquals("Transport", 28f, PaperInkIconSizes.Transport.value, 0f)
        assertEquals("Play", 30f, PaperInkIconSizes.Play.value, 0f)
    }

    private companion object {
        /** The surfaces this batch migrated, relative to the UI source root. */
        val MIGRATED = listOf(
            "ui/components/AppTabHeader.kt",
            "ui/components/BookRow.kt",
            "ui/components/BookmarkDialog.kt",
            "ui/components/CatalogCoverImage.kt",
            "ui/components/DesignSystem.kt",
            "ui/components/PlayerDebugOverlay.kt",
            "ui/components/PosterCard.kt",
            "ui/components/SleepTimerSheet.kt",
            "ui/components/UpdateBanner.kt",
            "ui/components/paperink/PaperInkCards.kt",
            "ui/components/paperink/PaperInkChrome.kt",
            "ui/components/paperink/PaperInkTabHeader.kt",
            "ui/screens/AchievementPinButton.kt",
            "ui/screens/BookDetailReviews.kt",
            "ui/screens/BookDetailScreen.kt",
            "ui/screens/HomeFeedContent.kt",
            "ui/screens/HomeScreen.kt",
            "ui/screens/LibraryImportSheet.kt",
            "ui/screens/LibraryRatingScreen.kt",
            "ui/screens/PeopleScreen.kt",
            "ui/screens/PersonBookmarkButton.kt",
            "ui/screens/PlayerScreen.kt",
            "ui/screens/StorageDestinationScreen.kt",
            "ui/screens/WebSourceBrowserScreen.kt",
            "ui/screens/bookdetail/BookDetailActions.kt",
            "ui/screens/bookdetail/BookDetailDeleteModals.kt",
            "ui/screens/bookdetail/BookDetailRows.kt",
            "ui/screens/collections/PublicCollectionsRail.kt",
        )
    }
}
