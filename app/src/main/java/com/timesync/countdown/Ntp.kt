package com.timesync.countdown

import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.random.Random

object Ntp {
    private val hosts = listOf("id.pool.ntp.org", "time.google.com", "time.cloudflare.com",
        "time.windows.com", "time.nist.gov")

    /** Blocking; panggil di luar UI thread. Semua server ditanya paralel. */
    fun sync(): Consensus? {
        val pool = Executors.newFixedThreadPool(hosts.size)
        try {
            val jobs = hosts.map { host ->
                Callable { (1..4).mapNotNull { runCatching { query(host) }.getOrNull() }.minByOrNull { it.delayMs } }
            }
            return TimeMath.consensus(pool.invokeAll(jobs).mapNotNull { it.get() })
        } finally {
            pool.shutdown()
        }
    }

    private fun query(host: String): Sample = DatagramSocket().use { socket ->
        socket.soTimeout = 1200
        socket.connect(InetAddress.getByName(host), 123)
        val out = ByteArray(48)
        out[0] = 0x23
        val nonce = Random.nextLong()
        ByteBuffer.wrap(out).putLong(40, nonce)
        val input = DatagramPacket(ByteArray(48), 48)
        val t1 = SystemClock.elapsedRealtime()
        socket.send(DatagramPacket(out, out.size))
        socket.receive(input)
        val t4 = SystemClock.elapsedRealtime()
        val b = ByteBuffer.wrap(input.data)
        val first = input.data[0].toInt() and 0xff
        require(input.length >= 48 && first and 7 == 4 && first ushr 6 != 3)
        require((input.data[1].toInt() and 0xff) in 1..15 && b.getLong(24) == nonce)
        fun time(at: Int): Long {
            val sec = b.getInt(at).toLong() and 0xffffffffL
            val frac = b.getInt(at + 4).toLong() and 0xffffffffL
            return (sec - 2_208_988_800L) * 1000 + (frac * 1000 ushr 32)
        }
        val t2 = time(32)
        val t3 = time(40)
        Sample(((t2 - t1) + (t3 - t4)) / 2, ((t4 - t1) - (t3 - t2)).coerceAtLeast(0))
    }
}
