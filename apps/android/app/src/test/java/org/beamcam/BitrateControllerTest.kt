package org.beamcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BitrateControllerTest {
    private val control = BitrateController(ceiling = 4_000_000, floor = 500_000)
    private var now = 0L

    /** 30 fps of [bytes] frames for [ms]. Returns the changes. */
    private fun stream(ms: Long, bytes: Int = 16_000): List<Int> {
        val changes = mutableListOf<Int>()
        val end = now + ms
        while (now < end) {
            control.onSent(now, bytes)?.let { changes += it }
            now += 33
        }
        return changes
    }

    @Test
    fun `keeps the ceiling without trouble`() {
        assertEquals(emptyList<Int>(), stream(10_000))
        assertEquals(4_000_000, control.bitrate)
    }

    @Test
    fun `backs off to a share of what got through`() {
        val control = BitrateController(ceiling = 1_500_000, floor = 500_000)
        // 4 KB per frame at 30 fps: about 1 Mbit/s got through.
        var now = 0L
        while (now < 1_000) {
            control.onSent(now, 4_000)
            now += 33
        }
        assertEquals(780_000.0, control.onTrouble(now)!!.toDouble(), 20_000.0)
    }

    @Test
    fun `backs off at most by half`() {
        stream(1_000, bytes = 4_000)
        assertEquals(2_000_000, control.onTrouble(now))
        // A stall: nothing got through.
        now += BitrateController.HOLD_MS
        assertEquals(1_000_000, control.onTrouble(now))
    }

    @Test
    fun `backs off at least by a fixed share`() {
        // Plenty got through (an encoder overshooting), yet frames had to wait.
        stream(1_000, bytes = 40_000)
        assertEquals(2_800_000, control.onTrouble(now))
    }

    @Test
    fun `a short window says too little about the link`() {
        stream(300, bytes = 1_000)
        assertEquals(2_800_000, control.onTrouble(now))
    }

    @Test
    fun `waits for the queue to drain before backing off again`() {
        assertEquals(2_800_000, control.onTrouble(now))
        stream(900)
        assertNull(control.onTrouble(now))
        assertEquals(2_800_000, control.bitrate)
        stream(200)
        assertEquals(1_960_000, control.onTrouble(now))
    }

    @Test
    fun `never below the floor`() {
        val rates = mutableListOf<Int>()
        repeat(10) {
            control.onTrouble(now)?.let { rates += it }
            now += BitrateController.HOLD_MS
        }
        assertEquals(listOf(2_800_000, 1_400_000, 700_000, 500_000), rates)
        assertEquals(500_000, control.bitrate)
    }

    @Test
    fun `climbs back slowly after calm seconds, up to the ceiling`() {
        control.onTrouble(now)
        stream(1_000)
        control.onTrouble(now)
        assertEquals(1_960_000, control.bitrate)
        assertEquals(emptyList<Int>(), stream(2_990))
        val changes = stream(30_000)
        assertEquals(listOf(2_352_000, 2_822_400, 3_386_880, 4_000_000), changes)
        assertEquals(4_000_000, control.bitrate)
    }

    @Test
    fun `trouble while holding still postpones the climb`() {
        control.onTrouble(now)
        stream(500)
        assertNull(control.onTrouble(now))
        assertEquals(emptyList<Int>(), stream(2_900))
        assertEquals(listOf(3_360_000), stream(200))
    }

    @Test
    fun `a ceiling below the floor wins`() {
        val small = BitrateController(ceiling = 300_000)
        assertNull(small.onTrouble(0))
        assertEquals(300_000, small.bitrate)
    }

    @Test
    fun `kernel buffer holds about a tenth of a second, with a minimum`() {
        assertEquals(50_000, BitrateController.sendBufferBytes(4_000_000))
        assertEquals(16 * 1024, BitrateController.sendBufferBytes(1_000_000))
    }
}
