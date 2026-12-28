package app.regalia.playback

import app.regalia.data.CrossfadeMode
import app.regalia.domain.Track
import app.regalia.domain.TrackFeatures
import app.regalia.domain.mainArtist
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

enum class MixCurve {
    EQUAL_POWER,
    S_CURVE,
    LOG_SMOOTH,
    DJ_CURVE
}

data class SmartMixPlan(
    val shouldMix: Boolean,
    val fadeMs: Long = 0L,
    val outroTriggerRemainingMs: Long = 0L,
    val introSkipMs: Long = 0L,
    val curve: MixCurve = MixCurve.EQUAL_POWER,
    val bassSwap: Boolean = false,
    val reason: String = "off"
)

data class MixEnvelopeSample(
    val outGain: Float,
    val inGain: Float,
    val outHighPassHz: Float,
    val outLowPassHz: Float,
    val inHighPassHz: Float
)

data class SmartMixState(
    val active: Boolean = false,
    val mode: CrossfadeMode = CrossfadeMode.OFF,
    val progress: Float = 0f,
    val fromTitle: String = "",
    val toTitle: String = "",
    val bassSwap: Boolean = false
)

object SmartMixEngine {

    fun isSameAlbumConsecutive(
        current: Track,
        next: Track,
        shuffleEnabled: Boolean,
        currentIndex: Int,
        nextIndex: Int
    ): Boolean {
        if (shuffleEnabled) return false
        if (nextIndex != currentIndex + 1) return false
        val albumA = current.album.trim()
        val albumB = next.album.trim()
        if (albumA.isEmpty() || albumB.isEmpty()) return false
        if (!albumA.equals(albumB, ignoreCase = true)) return false
        val artistA = mainArtist(current.artist).ifBlank { current.artist.trim().lowercase() }
        val artistB = mainArtist(next.artist).ifBlank { next.artist.trim().lowercase() }
        return artistA.isNotEmpty() && artistA.equals(artistB, ignoreCase = true)
    }

    fun detectOutroSilenceMs(bars: List<Float>, durationMs: Long): Long {
        if (bars.size < 8 || durationMs < 20_000L) return 0L
        val sorted = bars.map { it.coerceAtLeast(0f) }.sorted()
        val p90 = sorted[((sorted.size - 1) * 0.9f).toInt().coerceIn(0, sorted.lastIndex)]
        if (p90 <= 0.05f) return 0L
        val threshold = p90 * 0.14f
        val maxScanBars = max(1, (bars.size * 0.28f).toInt())
        var quietBars = 0
        for (i in bars.lastIndex downTo (bars.size - maxScanBars).coerceAtLeast(0)) {
            if (bars[i] <= threshold) {
                quietBars++
            } else {
                break
            }
        }
        if (quietBars == 0) return 0L
        val msPerBar = durationMs.toDouble() / bars.size.toDouble()
        val rawMs = (quietBars * msPerBar).roundToLong()
        val cap = min(18_000L, durationMs / 4L)
        return rawMs.coerceIn(0L, cap)
    }

    fun detectIntroSkipMs(bars: List<Float>, durationMs: Long): Long {
        if (bars.size < 8 || durationMs < 15_000L) return 0L
        val sorted = bars.map { it.coerceAtLeast(0f) }.sorted()
        val p90 = sorted[((sorted.size - 1) * 0.9f).toInt().coerceIn(0, sorted.lastIndex)]
        if (p90 <= 0.05f) return 0L
        val threshold = p90 * 0.08f
        val maxScanBars = max(1, (bars.size * 0.12f).toInt())
        var quietBars = 0
        for (i in 0 until maxScanBars.coerceAtMost(bars.size)) {
            if (bars[i] <= threshold) {
                quietBars++
            } else {
                break
            }
        }
        if (quietBars == 0) return 0L
        val msPerBar = durationMs.toDouble() / bars.size.toDouble()
        val rawMs = (quietBars * msPerBar).roundToLong() - 150L
        return rawMs.coerceIn(0L, 4_500L)
    }

