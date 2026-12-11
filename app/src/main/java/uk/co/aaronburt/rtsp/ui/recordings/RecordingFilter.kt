package uk.co.aaronburt.rtsp.ui.recordings

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import uk.co.aaronburt.rtsp.recording.Recording

/** Which days of recordings to show. Days are counted in the phone's time zone. */
sealed interface RecordingDateFilter {
    data object Any : RecordingDateFilter
    data object Today : RecordingDateFilter
    data object Last7Days : RecordingDateFilter
    data object Last30Days : RecordingDateFilter

    /** One calendar day the person picked. */
    data class Day(val date: LocalDate) : RecordingDateFilter
}

data class RecordingFilter(val query: String = "", val date: RecordingDateFilter = RecordingDateFilter.Any) {
    val active: Boolean get() = query.isNotBlank() || date != RecordingDateFilter.Any

    /**
     * Keeps the recordings whose name contains every word of [query], ignoring case, and that were saved within
     * [date]. A recording's date is when it finished saving.
     */
    fun apply(recordings: List<Recording>, now: Instant, zone: ZoneId): List<Recording> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val today = now.atZone(zone).toLocalDate()
        val days: ClosedRange<LocalDate>? = when (date) {
            RecordingDateFilter.Any -> null
            RecordingDateFilter.Today -> today..today
            RecordingDateFilter.Last7Days -> today.minusDays(6)..today
            RecordingDateFilter.Last30Days -> today.minusDays(29)..today
            is RecordingDateFilter.Day -> date.date..date.date
        }
        return recordings.filter { recording ->
            val title = recording.title.lowercase()
            words.all { it in title } &&
                (days == null || Instant.ofEpochMilli(recording.modifiedMs).atZone(zone).toLocalDate() in days)
        }
    }
}
