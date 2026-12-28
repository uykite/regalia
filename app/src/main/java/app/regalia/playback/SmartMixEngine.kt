package app.regalia.playback

import app.regalia.data.CrossfadeMode
import app.regalia.domain.CamelotKey
import app.regalia.domain.HarmonicOrdering
import app.regalia.domain.HarmonicRelation
import app.regalia.domain.Track
import app.regalia.domain.TrackFeatures
import app.regalia.domain.TrackMixProfile
import app.regalia.domain.mainArtist
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

enum class MixCurve {
    EQUAL_POWER,
    S_CURVE,
    LOG_SMOOTH,
    DJ_CURVE
}

enum class TransitionStyle {
    BEATMATCH_BASS_SWAP,
    HARMONIC_BLEND,
    ECHO_WASHOUT,
    SMOOTH_AMBIENT,
    CLEAN_DROP_IN,
    MANUAL_FADE
}

data class SmartMixPlan(
    val shouldMix: Boolean,
    val fadeMs: Long = 0L,
    val outroTriggerRemainingMs: Long = 0L,
    val introSkipMs: Long = 0L,
    val curve: MixCurve = MixCurve.EQUAL_POWER,
    val bassSwap: Boolean = false,
    val reason: String = "off",
    val style: TransitionStyle = TransitionStyle.MANUAL_FADE,
    val tempoRatioIn: Float = 1f,
    val tempoRampBackMs: Long = 0L,
    val inGainTrim: Float = 1f,
    val vocalCarveDb: Float = 0f,
    val echoDelayMs: Float = 375f,
    val fromBpm: Int = 0,
    val toBpm: Int = 0,
    val fromCamelot: String = "",
    val toCamelot: String = "",
    val beatPhaseOutMs: Long = 0L,
    val beatPhaseInMs: Long = 0L,
    val outBeatPeriodMs: Double = 0.0,
    val beatMatched: Boolean = false
)

data class MixEnvelopeSample(
    val outGain: Float,
    val inGain: Float,
    val outHighPassHz: Float,
    val outLowPassHz: Float,
    val inHighPassHz: Float,
    val outMidScoopDb: Float = 0f,
    val outEchoWet: Float = 0f,
    val outReverbBoost: Float = 0f
)

