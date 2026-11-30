package com.example.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Monitors USB audio interfaces (e.g. F999 Soundcard) via AudioDeviceCallback,
 * maintains connection & routing state, and signals when the user should be prompted
 * to route audio through the newly detected USB device.
 */
class AudioDeviceManager private constructor(context: Context) : AudioDeviceCallback() {

    companion object {
        @Volatile
        private var instance: AudioDeviceManager? = null

        fun getInstance(context: Context): AudioDeviceManager {
            return instance ?: synchronized(this) {
                instance ?: AudioDeviceManager(context.applicationContext).also { instance = it }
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

    @Volatile
    var preferredUsbInput: AudioDeviceInfo? = null
        private set

    @Volatile
    var preferredUsbOutput: AudioDeviceInfo? = null
        private set

    private var onRoutingChangedListener: (() -> Unit)? = null
    private var isRegistered = false
    private var lastPromptedSignature: String? = null

    fun setOnRoutingChangedListener(listener: (() -> Unit)?) {
        onRoutingChangedListener = listener
    }

    @Synchronized
    fun startMonitoring() {
        if (!isRegistered) {
            audioManager.registerAudioDeviceCallback(this, mainHandler)
            isRegistered = true
        }
        refreshDevices(isHotPlugEvent = false)
    }

    @Synchronized
    fun stopMonitoring() {
        if (isRegistered) {
            audioManager.unregisterAudioDeviceCallback(this)
            isRegistered = false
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

        val deviceChanged = (usbIn?.id != preferredUsbInput?.id) ||
            (usbOut?.id != preferredUsbOutput?.id)

        preferredUsbInput = usbIn
        preferredUsbOutput = usbOut

        val primaryDevice = usbIn ?: usbOut
        if (primaryDevice != null) {
            val rawName = primaryDevice.productName?.toString()?.trim().orEmpty()
            val displayName = if (rawName.isNotEmpty()) rawName else "USB F999 Soundcard"
            val isF999 = displayName.contains("F999", ignoreCase = true) ||
                displayName.contains("USB", ignoreCase = true)
            val summary = UsbAudioDeviceSummary(
                displayName = displayName,
                inputDeviceId = usbIn?.id,
                outputDeviceId = usbOut?.id,
                isF999Likely = isF999,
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

            if (deviceChanged && _isUsbRoutingActive.value) {
                applySystemCommunicationRouting(usbOut)
                onRoutingChangedListener?.invoke()
            }
        } else {
            preferredUsbInput = null
            preferredUsbOutput = null
            lastPromptedSignature = null
            _usbStatus.value = UsbStatus.InternalFallback
            _routePromptDevice.value = null
            _isUsbRoutingActive.value = false
            clearSystemCommunicationRouting()
            if (deviceChanged) {
                onRoutingChangedListener?.invoke()
            }
        }
    }

    /**
     * Routes audio explicitly through the detected USB soundcard and dismisses the prompt.
     */
    fun confirmRouteToUsbDevice() {
        val usbOut = preferredUsbOutput
        if (preferredUsbInput != null || usbOut != null) {
            _isUsbRoutingActive.value = true
            _routePromptDevice.value = null
            applySystemCommunicationRouting(usbOut)
            onRoutingChangedListener?.invoke()
        }
    }

    fun dismissRoutePrompt() {
        _routePromptDevice.value = null
    }

    fun markUsbRoutingInactive() {
        _isUsbRoutingActive.value = false
        clearSystemCommunicationRouting()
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
                // Non-communication devices still use AudioTrack.preferredDevice & AudioRecord.preferredDevice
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
