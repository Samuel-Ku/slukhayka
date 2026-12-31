package com.slukhayka.audiobooks.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

val LocalHorizonGlass = staticCompositionLocalOf { Build.VERSION.SDK_INT >= 31 }

internal fun horizonGlow(base: Color, accent: Color, night: Boolean): Color {
    if (!night) return lerp(base, accent, .065f)
    val hue = when (accent) {
        PaperInkPalette.CatalogGlow -> Color(0xFF253243)
        PaperInkPalette.VerdigrisNight -> Color(0xFF3B2C29)
        else -> lerp(base, accent, .27f)
    }
    return hue
}

/** Light is anchored to the viewport, never to the height of a scrolling list. */
@Composable
fun Modifier.horizonBackground(accent: Color = MaterialTheme.colorScheme.primary): Modifier {
    val ground = MaterialTheme.colorScheme.background
    val night = isPaperInkInkTheme()
    if (!LocalHorizonGlass.current) return background(ground)
    return drawWithCache {
        val depth = minOf(size.height * .72f, 510.dp.toPx()).coerceAtLeast(1f)
        val glow = horizonGlow(ground, accent, night)
        val wash = Brush.radialGradient(
            0f to glow,
            .48f to lerp(ground, glow, .63f),
            1f to ground,
            center = Offset(size.width * .92f, depth * .04f),
            radius = depth * .86f,
        )
        val rim = Brush.verticalGradient(
            listOf(if (night && accent == PaperInkPalette.VerdigrisNight) Color(0x331A1014)
                else ground.copy(alpha = .46f), Color.Transparent),
            endY = depth * .33f,
        )
        onDrawBehind {
            drawRect(wash)
            drawRect(rim)
        }
    }
}

@Composable
internal fun Modifier.horizonPanel(
    shape: RoundedCornerShape,
    filmOpacity: Float = 1f,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val glass = LocalHorizonGlass.current
    val edge = colors.onSurface
    val film = colors.surfaceContainerHigh
    val clipped = clip(shape)
    if (!glass) return clipped.background(film).border(1.dp, colors.outlineVariant, shape)
    return clipped
        .background(Brush.verticalGradient(listOf(
            lerp(film, edge, .045f).copy(alpha = .94f * filmOpacity),
            lerp(film, colors.background, .36f).copy(alpha = .92f * filmOpacity),
        )))
        .background(Brush.linearGradient(listOf(
            colors.primary.copy(alpha = .075f), Color.Transparent, colors.primary.copy(alpha = .025f),
        )))
        .border(1.dp, Brush.linearGradient(
            0f to edge.copy(alpha = .32f),
            .34f to edge.copy(alpha = .08f),
            .76f to edge.copy(alpha = .055f),
            1f to edge.copy(alpha = .19f),
        ), shape)
}
