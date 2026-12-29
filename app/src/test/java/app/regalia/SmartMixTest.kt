package app.regalia

import app.regalia.data.CrossfadeMode
import app.regalia.data.SmartMixLength
import app.regalia.domain.Track
import app.regalia.domain.TrackFeatures
import app.regalia.domain.TrackMixProfile
import app.regalia.playback.MixCurve
import app.regalia.playback.SmartMixEngine
import app.regalia.playback.TransitionStyle
import org.junit.Assert.*
import org.junit.Test

class SmartMixTest {

    private fun track(id: String, artist: String = "Kaito", album: String = ""): Track = Track(
        id = id,
        title = "Track $id",
        artist = artist,
        url = "https://soundcloud.com/kaito/$id",
        duration = 210_000L,
        album = album
    )

    @Test fun detectOutroSilenceFindsQuietTailAndCapsSafely() {
        val loud = List(80) { 0.72f }
        val quietTail = List(20) { 0.04f }
        val silenceMs = SmartMixEngine.detectOutroSilenceMs(loud + quietTail, 200_000L)
        assertTrue("Expected ~40s trimmed down near cap, got $silenceMs", silenceMs in 17_000L..18_000L)

        val shortQuietTail = List(94) { 0.7f } + List(6) { 0.02f }
        val shortMs = SmartMixEngine.detectOutroSilenceMs(shortQuietTail, 200_000L)
        assertTrue("Expected ~12s quiet tail, got $shortMs", shortMs in 10_000L..14_000L)

        val loudToEnd = List(100) { 0.65f }
        assertEquals(0L, SmartMixEngine.detectOutroSilenceMs(loudToEnd, 200_000L))
        assertEquals(0L, SmartMixEngine.detectOutroSilenceMs(emptyList(), 200_000L))
    }

    @Test fun detectIntroSkipFindsQuietLeadInAndLeavesBreathingRoom() {
        val intro = List(4) { 0.01f } + List(96) { 0.65f }
        val skipMs = SmartMixEngine.detectIntroSkipMs(intro, 100_000L)
        assertTrue("Expected ~3850ms lead-in skip, got $skipMs", skipMs in 3_000L..4_500L)

        val loudStart = List(100) { 0.6f }
        assertEquals(0L, SmartMixEngine.detectIntroSkipMs(loudStart, 100_000L))
    }

    @Test fun gaplessAlbumConsecutiveRulesMatchExpectations() {
        val t1 = track("sc:1", artist = "Daft Punk", album = "Discovery")
        val t2 = track("sc:2", artist = "Daft Punk", album = "Discovery")
        val t3 = track("sc:3", artist = "Other", album = "Discovery")
        val t4 = track("sc:4", artist = "Daft Punk", album = "Homework")

        assertTrue(SmartMixEngine.isSameAlbumConsecutive(t1, t2, shuffleEnabled = false, currentIndex = 0, nextIndex = 1))
        assertFalse(SmartMixEngine.isSameAlbumConsecutive(t1, t2, shuffleEnabled = true, currentIndex = 0, nextIndex = 1))
        assertFalse(SmartMixEngine.isSameAlbumConsecutive(t1, t2, shuffleEnabled = false, currentIndex = 0, nextIndex = 3))
        assertFalse(SmartMixEngine.isSameAlbumConsecutive(t1, t3, shuffleEnabled = false, currentIndex = 0, nextIndex = 1))
        assertFalse(SmartMixEngine.isSameAlbumConsecutive(t1, t4, shuffleEnabled = false, currentIndex = 0, nextIndex = 1))
        assertFalse(SmartMixEngine.isSameAlbumConsecutive(track("sc:5"), track("sc:6"), false, 0, 1))
    }

    @Test fun planTransitionCoversAllFiveModesAndAlbumOverride() {
        val a = track("sc:1", artist = "Kaito", album = "Nightfall")
        val b = track("sc:2", artist = "Kaito", album = "Nightfall")
        val c = track("sc:3", artist = "Mora", album = "Sunrise")
        val bars = List(100) { 0.65f }

        val off = SmartMixEngine.planTransition(
            CrossfadeMode.OFF, 6, true, a, c, null, null, 200_000L, 200_000L, bars, bars, false, 0, 1
        )
        assertFalse(off.shouldMix)

        val gapless = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L, bars, bars, false, 0, 1
        )
        assertFalse(gapless.shouldMix)
        assertEquals("gapless_album", gapless.reason)

