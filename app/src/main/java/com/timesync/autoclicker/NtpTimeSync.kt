package com.timesync.autoclicker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * High-resolution clock synchronization using independent NTP providers.
 *
 * The corrected wall-clock instant is anchored to elapsedRealtime so subsequent
 * scheduling is monotonic and is not affected by wall-clock changes.
 */
object NtpTimeSync {
    const val COMPARISON_REFERENCE_URL = "https://time.is/id/Indonesia"
    private const val NTP_PORT = 123
    private const val PACKET_SIZE = 48
    private const val SOCKET_TIMEOUT_MS = 1_800
    private const val MAX_ACCEPTED_RTT_MS = 2_000L
    private const val MAX_OFFSET_SPREAD_MS = 100L
    private const val MAX_ABSOLUTE_OFFSET_MS = 60_000L
    private const val MAX_GNSS_FIX_AGE_MS = 30_000L
    private const val MAX_NTP_GNSS_OFFSET_DELTA_MS = 500L
    private const val MAX_SYNC_AGE_MS = 15L * 60L * 1_000L

    private val ntpHosts = listOf(
        "ntp.bmkg.go.id",
        "time.cloudflare.com",
        "time.nist.gov"
    )

    private data class Sample(val offsetMs: Long, val roundTripMs: Long)
    private data class Probe(val host: String, val sample: Sample?, val error: String?)

    @Volatile private var baseServerEpochMs = System.currentTimeMillis()
    @Volatile private var baseElapsedRealtimeMs = SystemClock.elapsedRealtime()
    @Volatile private var syncReadyFlag = false
    @Volatile private var lastSuccessfulSyncElapsedMs = 0L

    @Volatile var lastRoundTripMs: Long = -1L
        private set

    @Volatile var lastSyncDetail: String = "Belum sinkron"
        private set

    val isSyncReady: Boolean
        get() {
            if (syncReadyFlag &&
                SystemClock.elapsedRealtime() - lastSuccessfulSyncElapsedMs > MAX_SYNC_AGE_MS
            ) {
                syncReadyFlag = false
                lastSyncDetail = "Sinkronisasi kedaluwarsa; lakukan sinkron ulang"
            }
            return syncReadyFlag
        }

    fun currentTimeMillis(): Long =
        baseServerEpochMs + (SystemClock.elapsedRealtime() - baseElapsedRealtimeMs)

    fun syncNow(
        context: Context? = null,
        onComplete: ((offsetMs: Long, rttMs: Long, ok: Boolean) -> Unit)? = null
    ) {
        thread(name = "timesyn-ntp-sync") {
            try {
                // One initial sample from each independent provider.
                val probes = ntpHosts.map { queryNtp(it) }.toMutableList()

                // Repeat only hosts that responded. Retries improve resilience but
                // never count as additional independent providers in the quorum.
                val respondingHosts = probes.filter { it.sample != null }.map { it.host }.distinct()
                respondingHosts.forEach { host -> probes += queryNtp(host) }

                val valid = probes.filter {
                    it.sample != null && it.sample.roundTripMs in 0L..MAX_ACCEPTED_RTT_MS
                }
                val perProviderOffsets = valid.groupBy { it.host }.mapValues { (_, samples) ->
                    TimeSyncMath.medianAverage(samples.mapNotNull { it.sample?.offsetMs })!!
                }
                val independentHosts = perProviderOffsets.keys
                if (independentHosts.size < 2) {
                    val failures = probes.filter { it.sample == null }
                        .joinToString("; ") { "${it.host}: ${it.error ?: "tidak merespons"}" }
                    throw IllegalStateException(
                        "Quorum NTP gagal: hanya ${independentHosts.size}/3 sumber independen valid. " +
                            failures.ifBlank { "Diperlukan minimal dua server NTP." }
                    )
                }

                val offsets = perProviderOffsets.values.sorted()
                val spread = offsets.last() - offsets.first()
                if (spread > MAX_OFFSET_SPREAD_MS) {
                    throw IllegalStateException(
                        "Sumber NTP berbeda ${spread} ms (batas ${MAX_OFFSET_SPREAD_MS} ms); sinkronisasi ditolak."
                    )
                }

                val medianOffset = TimeSyncMath.medianAverage(offsets)
                    ?: throw IllegalStateException("Sampel NTP kosong.")
                if (abs(medianOffset) > MAX_ABSOLUTE_OFFSET_MS) {
                    throw IllegalStateException(
                        "Selisih jam perangkat terlalu besar (${medianOffset} ms); periksa jam sistem perangkat."
                    )
                }

                // Optional independent GNSS cross-check. NTP remains usable when
                // location permission is absent or no fresh GPS fix is available.
                val gnssOffset = context?.let { readFreshGnssOffsetMs(it) }
                if (gnssOffset != null && abs(gnssOffset - medianOffset) > MAX_NTP_GNSS_OFFSET_DELTA_MS) {
                    throw IllegalStateException(
                        "Waktu NTP dan GNSS berbeda ${abs(gnssOffset - medianOffset)} ms " +
                            "(batas ${MAX_NTP_GNSS_OFFSET_DELTA_MS} ms). Sinkronisasi ditolak."
                    )
                }

                val medianRtt = valid.mapNotNull { it.sample?.roundTripMs }.minOrNull() ?: -1L
                val correctedWallNow = System.currentTimeMillis() + medianOffset
                val elapsedNow = SystemClock.elapsedRealtime()
                baseServerEpochMs = correctedWallNow
                baseElapsedRealtimeMs = elapsedNow
                AutoClickAccessibilityService.ntpOffsetMs = medianOffset
                lastRoundTripMs = medianRtt
                lastSuccessfulSyncElapsedMs = elapsedNow
                syncReadyFlag = true
                val gnssStatus = if (gnssOffset != null) "GNSS cocok" else "GNSS tidak tersedia/izin belum diberikan"
                lastSyncDetail = "NTP quorum ${independentHosts.size}/3 • spread ${spread} ms • ${gnssStatus}"
                onComplete?.invoke(medianOffset, medianRtt, true)
            } catch (error: Exception) {
                syncReadyFlag = false
                lastSyncDetail = error.message ?: "Sinkronisasi NTP gagal"
                onComplete?.invoke(AutoClickAccessibilityService.ntpOffsetMs, 0L, false)
            }
        }
    }

