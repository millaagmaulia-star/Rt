package com.example.audio

import androidx.compose.runtime.Immutable

@Immutable
data class DspParameters(
    // Master Switches
    val bypassEnabled: Boolean = false,
    val noiseGateEnabled: Boolean = true,
    val monitorMuteEnabled: Boolean = false,

    // Dynamic Mic & Compressor
    val preampBoostDb: Float = 8.0f,       // 0 dB .. +20 dB
    val compressorAmount: Float = 0.55f,   // 0.0 .. 1.0 (0% .. 100%)
    val deEsserAmount: Float = 0.35f,      // 0.0 .. 1.0 (0% .. 100%)

    // Vocal Tone (Dynamic Mic Un-muffling)
    val vocalMidDb: Float = 1.5f,          // -12 .. +12 dB @ 1.2 kHz
    val vocalHighDb: Float = 3.0f,         // -12 .. +12 dB @ 4.5 kHz
    val vocalTrebleDb: Float = 2.5f,       // -12 .. +12 dB @ 9.5 kHz

    // Center Dry + Wide Side Schroeder Reverb
    val stereoWidth: Float = 0.70f,        // 0.0 .. 1.0 (0% .. 100%, up to 200% Side)
    val reverbMix: Float = 0.18f,          // 0.0 .. 0.50 (0% .. 50%)
    val reverbSize: Float = 0.65f,         // 0.0 .. 1.0 (0% .. 100%)

    // 5-Band Graphic Biquad Equalizer (-15 dB .. +15 dB)
    val eqGainsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f),

    val activePreset: String = PRESET_CUSTOM,
) {
    companion object {
        const val PRESET_RESET_FLAT = "Reset Flat"
        const val PRESET_DYNAMIC_RADIO = "Dynamic Radio"
        const val PRESET_LIVE_KARAOKE = "Live Karaoke"
        const val PRESET_CUSTOM = "Custom"

        val BAND_FREQUENCIES_HZ = floatArrayOf(80f, 250f, 1000f, 4000f, 12000f)
        val BAND_LABELS = listOf("80Hz", "250Hz", "1kHz", "4kHz", "12kHz")

        fun resetFlat(): DspParameters = DspParameters(
            bypassEnabled = false,
            noiseGateEnabled = true,
            monitorMuteEnabled = false,
            preampBoostDb = 0f,
            compressorAmount = 0f,
            deEsserAmount = 0f,
            vocalMidDb = 0f,
            vocalHighDb = 0f,
            vocalTrebleDb = 0f,
            stereoWidth = 0f,
            reverbMix = 0f,
            reverbSize = 0.45f,
            eqGainsDb = listOf(0f, 0f, 0f, 0f, 0f),
            activePreset = PRESET_RESET_FLAT,
        )

        /**
         * Tailored for weak Dynamic mics on F999: strong clean preamp, tight broadcast compression,
         * scooped boxy 250Hz, lifted presence/air, subtle room ambiance kept wide on sides.
         */
        fun dynamicRadio(): DspParameters = DspParameters(
            bypassEnabled = false,
            noiseGateEnabled = true,
            monitorMuteEnabled = false,
            preampBoostDb = 13.0f,
            compressorAmount = 0.78f,
            deEsserAmount = 0.45f,
            vocalMidDb = 2.5f,
            vocalHighDb = 4.0f,
            vocalTrebleDb = 3.5f,
            stereoWidth = 0.65f,
            reverbMix = 0.12f,
            reverbSize = 0.48f,
            eqGainsDb = listOf(-3.0f, -4.0f, 2.5f, 4.5f, 3.0f),
            activePreset = PRESET_DYNAMIC_RADIO,
        )

        /**
         * Lush Wide Side Reverb with Center-locked dry vocal for singing live on TikTok / PRISM.
         */
        fun liveKaraoke(): DspParameters = DspParameters(
            bypassEnabled = false,
            noiseGateEnabled = true,
            monitorMuteEnabled = false,
            preampBoostDb = 11.0f,
            compressorAmount = 0.65f,
            deEsserAmount = 0.50f,
            vocalMidDb = 1.5f,
            vocalHighDb = 3.5f,
            vocalTrebleDb = 4.5f,
            stereoWidth = 0.90f,
            reverbMix = 0.34f,
            reverbSize = 0.82f,
            eqGainsDb = listOf(-2.0f, -3.0f, 1.5f, 4.0f, 5.0f),
            activePreset = PRESET_LIVE_KARAOKE,
        )
    }
}

@Immutable
data class UsbAudioDeviceSummary(
    val displayName: String,
    val inputDeviceId: Int?,
    val outputDeviceId: Int?,
    val isF999Likely: Boolean,
)

sealed interface UsbStatus {
    data class Connected(
        val deviceName: String,
        val inputDeviceId: Int? = null,
        val outputDeviceId: Int? = null,
    ) : UsbStatus

    data object InternalFallback : UsbStatus
}
