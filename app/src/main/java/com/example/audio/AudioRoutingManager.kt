package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages USB Soundcard (F999) hot-plug detection via AudioDeviceCallback,
 * locks AudioRecord (48kHz Mono UNPROCESSED) and AudioTrack (48kHz Stereo USAGE_MEDIA LOW_LATENCY)
 * strictly to the USB interface, and drives VocalDspEngine on an urgent audio thread.
 */
class AudioRoutingManager private constructor(context: Context) : AudioDeviceCallback() {

    companion object {
        private const val TAG = "AudioRoutingManager"
        const val SAMPLE_RATE = 48000
        private const val FRAME_SAMPLES = 384 // 8ms ultra-low-latency frame at 48kHz

        @Volatile
        private var instance: AudioRoutingManager? = null

        fun getInstance(context: Context): AudioRoutingManager {
            return instance ?: synchronized(this) {
                instance ?: AudioRoutingManager(context.applicationContext).also { instance = it }
            }
        }

        fun isUsbAudioDevice(info: AudioDeviceInfo): Boolean {
            return info.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                info.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _usbStatus = MutableStateFlow<UsbStatus>(UsbStatus.InternalFallback)
    val usbStatus: StateFlow<UsbStatus> = _usbStatus.asStateFlow()

    private val _routePromptDevice = MutableStateFlow<UsbAudioDeviceSummary?>(null)
    val routePromptDevice: StateFlow<UsbAudioDeviceSummary?> = _routePromptDevice.asStateFlow()

    private val _isUsbRoutingActive = MutableStateFlow(false)
    val isUsbRoutingActive: StateFlow<Boolean> = _isUsbRoutingActive.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _vuNormalized = MutableStateFlow(0f)
    val vuNormalized: StateFlow<Float> = _vuNormalized.asStateFlow()

    private val _parameters = MutableStateFlow(DspParameters())
    val parameters: StateFlow<DspParameters> = _parameters.asStateFlow()

    val dspEngine = VocalDspEngine(SAMPLE_RATE.toFloat()).apply {
        applyParameters(_parameters.value)
    }

    @Volatile
    var preferredUsbInput: AudioDeviceInfo? = null
        private set

    @Volatile
    var preferredUsbOutput: AudioDeviceInfo? = null
        private set

    private val runningFlag = AtomicBoolean(false)
    private val restartRequested = AtomicBoolean(false)
    private var audioThread: Thread? = null
    private var callbackRegistered = false
    private var lastPromptedSignature: String? = null

    @Synchronized
    fun startMonitoring() {
        if (!callbackRegistered) {
            audioManager.registerAudioDeviceCallback(this, mainHandler)
            callbackRegistered = true
        }
        refreshDevices(isHotPlugEvent = false)
    }

    @Synchronized
    fun stopMonitoring() {
        if (callbackRegistered) {
            audioManager.unregisterAudioDeviceCallback(this)
            callbackRegistered = false
        }
    }

    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
        val usbAdded = addedDevices?.any { isUsbAudioDevice(it) } == true
        refreshDevices(isHotPlugEvent = usbAdded)
    }

    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
        val usbRemoved = removedDevices?.any { isUsbAudioDevice(it) } == true
        refreshDevices(isHotPlugEvent = usbRemoved)
    }

    fun refreshDevices(isHotPlugEvent: Boolean = false) {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

        val usbIn = selectBestUsbDevice(inputs)
        val usbOut = selectBestUsbDevice(outputs)

        val changed = (usbIn?.id != preferredUsbInput?.id) ||
            (usbOut?.id != preferredUsbOutput?.id)

        preferredUsbInput = usbIn
        preferredUsbOutput = usbOut

        val primary = usbIn ?: usbOut
        if (primary != null) {
            val rawName = primary.productName?.toString()?.trim().orEmpty()
            val displayName = if (rawName.isNotEmpty()) rawName else "USB F999 Soundcard"
            val summary = UsbAudioDeviceSummary(
                displayName = displayName,
                inputDeviceId = usbIn?.id,
                outputDeviceId = usbOut?.id,
                isF999Likely = displayName.contains("F999", ignoreCase = true) ||
                    displayName.contains("USB", ignoreCase = true),
            )
            _usbStatus.value = UsbStatus.Connected(
                deviceName = displayName,
                inputDeviceId = usbIn?.id,
                outputDeviceId = usbOut?.id,
            )

            val signature = "${usbIn?.id}_${usbOut?.id}_$displayName"
            if (isHotPlugEvent || (lastPromptedSignature != signature && !_isUsbRoutingActive.value)) {
                lastPromptedSignature = signature
                _routePromptDevice.value = summary
            }

            if (changed && _isUsbRoutingActive.value) {
                applySystemCommunicationRouting(usbOut)
                if (runningFlag.get()) {
                    restartRequested.set(true)
                }
            }
        } else {
            preferredUsbInput = null
            preferredUsbOutput = null
            lastPromptedSignature = null
            _usbStatus.value = UsbStatus.InternalFallback
            _routePromptDevice.value = null
            _isUsbRoutingActive.value = false
            clearSystemCommunicationRouting()
            if (changed && runningFlag.get()) {
                restartRequested.set(true)
            }
        }
    }

