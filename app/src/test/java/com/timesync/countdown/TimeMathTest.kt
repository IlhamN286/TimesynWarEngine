package com.timesync.countdown

import org.junit.Assert.*
import org.junit.Test

class TimeMathTest {
    @Test fun outlierDibuang() {
        val c = TimeMath.consensus(listOf(Sample(100, 40), Sample(104, 20), Sample(102, 30), Sample(900, 10)))!!
        assertEquals(102, c.offsetMs)
        assertEquals(3, c.sources)
    }
    @Test fun quorumKurang() = assertNull(TimeMath.consensus(listOf(Sample(1, 1), Sample(2, 1))))
    @Test fun targetLewatPindahBesok() {
        val noon = TimeMath.nextTarget("12:00:00", 0)!!
        assertEquals(noon + 86_400_000, TimeMath.nextTarget("12:00:00.000", noon))
        assertEquals("12:00:00.000", TimeMath.format(noon))
    }
    @Test fun formatSalah() = assertNull(TimeMath.nextTarget("25:00:00", 0))
}