    private fun readFreshGnssOffsetMs(context: Context): Long? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return null

        return runCatching {
            val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val fix = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: return null
            val nowElapsedNs = SystemClock.elapsedRealtimeNanos()
            val fixElapsedNs = fix.elapsedRealtimeNanos
            if (fixElapsedNs <= 0L || nowElapsedNs < fixElapsedNs) return null
            val ageMs = (nowElapsedNs - fixElapsedNs) / 1_000_000L
            if (ageMs > MAX_GNSS_FIX_AGE_MS || fix.time <= 0L) return null
            val projectedGnssEpochMs = fix.time + ageMs
            projectedGnssEpochMs - System.currentTimeMillis()
        }.getOrNull()
    }

    private fun queryNtp(host: String): Probe {
        val result = runCatching {
            val address = InetAddress.getByName(host)
            val request = ByteArray(PACKET_SIZE)
            request[0] = 0x23 // LI=0, VN=4, client mode

            DatagramSocket().use { socket ->
                socket.soTimeout = SOCKET_TIMEOUT_MS
                val t1WallMs = System.currentTimeMillis()
                val t1ElapsedMs = SystemClock.elapsedRealtime()
                TimeSyncMath.writeNtpTimestamp(request, 40, t1WallMs)
                socket.send(DatagramPacket(request, request.size, address, NTP_PORT))

                val response = ByteArray(PACKET_SIZE)
                val responsePacket = DatagramPacket(response, response.size)
                socket.receive(responsePacket)
                require(responsePacket.length >= PACKET_SIZE) { "Paket NTP terlalu pendek dari $host" }
                require(responsePacket.address == address && responsePacket.port == NTP_PORT) {
                    "Sumber respons NTP tidak cocok dari $host"
                }

                val roundTripMs = (SystemClock.elapsedRealtime() - t1ElapsedMs).coerceAtLeast(0L)
                require((0 until 8).all { response[24 + it] == request[40 + it] }) {
                    "Originate timestamp NTP tidak cocok dari $host"
                }

                val firstByte = response[0].toInt() and 0xff
                val leapIndicator = (firstByte ushr 6) and 0x3
                val mode = firstByte and 0x7
                val stratum = response[1].toInt() and 0xff
                require(leapIndicator != 3) { "Server NTP belum tersinkron dari $host" }
                require(mode == 4 || mode == 5) { "Mode NTP tidak valid dari $host" }
                require(stratum in 1..15) { "Stratum NTP tidak valid dari $host" }
                require(roundTripMs <= MAX_ACCEPTED_RTT_MS) { "RTT NTP terlalu tinggi dari $host" }

                val t2ServerReceiveMs = TimeSyncMath.readNtpTimestamp(response, 32)
                    ?: throw IllegalStateException("Timestamp receive NTP tidak valid dari $host")
                val t3ServerTransmitMs = TimeSyncMath.readNtpTimestamp(response, 40)
                    ?: throw IllegalStateException("Timestamp transmit NTP tidak valid dari $host")
                require(t3ServerTransmitMs >= t2ServerReceiveMs) {
                    "Urutan timestamp NTP tidak valid dari $host"
                }

                // Derive T4 from monotonic RTT; do not use a second wall-clock read.
                val t4ClientMs = t1WallMs + roundTripMs
                val offset = TimeSyncMath.estimateNtpOffset(
                    t1ClientMs = t1WallMs,
                    t2ServerReceiveMs = t2ServerReceiveMs,
                    t3ServerTransmitMs = t3ServerTransmitMs,
                    t4ClientMs = t4ClientMs
                )
                Sample(offset, roundTripMs)
            }
        }
        return result.fold(
            onSuccess = { Probe(host, it, null) },
            onFailure = { Probe(host, null, it.message ?: it.javaClass.simpleName) }
        )
    }
}