data class SmartMixState(
    val active: Boolean = false,
    val mode: CrossfadeMode = CrossfadeMode.OFF,
    val progress: Float = 0f,
    val fromTitle: String = "",
    val toTitle: String = "",
    val bassSwap: Boolean = false,
    val armed: Boolean = false,
    val style: TransitionStyle = TransitionStyle.MANUAL_FADE,
    val fromBpm: Int = 0,
    val toBpm: Int = 0,
    val fromCamelot: String = "",
    val toCamelot: String = "",
    val beatMatched: Boolean = false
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

    fun nextBeatAlignedTriggerMs(
        elapsedMs: Long,
        targetRemainingMs: Long,
        durationMs: Long,
        beatPhaseOutMs: Long,
        outBeatPeriodMs: Double
    ): Long {
        if (outBeatPeriodMs !in 250.0..1200.0 || durationMs <= 0L) return targetRemainingMs
        val targetElapsed = (durationMs - targetRemainingMs).coerceAtLeast(0L)
        val offset = ((targetElapsed - beatPhaseOutMs) % outBeatPeriodMs).let {
            if (it < 0.0) it + outBeatPeriodMs else it
        }
        val snappedElapsed = if (offset <= outBeatPeriodMs * 0.5) {
            targetElapsed - offset
        } else {
            targetElapsed + (outBeatPeriodMs - offset)
        }
        val alignedRemaining = (durationMs - snappedElapsed.roundToLong()).coerceIn(1_500L, (durationMs * 0.45).toLong())
        return if (elapsedMs > 0L && abs(alignedRemaining - targetRemainingMs) <= outBeatPeriodMs * 1.1) {
            alignedRemaining
        } else {
            targetRemainingMs
        }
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
        nextIndex: Int,
        currentProfile: TrackMixProfile? = null,
        nextProfile: TrackMixProfile? = null,
        djSession: Boolean = false
    ): SmartMixPlan {
        val effectiveMode = if (djSession && mode == CrossfadeMode.OFF) CrossfadeMode.SMART else mode
        if (effectiveMode == CrossfadeMode.OFF) {
            return SmartMixPlan(shouldMix = false, reason = "off")
        }
        if (currentDurationMs < 14_000L) {
            return SmartMixPlan(shouldMix = false, reason = "track_too_short")
        }
        if (gaplessAlbums && effectiveMode != CrossfadeMode.CLUB_DJ && !djSession &&
            isSameAlbumConsecutive(current, next, shuffleEnabled, currentIndex, nextIndex)
        ) {
            return SmartMixPlan(shouldMix = false, reason = "gapless_album")
        }

        val hasRealOut = currentProfile?.hasRealAudio == true
        val hasRealIn = nextProfile?.hasRealAudio == true

        val outroSilenceMs = when {
            effectiveMode == CrossfadeMode.MANUAL -> 0L
            hasRealOut -> 0L // Real cueOutMs already accounts for trailing silence & outro fade
            else -> detectOutroSilenceMs(currentBars, currentDurationMs)
        }
        val introSkipMs = when {
            effectiveMode == CrossfadeMode.MANUAL -> 0L
            hasRealIn -> nextProfile.cueInMs.coerceIn(0L, if (nextDurationMs > 0L) nextDurationMs / 5L else 12_000L)
            else -> {
                val rawIntro = detectIntroSkipMs(nextBars, nextDurationMs)
                if (nextDurationMs > 0L) rawIntro.coerceAtMost((nextDurationMs / 6L).coerceAtLeast(0L)) else rawIntro
            }
        }

        // Resolve BPMs (real audio takes priority when confident)
        val bpm1 = when {
            currentProfile != null && currentProfile.bpm in 45f..220f && currentProfile.bpmConfidence >= 0.28f -> currentProfile.bpm
            currentFeatures?.bpm in 60..210 -> currentFeatures!!.bpm.toFloat()
            currentProfile != null && currentProfile.bpm in 45f..220f -> currentProfile.bpm
            else -> 0f
        }
        val bpm2 = when {
            nextProfile != null && nextProfile.bpm in 45f..220f && nextProfile.bpmConfidence >= 0.28f -> nextProfile.bpm
            nextFeatures?.bpm in 60..210 -> nextFeatures!!.bpm.toFloat()
            nextProfile != null && nextProfile.bpm in 45f..220f -> nextProfile.bpm
            else -> 0f
        }
        val bpmConf1 = if (currentProfile != null && currentProfile.hasRealAudio) currentProfile.bpmConfidence else if (bpm1 > 0f) 0.35f else 0f
        val bpmConf2 = if (nextProfile != null && nextProfile.hasRealAudio) nextProfile.bpmConfidence else if (bpm2 > 0f) 0.35f else 0f
        val avgBpm = when {
            bpm1 > 0f && bpm2 > 0f -> ((bpm1 + bpm2) / 2.0)
            bpm1 > 0f -> bpm1.toDouble()
            bpm2 > 0f -> bpm2.toDouble()
            else -> null
        }
        val outBeatPeriodMs = if (bpm1 in 45f..220f) 60_000.0 / bpm1.toDouble() else (avgBpm?.let { 60_000.0 / it } ?: 0.0)

        // Loudness matching trim
        val inGainTrim = if (
            currentProfile != null && nextProfile != null &&
            currentProfile.loudnessRmsDb > -90f && nextProfile.loudnessRmsDb > -90f
        ) {
            val deltaDb = (currentProfile.loudnessRmsDb - nextProfile.loudnessRmsDb).coerceIn(-6f, 6f)
            10f.pow(deltaDb / 20f).coerceIn(0.55f, 1.80f)
        } else 1f

        // Camelot harmonic relation
        val key1 = currentProfile?.camelot?.let(CamelotKey::parse)
        val key2 = nextProfile?.camelot?.let(CamelotKey::parse)
        val harmonicRel = if (key1 != null && key2 != null) key1.relationTo(key2) else HarmonicRelation.UNKNOWN

        // Energy resolution
        val e1 = currentProfile?.outroEnergy?.takeIf { it in 0f..1f } ?: currentFeatures?.energy?.takeIf { it >= 0f }
        val e2 = nextProfile?.introEnergy?.takeIf { it in 0f..1f } ?: nextFeatures?.energy?.takeIf { it >= 0f }
        val avgE = when {
            e1 != null && e2 != null -> (e1 + e2) * 0.5f
            e1 != null -> e1
            e2 != null -> e2
            else -> 0.5f
        }

        // Vocal overlap protection
        val vocalCarveDb = if (
            (currentProfile?.outroVocalRatio ?: 0f) >= 0.48f &&
            (nextProfile?.introVocalRatio ?: 0f) >= 0.48f
        ) -6.5f else 0f

        // Beatmatch ratio calculation (requires real analyzed beat grids on both tracks)
        val maxStretch = if (effectiveMode == CrossfadeMode.CLUB_DJ) 0.12f else 0.10f
        val bpmRatioRaw = HarmonicOrdering.effectiveBpmRatio(bpm1, bpm2)
        val beatMatched = hasRealOut && hasRealIn &&
            (effectiveMode == CrossfadeMode.SMART || effectiveMode == CrossfadeMode.CLUB_DJ) &&
            bpmRatioRaw != null && bpmConf1 >= 0.25f && bpmConf2 >= 0.25f &&
            abs(bpmRatioRaw - 1f) <= maxStretch
        val tempoRatioIn = if (beatMatched) bpmRatioRaw.coerceIn(1f - maxStretch, 1f + maxStretch) else 1f
        val tempoRampBackMs = if (beatMatched && outBeatPeriodMs > 0.0) {
            (outBeatPeriodMs * 6.0).roundToLong().coerceIn(2_000L, 4_500L)
        } else 0L

        val echoDelayMs = if (outBeatPeriodMs in 260.0..950.0) {
            (outBeatPeriodMs * 0.75).toFloat().coerceIn(220f, 520f)
        } else 375f

        val fadeMs: Long
        val curve: MixCurve
        val bassSwap: Boolean
        val style: TransitionStyle
        val reason: String

        when (effectiveMode) {
            CrossfadeMode.OFF -> return SmartMixPlan(shouldMix = false, reason = "off")
            CrossfadeMode.MANUAL -> {
                fadeMs = (manualSec.coerceIn(1, 12) * 1000L)
                    .coerceAtMost((currentDurationMs / 2L).coerceAtLeast(1_000L))
                curve = MixCurve.EQUAL_POWER
                bassSwap = false
                style = TransitionStyle.MANUAL_FADE
                reason = "manual"
            }
            CrossfadeMode.SMOOTH -> {
                fadeMs = 8_000L.coerceAtMost(min(10_000L, currentDurationMs / 4L))
                curve = MixCurve.S_CURVE
                bassSwap = false
                style = TransitionStyle.SMOOTH_AMBIENT
                reason = "smooth"
            }
            CrossfadeMode.CLUB_DJ -> {
                val bpmIncompatible = bpmRatioRaw != null && bpmConf1 >= 0.35f && bpmConf2 >= 0.35f && abs(bpmRatioRaw - 1f) > 0.14f
                if (bpmIncompatible) {
                    fadeMs = 4_800L
                    curve = MixCurve.DJ_CURVE
                    bassSwap = false
                    style = TransitionStyle.ECHO_WASHOUT
                    reason = "club_echo_washout"
                } else {
                    fadeMs = if (avgBpm != null && avgBpm in 70.0..180.0) {
                        val beatMs = 60_000.0 / avgBpm
                        val beats16 = beatMs * 16.0
                        val beats8 = beatMs * 8.0
                        val target = if (beats16 <= 9_200.0) beats16 else beats8
                        target.roundToLong().coerceIn(4_500L, 9_200L)
                    } else {
                        6_500L
                    }.coerceAtMost((currentDurationMs * 0.35).toLong().coerceAtLeast(2_000L))
                    curve = MixCurve.DJ_CURVE
                    bassSwap = true
                    style = TransitionStyle.BEATMATCH_BASS_SWAP
                    reason = if (beatMatched) "club_beatmatch" else "club_dj"
                }
            }
            CrossfadeMode.SMART -> {
                val highEnergy = (e1 != null && e2 != null && e1 >= 0.62f && e2 >= 0.62f) ||
                    (avgBpm != null && avgBpm >= 115.0 && (e1 == null || e1 >= 0.50f) && (e2 == null || e2 >= 0.50f))
                val bothCalm = (e1 != null && e2 != null && e1 <= 0.42f && e2 <= 0.42f)
                val bpmClash = bpmRatioRaw != null && bpmConf1 >= 0.35f && bpmConf2 >= 0.35f && abs(bpmRatioRaw - 1f) > 0.12f
                val keyClash = harmonicRel == HarmonicRelation.CLASH && avgE >= 0.58f
                val beatless = hasRealOut && hasRealIn && bpmConf1 < 0.25f && bpmConf2 < 0.25f

                when {
                    beatMatched && (avgE >= 0.45f || highEnergy) && harmonicRel != HarmonicRelation.CLASH -> {
                        val beatMs = outBeatPeriodMs.takeIf { it > 0.0 } ?: 500.0
                        val beats = if (beatMs * 16.0 <= 8_800.0) 16.0 else 8.0
                        fadeMs = (beatMs * beats).roundToLong().coerceIn(3_800L, 8_800L)
                        curve = MixCurve.DJ_CURVE
                        bassSwap = true
                        style = TransitionStyle.BEATMATCH_BASS_SWAP
                        reason = "pro_beatmatch"
                    }
                    (bpmClash || keyClash) && hasRealOut && hasRealIn -> {
                        fadeMs = 4_800L
                        curve = MixCurve.EQUAL_POWER
                        bassSwap = false
                        style = TransitionStyle.ECHO_WASHOUT
                        reason = "pro_echo_washout"
                    }
                    harmonicRel in setOf(HarmonicRelation.PERFECT, HarmonicRelation.RELATIVE, HarmonicRelation.NEIGHBOR) &&
                        !highEnergy && !bothCalm -> {
                        fadeMs = if (outBeatPeriodMs > 0.0) {
                            (outBeatPeriodMs * 12.0).roundToLong().coerceIn(5_800L, 8_400L)
                        } else 6_800L
                        curve = MixCurve.S_CURVE
                        bassSwap = avgE >= 0.52f
                        style = TransitionStyle.HARMONIC_BLEND
                        reason = "pro_harmonic"
                    }
                    highEnergy -> {
                        fadeMs = if (avgBpm != null && avgBpm in 90.0..180.0) {
                            ((60_000.0 / avgBpm) * 8.0).roundToLong().coerceIn(3_600L, 5_200L)
                        } else {
                            4_200L
                        }
                        curve = MixCurve.EQUAL_POWER
                        bassSwap = true
                        style = TransitionStyle.BEATMATCH_BASS_SWAP
                        reason = "smart_energy"
                    }
                    bothCalm || beatless -> {
                        fadeMs = (9_000L - ((avgE / 0.42f).coerceIn(0f, 1f) * 2_000f).roundToLong()).coerceIn(6_800L, 9_200L)
                        curve = MixCurve.S_CURVE
                        bassSwap = false
                        style = TransitionStyle.SMOOTH_AMBIENT
                        reason = "smart_calm"
                    }
                    else -> {
                        fadeMs = 5_200L
                        curve = MixCurve.LOG_SMOOTH
                        bassSwap = (e1 ?: 0f) >= 0.55f && (e2 ?: 0f) >= 0.55f
                        style = if (bassSwap) TransitionStyle.HARMONIC_BLEND else TransitionStyle.SMOOTH_AMBIENT
                        reason = "smart_balanced"
                    }
                }
            }
        }

        val cappedFadeMs = fadeMs.coerceIn(900L, (currentDurationMs * 0.45).toLong().coerceAtLeast(1_000L))
        val rawTriggerRemainingMs = if (hasRealOut && effectiveMode != CrossfadeMode.MANUAL) {
            val cueRemaining = (currentDurationMs - currentProfile.cueOutMs).coerceAtLeast(2_500L)
            max(cappedFadeMs, cueRemaining).coerceAtMost((currentDurationMs * 0.42).toLong().coerceAtLeast(cappedFadeMs))
        } else {
            (cappedFadeMs + outroSilenceMs)
                .coerceAtMost((currentDurationMs * 0.45).toLong().coerceAtLeast(cappedFadeMs))
        }

        val alignedTriggerMs = if (hasRealOut && currentProfile.bpmConfidence >= 0.28f && effectiveMode != CrossfadeMode.MANUAL) {
            nextBeatAlignedTriggerMs(
                elapsedMs = 0L,
                targetRemainingMs = rawTriggerRemainingMs,
                durationMs = currentDurationMs,
                beatPhaseOutMs = currentProfile.beatPhaseMs,
                outBeatPeriodMs = outBeatPeriodMs
            )
        } else rawTriggerRemainingMs

        return SmartMixPlan(
            shouldMix = true,
            fadeMs = cappedFadeMs,
            outroTriggerRemainingMs = alignedTriggerMs,
            introSkipMs = introSkipMs,
            curve = curve,
            bassSwap = bassSwap,
            reason = reason,
            style = style,
            tempoRatioIn = tempoRatioIn,
            tempoRampBackMs = tempoRampBackMs,
            inGainTrim = inGainTrim,
            vocalCarveDb = vocalCarveDb,
            echoDelayMs = echoDelayMs,
            fromBpm = if (bpm1 > 0f) bpm1.roundToInt() else 0,
            toBpm = if (bpm2 > 0f) bpm2.roundToInt() else 0,
            fromCamelot = key1?.toString().orEmpty(),
            toCamelot = key2?.toString().orEmpty(),
            beatPhaseOutMs = currentProfile?.beatPhaseMs ?: 0L,
            beatPhaseInMs = nextProfile?.beatPhaseMs ?: 0L,
            outBeatPeriodMs = outBeatPeriodMs,
            beatMatched = beatMatched
        )
    }

    fun sampleProEnvelope(progress: Float, plan: SmartMixPlan): MixEnvelopeSample {
        val p = progress.coerceIn(0f, 1f)
        return when (plan.style) {
            TransitionStyle.ECHO_WASHOUT -> {
                val outGain = if (p <= 0.35f) {
                    1f - (p / 0.35f) * 0.25f
                } else {
                    val t = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f)
                    0.75f * (1f - t * t * (3f - 2f * t))
                }.coerceIn(0f, 1f)
                val inGain = if (p < 0.44f) {
                    0f
                } else if (p <= 0.66f) {
                    val t = ((p - 0.44f) / 0.22f).coerceIn(0f, 1f)
                    t * t * (3f - 2f * t)
                } else 1f
                val outHp = if (p >= 0.12f) {
                    val t = ((p - 0.12f) / 0.72f).coerceIn(0f, 1f)
                    60f + (650f - 60f) * t
                } else 0f
                val echoWet = when {
                    p < 0.10f -> 0f
                    p <= 0.58f -> ((p - 0.10f) / 0.48f) * 0.52f
                    else -> 0.52f * (1f - ((p - 0.58f) / 0.42f).coerceIn(0f, 1f) * 0.45f)
                }.coerceIn(0f, 0.60f)
                val reverbBoost = when {
                    p < 0.15f -> 0f
                    p <= 0.60f -> ((p - 0.15f) / 0.45f) * 0.32f
                    else -> 0.32f * (1f - ((p - 0.60f) / 0.40f).coerceIn(0f, 1f) * 0.5f)
                }.coerceIn(0f, 0.40f)
                MixEnvelopeSample(
                    outGain = outGain,
                    inGain = inGain,
                    outHighPassHz = outHp,
                    outLowPassHz = 0f,
                    inHighPassHz = 0f,
                    outMidScoopDb = plan.vocalCarveDb * sin(p * PI).toFloat(),
                    outEchoWet = echoWet,
                    outReverbBoost = reverbBoost
                )
            }
            TransitionStyle.CLEAN_DROP_IN -> {
                val outGain = (1f - p * p).coerceIn(0f, 1f)
                val inGain = if (p < 0.25f) 0f else ((p - 0.25f) / 0.75f).pow(0.55f).coerceIn(0f, 1f)
                MixEnvelopeSample(
                    outGain = outGain,
                    inGain = inGain,
                    outHighPassHz = if (p > 0.3f) 140f else 0f,
                    outLowPassHz = 0f,
                    inHighPassHz = 0f
                )
            }
            else -> {
                val base = sampleEnvelope(p, plan.curve, plan.bassSwap)
                val scoop = if (plan.vocalCarveDb < -0.1f && p in 0.15f..0.88f) {
                    val t = ((p - 0.15f) / 0.73f).coerceIn(0f, 1f)
                    plan.vocalCarveDb * sin(t * PI).toFloat()
                } else 0f
                base.copy(outMidScoopDb = scoop)
            }
        }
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
        val outHighPassHz = when {
            p < 0.18f -> 0f
            p <= 0.68f -> {
                val t = (p - 0.18f) / 0.50f
                25f + (270f - 25f) * t
            }
            else -> 270f
        }
        val outLowPassHz = if (p >= 0.60f) {
            val t = ((p - 0.60f) / 0.40f).coerceIn(0f, 1f)
            18_000f + (5_500f - 18_000f) * t
        } else {
            0f
        }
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
