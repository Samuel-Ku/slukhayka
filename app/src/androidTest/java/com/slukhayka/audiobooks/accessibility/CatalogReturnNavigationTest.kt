package com.slukhayka.audiobooks.accessibility

import android.Manifest
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.rule.GrantPermissionRule
import com.slukhayka.audiobooks.MainActivity
import com.slukhayka.audiobooks.data.entries.LibraryEntryOrigin
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.SourceChapter
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.SelectedTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test

/** Uses the existing isolated instrumentation database and ordinary import/catalog doors. */
class CatalogReturnNavigationTest {
    @get:Rule(order = 0) val notifications = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    @Test fun catalogBookBackKeepsModeGenreAndScrollPosition() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        val workIds = runBlocking(Dispatchers.IO) {
            val collectionUri = java.io.File(rule.activity.cacheDir, "catalog-return-collection.wav").apply { writeBytes(ByteArray(44)) }.toURI().toString()
            vm.libraryImport.importBookFromSource("local", SourceBookDetail(
                title = "Маруся Чурай", author = "Ліна Костенко", narrator = "Оповідач", url = collectionUri,
                language = "uk", chapters = listOf(SourceChapter("Маруся Чурай", collectionUri, 1800)),
                totalDurationSeconds = 1800, genres = listOf("Фентезі")
            ), writeBackProfile = false, origin = LibraryEntryOrigin.EXPLICIT_IMPORT)
            vm.sourceCatalog.writeWorkEdition("local", "Маруся Чурай", "Ліна Костенко", "Оповідач", collectionUri,
                durationSeconds = 1800, genreTexts = listOf("Фентезі"), language = "uk")
            (1..35).map { index ->
                val title = "Каталог повернення ${index.toString().padStart(2, '0')}"
                val file = java.io.File(rule.activity.cacheDir, "catalog-return-$index.wav")
                file.writeBytes(ByteArray(44))
                val uri = file.toURI().toString()
                vm.libraryImport.importBookFromSource("local", SourceBookDetail(
                    title = title, author = "Автор перевірки", narrator = "Оповідач", url = uri,
                    language = "uk", chapters = listOf(SourceChapter(title, uri, 1800)),
                    totalDurationSeconds = 1800, genres = listOf("Фентезі")
                ), writeBackProfile = false, origin = LibraryEntryOrigin.EXPLICIT_IMPORT)
                vm.sourceCatalog.writeWorkEdition("local", title, "Автор перевірки", "Оповідач", uri,
                    durationSeconds = 1800, genreTexts = listOf("Фентезі"), language = "uk").work.id
            }
        }
        rule.runOnUiThread { vm.updateSearchQuery(""); vm.selectBook(null); vm.selectTab(SelectedTab.EXPLORE) }
        rule.onNodeWithTag("overview_mode_catalog").performClick()
        rule.waitForIdle()
        assertLoadedCatalogCaptionFits()
        saveScreen("1826-catalog-phone.png")
        rule.onNodeWithTag("feed_filters").performClick()
        rule.onNodeWithTag("feed_genre_fantasy").performClick()
        androidx.test.espresso.Espresso.pressBack()
        val targetTag = "work_feed_${workIds[10]}"
        rule.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(targetTag))
        rule.onNodeWithTag(targetTag).assertIsDisplayed().performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("book_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithTag("overview_mode_catalog").assertIsSelected()
        rule.onNodeWithTag("feed_active_filters").assertExists()
        rule.onNodeWithTag(targetTag).assertIsDisplayed()
        saveScreen("1826-catalog-return.png")
        rule.onNodeWithTag("overview_mode_collections").performClick()
        val collection = runBlocking(Dispatchers.IO) {
            vm.sourceCatalog.refreshCuratedCollections()
            withTimeout(15000) { vm.sourceCatalog.discoveryCollections.first { rows -> rows.any { row -> row.books.any { it.title == "Маруся Чурай" } } } }
                .first { row -> row.books.any { it.title == "Маруся Чурай" } }
        }
        val allTag = "overview_see_all_${collection.name}"
        val memberTag = "discovery_collection_book_${collection.books.first { it.title == "Маруся Чурай" }.key}"
        rule.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(allTag))
        rule.onNodeWithTag(allTag).performClick()
        rule.waitUntil(10000) { rule.onAllNodesWithTag("discovery_collection_list").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("discovery_collection_search").performTextInput("Маруся")
        rule.onNodeWithTag(memberTag).assertIsDisplayed()
        saveScreen("1826-full-collection.png")
        rule.onNodeWithTag(memberTag).performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("book_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithTag("discovery_collection_search").assertTextContains("Маруся")
        rule.onNodeWithTag(memberTag).assertIsDisplayed()
    }

    @Test fun catalogIndexesOpenWorksWithNoPersonalLibraryEntry() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        val workId = runBlocking(Dispatchers.IO) {
            val uri = java.io.File(rule.activity.cacheDir, "mirror-index.wav").apply { writeBytes(ByteArray(44)) }.toURI().toString()
            // A prewarmed technical rendition is not a personal library entry.
            vm.libraryImport.importBookFromSource("local", SourceBookDetail(
                title = "Дзеркальний том", author = "Автор дзеркального циклу", narrator = "Оповідач", url = uri,
                language = "uk", chapters = listOf(SourceChapter("Том", uri, 1800)), totalDurationSeconds = 1800,
                series = com.slukhayka.audiobooks.data.source.SeriesRef("Дзеркальний цикл", 1)
            ), writeBackProfile = false, origin = LibraryEntryOrigin.TECHNICAL_OPEN)
            vm.sourceCatalog.writeWorkEdition("local", "Дзеркальний том", "Автор дзеркального циклу", "Оповідач", uri,
                durationSeconds = 1800, language = "uk", seriesTitle = "Дзеркальний цикл", seriesIndex = 1).work.id
        }
        rule.runOnUiThread { vm.updateSearchQuery(""); vm.selectBook(null); vm.selectTab(SelectedTab.EXPLORE); vm.setCatalogOverviewMode(true) }
        rule.onNodeWithTag("navigation_chip_${rule.activity.getString(com.slukhayka.audiobooks.R.string.catalog1826_series)}").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithText("Дзеркальний цикл").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Дзеркальний цикл").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("series_neighbour_$workId").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("series_neighbour_$workId").assertIsDisplayed().performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("book_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        androidx.test.espresso.Espresso.pressBack()
        saveScreen("1826-series-return-before-settled.png")
        waitForVisible("series_neighbour_$workId")
        rule.onNodeWithTag("series_neighbour_$workId").assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithTag("navigation_chip_${rule.activity.getString(com.slukhayka.audiobooks.R.string.catalog1826_authors)}").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithText("Автор дзеркального циклу").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Автор дзеркального циклу").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("person_work_$workId").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("person_work_$workId").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("book_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        androidx.test.espresso.Espresso.pressBack()
        waitForVisible("person_work_$workId")
        rule.onNodeWithTag("person_work_$workId").assertIsDisplayed()
        saveScreen("1826-catalog-author-return.png")
    }

    @Test fun collectionsQuickAuthorRouteIncludesTechnicalOnlyCatalogWork() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        val author = "Абрам Швидкий"
        val workId = seedTechnicalQuickNavWork(vm, "Технічна книжка авторського переходу", author, "quick-author")
        rule.runOnUiThread { vm.updateSearchQuery(""); vm.selectTab(SelectedTab.EXPLORE); vm.setCatalogOverviewMode(false) }
        waitForVisible("home_chips_row")
        val tag = "navigation_chip_${rule.activity.getString(com.slukhayka.audiobooks.R.string.author_index_title)}"
        rule.onNodeWithTag("home_chips_row").performScrollToNode(hasTestTag(tag))
        rule.onNodeWithTag(tag).performClick()
        waitForIndexText("authors_index", author)
        rule.onNodeWithText(author).performClick()
        waitForVisible("person_work_$workId")
        rule.onNodeWithTag("person_work_$workId").performClick()
        waitForVisible("book_detail_screen")
        androidx.test.espresso.Espresso.pressBack()
        waitForVisible("person_work_$workId")
        saveScreen("1826-quick-author-mirror-return.png")
    }

    @Test fun collectionsQuickSeriesRouteIncludesTechnicalOnlyCatalogWork() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        val series = "Абетка технічної серії"
        val workId = seedTechnicalQuickNavWork(vm, "Технічний том швидкого циклу", "Агата Технічна", "quick-series", series)
        rule.runOnUiThread { vm.updateSearchQuery(""); vm.selectTab(SelectedTab.EXPLORE); vm.setCatalogOverviewMode(false) }
        waitForVisible("home_chips_row")
        val tag = "navigation_chip_${rule.activity.getString(com.slukhayka.audiobooks.R.string.series_index_title)}"
        rule.onNodeWithTag("home_chips_row").performScrollToNode(hasTestTag(tag))
        rule.onNodeWithTag(tag).performClick()
        waitForIndexText("series_index_screen", series)
        rule.onNodeWithText(series).performClick()
        waitForVisible("series_neighbour_$workId")
        rule.onNodeWithTag("series_neighbour_$workId").performClick()
        waitForVisible("book_detail_screen")
        androidx.test.espresso.Espresso.pressBack()
        waitForVisible("series_neighbour_$workId")
        saveScreen("1826-quick-series-mirror-return.png")
    }

    @Test fun fullCatalogSeriesOrdersOwnedAndMirrorVolumesTogether() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        runBlocking(Dispatchers.IO) {
            (1..3).forEach { number ->
                val uri = java.io.File(rule.activity.cacheDir, "mixed-series-$number.wav").apply { writeBytes(ByteArray(44)) }.toURI().toString()
                vm.libraryImport.importBookFromSource("local", SourceBookDetail(
                    title = "Змішаний том $number", author = "Автор порядку", narrator = "Голос", url = uri,
                    language = "uk", chapters = listOf(SourceChapter("Том", uri, 1800)), totalDurationSeconds = 1800,
                    series = com.slukhayka.audiobooks.data.source.SeriesRef("Змішаний цикл", number)
                ), writeBackProfile = false, origin = if (number == 3) LibraryEntryOrigin.EXPLICIT_IMPORT else LibraryEntryOrigin.TECHNICAL_OPEN)
                vm.sourceCatalog.writeWorkEdition("local", "Змішаний том $number", "Автор порядку", "Голос", uri,
                    durationSeconds = 1800, language = "uk", seriesTitle = "Змішаний цикл", seriesIndex = number)
            }
        }
        rule.runOnUiThread { vm.selectTab(SelectedTab.EXPLORE); vm.setCatalogOverviewMode(true) }
        rule.onNodeWithTag("navigation_chip_${rule.activity.getString(com.slukhayka.audiobooks.R.string.catalog1826_series)}").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithText("Змішаний цикл").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Змішаний цикл").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithText("Змішаний том 3").fetchSemanticsNodes().isNotEmpty() }
        val positions = (1..3).map { rule.onNodeWithText("Змішаний том $it").fetchSemanticsNode().boundsInRoot.top }
        org.junit.Assert.assertTrue("Bibliographic volumes must remain 1,2,3", positions[0] < positions[1] && positions[1] < positions[2])
        saveScreen("1826-catalog-series-order.png")
    }

    @Test fun collectionIndexBookBackRetainsTheFullPageQuery() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        val collection = runBlocking(Dispatchers.IO) {
            val uri = java.io.File(rule.activity.cacheDir, "collection-index-return.wav").apply { writeBytes(ByteArray(44)) }.toURI().toString()
            vm.libraryImport.importBookFromSource("local", SourceBookDetail(
                title = "Маруся Чурай", author = "Ліна Костенко", narrator = "Оповідач", url = uri,
                language = "uk", chapters = listOf(SourceChapter("Твір", uri, 1800)), totalDurationSeconds = 1800
            ), writeBackProfile = false, origin = LibraryEntryOrigin.TECHNICAL_OPEN)
            vm.sourceCatalog.writeWorkEdition("local", "Маруся Чурай", "Ліна Костенко", "Оповідач", uri,
                durationSeconds = 1800, language = "uk", genreTexts = listOf("Фентезі"))
            vm.sourceCatalog.refreshCuratedCollections()
            withTimeout(15000) { vm.sourceCatalog.discoveryCollections.first { rows ->
                rows.any { !it.id.startsWith("genre:") && it.books.any { book -> book.title == "Маруся Чурай" } }
            } }.first { !it.id.startsWith("genre:") && it.books.any { book -> book.title == "Маруся Чурай" } }
        }
        rule.runOnUiThread { vm.selectTab(SelectedTab.EXPLORE); vm.setCatalogOverviewMode(false); vm.resetCatalogFilters() }
        val indexChip = "navigation_chip_${rule.activity.getString(com.slukhayka.audiobooks.R.string.collections_index_title)}"
        rule.onNodeWithTag(indexChip).performScrollTo().performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("collections_index_screen").fetchSemanticsNodes().isNotEmpty() }
        val entry = "collection_see_all_${collection.id}"
        val memberTag = "discovery_collection_book_${collection.books.first { it.title == "Маруся Чурай" }.key}"
        rule.onNodeWithTag("collections_index_screen").performScrollToNode(hasTestTag(entry))
        rule.onNodeWithTag(entry).performClick()
        rule.onNodeWithTag("discovery_collection_search").performTextInput("Маруся")
        rule.onNodeWithTag(memberTag).performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("book_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithTag("discovery_collection_search").assertTextContains("Маруся")
        rule.onNodeWithTag(memberTag).assertIsDisplayed()
        saveScreen("1826-collection-index-return.png")
        rule.onNodeWithContentDescription(rule.activity.getString(com.slukhayka.audiobooks.R.string.secondary_action_back)).performClick()
        waitForVisible("collections_index_screen")
        rule.onNodeWithTag("discovery_collection_search").assertDoesNotExist()
    }

    @Test fun explicitUkrainianEditionWinsWhileDefaultWorkOpenStillResumesEnglish() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        val fixture = runBlocking(Dispatchers.IO) {
            suspend fun rendition(language: String, narrator: String, seconds: Long): com.slukhayka.audiobooks.data.db.AudiobookEntity {
                val uri = java.io.File(rule.activity.cacheDir, "explicit-edition-$language.wav").apply { writeBytes(ByteArray(44)) }.toURI().toString()
                val book = vm.libraryImport.importBookFromSource("local", SourceBookDetail(
                    title = "Мовний вибір каталогу", author = "Автор вибору", narrator = narrator, url = uri,
                    language = language, chapters = listOf(SourceChapter("Розділ", uri, seconds)), totalDurationSeconds = seconds
                ), writeBackProfile = false, origin = if (language == "uk") LibraryEntryOrigin.TECHNICAL_OPEN else LibraryEntryOrigin.EXPLICIT_IMPORT)
                vm.sourceCatalog.writeWorkEdition("local", "Мовний вибір каталогу", "Автор вибору", narrator, uri,
                    durationSeconds = seconds, language = language, genreTexts = listOf("Фентезі"))
                return book
            }
            val uk = rendition("uk", "Український голос", 10800)
            val en = rendition("en", "English voice", 72000)
            vm.listeningState.updateProgress(en.id, 0, 120)
            val workId = vm.sourceCatalog.collectionWorkIds(listOf(uk.id)).getValue(uk.id)
            Triple(uk.id, en.id, workId)
        }
        rule.runOnUiThread { vm.selectTab(SelectedTab.EXPLORE); vm.setCatalogOverviewMode(true); vm.resetCatalogFilters() }
        val row = "work_feed_${fixture.third}"
        rule.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(row))
        rule.onNodeWithTag(row).performClick()
        rule.waitUntil(15000) { vm.selectedBook.value?.id == fixture.second && rule.onAllNodesWithTag("book_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        org.junit.Assert.assertEquals(fixture.second, vm.selectedBookId.value)
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithTag("feed_filters").performClick()
        rule.onNodeWithTag("catalog_language_uk").performClick()
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(row))
        rule.onNodeWithTag(row).performClick()
        rule.waitUntil(15000) { vm.selectedBook.value?.id == fixture.first && rule.onAllNodesWithTag("book_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        org.junit.Assert.assertEquals(fixture.first, vm.selectedBookId.value)
        rule.onAllNodesWithText("Український голос", substring = true).onFirst().assertIsDisplayed()
        saveScreen("1826-explicit-uk-edition.png")
    }

    @Test fun unknownDurationOptInStillOpensTheSelectedUkrainianEdition() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        val fixture = runBlocking(Dispatchers.IO) {
            suspend fun rendition(language: String, seconds: Long): com.slukhayka.audiobooks.data.db.AudiobookEntity {
                val uri = java.io.File(rule.activity.cacheDir, "unknown-duration-$language.wav").apply { writeBytes(ByteArray(44)) }.toURI().toString()
                val narrator = if (language == "uk") "Український голос без тривалості" else "English voice"
                val book = vm.libraryImport.importBookFromSource("local", SourceBookDetail(
                    title = "Невідома тривалість начитки", author = "Автор невідомої тривалості", narrator = narrator, url = uri,
                    language = language, chapters = listOf(SourceChapter("Розділ", uri, seconds)), totalDurationSeconds = seconds
                ), writeBackProfile = false, origin = LibraryEntryOrigin.EXPLICIT_IMPORT)
                vm.sourceCatalog.writeWorkEdition("local", book.title, book.author, narrator, uri,
                    durationSeconds = seconds, language = language)
                return book
            }
            val uk = rendition("uk", 0)
            val en = rendition("en", 72000)
            vm.listeningState.updateProgress(en.id, 0, 120)
            Triple(uk.id, en.id, vm.sourceCatalog.collectionWorkIds(listOf(uk.id)).getValue(uk.id))
        }
        rule.runOnUiThread { vm.selectTab(SelectedTab.EXPLORE); vm.setCatalogOverviewMode(true); vm.resetCatalogFilters() }
        val row = "work_feed_${fixture.third}"
        rule.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(row))
        rule.onNodeWithTag(row).performClick()
        rule.waitUntil(15000) { vm.selectedBook.value?.id == fixture.second }
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithTag("feed_filters").performClick()
        rule.onNodeWithTag("catalog_language_uk").performClick()
        rule.onNodeWithTag("feed_duration_under_5h").performScrollTo().performClick()
        androidx.test.espresso.Espresso.pressBack()
        rule.onNodeWithTag("home_screen").performScrollToNode(hasText(rule.activity.getString(com.slukhayka.audiobooks.R.string.catalog1826_include_unknown)))
        rule.onNodeWithText(rule.activity.getString(com.slukhayka.audiobooks.R.string.catalog1826_include_unknown)).performClick()
        rule.onNodeWithTag("home_screen").performScrollToNode(hasTestTag(row))
        rule.onNodeWithTag(row).performClick()
        rule.waitUntil(15000) { vm.selectedBook.value?.id == fixture.first && rule.onAllNodesWithTag("book_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        org.junit.Assert.assertEquals(fixture.first, vm.selectedBookId.value)
        saveScreen("1826-unknown-duration-uk-edition.png")
    }

    private fun seedTechnicalQuickNavWork(
        vm: MainViewModel, title: String, author: String, fileStem: String, series: String? = null
    ): String = runBlocking(Dispatchers.IO) {
        val uri = java.io.File(rule.activity.cacheDir, "$fileStem.wav").apply { writeBytes(ByteArray(44)) }.toURI().toString()
        vm.libraryImport.importBookFromSource("local", SourceBookDetail(
            title = title, author = author, narrator = "Оповідач", url = uri,
            language = "uk", chapters = listOf(SourceChapter(title, uri, 1800)), totalDurationSeconds = 1800,
            series = series?.let { com.slukhayka.audiobooks.data.source.SeriesRef(it, 1) }
        ), writeBackProfile = false, origin = LibraryEntryOrigin.TECHNICAL_OPEN)
        vm.sourceCatalog.writeWorkEdition("local", title, author, "Оповідач", uri,
            durationSeconds = 1800, language = "uk", genreTexts = listOf("Фентезі"),
            seriesTitle = series, seriesIndex = series?.let { 1 }).work.id
    }

    private fun assertLoadedCatalogCaptionFits() {
        val caption = rule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and
                hasAnyAncestor(hasTestTag("overview_mode_catalog")),
            useUnmergedTree = true,
        )
        rule.waitUntil(15000) {
            runCatching {
                val layouts = mutableListOf<TextLayoutResult>()
                caption.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                layouts.single().layoutInput.text.text.any(Char::isDigit)
            }.getOrDefault(false)
        }
        val layouts = mutableListOf<TextLayoutResult>()
        caption.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val bounds = caption.fetchSemanticsNode().boundsInRoot
        val diagnostic = "caption=${layout.layoutInput.text}, lines=${layout.lineCount}, size=${layout.size}, bounds=$bounds"
        assertEquals(diagnostic, 1, layout.lineCount)
        assertFalse(diagnostic, layout.isLineEllipsized(0))
        assertEquals(diagnostic, layout.layoutInput.text.length, layout.getLineEnd(0, visibleEnd = true))
        assertTrue(diagnostic, layout.size.width <= bounds.width + 1f)
        assertTrue(diagnostic, layout.size.height <= bounds.height + 1f)
    }

    private fun waitForIndexText(indexTag: String, text: String) {
        rule.waitUntil(15000) {
            runCatching {
                rule.onNodeWithTag(indexTag).performScrollToNode(hasText(text))
                rule.onNodeWithText(text).assertIsDisplayed()
            }.isSuccess
        }
    }

    private fun waitForVisible(tag: String) {
        rule.waitUntil(15000) {
            runCatching { rule.onNodeWithTag(tag).assertIsDisplayed() }.isSuccess
        }
    }

    private fun saveScreen(name: String) {
        val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        java.io.File(rule.activity.getExternalFilesDir(null), name).outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}
