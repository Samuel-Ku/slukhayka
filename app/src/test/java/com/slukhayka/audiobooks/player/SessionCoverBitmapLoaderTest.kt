package com.slukhayka.audiobooks.player

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import coil.disk.DiskCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionCoverBitmapLoaderTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `media session can deliver a cached bitmap without going back to the source`() {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val scope = CoroutineScope(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Application>()
        val png = ByteArrayOutputStream().use { output ->
            Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.RED)
                compress(Bitmap.CompressFormat.PNG, 100, output)
                recycle()
            }
            output.toByteArray()
        }
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (requests.incrementAndGet() != 1) throw IOException("offline")
            val now = System.currentTimeMillis()
            Response.Builder()
                .request(chain.request())
                .code(200)
                .message("OK")
                .protocol(Protocol.HTTP_1_1)
                .sentRequestAtMillis(now)
                .receivedResponseAtMillis(now)
                .header("Cache-Control", "max-age=0")
                .header("Content-Type", "image/png")
                .body(png.toResponseBody("image/png".toMediaType()))
                .build()
        }.build()
        val loader = ImageLoader.Builder(context)
            .callFactory { client }
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCache { DiskCache.Builder().directory(folder.newFolder()).build() }
            .build()

        try {
            // The intercepted response has no TLS handshake, which Coil requires for cached HTTPS.
            val url = "http://example.com/cover.png"
            val screenRequest = ImageRequest.Builder(context).data(url).size(128).build()
            assertTrue(runBlocking { loader.execute(screenRequest) } is SuccessResult)

            val metadata = MediaMetadata.Builder().setArtworkUri(Uri.parse(url)).build()
            val cached = requireNotNull(
                SessionCoverBitmapLoader(context, scope, loader).loadBitmapFromMetadata(metadata)
            ).get(10, TimeUnit.SECONDS)
            assertEquals(Color.RED, cached.getPixel(0, 0))
            assertEquals(1, requests.get())
        } finally {
            scope.cancel()
            loader.shutdown()
            Dispatchers.resetMain()
        }
    }
}
