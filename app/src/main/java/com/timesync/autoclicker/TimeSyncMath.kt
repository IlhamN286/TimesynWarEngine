package com.timesync.autoclicker

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Pure time calculations shared by the NTP synchronizer and JVM tests. */
internal object TimeSyncMath {
    private const val HTTP_DATE_PATTERN = "EEE, dd MMM yyyy HH:mm:ss z"
    private const val NTP_EPOCH_OFFSET_SECONDS = 2_208_988_800L

    // Kept for compatibility with older persisted/test data; live sync now uses NTP timestamps.
    fun parseHttpDate(dateHeader: String?): Long? {
        if (dateHeader.isNullOrBlank()) return null
        return try {
            val formatter = SimpleDateFormat(HTTP_DATE_PATTERN, Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("GMT")
            }
            formatter.parse(dateHeader)?.time
        } catch (_: Exception) {
            null
        }
    }

    fun estimateOffset(serverDateMs: Long, roundTripMs: Long, localNowMs: Long): Long {
        val safeRtt = roundTripMs.coerceAtLeast(1L)
        return serverDateMs + (safeRtt / 2L) + 500L - localNowMs
    }

    /** NTP four-timestamp offset: ((T2-T1) + (T3-T4)) / 2. */
    fun estimateNtpOffset(t1ClientMs: Long, t2ServerReceiveMs: Long, t3ServerTransmitMs: Long, t4ClientMs: Long): Long =
        ((t2ServerReceiveMs - t1ClientMs) + (t3ServerTransmitMs - t4ClientMs)) / 2L

    /** Convert an NTP 64-bit timestamp (seconds + fraction) to Unix epoch milliseconds. */
    fun readNtpTimestamp(packet: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset + 8 > packet.size) return null
        val seconds = ((packet[offset].toLong() and 0xffL) shl 24) or
            ((packet[offset + 1].toLong() and 0xffL) shl 16) or
            ((packet[offset + 2].toLong() and 0xffL) shl 8) or
            (packet[offset + 3].toLong() and 0xffL)
        val fraction = ((packet[offset + 4].toLong() and 0xffL) shl 24) or
            ((packet[offset + 5].toLong() and 0xffL) shl 16) or
            ((packet[offset + 6].toLong() and 0xffL) shl 8) or
            (packet[offset + 7].toLong() and 0xffL)
        val unixSeconds = seconds - NTP_EPOCH_OFFSET_SECONDS
        if (unixSeconds < 0L) return null
        return unixSeconds * 1_000L + ((fraction * 1_000L + 0x8000_0000L) ushr 32)
    }

    /** Write a client transmit timestamp into an NTP packet. */
    fun writeNtpTimestamp(packet: ByteArray, offset: Int, epochMs: Long) {
        require(offset >= 0 && offset + 8 <= packet.size) { "NTP timestamp offset out of range" }
        require(epochMs >= 0L) { "NTP timestamp must be non-negative" }
        val seconds = epochMs / 1_000L + NTP_EPOCH_OFFSET_SECONDS
        val fraction = ((epochMs % 1_000L) * 0x1_0000_0000L) / 1_000L
        packet[offset] = (seconds ushr 24).toByte()
        packet[offset + 1] = (seconds ushr 16).toByte()
        packet[offset + 2] = (seconds ushr 8).toByte()
        packet[offset + 3] = seconds.toByte()
        packet[offset + 4] = (fraction ushr 24).toByte()
        packet[offset + 5] = (fraction ushr 16).toByte()
        packet[offset + 6] = (fraction ushr 8).toByte()
        packet[offset + 7] = fraction.toByte()
    }

    fun median(values: List<Long>): Long? {
        if (values.isEmpty()) return null
        return values.sorted()[values.size / 2]
    }

    /** Median that averages the two central values for an even-sized sample. */
    fun medianAverage(values: List<Long>): Long? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            sorted[middle - 1] / 2L + sorted[middle] / 2L +
                (sorted[middle - 1] % 2L + sorted[middle] % 2L) / 2L
        } else sorted[middle]
    }

    fun pingLead(roundTripMs: Long): Long =
        ((roundTripMs / 2L) + 15L).coerceIn(25L, 160L)
}