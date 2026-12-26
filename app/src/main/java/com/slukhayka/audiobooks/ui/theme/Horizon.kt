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
        PaperInkPalette.CatalogGlow -> Color(0xFF253760)
        PaperInkPalette.VerdigrisNight -> Color(0xFF784016)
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
        val depth = minOf(size.height * .78f, 550.dp.toPx()).coerceAtLeast(1f)
        val glow = horizonGlow(ground, accent, night)
        val wash = Brush.radialGradient(
            0f to glow,
            .48f to lerp(ground, glow, .63f),
            1f to ground,
            center = Offset(size.width * .52f, depth * .34f),
            radius = depth * .83f,
        )
        val rim = Brush.verticalGradient(
            listOf(if (night && accent == PaperInkPalette.VerdigrisNight) Color(0x98410E0B)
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
internal fun Modifier.horizonPanel(shape: RoundedCornerShape): Modifier {
    val colors = MaterialTheme.colorScheme
    val glass = LocalHorizonGlass.current
    val edge = colors.onSurface
    val film = colors.surfaceContainerHigh
    val clipped = clip(shape)
    if (!glass) return clipped.background(film).border(1.dp, colors.outlineVariant, shape)
    return clipped
        .background(Brush.linearGradient(listOf(lerp(film, edge, .05f), film.copy(alpha = .92f))))
        .border(1.dp, Brush.linearGradient(listOf(edge.copy(alpha = .38f), edge.copy(alpha = .08f), edge.copy(alpha = .22f))), shape)
}
