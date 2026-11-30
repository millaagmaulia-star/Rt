package com.example.service

import com.example.audio.UsbStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object ServiceStateHolder {
    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _usbStatus = MutableStateFlow<UsbStatus>(UsbStatus.InternalFallback)
    val usbStatus: StateFlow<UsbStatus> = _usbStatus.asStateFlow()

    fun setServiceRunning(running: Boolean) {
        _isServiceRunning.value = running
    }

    fun setUsbStatus(status: UsbStatus) {
        _usbStatus.value = status
    }
}
