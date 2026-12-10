package com.timesync.countdown

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** offsetMs = waktu server (epoch) dikurangi jam monotonik perangkat. */
data class Sample(val offsetMs: Long, val delayMs: Long)
data class Consensus(val offsetMs: Long, val errorMs: Long, val sources: Int)

object TimeMath {
    val WIB: ZoneId = ZoneId.of("Asia/Jakarta")

    private fun median(v: List<Long>): Long {
        val s = v.sorted()
        return (s[(s.size - 1) / 2] + s[s.size / 2]) / 2
    }

    /** Satu sampel terbaik per server; server yang menyimpang dibuang. */
    fun consensus(best: List<Sample>, tolerance: Long = 50, quorum: Int = 3): Consensus? {
        if (best.size < quorum) return null
        val mid = median(best.map { it.offsetMs })
        val good = best.filter { kotlin.math.abs(it.offsetMs - mid) <= tolerance }
        if (good.size < quorum) return null
        return Consensus(median(good.map { it.offsetMs }), good.minOf { it.delayMs } / 2, good.size)
    }

    /** Menerima HH:mm:ss, HH:mm:ss.SSS, atau HH:mm:ss:SSS. */
    fun nextTarget(text: String, nowMs: Long): Long? {
        val m = Regex("""(\d{1,2}):(\d{2}):(\d{2})(?:[.:](\d{3}))?""").matchEntire(text.trim()) ?: return null
        val (h, min, s, ms) = m.destructured
        if (h.toInt() > 23 || min.toInt() > 59 || s.toInt() > 59) return null
        val time = LocalTime.of(h.toInt(), min.toInt(), s.toInt(), (ms.ifEmpty { "0" }).toInt() * 1_000_000)
        var target = Instant.ofEpochMilli(nowMs).atZone(WIB).with(time)
        if (target.toInstant().toEpochMilli() <= nowMs) target = target.plusDays(1)
        return target.toInstant().toEpochMilli()
    }

    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(WIB)
    fun format(epochMs: Long): String = clock.format(Instant.ofEpochMilli(epochMs))
}