    fun planTransition(
        mode: CrossfadeMode,
        manualSec: Int,
        gaplessAlbums: Boolean,
        current: Track,
        next: Track,
        currentFeatures: TrackFeatures?,
        nextFeatures: TrackFeatures?,
        currentDurationMs: Long,
        nextDurationMs: Long,
        currentBars: List<Float>,
        nextBars: List<Float>,
        shuffleEnabled: Boolean,
        currentIndex: Int,
        nextIndex: Int
    ): SmartMixPlan {
        if (mode == CrossfadeMode.OFF) {
            return SmartMixPlan(shouldMix = false, reason = "off")
        }
        if (currentDurationMs < 14_000L) {
            return SmartMixPlan(shouldMix = false, reason = "track_too_short")
        }
        if (gaplessAlbums && mode != CrossfadeMode.CLUB_DJ &&
            isSameAlbumConsecutive(current, next, shuffleEnabled, currentIndex, nextIndex)
        ) {
            return SmartMixPlan(shouldMix = false, reason = "gapless_album")
        }

        val outroSilenceMs = if (mode == CrossfadeMode.MANUAL) 0L else detectOutroSilenceMs(currentBars, currentDurationMs)
        val introSkipMs = if (mode == CrossfadeMode.MANUAL) 0L else {
            val rawIntro = detectIntroSkipMs(nextBars, nextDurationMs)
            if (nextDurationMs > 0L) rawIntro.coerceAtMost((nextDurationMs / 6L).coerceAtLeast(0L)) else rawIntro
        }

        val e1 = currentFeatures?.energy?.takeIf { it >= 0f }
        val e2 = nextFeatures?.energy?.takeIf { it >= 0f }
        val b1 = currentFeatures?.bpm?.takeIf { it in 60..210 }
        val b2 = nextFeatures?.bpm?.takeIf { it in 60..210 }
        val avgBpm = when {
            b1 != null && b2 != null -> (b1 + b2) / 2.0
            b1 != null -> b1.toDouble()
            b2 != null -> b2.toDouble()
            else -> null
        }

        val fadeMs: Long
        val curve: MixCurve
        val bassSwap: Boolean
        val reason: String

        when (mode) {
            CrossfadeMode.OFF -> return SmartMixPlan(shouldMix = false, reason = "off")
            CrossfadeMode.MANUAL -> {
                fadeMs = (manualSec.coerceIn(1, 12) * 1000L)
                    .coerceAtMost((currentDurationMs / 2L).coerceAtLeast(1000L))
                curve = MixCurve.EQUAL_POWER
                bassSwap = false
                reason = "manual"
            }
            CrossfadeMode.SMOOTH -> {
                fadeMs = 8_000L.coerceAtMost(min(10_000L, currentDurationMs / 4L))
                curve = MixCurve.S_CURVE
                bassSwap = false
                reason = "smooth"
            }
            CrossfadeMode.CLUB_DJ -> {
                fadeMs = if (avgBpm != null && avgBpm in 70.0..180.0) {
                    val beatMs = 60_000.0 / avgBpm
                    val beats16 = beatMs * 16.0
                    val beats8 = beatMs * 8.0
                    val target = if (beats16 <= 8_500.0) beats16 else beats8
                    target.roundToLong().coerceIn(5_000L, 8_500L)
                } else {
                    6_500L
                }.coerceAtMost((currentDurationMs * 0.35).toLong().coerceAtLeast(2_000L))
                curve = MixCurve.DJ_CURVE
                bassSwap = true
                reason = "club_dj"
            }
            CrossfadeMode.SMART -> {
                val highEnergy = (e1 != null && e2 != null && e1 >= 0.62f && e2 >= 0.62f) ||
                    (avgBpm != null && avgBpm >= 115.0 && (e1 == null || e1 >= 0.50f) && (e2 == null || e2 >= 0.50f))
                val bothCalm = (e1 != null && e2 != null && e1 <= 0.42f && e2 <= 0.42f)
                when {
                    highEnergy -> {
                        fadeMs = if (avgBpm != null && avgBpm in 90.0..180.0) {
                            ((60_000.0 / avgBpm) * 8.0).roundToLong().coerceIn(3_600L, 5_200L)
                        } else {
                            4_200L
                        }
                        curve = MixCurve.EQUAL_POWER
                        bassSwap = true
                        reason = "smart_energy"
                    }
                    bothCalm -> {
                        val avgE = (e1 + e2) * 0.5f
                        fadeMs = (9_000L - (avgE / 0.42f * 2_200f).roundToLong()).coerceIn(6_800L, 9_000L)
                        curve = MixCurve.S_CURVE
                        bassSwap = false
                        reason = "smart_calm"
                    }
                    else -> {
                        fadeMs = 5_200L
                        curve = MixCurve.LOG_SMOOTH
                        bassSwap = (e1 ?: 0f) >= 0.55f && (e2 ?: 0f) >= 0.55f
                        reason = "smart_balanced"
                    }
                }
            }
        }

        val cappedFadeMs = fadeMs.coerceIn(1_000L, (currentDurationMs * 0.45).toLong().coerceAtLeast(1_000L))
        val outroTriggerRemainingMs = (cappedFadeMs + outroSilenceMs)
            .coerceAtMost((currentDurationMs * 0.45).toLong().coerceAtLeast(cappedFadeMs))

        return SmartMixPlan(
            shouldMix = true,
            fadeMs = cappedFadeMs,
            outroTriggerRemainingMs = outroTriggerRemainingMs,
            introSkipMs = introSkipMs,
            curve = curve,
            bassSwap = bassSwap,
            reason = reason
        )
    }

