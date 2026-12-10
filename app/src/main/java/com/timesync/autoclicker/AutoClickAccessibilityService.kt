package com.timesync.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import com.timesync.autoclicker.profile.ApplicationProfile
import com.timesync.autoclicker.profile.ActionPoint

class AutoClickAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AutoClickAccessibilityService? = null
        @Volatile var ntpOffsetMs: Long = 0L
        private const val CHANNEL_ID = "timesyn_secure_service"
        private const val NOTIF_ID = 3003
        private const val PREFS_NAME = "timesyn_war_prefs"

        const val MODE_SINGLE_TARGET = 0
        const val MODE_POPUP_BYPASS = 1
        const val MODE_SHIPPING_REFRESH = 2
    }

    private lateinit var windowManager: WindowManager
    private var target1View: CrosshairTargetView? = null
    private var target2View: CrosshairTargetView? = null
    private var controlBarView: LinearLayout? = null
    private var floatingClockView: TextView? = null
    private val profileTargetViews = mutableListOf<Pair<CrosshairTargetView, WindowManager.LayoutParams>>()
    private var activeProfile: ApplicationProfile? = null

    private lateinit var target1Params: WindowManager.LayoutParams
    private lateinit var target2Params: WindowManager.LayoutParams
    private lateinit var barParams: WindowManager.LayoutParams
    private lateinit var clockParams: WindowManager.LayoutParams

    private val handler = Handler(Looper.getMainLooper())
    private val clockHandler = Handler(Looper.getMainLooper())
    // Separate handler: stopExecution() must not erase gesture completion callbacks.
    private val gestureCallbackHandler = Handler(Looper.getMainLooper())

    private val isScheduled = AtomicBoolean(false)
    private val isExecuting = AtomicBoolean(false)
    private val gestureInFlight = AtomicBoolean(false)
    private var target1ScreenX = -1
    private var target1ScreenY = -1
    private var target2ScreenX = -1
    private var target2ScreenY = -1
    private var lastKnownScreenArea: Rect? = null
    private var lastKnownDensity: Float = 0f

    private var anchorTargetElapsedMs: Long = 0L
    private var executionMode = MODE_SHIPPING_REFRESH
    private var refreshDelayMs = 320L
    private var executionOffsetMs = 0L
    private var clickIntervalMs = 230L
    private var autoStopOnPageChange = true
    private var initialWindowClass: String? = null
    private var statusTextRef: TextView? = null
    private var btnStartRef: TextView? = null

    private val clockFormat = SimpleDateFormat("HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Jakarta")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val capabilities = serviceInfo?.capabilities ?: 0
        Log.i("TWE_GESTURE", "service_connected package=$packageName canPerformGestures=${capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0}")
        promoteToForeground()
    }

    private fun promoteToForeground() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Timesyn War Engine Service",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Menjaga presisi waktu eksekusi flash sale di latar belakang"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }

            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Timesyn War Engine Aktif")
                .setContentText("Siap tempur flash sale Shopee")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setOngoing(true)
                .setContentIntent(pendingIntent)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (_: Exception) { }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        updateOverlayPositionsForCurrentScreen()
        if (!isExecuting.get()) return
        val selectedProfile = activeProfile
        if (selectedProfile != null) {
            val eventPackage = event.packageName?.toString()
            if (eventPackage != null && eventPackage != selectedProfile.packageName && eventPackage != packageName) {
                stopExecution("TARGET BERUBAH")
            }
            return
        }
        if (!autoStopOnPageChange) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            try {
                val pkg = event.packageName?.toString() ?: return
                if (pkg == packageName) return
                val clsName = event.className?.toString() ?: return

                if (clsName.contains("Dialog", ignoreCase = true) ||
                    clsName.contains("Popup", ignoreCase = true) ||
                    clsName.contains("BottomSheet", ignoreCase = true)
                ) {
                    return
                }

                val isPaymentScreen = clsName.contains("Payment", ignoreCase = true) ||
                    clsName.contains("Pay", ignoreCase = true) ||
                    clsName.contains("Pin", ignoreCase = true) ||
                    clsName.contains("Cashier", ignoreCase = true) ||
                    clsName.contains("ShopeePay", ignoreCase = true) ||
                    clsName.contains("CheckoutPay", ignoreCase = true)

                val changedToPaymentWebView = initialWindowClass != null &&
                    initialWindowClass != clsName &&
                    clsName.contains("WebView", ignoreCase = true)

                if (isPaymentScreen || changedToPaymentWebView) {
                    stopExecution("TEMBUS!")
                }
            } catch (_: Exception) { }
        }
    }

    private fun stopExecution(label: String) {
        isScheduled.set(false)
        isExecuting.set(false)
        handler.removeCallbacksAndMessages(null)
        restoreTargetOverlays()
        restoreProfileTargetOverlays()
        statusTextRef?.text = label
        statusTextRef?.setTextColor(Color.parseColor("#10B981"))
        btnStartRef?.let {
            it.text = "MULAI"
            (it.background as GradientDrawable).setColor(Color.parseColor("#10B981"))
        }
    }

    override fun onInterrupt() {
        Log.w("TWE_GESTURE", "accessibility_service_interrupted")
        removeOverlay()
    }

    override fun onDestroy() {
        removeOverlay()
        instance = null
        super.onDestroy()
    }

    /** True while a scheduled countdown or automated action is active. */
    fun isCalibrationBusy(): Boolean = isScheduled.get() || isExecuting.get()

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * Returns screen coordinates that avoid system bars and display cutouts.
     * Coordinates are in the same screen space used by getLocationOnScreen()
     * and AccessibilityService.dispatchGesture().
     */
    private fun getSafeScreenArea(): Rect {
        val bounds: Rect
        var insetLeft = 0
        var insetTop = 0
        var insetRight = 0
        var insetBottom = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            bounds = Rect(metrics.bounds)
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            insetLeft = insets.left
            insetTop = insets.top
            insetRight = insets.right
            insetBottom = insets.bottom
        } else {
            @Suppress("DEPRECATION")
            val displayMetrics = android.util.DisplayMetrics().also {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(it)
            }
            bounds = Rect(0, 0, displayMetrics.widthPixels, displayMetrics.heightPixels)
            insetTop = getStatusBarHeight()
            val navId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
            insetBottom = if (navId > 0) resources.getDimensionPixelSize(navId) else 0
        }

        val safe = Rect(
            bounds.left + insetLeft,
            bounds.top + insetTop,
            bounds.right - insetRight,
            bounds.bottom - insetBottom
        )
        if (safe.width() < dp(100) || safe.height() < dp(100)) return bounds
        return safe
    }

    private fun normalizedPosition(prefs: android.content.SharedPreferences, key: String, mode: Int,
                                   axis: String, area: Rect, defaultFraction: Float): Float {
        val normalizedKey = "${key}_n${axis}_${mode}"
        val legacyKey = "${key}_${axis}_${mode}"
        val value = if (prefs.contains(normalizedKey)) {
            prefs.getFloat(normalizedKey, defaultFraction)
        } else {
            val legacy = prefs.getInt(legacyKey, Int.MIN_VALUE)
            val available = if (axis == "x") area.width() - dp(54) else area.height() - dp(54)
            val origin = if (axis == "x") area.left else area.top
            val migrated = if (legacy == Int.MIN_VALUE || available <= 0) defaultFraction
                else ((legacy - origin).toFloat() / available).coerceIn(0f, 1f)
            prefs.edit().putFloat(normalizedKey, migrated).apply()
            migrated
        }
        return value.coerceIn(0f, 1f)
    }

    private fun targetPosition(area: Rect, fractionX: Float, fractionY: Float): Pair<Int, Int> {
        val maxX = (area.right - area.left - dp(54)).coerceAtLeast(0)
        val maxY = (area.bottom - area.top - dp(54)).coerceAtLeast(0)
        return (area.left + fractionX * maxX).toInt() to (area.top + fractionY * maxY).toInt()
    }

    private fun saveNormalizedTargetPosition(prefs: android.content.SharedPreferences, key: String,
                                             mode: Int, x: Int, y: Int) {
        val area = getSafeScreenArea()
        val maxX = (area.width() - dp(54)).coerceAtLeast(1)
        val maxY = (area.height() - dp(54)).coerceAtLeast(1)
        val nx = ((x - area.left).toFloat() / maxX).coerceIn(0f, 1f)
        val ny = ((y - area.top).toFloat() / maxY).coerceIn(0f, 1f)
        prefs.edit().putFloat("${key}_nx_${mode}", nx).putFloat("${key}_ny_${mode}", ny).apply()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        handler.postDelayed({ updateOverlayPositionsForCurrentScreen() }, 120L)
    }

    private fun updateOverlayPositionsForCurrentScreen() {
        if (!::windowManager.isInitialized) return
        val area = getSafeScreenArea()
        val density = resources.displayMetrics.density
        val geometryChanged = lastKnownScreenArea != null &&
            (lastKnownScreenArea != area || lastKnownDensity != density)
        if (!geometryChanged && lastKnownScreenArea == area && lastKnownDensity == density) return
        if (geometryChanged && (isScheduled.get() || isExecuting.get())) {
            stopExecution("LAYAR BERUBAH")
        }
        lastKnownScreenArea = Rect(area)
        lastKnownDensity = density
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        target1View?.let { view ->
            if (view.isAttachedToWindow && ::target1Params.isInitialized) {
                val nx = normalizedPosition(prefs, "t1", executionMode, "x", area, 0.43f)
                val ny = normalizedPosition(prefs, "t1", executionMode, "y", area, 1f)
                val (x, y) = targetPosition(area, nx, ny)
                target1Params.x = x; target1Params.y = y
                try { windowManager.updateViewLayout(view, target1Params) } catch (_: Exception) { }
            }
        }
        target2View?.let { view ->
            if (view.isAttachedToWindow && ::target2Params.isInitialized) {
                val nx = normalizedPosition(prefs, "t2", executionMode, "x", area, 1f)
                val ny = normalizedPosition(prefs, "t2", executionMode, "y", area, 1f)
                val (x, y) = targetPosition(area, nx, ny)
                target2Params.x = x; target2Params.y = y
                try { windowManager.updateViewLayout(view, target2Params) } catch (_: Exception) { }
            }
        }

        val actions = activeProfile?.layout?.actions?.filter { it.enabled }?.sortedBy { it.order }.orEmpty()
        profileTargetViews.forEachIndexed { index, (view, params) ->
            val action = actions.getOrNull(index) ?: return@forEachIndexed
            params.x = (area.left + action.x.coerceIn(0f, 1f) * (area.width() - dp(54)).coerceAtLeast(0)).toInt()
            params.y = (area.top + action.y.coerceIn(0f, 1f) * (area.height() - dp(54)).coerceAtLeast(0)).toInt()
            try { windowManager.updateViewLayout(view, params) } catch (_: Exception) { }
        }
        Log.i("TWE_SCREEN", "screen_adapted bounds=${area.left},${area.top},${area.right},${area.bottom} density=${resources.displayMetrics.density}")
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showOverlay(
        scheduledEpochMs: Long,
        mode: Int,
        customRefreshDelayMs: Long,
        executionOffsetMs: Long,
        clickIntervalMs: Long,
        enableAutoStop: Boolean,
        profile: ApplicationProfile? = null
    ) {
        removeOverlay()
        activeProfile = profile
        promoteToForeground()

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val atomicNow = NtpTimeSync.currentTimeMillis()
        val deltaFromNowMs = (scheduledEpochMs - atomicNow).coerceAtLeast(0L)
        anchorTargetElapsedMs = SystemClock.elapsedRealtime() + deltaFromNowMs

        executionMode = mode
        refreshDelayMs = customRefreshDelayMs.coerceIn(50L, 1200L)
        this.executionOffsetMs = executionOffsetMs.coerceIn(-500L, 500L)
        this.clickIntervalMs = clickIntervalMs.coerceIn(50L, 1000L)
        autoStopOnPageChange = enableAutoStop

        val safeArea = getSafeScreenArea()
        lastKnownScreenArea = Rect(safeArea)
        lastKnownDensity = resources.displayMetrics.density

        if (profile == null) {
            target1View = CrosshairTargetView(this, "1", "#FACC15").also { view ->
                val nx = normalizedPosition(prefs, "t1", executionMode, "x", safeArea, 0.43f)
                val ny = normalizedPosition(prefs, "t1", executionMode, "y", safeArea, 1f)
                val (savedX, savedY) = targetPosition(safeArea, nx, ny)
                target1Params = createCrosshairParams(savedX, savedY)
                attachDragListener(view, target1Params, "t1", executionMode)
                try { windowManager.addView(view, target1Params) } catch (_: Exception) { }
            }

            if (executionMode != MODE_SINGLE_TARGET) {
                target2View = CrosshairTargetView(this, "2", "#4ADE80").also { view ->
                    val nx = normalizedPosition(prefs, "t2", executionMode, "x", safeArea, 1f)
                    val ny = normalizedPosition(prefs, "t2", executionMode, "y", safeArea, 1f)
                    val (savedX, savedY) = targetPosition(safeArea, nx, ny)
                    target2Params = createCrosshairParams(savedX, savedY)
                    attachDragListener(view, target2Params, "t2", executionMode)
                    try { windowManager.addView(view, target2Params) } catch (_: Exception) { }
                }
            }
        } else {
            profile.layout.actions.filter { it.enabled }.sortedBy { it.order }.forEach { action ->
                val view = CrosshairTargetView(this, action.order.toString(), "#FACC15")
                val left = (safeArea.left + action.x.coerceIn(0f, 1f) * (safeArea.width() - dp(54)).coerceAtLeast(0)).toInt()
                val top = (safeArea.top + action.y.coerceIn(0f, 1f) * (safeArea.height() - dp(54)).coerceAtLeast(0)).toInt()
                val params = createCrosshairParams(left, top)
                profileTargetViews.add(view to params)
                try { windowManager.addView(view, params) } catch (_: Exception) { }
            }
        }

        floatingClockView = TextView(this).apply {
            text = "19:59:59.0"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 18f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(Color.parseColor("#F5FFFFFF"))
                setStroke(dp(1), Color.parseColor("#94A3B8"))
            }
        }
        clockParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(14)
            y = dp(105)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        try {
            windowManager.addView(floatingClockView, clockParams)
            startFloatingClockTicker()
        } catch (_: Exception) { }

        val statusText = TextView(this).apply {
            text = "SIAP"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), 0, dp(8), 0)
        }
        statusTextRef = statusText

        val delayPresets = listOf(50L, 75L, 100L, 125L, 150L, 180L, 220L, 320L, 420L, 550L)
        var presetIdx = delayPresets.indexOf(refreshDelayMs).let { if (it >= 0) it else 1 }
        val btnDelay = createPillButton("${refreshDelayMs}ms", "#334155").apply {
            setOnClickListener {
                if (isScheduled.get() || isExecuting.get()) return@setOnClickListener
                presetIdx = (presetIdx + 1) % delayPresets.size
                refreshDelayMs = delayPresets[presetIdx]
                text = "${refreshDelayMs}ms"
                prefs.edit().putLong("refresh_delay_ms", refreshDelayMs).apply()
            }
        }

        val btnStart = createPillButton("MULAI", "#10B981")
        btnStartRef = btnStart
        val btnTest = createPillButton("TES", "#3B82F6")
        val btnClose = createPillButton("✕", "#475569")

        btnStart.setOnClickListener {
            if (!isScheduled.get() && !isExecuting.get() &&
                activeProfile != null && !isTargetPackageActive()
            ) {
                statusText.text = "BUKA APP TARGET"
                return@setOnClickListener
            }
            if (isScheduled.compareAndSet(false, true)) {
                isExecuting.set(false)
                        handler.removeCallbacksAndMessages(null)
                try {
                    initialWindowClass = rootInActiveWindow?.className?.toString()
                } catch (_: Exception) {
                    initialWindowClass = null
                }

                hideTargetOverlaysForClick()
                statusText.setTextColor(Color.parseColor("#38BDF8"))
                btnStart.text = "STOP"
                (btnStart.background as GradientDrawable).setColor(Color.parseColor("#EF4444"))
                startMonotonicCountdown(statusText, btnStart)
            } else {
                stopExecution("BATAL")
            }
        }

        btnTest.setOnClickListener {
            if (isScheduled.get() || isExecuting.get()) return@setOnClickListener
            if (activeProfile != null) {
                val firstAction = activeProfile?.layout?.actions?.filter { it.enabled }?.minByOrNull { it.order }
                if (firstAction == null) {
                    statusText.text = "TAMBAHKAN ACTION"
                    return@setOnClickListener
                }
                if (!isTargetPackageActive()) {
                    statusText.text = "BUKA APP TARGET"
                    return@setOnClickListener
                }
                hideProfileTargetOverlays()
                statusText.text = "TES ACTION 1..."
                performProfileTap(firstAction) { success ->
                    statusText.text = if (success) "TES TERKIRIM" else "TES GAGAL"
                    handler.postDelayed({ restoreProfileTargetOverlays() }, 900L)
                }
                return@setOnClickListener
            }
            hideTargetOverlaysForClick()
            statusText.text = "TES T1..."
            statusText.setTextColor(Color.parseColor("#38BDF8"))

            handler.postDelayed({
                performHybridTap(
                    params = target1Params,
                    fallbackKeywords = listOf("Konfirmasi", "Lanjutkan", "Simpan")
                ) { ok1, method1 ->
                    if (target2View != null) {
                        statusText.text = "TES T2..."
                        handler.postDelayed({
                            performHybridTap(
                                params = target2Params,
                                fallbackKeywords = listOf("Buat Pesanan", "Checkout", "Bayar Sekarang")
                            ) { ok2, method2 ->
                                val success = ok1 && ok2
                                statusText.text = "TES $method1 / $method2"
                                statusText.setTextColor(Color.parseColor(if (success) "#10B981" else "#EF4444"))
                                handler.postDelayed({
                                    restoreTargetOverlays()
                                    statusText.setTextColor(Color.parseColor("#E2E8F0"))
                                }, 900L)
                            }
                        }, refreshDelayMs)
                    } else {
                        statusText.text = if (ok1) "OK ($method1)" else "BLOKIR OS"
                        statusText.setTextColor(Color.parseColor(if (ok1) "#10B981" else "#EF4444"))
                        handler.postDelayed({
                            restoreTargetOverlays()
                            statusText.setTextColor(Color.parseColor("#E2E8F0"))
                        }, 900L)
                    }
                }
            }, 90L)
        }

        btnClose.setOnClickListener { removeOverlay() }

        controlBarView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(50).toFloat()
                setColor(Color.parseColor("#F20F172A"))
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            addView(statusText)
            addView(btnStart)
            addView(spaceView(5))
            if (executionMode == MODE_SHIPPING_REFRESH) {
                addView(btnDelay)
                addView(spaceView(5))
            }
            addView(btnTest)
            addView(spaceView(5))
            addView(btnClose)
        }

        barParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            windowManager.addView(controlBarView, barParams)
        } catch (_: Exception) { }
    }

    private fun startFloatingClockTicker() {
        val ticker = object : Runnable {
            override fun run() {
                val tv = floatingClockView ?: return
                if (!tv.isAttachedToWindow) return
                val nowMs = NtpTimeSync.currentTimeMillis()
                val tenths = (nowMs % 1000L) / 100L
                val timeStr = clockFormat.format(Date(nowMs))
                tv.text = "$timeStr.$tenths"
                clockHandler.postDelayed(this, 50L)
            }
        }
        clockHandler.post(ticker)
    }

    private fun hideProfileTargetOverlays() {
        profileTargetViews.forEach { (view, params) ->
            try {
                view.visibility = View.GONE
                params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                windowManager.updateViewLayout(view, params)
            } catch (_: Exception) { }
        }
    }

    private fun restoreProfileTargetOverlays() {
        profileTargetViews.forEach { (view, params) ->
            try {
                params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                view.visibility = View.VISIBLE
                windowManager.updateViewLayout(view, params)
            } catch (_: Exception) { }
        }
    }

    private fun captureTargetScreenPoint(view: View, target: Int) {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val x = location[0] + view.width / 2
        val y = location[1] + view.height / 2
        if (target == 1) {
            target1ScreenX = x
            target1ScreenY = y
        } else {
            target2ScreenX = x
            target2ScreenY = y
        }
        Log.i("TWE_GESTURE", "target_point_captured target=$target x=$x y=$y size=${view.width}x${view.height}")
    }

    private fun hideTargetOverlaysForClick() {
        val passFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        target1View?.let { v ->
            if (v.isAttachedToWindow) {
                try {
                    if (v.visibility == View.VISIBLE) captureTargetScreenPoint(v, 1)
                    v.visibility = View.GONE
                    target1Params.flags = passFlags
                    windowManager.updateViewLayout(v, target1Params)
                } catch (_: Exception) { }
            }
        }
        target2View?.let { v ->
            if (v.isAttachedToWindow) {
                try {
                    if (v.visibility == View.VISIBLE) captureTargetScreenPoint(v, 2)
                    v.visibility = View.GONE
                    target2Params.flags = passFlags
                    windowManager.updateViewLayout(v, target2Params)
                } catch (_: Exception) { }
            }
        }
    }

    private fun restoreTargetOverlays() {
        val normalFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        target1View?.let { v ->
            if (v.isAttachedToWindow) {
                try {
                    target1Params.flags = normalFlags
                    v.visibility = View.VISIBLE
                    v.alpha = 1.0f
                    windowManager.updateViewLayout(v, target1Params)
                } catch (_: Exception) { }
            }
        }
        target2View?.let { v ->
            if (v.isAttachedToWindow) {
                try {
                    target2Params.flags = normalFlags
                    v.visibility = View.VISIBLE
                    v.alpha = 1.0f
                    windowManager.updateViewLayout(v, target2Params)
                } catch (_: Exception) { }
            }
        }
    }

    private fun createCrosshairParams(startX: Int, startY: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            dp(54),
            dp(54),
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun createPillButton(label: String, hexBg: String): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(6), dp(11), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(50).toFloat()
                setColor(Color.parseColor(hexBg))
            }
        }
    }

    private fun spaceView(dpWidth: Int): View =
        View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(dpWidth), 1) }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        view: View,
        params: WindowManager.LayoutParams,
        keyPrefix: String,
        mode: Int
    ) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { _, event ->
            if (isScheduled.get() || isExecuting.get()) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    try {
                        params.x = initX + (event.rawX - touchX).toInt()
                        params.y = initY + (event.rawY - touchY).toInt()
                        windowManager.updateViewLayout(view, params)
                    } catch (_: Exception) { }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    saveNormalizedTargetPosition(
                        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                        keyPrefix, mode, params.x, params.y
                    )
                    true
                }
                else -> false
            }
        }
    }

    private fun isTargetPackageActive(): Boolean {
        val expected = activeProfile?.packageName ?: return true
        return try { rootInActiveWindow?.packageName?.toString() == expected } catch (_: Exception) { false }
    }

    fun showProfileOverlay(profile: ApplicationProfile, scheduledEpochMs: Long) {
        showOverlay(
            scheduledEpochMs = scheduledEpochMs,
            mode = MODE_SINGLE_TARGET,
            customRefreshDelayMs = profile.timing.refreshDelayMs,
            executionOffsetMs = profile.timing.executionOffsetMs.toLong(),
            clickIntervalMs = profile.timing.clickIntervalMs,
            enableAutoStop = true,
            profile = profile
        )
    }

    private fun performProfileTap(action: ActionPoint, onComplete: (Boolean) -> Unit) {
        val area = getSafeScreenArea()
        val markerHalf = dp(54) / 2f
        val x = (area.left + markerHalf + action.x.coerceIn(0f, 1f) * (area.width() - dp(54)).coerceAtLeast(0))
            .coerceIn(area.left + 1f, area.right - 1f)
        val y = (area.top + markerHalf + action.y.coerceIn(0f, 1f) * (area.height() - dp(54)).coerceAtLeast(0))
            .coerceIn(area.top + 1f, area.bottom - 1f)
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 45L))
            .build()
        val dispatched = try {
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { onComplete(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) { onComplete(false) }
            }, handler)
        } catch (_: Exception) { false }
        if (!dispatched) onComplete(false)
    }

    private fun executeProfileSequence(statusText: TextView) {
        val profile = activeProfile ?: return stopExecution("PROFILE HILANG")
        val actions = profile.layout.actions.filter { it.enabled }.sortedBy { it.order }
        if (actions.isEmpty()) return stopExecution("TIDAK ADA ACTION")
        if (!isTargetPackageActive()) return stopExecution("TARGET TIDAK AKTIF")
        hideProfileTargetOverlays()

        fun runAt(index: Int) {
            if (!isExecuting.get()) return
            if (!isTargetPackageActive()) return stopExecution("TARGET BERUBAH")
            if (index >= actions.size) return stopExecution("PROFILE SELESAI")
            val action = actions[index]
            statusText.text = "ACTION " + action.order + "/" + actions.size
            performProfileTap(action) { success ->
                if (!success) {
                    stopExecution("GESTURE GAGAL")
                } else {
                    val delay = action.delayAfterMs.takeIf { it > 0L } ?:
                        if (index == 0) profile.timing.refreshDelayMs else profile.timing.clickIntervalMs
                    handler.postDelayed({ runAt(index + 1) }, delay)
                }
            }
        }
        runAt(0)
    }

    private fun startMonotonicCountdown(statusText: TextView, btnStart: TextView) {
        val ticker = object : Runnable {
            override fun run() {
                if (!isScheduled.get()) return
                val nowElapsed = SystemClock.elapsedRealtime()
                val rawRemaining = anchorTargetElapsedMs - nowElapsed

                // Positive execution offset means dispatch earlier. The target is anchored
                // to elapsedRealtime, so wall-clock adjustments cannot move an armed session.
                val effectiveRemaining = rawRemaining - executionOffsetMs

                if (effectiveRemaining <= 0L) {
                    if (isScheduled.compareAndSet(true, false)) {
                        isExecuting.set(true)
                        statusText.text = "WAR!"
                        if (activeProfile != null) executeProfileSequence(statusText)
                        else executeFlashSaleSequence(statusText)
                    }
                } else {
                    val sec = rawRemaining / 1000
                    val ms = rawRemaining % 1000
                    statusText.text = String.format(Locale.US, "-%ds.%03d", sec, ms)
                    val nextDelay = when {
                        effectiveRemaining < 120L -> 1L
                        effectiveRemaining < 1000L -> 5L
                        else -> 20L
                    }
                    handler.postDelayed(this, nextDelay)
                }
            }
        }
        handler.post(ticker)
    }

    private fun executeFlashSaleSequence(statusText: TextView) {
        hideTargetOverlaysForClick()

        performHybridTap(
            params = target1Params,
            fallbackKeywords = listOf("Konfirmasi", "Lanjutkan", "Simpan")
        ) { ok, _ ->
            if (!ok) statusText.text = "CEK IZIN"
        }

        if (target2View != null) {
            val maxOrderLoops = 20
            var loopCount = 0
            var nextTapElapsedMs = SystemClock.elapsedRealtime() + refreshDelayMs

            val orderBurstRunnable = object : Runnable {
                override fun run() {
                    if (!isExecuting.get() || loopCount >= maxOrderLoops) {
                        stopExecution("SELESAI")
                        return
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (gestureInFlight.get()) {
                        handler.postDelayed(this, 1L)
                        return
                    }
                    val waitMs = nextTapElapsedMs - now
                    if (waitMs > 0L) {
                        handler.postDelayed(this, waitMs)
                        return
                    }

                    loopCount++
                    statusText.text = "ORDER #$loopCount"
                    performHybridTap(
                        params = target2Params,
                        fallbackKeywords = listOf("Buat Pesanan", "Checkout", "Bayar Sekarang")
                    )
                    nextTapElapsedMs = SystemClock.elapsedRealtime() + clickIntervalMs
                    handler.postDelayed(this, (nextTapElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                }
            }

            handler.postDelayed(orderBurstRunnable, refreshDelayMs)
        } else {
            var singleLoop = 0
            var nextTapElapsedMs = SystemClock.elapsedRealtime() + clickIntervalMs
            val singleBurstRunnable = object : Runnable {
                override fun run() {
                    if (!isExecuting.get() || singleLoop >= 12) {
                        stopExecution("SELESAI")
                        return
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (gestureInFlight.get()) {
                        handler.postDelayed(this, 1L)
                        return
                    }
                    val waitMs = nextTapElapsedMs - now
                    if (waitMs > 0L) {
                        handler.postDelayed(this, waitMs)
                        return
                    }

                    singleLoop++
                    statusText.text = "TAP #$singleLoop"
                    performHybridTap(
                        params = target1Params,
                        fallbackKeywords = listOf("Buat Pesanan", "Konfirmasi", "Beli Sekarang")
                    )
                    nextTapElapsedMs = SystemClock.elapsedRealtime() + clickIntervalMs
                    handler.postDelayed(this, (nextTapElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                }
            }
            handler.postDelayed(singleBurstRunnable, clickIntervalMs)
        }
    }

    private fun performHybridTap(
        params: WindowManager.LayoutParams,
        fallbackKeywords: List<String>,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        if (!gestureInFlight.compareAndSet(false, true)) {
            onResult?.invoke(false, "BUSY")
            return
        }

        val area = getSafeScreenArea()
        val safeMargin = dp(10).toFloat()
        val halfSize = dp(54) / 2f
        val statusBarOffset = getStatusBarHeight().toFloat()
        val fallbackX = (params.x.toFloat() + halfSize)
            .coerceIn(area.left + safeMargin, (area.right - safeMargin).coerceAtLeast(area.left + safeMargin + 1f))
        val fallbackY = (params.y.toFloat() + halfSize)
            .coerceIn(area.top + safeMargin, (area.bottom - safeMargin).coerceAtLeast(area.top + safeMargin + 1f))
        val capturedPoint = when {
            target1View != null && params === target1Params && target1ScreenX >= 0 -> target1ScreenX.toFloat() to target1ScreenY.toFloat()
            target2View != null && params === target2Params && target2ScreenX >= 0 -> target2ScreenX.toFloat() to target2ScreenY.toFloat()
            else -> fallbackX to fallbackY
        }
        val cx = capturedPoint.first.coerceIn(area.left + safeMargin, (area.right - safeMargin).coerceAtLeast(area.left + safeMargin + 1f))
        val cy = capturedPoint.second.coerceIn(area.top + safeMargin, (area.bottom - safeMargin).coerceAtLeast(area.top + safeMargin + 1f))
        Log.i("TWE_GESTURE", "tap_prepare x=${cx.toInt()} y=${cy.toInt()} fallback=${capturedPoint.first == fallbackX && capturedPoint.second == fallbackY} display=${sw.toInt()}x${sh.toInt()}")

        fun tryAccessibilityFallback(): Boolean {
            return try {
                val root = rootInActiveWindow ?: return false
                clickNodeAtCoordinate(root, cx.toInt(), cy.toInt()) ||
                    clickNodeAtCoordinate(root, cx.toInt(), (cy + statusBarOffset).toInt()) ||
                    clickNodeByKeywords(root, fallbackKeywords)
            } catch (_: Exception) {
                false
            }
        }

        try {
            // Popup-first guard is the only node action before the timed touch.
            // Normal coordinate/node traversal is deferred until dispatch fails,
            // avoiding extra work before the time-critical gesture and preventing
            // the previous node-click + gesture double activation.
            val root = rootInActiveWindow
            if (root != null && clickNodeByExactText(root, listOf("Coba Lagi", "OK", "Mengerti"))) {
                gestureInFlight.set(false)
                onResult?.invoke(true, "POPUP_OK")
                return
            }

            val path = Path().apply { moveTo(cx, cy) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 35L))
                .build()

            val callbackResolved = AtomicBoolean(false)
            val timeout = Runnable {
                if (callbackResolved.compareAndSet(false, true)) {
                    gestureInFlight.set(false)
                    Log.e("TWE_GESTURE", "gesture_callback_timeout x=${cx.toInt()} y=${cy.toInt()}")
                    onResult?.invoke(false, "CALLBACK_TIMEOUT")
                }
            }
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (!callbackResolved.compareAndSet(false, true)) return
                    gestureCallbackHandler.removeCallbacks(timeout)
                    gestureInFlight.set(false)
                    Log.i("TWE_GESTURE", "gesture_completed x=${cx.toInt()} y=${cy.toInt()}")
                    onResult?.invoke(true, "GESTURE_OK")
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (!callbackResolved.compareAndSet(false, true)) return
                    gestureCallbackHandler.removeCallbacks(timeout)
                    // A cancelled gesture may have partially reached the target; never
                    // issue a second click automatically because that could double-activate.
                    gestureInFlight.set(false)
                    Log.w("TWE_GESTURE", "gesture_cancelled x=${cx.toInt()} y=${cy.toInt()}")
                    onResult?.invoke(false, "CANCELLED")
                }
            }

            // A dedicated callback handler survives stopExecution() callback cleanup.
            val dispatched = dispatchGesture(gesture, callback, gestureCallbackHandler)
            if (!dispatched) {
                if (callbackResolved.compareAndSet(false, true)) {
                    val fallbackClicked = tryAccessibilityFallback()
                    gestureInFlight.set(false)
                    Log.e("TWE_GESTURE", "dispatch_rejected fallback=$fallbackClicked x=${cx.toInt()} y=${cy.toInt()}")
                    onResult?.invoke(fallbackClicked, if (fallbackClicked) "NODE_FALLBACK" else "DISPATCH_REJECTED")
                }
            } else {
                Log.i("TWE_GESTURE", "dispatch_accepted x=${cx.toInt()} y=${cy.toInt()} duration_ms=35")
                gestureCallbackHandler.postDelayed(timeout, 1500L)
            }
        } catch (error: Exception) {
            gestureInFlight.set(false)
            Log.e("TWE_GESTURE", "dispatch_exception", error)
            onResult?.invoke(false, "EXCEPTION")
        }
    }

    private fun getStatusBarHeight(): Int {
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else 0
    }

    private fun clickNodeAtCoordinate(node: AccessibilityNodeInfo?, x: Int, y: Int): Boolean {
        if (node == null) return false
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.contains(x, y)) return false

        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (clickNodeAtCoordinate(child, x, y)) {
                return true
            }
        }

        return performClickUpwards(node)
    }

    private fun clickNodeByExactText(root: AccessibilityNodeInfo, exactLabels: List<String>): Boolean {
        for (label in exactLabels) {
            val matches = root.findAccessibilityNodeInfosByText(label)
            if (!matches.isNullOrEmpty()) {
                for (m in matches) {
                    val txt = m.text?.toString()?.trim() ?: ""
                    if (txt.equals(label, ignoreCase = true) && performClickUpwards(m)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun clickNodeByKeywords(root: AccessibilityNodeInfo, keywords: List<String>): Boolean {
        for (kw in keywords) {
            val matches = root.findAccessibilityNodeInfosByText(kw)
            if (!matches.isNullOrEmpty()) {
                for (m in matches) {
                    if (performClickUpwards(m)) return true
                }
            }
        }
        return false
    }

    private fun performClickUpwards(node: AccessibilityNodeInfo?): Boolean {
        var curr = node
        var depth = 0
        while (curr != null && depth < 6) {
            if (curr.isClickable && curr.isEnabled) {
                if (curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            curr = curr.parent
            depth++
        }
        return false
    }

    fun removeOverlay() {
        isScheduled.set(false)
        isExecuting.set(false)
        handler.removeCallbacksAndMessages(null)
        clockHandler.removeCallbacksAndMessages(null)
        try {
            target1View?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
        } catch (_: Exception) { }
        try {
            target2View?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
        } catch (_: Exception) { }
        try {
            controlBarView?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
        } catch (_: Exception) { }
        try {
            floatingClockView?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
        } catch (_: Exception) { }
        target1View = null
        target2View = null
        profileTargetViews.forEach { (view, _) ->
            try { if (view.isAttachedToWindow) windowManager.removeView(view) } catch (_: Exception) { }
        }
        profileTargetViews.clear()
        activeProfile = null
        controlBarView = null
        floatingClockView = null
    }

    private class CrosshairTargetView(
        context: Context,
        private val label: String,
        hexColor: String
    ) : View(context) {

        private val baseColor = Color.parseColor(hexColor)

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
            style = Paint.Style.FILL
        }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }

        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 14f * resources.displayMetrics.density
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = (minOf(width, height) / 2f) - 4f

            canvas.drawCircle(cx, cy, radius, fillPaint)
            canvas.drawCircle(cx, cy, radius, strokePaint)

            canvas.drawLine(cx - radius, cy, cx + radius, cy, crossPaint)
            canvas.drawLine(cx, cy - radius, cx, cy + radius, crossPaint)

            val textY = cy - ((textPaint.descent() + textPaint.ascent()) / 2f)
            canvas.drawText(label, cx, textY, textPaint)
        }
    }
}
