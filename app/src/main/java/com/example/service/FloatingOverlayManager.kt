package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.R
import com.example.audio.DspParameters
import com.example.audio.UsbAudioDeviceSummary
import com.example.audio.UsbAudioEngine
import com.example.audio.UsbStatus
import com.example.ui.overlay.VerticalEqSliderView
import com.example.ui.overlay.VuMeterView
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Manages the WindowManager floating cyber-neon Equalizer Panel and minimized floating bubble.
 */
class FloatingOverlayManager(
    private val context: Context,
    private val audioEngine: UsbAudioEngine,
    private val onRequestClose: () -> Unit,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val inflater = LayoutInflater.from(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var panelView: View? = null
    private var bubbleView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var isMinimized = false
    private var isAttached = false

    // Panel UI references
    private var tvUsbStatus: TextView? = null
    private var viewUsbDot: View? = null
    private var viewBubbleDot: View? = null
    private var vuMeterView: VuMeterView? = null
    private var tvVuDb: TextView? = null
    private var switchNr: Switch? = null
    private var switchMonitorMute: Switch? = null
    private var eqSliders: List<VerticalEqSliderView> = emptyList()
    private var eqValueLabels: List<TextView> = emptyList()
    private var seekMicGain: SeekBar? = null
    private var tvMicGainVal: TextView? = null
    private var seekStereoWidth: SeekBar? = null
    private var tvStereoWidthVal: TextView? = null
    private var layoutUsbRoutePrompt: View? = null
    private var tvUsbRoutePrompt: TextView? = null

    private var updatingUiProgrammatically = false

    fun show() {
        if (isAttached) return
        inflatePanel()
        inflateBubble()

        isMinimized = false
        windowManager.addView(panelView, panelParams)
        isAttached = true
        bindParameters(audioEngine.parameters.value)
        updateUsbStatus(audioEngine.usbStatus.value)
    }

    fun hide() {
        if (!isAttached) return
        try {
            if (isMinimized) {
                bubbleView?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
            } else {
                panelView?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
            }
        } catch (_: Throwable) {
        }
        panelView = null
        bubbleView = null
        isAttached = false
    }

    fun updateUsbStatus(status: UsbStatus) {
        val connected = status is UsbStatus.Connected
        tvUsbStatus?.let { tv ->
            tv.text = when (status) {
                is UsbStatus.Connected -> context.getString(R.string.usb_f999_connected) + " (${status.deviceName})"
                UsbStatus.InternalFallback -> context.getString(R.string.usb_not_connected)
            }
            tv.setTextColor(
                ContextCompat.getColor(
                    context,
                    if (connected) R.color.cyber_neon_green else R.color.cyber_amber,
                ),
            )
        }
        val dotRes = if (connected) R.drawable.bg_status_dot_connected else R.drawable.bg_status_dot_waiting
        viewUsbDot?.setBackgroundResource(dotRes)
        viewBubbleDot?.setBackgroundResource(dotRes)
    }

    fun updateRoutePrompt(summary: UsbAudioDeviceSummary?) {
        val banner = layoutUsbRoutePrompt ?: return
        if (summary == null) {
            banner.visibility = View.GONE
        } else {
            tvUsbRoutePrompt?.text = "${summary.displayName} terdeteksi"
            banner.visibility = View.VISIBLE
        }
    }

    fun updateVuLevel(normalized: Float) {
        vuMeterView?.setLevel(normalized)
        val db = if (normalized <= 0.001f) -60f else (normalized * 60f) - 60f
        tvVuDb?.text = String.format("%.1f dBFS", db)
    }

    fun bindParameters(params: DspParameters) {
        updatingUiProgrammatically = true
        try {
            switchNr?.isChecked = params.noiseReductionEnabled
            switchMonitorMute?.isChecked = params.monitorMuteEnabled

            params.eqGainsDb.forEachIndexed { index, gainDb ->
                eqSliders.getOrNull(index)?.valueDb = gainDb
                eqValueLabels.getOrNull(index)?.text = formatDb(gainDb)
            }

            val gainPct = (params.micGain * 100f).roundToInt().coerceIn(0, 250)
            seekMicGain?.progress = gainPct
            tvMicGainVal?.text = "$gainPct%"

            val widthPct = (params.stereoWidth * 100f).roundToInt().coerceIn(0, 100)
            seekStereoWidth?.progress = widthPct
            tvStereoWidthVal?.text = "$widthPct%"
        } finally {
            updatingUiProgrammatically = false
        }
    }

    private fun switchToBubble() {
        if (!isAttached || isMinimized) return
        val panel = panelView ?: return
        val bubble = bubbleView ?: return
        val pParams = panelParams ?: return
        val bParams = bubbleParams ?: return

        bParams.x = pParams.x
        bParams.y = pParams.y

        windowManager.removeView(panel)
        windowManager.addView(bubble, bParams)
        isMinimized = true
    }

    private fun switchToPanel() {
        if (!isAttached || !isMinimized) return
        val panel = panelView ?: return
        val bubble = bubbleView ?: return
        val pParams = panelParams ?: return
        val bParams = bubbleParams ?: return

        pParams.x = bParams.x
        pParams.y = bParams.y

        windowManager.removeView(bubble)
        windowManager.addView(panel, pParams)
        isMinimized = false
        bindParameters(audioEngine.parameters.value)
        updateUsbStatus(audioEngine.usbStatus.value)
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun inflatePanel() {
        val view = inflater.inflate(R.layout.overlay_floating_panel, null)
        panelView = view

        val density = context.resources.displayMetrics.density
        panelParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (88 * density).toInt()
        }

        // Bind header & drag
        val header = view.findViewById<View>(R.id.overlay_header_drag)
        attachDragBehavior(header, panelParams!!, view, onTap = null)

        tvUsbStatus = view.findViewById(R.id.tv_usb_status)
        viewUsbDot = view.findViewById(R.id.view_usb_status_dot)
        layoutUsbRoutePrompt = view.findViewById(R.id.layout_usb_route_prompt)
        tvUsbRoutePrompt = view.findViewById(R.id.tv_usb_route_prompt)
        view.findViewById<Button>(R.id.btn_overlay_route_usb).setOnClickListener {
            audioEngine.confirmRouteToUsbDevice()
            layoutUsbRoutePrompt?.visibility = View.GONE
        }
        vuMeterView = view.findViewById(R.id.vu_meter_view)
        tvVuDb = view.findViewById(R.id.tv_vu_db)

        view.findViewById<ImageButton>(R.id.btn_minimize).setOnClickListener {
            switchToBubble()
        }
        view.findViewById<ImageButton>(R.id.btn_close).setOnClickListener {
            onRequestClose()
        }

        // Toggles
        switchNr = view.findViewById<Switch>(R.id.switch_noise_reduction).apply {
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingUiProgrammatically) {
                    audioEngine.updateParameters { it.copy(noiseReductionEnabled = isChecked) }
                }
            }
        }
        switchMonitorMute = view.findViewById<Switch>(R.id.switch_monitor_mute).apply {
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingUiProgrammatically) {
                    audioEngine.updateParameters { it.copy(monitorMuteEnabled = isChecked) }
                }
            }
        }

        // 5-Band EQ sliders
        eqSliders = listOf(
            view.findViewById(R.id.slider_eq_0),
            view.findViewById(R.id.slider_eq_1),
            view.findViewById(R.id.slider_eq_2),
            view.findViewById(R.id.slider_eq_3),
            view.findViewById(R.id.slider_eq_4),
        )
        eqValueLabels = listOf(
            view.findViewById(R.id.tv_eq_val_0),
            view.findViewById(R.id.tv_eq_val_1),
            view.findViewById(R.id.tv_eq_val_2),
            view.findViewById(R.id.tv_eq_val_3),
            view.findViewById(R.id.tv_eq_val_4),
        )
        eqSliders.forEachIndexed { bandIdx, slider ->
            slider.onValueChanged = { dbVal ->
                eqValueLabels[bandIdx].text = formatDb(dbVal)
                if (!updatingUiProgrammatically) {
                    audioEngine.updateParameters { current ->
                        val next = current.eqGainsDb.toMutableList()
                        next[bandIdx] = dbVal
                        current.copy(eqGainsDb = next, activePreset = DspParameters.PRESET_CUSTOM)
                    }
                }
            }
        }

        // Mic Gain & Stereo Width horizontal SeekBars
        tvMicGainVal = view.findViewById(R.id.tv_mic_gain_val)
        seekMicGain = view.findViewById<SeekBar>(R.id.seek_mic_gain).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    tvMicGainVal?.text = "$progress%"
                    if (fromUser && !updatingUiProgrammatically) {
                        audioEngine.updateParameters {
                            it.copy(micGain = progress / 100f, activePreset = DspParameters.PRESET_CUSTOM)
                        }
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        tvStereoWidthVal = view.findViewById(R.id.tv_stereo_width_val)
        seekStereoWidth = view.findViewById<SeekBar>(R.id.seek_stereo_width).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    tvStereoWidthVal?.text = "$progress%"
                    if (fromUser && !updatingUiProgrammatically) {
                        audioEngine.updateParameters {
                            it.copy(stereoWidth = progress / 100f, activePreset = DspParameters.PRESET_CUSTOM)
                        }
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        // Presets
        view.findViewById<Button>(R.id.btn_preset_reset).setOnClickListener {
            val preset = DspParameters.reset()
            audioEngine.applyPreset(preset)
            bindParameters(audioEngine.parameters.value)
        }
        view.findViewById<Button>(R.id.btn_preset_vocal_clear).setOnClickListener {
            val preset = DspParameters.vocalClear()
            audioEngine.applyPreset(preset)
            bindParameters(audioEngine.parameters.value)
        }
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun inflateBubble() {
        val view = inflater.inflate(R.layout.overlay_floating_bubble, null)
        bubbleView = view
        viewBubbleDot = view.findViewById(R.id.view_bubble_status_dot)

        val density = context.resources.displayMetrics.density
        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (120 * density).toInt()
        }

        attachDragBehavior(view, bubbleParams!!, view) {
            switchToPanel()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragBehavior(
        touchView: View,
        layoutParams: WindowManager.LayoutParams,
        rootToMove: View,
        onTap: (() -> Unit)?,
    ) {
        var startX = 0
        var startY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        touchView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layoutParams.x
                    startY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        isDragging = true
                    }
                    if (isDragging) {
                        layoutParams.x = startX + dx
                        layoutParams.y = startY + dy
                        if (rootToMove.isAttachedToWindow) {
                            windowManager.updateViewLayout(rootToMove, layoutParams)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        onTap?.invoke()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun formatDb(db: Float): String {
        val rounded = (db * 10f).roundToInt() / 10f
        val prefix = if (rounded > 0f) "+" else ""
        return if (rounded % 1f == 0f) {
            "$prefix${rounded.toInt()} dB"
        } else {
            "$prefix$rounded dB"
        }
    }
}
