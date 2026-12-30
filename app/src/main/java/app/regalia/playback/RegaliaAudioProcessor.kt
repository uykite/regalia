@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

data class AudioLevels(
    val rms: Float = 0f,
    val bass: Float = 0f,
    val mid: Float = 0f,
    val treble: Float = 0f,
    val bands: List<Float> = EMPTY_BANDS
) {
    companion object {
        val EMPTY_BANDS = List(16) { 0f }
        val ZERO = AudioLevels()
    }
}

internal fun crossfadeGains(progress: Float): Pair<Float, Float> {
    val p = progress.coerceIn(0f, 1f)
    val angle = p * (PI / 2.0)
    return cos(angle).toFloat() to sin(angle).toFloat()
}

class RegaliaAudioProcessor(
    private val onLevels: ((AudioLevels) -> Unit)? = null
) : BaseAudioProcessor() {

    @Volatile var reverbWet: Float = 0f
    @Volatile var normalizeEnabled: Boolean = false
    @Volatile var eqEnabled: Boolean = false
    @Volatile var eqLevelsDb: IntArray = IntArray(5)
    @Volatile var bassBoostStrength: Float = 0f
    @Volatile var clarityStrength: Float = 0f
    @Volatile var mixHighPassHz: Float = 0f
    @Volatile var mixLowPassHz: Float = 0f
    @Volatile var mixFilterQ: Float = 0.70710677f
    @Volatile var mixGain: Float = 1f
    @Volatile var mixMidScoopDb: Float = 0f
    @Volatile var mixEchoWet: Float = 0f
    @Volatile var mixEchoDelayMs: Float = 375f
    @Volatile var mixReverbBoost: Float = 0f
    @Volatile var meteringEnabled: Boolean = true

    private var sampleRate = 44100
    private var channelCount = 2
    private var isFloatPcm = false

    // Built-in Studio EQ (5-band or 8-band RBJ biquad bank per channel)
    private val eqL = Array(8) { BiquadFilter() }
    private val eqR = Array(8) { BiquadFilter() }
    private var lastEqKey: Long = Long.MIN_VALUE
    private var eqBandCount = 0
    private var eqPreampGain = 1f

    // Two-stage punchy Bass Boost (62Hz sub-bass low-shelf + 115Hz kick punch peaking)
    private val bassSubL = BiquadFilter()
    private val bassSubR = BiquadFilter()
    private val bassPunchL = BiquadFilter()
    private val bassPunchR = BiquadFilter()
    private var lastBassStrength = 0f

    // Clarity / Hi-Fi Air + Presence + M/S stereo widener
    private val airL = BiquadFilter()
    private val airR = BiquadFilter()
    private val presL = BiquadFilter()
    private val presR = BiquadFilter()
    private var lastClarityStrength = 0f

    // RBJ 2-pole biquad DJ mix filters (per-channel L/R)
    private var lastHpHz = 0f
    private var lastHpQ = 0.70710677f
    private var lastLpHz = 0f
    private var lastLpQ = 0.70710677f
    private var lastMidScoopDb = 0f
    private val hpL = BiquadFilter()
    private val hpR = BiquadFilter()
    private val lpL = BiquadFilter()
    private val lpR = BiquadFilter()
    private val midL = BiquadFilter()
    private val midR = BiquadFilter()

    // Stereo tempo-synced echo-out delay line with damped feedback
    private var echoL: FloatArray = FloatArray(0)
    private var echoR: FloatArray = FloatArray(0)
    private var echoIdx = 0
    private var echoDampL = 0f
    private var echoDampR = 0f
    private var echoTailEnergy = 0f

    // Smooth gain slew to avoid clicks/zipper noise
    private var smoothedMixGain = 1f
    private var gainSlewCoeff = 0.002f

    // Stereo Freeverb state: 4 parallel damped combs + 2 series all-pass per channel
    private var combL: Array<CombFilter> = emptyArray()
    private var combR: Array<CombFilter> = emptyArray()
    private var allpassL: Array<AllpassFilter> = emptyArray()
    private var allpassR: Array<AllpassFilter> = emptyArray()
    private var reverbTailEnergy = 0f

    // Loudness normalization (RMS AGC) state
    private var envRms = 0f
    private var currentGain = 1f
    private var attackCoeff = 0.05f
    private var releaseCoeff = 0.005f

    // FFT / energy meter state (256-sample Hann-windowed mono ring buffer)
    private val fftSize = 256
    private val halfFft = fftSize / 2
    private val ringBuffer = FloatArray(fftSize)
    private var ringWrite = 0
    private val hann = FloatArray(fftSize) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))).toFloat()
    }
    private val fftReal = FloatArray(fftSize)
    private val fftImag = FloatArray(fftSize)
    private val magBuffer = FloatArray(halfFft)
    private val smoothedBands = FloatArray(16)
    private var smoothedRms = 0f
    private var smoothedBass = 0f
    private var smoothedMid = 0f
    private var smoothedTreble = 0f
    private var bandStartBin = IntArray(16)
    private var bandEndBin = IntArray(16)
    private var samplesSinceEmit = 0
    private var emitIntervalSamples = 1470

    // Precomputed bit-reversal & twiddle tables for 256-point radix-2 FFT
    private val bitRev = IntArray(fftSize) { i ->
        var x = i
        var r = 0
        repeat(8) {
            r = (r shl 1) or (x and 1)
            x = x ushr 1
        }
        r
    }
    private val stageWStepR = FloatArray(9) { stage ->
        val len = 1 shl stage
        cos(-2.0 * PI / len).toFloat()
    }
    private val stageWStepI = FloatArray(9) { stage ->
        val len = 1 shl stage
        sin(-2.0 * PI / len).toFloat()
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val encoding = inputAudioFormat.encoding
        if ((encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) ||
            inputAudioFormat.sampleRate <= 0 ||
            inputAudioFormat.channelCount <= 0
        ) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        isFloatPcm = encoding == C.ENCODING_PCM_FLOAT
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        initFilters(sampleRate)
        initAgc(sampleRate)
        initFftBands(sampleRate)
        return inputAudioFormat
    }

    private fun initFilters(sr: Int) {
        val scale = sr / 44100.0
        val spread = 23
        val combLengths = intArrayOf(1116, 1188, 1277, 1356)
        val allpassLengths = intArrayOf(556, 441)
        val feedback = 0.84f
        val damp = 0.24f

        combL = Array(combLengths.size) { i ->
            CombFilter(max(8, (combLengths[i] * scale).toInt()), feedback, damp)
        }
        combR = Array(combLengths.size) { i ->
            CombFilter(max(8, ((combLengths[i] + spread) * scale).toInt()), feedback, damp)
        }
        allpassL = Array(allpassLengths.size) { i ->
            AllpassFilter(max(8, (allpassLengths[i] * scale).toInt()), 0.5f)
        }
        allpassR = Array(allpassLengths.size) { i ->
            AllpassFilter(max(8, ((allpassLengths[i] + spread) * scale).toInt()), 0.5f)
        }
        reverbTailEnergy = 0f
        echoL = FloatArray(max(64, sr))
        echoR = FloatArray(max(64, sr))
        echoIdx = 0
        echoDampL = 0f
        echoDampR = 0f
        echoTailEnergy = 0f
        gainSlewCoeff = (1f - kotlin.math.exp(-1.0 / (0.015 * sr)).toFloat()).coerceIn(0.0005f, 0.25f)
        smoothedMixGain = 1f
    }

    private fun initAgc(sr: Int) {
        // Coefficients are applied per-frame (or per block below). Store per-second time constants via block duration.
        envRms = 0f
        currentGain = 1f
        attackCoeff = 1f - kotlin.math.exp(-1.0 / (0.040 * sr)).toFloat()
        releaseCoeff = 1f - kotlin.math.exp(-1.0 / (0.600 * sr)).toFloat()
    }

    private fun initFftBands(sr: Int) {
        emitIntervalSamples = max(fftSize, sr / 22)
        val nyquist = sr / 2f
        val minFreq = 40f
        val maxFreq = min(16000f, nyquist)
        val binHz = sr.toFloat() / fftSize
        val logRatio = maxFreq / minFreq
        for (b in 0 until 16) {
            val f0 = minFreq * logRatio.pow(b / 16f)
            val f1 = minFreq * logRatio.pow((b + 1) / 16f)
            val start = (f0 / binHz).toInt().coerceIn(1, halfFft - 1)
            val end = max(start + 1, (f1 / binHz).toInt().coerceIn(start + 1, halfFft))
            bandStartBin[b] = start
            bandEndBin[b] = end
        }
        ringBuffer.fill(0f)
        ringWrite = 0
        samplesSinceEmit = 0
    }

    private fun updateStudioEq(levels: IntArray, active: Boolean) {
        if (!active || (levels.size != 5 && levels.size != 8)) {
            if (eqBandCount != 0) {
                eqBandCount = 0
                lastEqKey = Long.MIN_VALUE
                eqPreampGain = 1f
                for (i in eqL.indices) {
                    eqL[i].clear()
                    eqR[i].clear()
                }
            }
            return
        }
        var key = levels.size.toLong()
        var hasAnyGain = false
        var maxPosDb = 0
        for (i in levels.indices) {
            val db = levels[i].coerceIn(-12, 12)
            if (db != 0) hasAnyGain = true
            if (db > maxPosDb) maxPosDb = db
            key = key * 31L + (db + 16)
        }
        if (!hasAnyGain) {
            if (eqBandCount != 0) {
                eqBandCount = 0
                lastEqKey = Long.MIN_VALUE
                eqPreampGain = 1f
                for (i in eqL.indices) {
                    eqL[i].clear()
                    eqR[i].clear()
                }
            }
            return
        }
        if (key == lastEqKey && eqBandCount == levels.size) return
        lastEqKey = key
        eqBandCount = levels.size
        val freqs = if (levels.size == 8) EQ_FREQS_8 else EQ_FREQS_5
        val peakQ = if (levels.size == 8) 1.25f else 1.0f
        for (i in levels.indices) {
            val db = levels[i].coerceIn(-12, 12).toFloat()
            val f = freqs[i].coerceAtMost(sampleRate * 0.44f)
            when (i) {
                0 -> {
                    val shelfF = (f * 1.55f).coerceAtMost(sampleRate * 0.44f)
                    eqL[i].configureLowShelf(shelfF, sampleRate, db, 0.72f)
                    eqR[i].configureLowShelf(shelfF, sampleRate, db, 0.72f)
                }
                levels.lastIndex -> {
                    val shelfF = (f * 0.72f).coerceAtMost(sampleRate * 0.44f)
                    eqL[i].configureHighShelf(shelfF, sampleRate, db, 0.72f)
                    eqR[i].configureHighShelf(shelfF, sampleRate, db, 0.72f)
                }
                else -> {
                    eqL[i].configurePeaking(f, sampleRate, db, peakQ)
                    eqR[i].configurePeaking(f, sampleRate, db, peakQ)
                }
            }
        }
        // Smart auto-headroom so heavy EQ boosts never clip into brickwall distortion
        val headroomDb = min(0f, -maxPosDb * 0.22f)
        eqPreampGain = 10.0.pow(headroomDb / 20.0).toFloat().coerceIn(0.65f, 1f)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val sampleBytes = if (isFloatPcm) 4 else 2
        val bytesPerFrame = channelCount * sampleBytes
        val frames = remaining / bytesPerFrame
        if (frames <= 0) return

        val out = replaceOutputBuffer(frames * bytesPerFrame)
        val wet = (reverbWet + mixReverbBoost).coerceIn(0f, 1f)
        val useReverb = wet > 0.005f || reverbTailEnergy > 1e-4f
        val useNorm = normalizeEnabled

        val eqLevels = eqLevelsDb
        updateStudioEq(eqLevels, eqEnabled)
        val activeEqBands = eqBandCount
        val useEq = activeEqBands > 0

        val bassStr = if (eqEnabled) bassBoostStrength.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f else 0f
        val useBass = bassStr > 0.01f
        if (!useBass && lastBassStrength > 0f) {
            lastBassStrength = 0f
            bassSubL.clear(); bassSubR.clear()
            bassPunchL.clear(); bassPunchR.clear()
        } else if (useBass && abs(bassStr - lastBassStrength) > 0.005f) {
            if (lastBassStrength <= 0f) {
                bassSubL.clear(); bassSubR.clear()
                bassPunchL.clear(); bassPunchR.clear()
            }
            val subDb = bassStr * 9.5f
            val punchDb = bassStr * 5.0f
            bassSubL.configureLowShelf(62f, sampleRate, subDb, 0.78f)
            bassSubR.configureLowShelf(62f, sampleRate, subDb, 0.78f)
            bassPunchL.configurePeaking(115f, sampleRate, punchDb, 1.1f)
            bassPunchR.configurePeaking(115f, sampleRate, punchDb, 1.1f)
            lastBassStrength = bassStr
        }

        val clarityStr = clarityStrength.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        val useClarity = clarityStr > 0.01f
        if (!useClarity && lastClarityStrength > 0f) {
            lastClarityStrength = 0f
            airL.clear(); airR.clear()
            presL.clear(); presR.clear()
        } else if (useClarity && abs(clarityStr - lastClarityStrength) > 0.005f) {
            if (lastClarityStrength <= 0f) {
                airL.clear(); airR.clear()
                presL.clear(); presR.clear()
            }
            val airFreq = min(7500f, sampleRate * 0.42f)
            val presFreq = min(3200f, sampleRate * 0.40f)
            airL.configureHighShelf(airFreq, sampleRate, clarityStr * 4.5f, 0.707f)
            airR.configureHighShelf(airFreq, sampleRate, clarityStr * 4.5f, 0.707f)
            presL.configurePeaking(presFreq, sampleRate, clarityStr * 1.8f, 1.0f)
            presR.configurePeaking(presFreq, sampleRate, clarityStr * 1.8f, 1.0f)
            lastClarityStrength = clarityStr
        }

        val hpTarget = mixHighPassHz
        val lpTarget = mixLowPassHz
        val qTarget = mixFilterQ.takeIf { it.isFinite() }?.coerceIn(0.6f, 2.6f) ?: 0.70710677f
        val midTargetDb = mixMidScoopDb.takeIf { it.isFinite() }?.coerceIn(-12f, 3f) ?: 0f
        val useHp = hpTarget > 20f
        val useLp = lpTarget in 200f..20000f
        val useMid = abs(midTargetDb) > 0.2f
        val useMixEq = useHp || useLp || useMid
        val echoWetTarget = mixEchoWet.takeIf { it.isFinite() }?.coerceIn(0f, 0.75f) ?: 0f
        val useEcho = echoL.isNotEmpty() && (echoWetTarget > 0.005f || echoTailEnergy > 1e-4f)
        val delaySamples = if (echoL.isNotEmpty()) {
            (mixEchoDelayMs.coerceIn(120f, 950f) * sampleRate / 1000f).toInt().coerceIn(32, echoL.size - 1)
        } else 32
        val gainTarget = mixGain.takeIf { it.isFinite() }?.coerceIn(0f, 2.2f) ?: 1f
        val useMixGain = abs(gainTarget - 1f) > 0.002f || abs(smoothedMixGain - 1f) > 0.002f
        val meterCallback = if (meteringEnabled) onLevels else null

        if (!useHp && lastHpHz > 0f) {
            lastHpHz = 0f
            lastHpQ = 0.70710677f
            hpL.clear()
            hpR.clear()
        } else if (useHp) {
            val clamped = hpTarget.coerceIn(25f, min(1400f, sampleRate * 0.42f))
            if (lastHpHz <= 0f) {
                hpL.clear()
                hpR.clear()
            }
            if (abs(clamped - lastHpHz) > 1f || abs(qTarget - lastHpQ) > 0.04f) {
                hpL.configureHighPass(clamped, sampleRate, qTarget)
                hpR.configureHighPass(clamped, sampleRate, qTarget)
                lastHpHz = clamped
                lastHpQ = qTarget
            }
        }
        if (!useLp && lastLpHz > 0f) {
            lastLpHz = 0f
            lastLpQ = 0.70710677f
            lpL.clear()
            lpR.clear()
        } else if (useLp) {
            val clamped = lpTarget.coerceIn(450f, min(18000f, sampleRate * 0.45f))
            if (lastLpHz <= 0f) {
                lpL.clear()
                lpR.clear()
            }
            if (abs(clamped - lastLpHz) > 1f || abs(qTarget - lastLpQ) > 0.04f) {
                lpL.configureLowPass(clamped, sampleRate, qTarget)
                lpR.configureLowPass(clamped, sampleRate, qTarget)
                lastLpHz = clamped
                lastLpQ = qTarget
            }
        }
        if (!useMid && abs(lastMidScoopDb) > 0.01f) {
            lastMidScoopDb = 0f
            midL.clear()
            midR.clear()
        } else if (useMid) {
            if (abs(lastMidScoopDb) <= 0.01f) {
                midL.clear()
                midR.clear()
            }
            if (abs(midTargetDb - lastMidScoopDb) > 0.15f) {
                midL.configurePeaking(1200f, sampleRate, midTargetDb, 0.85f)
                midR.configurePeaking(1200f, sampleRate, midTargetDb, 0.85f)
                lastMidScoopDb = midTargetDb
            }
        }

        val useStudioDsp = useEq || useBass || useClarity

        // Fast passthrough when no DSP and no meter callback are active
        if (!useReverb && !useNorm && !useStudioDsp && !useMixEq && !useEcho && !useMixGain && meterCallback == null) {
            val limit = inputBuffer.limit()
            inputBuffer.limit(inputBuffer.position() + frames * bytesPerFrame)
            out.put(inputBuffer)
            inputBuffer.limit(limit)
            out.flip()
            return
        }

        // For normalization we track block RMS smoothly
        val targetRms = 0.20f
        val noiseGate = 0.003f
        val minGain = 0.25f
        val maxGain = 2.8f
        val dryMix = if (wet > 0.005f) 1f - wet * 0.42f else 1f
        val wetMix = wet * 0.72f
        val normInvShort = 1f / 32768f
        val stereoWidth = 1f + clarityStr * 0.42f
        val bassComp = if (useBass) (1f - bassStr * 0.18f) else 1f

        var blockTail = 0f
        var blockEchoTail = 0f
        val monoSampleScale = 1f / channelCount

        for (f in 0 until frames) {
            var sL = 0f
            var sR = 0f
            var mono = 0f

            for (ch in 0 until channelCount) {
                val sample = if (isFloatPcm) {
                    inputBuffer.float.takeIf { it.isFinite() } ?: 0f
                } else {
                    inputBuffer.short * normInvShort
                }
                mono += sample
                if (ch == 0) sL = sample
                if (ch == 1) sR = sample
            }
            if (channelCount == 1) sR = sL
            mono *= monoSampleScale

            var outL = sL
            var outR = sR

            if (useEq) {
                outL *= eqPreampGain
                outR *= eqPreampGain
                for (b in 0 until activeEqBands) {
                    outL = eqL[b].process(outL)
                    outR = eqR[b].process(outR)
                }
            }
            if (useBass) {
                outL = bassPunchL.process(bassSubL.process(outL)) * bassComp
                outR = bassPunchR.process(bassSubR.process(outR)) * bassComp
                // Subtle warm harmonic drive so low-end feels tight & punchy without harsh clipping
                val satAmt = bassStr * 0.18f
                outL = outL * (1f - satAmt) + tanh((outL * 1.35f).toDouble()).toFloat() * satAmt
                outR = outR * (1f - satAmt) + tanh((outR * 1.35f).toDouble()).toFloat() * satAmt
            }
            if (useClarity) {
                outL = presL.process(airL.process(outL))
                outR = presR.process(airR.process(outR))
                if (channelCount >= 2) {
                    val mid = 0.5f * (outL + outR)
                    val side = 0.5f * (outL - outR) * stereoWidth
                    outL = mid + side
                    outR = mid - side
                }
            }

            if (useReverb) {
                val revInput = (outL + outR) * 0.5f * 0.18f
                var wetL = 0f
                var wetR = 0f
                for (c in combL.indices) {
                    wetL += combL[c].process(revInput)
                    wetR += combR[c].process(revInput)
                }
                for (a in allpassL.indices) {
                    wetL = allpassL[a].process(wetL)
                    wetR = allpassR[a].process(wetR)
                }
                val absTail = abs(wetL) + abs(wetR)
                if (absTail > blockTail) blockTail = absTail

                outL = outL * dryMix + wetL * wetMix
                outR = outR * dryMix + wetR * wetMix
            }

            if (useNorm) {
                val instEnergy = max(abs(outL), abs(outR))
                val sq = 0.5f * (outL * outL + outR * outR)
                val coeff = if (sq > envRms * envRms) attackCoeff else releaseCoeff
                envRms = sqrt(max(0f, envRms * envRms + coeff * (sq - envRms * envRms)))
                val desiredGain = if (envRms > noiseGate) {
                    (targetRms / envRms).coerceIn(minGain, maxGain)
                } else {
                    1f
                }
                val gCoeff = if (desiredGain < currentGain) attackCoeff * 2f else releaseCoeff
                currentGain += (desiredGain - currentGain) * gCoeff.coerceIn(0f, 1f)
                outL = softLimit(outL * currentGain)
                outR = softLimit(outR * currentGain)
                if (instEnergy < noiseGate && envRms < noiseGate && !useReverb && !useMixEq && !useStudioDsp) {
                    outL = sL
                    outR = sR
                }
            } else if (useReverb || useStudioDsp) {
                outL = softLimit(outL)
                outR = softLimit(outR)
            }

            if (useHp) {
                outL = hpL.process(outL)
                outR = hpR.process(outR)
            }
            if (useLp) {
                outL = lpL.process(outL)
                outR = lpR.process(outR)
            }
            if (useMid) {
                outL = midL.process(outL)
                outR = midR.process(outR)
            }
            if (useEcho) {
                val bufSize = echoL.size
                val readIdx = (echoIdx - delaySamples + bufSize) % bufSize
                val dL = echoL[readIdx]
                val dR = echoR[readIdx]
                // Damped LPF inside feedback loop for warm analog DJ echo washout
                echoDampL = dL * 0.55f + echoDampL * 0.45f
                echoDampR = dR * 0.55f + echoDampR * 0.45f
                echoL[echoIdx] = outL * echoWetTarget + echoDampR * 0.46f
                echoR[echoIdx] = outR * echoWetTarget + echoDampL * 0.46f
                echoIdx = if (echoIdx + 1 >= bufSize) 0 else echoIdx + 1
                val eMag = abs(dL) + abs(dR)
                if (eMag > blockEchoTail) blockEchoTail = eMag
                outL += dL * 0.78f
                outR += dR * 0.78f
            }
            if (useMixGain) {
                smoothedMixGain += (gainTarget - smoothedMixGain) * gainSlewCoeff
                outL *= smoothedMixGain
                outR *= smoothedMixGain
            } else {
                smoothedMixGain = 1f
            }
            if ((useMixEq || useEcho || useMixGain) && !useNorm && !useReverb && !useStudioDsp) {
                outL = softClip(outL)
                outR = softClip(outR)
            } else if (useEcho || useMixGain) {
                outL = softClip(outL)
                outR = softClip(outR)
            }

            if (meterCallback != null) {
                val meterSample = if (channelCount == 1) outL else 0.5f * (outL + outR)
                ringBuffer[ringWrite] = meterSample
                ringWrite = (ringWrite + 1) and (fftSize - 1)
                samplesSinceEmit++
                if (samplesSinceEmit >= emitIntervalSamples) {
                    samplesSinceEmit = 0
                    emitLevels(meterCallback)
                }
            }

            if (isFloatPcm) {
                if (channelCount == 1) {
                    out.putFloat(outL.coerceIn(-1f, 1f))
                } else if (channelCount == 2) {
                    out.putFloat(outL.coerceIn(-1f, 1f))
                    out.putFloat(outR.coerceIn(-1f, 1f))
                } else {
                    out.putFloat(outL.coerceIn(-1f, 1f))
                    out.putFloat(outR.coerceIn(-1f, 1f))
                    val extra = ((outL + outR) * 0.5f).coerceIn(-1f, 1f)
                    for (ch in 2 until channelCount) {
                        out.putFloat(extra)
                    }
                }
            } else {
                if (channelCount == 1) {
                    out.putShort(floatToPcm16(outL))
                } else if (channelCount == 2) {
                    out.putShort(floatToPcm16(outL))
                    out.putShort(floatToPcm16(outR))
                } else {
                    // Multi-channel: apply mono DSP gain/reverb blend cleanly to extra channels
                    out.putShort(floatToPcm16(outL))
                    out.putShort(floatToPcm16(outR))
                    val extra = (outL + outR) * 0.5f
                    for (ch in 2 until channelCount) {
                        out.putShort(floatToPcm16(extra))
                    }
                }
            }
        }

        reverbTailEnergy = if (useReverb) {
            max(blockTail, reverbTailEnergy * 0.85f)
        } else {
            0f
        }
        echoTailEnergy = if (useEcho) {
            max(blockEchoTail, echoTailEnergy * 0.82f)
        } else {
            0f
        }
        out.flip()
    }

    private fun emitLevels(callback: (AudioLevels) -> Unit) {
        var sumSq = 0f
        var idx = ringWrite
        for (i in 0 until fftSize) {
            val s = ringBuffer[idx]
            sumSq += s * s
            val bi = bitRev[i]
            fftReal[bi] = s * hann[i]
            fftImag[bi] = 0f
            idx = (idx + 1) and (fftSize - 1)
        }
        val rms = sqrt(sumSq / fftSize).coerceIn(0f, 1f)

        // In-place radix-2 Cooley-Tukey FFT
        var len = 2
        var stage = 1
        while (len <= fftSize) {
            val halfLen = len ushr 1
            val wStepR = stageWStepR[stage]
            val wStepI = stageWStepI[stage]
            stage++
            var start = 0
            while (start < fftSize) {
                var wR = 1f
                var wI = 0f
                for (k in 0 until halfLen) {
                    val even = start + k
                    val odd = even + halfLen
                    val tR = wR * fftReal[odd] - wI * fftImag[odd]
                    val tI = wR * fftImag[odd] + wI * fftReal[odd]
                    fftReal[odd] = fftReal[even] - tR
                    fftImag[odd] = fftImag[even] - tI
                    fftReal[even] += tR
                    fftImag[even] += tI
                    val nextWR = wR * wStepR - wI * wStepI
                    wI = wR * wStepI + wI * wStepR
                    wR = nextWR
                }
                start += len
            }
            len = len shl 1
        }

        val scale = 2f / fftSize
        for (i in 1 until halfFft) {
            val re = fftReal[i]
            val im = fftImag[i]
            magBuffer[i] = sqrt(re * re + im * im) * scale
        }

        val binHz = sampleRate.toFloat() / fftSize
        val bassMax = (250f / binHz).toInt().coerceIn(2, halfFft - 1)
        val midMax = (2500f / binHz).toInt().coerceIn(bassMax + 1, halfFft - 1)
        val trebleMax = (16000f / binHz).toInt().coerceIn(midMax + 1, halfFft)

        val bassRaw = bandEnergy(1, bassMax)
        val midRaw = bandEnergy(bassMax, midMax)
        val trebleRaw = bandEnergy(midMax, trebleMax)

        val decay = 0.72f
        val rise = 0.55f
        smoothedRms = smoothLevel(smoothedRms, rms * 1.8f, decay, rise)
        smoothedBass = smoothLevel(smoothedBass, bassRaw, decay, rise)
        smoothedMid = smoothLevel(smoothedMid, midRaw, decay, rise)
        smoothedTreble = smoothLevel(smoothedTreble, trebleRaw, decay, rise)

        val outBands = ArrayList<Float>(16)
        for (b in 0 until 16) {
            val e = bandEnergy(bandStartBin[b], bandEndBin[b])
            val s = smoothLevel(smoothedBands[b], e, decay, rise)
            smoothedBands[b] = s
            outBands.add(s)
        }

        callback(
            AudioLevels(
                rms = smoothedRms,
                bass = smoothedBass,
                mid = smoothedMid,
                treble = smoothedTreble,
                bands = outBands
            )
        )
    }

    private fun bandEnergy(fromBin: Int, toBinExclusive: Int): Float {
        if (toBinExclusive <= fromBin) return 0f
        var sum = 0f
        var peak = 0f
        var count = 0
        for (i in fromBin until toBinExclusive) {
            val m = magBuffer[i]
            sum += m
            if (m > peak) peak = m
            count++
        }
        val avg = if (count > 0) sum / count else 0f
        val combined = 0.45f * avg + 0.55f * peak
        if (combined <= 0.001f) return 0f
        // Perceptual dB-like compression into 0..1
        val db = 20f * (ln(combined + 1e-6f) / LN10)
        return ((db + 54f) / 50f).coerceIn(0f, 1f)
    }

    private fun smoothLevel(prev: Float, target: Float, decay: Float, rise: Float): Float {
        val clamped = target.coerceIn(0f, 1f)
        return if (clamped > prev) prev + (clamped - prev) * rise else prev * decay + clamped * (1f - decay)
    }

    private fun softLimit(x: Float): Float {
        val ax = abs(x)
        if (ax <= 0.88f) return x
        val sign = if (x >= 0f) 1f else -1f
        val excess = ax - 0.88f
        return sign * (0.88f + 0.12f * tanh((excess / 0.12f).toDouble()).toFloat())
    }

    private fun softClip(x: Float): Float {
        if (x in -0.95f..0.95f) return x
        return tanh(x.toDouble()).toFloat()
    }

    private fun floatToPcm16(x: Float): Short {
        return (x.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
    }

    override fun onFlush() {
        clearState()
    }

    override fun onReset() {
        clearState()
        combL = emptyArray()
        combR = emptyArray()
        allpassL = emptyArray()
        allpassR = emptyArray()
        onLevels?.invoke(AudioLevels.ZERO)
    }

    private fun clearState() {
        combL.forEach { it.clear() }
        combR.forEach { it.clear() }
        allpassL.forEach { it.clear() }
        allpassR.forEach { it.clear() }
        reverbTailEnergy = 0f
        envRms = 0f
        currentGain = 1f
        ringBuffer.fill(0f)
        ringWrite = 0
        samplesSinceEmit = 0
        smoothedBands.fill(0f)
        smoothedRms = 0f
        smoothedBass = 0f
        smoothedMid = 0f
        smoothedTreble = 0f
        hpL.clear()
        hpR.clear()
        lpL.clear()
        lpR.clear()
        midL.clear()
        midR.clear()
        for (i in eqL.indices) {
            eqL[i].clear()
            eqR[i].clear()
        }
        bassSubL.clear(); bassSubR.clear()
        bassPunchL.clear(); bassPunchR.clear()
        airL.clear(); airR.clear()
        presL.clear(); presR.clear()
        lastEqKey = Long.MIN_VALUE
        eqBandCount = 0
        eqPreampGain = 1f
        lastBassStrength = 0f
        lastClarityStrength = 0f
        lastHpHz = 0f
        lastHpQ = 0.70710677f
        lastLpHz = 0f
        lastLpQ = 0.70710677f
        lastMidScoopDb = 0f
        echoL.fill(0f)
        echoR.fill(0f)
        echoIdx = 0
        echoDampL = 0f
        echoDampR = 0f
        echoTailEnergy = 0f
        smoothedMixGain = 1f
    }

    private class BiquadFilter {
        private var b0 = 1f
        private var b1 = 0f
        private var b2 = 0f
        private var a1 = 0f
        private var a2 = 0f
        private var x1 = 0f
        private var x2 = 0f
        private var y1 = 0f
        private var y2 = 0f

        fun configureHighPass(freqHz: Float, sampleRate: Int, q: Float = 0.70710677f) {
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = (((1.0 + cosW0) / 2.0) / a0).toFloat()
            b1 = ((-(1.0 + cosW0)) / a0).toFloat()
            b2 = (((1.0 + cosW0) / 2.0) / a0).toFloat()
            a1 = ((-2.0 * cosW0) / a0).toFloat()
            a2 = ((1.0 - alpha) / a0).toFloat()
        }

        fun configureLowPass(freqHz: Float, sampleRate: Int, q: Float = 0.70710677f) {
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = (((1.0 - cosW0) / 2.0) / a0).toFloat()
            b1 = ((1.0 - cosW0) / a0).toFloat()
            b2 = (((1.0 - cosW0) / 2.0) / a0).toFloat()
            a1 = ((-2.0 * cosW0) / a0).toFloat()
            a2 = ((1.0 - alpha) / a0).toFloat()
        }

        fun configurePeaking(freqHz: Float, sampleRate: Int, gainDb: Float, q: Float = 0.85f) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q)
            val a0 = 1.0 + alpha / a
            b0 = ((1.0 + alpha * a) / a0).toFloat()
            b1 = ((-2.0 * cosW0) / a0).toFloat()
            b2 = ((1.0 - alpha * a) / a0).toFloat()
            a1 = ((-2.0 * cosW0) / a0).toFloat()
            a2 = ((1.0 - alpha / a) / a0).toFloat()
        }

        fun configureLowShelf(freqHz: Float, sampleRate: Int, gainDb: Float, q: Float = 0.70710677f) {
            val a = 10.0.pow(gainDb / 40.0)
            val sqrtA = sqrt(a)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q)
            val twoSqrtAAlpha = 2.0 * sqrtA * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
            b0 = ((a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0).toFloat()
            b1 = ((2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)) / a0).toFloat()
            b2 = ((a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0).toFloat()
            a1 = ((-2.0 * ((a - 1.0) + (a + 1.0) * cosW0)) / a0).toFloat()
            a2 = (((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
        }

        fun configureHighShelf(freqHz: Float, sampleRate: Int, gainDb: Float, q: Float = 0.70710677f) {
            val a = 10.0.pow(gainDb / 40.0)
            val sqrtA = sqrt(a)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q)
            val twoSqrtAAlpha = 2.0 * sqrtA * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
            b0 = ((a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0).toFloat()
            b1 = ((-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / a0).toFloat()
            b2 = ((a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0).toFloat()
            a1 = ((2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / a0).toFloat()
            a2 = (((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat()
        }

        fun process(input: Float): Float {
            val out = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = input
            y2 = y1
            y1 = out
            return out
        }

        fun clear() {
            x1 = 0f
            x2 = 0f
            y1 = 0f
            y2 = 0f
        }
    }

    private class CombFilter(size: Int, private val feedback: Float, private val damp: Float) {
        private val buffer = FloatArray(size)
        private var index = 0
        private var filterStore = 0f

        fun process(input: Float): Float {
            val output = buffer[index]
            filterStore = output * (1f - damp) + filterStore * damp
            buffer[index] = input + filterStore * feedback
            if (++index >= buffer.size) index = 0
            return output
        }

        fun clear() {
            buffer.fill(0f)
            index = 0
            filterStore = 0f
        }
    }

    private class AllpassFilter(size: Int, private val feedback: Float) {
        private val buffer = FloatArray(size)
        private var index = 0

        fun process(input: Float): Float {
            val buffered = buffer[index]
            val output = -input + buffered
            buffer[index] = input + buffered * feedback
            if (++index >= buffer.size) index = 0
            return output
        }

        fun clear() {
            buffer.fill(0f)
            index = 0
        }
    }

    private companion object {
        const val LN10 = 2.3025851f
        val EQ_FREQS_5 = floatArrayOf(60f, 230f, 910f, 3600f, 14000f)
        val EQ_FREQS_8 = floatArrayOf(40f, 100f, 250f, 630f, 1600f, 4000f, 8000f, 14000f)
    }
}
