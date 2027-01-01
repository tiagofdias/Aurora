package app.aurora.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamHealthTest {
    private val health = StreamHealth()
    private var now = 0L
    private var frames = Frames(0, 0)

    /** Looks twice a second for [seconds] at a stream showing [shown] and losing [lost] frames each time. */
    private fun watch(seconds: Double, playing: Boolean = true, shown: Int = 12, lost: Int = 0): HealthReport {
        lateinit var report: HealthReport
        repeat((seconds * 2).toInt()) {
            now += 500
            if (playing) frames = Frames(frames.shown + shown, frames.lost + lost)
            report = health.observe(now, playing, frames)
        }
        return report
    }

    @Test fun `a steady stream is stable, and a short dip doesn't count`() {
        watch(30.0)
        watch(0.5, playing = false)
        val r = watch(10.0)
        assertEquals(HealthReport(HealthReport.Level.Stable, 0, 0, 0f, poor = false, trouble = 0f), r)
    }

    @Test fun `stops are counted, and three in a minute are too many`() {
        repeat(2) { watch(10.0); watch(2.0, playing = false) }
        val two = watch(5.0)
        assertEquals(HealthReport.Level.Unstable, two.level)
        assertEquals(2 to 5_000L, two.stops to two.stoppedMs)
        assertFalse(two.poor)
        watch(2.0, playing = false)
        assertTrue(watch(1.0).poor)
        assertEquals(HealthReport.Level.Stable, watch(61.0).level)
    }

    @Test fun `one long stop is enough`() {
        watch(20.0)
        assertEquals(HealthReport.Level.Stopped, watch(4.0, playing = false).level)
        assertFalse(watch(3.0, playing = false).poor)
        assertTrue(watch(2.0, playing = false).poor)
    }

    @Test fun `a frozen picture is a stop, though the player says it plays`() {
        watch(20.0)
        assertEquals(HealthReport.Level.Stable, watch(1.0, shown = 0).level)
        val frozen = watch(1.0, shown = 0)
        assertEquals(HealthReport.Level.Stopped to 2_000L, frozen.level to frozen.stoppedMs)
        assertTrue(watch(8.0, shown = 0).poor)
    }

    @Test fun `a crawling picture is a stop`() {
        watch(20.0)
        assertEquals(HealthReport.Level.Stopped, watch(4.0, shown = 1).level)
    }

    @Test fun `a still picture sent once a second isn't a stop`() {
        assertEquals(HealthReport.Level.Stable, watch(30.0, shown = 1).level)
    }

    @Test fun `players that don't count frames aren't taken for frozen`() {
        repeat(60) { now += 500; health.observe(now, true, null) }
        val r = health.observe(now + 500, true, null)
        assertEquals(HealthReport.Level.Stable, r.level)
        assertNull(r.lost)
    }

    @Test fun `losing many frames is poor once it lasts`() {
        assertFalse(watch(10.0, shown = 9, lost = 3).poor)
        val r = watch(10.0, shown = 9, lost = 3)
        assertTrue(r.poor)
        assertEquals(0.25f, r.lost)
    }

    @Test fun `a pause doesn't count`() {
        watch(10.0)
        health.pause()
        now += 60_000
        assertEquals(0, watch(5.0).stops)
    }

    @Test fun `counting can start again`() {
        watch(10.0)
        frames = Frames(0, 0)
        assertEquals(0f, watch(5.0).lost)
    }

    @Test fun `each version gets one go, then the least bad one stays`() {
        val hopper = VersionHopper(listOf("4K", "FHD", "HD"))
        assertEquals("FHD", hopper.leave("4K", 0.3f, 0))
        assertEquals("HD", hopper.leave("FHD", 0.1f, 1))
        assertFalse(hopper.resting(1))
        assertEquals("FHD", hopper.leave("HD", 0.5f, 2))
        assertTrue(hopper.resting(3))
        // Conditions may have changed later.
        assertFalse(hopper.resting(601_000))
        assertEquals("4K", hopper.leave("FHD", 0.4f, 601_000))
    }

    @Test fun `it stays where it is when the others were worse`() {
        val hopper = VersionHopper(listOf("4K", "HD"))
        assertEquals("HD", hopper.leave("4K", 0.5f, 0))
        assertNull(hopper.leave("HD", 0.2f, 1))
    }

    @Test fun `versions that failed aren't gone back to`() {
        val hopper = VersionHopper(listOf("4K", "FHD", "HD"))
        assertEquals("FHD", hopper.leave("4K", 0.2f, 0))
        assertEquals("HD", hopper.leave("FHD", VersionHopper.FAILED, 1))
        assertEquals("4K", hopper.leave("HD", VersionHopper.FAILED, 2))
        assertNull(hopper.leave("4K", VersionHopper.FAILED, 3))
        assertNull(VersionHopper(listOf("only")).leave("only", 0.5f, 0))
    }
}
