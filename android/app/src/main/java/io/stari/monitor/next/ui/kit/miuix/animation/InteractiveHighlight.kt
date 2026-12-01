// Ported from KernelSU Style UI Kit (7467e97), GPL-3.0. See THIRD_PARTY_NOTICES.txt.
package io.stari.monitor.next.ui.kit.miuix.animation

import android.annotation.SuppressLint
import android.graphics.RuntimeShader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.util.fastCoerceIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import io.stari.monitor.next.ui.kit.miuix.modifier.inspectDragGestures
import org.intellij.lang.annotations.Language

@SuppressLint("NewApi")
internal class InteractiveHighlight(
    animationScope: CoroutineScope,
    position: (Size) -> Offset,
) {

    private val pressProgressAnimationSpec =
        spring(0.5f, 300f, 0.001f)

    private val pressProgressAnimation =
        Animatable(0f, 0.001f)

    @Language("AGSL")
    private val shader =
        RuntimeShader(
            """
    layout(color) uniform half4 color;
    uniform float radius;
    uniform float2 position;

    half4 main(float2 coord) {
        float dist = distance(coord, position);
        float intensity = smoothstep(radius, radius * 0.5, dist);
        return color * intensity;
    }"""
        )

    private val brush = ShaderBrush(shader)

    val modifier: Modifier =
        Modifier.drawWithContent {
            val progress = pressProgressAnimation.value
            if (progress > 0f) {
                drawRect(
                    Color.White.copy(0.06f * progress),
                    blendMode = BlendMode.Plus
                )
                shader.apply {
                    val position = position(size)
                    setColorUniform("color", Color.White.copy(0.12f * progress).toArgb())
                    setFloatUniform("radius", size.minDimension * 1.2f)
                    setFloatUniform(
                        "position",
                        position.x.fastCoerceIn(0f, size.width),
                        position.y.fastCoerceIn(0f, size.height)
                    )
                }
                drawRect(
                    brush,
                    blendMode = BlendMode.Plus
                )
            }

            drawContent()
        }

    val gestureModifier: Modifier =
        Modifier.pointerInput(this) {
            fun highlight(target: Float) {
                animationScope.launch { pressProgressAnimation.animateTo(target, pressProgressAnimationSpec) }
            }
            inspectDragGestures(
                onDragStart = { highlight(1f) },
                onDragEnd = { highlight(0f) },
                onDragCancel = { highlight(0f) },
                onDrag = { _, _ -> },
            )
        }
}
