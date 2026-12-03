package org.beamcam

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Picks the encoder's bitrate from how the network keeps up, so a slow Wi-Fi gets a softer
 * picture instead of seconds of lag.
 *
 * Trouble (frames waiting too long on the phone, or lost on the way) backs off to what actually
 * got through lately, at least by [BACK_OFF] and at most by [MAX_BACK_OFF], so a short stall
 * that let nothing through does not drop straight to the floor. Calm seconds raise it again slowly.
 */
class BitrateController(
    private val ceiling: Int,
    private val floor: Int = min(ceiling, FLOOR),
) {
    var bitrate = ceiling
        private set

    private var windowStart = -1L
    private var windowBytes = 0L
    private var lastChange = Long.MIN_VALUE / 2
    private var lastTrouble = Long.MIN_VALUE / 2

    /** A video frame of [bytes] was sent. Returns the new bitrate when it changes. */
    fun onSent(now: Long, bytes: Int): Int? {
        if (windowStart < 0) windowStart = now
        windowBytes += bytes
        if (now - max(lastChange, lastTrouble) >= CALM_MS && bitrate < ceiling) {
            return change(now, bitrate * RAISE)
        }
        return null
    }

    /** Frames had to wait, were dropped or were lost. Returns the new bitrate when it changes. */
    fun onTrouble(now: Long): Int? {
        lastTrouble = now
        if (holding(now)) return null
        var wanted = bitrate * BACK_OFF
        val elapsed = now - windowStart
        if (windowStart >= 0 && elapsed >= MIN_WINDOW_MS) {
            wanted = min(wanted, windowBytes * 8 * 1000.0 / elapsed * CARRIED_SHARE)
        }
        wanted = max(wanted, bitrate * MAX_BACK_OFF)
        return change(now, wanted)
    }

    /** Right after a change the old queue still drains and the encoder still adapts: judge later. */
    private fun holding(now: Long) = now - lastChange < HOLD_MS

    private fun change(now: Long, wanted: Double): Int? {
        lastChange = now
        windowStart = now
        windowBytes = 0
        val next = wanted.roundToInt().coerceIn(floor, ceiling)
        if (next == bitrate) return null
        bitrate = next
        return next
    }

    companion object {
        const val FLOOR = 500_000
        const val HOLD_MS = 1000L
        const val CALM_MS = 3000L
        const val MIN_WINDOW_MS = 500L
        const val BACK_OFF = 0.7
        const val MAX_BACK_OFF = 0.5
        const val CARRIED_SHARE = 0.8
        const val RAISE = 1.2

        /** Kernel send buffer for about 0.1 s of video (Linux doubles it, and counts overhead). */
        fun sendBufferBytes(bitrate: Int) = max(MIN_SEND_BUFFER_BYTES, bitrate / 8 / 10)

        private const val MIN_SEND_BUFFER_BYTES = 16 * 1024
    }
}
