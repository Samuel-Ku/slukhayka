package com.slukhayka.audiobooks.player

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import coil.ImageLoader
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Scale
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import com.slukhayka.audiobooks.ui.components.applySourceCoverHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Supplies Media3 with the cover bitmap using the same cache and transport as the book UI. */
@OptIn(UnstableApi::class)
internal class SessionCoverBitmapLoader(
    context: Context,
    private val scope: CoroutineScope,
    private val imageLoader: ImageLoader = context.applicationContext.imageLoader,
) : BitmapLoader {
    private val context = context.applicationContext
    private val decoder = DataSourceBitmapLoader(this.context)

    override fun supportsMimeType(mimeType: String): Boolean = decoder.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = decoder.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val result = SettableFuture.create<Bitmap>()
        val job = scope.launch {
            try {
                val url = uri.toString()
                val request = ImageRequest.Builder(context)
                    .data(url)
                    .applySourceCoverHeaders(url)
                    .allowHardware(false)
                    .size(512)
                    .scale(Scale.FIT)
                    .build()

                val cached = imageLoader.execute(
                    request.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build()
                )
                when (val image = if (cached is SuccessResult) cached else imageLoader.execute(request)) {
                    is SuccessResult -> result.set(image.drawable.toBitmap())
                    is ErrorResult -> result.setException(image.throwable)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                result.setException(error)
            }
        }
        job.invokeOnCompletion { error ->
            if (error != null) result.setException(error)
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return result
    }
}