    fun confirmRouteToUsbDevice() {
        val usbOut = preferredUsbOutput
        if (preferredUsbInput != null || usbOut != null) {
            _isUsbRoutingActive.value = true
            _routePromptDevice.value = null
            applySystemCommunicationRouting(usbOut)
            if (runningFlag.get()) {
                restartRequested.set(true)
            }
        }
    }

    fun dismissRoutePrompt() {
        _routePromptDevice.value = null
    }

    fun updateParameters(transform: (DspParameters) -> DspParameters) {
        val updated = transform(_parameters.value)
        _parameters.value = updated
        dspEngine.applyParameters(updated)
    }

    fun applyPreset(preset: DspParameters) {
        val current = _parameters.value
        val updated = preset.copy(
            monitorMuteEnabled = current.monitorMuteEnabled,
            bypassEnabled = false,
        )
        _parameters.value = updated
        dspEngine.applyParameters(updated)
    }

    @Synchronized
    fun startAudioEngine() {
        if (runningFlag.get()) return
        startMonitoring()
        if (preferredUsbInput != null || preferredUsbOutput != null) {
            confirmRouteToUsbDevice()
        }
        runningFlag.set(true)
        restartRequested.set(false)
        _isRunning.value = true

        audioThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runAudioLoop()
        }, "tikLIVErsp-VocalDSP").apply {
            start()
        }
    }

    @Synchronized
    fun stopAudioEngine() {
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
        _isUsbRoutingActive.value = false
        clearSystemCommunicationRouting()
        _isRunning.value = false
        _vuNormalized.value = 0f
    }

    private fun runAudioLoop() {
        val inputBuffer = ShortArray(FRAME_SAMPLES)
        val outputStereoBuffer = ShortArray(FRAME_SAMPLES * 2)

        while (runningFlag.get()) {
            restartRequested.set(false)
            dspEngine.resetStates()

            val audioRecord = createConfiguredAudioRecord()
            val audioTrack = createConfiguredAudioTrack()

            if (audioRecord == null || audioTrack == null) {
                audioRecord?.release()
                audioTrack?.release()
                Log.e(TAG, "Unable to initialize AudioRecord or AudioTrack; retrying...")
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

                var vuCounter = 0
                while (runningFlag.get() && !restartRequested.get()) {
                    val read = audioRecord.read(
                        inputBuffer,
                        0,
                        FRAME_SAMPLES,
                        AudioRecord.READ_BLOCKING,
                    )
                    if (read > 0) {
                        val vu = dspEngine.processBuffer(
                            inputMono = inputBuffer,
                            numSamples = read,
                            outputStereo = outputStereoBuffer,
                        )
                        audioTrack.write(
                            outputStereoBuffer,
                            0,
                            read * 2,
                            AudioTrack.WRITE_BLOCKING,
                        )

                        vuCounter++
                        if (vuCounter >= 4) { // ~31 Hz VU meter refresh
                            vuCounter = 0
                            _vuNormalized.value = vu
                        }
                    } else if (read < 0) {
                        Log.w(TAG, "AudioRecord read error=$read, reinitializing")
                        break
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Audio loop exception", t)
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
        val bufferBytes = maxOf(minBuf, FRAME_SAMPLES * 2 * 3)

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
                    preferredUsbInput?.let { usbIn ->
                        record.preferredDevice = usbIn
                    }
                    return record
                }
                record.release()
            } catch (t: Throwable) {
                Log.w(TAG, "AudioSource $source unavailable: ${t.message}")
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
        val bufferBytes = maxOf(minBuf, FRAME_SAMPLES * 4 * 3)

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
                preferredUsbOutput?.let { usbOut ->
                    track.preferredDevice = usbOut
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

    private fun selectBestUsbDevice(devices: Array<AudioDeviceInfo>): AudioDeviceInfo? {
        val usbDevices = devices.filter { isUsbAudioDevice(it) }
        if (usbDevices.isEmpty()) return null
        return usbDevices.firstOrNull {
            it.productName?.toString()?.contains("F999", ignoreCase = true) == true
        } ?: usbDevices.first()
    }

    private fun applySystemCommunicationRouting(usbOutput: AudioDeviceInfo?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && usbOutput != null) {
            try {
                audioManager.setCommunicationDevice(usbOutput)
            } catch (_: Throwable) {
            }
        }
    }

    private fun clearSystemCommunicationRouting() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                audioManager.clearCommunicationDevice()
            } catch (_: Throwable) {
            }
        }
    }
}
