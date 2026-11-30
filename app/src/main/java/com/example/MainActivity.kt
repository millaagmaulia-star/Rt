package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audio.UsbAudioDeviceSummary
import com.example.audio.UsbStatus
import com.example.service.FloatingEqualizerService
import com.example.ui.main.MainViewModel
import com.example.ui.main.PermissionStatusState
import com.example.ui.theme.CyberAmber
import com.example.ui.theme.CyberBgCard
import com.example.ui.theme.CyberBgDeep
import com.example.ui.theme.CyberBgSurface
import com.example.ui.theme.CyberBorderDim
import com.example.ui.theme.CyberNeonCyan
import com.example.ui.theme.CyberNeonGreen
import com.example.ui.theme.CyberNeonMagenta
import com.example.ui.theme.CyberTextMuted
import com.example.ui.theme.TikLiveRspTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TikLiveRspTheme {
                val permState by viewModel.permissions.collectAsStateWithLifecycle()
                val usbStatus by viewModel.usbStatus.collectAsStateWithLifecycle()
                val routePromptDevice by viewModel.routePromptDevice.collectAsStateWithLifecycle()
                val isUsbRoutingActive by viewModel.isUsbRoutingActive.collectAsStateWithLifecycle()
                val isRunning by viewModel.isServiceRunning.collectAsStateWithLifecycle()

                MainLauncherScreen(
                    permissions = permState,
                    usbStatus = usbStatus,
                    routePromptDevice = routePromptDevice,
                    isUsbRoutingActive = isUsbRoutingActive,
                    isServiceRunning = isRunning,
                    onRefreshState = {
                        viewModel.refreshPermissions()
                        viewModel.refreshUsbStatus()
                    },
                    onConfirmUsbRouting = {
                        viewModel.confirmRouteToUsbDevice()
                        if (!isRunning && permState.canStartFloatingDsp) {
                            startDspService()
                        }
                    },
                    onDismissUsbPrompt = {
                        viewModel.dismissRoutePrompt()
                    },
                    onToggleService = { start ->
                        if (start) startDspService() else stopDspService()
                    },
                )
            }
        }
    }

    private fun startDspService() {
        val intent = Intent(this, FloatingEqualizerService::class.java).apply {
            action = FloatingEqualizerService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopDspService() {
        val intent = Intent(this, FloatingEqualizerService::class.java).apply {
            action = FloatingEqualizerService.ACTION_STOP
        }
        startService(intent)
    }
}

@SuppressLint("BatteryLife")
@Composable
fun MainLauncherScreen(
    permissions: PermissionStatusState,
    usbStatus: UsbStatus,
    routePromptDevice: UsbAudioDeviceSummary?,
    isUsbRoutingActive: Boolean,
    isServiceRunning: Boolean,
    onRefreshState: () -> Unit,
    onConfirmUsbRouting: () -> Unit,
    onDismissUsbPrompt: () -> Unit,
    onToggleService: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { onRefreshState() }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { onRefreshState() }

    val settingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { onRefreshState() }

    val launchOverlaySettings = {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        settingsLauncher.launch(intent)
    }

    val launchBatterySettings = {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        settingsLauncher.launch(intent)
    }

    if (routePromptDevice != null) {
        UsbRoutePromptDialog(
            device = routePromptDevice,
            onConfirm = {
                when {
                    !permissions.hasMicrophone -> micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    !permissions.hasOverlay -> launchOverlaySettings()
                    else -> onConfirmUsbRouting()
                }
            },
            onDismiss = onDismissUsbPrompt,
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = CyberBgDeep,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            CyberBgDeep,
                            CyberBgCard.copy(alpha = 0.45f),
                            CyberBgDeep,
                        ),
                    ),
                )
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Hero Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.tikliversp_icon_1796047919274),
                        contentDescription = stringResource(R.string.cd_app_logo),
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp)),
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = stringResource(R.string.tagline_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = CyberNeonCyan,
                        )
                    }
                }

                // USB Soundcard Live Status Card
                UsbStatusCard(
                    usbStatus = usbStatus,
                    isUsbRoutingActive = isUsbRoutingActive,
                    onRouteClick = {
                        when {
                            !permissions.hasMicrophone -> micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            !permissions.hasOverlay -> launchOverlaySettings()
                            else -> onConfirmUsbRouting()
                        }
                    },
                )

                // F999 Hardware Button Setup Guide Card
                F999SetupGuideCard()

                // Permissions Section
                Text(
                    text = stringResource(R.string.section_permissions),
                    style = MaterialTheme.typography.labelMedium,
                    color = CyberTextMuted,
                )

                PermissionRowCard(
                    title = stringResource(R.string.perm_mic_title),
                    description = stringResource(R.string.perm_mic_desc),
                    icon = Icons.Filled.Mic,
                    isGranted = permissions.hasMicrophone,
                    testTag = "btn_perm_mic",
                    onGrantClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                )

                PermissionRowCard(
                    title = stringResource(R.string.perm_overlay_title),
                    description = stringResource(R.string.perm_overlay_desc),
                    icon = Icons.Filled.Layers,
                    isGranted = permissions.hasOverlay,
                    testTag = "btn_perm_overlay",
                    onGrantClick = launchOverlaySettings,
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    PermissionRowCard(
                        title = stringResource(R.string.perm_notif_title),
                        description = stringResource(R.string.perm_notif_desc),
                        icon = Icons.Filled.NotificationsActive,
                        isGranted = permissions.hasNotifications,
                        testTag = "btn_perm_notif",
                        onGrantClick = {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                    )
                }

                PermissionRowCard(
                    title = stringResource(R.string.perm_battery_title),
                    description = stringResource(R.string.perm_battery_desc),
                    icon = Icons.Filled.BatteryChargingFull,
                    isGranted = permissions.isBatteryOptimizationIgnored,
                    testTag = "btn_perm_battery",
                    onGrantClick = launchBatterySettings,
                )

                Spacer(modifier = Modifier.height(4.dp))

                // Primary CTA Button: AKTIFKAN FLOATING tikLIVErsp
                Button(
                    onClick = {
                        when {
                            isServiceRunning -> onToggleService(false)
                            !permissions.hasMicrophone -> {
                                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                            !permissions.hasOverlay -> launchOverlaySettings()
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !permissions.hasNotifications -> {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            else -> onToggleService(true)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .testTag("btn_start_floating"),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isServiceRunning) CyberNeonMagenta else CyberNeonCyan,
                        contentColor = if (isServiceRunning) MaterialTheme.colorScheme.onSecondary else CyberBgDeep,
                    ),
                ) {
                    Icon(
                        imageVector = if (isServiceRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(26.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(
                            if (isServiceRunning) R.string.btn_stop_floating else R.string.btn_start_floating,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun F999SetupGuideCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CyberBgCard),
        border = BorderStroke(1.dp, CyberNeonCyan.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Tune,
                    contentDescription = stringResource(R.string.section_f999_guide),
                    tint = CyberNeonCyan,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.section_f999_guide),
                    style = MaterialTheme.typography.labelMedium,
                    color = CyberNeonCyan,
                )
            }
            Text(
                text = stringResource(R.string.f999_guide_step1),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.f999_guide_step2),
                style = MaterialTheme.typography.bodyMedium,
                color = CyberTextMuted,
            )
            Text(
                text = stringResource(R.string.f999_guide_step3),
                style = MaterialTheme.typography.bodyMedium,
                color = CyberTextMuted,
            )
        }
    }
}

@Composable
private fun UsbRoutePromptDialog(
    device: UsbAudioDeviceSummary,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CyberBgSurface,
        icon = {
            Icon(
                imageVector = Icons.Filled.Usb,
                contentDescription = stringResource(R.string.usb_route_prompt_title),
                tint = CyberNeonCyan,
                modifier = Modifier.size(32.dp),
            )
        },
        title = {
            Text(
                text = stringResource(R.string.usb_route_prompt_title),
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.usb_route_prompt_message, device.displayName),
                color = CyberTextMuted,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("btn_dialog_route_usb"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CyberNeonCyan,
                    contentColor = CyberBgDeep,
                ),
            ) {
                Text(
                    text = stringResource(R.string.usb_route_confirm),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("btn_dialog_dismiss_usb"),
            ) {
                Text(
                    text = stringResource(R.string.usb_route_later),
                    color = CyberTextMuted,
                )
            }
        },
    )
}

