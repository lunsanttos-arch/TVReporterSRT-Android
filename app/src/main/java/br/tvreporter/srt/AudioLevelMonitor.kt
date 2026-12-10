package br.tvreporter.srt

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max

/** Nível de pico do microfone em dBFS (-60 = silêncio, 0 = máximo). */
object AudioLevelMonitor {
    const val FLOOR_DB = -60f

    private val _levelDb = MutableStateFlow(FLOOR_DB)
    val levelDb: StateFlow<Float> = _levelDb

    fun updateFromPcm16(data: ByteArray, bytesRead: Int) {
        var peak = 0
        var i = 0
        while (i + 1 < bytesRead) {
            val sample = ((data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xFF)).toShort().toInt()
            peak = max(peak, abs(sample))
            i += 2
        }
        _levelDb.value = toDb(peak / 32768f)
    }

    fun clear() {
        _levelDb.value = FLOOR_DB
    }

    private fun toDb(linear: Float): Float =
        if (linear <= 0f) FLOOR_DB else (20f * log10(linear)).coerceIn(FLOOR_DB, 0f)
}
