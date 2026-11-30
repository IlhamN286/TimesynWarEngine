package com.timesync.autoclicker.profile

import com.timesync.autoclicker.TargetTimeParser

object ProfileValidator {
    const val MAX_ACTIONS = 10
    const val MIN_ACTION_DELAY_MS = 50L
    const val MAX_ACTION_DELAY_MS = 5000L

    fun validate(profile: ApplicationProfile): String? {
        if (profile.name.isBlank()) return "Nama profile wajib diisi."
        if (!PACKAGE_PATTERN.matches(profile.packageName)) return "Package name tidak valid."
        if (TargetTimeParser.parseMillisOfDay(profile.timing.targetTime) == null) {
            return "Target time harus menggunakan HH:mm:ss:SSS."
        }
        if (profile.timing.executionOffsetMs !in -500..500) return "Execution Offset harus -500 sampai +500 ms."
        if (profile.timing.clickIntervalMs !in 50L..1000L) return "Click Interval harus 50–1000 ms."
        if (profile.timing.refreshDelayMs !in 50L..1200L) return "Delay Target harus 50–1200 ms."
        if (profile.layout.actions.size > MAX_ACTIONS) return "Maksimal $MAX_ACTIONS titik aksi."
        if (profile.layout.actions.any { it.x !in 0f..1f || it.y !in 0f..1f }) {
            return "Koordinat harus berada dalam rentang 0–1."
        }
        if (profile.layout.actions.any { it.delayAfterMs != 0L && it.delayAfterMs !in MIN_ACTION_DELAY_MS..MAX_ACTION_DELAY_MS }) {
            return "Jeda khusus action harus 0 atau 50–5000 ms (0 memakai timing profile)."
        }
        if (profile.layout.actions.map { it.order }.toSet().size != profile.layout.actions.size) {
            return "Urutan action tidak boleh duplikat."
        }
        return null
    }

    private val PACKAGE_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
}