    fun sampleEnvelope(
        progress: Float,
        curve: MixCurve,
        bassSwap: Boolean
    ): MixEnvelopeSample {
        val p = progress.coerceIn(0f, 1f)
        val outGain: Float
        val inGain: Float

        when (curve) {
            MixCurve.EQUAL_POWER -> {
                val angle = p * (PI / 2.0)
                outGain = cos(angle).toFloat().coerceIn(0f, 1f)
                inGain = sin(angle).toFloat().coerceIn(0f, 1f)
            }
            MixCurve.S_CURVE -> {
                val s = p * p * (3f - 2f * p)
                val angle = s * (PI / 2.0)
                outGain = cos(angle).toFloat().coerceIn(0f, 1f)
                inGain = sin(angle).toFloat().coerceIn(0f, 1f)
            }
            MixCurve.LOG_SMOOTH -> {
                outGain = (1f - p).coerceAtLeast(0f).pow(0.75f).coerceIn(0f, 1f)
                inGain = p.coerceAtLeast(0f).pow(0.65f).coerceIn(0f, 1f)
            }
            MixCurve.DJ_CURVE -> {
                outGain = if (p <= 0.45f) {
                    1f - (p / 0.45f) * 0.05f
                } else {
                    val t = ((p - 0.45f) / 0.55f).coerceIn(0f, 1f)
                    val s = t * t * (3f - 2f * t)
                    0.95f * (1f - s)
                }.coerceIn(0f, 1f)
                inGain = if (p <= 0.55f) {
                    val t = (p / 0.55f).coerceIn(0f, 1f)
                    val s = t * t * (3f - 2f * t)
                    0.95f * s
                } else {
                    val t = ((p - 0.55f) / 0.45f).coerceIn(0f, 1f)
                    0.95f + 0.05f * t
                }.coerceIn(0f, 1f)
            }
        }

        if (!bassSwap) {
            return MixEnvelopeSample(
                outGain = outGain,
                inGain = inGain,
                outHighPassHz = 0f,
                outLowPassHz = 0f,
                inHighPassHz = 0f
            )
        }

        // DJ Bass-Swap sculpting:
        // Outgoing HPF sweeps 25Hz -> 270Hz across [0.18..0.68] and stays up to finish exit cleanly
        val outHighPassHz = when {
            p < 0.18f -> 0f
            p <= 0.68f -> {
                val t = (p - 0.18f) / 0.50f
                25f + (270f - 25f) * t
            }
            else -> 270f
        }
        // Outgoing LPF gently rolls 18000Hz -> 5500Hz across [0.60..1.0]
        val outLowPassHz = if (p >= 0.60f) {
            val t = ((p - 0.60f) / 0.40f).coerceIn(0f, 1f)
            18_000f + (5_500f - 18_000f) * t
        } else {
            0f
        }
        // Incoming HPF sweeps 260Hz -> 22Hz across [0.0..0.52], bypassed after 0.55
        val inHighPassHz = when {
            p >= 0.55f -> 0f
            p <= 0.52f -> {
                val t = (p / 0.52f).coerceIn(0f, 1f)
                260f + (22f - 260f) * t
            }
            else -> 22f
        }

        return MixEnvelopeSample(
            outGain = outGain,
            inGain = inGain,
            outHighPassHz = outHighPassHz,
            outLowPassHz = outLowPassHz,
            inHighPassHz = inHighPassHz
        )
    }
}
