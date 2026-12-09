package uk.co.aaronburt.rtsp.snapshot

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class SnapshotStampTest {
    private val zone = ZoneId.of("Europe/London")
    private val taken = ZonedDateTime.of(2026, 12, 9, 21, 5, 7, 0, zone).toInstant().toEpochMilli()

    @Test
    fun stampHasTheNameAndLocalTime() {
        assertEquals("Front door  2026-12-09 21:05:07", snapshotStampText("Front door", taken, zone))
    }

    @Test
    fun blankNameLeavesJustTheTime() {
        assertEquals("2026-12-09 21:05:07", snapshotStampText("  ", taken, zone))
    }
}
