package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency USB Soundcard (F999) Audio Engine.
 * Delegates device discovery and routing confirmation to AudioDeviceManager,
 * locks AudioRecord (48kHz Mono, UNPROCESSED) and AudioTrack (48kHz Stereo, USAGE_MEDIA,
 * PERFORMANCE_MODE_LOW_LATENCY) to the USB interface, and runs real-time DSP processing.
 */
class UsbAudioEngine(context: Context) {

    companion object {
        private const val TAG = "UsbAudioEngine"
        const val SAMPLE_RATE = 48000
        private const val FRAME_SAMPLES = 480 // 10ms low-latency buffer frame at 48kHz
    }

    private val deviceManager = AudioDeviceManager.getInstance(context)

    val usbStatus: StateFlow<UsbStatus> = deviceManager.usbStatus
    val routePromptDevice: StateFlow<UsbAudioDeviceSummary?> = deviceManager.routePromptDevice
    val isUsbRoutingActive: StateFlow<Boolean> = deviceManager.isUsbRoutingActive

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _vuNormalized = MutableStateFlow(0f)
    val vuNormalized: StateFlow<Float> = _vuNormalized.asStateFlow()

    private val _parameters = MutableStateFlow(DspParameters())
    val parameters: StateFlow<DspParameters> = _parameters.asStateFlow()

    @Volatile
    private var currentParams: DspParameters = DspParameters()

    private val dspProcessor = RealTimeDspProcessor(SAMPLE_RATE.toFloat()).apply {
        updateEq(currentParams.eqGainsDb)
    }

    private val runningFlag = AtomicBoolean(false)
    private val restartRequested = AtomicBoolean(false)
    private var audioThread: Thread? = null

    fun registerDeviceMonitor() {
        deviceManager.setOnRoutingChangedListener {
            if (runningFlag.get()) {
                restartRequested.set(true)
            }
        }
        deviceManager.startMonitoring()
    }

    fun unregisterDeviceMonitor() {
        deviceManager.setOnRoutingChangedListener(null)
    }

    fun confirmRouteToUsbDevice() {
        deviceManager.confirmRouteToUsbDevice()
        if (runningFlag.get()) {
            restartRequested.set(true)
        }
    }

    fun dismissRoutePrompt() {
        deviceManager.dismissRoutePrompt()
    }

    fun updateParameters(transform: (DspParameters) -> DspParameters) {
        val updated = transform(currentParams)
        currentParams = updated
        _parameters.value = updated
        dspProcessor.updateEq(updated.eqGainsDb)
    }

    fun applyPreset(preset: DspParameters) {
        val keepMute = currentParams.monitorMuteEnabled
        val updated = preset.copy(monitorMuteEnabled = keepMute)
        currentParams = updated
        _parameters.value = updated
        dspProcessor.updateEq(updated.eqGainsDb)
    }

    @Synchronized
    fun start() {
        if (runningFlag.get()) return
        registerDeviceMonitor()
        if (deviceManager.preferredUsbInput != null || deviceManager.preferredUsbOutput != null) {
            deviceManager.confirmRouteToUsbDevice()
        }
        runningFlag.set(true)
        restartRequested.set(false)
        _isRunning.value = true

        audioThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runAudioLoop()
        }, "tikLIVErsp-DSP-Thread").apply {
            start()
        }
    }

    @Synchronized
    fun stop() {
        runningFlag.set(false)
        restartRequested.set(false)
        audioThread?.let { thread ->
            try {
                thread.join(700)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        audioThread = null
        deviceManager.markUsbRoutingInactive()
        _isRunning.value = false
        _vuNormalized.value = 0f
    }

    private fun runAudioLoop() {
        val inputBuffer = ShortArray(FRAME_SAMPLES)
        val outputStereoBuffer = ShortArray(FRAME_SAMPLES * 2)

        while (runningFlag.get()) {
            restartRequested.set(false)
            dspProcessor.resetStates()

            val audioRecord = createConfiguredAudioRecord()
            val audioTrack = createConfiguredAudioTrack()

            if (audioRecord == null || audioTrack == null) {
                audioRecord?.release()
                audioTrack?.release()
                Log.e(TAG, "Failed to initialize AudioRecord or AudioTrack; retrying shortly.")
                try {
                    Thread.sleep(400)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            try {
                audioRecord.startRecording()
                audioTrack.play()

                var vuEmitCounter = 0
                while (runningFlag.get() && !restartRequested.get()) {
                    val read = audioRecord.read(
                        inputBuffer,
                        0,
                        FRAME_SAMPLES,
                        AudioRecord.READ_BLOCKING,
                    )
                    if (read > 0) {
                        val vu = dspProcessor.processBuffer(
                            inputMono = inputBuffer,
                            numSamples = read,
                            outputStereo = outputStereoBuffer,
                            params = currentParams,
                        )
                        audioTrack.write(
                            outputStereoBuffer,
                            0,
                            read * 2,
                            AudioTrack.WRITE_BLOCKING,
                        )

                        vuEmitCounter++
                        if (vuEmitCounter >= 3) {
                            vuEmitCounter = 0
                            _vuNormalized.value = vu
                        }
                    } else if (read < 0) {
                        Log.w(TAG, "AudioRecord read error=$read, reinitializing stream")
                        break
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Audio DSP loop error", t)
            } finally {
                try {
                    audioRecord.stop()
                } catch (_: Throwable) {
                }
                try {
                    audioTrack.stop()
                } catch (_: Throwable) {
                }
                audioRecord.release()
                audioTrack.release()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createConfiguredAudioRecord(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return null
        val bufferBytes = maxOf(minBuf, FRAME_SAMPLES * 2 * 4)

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.MIC,
        )
        for (source in sources) {
            try {
                val record = AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    if (deviceManager.isUsbRoutingActive.value) {
                        deviceManager.preferredUsbInput?.let { usbIn ->
                            record.preferredDevice = usbIn
                        }
                    }
                    return record
                }
                record.release()
            } catch (t: Throwable) {
                Log.w(TAG, "AudioRecord source $source unavailable: ${t.message}")
            }
        }
        return null
    }

    private fun createConfiguredAudioTrack(): AudioTrack? {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return null
        val bufferBytes = maxOf(minBuf, FRAME_SAMPLES * 4 * 4)

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()

        return try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            if (track.state == AudioTrack.STATE_INITIALIZED) {
                if (deviceManager.isUsbRoutingActive.value) {
                    deviceManager.preferredUsbOutput?.let { usbOut ->
                        track.preferredDevice = usbOut
                    }
                }
                track
            } else {
                track.release()
                null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "AudioTrack init failed: ${t.message}")
            null
        }
    }
}
