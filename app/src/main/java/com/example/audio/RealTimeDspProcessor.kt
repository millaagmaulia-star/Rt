package com.example.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Real-time zero-allocation PCM DSP processor:
 * 1. Input VU metering (RMS + peak)
 * 2. 85Hz High-Pass Filter (rumble/hum removal)
 * 3. Smooth Noise Gate (hiss suppression)
 * 4. 5-Band Parametric/Shelving Biquad EQ (80Hz, 250Hz, 1kHz, 4kHz, 12kHz)
 * 5. Vocal Compressor + Soft Limiter (anti-clipping)
 * 6. Haas Effect Stereo Widener (Mono -> Wide Stereo)
 */
class RealTimeDspProcessor(
    private val sampleRate: Float = 48000f,
) {
    private val hpf85 = BiquadFilter().apply {
        configureHighPass(sampleRate, 85f, 0.7071f)
    }

    private val eqBands = Array(5) { BiquadFilter() }

    // Noise gate state
    private var gateEnvelope = 0f
    private var gateGain = 1f
    private val gateAttack = exp(-1.0 / (0.002 * sampleRate)).toFloat()
    private val gateRelease = exp(-1.0 / (0.085 * sampleRate)).toFloat()
    private val gateOpenThreshold = 0.0055f  // ~ -45 dBFS
    private val gateCloseThreshold = 0.0032f // ~ -50 dBFS (hysteresis)

    // Compressor state
    private var compEnvelope = 0f
    private val compAttack = exp(-1.0 / (0.003 * sampleRate)).toFloat()
    private val compRelease = exp(-1.0 / (0.080 * sampleRate)).toFloat()

    // Haas Effect circular ring buffer (up to 25 ms at 48 kHz = 1200 samples)
    private val delayCapacity = (0.025f * sampleRate).toInt().coerceAtLeast(1024)
    private val haasRingBuffer = FloatArray(delayCapacity)
    private var writeIndex = 0

    // Cached EQ gains to avoid recalculating coefficients unless changed
    private val lastEqGains = FloatArray(5) { Float.NaN }

    fun updateEq(eqGainsDb: List<Float>) {
        if (eqGainsDb.size < 5) return
        for (i in 0 until 5) {
            val targetGain = eqGainsDb[i].coerceIn(-12f, 12f)
            if (targetGain != lastEqGains[i]) {
                lastEqGains[i] = targetGain
                val freq = DspParameters.BAND_FREQUENCIES_HZ[i]
                when (i) {
                    0 -> eqBands[i].configureLowShelf(sampleRate, freq, targetGain, 0.7071f)
                    1 -> eqBands[i].configurePeaking(sampleRate, freq, targetGain, 1.1f)
                    2 -> eqBands[i].configurePeaking(sampleRate, freq, targetGain, 1.0f)
                    3 -> eqBands[i].configurePeaking(sampleRate, freq, targetGain, 1.1f)
                    4 -> eqBands[i].configureHighShelf(sampleRate, freq, targetGain, 0.7071f)
                }
            }
        }
    }

    fun resetStates() {
        hpf85.resetState()
        for (band in eqBands) band.resetState()
        haasRingBuffer.fill(0f)
        writeIndex = 0
        gateEnvelope = 0f
        gateGain = 1f
        compEnvelope = 0f
    }

    /**
     * Processes [numSamples] mono PCM-16 input samples and writes interleaved stereo PCM-16
     * (2 * [numSamples]) into [outputStereo].
     *
     * @return Normalized input VU level in [0f, 1f]
     */
    fun processBuffer(
        inputMono: ShortArray,
        numSamples: Int,
        outputStereo: ShortArray,
        params: DspParameters,
    ): Float {
        if (numSamples <= 0) return 0f

        var sumSquares = 0.0
        val gain = params.micGain.coerceIn(0f, 2.5f)
        val width = params.stereoWidth.coerceIn(0f, 1f)
        val nrEnabled = params.noiseReductionEnabled
        val muteOut = params.monitorMuteEnabled

        // Haas delay between 0 and 16 ms based on stereoWidth
        val delaySamples = ((width * 0.016f) * sampleRate).toInt().coerceIn(1, delayCapacity - 1)
        val crossBlend = 0.14f * width

        for (i in 0 until numSamples) {
            var sample = inputMono[i] / 32768.0f

            // Measure input level after Mic Gain for responsive VU meter
            val gainedInput = sample * gain
            sumSquares += (gainedInput * gainedInput).toDouble()

            sample = gainedInput

            // 1. High-Pass Filter (85Hz) + Smooth Noise Gate
            if (nrEnabled) {
                sample = hpf85.processSample(sample)

                val absLevel = abs(sample)
                gateEnvelope = if (absLevel > gateEnvelope) {
                    gateAttack * gateEnvelope + (1f - gateAttack) * absLevel
                } else {
                    gateRelease * gateEnvelope + (1f - gateRelease) * absLevel
                }

                val targetGate = when {
                    gateEnvelope >= gateOpenThreshold -> 1.0f
                    gateEnvelope <= gateCloseThreshold -> 0.06f // Soft floor prevents abrupt tail cutoff
                    else -> {
                        val t = (gateEnvelope - gateCloseThreshold) /
                            (gateOpenThreshold - gateCloseThreshold)
                        0.06f + 0.94f * t
                    }
                }
                gateGain = if (targetGate > gateGain) {
                    0.85f * gateGain + 0.15f * targetGate
                } else {
                    0.996f * gateGain + 0.004f * targetGate
                }
                sample *= gateGain
            }

            // 2. 5-Band Biquad Equalizer
            sample = eqBands[0].processSample(sample)
            sample = eqBands[1].processSample(sample)
            sample = eqBands[2].processSample(sample)
            sample = eqBands[3].processSample(sample)
            sample = eqBands[4].processSample(sample)

            // 3. Vocal Compressor + Soft Limiter
            val level = abs(sample)
            compEnvelope = if (level > compEnvelope) {
                compAttack * compEnvelope + (1f - compAttack) * level
            } else {
                compRelease * compEnvelope + (1f - compRelease) * level
            }

            val compThreshold = 0.25f // -12 dBFS
            if (compEnvelope > compThreshold) {
                val excess = compEnvelope - compThreshold
                val compressedLevel = compThreshold + excess / 3.2f
                val compRatioGain = compressedLevel / (compEnvelope + 1e-6f)
                sample *= compRatioGain
            }

            // Makeup + Soft-knee tanh brickwall limiter
            sample *= 1.15f
            if (abs(sample) > 0.70f) {
                sample = tanh(sample.toDouble()).toFloat() * 0.96f
            }
            sample = sample.coerceIn(-0.98f, 0.98f)

            // 4. Stereo Widener (Haas Effect)
            haasRingBuffer[writeIndex] = sample
            var readIndex = writeIndex - delaySamples
            if (readIndex < 0) readIndex += delayCapacity
            val delayed = haasRingBuffer[readIndex]

            writeIndex++
            if (writeIndex >= delayCapacity) writeIndex = 0

            val outIdx = i * 2
            if (muteOut) {
                outputStereo[outIdx] = 0
                outputStereo[outIdx + 1] = 0
            } else if (width <= 0.01f) {
                val pcm = (sample * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                outputStereo[outIdx] = pcm
                outputStereo[outIdx + 1] = pcm
            } else {
                val diff = sample - delayed
                val rightMix = (1f - width) * sample + width * delayed
                val left = (sample + crossBlend * diff).coerceIn(-0.99f, 0.99f)
                val right = (rightMix - crossBlend * diff).coerceIn(-0.99f, 0.99f)

                outputStereo[outIdx] = (left * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                outputStereo[outIdx + 1] = (right * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
        }

        val rms = sqrt(sumSquares / numSamples).toFloat()
        val db = if (rms > 1e-5f) 20f * log10(rms) else -60f
        // Map -60 dBFS .. 0 dBFS to [0f, 1f]
        return min(1f, max(0f, (db + 60f) / 60f))
    }
}
