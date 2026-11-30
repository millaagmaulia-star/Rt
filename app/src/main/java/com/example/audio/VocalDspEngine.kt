package com.example.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure real-time 16-bit PCM DSP engine tuned for Dynamic microphones on USB Soundcard F999.
 * Uses lock-free @Volatile control parameters with zero audio-thread heap allocations.
 *
 * Signal Chain:
 * 1. Noise Gate & 85 Hz Biquad High-Pass Filter
 * 2. Clean Digital Preamp Boost (+0 dB to +20 dB)
 * 3. Broadcast RMS Dynamic Compressor (Attack ~8ms, Release ~90ms, Ratio 4:1) + Auto Make-Up + Warmth
 * 4. 5-Band Graphic Biquad Equalizer (80Hz, 250Hz, 1kHz, 4kHz, 12kHz; -15dB..+15dB)
 * 5. Vocal Tone (1.2kHz Mid, 4.5kHz High, 9.5kHz Air) + Dynamic De-Esser (5.5kHz - 8kHz)
 * 6. Center-Locked Dry Vocal + 25ms Pre-Delay -> Dual Schroeder Reverb (4800Hz Damping) -> Mid-Side Wide Expansion
 * 7. Master Brickwall Soft Limiter (-0.5 dB ceiling)
 */
