package uk.co.aaronburt.rtsp.ui.recordings

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.rtsp.recording.Recording

class RecordingFilterTest {
    private val zone = ZoneId.of("Europe/London")
    private val now = LocalDateTime.of(2026, 12, 8, 19, 0).atZone(zone).toInstant()

    private fun recording(title: String, at: LocalDateTime) =
        Recording(id = title, title = title, modifiedMs = at.atZone(zone).toInstant().toEpochMilli(), sizeBytes = 1)

    private val frontToday = recording("Front door", LocalDateTime.of(2026, 12, 8, 0, 5))
    private val gardenYesterday = recording("Back garden", LocalDateTime.of(2026, 12, 7, 23, 59))
    private val frontLastWeek = recording("Front door", LocalDateTime.of(2026, 12, 2, 10, 0))
    private val drivewayOld = recording("Driveway", LocalDateTime.of(2026, 11, 1, 10, 0))
    private val all = listOf(frontToday, gardenYesterday, frontLastWeek, drivewayOld)

    private fun ids(filter: RecordingFilter) = filter.apply(all, now, zone)

    @Test
    fun noFilterKeepsEverything() {
        assertFalse(RecordingFilter().active)
        assertEquals(all, ids(RecordingFilter()))
    }

    @Test
    fun searchMatchesEveryWordIgnoringCase() {
        assertEquals(listOf(frontToday, frontLastWeek), ids(RecordingFilter(query = "FRONT")))
        assertEquals(listOf(gardenYesterday), ids(RecordingFilter(query = " garden  back ")))
        assertEquals(emptyList<Recording>(), ids(RecordingFilter(query = "front garden")))
        assertTrue(RecordingFilter(query = "x").active)
    }

    @Test
    fun dateRangesCountWholeDaysInTheLocalZone() {
        assertEquals(listOf(frontToday), ids(RecordingFilter(date = RecordingDateFilter.Today)))
        assertEquals(listOf(frontToday, gardenYesterday, frontLastWeek), ids(RecordingFilter(date = RecordingDateFilter.Last7Days)))
        assertEquals(listOf(frontToday, gardenYesterday, frontLastWeek), ids(RecordingFilter(date = RecordingDateFilter.Last30Days)))
        assertEquals(listOf(gardenYesterday), ids(RecordingFilter(date = RecordingDateFilter.Day(LocalDate.of(2026, 12, 7)))))
    }

    @Test
    fun searchAndDateCombine() {
        assertEquals(
            listOf(frontLastWeek),
            ids(RecordingFilter(query = "front", date = RecordingDateFilter.Day(LocalDate.of(2026, 12, 2)))),
        )
    }
}