@Composable
private fun UsbStatusCard(
    usbStatus: UsbStatus,
    isUsbRoutingActive: Boolean,
    onRouteClick: () -> Unit,
) {
    val isConnected = usbStatus is UsbStatus.Connected
    val accent = if (isConnected) CyberNeonGreen else CyberAmber

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("card_usb_status"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CyberBgCard),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isConnected) Icons.Filled.Usb else Icons.Filled.GraphicEq,
                        contentDescription = stringResource(R.string.section_usb_status),
                        tint = accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.section_usb_status),
                        style = MaterialTheme.typography.labelMedium,
                        color = CyberTextMuted,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = when (usbStatus) {
                            is UsbStatus.Connected ->
                                "${stringResource(R.string.usb_f999_connected)} (${usbStatus.deviceName})"
                            UsbStatus.InternalFallback ->
                                stringResource(R.string.usb_not_connected)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = accent,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isConnected && isUsbRoutingActive) {
                            stringResource(R.string.usb_routed_badge)
                        } else {
                            stringResource(R.string.usb_hint)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isConnected && isUsbRoutingActive) CyberNeonCyan else CyberTextMuted,
                    )
                }
            }

            if (isConnected && !isUsbRoutingActive) {
                OutlinedButton(
                    onClick = onRouteClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("btn_card_route_usb"),
                    border = BorderStroke(1.dp, CyberNeonCyan),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Usb,
                        contentDescription = null,
                        tint = CyberNeonCyan,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.usb_route_now_cta),
                        color = CyberNeonCyan,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionRowCard(
    title: String,
    description: String,
    icon: ImageVector,
    isGranted: Boolean,
    testTag: String,
    onGrantClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = CyberBgCard),
        border = BorderStroke(
            width = 1.dp,
            color = if (isGranted) CyberNeonGreen.copy(alpha = 0.4f) else CyberBorderDim,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = if (isGranted) CyberNeonGreen else CyberNeonCyan,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = CyberTextMuted,
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            if (isGranted) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = stringResource(R.string.status_granted),
                        tint = CyberNeonGreen,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.status_granted),
                        style = MaterialTheme.typography.labelMedium,
                        color = CyberNeonGreen,
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onGrantClick,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag(testTag),
                    border = BorderStroke(1.dp, CyberNeonCyan),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.status_required),
                        color = CyberNeonCyan,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}
