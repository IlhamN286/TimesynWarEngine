package com.timesync.countdown

import android.app.Activity
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.*
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }
    private var offset: Long? = null
    private var syncedAt = 0L
    private var target: Long? = null
    private var lastSecond = 0L
    private lateinit var clock: TextView
    private lateinit var countdown: TextView
    private lateinit var status: TextView

    private fun now() = SystemClock.elapsedRealtime() + (offset ?: 0)

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 96, 48, 48)
        }
        fun text(size: Float) = TextView(this).apply {
            textSize = size
            gravity = Gravity.CENTER
            root.addView(this)
        }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
            root.addView(this)
        }
        clock = text(36f)
        status = text(14f)
        val input = EditText(this).apply {
            hint = "Target WIB, contoh 12:00:00.000"
            setText("12:00:00.000")
            gravity = Gravity.CENTER
            root.addView(this)
        }
        countdown = text(48f)
        button("SINKRONKAN") { sync() }
        button("MULAI HITUNG MUNDUR") {
            val fresh = offset != null && SystemClock.elapsedRealtime() - syncedAt < 15 * 60_000
            if (!fresh) status.text = "Sinkronkan dulu (berlaku 15 menit)"
            else {
                target = TimeMath.nextTarget(input.text.toString(), now())
                lastSecond = 0
                if (target == null) status.text = "Format jam salah"
            }
        }
        button("BATAL") { target = null; countdown.text = "" }
        setContentView(ScrollView(this).apply { addView(root) })
        handler.post(tick)
        sync()
    }

    private fun sync() {
        status.text = "Menyinkronkan…"
        thread {
            val result = runCatching { Ntp.sync() }.getOrNull()
            handler.post {
                if (result == null) status.text = "Sinkronisasi gagal, cek koneksi lalu coba lagi"
                else {
                    offset = result.offsetMs
                    syncedAt = SystemClock.elapsedRealtime()
                    val diff = result.offsetMs + SystemClock.elapsedRealtime() - System.currentTimeMillis()
                    status.text = "Selisih jam HP ${"%+d".format(diff)} ms · perkiraan galat ±${result.errorMs} ms · ${result.sources} server"
                }
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            clock.text = if (offset == null) "--:--:--.---" else TimeMath.format(now())
            var wait = 16L
            target?.let { end ->
                val left = end - now()
                if (left <= 0) {
                    countdown.text = "TAP SEKARANG"
                    tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 600)
                    getSystemService(Vibrator::class.java)
                        .vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE))
                    target = null
                } else {
                    countdown.text = "%02d:%02d:%02d.%03d".format(
                        left / 3_600_000, left / 60_000 % 60, left / 1000 % 60, left % 1000)
                    val second = (left + 999) / 1000
                    if (second <= 3 && second != lastSecond) tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
                    lastSecond = second
                    wait = minOf(wait, left)
                }
            }
            handler.postDelayed(this, wait)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tone.release()
        super.onDestroy()
    }
}
