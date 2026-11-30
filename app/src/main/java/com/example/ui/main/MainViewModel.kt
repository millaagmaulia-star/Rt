package com.example.ui.main

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import com.example.audio.AudioDeviceManager
import com.example.audio.UsbAudioDeviceSummary
import com.example.audio.UsbStatus
import com.example.service.ServiceStateHolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PermissionStatusState(
    val hasMicrophone: Boolean = false,
    val hasOverlay: Boolean = false,
    val hasNotifications: Boolean = true,
    val isBatteryOptimizationIgnored: Boolean = false,
) {
    val canStartFloatingDsp: Boolean
        get() = hasMicrophone && hasOverlay
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val audioDeviceManager = AudioDeviceManager.getInstance(appContext)

    private val _permissions = MutableStateFlow(PermissionStatusState())
    val permissions: StateFlow<PermissionStatusState> = _permissions.asStateFlow()

    val usbStatus: StateFlow<UsbStatus> = audioDeviceManager.usbStatus
    val routePromptDevice: StateFlow<UsbAudioDeviceSummary?> = audioDeviceManager.routePromptDevice
    val isUsbRoutingActive: StateFlow<Boolean> = audioDeviceManager.isUsbRoutingActive
    val isServiceRunning: StateFlow<Boolean> = ServiceStateHolder.isServiceRunning

    init {
        audioDeviceManager.startMonitoring()
        refreshPermissions()
        refreshUsbStatus()
    }

    fun refreshPermissions() {
        val micGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        val overlayGranted = Settings.canDrawOverlays(appContext)

        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val batteryIgnored = powerManager.isIgnoringBatteryOptimizations(appContext.packageName)

        _permissions.update {
            PermissionStatusState(
                hasMicrophone = micGranted,
                hasOverlay = overlayGranted,
                hasNotifications = notifGranted,
                isBatteryOptimizationIgnored = batteryIgnored,
            )
        }
    }

    fun refreshUsbStatus() {
        audioDeviceManager.refreshDevices(isHotPlugEvent = false)
    }

    fun confirmRouteToUsbDevice() {
        audioDeviceManager.confirmRouteToUsbDevice()
    }

    fun dismissRoutePrompt() {
        audioDeviceManager.dismissRoutePrompt()
    }

    override fun onCleared() {
        if (!ServiceStateHolder.isServiceRunning.value) {
            audioDeviceManager.stopMonitoring()
        }
        super.onCleared()
    }
}
