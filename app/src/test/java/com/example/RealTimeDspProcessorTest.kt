package com.example

import com.example.audio.DspParameters
import com.example.audio.RealTimeDspProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class RealTimeDspProcessorTest {

    @Test
    fun `monitor mute zeroes stereo output while still metering input`() {
        val processor = RealTimeDspProcessor(48000f)
        val input = ShortArray(480) { i ->
            (sin(2.0 * PI * 1000.0 * i / 48000.0) * 16000.0).toInt().toShort()
        }
        val output = ShortArray(480 * 2) { 123 }
        val params = DspParameters.vocalClear().copy(monitorMuteEnabled = true)
        processor.updateEq(params.eqGainsDb)

        val vu = processor.processBuffer(input, 480, output, params)

        assertTrue("Expected positive VU level for active input", vu > 0.3f)
        assertTrue("Expected all stereo samples to be zero when monitor mute is enabled", output.all { it == 0.toShort() })
    }

    @Test
    fun `haas stereo widener creates distinct left and right channels`() {
        val processor = RealTimeDspProcessor(48000f)
        val input = ShortArray(960) { i ->
            (sin(2.0 * PI * 600.0 * i / 48000.0) * 12000.0).toInt().toShort()
        }
        val output = ShortArray(960 * 2)
        val params = DspParameters.reset().copy(stereoWidth = 0.8f, noiseReductionEnabled = false)
        processor.updateEq(params.eqGainsDb)

        processor.processBuffer(input, 960, output, params)

        var diffCount = 0
        for (i in 480 until 960) {
            val l = output[i * 2].toInt()
            val r = output[i * 2 + 1].toInt()
            if (abs(l - r) > 50) diffCount++
        }
        assertTrue("Expected stereo L/R separation from Haas widener", diffCount > 100)
    }

    @Test
    fun `soft limiter prevents digital clipping on hot input`() {
        val processor = RealTimeDspProcessor(48000f)
        val input = ShortArray(480) { Short.MAX_VALUE }
        val output = ShortArray(480 * 2)
        val params = DspParameters.reset().copy(micGain = 2.5f, noiseReductionEnabled = false)
        processor.updateEq(params.eqGainsDb)

        processor.processBuffer(input, 480, output, params)

        val peak = output.maxOf { abs(it.toInt()) }
        assertTrue("Expected soft limiter peak below Short.MAX_VALUE, got $peak", peak < 32767)
    }
}
