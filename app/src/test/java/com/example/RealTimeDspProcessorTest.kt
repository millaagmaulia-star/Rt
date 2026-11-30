package com.example

import com.example.audio.DspParameters
import com.example.audio.VocalDspEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class RealTimeDspProcessorTest {

    @Test
    fun `monitor mute zeroes stereo output while still metering input`() {
        val engine = VocalDspEngine(48000f)
        val input = ShortArray(384) { i ->
            (sin(2.0 * PI * 1000.0 * i / 48000.0) * 16000.0).toInt().toShort()
        }
        val output = ShortArray(384 * 2) { 123 }
        engine.applyParameters(DspParameters.dynamicRadio().copy(monitorMuteEnabled = true))

        val vu = engine.processBuffer(input, 384, output)

        assertTrue("Expected positive VU level for active input", vu > 0.3f)
        assertTrue(
            "Expected all stereo samples to be zero when monitor mute is enabled",
            output.all { it == 0.toShort() },
        )
    }

    @Test
    fun `bypass outputs raw dual mono dry signal`() {
        val engine = VocalDspEngine(48000f)
        val input = ShortArray(384) { i ->
            (sin(2.0 * PI * 800.0 * i / 48000.0) * 10000.0).toInt().toShort()
        }
        val output = ShortArray(384 * 2)
        engine.applyParameters(DspParameters.liveKaraoke().copy(bypassEnabled = true))

        engine.processBuffer(input, 384, output)

        for (i in 0 until 384) {
            val l = output[i * 2]
            val r = output[i * 2 + 1]
            assertEquals("Bypass left and right must be identical dual-mono", l, r)
            assertTrue("Bypass sample should closely match raw input", abs(l - input[i]) <= 2)
        }
    }

    @Test
    fun `wide side schroeder reverb creates stereo side spread from mono vocal`() {
        val engine = VocalDspEngine(48000f)
        // Feed 4000 samples (> 25ms pre-delay + tank fill) so reverb tail builds cleanly
        val input = ShortArray(4000) { i ->
            if (i < 1600) {
                (sin(2.0 * PI * 440.0 * i / 48000.0) * 14000.0).toInt().toShort()
            } else {
                0
            }
        }
        val output = ShortArray(4000 * 2)
        engine.applyParameters(
            DspParameters.liveKaraoke().copy(
                reverbMix = 0.45f,
                stereoWidth = 1.0f,
                reverbSize = 0.85f,
            ),
        )

        engine.processBuffer(input, 4000, output)

        var sideEnergyCount = 0
        for (i in 1800 until 4000) {
            val l = output[i * 2].toInt()
            val r = output[i * 2 + 1].toInt()
            if (abs(l - r) > 40) sideEnergyCount++
        }
        assertTrue("Expected wide stereo reverb side energy after pre-delay", sideEnergyCount > 500)
    }

    @Test
    fun `master brickwall soft limiter enforces -0_5 dB ceiling on hot input`() {
        val engine = VocalDspEngine(48000f)
        val input = ShortArray(384) { Short.MAX_VALUE }
        val output = ShortArray(384 * 2)
        engine.applyParameters(
            DspParameters.dynamicRadio().copy(
                preampBoostDb = 20f,
                noiseGateEnabled = false,
            ),
        )

        engine.processBuffer(input, 384, output)

        val peak = output.maxOf { abs(it.toInt()) }
        val ceilingPcm = (0.945f * 32767f).toInt()
        assertTrue("Expected peak <= -0.5 dB ceiling ($ceilingPcm), got $peak", peak <= ceilingPcm)
    }
}