        val djOverride = SmartMixEngine.planTransition(
            CrossfadeMode.CLUB_DJ, 6, true, a, b,
            TrackFeatures("sc:1", bpm = 128, energy = 0.8f),
            TrackFeatures("sc:2", bpm = 128, energy = 0.82f),
            200_000L, 200_000L, bars, bars, false, 0, 1
        )
        assertTrue(djOverride.shouldMix)
        assertTrue(djOverride.bassSwap)
        assertEquals(MixCurve.DJ_CURVE, djOverride.curve)

        val smooth = SmartMixEngine.planTransition(
            CrossfadeMode.SMOOTH, 6, true, a, c, null, null, 200_000L, 200_000L, bars, bars, false, 0, 1
        )
        assertTrue(smooth.shouldMix)
        assertFalse(smooth.bassSwap)
        assertEquals(MixCurve.S_CURVE, smooth.curve)
        assertEquals(8_000L, smooth.fadeMs)

        val manual = SmartMixEngine.planTransition(
            CrossfadeMode.MANUAL, 4, true, a, c, null, null, 200_000L, 200_000L, bars, bars, false, 0, 1
        )
        assertTrue(manual.shouldMix)
        assertEquals(4_000L, manual.fadeMs)
        assertEquals(MixCurve.EQUAL_POWER, manual.curve)
        assertFalse(manual.bassSwap)

