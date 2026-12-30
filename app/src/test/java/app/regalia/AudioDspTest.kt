@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import app.regalia.data.Tone
import app.regalia.data.storedTone
import app.regalia.playback.AudioLevels
import app.regalia.playback.RegaliaAudioProcessor
import app.regalia.playback.crossfadeGains
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class AudioDspTest {

    private fun pcmBuffer(samples: ShortArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        for (s in samples) buf.putShort(s)
        buf.flip()
        return buf
    }

    private fun readShorts(buf: ByteBuffer): ShortArray {
        val count = buf.remaining() / 2
        val out = ShortArray(count)
        for (i in 0 until count) out[i] = buf.short
        return out
    }

    @Test fun passthroughLeavesSamplesUnchanged() {
        val processor = RegaliaAudioProcessor()
        processor.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        val input = ShortArray(1024) { i -> (sin(2.0 * PI * 440.0 * (i / 2) / 44100.0) * 12000).toInt().toShort() }
        processor.queueInput(pcmBuffer(input))
        val output = readShorts(processor.output)
        assertArrayEquals(input, output)
        processor.reset()
    }

    @Test fun reverbProducesNonZeroTailWithoutClipping() {
        val processor = RegaliaAudioProcessor()
        processor.reverbWet = 0.6f
        processor.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        // Send a loud impulse followed by silence
        val frames = 6000
        val samples = ShortArray(frames * 2)
        samples[0] = 30000
        samples[1] = 30000
        processor.queueInput(pcmBuffer(samples))
        val output = readShorts(processor.output)
        var tailPeak = 0
        var maxSample = 0
        for (i in output.indices) {
            val a = abs(output[i].toInt())
            if (a > maxSample) maxSample = a
            if (i >= 1000 && a > tailPeak) tailPeak = a
        }
        assertTrue("Expected non-zero reverb tail, got $tailPeak", tailPeak > 50)
        assertTrue("Expected no overflow beyond Short.MAX_VALUE", maxSample <= Short.MAX_VALUE)
        processor.reset()
    }

    @Test fun normalizationBoostsQuietSignalsAndTamesHotSignalsAndGatesSilence() {
        fun rms(samples: ShortArray): Double {
            var sum = 0.0
            for (s in samples) {
                val v = s / 32768.0
                sum += v * v
            }
            return sqrt(sum / samples.size)
        }

        // Quiet signal (~0.05 amplitude)
        val quietProc = RegaliaAudioProcessor()
        quietProc.normalizeEnabled = true
        quietProc.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        quietProc.flush()
        val quietIn = ShortArray(44100 * 2) { i -> (sin(2.0 * PI * 440.0 * (i / 2) / 44100.0) * 1600).toInt().toShort() }
        quietProc.queueInput(pcmBuffer(quietIn))
        val quietOut = readShorts(quietProc.output)
        val quietTailRms = rms(quietOut.copyOfRange(quietOut.size / 2, quietOut.size))
        val quietInRms = rms(quietIn)
        assertTrue("Expected quiet signal boosted: in=$quietInRms out=$quietTailRms", quietTailRms > quietInRms * 1.4)
        quietProc.reset()

        // Hot signal (~0.95 amplitude)
        val hotProc = RegaliaAudioProcessor()
        hotProc.normalizeEnabled = true
        hotProc.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        hotProc.flush()
        val hotIn = ShortArray(44100 * 2) { i -> (sin(2.0 * PI * 440.0 * (i / 2) / 44100.0) * 31000).toInt().toShort() }
        hotProc.queueInput(pcmBuffer(hotIn))
        val hotOut = readShorts(hotProc.output)
        val hotTailRms = rms(hotOut.copyOfRange(hotOut.size / 2, hotOut.size))
        val hotInRms = rms(hotIn)
        assertTrue("Expected hot signal tamed: in=$hotInRms out=$hotTailRms", hotTailRms < hotInRms * 0.75)
        hotProc.reset()

        // Silence should remain gated near zero
        val silProc = RegaliaAudioProcessor()
        silProc.normalizeEnabled = true
        silProc.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        silProc.flush()
        val silIn = ShortArray(4096) { 0 }
        silProc.queueInput(pcmBuffer(silIn))
        val silOut = readShorts(silProc.output)
        assertArrayEquals(silIn, silOut)
        silProc.reset()
    }

    @Test fun fftSeparatesBassAndTrebleAndProducesFiniteBands() {
        fun analyzeSine(freqHz: Double): AudioLevels {
            var latest = AudioLevels.ZERO
            val processor = RegaliaAudioProcessor { latest = it }
            processor.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
            processor.flush()
            val frames = 4096
            val samples = ShortArray(frames * 2) { i ->
                (sin(2.0 * PI * freqHz * (i / 2) / 44100.0) * 18000).toInt().toShort()
            }
            processor.queueInput(pcmBuffer(samples))
            processor.output
            val captured = latest
            processor.reset()
            assertEquals("reset() must emit AudioLevels.ZERO", AudioLevels.ZERO, latest)
            return captured
        }

        val low = analyzeSine(120.0)
        val high = analyzeSine(4500.0)
        assertEquals(16, low.bands.size)
        assertEquals(16, high.bands.size)
        assertTrue("All low bands must be finite in 0..1", low.bands.all { it.isFinite() && it in 0f..1f })
        assertTrue("All high bands must be finite in 0..1", high.bands.all { it.isFinite() && it in 0f..1f })
        assertTrue("120Hz should have bass > treble: bass=${low.bass} treble=${low.treble}", low.bass > low.treble)
        assertTrue("4500Hz should have treble > bass: bass=${high.bass} treble=${high.treble}", high.treble > high.bass)
    }

    @Test fun crossfadeGainsFollowEqualPowerCurve() {
        val (startOut, startIn) = crossfadeGains(0f)
        assertEquals(1f, startOut, 1e-5f)
        assertEquals(0f, startIn, 1e-5f)

        val (endOut, endIn) = crossfadeGains(1f)
        assertEquals(0f, endOut, 1e-5f)
        assertEquals(1f, endIn, 1e-5f)

        for (i in 0..20) {
            val p = i / 20f
            val (o, inn) = crossfadeGains(p)
            val power = o * o + inn * inn
            assertEquals("Equal power failed at p=$p", 1f, power, 1e-4f)
        }
    }

    @Test fun storedToneReadsLegacyJsonAndClampsOutOfRangeValues() {
        val legacy = """{"enabled":true,"preset":2,"levels":[-3,0,4,3,1],"bass":400}"""
        val parsed = storedTone(legacy)
        assertTrue(parsed.enabled)
        assertEquals(2, parsed.preset)
        assertEquals(listOf(-3, 0, 4, 3, 1), parsed.levels)
        assertEquals(400, parsed.bass)
        assertFalse(parsed.normalize)
        assertEquals(1f, parsed.speed, 1e-5f)
        assertEquals(1f, parsed.pitch, 1e-5f)
        assertEquals(0f, parsed.reverb, 1e-5f)
        assertEquals(0, parsed.vibePreset)
        assertTrue(parsed.hasActiveAudioFx)
        assertFalse(parsed.hasVibe)

        val wildVibe = """{"enabled":false,"preset":0,"levels":[0,0,0,0,0],"bass":0,"normalize":true,"speed":9.0,"pitch":0.1,"reverb":3.5,"vibePreset":-9}"""
        val clamped = storedTone(wildVibe)
        assertTrue(clamped.normalize)
        assertEquals(2.0f, clamped.speed, 1e-5f)
        assertEquals(0.5f, clamped.pitch, 1e-5f)
        assertEquals(1.0f, clamped.reverb, 1e-5f)
        assertEquals(0, clamped.vibePreset)
        assertTrue(clamped.hasVibe)
        assertTrue(clamped.hasActiveAudioFx)

        val invalidEq = """{"enabled":true,"preset":99,"levels":[-50,0,50,0,0],"bass":5000}"""
        assertEquals(Tone(), storedTone(invalidEq))

        assertEquals(Tone(), storedTone("not-json"))
        assertEquals(Tone(), storedTone(null))
    }

    @Test fun mixBiquadFiltersAttenuateTargetBandsWithoutClipping() {
        fun sineRms(freqHz: Double, hpHz: Float, lpHz: Float): Double {
            val sr = 44100
            val frames = 16384
            val input = ShortArray(frames * 2) { i ->
                (sin(2.0 * PI * freqHz * (i / 2) / sr) * 16000).toInt().toShort()
            }
            val proc = RegaliaAudioProcessor()
            proc.mixHighPassHz = hpHz
            proc.mixLowPassHz = lpHz
            proc.configure(AudioFormat(sr, 2, C.ENCODING_PCM_16BIT))
            proc.flush()
            proc.queueInput(pcmBuffer(input))
            val out = readShorts(proc.output)
            proc.reset()
            var maxAbs = 0
            var sumSq = 0.0
            val start = out.size / 2
            for (i in start until out.size) {
                val a = abs(out[i].toInt())
                if (a > maxAbs) maxAbs = a
                val v = out[i] / 32768.0
                sumSq += v * v
            }
            assertTrue("Expected no PCM16 overflow", maxAbs <= Short.MAX_VALUE)
            return sqrt(sumSq / (out.size - start))
        }

        val bassDry = sineRms(60.0, 0f, 0f)
        val bassHp = sineRms(60.0, 260f, 0f)
        val hiHp = sineRms(2000.0, 260f, 0f)
        assertTrue("Expected 260Hz HPF to attenuate 60Hz: dry=$bassDry hp=$bassHp", bassHp < bassDry * 0.25)
        assertTrue("Expected 260Hz HPF to pass 2kHz cleanly: hi=$hiHp dry=$bassDry", hiHp > bassDry * 0.8)

        val trebleDry = sineRms(8000.0, 0f, 0f)
        val trebleLp = sineRms(8000.0, 0f, 1800f)
        val lowLp = sineRms(300.0, 0f, 1800f)
        assertTrue("Expected 1.8kHz LPF to attenuate 8kHz: dry=$trebleDry lp=$trebleLp", trebleLp < trebleDry * 0.25)
        assertTrue("Expected 1.8kHz LPF to pass 300Hz cleanly: low=$lowLp dry=$trebleDry", lowLp > trebleDry * 0.8)
    }

    @Test fun studioEqBoostsAndCutsTargetFrequenciesOnBoth5And8Bands() {
        fun sineRms(freqHz: Double, levels: IntArray): Double {
            val sr = 44100
            val frames = 16384
            val input = ShortArray(frames * 2) { i ->
                (sin(2.0 * PI * freqHz * (i / 2) / sr) * 9000).toInt().toShort()
            }
            val proc = RegaliaAudioProcessor()
            proc.eqEnabled = true
            proc.eqLevelsDb = levels
            proc.configure(AudioFormat(sr, 2, C.ENCODING_PCM_16BIT))
            proc.flush()
            proc.queueInput(pcmBuffer(input))
            val out = readShorts(proc.output)
            proc.reset()
            var sumSq = 0.0
            val start = out.size / 2
            for (i in start until out.size) {
                val v = out[i] / 32768.0
                sumSq += v * v
            }
            return sqrt(sumSq / (out.size - start))
        }

        // 5-band boost on 60Hz vs cut on 60Hz
        val flat5 = sineRms(60.0, intArrayOf(0, 0, 0, 0, 0))
        val boost5 = sineRms(60.0, intArrayOf(10, 0, 0, 0, 0))
        val cut5 = sineRms(60.0, intArrayOf(-10, 0, 0, 0, 0))
        assertTrue("5-band +10dB should boost 60Hz: flat=$flat5 boost=$boost5", boost5 > flat5 * 1.45)
        assertTrue("5-band -10dB should cut 60Hz: flat=$flat5 cut=$cut5", cut5 < flat5 * 0.55)

        // 8-band boost on 4kHz vs cut on 4kHz
        val flat8 = sineRms(4000.0, intArrayOf(0, 0, 0, 0, 0, 0, 0, 0))
        val boost8 = sineRms(4000.0, intArrayOf(0, 0, 0, 0, 0, 10, 0, 0))
        val cut8 = sineRms(4000.0, intArrayOf(0, 0, 0, 0, 0, -10, 0, 0))
        assertTrue("8-band +10dB should boost 4kHz: flat=$flat8 boost=$boost8", boost8 > flat8 * 1.45)
        assertTrue("8-band -10dB should cut 4kHz: flat=$flat8 cut=$cut8", cut8 < flat8 * 0.55)
    }

    @Test fun twoStageBassBoostSignificantlyBoostsLowEndWithoutClipping() {
        val sr = 44100
        val frames = 16384
        val input = ShortArray(frames * 2) { i ->
            (sin(2.0 * PI * 70.0 * (i / 2) / sr) * 9000).toInt().toShort()
        }
        fun runBass(strength: Float): Pair<Double, Int> {
            val proc = RegaliaAudioProcessor()
            proc.eqEnabled = true
            proc.bassBoostStrength = strength
            proc.configure(AudioFormat(sr, 2, C.ENCODING_PCM_16BIT))
            proc.flush()
            proc.queueInput(pcmBuffer(input))
            val out = readShorts(proc.output)
            proc.reset()
            var maxAbs = 0
            var sumSq = 0.0
            val start = out.size / 2
            for (i in start until out.size) {
                val a = abs(out[i].toInt())
                if (a > maxAbs) maxAbs = a
                val v = out[i] / 32768.0
                sumSq += v * v
            }
            return sqrt(sumSq / (out.size - start)) to maxAbs
        }
        val (dryRms, _) = runBass(0f)
        val (boostRms, maxAbs) = runBass(1f)
        assertTrue("Expected punchy bass boost >1.6x RMS: dry=$dryRms boost=$boostRms", boostRms > dryRms * 1.6)
        assertTrue("Expected no PCM16 overflow: maxAbs=$maxAbs", maxAbs <= Short.MAX_VALUE)
    }

    @Test fun clarityEnhancerBrightensTrebleAndWidensStereo() {
        val sr = 44100
        val frames = 16384
        val input = ShortArray(frames * 2)
        for (f in 0 until frames) {
            val t = f.toDouble() / sr
            val hi = sin(2.0 * PI * 9000.0 * t) * 8000
            val side = sin(2.0 * PI * 1200.0 * t) * 4000
            input[f * 2] = (hi + side).toInt().toShort()
            input[f * 2 + 1] = (hi - side).toInt().toShort()
        }
        fun runClarity(c: Float): Pair<Double, Double> {
            val proc = RegaliaAudioProcessor()
            proc.clarityStrength = c
            proc.configure(AudioFormat(sr, 2, C.ENCODING_PCM_16BIT))
            proc.flush()
            proc.queueInput(pcmBuffer(input))
            val out = readShorts(proc.output)
            proc.reset()
            var sideSq = 0.0
            var midSq = 0.0
            val start = frames / 2
            for (f in start until frames) {
                val l = out[f * 2] / 32768.0
                val r = out[f * 2 + 1] / 32768.0
                val m = 0.5 * (l + r)
                val s = 0.5 * (l - r)
                midSq += m * m
                sideSq += s * s
            }
            return sqrt(midSq / (frames - start)) to sqrt(sideSq / (frames - start))
        }
        val (dryMid, drySide) = runClarity(0f)
        val (wetMid, wetSide) = runClarity(1f)
        assertTrue("Expected air treble boost: dryMid=$dryMid wetMid=$wetMid", wetMid > dryMid * 1.25)
        assertTrue("Expected wider stereo side: drySide=$drySide wetSide=$wetSide", wetSide > drySide * 1.25)
    }

    @Test fun float32PcmProcessingWorksWithoutNaN() {
        val sr = 44100
        val frames = 4096
        val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (f in 0 until frames) {
            val v = (sin(2.0 * PI * 100.0 * f / sr) * 0.4).toFloat()
            buf.putFloat(v)
            buf.putFloat(v)
        }
        buf.flip()
        val proc = RegaliaAudioProcessor()
        proc.eqEnabled = true
        proc.bassBoostStrength = 0.6f
        proc.clarityStrength = 0.4f
        proc.configure(AudioFormat(sr, 2, C.ENCODING_PCM_FLOAT))
        proc.flush()
        proc.queueInput(buf)
        val out = proc.output
        assertEquals(frames * 2 * 4, out.remaining())
        var nonZero = false
        while (out.hasRemaining()) {
            val s = out.float
            assertTrue("Float32 output must be finite in -1..1, got $s", s.isFinite() && s in -1f..1f)
            if (abs(s) > 0.01f) nonZero = true
        }
        assertTrue("Expected non-zero float32 output", nonZero)
        proc.reset()
    }

    @Test fun storedToneSupports8BandLevelsAndClarity() {
        val raw = """{"enabled":true,"preset":1,"levels":[7,6,2,-1,1,3,4,3],"bass":650,"clarity":0.55}"""
        val parsed = storedTone(raw)
        assertTrue(parsed.enabled)
        assertEquals(1, parsed.preset)
        assertEquals(8, parsed.levels.size)
        assertEquals(650, parsed.bass)
        assertEquals(0.55f, parsed.clarity, 1e-4f)
        assertTrue(parsed.hasActiveAudioFx)
    }

    @Test fun disabledMeteringSkipsCallbacksAndPassesThroughBitExact() {
        var calls = 0
        val processor = RegaliaAudioProcessor { calls++ }
        processor.meteringEnabled = false
        processor.configure(AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        val input = ShortArray(8192) { i -> (sin(2.0 * PI * 440.0 * (i / 2) / 44100.0) * 14000).toInt().toShort() }
        processor.queueInput(pcmBuffer(input))
        val output = readShorts(processor.output)
        assertEquals("Expected zero FFT callbacks when meteringEnabled=false", 0, calls)
        assertArrayEquals(input, output)
        processor.reset()
    }
}
