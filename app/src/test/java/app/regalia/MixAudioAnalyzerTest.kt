package app.regalia

import app.regalia.playback.PcmMixAnalyzer
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class MixAudioAnalyzerTest {

    private fun synthKickTrack(
        sampleRate: Int,
        durationSec: Int,
        bpm: Double,
        amplitude: Double = 0.7,
        leadingSilenceSec: Double = 0.0,
        trailingSilenceSec: Double = 0.0
    ): ShortArray {
        val total = sampleRate * durationSec
        val out = ShortArray(total)
        val beatSamples = sampleRate * (60.0 / bpm)
        val startSample = (leadingSilenceSec * sampleRate).toInt()
        val endSample = total - (trailingSilenceSec * sampleRate).toInt()
        for (i in startSample until endSample) {
            val posInBeat = (i - startSample) % beatSamples
            val tBeat = posInBeat / sampleRate.toDouble()
            // Punchy exponential-decay kick sweep (140Hz -> 50Hz)
            val env = exp(-tBeat * 24.0)
            val freq = 50.0 + 90.0 * exp(-tBeat * 30.0)
            val kick = sin(2.0 * PI * freq * tBeat) * env * amplitude
            // Light steady hi-hat/click on off-beat
            val sample = kick.coerceIn(-1.0, 1.0)
            out[i] = (sample * 32767.0).toInt().toShort()
        }
        return out
    }

    private fun synthChordTrack(
        sampleRate: Int,
        durationSec: Int,
        freqsHz: DoubleArray,
        amplitude: Double = 0.35
    ): ShortArray {
        val total = sampleRate * durationSec
        val out = ShortArray(total)
        val perFreq = amplitude / freqsHz.size
        for (i in 0 until total) {
            val t = i.toDouble() / sampleRate.toDouble()
            var s = 0.0
            for (f in freqsHz) {
                s += sin(2.0 * PI * f * t) * perFreq
            }
            out[i] = (s.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort()
        }
        return out
    }

    @Test fun detectsBpmAccuratelyFor120And128Bpm() {
        val sr = 22050
        val pcm120 = synthKickTrack(sr, 24, bpm = 120.0)
        val prof120 = PcmMixAnalyzer.analyzeWindows(
            trackId = "t120",
            introPcm = pcm120,
            introStartMs = 0L,
            outroPcm = pcm120,
            outroStartMs = 96_000L,
            sampleRate = sr,
            durationMs = 120_000L
        )
        assertTrue("Expected ~120 BPM, got ${prof120.bpm}", abs(prof120.bpm - 120f) <= 2.5f)
        assertTrue("Expected decent BPM confidence, got ${prof120.bpmConfidence}", prof120.bpmConfidence > 0.25f)

        val pcm128 = synthKickTrack(sr, 24, bpm = 128.0)
        val prof128 = PcmMixAnalyzer.analyzeWindows(
            trackId = "t128",
            introPcm = pcm128,
            introStartMs = 0L,
            outroPcm = pcm128,
            outroStartMs = 96_000L,
            sampleRate = sr,
            durationMs = 120_000L
        )
        assertTrue("Expected ~128 BPM, got ${prof128.bpm}", abs(prof128.bpm - 128f) <= 2.5f)
    }

    @Test fun trimsLeadingAndTrailingSilenceForCuePoints() {
        val sr = 22050
        val intro = synthKickTrack(sr, 20, bpm = 120.0, leadingSilenceSec = 3.0)
        val outro = synthKickTrack(sr, 24, bpm = 120.0, trailingSilenceSec = 6.0)
        val durationMs = 180_000L
        val outroStartMs = durationMs - 24_000L
        val prof = PcmMixAnalyzer.analyzeWindows(
            trackId = "cue",
            introPcm = intro,
            introStartMs = 0L,
            outroPcm = outro,
            outroStartMs = outroStartMs,
            sampleRate = sr,
            durationMs = durationMs
        )
        assertTrue("Expected cueInMs near ~3000ms, got ${prof.cueInMs}", prof.cueInMs in 2_400L..3_600L)
        assertTrue(
            "Expected cueOutMs well before trailing 6s silence (<=174000ms), got ${prof.cueOutMs}",
            prof.cueOutMs <= durationMs - 6_000L
        )
        assertEquals(32, prof.introEnvelope.size)
        assertEquals(32, prof.outroEnvelope.size)
    }

    @Test fun detectsLoudnessDeltaAndCamelotKey() {
        val sr = 22050
        // C major triad (C4=261.63, E4=329.63, G4=392.00) -> 8B
        val cMajLoud = synthChordTrack(sr, 12, doubleArrayOf(261.63, 329.63, 392.00), amplitude = 0.70)
        val cMajQuiet = synthChordTrack(sr, 12, doubleArrayOf(261.63, 329.63, 392.00), amplitude = 0.175)

        val pLoud = PcmMixAnalyzer.analyzeWindows("loud", cMajLoud, 0L, cMajLoud, 88_000L, sr, 100_000L)
        val pQuiet = PcmMixAnalyzer.analyzeWindows("quiet", cMajQuiet, 0L, cMajQuiet, 88_000L, sr, 100_000L)

        // ~4x amplitude difference should be ~12 dB
        val dbDiff = pLoud.loudnessRmsDb - pQuiet.loudnessRmsDb
        assertTrue("Expected ~12 dB loudness delta, got $dbDiff", dbDiff in 9.5f..14.5f)
        assertTrue("Expected valid Camelot key, got '${pLoud.camelot}'", pLoud.camelot.isNotBlank())
        assertEquals("8B", pLoud.camelot)
    }

    @Test fun distinguishesVocalBandEnergy() {
        val sr = 22050
        // Low bass sine (90Hz) vs mid-vocal sine (1100Hz)
        val bassOnly = synthChordTrack(sr, 8, doubleArrayOf(90.0), amplitude = 0.5)
        val midVocal = synthChordTrack(sr, 8, doubleArrayOf(1100.0), amplitude = 0.5)

        val pBass = PcmMixAnalyzer.analyzeWindows("bass", bassOnly, 0L, bassOnly, 52_000L, sr, 60_000L)
        val pVocal = PcmMixAnalyzer.analyzeWindows("vocal", midVocal, 0L, midVocal, 52_000L, sr, 60_000L)

        assertTrue(
            "Expected vocal track ratio (${pVocal.outroVocalRatio}) > bass track ratio (${pBass.outroVocalRatio})",
            pVocal.outroVocalRatio > 0.7f && pBass.outroVocalRatio < 0.2f
        )
    }
}
