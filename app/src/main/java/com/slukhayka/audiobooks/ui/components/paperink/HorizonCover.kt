package com.slukhayka.audiobooks.ui.components.paperink

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.theme.PaperInkType
import com.slukhayka.audiobooks.ui.theme.PaperInkPalette
import kotlin.math.sin

internal fun horizonCoverAccent(title: String): Color =
    PaperInkPalette.JacketInks.let { it[title.hashCode().mod(it.size)] }

/** A local edition jacket. The title sets both the ink and the print, across all surfaces. */
@Composable
internal fun HorizonCover(title: String, modifier: Modifier = Modifier, printed: Boolean = true) {
    val measurer = rememberTextMeasurer()
    Box(modifier.drawWithCache {
        val w = size.width
        val h = size.height
        val accent = horizonCoverAccent(title)
        val ink = lerp(accent, PaperInkPalette.JacketShadow, .78f)
        val paper = PaperInkPalette.JacketPaper
        // Mix the high and low bits so neighbouring titles need not share a motif.
        val edition = (title.hashCode() * -1640531527) ushr 29
        val ground = Brush.verticalGradient(listOf(ink, lerp(ink, accent, .42f), ink))
        val spine = Brush.horizontalGradient(
            0f to Color.Black.copy(alpha = .52f), .025f to Color.White.copy(alpha = .19f),
            .04f to Color.Black.copy(alpha = .26f), .08f to Color.Transparent,
        )
        val lettering = if (printed && w >= 90.dp.toPx() && h >= w && title.isNotBlank()) {
            val em = minOf(w * .116f, h * .084f)
            measurer.measure(
                text = title,
                style = PaperInkType.BookTitlePage.copy(
                    fontFamily = PaperInkType.Book, fontSize = em.toSp(), lineHeight = (em * 1.24f).toSp(),
                    textAlign = TextAlign.Center, color = paper
                ),
                overflow = TextOverflow.Ellipsis, maxLines = 2,
                constraints = Constraints.fixedWidth((w * .84f).toInt())
            )
        } else null
        val contours = if (edition == 0) List(24) { i ->
            Path().apply {
                moveTo(-.1f*w, (.62f + i*.019f)*h)
                cubicTo(.26f*w, (.32f+i*.02f)*h, .68f*w, (.98f-i*.01f)*h, 1.1f*w, (.41f+i*.028f)*h)
            }
        } else emptyList()
        onDrawBehind {
            clipRect {
                drawRect(ground)
                val center = Offset(.5f*w, .64f*h)
                when (edition) {
                    0 -> {
                        drawCircle(accent, w*.28f, Offset(w*.52f,h*.52f))
                        contours.forEachIndexed { i, path ->
                            drawPath(path, lerp(paper, accent, i/24f), style = Stroke(w*.006f))
                        }
                    }
                    1 -> {
                        repeat(6) { i ->
                            val r = w*(.48f - i*.074f)
                            val y = center.y + i*h*.032f
                            val color = if (i%2 == 0) lerp(accent, paper, i*.13f) else ink
                            drawCircle(color, r, Offset(center.x,y))
                            drawRect(color, Offset(center.x-r,y), Size(2*r,h))
                        }
                    }
                    2 -> {
                        drawCircle(paper, .32f*w, center)
                        repeat(14) { i ->
                            val x = i*w/13f
                            val y = h*(.63f + .1f*sin(i*.54f))
                            drawRect(if (i%3 == 0) ink else accent, Offset(x,y), Size(w*.06f,h))
                        }
                    }
                    3 -> {
                        repeat(32) { i ->
                            rotate(i*4.5f, center) {
                                drawOval(lerp(accent, paper, i/38f), center - Offset(w*.41f,w*.16f),
                                    Size(.82f*w,.32f*w), style = Stroke(w*.005f))
                            }
                        }
                        drawCircle(ink, w*.123f, center)
                        drawCircle(paper, w*.065f, center)
                    }
                    5 -> {
                        drawCircle(accent, .46f*w, center)
                        repeat(17) { i ->
                            drawCircle(ink, (.13f + i*.019f)*w, center, style = Stroke(w*.006f))
                        }
                        drawCircle(paper, .115f*w, center)
                        drawCircle(ink, .022f*w, center)
                    }
                    6 -> {
                        drawCircle(paper, w*.19f, Offset(w*.34f, h*.49f))
                        repeat(8) { i ->
                            val x = i*w*.125f
                            val y = h*(.91f-i*.068f)
                            drawRect(lerp(accent,ink,i*.085f), Offset(x,y), Size(w*.126f,h))
                            drawLine(paper,Offset(x,y),Offset(x+w*.125f,y),w*.008f)
                        }
                    }
                    7 -> {
                        repeat(21) { i ->
                            rotate(i*360f/21f, center) {
                                drawOval(if (i%2 == 0) accent else paper,
                                    center - Offset(w*.043f,w*.46f), Size(w*.086f,w*.37f))
                            }
                        }
                        drawCircle(accent, w*.055f, center)
                    }
                    else -> {
                        drawCircle(accent, .43f*w, center)
                        rotate(-32f,center) {
                            repeat(10) { i ->
                                drawRect(if (i%2 == 0) paper else ink, Offset(w*(.06f+i*.093f), center.y),
                                    Size(w*.094f, h*.6f))
                            }
                        }
                    }
                }
                if (lettering != null) drawText(lettering, topLeft = Offset(.08f*w, .08f*h))
                drawRect(spine)
            }
        }
    })
}
