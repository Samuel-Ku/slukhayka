package com.slukhayka.audiobooks.accessibility

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import com.slukhayka.audiobooks.MainActivity
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.ui.screens.bookdetail.BookDetailIdentityHeader
import com.slukhayka.audiobooks.ui.screens.bookDetailPresentation
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import java.io.File
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModelProvider
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Size
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.components.applySourceCoverHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Pixel evidence at the production header: edge bands survive without stretching. */
class BookDetailCoverLayoutTest {
    // #766 A — this test draws its OWN tree, so it needs the content-free
    // host: MainActivity sets content in onCreate, and `rule.activity.setContent`
    // over it registers no semantics root ("No compose hierarchies found").
    @get:Rule val rule = createAndroidComposeRule<com.slukhayka.audiobooks.testing.TestHostActivity>()

    @Test fun portraitAndSquareCoversKeepTheirEdgesAndMissingCoverIsVisible() {
        val book = AudiobookEntity(id = "cover-layout", title = "Книга без обкладинки", author = "Автор", narrator = "", description = "",
            coverDrawableRes = 0, genre = "", sourceUrl = "https://example.invalid/book")
        val shown = mutableStateOf(book)
        rule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface {
                    Column {
                        BookDetailIdentityHeader(
                            shown.value,
                            bookDetailPresentation(shown.value, emptyList(), emptyList()),
                            requestInitialFocus = false
                        )
                    }
                }
            }
        }
        // Inspect the artwork itself. The hero also includes left-aligned text below the image.
        for ((width, height) in listOf(400 to 600, 400 to 400)) {
            val file = File(rule.activity.cacheDir, "cover-layout-$width-$height.png")
            try {
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.drawColor(if (width == height) AndroidColor.GREEN else AndroidColor.BLUE)
                val paint = Paint().apply { color = AndroidColor.RED }
                // Both edge markers must survive the fitted image.
                canvas.drawRect(0f, 0f, width.toFloat(), 24f, paint)
                canvas.drawRect(0f, (height - 24).toFloat(), width.toFloat(), height.toFloat(), paint)
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
                rule.runOnUiThread { shown.value = book.copy(coverImageUrl = file.toURI().toString()) }
                rule.waitForIdle()
                // Distinct centers prevent the previous image satisfying the next load.
                rule.waitUntil(10_000) {
                    val pixels = rule.onNodeWithTag("book_detail_cover_art").captureToImage().toPixelMap()
                    val center = pixels[pixels.width / 2, pixels.height / 2]
                    if (width == height) center.green > 0.9f && center.blue < 0.1f
                    else center.blue > 0.9f && center.green < 0.1f
                }
                val image = rule.onNodeWithTag("book_detail_cover_art").captureToImage()
                val pixels = image.toPixelMap()
                val x = pixels.width / 2
                assertTrue(
                    "artwork keeps its original aspect ratio",
                    kotlin.math.abs(pixels.height - pixels.width * height.toFloat() / width) <= 2f
                )
                for (y in listOf(pixels.height / 50, pixels.height - 1 - pixels.height / 50)) {
                    val edge = pixels[x, y]
                    assertTrue("source edge at $y stays visible", edge.red > .8f && edge.blue < .2f && edge.green < .2f)
                }
                val midY = pixels.height / 3
                val left = pixels[pixels.width / 50, midY]
                val right = pixels[pixels.width - 1 - pixels.width / 50, midY]
                val bodyLeft = if (width == height) left.green > 0.6f else left.blue > 0.6f
                val bodyRight = if (width == height) right.green > 0.6f else right.blue > 0.6f
                assertTrue("the cover must span the full width (left edge) for $width x $height", bodyLeft)
                assertTrue("the cover must span the full width (right edge) for $width x $height", bodyRight)
                saveScreen("553-cover-$width-$height.png")
            } finally {
                file.delete()
            }
        }
        rule.runOnUiThread { shown.value = book }
        rule.waitForIdle()
        rule.onNodeWithTag("book_detail_cover").assertExists()
        saveScreen("553-cover-missing.png")
    }

    @Test fun inspectSavedBookOriginalCover() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveCover") == "true")
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        rule.waitUntil(20_000) { vm.libraryBooks.value.any { it.book.title == "Трохи ненависті" } }
        val book = vm.libraryBooks.value.first { it.book.title == "Трохи ненависті" }.book
        val url = requireNotNull(book.coverImageUrl)
        val result = runBlocking(Dispatchers.IO) {
            rule.activity.imageLoader.execute(ImageRequest.Builder(rule.activity)
                .data(url).applySourceCoverHeaders(url).size(Size.ORIGINAL).allowHardware(false).build())
        }
        assertTrue("original cover must load", result is SuccessResult)
        val original = (result as SuccessResult).drawable.toBitmap()
        File(rule.activity.getExternalFilesDir(null), "553-original-cover.png").outputStream().use {
            original.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        File(rule.activity.getExternalFilesDir(null), "553-original-cover.txt").writeText(
            "${original.width} x ${original.height}\n$url\n"
        )
        // Inspect the real book page without starting playback or editing saved data.
        rule.runOnUiThread { vm.selectBook(book.id) }
        rule.onNodeWithTag("book_detail_cover").assertExists()
        rule.waitForIdle()
        saveScreen("553-live-book.png")
    }

    private fun saveScreen(name: String) {
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(rule.activity.getExternalFilesDir(null), name).outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
    }
}