class VocalDspEngine(
    private val sampleRate: Float = 48000f,
) {
    // --- Volatile Real-Time Control Parameters (updated directly from UI sliders) ---
    @Volatile var bypassEnabled: Boolean = false
    @Volatile var noiseGateEnabled: Boolean = true
    @Volatile var monitorMuteEnabled: Boolean = false

    @Volatile var preampBoostDb: Float = 8.0f
    @Volatile var compressorAmount: Float = 0.55f
    @Volatile var deEsserAmount: Float = 0.35f

    @Volatile var vocalMidDb: Float = 1.5f
    @Volatile var vocalHighDb: Float = 3.0f
    @Volatile var vocalTrebleDb: Float = 2.5f

    @Volatile var stereoWidth: Float = 0.70f
    @Volatile var reverbMix: Float = 0.18f
    @Volatile var reverbSize: Float = 0.65f

    @Volatile var eq80HzDb: Float = 0f
    @Volatile var eq250HzDb: Float = 0f
    @Volatile var eq1kHzDb: Float = 0f
    @Volatile var eq4kHzDb: Float = 0f
    @Volatile var eq12kHzDb: Float = 0f

    // --- Stage 1: 85Hz HPF & Noise Gate ---
    private val hpf85 = BiquadFilter().apply {
        configureHighPass(sampleRate, 85f, 0.7071f)
    }
    private var gateEnvelope = 0f
    private var gateGain = 1f
    private val gateAttack = exp(-1.0 / (0.002 * sampleRate)).toFloat()
    private val gateRelease = exp(-1.0 / (0.095 * sampleRate)).toFloat()
    private val gateOpenThreshold = 0.0060f  // ~ -44.4 dBFS
    private val gateCloseThreshold = 0.0034f // ~ -49.4 dBFS

    // --- Stage 3: RMS Broadcast Compressor (Attack 8ms, Release 90ms, Ratio 4:1) ---
    private var compRmsSq = 0f
    private val compAttack = exp(-1.0 / (0.008 * sampleRate)).toFloat()
    private val compRelease = exp(-1.0 / (0.090 * sampleRate)).toFloat()

    // --- Stage 4: 5-Band Graphic Biquad EQ ---
    private val eqBands = Array(5) { BiquadFilter() }
    private val cachedEqGains = FloatArray(5) { Float.NaN }

    // --- Stage 5: Vocal Tone & De-Esser ---
    private val vocalMidFilter = BiquadFilter()
    private val vocalHighFilter = BiquadFilter()
    private val vocalTrebleFilter = BiquadFilter()
    private var cachedMidDb = Float.NaN
    private var cachedHighDb = Float.NaN
    private var cachedTrebleDb = Float.NaN

    // De-Esser detector centered at 6.6 kHz (Q=1.9 covers ~5.5 kHz - 8 kHz sibilance)
    private val deEsserDetectorFilter = BiquadFilter().apply {
        configureBandPass(sampleRate, 6600f, 1.9f)
    }
    private var deEsserEnv = 0f
    private val deEsserAttack = exp(-1.0 / (0.0015 * sampleRate)).toFloat()
    private val deEsserRelease = exp(-1.0 / (0.045 * sampleRate)).toFloat()

    // --- Stage 6: 25ms Pre-Delay + Dual Schroeder Reverb + 4800Hz LPF Damping ---
    private val preDelaySamples = (0.025f * sampleRate).toInt().coerceAtLeast(1)
    private val preDelayBuffer = FloatArray(preDelaySamples)
    private var preDelayIndex = 0

    private val reverbLeft = SchroederReverbTank(
        combDelays = intArrayOf(1557, 1617, 1491, 1422),
        allPassDelays = intArrayOf(225, 556),
        sampleRate = sampleRate,
    )
    private val reverbRight = SchroederReverbTank(
        combDelays = intArrayOf(1583, 1653, 1511, 1447),
        allPassDelays = intArrayOf(241, 577),
        sampleRate = sampleRate,
    )
    private val dampingLpfLeft = BiquadFilter().apply {
        configureLowPass(sampleRate, 4800f, 0.7071f)
    }
    private val dampingLpfRight = BiquadFilter().apply {
        configureLowPass(sampleRate, 4800f, 0.7071f)
    }

    // Master brickwall ceiling: -0.5 dBFS = 10^(-0.5/20) ≈ 0.94406f
    private val masterCeiling = 0.944f

    fun applyParameters(params: DspParameters) {
        bypassEnabled = params.bypassEnabled
        noiseGateEnabled = params.noiseGateEnabled
        monitorMuteEnabled = params.monitorMuteEnabled

        preampBoostDb = params.preampBoostDb.coerceIn(0f, 20f)
        compressorAmount = params.compressorAmount.coerceIn(0f, 1f)
        deEsserAmount = params.deEsserAmount.coerceIn(0f, 1f)

        vocalMidDb = params.vocalMidDb.coerceIn(-12f, 12f)
        vocalHighDb = params.vocalHighDb.coerceIn(-12f, 12f)
        vocalTrebleDb = params.vocalTrebleDb.coerceIn(-12f, 12f)

        stereoWidth = params.stereoWidth.coerceIn(0f, 1f)
        reverbMix = params.reverbMix.coerceIn(0f, 0.50f)
        reverbSize = params.reverbSize.coerceIn(0f, 1f)

        if (params.eqGainsDb.size >= 5) {
            eq80HzDb = params.eqGainsDb[0].coerceIn(-15f, 15f)
            eq250HzDb = params.eqGainsDb[1].coerceIn(-15f, 15f)
            eq1kHzDb = params.eqGainsDb[2].coerceIn(-15f, 15f)
            eq4kHzDb = params.eqGainsDb[3].coerceIn(-15f, 15f)
            eq12kHzDb = params.eqGainsDb[4].coerceIn(-15f, 15f)
        }
    }

    fun resetStates() {
        hpf85.resetState()
        for (band in eqBands) band.resetState()
        vocalMidFilter.resetState()
        vocalHighFilter.resetState()
        vocalTrebleFilter.resetState()
        deEsserDetectorFilter.resetState()
        dampingLpfLeft.resetState()
        dampingLpfRight.resetState()
        preDelayBuffer.fill(0f)
        preDelayIndex = 0
        reverbLeft.reset()
        reverbRight.reset()
        gateEnvelope = 0f
        gateGain = 1f
        compRmsSq = 0f
        deEsserEnv = 0f
    }

    private fun syncFilterCoefficientsIfNeeded() {
        val eq0 = eq80HzDb.coerceIn(-15f, 15f)
        val eq1 = eq250HzDb.coerceIn(-15f, 15f)
        val eq2 = eq1kHzDb.coerceIn(-15f, 15f)
        val eq3 = eq4kHzDb.coerceIn(-15f, 15f)
        val eq4 = eq12kHzDb.coerceIn(-15f, 15f)

        if (eq0 != cachedEqGains[0]) {
            cachedEqGains[0] = eq0
            eqBands[0].configureLowShelf(sampleRate, 80f, eq0, 0.7071f)
        }
        if (eq1 != cachedEqGains[1]) {
            cachedEqGains[1] = eq1
            eqBands[1].configurePeaking(sampleRate, 250f, eq1, 1.1f)
        }
        if (eq2 != cachedEqGains[2]) {
            cachedEqGains[2] = eq2
            eqBands[2].configurePeaking(sampleRate, 1000f, eq2, 1.0f)
        }
        if (eq3 != cachedEqGains[3]) {
            cachedEqGains[3] = eq3
            eqBands[3].configurePeaking(sampleRate, 4000f, eq3, 1.1f)
        }
        if (eq4 != cachedEqGains[4]) {
            cachedEqGains[4] = eq4
            eqBands[4].configureHighShelf(sampleRate, 12000f, eq4, 0.7071f)
        }

        val mid = vocalMidDb.coerceIn(-12f, 12f)
        if (mid != cachedMidDb) {
            cachedMidDb = mid
            vocalMidFilter.configurePeaking(sampleRate, 1200f, mid, 1.15f)
        }

        val high = vocalHighDb.coerceIn(-12f, 12f)
        if (high != cachedHighDb) {
            cachedHighDb = high
            vocalHighFilter.configurePeaking(sampleRate, 4500f, high, 1.15f)
        }

        val treble = vocalTrebleDb.coerceIn(-12f, 12f)
        if (treble != cachedTrebleDb) {
            cachedTrebleDb = treble
            vocalTrebleFilter.configureHighShelf(sampleRate, 9500f, treble, 0.7071f)
        }
    }

    /**
     * Processes [numSamples] mono PCM-16 samples and writes interleaved stereo PCM-16
     * (2 * [numSamples]) into [outputStereo].
     *
     * @return Normalized input VU meter reading in [0f, 1f]
     */
    fun processBuffer(
        inputMono: ShortArray,
        numSamples: Int,
        outputStereo: ShortArray,
    ): Float {
        if (numSamples <= 0) return 0f

        syncFilterCoefficientsIfNeeded()

        val isBypassed = bypassEnabled
        val isGateOn = noiseGateEnabled
        val isMuted = monitorMuteEnabled

        val preampLinear = 10.0.pow((preampBoostDb.coerceIn(0f, 20f) / 20.0)).toFloat()
        val compAmt = compressorAmount.coerceIn(0f, 1f)
        val deEssAmt = deEsserAmount.coerceIn(0f, 1f)
        val width = stereoWidth.coerceIn(0f, 1f)
        val wetMix = reverbMix.coerceIn(0f, 0.50f)
        val roomFeedback = 0.55f + reverbSize.coerceIn(0f, 1f) * 0.30f // Max 0.85f for guaranteed stability

        // Mid-Side expansion gains for Reverb: cuts Mid, boosts Side up to 200%
        val revMidGain = 1.0f - 0.75f * width
        val revSideGain = 1.0f + 1.00f * width

        // Compressor parameters (4:1 ratio, threshold moves from -6dB down to -24dB with compAmt)
        val compThreshold = 0.50f * 10.0.pow((-compAmt * 18.0) / 20.0).toFloat()
        val autoMakeup = 1.0f + compAmt * 0.85f

        var rawSumSquares = 0.0

        for (i in 0 until numSamples) {
            val rawSample = inputMono[i] / 32768.0f
            rawSumSquares += (rawSample * rawSample).toDouble()

            val outIdx = i * 2
            if (isMuted) {
                outputStereo[outIdx] = 0
                outputStereo[outIdx + 1] = 0
                continue
            }

            if (isBypassed) {
                val dryPcm = (rawSample.coerceIn(-0.99f, 0.99f) * 32767f)
                    .toInt()
                    .coerceIn(-32768, 32767)
                    .toShort()
                outputStereo[outIdx] = dryPcm
                outputStereo[outIdx + 1] = dryPcm
                continue
            }

            // 1. 85 Hz High-Pass Filter & Noise Gate
            var sample = hpf85.processSample(rawSample)

            // 2. Clean Digital Preamp Boost (0..+20 dB) before gate/compressor
            sample *= preampLinear

            if (isGateOn) {
                val absLevel = abs(sample)
                gateEnvelope = if (absLevel > gateEnvelope) {
                    gateAttack * gateEnvelope + (1f - gateAttack) * absLevel
                } else {
                    gateRelease * gateEnvelope + (1f - gateRelease) * absLevel
                }
                val targetGate = when {
                    gateEnvelope >= gateOpenThreshold * preampLinear.coerceAtMost(2.5f) -> 1.0f
                    gateEnvelope <= gateCloseThreshold * preampLinear.coerceAtMost(2.5f) -> 0.04f
                    else -> {
                        val low = gateCloseThreshold * preampLinear.coerceAtMost(2.5f)
                        val high = gateOpenThreshold * preampLinear.coerceAtMost(2.5f)
                        0.04f + 0.96f * ((gateEnvelope - low) / (high - low + 1e-6f))
                    }
                }
                gateGain = if (targetGate > gateGain) {
                    0.82f * gateGain + 0.18f * targetGate
                } else {
                    0.996f * gateGain + 0.004f * targetGate
                }
                sample *= gateGain
            }

            // 3. Broadcast RMS Dynamic Compressor (Attack 8ms, Release 90ms, Ratio 4:1) + Soft Warmth
            if (compAmt > 0.01f) {
                val sq = sample * sample
                compRmsSq = if (sq > compRmsSq) {
                    compAttack * compRmsSq + (1f - compAttack) * sq
                } else {
                    compRelease * compRmsSq + (1f - compRelease) * sq
                }
                val rms = sqrt(compRmsSq)
                if (rms > compThreshold) {
                    val compressedRms = compThreshold + (rms - compThreshold) * 0.25f // 4:1 ratio
                    val reduction = compressedRms / (rms + 1e-6f)
                    val blendedGain = (1f - compAmt) + compAmt * reduction
                    sample *= blendedGain
                }
                sample *= autoMakeup
                // Subtle harmonic analog warmth via soft tanh blend
                val warm = tanh((sample * 1.25f).toDouble()).toFloat() * 0.85f
                sample = sample * (1f - 0.18f * compAmt) + warm * (0.18f * compAmt)
            }

            // 4. 5-Band Graphic Biquad Equalizer
            sample = eqBands[0].processSample(sample)
            sample = eqBands[1].processSample(sample)
            sample = eqBands[2].processSample(sample)
            sample = eqBands[3].processSample(sample)
            sample = eqBands[4].processSample(sample)

            // 5. Vocal Tone (1.2kHz Mid, 4.5kHz High, 9.5kHz Air) + Dynamic De-Esser (5.5k-8kHz)
            sample = vocalMidFilter.processSample(sample)
            sample = vocalHighFilter.processSample(sample)
            sample = vocalTrebleFilter.processSample(sample)

            if (deEssAmt > 0.01f) {
                val sibilantBand = deEsserDetectorFilter.processSample(sample)
                val sibAbs = abs(sibilantBand)
                deEsserEnv = if (sibAbs > deEsserEnv) {
                    deEsserAttack * deEsserEnv + (1f - deEsserAttack) * sibAbs
                } else {
                    deEsserRelease * deEsserEnv + (1f - deEsserRelease) * sibAbs
                }
                val deEssThreshold = 0.055f - deEssAmt * 0.035f
                if (deEsserEnv > deEssThreshold) {
                    val excessRatio = ((deEsserEnv - deEssThreshold) / (deEsserEnv + 1e-6f))
                        .coerceIn(0f, 0.85f)
                    sample -= sibilantBand * (excessRatio * deEssAmt * 0.90f)
                }
            }

            // 6. Center Dry Vocal + 25ms Pre-Delay -> Dual Schroeder Reverb -> 4800Hz LPF -> Mid-Side Wide Expansion
            val dryCenter = sample

            val outLeft: Float
            val outRight: Float
            if (wetMix <= 0.002f) {
                outLeft = dryCenter
                outRight = dryCenter
            } else {
                val preDelayed = preDelayBuffer[preDelayIndex]
                preDelayBuffer[preDelayIndex] = dryCenter
                preDelayIndex++
                if (preDelayIndex >= preDelaySamples) preDelayIndex = 0

                val revRawL = reverbLeft.processSample(preDelayed, roomFeedback)
                val revRawR = reverbRight.processSample(preDelayed, roomFeedback)

                val revDampedL = dampingLpfLeft.processSample(revRawL)
                val revDampedR = dampingLpfRight.processSample(revRawR)

                // Mid-Side Reverb Expansion: keep center clear for dryVocal, push reverb wide to L/R sides
                val revMid = 0.5f * (revDampedL + revDampedR)
                val revSide = 0.5f * (revDampedL - revDampedR)

                val expandedL = revMid * revMidGain + revSide * revSideGain
                val expandedR = revMid * revMidGain - revSide * revSideGain

                outLeft = dryCenter + expandedL * wetMix
                outRight = dryCenter + expandedR * wetMix
            }

            // 7. Master Brickwall Soft Limiter (-0.5 dB ceiling)
            val limitedL = applyMasterLimiter(outLeft)
            val limitedR = applyMasterLimiter(outRight)

            outputStereo[outIdx] = (limitedL * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            outputStereo[outIdx + 1] = (limitedR * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }

        val rms = sqrt(rawSumSquares / numSamples).toFloat()
        val db = if (rms > 1e-5f) 20f * log10(rms) else -60f
        return min(1f, max(0f, (db + 60f) / 60f))
    }

    private fun applyMasterLimiter(x: Float): Float {
        val absX = abs(x)
        if (absX <= 0.72f) return x
        val sign = if (x >= 0f) 1f else -1f
        val excess = absX - 0.72f
        val soft = 0.72f + (masterCeiling - 0.72f) * tanh((excess / (masterCeiling - 0.72f)).toDouble()).toFloat()
        return (sign * soft).coerceIn(-masterCeiling, masterCeiling)
    }

    /**
     * Lightweight Schroeder Reverb tank: 4 parallel damped Comb Filters -> 2 series All-Pass Filters.
     */
    private class SchroederReverbTank(
        combDelays: IntArray,
        allPassDelays: IntArray,
        sampleRate: Float,
    ) {
        private val combs = Array(combDelays.size) { idx ->
            CombFilter(combDelays[idx], damp = 0.28f)
        }
        private val allPasses = Array(allPassDelays.size) { idx ->
            AllPassFilter(allPassDelays[idx], feedback = 0.5f)
        }
        private val fixedInputGain = 0.16f * (48000f / sampleRate).coerceIn(0.8f, 1.2f)

        fun reset() {
            for (c in combs) c.reset()
            for (ap in allPasses) ap.reset()
        }

        fun processSample(input: Float, feedback: Float): Float {
            val scaledIn = input * fixedInputGain
            var sum = 0f
            for (c in combs) {
                sum += c.process(scaledIn, feedback)
            }
            var out = sum
            for (ap in allPasses) {
                out = ap.process(out)
            }
            return out
        }

        private class CombFilter(size: Int, private val damp: Float) {
            private val buffer = FloatArray(size)
            private var idx = 0
            private var filterStore = 0f

            fun reset() {
                buffer.fill(0f)
                idx = 0
                filterStore = 0f
            }

            fun process(input: Float, feedback: Float): Float {
                val output = buffer[idx]
                filterStore = output * (1f - damp) + filterStore * damp
                buffer[idx] = input + filterStore * feedback
                idx++
                if (idx >= buffer.size) idx = 0
                return output
            }
        }

        private class AllPassFilter(size: Int, private val feedback: Float) {
            private val buffer = FloatArray(size)
            private var idx = 0

            fun reset() {
                buffer.fill(0f)
                idx = 0
            }

            fun process(input: Float): Float {
                val bufOut = buffer[idx]
                val output = -input + bufOut
                buffer[idx] = input + bufOut * feedback
                idx++
                if (idx >= buffer.size) idx = 0
                return output
            }
        }
    }
}
