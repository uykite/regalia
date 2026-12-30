@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.regalia.data.LibraryStore
import app.regalia.domain.CamelotKey
import app.regalia.domain.Track
import app.regalia.domain.TrackMixProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure JVM audio DSP analyzer for intro/outro PCM windows.
 * Extracts BPM, confidence, beat phase, Camelot key, loudness, cue points, vocal ratio, and envelopes.
 */
object PcmMixAnalyzer {

    private const val FFT_SIZE = 512
    private const val HALF_FFT = FFT_SIZE / 2
    private const val HOP = 256
    private const val LN10 = 2.3025851f

    private val hann = FloatArray(FFT_SIZE) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (FFT_SIZE - 1))).toFloat()
    }

    private val bitRev = IntArray(FFT_SIZE) { i ->
        var x = i
        var r = 0
        repeat(9) {
            r = (r shl 1) or (x and 1)
            x = x ushr 1
        }
        r
    }

    // Krumhansl-Schmuckler tonal profiles (C, C#, D, Eb, E, F, F#, G, Ab, A, Bb, B)
    private val ksMajor = floatArrayOf(
        6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f,
        2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f
    )
    private val ksMinor = floatArrayOf(
        6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f,
        2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f
    )

    private data class WindowFeatures(
        val onset: FloatArray,
        val frameMs: Double,
        val rmsWindows: FloatArray,
        val rmsWindowMs: Long,
        val chroma: FloatArray,
        val vocalRatio: Float,
        val meanEnergy: Float,
        val peakRms: Float
    )

    fun analyzeWindows(
        trackId: String,
        introPcm: ShortArray,
        introStartMs: Long,
        outroPcm: ShortArray,
        outroStartMs: Long,
        sampleRate: Int,
        durationMs: Long,
        metadataBpmHint: Int = 0
    ): TrackMixProfile {
        if (sampleRate <= 0 || (introPcm.size < FFT_SIZE && outroPcm.size < FFT_SIZE)) {
            return TrackMixProfile(trackId = trackId)
        }

        // Downsample 2x if sample rate is high to keep CPU fast (~15-25ms total)
        val effectiveRate: Int
        val intro: ShortArray
        val outro: ShortArray
        if (sampleRate > 32_000) {
            effectiveRate = sampleRate / 2
            intro = downsample2x(introPcm)
            outro = downsample2x(outroPcm)
        } else {
            effectiveRate = sampleRate
            intro = introPcm
            outro = outroPcm
        }

        val introFeat = if (intro.size >= FFT_SIZE) extractWindowFeatures(intro, effectiveRate, rmsWinMs = 100L) else null
        val outroFeat = if (outro.size >= FFT_SIZE) extractWindowFeatures(outro, effectiveRate, rmsWinMs = 200L) else null

        if (introFeat == null && outroFeat == null) {
            return TrackMixProfile(trackId = trackId)
        }

        // Combine chroma for robust key detection
        val combinedChroma = FloatArray(12)
        introFeat?.chroma?.let { c -> for (i in 0 until 12) combinedChroma[i] += c[i] }
        outroFeat?.chroma?.let { c -> for (i in 0 until 12) combinedChroma[i] += c[i] }
        val (camelot, keyConf) = detectCamelotKey(combinedChroma)

        // Estimate BPM from both windows using weighted autocorrelation / comb filter
        val primaryOnsetFeat = when {
            outroFeat != null && introFeat != null -> if (outroFeat.onset.size >= introFeat.onset.size) outroFeat else introFeat
            outroFeat != null -> outroFeat
            else -> introFeat!!
        }
        val (bpmIntro, confIntro) = introFeat?.let { estimateBpm(it.onset, it.frameMs, metadataBpmHint) } ?: (0f to 0f)
        val (bpmOutro, confOutro) = outroFeat?.let { estimateBpm(it.onset, it.frameMs, metadataBpmHint) } ?: (0f to 0f)

        val (rawBpm, bpmConf) = when {
            bpmOutro > 0f && bpmIntro > 0f -> {
                val close = abs(bpmOutro - bpmIntro) <= 2.5f
                if (close) {
                    val w1 = confOutro.coerceAtLeast(0.05f)
                    val w2 = confIntro.coerceAtLeast(0.05f)
                    ((bpmOutro * w1 + bpmIntro * w2) / (w1 + w2)) to max(confOutro, confIntro)
                } else if (confOutro >= confIntro) {
                    bpmOutro to confOutro
                } else {
                    bpmIntro to confIntro
                }
            }
            bpmOutro > 0f -> bpmOutro to confOutro
            bpmIntro > 0f -> bpmIntro to confIntro
            else -> 0f to 0f
        }

        val finalBpm = disambiguateOctave(rawBpm, metadataBpmHint)
        val beatPeriodMs = if (finalBpm in 45f..220f) 60_000.0 / finalBpm.toDouble() else 0.0

        // Beat phase on outro timeline (or intro if outro missing)
        val beatPhaseMs = when {
            outroFeat != null && beatPeriodMs > 0.0 -> {
                val phaseLocal = detectBeatPhaseMs(outroFeat.onset, outroFeat.frameMs, beatPeriodMs)
                val absPhase = outroStartMs + phaseLocal
                ((absPhase % beatPeriodMs).let { if (it < 0) it + beatPeriodMs else it }).roundToLong()
            }
            introFeat != null && beatPeriodMs > 0.0 -> {
                val phaseLocal = detectBeatPhaseMs(introFeat.onset, introFeat.frameMs, beatPeriodMs)
                val absPhase = introStartMs + phaseLocal
                ((absPhase % beatPeriodMs).let { if (it < 0) it + beatPeriodMs else it }).roundToLong()
            }
            else -> 0L
        }

        // Perceived RMS loudness across active windows (> -45 dBFS)
        val loudnessDb = computeLoudnessRmsDb(introFeat?.rmsWindows, outroFeat?.rmsWindows)

        // Cue-in (intro silence trim + beat snap)
        val cueInMs = if (introFeat != null) {
            detectCueInMs(introFeat, introStartMs, durationMs, beatPhaseMs, beatPeriodMs, bpmConf)
        } else 0L

        // Cue-out (outro silence trim + natural fade drop + beat snap)
        val effectiveDur = when {
            durationMs > 0L -> durationMs
            outro.isNotEmpty() -> outroStartMs + (outro.size * 1000L / effectiveRate)
            else -> introStartMs + (intro.size * 1000L / effectiveRate)
        }
        val cueOutMs = if (outroFeat != null && effectiveDur > 0L) {
            detectCueOutMs(outroFeat, outroStartMs, effectiveDur, beatPhaseMs, beatPeriodMs, bpmConf)
        } else if (effectiveDur > 6_000L) effectiveDur - 3_500L else 0L

        val introEnv = introFeat?.let { compactEnvelope(it.rmsWindows, 32) }.orEmpty()
        val outroEnv = outroFeat?.let { compactEnvelope(it.rmsWindows, 32) }.orEmpty()

        return TrackMixProfile(
            trackId = trackId,
            bpm = if (finalBpm in 45f..220f) ((finalBpm * 10f).roundToInt() / 10f) else 0f,
            bpmConfidence = bpmConf.coerceIn(0f, 1f),
            beatPhaseMs = beatPhaseMs.coerceAtLeast(0L),
            camelot = camelot,
            keyConfidence = keyConf.coerceIn(0f, 1f),
            cueInMs = cueInMs.coerceAtLeast(0L),
            cueOutMs = cueOutMs.coerceAtLeast(0L),
            loudnessRmsDb = loudnessDb,
            introVocalRatio = introFeat?.vocalRatio?.coerceIn(0f, 1f) ?: 0f,
            outroVocalRatio = outroFeat?.vocalRatio?.coerceIn(0f, 1f) ?: 0f,
            introEnergy = introFeat?.meanEnergy?.coerceIn(0f, 1f) ?: -1f,
            outroEnergy = outroFeat?.meanEnergy?.coerceIn(0f, 1f) ?: -1f,
            outroEnvelope = outroEnv,
            introEnvelope = introEnv,
            analyzedAt = System.currentTimeMillis()
        )
    }

    private fun downsample2x(pcm: ShortArray): ShortArray {
        val outLen = pcm.size / 2
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            out[i] = ((pcm[i * 2].toInt() + pcm[i * 2 + 1].toInt()) / 2).toShort()
        }
        return out
    }

    private fun extractChromaGoertzel(pcm: ShortArray, sampleRate: Int): FloatArray {
        val chroma = FloatArray(12)
        if (sampleRate <= 0 || pcm.size < 1024) return chroma
        val winSize = if (pcm.size >= 4096) 4096 else 1024
        val frameCount = min(8, max(1, pcm.size / winSize))
        val step = if (frameCount <= 1) 0 else (pcm.size - winSize) / (frameCount - 1)
        val invShort = 1f / 32768f
        val hannWin = FloatArray(winSize) { i ->
            (0.5 - 0.5 * cos(2.0 * PI * i / (winSize - 1))).toFloat()
        }
        val midiStart = 48 // C3 (~130.81 Hz)
        val midiEnd = 83   // B5 (~987.77 Hz)
        val coeffs = DoubleArray(midiEnd - midiStart + 1) { idx ->
            val midi = midiStart + idx
            val freq = 440.0 * 2.0.pow((midi - 69) / 12.0)
            2.0 * cos(2.0 * PI * freq / sampleRate.toDouble())
        }
        for (f in 0 until frameCount) {
            val offset = f * step
            for (idx in coeffs.indices) {
                val coeff = coeffs[idx]
                var s1 = 0.0
                var s2 = 0.0
                for (i in 0 until winSize) {
                    val sample = pcm[offset + i] * invShort * hannWin[i]
                    val s0 = sample + coeff * s1 - s2
                    s2 = s1
                    s1 = s0
                }
                val power = max(0.0, s1 * s1 + s2 * s2 - coeff * s1 * s2)
                val mag = sqrt(power).toFloat()
                chroma[(midiStart + idx) % 12] += mag
            }
        }
        return chroma
    }

    private fun extractWindowFeatures(pcm: ShortArray, sampleRate: Int, rmsWinMs: Long): WindowFeatures {
        val frameMs = HOP * 1000.0 / sampleRate.toDouble()
        val frameCount = ((pcm.size - FFT_SIZE) / HOP + 1).coerceAtLeast(1)
        val rawFlux = FloatArray(frameCount)
        val prevMag = FloatArray(HALF_FFT)
        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val mag = FloatArray(HALF_FFT)
        val chroma = extractChromaGoertzel(pcm, sampleRate)

        val binHz = sampleRate.toFloat() / FFT_SIZE.toFloat()
        val kickLo = (40f / binHz).toInt().coerceIn(1, HALF_FFT - 2)
        val kickHi = (220f / binHz).toInt().coerceIn(kickLo + 1, HALF_FFT - 1)
        val snapLo = (2000f / binHz).toInt().coerceIn(1, HALF_FFT - 2)
        val snapHi = min(7000f, sampleRate * 0.48f).let { (it / binHz).toInt().coerceIn(snapLo + 1, HALF_FFT) }
        val vocalLo = (300f / binHz).toInt().coerceIn(1, HALF_FFT - 2)
        val vocalHi = min(3400f, sampleRate * 0.48f).let { (it / binHz).toInt().coerceIn(vocalLo + 1, HALF_FFT) }

        val invShort = 1f / 32768f
        var vocalEnergySum = 0.0
        var totalEnergySum = 0.0

        for (frame in 0 until frameCount) {
            val offset = frame * HOP
            for (i in 0 until FFT_SIZE) {
                val s = if (offset + i < pcm.size) pcm[offset + i] * invShort else 0f
                val bi = bitRev[i]
                real[bi] = s * hann[i]
                imag[bi] = 0f
            }
            fftInPlace(real, imag)

            val scale = 2f / FFT_SIZE
            for (b in 1 until HALF_FFT) {
                val re = real[b]
                val im = imag[b]
                mag[b] = sqrt(re * re + im * im) * scale
            }

            var kickFlux = 0f
            for (b in kickLo until kickHi) {
                val d = mag[b] - prevMag[b]
                if (d > 0f) kickFlux += d
            }
            var snapFlux = 0f
            for (b in snapLo until snapHi) {
                val d = mag[b] - prevMag[b]
                if (d > 0f) snapFlux += d
            }
            rawFlux[frame] = kickFlux * 1.4f + snapFlux * 0.8f

            var vE = 0.0
            var tE = 0.0
            for (b in 1 until HALF_FFT) {
                val e = (mag[b] * mag[b]).toDouble()
                tE += e
                if (b in vocalLo until vocalHi) vE += e
                prevMag[b] = mag[b]
            }
            vocalEnergySum += vE
            totalEnergySum += tE
        }

        // Adaptive local-mean subtraction + half-wave rectification on onset flux
        val onset = FloatArray(frameCount)
        val radius = 8
        for (i in 0 until frameCount) {
            val lo = max(0, i - radius)
            val hi = min(frameCount - 1, i + radius)
            var sum = 0f
            for (j in lo..hi) sum += rawFlux[j]
            val mean = sum / (hi - lo + 1)
            val v = rawFlux[i] - mean * 1.08f
            onset[i] = if (v > 0f) v else 0f
        }

        // RMS windows
        val winSamples = max(1, (sampleRate * rmsWinMs / 1000L).toInt())
        val winCount = max(1, pcm.size / winSamples)
        val rmsWindows = FloatArray(winCount)
        var peakRms = 0f
        var sumRms = 0.0
        for (w in 0 until winCount) {
            val start = w * winSamples
            val end = min(pcm.size, start + winSamples)
            var sq = 0.0
            for (i in start until end) {
                val s = pcm[i] * invShort
                sq += (s * s).toDouble()
            }
            val rms = sqrt(sq / max(1, end - start)).toFloat()
            rmsWindows[w] = rms
            if (rms > peakRms) peakRms = rms
            sumRms += rms
        }

        val meanRms = (sumRms / winCount).toFloat()
        val vocalRatio = if (totalEnergySum > 1e-9) (vocalEnergySum / totalEnergySum).toFloat().coerceIn(0f, 1f) else 0f
        val meanEnergy = (meanRms * 2.4f).coerceIn(0f, 1f)

        return WindowFeatures(
            onset = onset,
            frameMs = frameMs,
            rmsWindows = rmsWindows,
            rmsWindowMs = rmsWinMs,
            chroma = chroma,
            vocalRatio = vocalRatio,
            meanEnergy = meanEnergy,
            peakRms = peakRms
        )
    }

    private fun fftInPlace(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var len = 2
        while (len <= n) {
            val half = len ushr 1
            val angleStep = -2.0 * PI / len
            val wStepR = cos(angleStep).toFloat()
            val wStepI = sin(angleStep).toFloat()
            var start = 0
            while (start < n) {
                var wR = 1f
                var wI = 0f
                for (k in 0 until half) {
                    val even = start + k
                    val odd = even + half
                    val tR = wR * real[odd] - wI * imag[odd]
                    val tI = wR * imag[odd] + wI * real[odd]
                    real[odd] = real[even] - tR
                    imag[odd] = imag[even] - tI
                    real[even] += tR
                    imag[even] += tI
                    val nR = wR * wStepR - wI * wStepI
                    wI = wR * wStepI + wI * wStepR
                    wR = nR
                }
                start += len
            }
            len = len shl 1
        }
    }

    private fun estimateBpm(onset: FloatArray, frameMs: Double, hintBpm: Int): Pair<Float, Float> {
        if (onset.size < 64 || frameMs <= 0.0) return 0f to 0f
        val totalEnergy = onset.sum()
        if (totalEnergy <= 1e-4f) return 0f to 0f

        val minBpm = 68
        val maxBpm = 182
        val maxLag = ((60_000.0 / minBpm) / frameMs).roundToInt().coerceAtMost(onset.size / 2)
        val minLag = ((60_000.0 / maxBpm) / frameMs).roundToInt().coerceAtLeast(4)
        if (maxLag <= minLag) return 0f to 0f

        // Compute normalized autocorrelation up to 2x maxLag for harmonic reinforcement
        val acLen = min(onset.size - 1, maxLag * 2 + 2)
        val ac = FloatArray(acLen + 1)
        for (lag in minLag..acLen) {
            var sum = 0.0
            val count = onset.size - lag
            if (count <= 0) continue
            for (i in 0 until count) {
                sum += (onset[i] * onset[i + lag]).toDouble()
            }
            ac[lag] = (sum / count).toFloat()
        }

        // Zero-lag reference energy
        var ac0 = 0.0
        for (v in onset) ac0 += (v * v).toDouble()
        val norm0 = (ac0 / onset.size).toFloat().coerceAtLeast(1e-8f)

        var bestScore = 0f
        var sumScore = 0.0
        var countBpm = 0
        var bestBpm = 0f
        val scores = FloatArray(maxBpm - minBpm + 1)

        for (bpm in minBpm..maxBpm) {
            val lagF = (60_000.0 / bpm) / frameMs
            val l1 = lagF.roundToInt()
            if (l1 !in minLag..acLen) continue
            var s = sampleAc(ac, lagF) / norm0
            // Multi-harmonic comb reinforcement (2 beats, 0.5 beat, 4 beats)
            if (lagF * 2.0 <= acLen - 1) s += 0.55f * (sampleAc(ac, lagF * 2.0) / norm0)
            if (lagF * 0.5 >= minLag) s += 0.30f * (sampleAc(ac, lagF * 0.5) / norm0)
            if (lagF * 4.0 <= acLen - 1) s += 0.25f * (sampleAc(ac, lagF * 4.0) / norm0)

            // Gentle musical prior favoring common DJ range 90..150 BPM
            val prior = when (bpm) {
                in 95..146 -> 1.06f
                in 82..160 -> 1.02f
                else -> 0.96f
            }
            var finalScore = s * prior
            if (hintBpm in 45..220) {
                val ratio = bpm.toFloat() / hintBpm.toFloat()
                if (abs(ratio - 1f) < 0.05f || abs(ratio - 2f) < 0.06f || abs(ratio - 0.5f) < 0.04f) {
                    finalScore *= 1.12f
                }
            }
            scores[bpm - minBpm] = finalScore
            sumScore += finalScore
            countBpm++
            if (finalScore > bestScore) {
                bestScore = finalScore
                bestBpm = bpm.toFloat()
            }
        }

        if (bestBpm <= 0f || countBpm == 0) return 0f to 0f

        // Quadratic refinement around peak BPM
        val idx = (bestBpm.toInt() - minBpm)
        if (idx in 1 until scores.lastIndex) {
            val y0 = scores[idx - 1]
            val y1 = scores[idx]
            val y2 = scores[idx + 1]
            val denom = (y0 - 2f * y1 + y2)
            if (abs(denom) > 1e-6f) {
                val delta = (0.5f * (y0 - y2) / denom).coerceIn(-0.49f, 0.49f)
                bestBpm += delta
            }
        }

        val meanScore = (sumScore / countBpm).toFloat().coerceAtLeast(1e-6f)
        val peakRatio = bestScore / meanScore
        val confidence = ((peakRatio - 1.15f) / 2.2f).coerceIn(0f, 1f)
        return bestBpm to confidence
    }

    private fun sampleAc(ac: FloatArray, lag: Double): Float {
        val i = lag.toInt()
        if (i < 0 || i + 1 >= ac.size) return 0f
        val frac = (lag - i).toFloat()
        return ac[i] * (1f - frac) + ac[i + 1] * frac
    }

    private fun disambiguateOctave(rawBpm: Float, hintBpm: Int): Float {
        if (rawBpm <= 0f) return 0f
        var bpm = rawBpm
        if (hintBpm in 55..210) {
            val cands = floatArrayOf(bpm, bpm * 2f, bpm * 0.5f)
            val match = cands.filter { it in 55f..210f }.minByOrNull { abs(it - hintBpm) }
            if (match != null && abs(match - hintBpm) / hintBpm <= 0.06f) {
                return match
            }
        }
        while (bpm < 80f && bpm * 2f <= 165f) bpm *= 2f
        while (bpm > 165f && bpm * 0.5f >= 80f) bpm *= 0.5f
        return bpm
    }

    private fun detectBeatPhaseMs(onset: FloatArray, frameMs: Double, beatPeriodMs: Double): Long {
        if (onset.size < 16 || frameMs <= 0.0 || beatPeriodMs <= 0.0) return 0L
        val periodFrames = beatPeriodMs / frameMs
        val maxPhase = periodFrames.roundToInt().coerceIn(2, onset.size)
        var bestPhase = 0
        var bestEnergy = -1.0
        for (phase in 0 until maxPhase) {
            var energy = 0.0
            var step = 0
            while (true) {
                val pos = (phase + step * periodFrames).roundToInt()
                if (pos >= onset.size) break
                val e = onset[pos].toDouble() +
                    (if (pos - 1 >= 0) onset[pos - 1] * 0.45 else 0.0) +
                    (if (pos + 1 < onset.size) onset[pos + 1] * 0.45 else 0.0)
                energy += e
                step++
            }
            if (energy > bestEnergy) {
                bestEnergy = energy
                bestPhase = phase
            }
        }
        return (bestPhase * frameMs).roundToLong().coerceAtLeast(0L)
    }

    private fun detectCamelotKey(rawChroma: FloatArray): Pair<String, Float> {
        var normSq = 0.0
        for (v in rawChroma) normSq += (v * v).toDouble()
        if (normSq < 1e-8) return "" to 0f
        val norm = sqrt(normSq).toFloat()
        val chroma = FloatArray(12) { rawChroma[it] / norm }

        var bestCorr = -2f
        var secondCorr = -2f
        var bestKey = ""

        for (root in 0 until 12) {
            val majCorr = pearsonRotate(chroma, ksMajor, root)
            val minCorr = pearsonRotate(chroma, ksMinor, root)
            if (majCorr > bestCorr) {
                secondCorr = bestCorr
                bestCorr = majCorr
                bestKey = CamelotKey.fromPitchClass(root, isMajor = true).toString()
            } else if (majCorr > secondCorr) {
                secondCorr = majCorr
            }
            if (minCorr > bestCorr) {
                secondCorr = bestCorr
                bestCorr = minCorr
                bestKey = CamelotKey.fromPitchClass(root, isMajor = false).toString()
            } else if (minCorr > secondCorr) {
                secondCorr = minCorr
            }
        }

        val conf = ((bestCorr - secondCorr) * 3.5f).coerceIn(0f, 1f)
        return bestKey to conf
    }

    private fun pearsonRotate(chroma: FloatArray, template: FloatArray, root: Int): Float {
        var meanC = 0f
        var meanT = 0f
        for (i in 0 until 12) {
            meanC += chroma[i]
            meanT += template[i]
        }
        meanC /= 12f
        meanT /= 12f
        var num = 0f
        var denC = 0f
        var denT = 0f
        for (i in 0 until 12) {
            val c = chroma[(i + root) % 12] - meanC
            val t = template[i] - meanT
            num += c * t
            denC += c * c
            denT += t * t
        }
        val den = sqrt((denC * denT).toDouble()).toFloat()
        return if (den > 1e-6f) num / den else 0f
    }

    private fun computeLoudnessRmsDb(introRms: FloatArray?, outroRms: FloatArray?): Float {
        val active = ArrayList<Float>()
        val gate = 10f.pow(-45f / 20f) // -45 dBFS
        introRms?.forEach { if (it >= gate) active.add(it) }
        outroRms?.forEach { if (it >= gate) active.add(it) }
        if (active.isEmpty()) return -99f
        active.sort()
        val p70 = active[((active.size - 1) * 0.70f).toInt().coerceIn(0, active.lastIndex)]
        return (20f * (ln(p70.coerceAtLeast(1e-6f)) / LN10)).coerceIn(-60f, 0f)
    }

    private fun detectCueInMs(
        feat: WindowFeatures,
        introStartMs: Long,
        durationMs: Long,
        beatPhaseMs: Long,
        beatPeriodMs: Double,
        bpmConf: Float
    ): Long {
        val peak = feat.peakRms
        if (peak <= 0.004f) return 0L
        val thresh = max(peak * 0.08f, 10f.pow(-42f / 20f))
        var firstActive = 0
        for (i in feat.rmsWindows.indices) {
            if (feat.rmsWindows[i] >= thresh) {
                firstActive = i
                break
            }
        }
        var cueMs = introStartMs + firstActive * feat.rmsWindowMs
        if (bpmConf >= 0.25f && beatPeriodMs in 250.0..1200.0 && cueMs > 120L) {
            val offset = ((cueMs - beatPhaseMs) % beatPeriodMs).let { if (it < 0) it + beatPeriodMs else it }
            val snapped = if (offset <= beatPeriodMs * 0.5) cueMs - offset else cueMs + (beatPeriodMs - offset)
            if (snapped >= 0.0) cueMs = snapped.roundToLong()
        }
        val cap = if (durationMs > 0L) min(12_000L, durationMs / 5L) else 12_000L
        return cueMs.coerceIn(0L, cap.coerceAtLeast(0L))
    }

    private fun detectCueOutMs(
        feat: WindowFeatures,
        outroStartMs: Long,
        durationMs: Long,
        beatPhaseMs: Long,
        beatPeriodMs: Double,
        bpmConf: Float
    ): Long {
        val windows = feat.rmsWindows
        if (windows.isEmpty()) return (durationMs - 4_000L).coerceAtLeast(0L)
        val peak = feat.peakRms
        if (peak <= 0.004f) return (durationMs - 4_000L).coerceAtLeast(0L)

        // 1. Trim true trailing silence
        val silenceThresh = max(peak * 0.12f, 10f.pow(-38f / 20f))
        var lastActive = windows.lastIndex
        for (i in windows.lastIndex downTo 0) {
            if (windows[i] >= silenceThresh) {
                lastActive = i
                break
            }
        }
        val soundEndMs = outroStartMs + (lastActive + 1) * feat.rmsWindowMs

        // 2. Find active energy reference in first 60% of the outro window
        val refCount = max(1, (windows.size * 0.6f).toInt())
        val refSorted = windows.take(refCount).filter { it >= silenceThresh }.sorted()
        val refRms = if (refSorted.isNotEmpty()) refSorted[refSorted.size / 2] else peak * 0.7f

        // 3. Walk backward from lastActive to find natural outro drop (< 0.65 * refRms)
        val dropThresh = refRms * 0.65f
        var dropStart = lastActive
        for (i in lastActive downTo 0) {
            if (windows[i] <= dropThresh) {
                dropStart = i
            } else {
                break
            }
        }
        val dropMs = outroStartMs + dropStart * feat.rmsWindowMs
        val beatLead = if (bpmConf >= 0.25f && beatPeriodMs > 0.0) {
            (beatPeriodMs * 16.0).roundToLong().coerceIn(7_500L, 12_500L)
        } else {
            8_500L
        }
        var cueMs = if (lastActive - dropStart >= 6 && dropMs < soundEndMs - 1_500L) {
            // Start mix slightly BEFORE the energy drops so both tracks overlap while alive
            dropMs - min(2_000L, beatLead / 4L)
        } else {
            soundEndMs - beatLead
        }

        // Snap to beat grid
        if (bpmConf >= 0.25f && beatPeriodMs in 250.0..1200.0) {
            val offset = ((cueMs - beatPhaseMs) % beatPeriodMs).let { if (it < 0) it + beatPeriodMs else it }
            val snapped = if (offset <= beatPeriodMs * 0.5) cueMs - offset else cueMs + (beatPeriodMs - offset)
            cueMs = snapped.roundToLong()
        }

        val minCue = max(durationMs / 2L, durationMs - 32_000L).coerceAtLeast(0L)
        val maxCue = (durationMs - 4_000L).coerceAtLeast(minCue)
        return cueMs.coerceIn(minCue, maxCue)
    }

    private fun compactEnvelope(rmsWindows: FloatArray, bins: Int): List<Float> {
        if (rmsWindows.isEmpty() || bins <= 0) return emptyList()
        val peak = rmsWindows.maxOrNull()?.takeIf { it > 1e-5f } ?: return List(bins) { 0f }
        return List(bins) { b ->
            val start = (b * rmsWindows.size) / bins
            val end = max(start + 1, ((b + 1) * rmsWindows.size) / bins).coerceAtMost(rmsWindows.size)
            var sum = 0f
            for (i in start until end) sum += rmsWindows[i]
            ((sum / (end - start)) / peak).coerceIn(0f, 1f)
        }
    }
}

