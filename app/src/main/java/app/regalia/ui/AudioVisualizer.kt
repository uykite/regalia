package app.regalia.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.regalia.playback.AudioLevels
import kotlinx.coroutines.isActive
import kotlin.math.abs

internal fun liveAuraEnergy(
    playing: Boolean,
    visualizerOn: Boolean,
    levels: AudioLevels,
    fallbackSample: Float
): Float {
    if (!playing) return 0.08f
    if (visualizerOn && (levels.rms > 0.005f || levels.bass > 0.005f)) {
        return (levels.bass * 0.65f + levels.rms * 0.35f).coerceIn(0.12f, 1.0f)
    }
    return fallbackSample.coerceIn(0.08f, 1.0f)
}

@Composable
internal fun LiveSpectrumBar(
    levels: AudioLevels,
    playing: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth().height(22.dp),
    accent: Color = Lilac
) {
    val animate = look.motion
    val floor = if (playing) 0.12f else 0.08f
    val peakColor = lerp(accent, White, 0.35f)
    val baseColor = accent.copy(alpha = 0.65f)
    val barValues = remember { FloatArray(16) { 0.08f } }
    var frameTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(levels, playing, animate) {
        if (!animate) {
            for (i in 0 until 16) {
                val raw = if (playing) levels.bands.getOrElse(i) { 0f }.coerceIn(0f, 1f) else 0f
                barValues[i] = (floor + raw * (1f - floor)).coerceIn(0.06f, 1f)
            }
            frameTick++
            return@LaunchedEffect
        }
        var settled = false
        while (isActive && !settled) {
            withFrameNanos {
                var maxDelta = 0f
                for (i in 0 until 16) {
                    val raw = if (playing) levels.bands.getOrElse(i) { 0f }.coerceIn(0f, 1f) else 0f
                    val target = (floor + raw * (1f - floor)).coerceIn(0.06f, 1f)
                    val cur = barValues[i]
                    val next = cur + (target - cur) * 0.36f
                    val delta = abs(target - next)
                    if (delta > maxDelta) maxDelta = delta
                    barValues[i] = if (delta < 0.004f) target else next
                }
                frameTick++
                if (maxDelta < 0.004f) settled = true
            }
        }
    }

    Canvas(modifier) {
        // Read tick inside draw scope so only draw invalidates (no parent recomposition)
        val ignored = frameTick
        @Suppress("UNUSED_EXPRESSION")
        ignored
        val count = barValues.size
        val gap = 4.dp.toPx()
        val totalGap = gap * (count - 1)
        val barW = ((size.width - totalGap) / count).coerceAtLeast(2.dp.toPx())
        val startX = ((size.width - (barW * count + totalGap)) / 2f).coerceAtLeast(0f)
        val minH = 2.5.dp.toPx()
        for (i in 0 until count) {
            val v = barValues[i]
            val bh = (size.height * v).coerceAtLeast(minH)
            val color = lerp(baseColor, peakColor, ((v - 0.35f) / 0.65f).coerceIn(0f, 1f))
            drawRoundRect(
                color = color,
                topLeft = Offset(startX + i * (barW + gap), (size.height - bh) / 2f),
                size = Size(barW, bh),
                cornerRadius = CornerRadius(barW / 2f)
            )
        }
    }
}

internal fun Modifier.visualizerArtHalo(
    color: Color,
    bass: Float,
    corner: Dp
): Modifier {
    val strength = bass.coerceIn(0f, 1f)
    if (strength <= 0.02f) return this
    return this.drawBehind {
        val expand = (16.dp.toPx() + 26.dp.toPx() * strength)
        val radius = (size.maxDimension * 0.56f) + expand
        drawCircle(
            brush = Brush.radialGradient(
                listOf(color.copy(alpha = (0.18f + 0.34f * strength).coerceAtMost(0.55f)), Color.Transparent),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )
    }
}