        val smartEnergy = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, c,
            TrackFeatures("sc:1", bpm = 130, energy = 0.85f),
            TrackFeatures("sc:3", bpm = 126, energy = 0.78f),
            200_000L, 200_000L, bars, bars, false, 0, 1
        )
        assertTrue(smartEnergy.shouldMix)
        assertTrue(smartEnergy.bassSwap)
        assertEquals("smart_energy", smartEnergy.reason)
    }

    @Test fun sampleEnvelopeStaysBoundedAndSwapsBassOnlyWhenEnabled() {
        for (curve in MixCurve.entries) {
            val start = SmartMixEngine.sampleEnvelope(0f, curve, bassSwap = false)
            val mid = SmartMixEngine.sampleEnvelope(0.5f, curve, bassSwap = false)
            val end = SmartMixEngine.sampleEnvelope(1f, curve, bassSwap = false)
            assertEquals(1f, start.outGain, 0.01f)
            assertEquals(0f, start.inGain, 0.01f)
            assertEquals(0f, end.outGain, 0.01f)
            assertEquals(1f, end.inGain, 0.01f)
            assertTrue(mid.outGain in 0.4f..1f)
            assertTrue(mid.inGain in 0.4f..1f)
            assertEquals(0f, mid.outHighPassHz, 0.001f)
            assertEquals(0f, mid.inHighPassHz, 0.001f)
        }

        val djMid = SmartMixEngine.sampleEnvelope(0.45f, MixCurve.DJ_CURVE, bassSwap = true)
        assertTrue("Expected outgoing HPF active at mid-transition", djMid.outHighPassHz > 100f)
        assertTrue("Expected incoming HPF active before handover", djMid.inHighPassHz > 20f)

        val djLate = SmartMixEngine.sampleEnvelope(0.85f, MixCurve.DJ_CURVE, bassSwap = true)
        assertEquals("Expected incoming HPF bypassed after handover", 0f, djLate.inHighPassHz, 0.001f)
        assertTrue("Expected outgoing LPF rolling off tail", djLate.outLowPassHz in 5_000f..18_000f)
    }

    @Test fun proAutoMixSelectsBeatmatchEchoAndVocalCarveProperly() {
        val a = track("sc:a", artist = "One", album = "A1")
        val b = track("sc:b", artist = "Two", album = "B2")
        val bars = emptyList<Float>()

        // Compatible BPM (124 vs 128) + compatible Camelot (8A -> 9A) + vocal overlap
        val profA = TrackMixProfile(
            trackId = "sc:a", bpm = 124f, bpmConfidence = 0.85f, beatPhaseMs = 100L,
            camelot = "8A", keyConfidence = 0.7f, cueInMs = 500L, cueOutMs = 191_000L,
            loudnessRmsDb = -10f, introVocalRatio = 0.2f, outroVocalRatio = 0.65f,
            introEnergy = 0.6f, outroEnergy = 0.75f, analyzedAt = 1L
        )
        val profB = TrackMixProfile(
            trackId = "sc:b", bpm = 128f, bpmConfidence = 0.85f, beatPhaseMs = 50L,
            camelot = "9A", keyConfidence = 0.7f, cueInMs = 1_200L, cueOutMs = 195_000L,
            loudnessRmsDb = -14f, introVocalRatio = 0.62f, outroVocalRatio = 0.2f,
            introEnergy = 0.7f, outroEnergy = 0.7f, analyzedAt = 1L
        )

        val beatmatchPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            bars, bars, false, 0, 1, currentProfile = profA, nextProfile = profB
        )
        assertTrue(beatmatchPlan.shouldMix)
        assertTrue(beatmatchPlan.beatMatched)
        assertEquals(TransitionStyle.BEATMATCH_BASS_SWAP, beatmatchPlan.style)
        assertEquals(124f / 128f, beatmatchPlan.tempoRatioIn, 0.005f)
        assertEquals(1_200L, beatmatchPlan.introSkipMs)
        assertTrue("Expected vocal mid-scoop active", beatmatchPlan.vocalCarveDb < -3f)
        assertTrue("Expected positive gain trim for quieter track B", beatmatchPlan.inGainTrim > 1.2f)

        val midEnv = SmartMixEngine.sampleProEnvelope(0.5f, beatmatchPlan)
        assertTrue("Expected mid scoop applied at mid-transition", midEnv.outMidScoopDb < -2f)

        // Half/double-time beatmatch (70 vs 140 BPM)
        val profHalf = profA.copy(bpm = 70f)
        val profDouble = profB.copy(bpm = 140f)
        val halfPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            bars, bars, false, 0, 1, currentProfile = profHalf, nextProfile = profDouble
        )
        assertTrue(halfPlan.beatMatched)
        assertEquals(1.0f, halfPlan.tempoRatioIn, 0.01f)

        // Incompatible BPM clash -> ECHO_WASHOUT
        val profClash = profB.copy(bpm = 96f, camelot = "2A")
        val echoPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            bars, bars, false, 0, 1, currentProfile = profA, nextProfile = profClash
        )
        assertFalse(echoPlan.beatMatched)
        assertEquals(TransitionStyle.ECHO_WASHOUT, echoPlan.style)
        val echoMid = SmartMixEngine.sampleProEnvelope(0.4f, echoPlan)
        assertTrue("Expected echo washout wet active", echoMid.outEchoWet > 0.2f)
        assertTrue("Expected outgoing HPF sweeping during echo washout", echoMid.outHighPassHz > 100f)

        // Calm beatless ambient -> SMOOTH_AMBIENT
        val profCalmA = profA.copy(bpm = 0f, bpmConfidence = 0.05f, outroEnergy = 0.25f)
        val profCalmB = profB.copy(bpm = 0f, bpmConfidence = 0.05f, introEnergy = 0.28f)
        val calmPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            bars, bars, false, 0, 1, currentProfile = profCalmA, nextProfile = profCalmB
        )
        assertEquals(TransitionStyle.SMOOTH_AMBIENT, calmPlan.style)
        assertFalse(calmPlan.bassSwap)
    }

    @Test fun djSessionUpgradesOffAndManualToAdaptiveMix() {
        val a = track("sc:a", artist = "One", album = "A1")
        val b = track("sc:b", artist = "Two", album = "B2")
        val profA = TrackMixProfile(
            trackId = "sc:a", bpm = 124f, bpmConfidence = 0.85f, beatPhaseMs = 100L,
            camelot = "8A", keyConfidence = 0.7f, cueInMs = 500L, cueOutMs = 191_000L,
            loudnessRmsDb = -10f, introEnergy = 0.6f, outroEnergy = 0.75f, analyzedAt = 1L
        )
        val profB = TrackMixProfile(
            trackId = "sc:b", bpm = 126f, bpmConfidence = 0.85f, beatPhaseMs = 50L,
            camelot = "9A", keyConfidence = 0.7f, cueInMs = 800L, cueOutMs = 195_000L,
            loudnessRmsDb = -11f, introEnergy = 0.7f, outroEnergy = 0.7f, analyzedAt = 1L
        )

        val fromOff = SmartMixEngine.planTransition(
            CrossfadeMode.OFF, 4, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1, profA, profB, djSession = true
        )
        assertTrue(fromOff.shouldMix)
        assertTrue(fromOff.beatMatched)
        assertEquals(TransitionStyle.BEATMATCH_BASS_SWAP, fromOff.style)

        val fromManual = SmartMixEngine.planTransition(
            CrossfadeMode.MANUAL, 3, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1, profA, profB, djSession = true
        )
        assertTrue(fromManual.shouldMix)
        assertEquals(TransitionStyle.BEATMATCH_BASS_SWAP, fromManual.style)
    }

    @Test fun phaseAlignedIntroStartSnapsToIncomingBeatGrid() {
        val aligned = SmartMixEngine.computePhaseAlignedIntroStartMs(
            triggerElapsedMs = 180_100L,
            beatPhaseOutMs = 100L,
            outBeatPeriodMs = 500.0,
            rawCueInMs = 1_180L,
            beatPhaseInMs = 50L,
            inBeatPeriodMs = 500.0,
            tempoRatioIn = 1.0f,
            nextDurationMs = 200_000L
        )
        assertEquals(1_050L, aligned)
    }

    @Test fun quickPivotTransitionUsesEchoWashout() {
        val profA = TrackMixProfile(
            trackId = "sc:a", bpm = 120f, bpmConfidence = 0.9f, camelot = "8A",
            loudnessRmsDb = -10f, analyzedAt = 1L
        )
        val profB = TrackMixProfile(
            trackId = "sc:b", bpm = 92f, bpmConfidence = 0.9f, camelot = "2B",
            cueInMs = 600L, loudnessRmsDb = -13f, analyzedAt = 1L
        )
        val pivot = SmartMixEngine.planQuickPivotTransition(profA, profB, null, null, nextDurationMs = 190_000L)
        assertTrue(pivot.shouldMix)
        assertEquals(TransitionStyle.ECHO_WASHOUT, pivot.style)
        assertEquals(2_200L, pivot.fadeMs)
        assertEquals(600L, pivot.introSkipMs)
        assertTrue(pivot.inGainTrim > 1.1f)
    }

    @Test fun smartMixLengthScalesTransitionDurationAndTriggerWindow() {
        val a = track("sc:a", artist = "One", album = "A1")
        val b = track("sc:b", artist = "Two", album = "B2")
        val profA = TrackMixProfile(
            trackId = "sc:a", bpm = 126f, bpmConfidence = 0.9f, beatPhaseMs = 80L,
            camelot = "8A", cueInMs = 200L, cueOutMs = 190_000L,
            loudnessRmsDb = -10f, introEnergy = 0.6f, outroEnergy = 0.72f, analyzedAt = 1L
        )
        val profB = TrackMixProfile(
            trackId = "sc:b", bpm = 126f, bpmConfidence = 0.9f, beatPhaseMs = 80L,
            camelot = "8A", cueInMs = 200L, cueOutMs = 190_000L,
            loudnessRmsDb = -10f, introEnergy = 0.72f, outroEnergy = 0.72f, analyzedAt = 1L
        )
        val shortPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1, profA, profB, smartLength = SmartMixLength.SHORT
        )
        val balPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1, profA, profB, smartLength = SmartMixLength.BALANCED
        )
        val longPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1, profA, profB, smartLength = SmartMixLength.LONG_DJ
        )
        assertTrue("Expected SHORT < BALANCED < LONG_DJ: ${shortPlan.fadeMs} / ${balPlan.fadeMs} / ${longPlan.fadeMs}",
            shortPlan.fadeMs < balPlan.fadeMs && balPlan.fadeMs < longPlan.fadeMs)
        assertTrue("Expected LONG_DJ trigger earlier than SHORT",
            longPlan.outroTriggerRemainingMs > shortPlan.outroTriggerRemainingMs)
    }

    @Test fun smartMixSelectsFilterSweepHpfBuildVinylBrakeAndCleanDropIn() {
        val a = track("sc:a", artist = "One", album = "A1")
        val b = track("sc:b", artist = "Two", album = "B2")
        val baseA = TrackMixProfile(
            trackId = "sc:a", bpm = 128f, bpmConfidence = 0.9f, beatPhaseMs = 80L,
            camelot = "8A", cueInMs = 200L, cueOutMs = 186_000L,
            loudnessRmsDb = -10f, introEnergy = 0.6f, outroEnergy = 0.60f, analyzedAt = 1L
        )
        val baseB = TrackMixProfile(
            trackId = "sc:b", bpm = 128f, bpmConfidence = 0.9f, beatPhaseMs = 80L,
            camelot = "9A", cueInMs = 200L, cueOutMs = 190_000L,
            loudnessRmsDb = -10f, introEnergy = 0.78f, outroEnergy = 0.72f, analyzedAt = 1L
        )

        val hpfPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1, baseA, baseB, smartCreative = true
        )
        assertEquals(TransitionStyle.HPF_BUILD_DROP, hpfPlan.style)
        val hpfEnv = SmartMixEngine.sampleProEnvelope(0.5f, hpfPlan)
        assertTrue("Expected rising HPF + resonance", hpfEnv.outHighPassHz > 150f && hpfEnv.filterQ > 1.0f)

        val filterPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1,
            baseA.copy(outroEnergy = 0.65f), baseB.copy(introEnergy = 0.75f), smartCreative = true
        )
        assertEquals(TransitionStyle.FILTER_SWEEP_DROP, filterPlan.style)
        val sweepEnv = SmartMixEngine.sampleProEnvelope(0.45f, filterPlan)
        assertTrue("Expected LPF sweeping down with resonance", sweepEnv.outLowPassHz in 650f..14_000f && sweepEnv.filterQ > 1.0f)

        val vinylPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1,
            baseA.copy(bpm = 132f), baseB.copy(bpm = 90f, camelot = "2A", introEnergy = 0.72f),
            smartCreative = true
        )
        assertEquals(TransitionStyle.VINYL_BRAKE_DROP, vinylPlan.style)
        val brakeEnv = SmartMixEngine.sampleProEnvelope(0.65f, vinylPlan)
        assertTrue("Expected vinyl slowdown speed < 0.7f, got ${brakeEnv.outSpeedMultiplier}", brakeEnv.outSpeedMultiplier < 0.7f)

        val cleanDropPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1,
            baseA.copy(outroEnergy = 0.30f), baseB.copy(introEnergy = 0.70f), smartCreative = true
        )
        assertEquals(TransitionStyle.CLEAN_DROP_IN, cleanDropPlan.style)
    }

    @Test fun smartMixCleanCharacterDisablesCreativeShowEffects() {
        val a = track("sc:a", artist = "One", album = "A1")
        val b = track("sc:b", artist = "Two", album = "B2")
        val profA = TrackMixProfile(
            trackId = "sc:a", bpm = 132f, bpmConfidence = 0.9f, camelot = "8A",
            cueOutMs = 186_000L, outroEnergy = 0.60f, analyzedAt = 1L
        )
        val profB = TrackMixProfile(
            trackId = "sc:b", bpm = 90f, bpmConfidence = 0.9f, camelot = "2A",
            introEnergy = 0.72f, analyzedAt = 1L
        )
        val cleanPlan = SmartMixEngine.planTransition(
            CrossfadeMode.SMART, 6, true, a, b, null, null, 200_000L, 200_000L,
            emptyList(), emptyList(), false, 0, 1, profA, profB, smartCreative = false
        )
        assertEquals(TransitionStyle.ECHO_WASHOUT, cleanPlan.style)
    }
}
