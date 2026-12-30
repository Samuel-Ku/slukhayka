package com.slukhayka.audiobooks.ui.components.paperink

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.theme.horizonPanel

internal val LocalDockBackdrop = staticCompositionLocalOf<DockBackdrop?> { null }
internal val LocalDockContentInset = staticCompositionLocalOf { 0.dp }

/** The screen renders once. The dock samples its display list at the dock's position. */
internal class DockBackdrop(private val layer: GraphicsLayer) {
    private val sourceOrigin = mutableStateOf(Offset.Zero)

    val record: Modifier = Modifier
        .onPlaced { sourceOrigin.value = it.positionInRoot() }
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }

    @RequiresApi(31)
    fun sample(radiusDp: Float): Modifier {
        val panelOrigin = mutableStateOf(Offset.Zero)
        return Modifier
            .onPlaced { panelOrigin.value = it.positionInRoot() }
            .drawWithCache {
                val blur = RenderEffect.createBlurEffect(4.dp.toPx(), 4.dp.toPx(), Shader.TileMode.CLAMP)
                val lens = if (Build.VERSION.SDK_INT >= 33) {
                    dockLens(size.width, size.height, radiusDp.dp.toPx(), 14.dp.toPx(), blur)
                } else {
                    blur
                }
                val sample = obtainGraphicsLayer()
                sample.renderEffect = lens.asComposeRenderEffect()
                onDrawBehind {
                    val offset = sourceOrigin.value - panelOrigin.value
                    sample.record {
                        translate(offset.x, offset.y) { drawLayer(layer) }
                    }
                    drawLayer(sample)
                }
            }
    }
}

@RequiresApi(33)
private fun dockLens(width: Float, height: Float, radius: Float, rim: Float, blur: RenderEffect): RenderEffect {
    val lens = RuntimeShader(
        """
        uniform shader backdrop;
        uniform float2 bounds;
        uniform float radius;
        uniform float rim;

        half4 main(float2 p) {
            float2 center = p - bounds * 0.5;
            float2 inner = abs(center) - (bounds * 0.5 - radius);
            float2 corner = max(inner, 0.0);
            float distance = length(corner) + min(max(inner.x, inner.y), 0.0) - radius;
            float2 normal = length(corner) > 0.0
                ? normalize(corner) * sign(center)
                : (inner.x > inner.y ? float2(sign(center.x), 0) : float2(0, sign(center.y)));
            float bend = smoothstep(-rim, 0.0, distance);
            return backdrop.eval(p - normal * (rim * 0.75 * bend * bend));
        }
        """.trimIndent(),
    )
    lens.setFloatUniform("bounds", width, height)
    lens.setFloatUniform("radius", minOf(radius, width / 2f, height / 2f))
    lens.setFloatUniform("rim", rim)
    return RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(lens, "backdrop"), blur)
}

@Composable
internal fun DockGlass(
    modifier: Modifier,
    radiusDp: Int,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radiusDp.dp)
    val backdrop = LocalDockBackdrop.current
    if (backdrop == null || Build.VERSION.SDK_INT < 31) {
        Box(modifier.horizonPanel(shape), content = content)
        return
    }

    val sample = remember(backdrop, radiusDp) { backdrop.sample(radiusDp.toFloat()) }
    val scheme = MaterialTheme.colorScheme
    val edge = scheme.onSurface
    Box(
        modifier.clip(shape).border(
            1.dp,
            Brush.verticalGradient(listOf(edge.copy(alpha = .42f), edge.copy(alpha = .12f), edge.copy(alpha = .26f))),
            shape,
        ),
    ) {
        Box(
            Modifier.matchParentSize().then(sample),
        )
        Box(Modifier.matchParentSize().background(scheme.background.copy(alpha = .74f)))
        content()
    }
}
