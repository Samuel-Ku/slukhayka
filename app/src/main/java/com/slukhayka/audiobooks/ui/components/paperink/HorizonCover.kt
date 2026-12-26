package com.slukhayka.audiobooks.ui.components.paperink

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import kotlin.random.Random

/** Stable across the shelf, detail and player, including after a process restart. */
internal fun horizonCoverAccent(title: String): Color {
    val hues = floatArrayOf(21f, 195f, 152f, 262f, 343f, 38f, 222f)
    return Color.hsv(hues[title.hashCode().mod(hues.size)], .76f, .94f)
}

/** A miniature landscape for a missing edition image. No network or bitmap allocation. */
@Composable
internal fun HorizonCover(title: String, modifier: Modifier = Modifier) {
    Box(modifier.drawWithCache {
        val random = Random(title.hashCode())
        val w = size.width
        val h = size.height
        val light = horizonCoverAccent(title)
        val ink = lerp(light, Color.Black, .89f)
        val mist = lerp(light, Color.White, .62f)
        val sun = Offset(w * (.25f + random.nextFloat() * .5f), h * .49f)
        val sky = Brush.verticalGradient(0f to ink, .34f to lerp(ink, light, .35f), .66f to light, 1f to mist)
        val halo = Brush.radialGradient(listOf(mist.copy(alpha = .8f), Color.Transparent), sun, w * .62f)
        val stars = List(52) { Offset(random.nextFloat() * w, random.nextFloat() * h * .44f) }
        val ridges = List(5) { layer ->
            Path().apply {
                moveTo(0f, h)
                var relief = random.nextFloat() * .08f
                for (i in 0..60) {
                    val x = i / 60f
                    relief = (relief + (random.nextFloat() - .5f) * .046f).coerceIn(0f, .12f)
                    val valley = kotlin.math.abs(x - .5f) * (.2f + layer * .025f)
                    lineTo(w * x, h * (.58f + layer * .077f + relief - valley))
                }
                lineTo(w, h)
                close()
            }
        }
        val river = Path().apply {
            moveTo(.51f * w, .88f * h)
            cubicTo(.19f * w, .92f * h, .88f * w, .92f * h, .26f * w, h)
            lineTo(.59f * w, h)
            cubicTo(.84f * w, .91f * h, .26f * w, .92f * h, .51f * w, .88f * h)
        }
        val spine = Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = .48f), .018f to Color.White.copy(alpha = .19f),
            .036f to Color.Black.copy(alpha = .35f), .075f to Color.Transparent,
        )
        onDrawBehind {
            drawRect(sky)
            drawRect(halo)
            stars.forEachIndexed { index, point ->
                drawCircle(Color.White.copy(alpha = .5f), w * (.001f + .001f * (index % 3)), point)
            }
            drawCircle(mist, .173f * w, sun)
            ridges.forEachIndexed { index, path -> drawPath(path, lerp(light, ink, .25f + index * .185f)) }
            drawPath(river, lerp(light, mist, .35f))
            drawRect(spine)
        }
    })
}
