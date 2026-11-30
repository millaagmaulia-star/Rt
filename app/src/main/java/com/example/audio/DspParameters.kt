package com.example.audio

import androidx.compose.runtime.Immutable

@Immutable
data class DspParameters(
    val micGain: Float = 1.20f,
    val stereoWidth: Float = 0.50f,
    val eqGainsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f),
    val noiseReductionEnabled: Boolean = true,
    val monitorMuteEnabled: Boolean = false,
    val activePreset: String = PRESET_CUSTOM,
) {
    companion object {
        const val PRESET_RESET = "Reset"
        const val PRESET_VOCAL_CLEAR = "Vocal Clear"
        const val PRESET_CUSTOM = "Custom"

        val BAND_FREQUENCIES_HZ = floatArrayOf(80f, 250f, 1000f, 4000f, 12000f)
        val BAND_LABELS = listOf("80Hz", "250Hz", "1kHz", "4kHz", "12kHz")

        fun reset(): DspParameters = DspParameters(
            micGain = 1.00f,
            stereoWidth = 0.45f,
            eqGainsDb = listOf(0f, 0f, 0f, 0f, 0f),
            noiseReductionEnabled = true,
            monitorMuteEnabled = false,
            activePreset = PRESET_RESET,
        )

        fun vocalClear(): DspParameters = DspParameters(
            micGain = 1.25f,
            stereoWidth = 0.60f,
            eqGainsDb = listOf(-4.0f, -2.5f, 2.0f, 4.5f, 3.0f),
            noiseReductionEnabled = true,
            monitorMuteEnabled = false,
            activePreset = PRESET_VOCAL_CLEAR,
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