/**
 * On-device audio analyzer that decodes bounded intro/outro windows of local, cached,
 * remote progressive, or HLS tracks and caches the resulting TrackMixProfile in Room.
 */
@Singleton
class MixAudioAnalyzer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val audio: AudioStore,
    private val library: LibraryStore,
    private val http: OkHttpClient
) {
    private val memCache = ConcurrentHashMap<String, TrackMixProfile>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<TrackMixProfile?>>()
    private val decodeGate = Semaphore(1)

    fun peek(trackId: String): TrackMixProfile? = memCache[trackId]

    suspend fun getOrAnalyze(
        track: Track,
        durationMs: Long = track.duration,
        metadataBpmHint: Int = 0
    ): TrackMixProfile? {
        memCache[track.id]?.let { return it }

        val stored = withContext(Dispatchers.IO) {
            runCatching { library.dao.mixProfile(track.id)?.toModel() }.getOrNull()
        }
        if (stored != null && stored.hasRealAudio) {
            memCache[track.id] = stored
            return stored
        }
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (powerManager?.isPowerSaveMode == true) return null

        val deferred = CompletableDeferred<TrackMixProfile?>()
        val existing = inFlight.putIfAbsent(track.id, deferred)
        if (existing != null) return existing.await()

        return try {
            val result = decodeGate.withPermit {
                coroutineContext.ensureActive()
                analyzeInternal(track, durationMs, metadataBpmHint)
            }
            if (result != null && result.hasRealAudio) {
                memCache[track.id] = result
                withContext(Dispatchers.IO) {
                    runCatching { library.saveMixProfile(result) }
                }
            }
            deferred.complete(result)
            result
        } catch (e: Exception) {
            deferred.complete(null)
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        } finally {
            inFlight.remove(track.id, deferred)
        }
    }

    private suspend fun analyzeInternal(
        track: Track,
        hintDurationMs: Long,
        metadataBpmHint: Int
    ): TrackMixProfile? = withContext(Dispatchers.IO) {
        val isLocal = track.local || track.url.startsWith("content://") || track.url.startsWith("file://")
        val targetDur = hintDurationMs.takeIf { it > 14_000L } ?: track.duration
        if (targetDur in 1L..14_000L) return@withContext null

        val introSec = 15
        val outroSec = 22

        if (isLocal) {
            return@withContext decodeWithExtractor(
                trackId = track.id,
                durationHintMs = targetDur,
                introSec = introSec,
                outroSec = outroSec,
                bpmHint = metadataBpmHint
            ) { extractor ->
                extractor.setDataSource(context, Uri.parse(track.url), null)
            }
        }

        val address = runCatching { audio.address(track) }.getOrNull() ?: return@withContext null
        if (address.hls) {
            return@withContext decodeHlsWindows(track.id, address.url, targetDur, metadataBpmHint)
        }

        val ds = audio.data.createDataSource()
        val cacheKey = address.playbackCacheKey()
        val mediaDataSource = CacheBackedMediaDataSource(ds, address.url, cacheKey)
        try {
            decodeWithExtractor(
                trackId = track.id,
                durationHintMs = targetDur,
                introSec = introSec,
                outroSec = outroSec,
                bpmHint = metadataBpmHint
            ) { extractor ->
                extractor.setDataSource(mediaDataSource)
            }
        } finally {
            runCatching { mediaDataSource.close() }
        }
    }

    private fun decodeWithExtractor(
        trackId: String,
        durationHintMs: Long,
        introSec: Int,
        outroSec: Int,
        bpmHint: Int,
        configureSource: (MediaExtractor) -> Unit
    ): TrackMixProfile? {
        val extractor = MediaExtractor()
        try {
            configureSource(extractor)
            val audioTrackIdx = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(audioTrackIdx)
            val format = extractor.getTrackFormat(audioTrackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val extractorDurMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION) / 1000L
            } else 0L
            val actualDurMs = extractorDurMs.takeIf { it > 14_000L } ?: durationHintMs
            if (actualDurMs <= 14_000L) return null

            val decoder = MediaCodec.createDecoderByType(mime)
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                val srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val srcCh = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (srcRate !in 8000..96000 || srcCh !in 1..8) return null

                val (introPcm, outRate1) = decodeWindow(
                    extractor = extractor,
                    decoder = decoder,
                    seekMs = 0L,
                    maxDurationSec = introSec,
                    initialRate = srcRate,
                    initialChannels = srcCh,
                    deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3_500L)
                )
                decoder.flush()
                val outroStartMs = (actualDurMs - outroSec * 1000L).coerceAtLeast(0L)
                val (outroPcm, outRate2) = decodeWindow(
                    extractor = extractor,
                    decoder = decoder,
                    seekMs = outroStartMs,
                    maxDurationSec = outroSec,
                    initialRate = outRate1,
                    initialChannels = srcCh,
                    deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3_500L)
                )
                val finalRate = if (outRate2 > 0) outRate2 else outRate1
                if (introPcm.size < 1024 && outroPcm.size < 1024) return null
                return PcmMixAnalyzer.analyzeWindows(
                    trackId = trackId,
                    introPcm = introPcm,
                    introStartMs = 0L,
                    outroPcm = outroPcm,
                    outroStartMs = outroStartMs,
                    sampleRate = finalRate,
                    durationMs = actualDurMs,
                    metadataBpmHint = bpmHint
                )
            } finally {
                runCatching { decoder.stop() }
                runCatching { decoder.release() }
            }
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodeWindow(
        extractor: MediaExtractor,
        decoder: MediaCodec,
        seekMs: Long,
        maxDurationSec: Int,
        initialRate: Int,
        initialChannels: Int,
        deadlineNanos: Long
    ): Pair<ShortArray, Int> {
        if (seekMs > 0L) {
            extractor.seekTo(seekMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        } else {
            extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        }
        var rate = initialRate
        var channels = initialChannels
        val targetRate = if (rate > 24_000) rate / 2 else rate
        val decimate = if (rate > 24_000) 2 else 1
        var out = ShortArray(maxDurationSec * targetRate)
        var count = 0
        var sampleCounter = 0
        var ended = false
        val info = MediaCodec.BufferInfo()

        while (count < out.size && System.nanoTime() < deadlineNanos && !Thread.currentThread().isInterrupted) {
            if (!ended) {
                val inIdx = decoder.dequeueInputBuffer(3_000)
                if (inIdx >= 0) {
                    val buf = decoder.getInputBuffer(inIdx) ?: continue
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        ended = true
                    } else {
                        decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = decoder.dequeueOutputBuffer(info, 3_000)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = decoder.outputFormat
                channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val hz = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (hz in 8000..96000 && hz != rate) {
                    rate = hz
                    if (count == 0) {
                        val newTarget = if (rate > 24_000) rate / 2 else rate
                        out = ShortArray(maxDurationSec * newTarget)
                    }
                }
            } else if (outIdx >= 0) {
                try {
                    if (info.size > 0) {
                        val pcm = decoder.getOutputBuffer(outIdx)
                        if (pcm != null) {
                            pcm.position(info.offset)
                            pcm.limit(info.offset + info.size)
                            val shorts = pcm.order(ByteOrder.nativeOrder()).asShortBuffer()
                            while (shorts.remaining() >= channels && count < out.size) {
                                var sum = 0
                                repeat(channels) { sum += shorts.get().toInt() }
                                if (sampleCounter % decimate == 0) {
                                    out[count++] = (sum / channels).toShort()
                                }
                                sampleCounter++
                            }
                        }
                    }
                } finally {
                    decoder.releaseOutputBuffer(outIdx, false)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        val actualRate = if (decimate > 1) rate / decimate else rate
        return out.copyOf(count) to actualRate
    }

    private fun decodeHlsWindows(
        trackId: String,
        playlistUrl: String,
        durationMs: Long,
        bpmHint: Int
    ): TrackMixProfile? {
        val manifest = httpGetBytes(playlistUrl)?.decodeToString() ?: return null
        val baseHttp = playlistUrl.toHttpUrlOrNull() ?: return null
        var lines = manifest.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        // Follow master playlist to first media variant if needed
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val variantRel = lines.firstOrNull { !it.startsWith("#") } ?: return null
            val variantUrl = baseHttp.resolve(variantRel)?.toString() ?: return null
            val sub = httpGetBytes(variantUrl)?.decodeToString() ?: return null
            lines = sub.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            return decodeHlsMediaPlaylist(trackId, variantUrl, lines, durationMs, bpmHint)
        }
        return decodeHlsMediaPlaylist(trackId, playlistUrl, lines, durationMs, bpmHint)
    }

    private fun decodeHlsMediaPlaylist(
        trackId: String,
        playlistUrl: String,
        lines: List<String>,
        durationMs: Long,
        bpmHint: Int
    ): TrackMixProfile? {
        val base = playlistUrl.toHttpUrlOrNull() ?: return null
        val segs = lines.filter { !it.startsWith("#") }.mapNotNull { base.resolve(it)?.toString() }
        if (segs.size < 2) return null

        val introBytes = mergeSegments(segs.take(2)) ?: return null
        val outroSegCount = min(2, segs.size)
        val outroBytes = mergeSegments(segs.takeLast(outroSegCount)) ?: return null

        val (introPcm, rate1) = decodeInMemoryBytes(introBytes, maxSec = 15) ?: return null
        val (outroPcm, rate2) = decodeInMemoryBytes(outroBytes, maxSec = 22) ?: return null
        val sr = if (rate2 > 0) rate2 else rate1
        val outroDurMs = if (sr > 0) outroPcm.size * 1000L / sr else 24_000L
        val effectiveDur = durationMs.takeIf { it > outroDurMs } ?: (outroDurMs * 4L)
        val outroStartMs = (effectiveDur - outroDurMs).coerceAtLeast(0L)

        return PcmMixAnalyzer.analyzeWindows(
            trackId = trackId,
            introPcm = introPcm,
            introStartMs = 0L,
            outroPcm = outroPcm,
            outroStartMs = outroStartMs,
            sampleRate = sr,
            durationMs = effectiveDur,
            metadataBpmHint = bpmHint
        )
    }

    private fun mergeSegments(urls: List<String>): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        for (u in urls) {
            val b = httpGetBytes(u) ?: return null
            if (b.size > 4_000_000) return null
            out.write(b)
        }
        return out.toByteArray()
    }

    private fun decodeInMemoryBytes(bytes: ByteArray, maxSec: Int): Pair<ShortArray, Int>? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(object : MediaDataSource() {
                override fun getSize() = bytes.size.toLong()
                override fun close() = Unit
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position !in 0L until bytes.size.toLong()) return -1
                    val n = minOf(size, bytes.size - position.toInt())
                    bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + n)
                    return n
                }
            })
            val idx = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(idx)
            val format = extractor.getTrackFormat(idx)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val decoder = MediaCodec.createDecoderByType(mime)
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val ch = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                return decodeWindow(
                    extractor = extractor,
                    decoder = decoder,
                    seekMs = 0L,
                    maxDurationSec = maxSec,
                    initialRate = rate,
                    initialChannels = ch,
                    deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3_500L)
                )
            } finally {
                runCatching { decoder.stop() }
                runCatching { decoder.release() }
            }
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun httpGetBytes(url: String): ByteArray? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Regalia/1.6 (Android; app.regalia)")
            .build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use null
            r.body?.bytes()
        }
    }.getOrNull()

    /**
     * Thread-safe MediaDataSource backed by ExoPlayer's CacheDataSource so progressive audio
     * reads directly from pinned/transient cache and handles GoogleVideo chunking transparently.
     */
    private class CacheBackedMediaDataSource(
        private val dataSource: DataSource,
        private val url: String,
        private val cacheKey: String?
    ) : MediaDataSource() {
        private var totalSize: Long = -1L
        private var openPos: Long = -1L
        private var opened = false

        @Synchronized
        override fun getSize(): Long {
            if (totalSize >= 0L) return totalSize
            return try {
                val spec = DataSpec.Builder()
                    .setUri(Uri.parse(url))
                    .setKey(cacheKey)
                    .setPosition(0L)
                    .build()
                val len = dataSource.open(spec)
                opened = true
                openPos = 0L
                if (len != C.LENGTH_UNSET.toLong()) totalSize = len
                totalSize
            } catch (_: Exception) {
                -1L
            }
        }

        @Synchronized
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position < 0L) return -1
            if (totalSize >= 0L && position >= totalSize) return -1
            return try {
                if (!opened || position != openPos) {
                    if (opened) {
                        runCatching { dataSource.close() }
                        opened = false
                    }
                    val spec = DataSpec.Builder()
                        .setUri(Uri.parse(url))
                        .setKey(cacheKey)
                        .setPosition(position)
                        .build()
                    val len = dataSource.open(spec)
                    opened = true
                    openPos = position
                    if (totalSize < 0L && len != C.LENGTH_UNSET.toLong()) {
                        totalSize = position + len
                    }
                }
                val read = dataSource.read(buffer, offset, size)
                if (read == C.RESULT_END_OF_INPUT) -1
                else {
                    openPos += read
                    read
                }
            } catch (_: Exception) {
                runCatching { dataSource.close() }
                opened = false
                -1
            }
        }

        @Synchronized
        override fun close() {
            if (opened) {
                opened = false
                runCatching { dataSource.close() }
            }
        }
    }
}
