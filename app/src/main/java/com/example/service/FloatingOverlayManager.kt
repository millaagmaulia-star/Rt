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
import com.example.audio.AudioRoutingManager
import com.example.audio.DspParameters
import com.example.audio.UsbAudioDeviceSummary
import com.example.audio.UsbStatus
import com.example.ui.overlay.VerticalEqSliderView
import com.example.ui.overlay.VuMeterView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Manages the WindowManager Dark Studio / Cyber Cyan floating equalizer panel and
 * minimized floating bubble over TikTok Live / PRISM Live.
 */
class FloatingOverlayManager(
    private val context: Context,
    private val routingManager: AudioRoutingManager,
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
    private var updatingUiProgrammatically = false

    // Header & status views
    private var tvUsbStatus: TextView? = null
    private var viewUsbDot: View? = null
    private var viewBubbleDot: View? = null
    private var layoutUsbRoutePrompt: View? = null
    private var tvUsbRoutePrompt: TextView? = null

    // VU & master controls
    private var vuMeterView: VuMeterView? = null
    private var tvVuDb: TextView? = null
    private var btnBypassAb: Button? = null
    private var switchNoiseGate: Switch? = null
    private var switchMonitorMute: Switch? = null

    // Dynamic Mic & Compressor
    private var seekPreamp: SeekBar? = null
    private var tvPreampVal: TextView? = null
    private var seekCompressor: SeekBar? = null
    private var tvCompressorVal: TextView? = null
    private var seekDeEsser: SeekBar? = null
    private var tvDeEsserVal: TextView? = null

    // Vocal Tone & Wide Side Reverb
    private var seekVocalMid: SeekBar? = null
    private var tvVocalMidVal: TextView? = null
    private var seekVocalHigh: SeekBar? = null
    private var tvVocalHighVal: TextView? = null
    private var seekVocalTreble: SeekBar? = null
    private var tvVocalTrebleVal: TextView? = null
    private var seekStereoWidth: SeekBar? = null
    private var tvStereoWidthVal: TextView? = null
    private var seekReverbMix: SeekBar? = null
    private var tvReverbMixVal: TextView? = null
    private var seekReverbSize: SeekBar? = null
    private var tvReverbSizeVal: TextView? = null

    // 5-Band EQ
    private var eqSliders: List<VerticalEqSliderView> = emptyList()
    private var eqValueLabels: List<TextView> = emptyList()

    fun show() {
        if (isAttached) return
        inflatePanel()
        inflateBubble()

        isMinimized = false
        windowManager.addView(panelView, panelParams)
        isAttached = true
        bindParameters(routingManager.parameters.value)
        updateUsbStatus(routingManager.usbStatus.value)
        updateRoutePrompt(routingManager.routePromptDevice.value)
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
                is UsbStatus.Connected -> "${context.getString(R.string.usb_f999_connected)} (${status.deviceName})"
                UsbStatus.InternalFallback -> context.getString(R.string.usb_waiting_short)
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
            updateBypassButtonStyle(params.bypassEnabled)
            switchNoiseGate?.isChecked = params.noiseGateEnabled
            switchMonitorMute?.isChecked = params.monitorMuteEnabled

            val preampSteps = (params.preampBoostDb * 2f).roundToInt().coerceIn(0, 40)
            seekPreamp?.progress = preampSteps
            tvPreampVal?.text = formatDb(params.preampBoostDb)

            val compPct = (params.compressorAmount * 100f).roundToInt().coerceIn(0, 100)
            seekCompressor?.progress = compPct
            tvCompressorVal?.text = "$compPct%"

            val deEssPct = (params.deEsserAmount * 100f).roundToInt().coerceIn(0, 100)
            seekDeEsser?.progress = deEssPct
            tvDeEsserVal?.text = "$deEssPct%"

            seekVocalMid?.progress = ((params.vocalMidDb + 12f) * 2f).roundToInt().coerceIn(0, 48)
            tvVocalMidVal?.text = formatDb(params.vocalMidDb)

            seekVocalHigh?.progress = ((params.vocalHighDb + 12f) * 2f).roundToInt().coerceIn(0, 48)
            tvVocalHighVal?.text = formatDb(params.vocalHighDb)

            seekVocalTreble?.progress = ((params.vocalTrebleDb + 12f) * 2f).roundToInt().coerceIn(0, 48)
            tvVocalTrebleVal?.text = formatDb(params.vocalTrebleDb)

            val widthPct = (params.stereoWidth * 100f).roundToInt().coerceIn(0, 100)
            seekStereoWidth?.progress = widthPct
            tvStereoWidthVal?.text = "$widthPct%"

            val revMixPct = (params.reverbMix * 100f).roundToInt().coerceIn(0, 50)
            seekReverbMix?.progress = revMixPct
            tvReverbMixVal?.text = "$revMixPct%"

            val revSizePct = (params.reverbSize * 100f).roundToInt().coerceIn(0, 100)
            seekReverbSize?.progress = revSizePct
            tvReverbSizeVal?.text = "$revSizePct%"

            params.eqGainsDb.forEachIndexed { index, gainDb ->
                eqSliders.getOrNull(index)?.valueDb = gainDb
                eqValueLabels.getOrNull(index)?.text = formatDbShort(gainDb)
            }
        } finally {
            updatingUiProgrammatically = false
        }
    }

    private fun updateBypassButtonStyle(bypassed: Boolean) {
        val btn = btnBypassAb ?: return
        if (bypassed) {
            btn.setBackgroundResource(R.drawable.bg_bypass_active)
            btn.text = "BYPASS (DRY)"
            btn.setTextColor(ContextCompat.getColor(context, R.color.white))
        } else {
            btn.setBackgroundResource(R.drawable.bg_bypass_inactive)
            btn.text = "DSP: ON (A/B)"
            btn.setTextColor(ContextCompat.getColor(context, R.color.cyber_neon_cyan))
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
        bindParameters(routingManager.parameters.value)
        updateUsbStatus(routingManager.usbStatus.value)
        updateRoutePrompt(routingManager.routePromptDevice.value)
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
            x = (10 * density).toInt()
            y = (76 * density).toInt()
        }

        val header = view.findViewById<View>(R.id.overlay_header_drag)
        attachDragBehavior(header, panelParams!!, view, onTap = null)

        tvUsbStatus = view.findViewById(R.id.tv_usb_status)
        viewUsbDot = view.findViewById(R.id.view_usb_status_dot)
        layoutUsbRoutePrompt = view.findViewById(R.id.layout_usb_route_prompt)
        tvUsbRoutePrompt = view.findViewById(R.id.tv_usb_route_prompt)
        view.findViewById<Button>(R.id.btn_overlay_route_usb).setOnClickListener {
            routingManager.confirmRouteToUsbDevice()
            layoutUsbRoutePrompt?.visibility = View.GONE
        }

        view.findViewById<ImageButton>(R.id.btn_minimize).setOnClickListener { switchToBubble() }
        view.findViewById<ImageButton>(R.id.btn_close).setOnClickListener { onRequestClose() }

        vuMeterView = view.findViewById(R.id.vu_meter_view)
        tvVuDb = view.findViewById(R.id.tv_vu_db)

        btnBypassAb = view.findViewById<Button>(R.id.btn_bypass_ab).apply {
            setOnClickListener {
                routingManager.updateParameters { current ->
                    val next = !current.bypassEnabled
                    updateBypassButtonStyle(next)
                    current.copy(bypassEnabled = next)
                }
            }
        }

        switchNoiseGate = view.findViewById<Switch>(R.id.switch_noise_gate).apply {
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingUiProgrammatically) {
                    routingManager.updateParameters { it.copy(noiseGateEnabled = isChecked) }
                }
            }
        }
        switchMonitorMute = view.findViewById<Switch>(R.id.switch_monitor_mute).apply {
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingUiProgrammatically) {
                    routingManager.updateParameters { it.copy(monitorMuteEnabled = isChecked) }
                }
            }
        }

        // Mic Dynamic & Compressor
        tvPreampVal = view.findViewById(R.id.tv_preamp_val)
        seekPreamp = bindSeekBar(view, R.id.seek_preamp) { progress ->
            val db = progress / 2f
            tvPreampVal?.text = formatDb(db)
            routingManager.updateParameters { it.copy(preampBoostDb = db, activePreset = DspParameters.PRESET_CUSTOM) }
        }

        tvCompressorVal = view.findViewById(R.id.tv_compressor_val)
        seekCompressor = bindSeekBar(view, R.id.seek_compressor) { progress ->
            tvCompressorVal?.text = "$progress%"
            routingManager.updateParameters {
                it.copy(compressorAmount = progress / 100f, activePreset = DspParameters.PRESET_CUSTOM)
            }
        }

        tvDeEsserVal = view.findViewById(R.id.tv_deesser_val)
        seekDeEsser = bindSeekBar(view, R.id.seek_deesser) { progress ->
            tvDeEsserVal?.text = "$progress%"
            routingManager.updateParameters {
                it.copy(deEsserAmount = progress / 100f, activePreset = DspParameters.PRESET_CUSTOM)
            }
        }

        // Vocal Tone & Wide Side Reverb
        tvVocalMidVal = view.findViewById(R.id.tv_vocal_mid_val)
        seekVocalMid = bindSeekBar(view, R.id.seek_vocal_mid) { progress ->
            val db = (progress / 2f) - 12f
            tvVocalMidVal?.text = formatDb(db)
            routingManager.updateParameters { it.copy(vocalMidDb = db, activePreset = DspParameters.PRESET_CUSTOM) }
        }

        tvVocalHighVal = view.findViewById(R.id.tv_vocal_high_val)
        seekVocalHigh = bindSeekBar(view, R.id.seek_vocal_high) { progress ->
            val db = (progress / 2f) - 12f
            tvVocalHighVal?.text = formatDb(db)
            routingManager.updateParameters { it.copy(vocalHighDb = db, activePreset = DspParameters.PRESET_CUSTOM) }
        }

        tvVocalTrebleVal = view.findViewById(R.id.tv_vocal_treble_val)
        seekVocalTreble = bindSeekBar(view, R.id.seek_vocal_treble) { progress ->
            val db = (progress / 2f) - 12f
            tvVocalTrebleVal?.text = formatDb(db)
            routingManager.updateParameters { it.copy(vocalTrebleDb = db, activePreset = DspParameters.PRESET_CUSTOM) }
        }

        tvStereoWidthVal = view.findViewById(R.id.tv_stereo_width_val)
        seekStereoWidth = bindSeekBar(view, R.id.seek_stereo_width) { progress ->
            tvStereoWidthVal?.text = "$progress%"
            routingManager.updateParameters {
                it.copy(stereoWidth = progress / 100f, activePreset = DspParameters.PRESET_CUSTOM)
            }
        }

        tvReverbMixVal = view.findViewById(R.id.tv_reverb_mix_val)
        seekReverbMix = bindSeekBar(view, R.id.seek_reverb_mix) { progress ->
            tvReverbMixVal?.text = "$progress%"
            routingManager.updateParameters {
                it.copy(reverbMix = progress / 100f, activePreset = DspParameters.PRESET_CUSTOM)
            }
        }

        tvReverbSizeVal = view.findViewById(R.id.tv_reverb_size_val)
        seekReverbSize = bindSeekBar(view, R.id.seek_reverb_size) { progress ->
            tvReverbSizeVal?.text = "$progress%"
            routingManager.updateParameters {
                it.copy(reverbSize = progress / 100f, activePreset = DspParameters.PRESET_CUSTOM)
            }
        }

        // 5-Band EQ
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
                eqValueLabels[bandIdx].text = formatDbShort(dbVal)
                if (!updatingUiProgrammatically) {
                    routingManager.updateParameters { current ->
                        val next = current.eqGainsDb.toMutableList()
                        next[bandIdx] = dbVal
                        current.copy(eqGainsDb = next, activePreset = DspParameters.PRESET_CUSTOM)
                    }
                }
            }
        }

        // Presets
        view.findViewById<Button>(R.id.btn_preset_reset).setOnClickListener {
            routingManager.applyPreset(DspParameters.resetFlat())
            bindParameters(routingManager.parameters.value)
        }
        view.findViewById<Button>(R.id.btn_preset_dynamic_radio).setOnClickListener {
            routingManager.applyPreset(DspParameters.dynamicRadio())
            bindParameters(routingManager.parameters.value)
        }
        view.findViewById<Button>(R.id.btn_preset_live_karaoke).setOnClickListener {
            routingManager.applyPreset(DspParameters.liveKaraoke())
            bindParameters(routingManager.parameters.value)
        }
    }

    private fun bindSeekBar(
        root: View,
        viewId: Int,
        onUserChanged: (Int) -> Unit,
    ): SeekBar {
        return root.findViewById<SeekBar>(viewId).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && !updatingUiProgrammatically) {
                        onUserChanged(progress)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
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
        return "$prefix$rounded dB"
    }

    private fun formatDbShort(db: Float): String {
        val rounded = (db * 10f).roundToInt() / 10f
        val prefix = if (rounded > 0f) "+" else ""
        return if (rounded % 1f == 0f) {
            "$prefix${rounded.toInt()} dB"
        } else {
            "$prefix$rounded dB"
        }
    }
}
