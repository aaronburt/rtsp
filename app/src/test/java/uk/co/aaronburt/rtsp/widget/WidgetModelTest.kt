package uk.co.aaronburt.rtsp.widget

import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraConnectionStatus
import uk.co.aaronburt.rtsp.snapshot.Snapshot

class WidgetModelTest {
    private fun camera(
        id: String,
        favourite: Boolean = false,
        online: Boolean = true,
        status: CameraConnectionStatus = CameraConnectionStatus.Online,
        name: String = id,
    ) = Camera(
        id = id, name = name, url = "rtsp://host/$id", favourite = favourite,
        online = online, connectionStatus = status,
    )

    @Test
    fun followsTheCameraListOrder() {
        val ordered = orderForWidget(
            listOf(camera("d"), camera("b", favourite = true), camera("a"), camera("c", favourite = true)),
        )
        assertEquals(listOf("d", "b", "a", "c"), ordered.map { it.id })
    }

    @Test
    fun aSmallWidgetShowsOneCameraWithoutATime() {
        val layout = layoutFor(widthDp = 110, heightDp = 110)
        assertEquals(1, layout.capacity)
        assertFalse(layout.showTime)
    }

    @Test
    fun aLargerWidgetShowsTwoByTwoWithTimes() {
        val layout = layoutFor(widthDp = 250, heightDp = 200)
        assertEquals(2, layout.columns)
        assertEquals(2, layout.rows)
        assertTrue(layout.showTime)
    }

    @Test
    fun aWideShortWidgetIsOneRow() {
        val layout = layoutFor(widthDp = 360, heightDp = 100)
        assertEquals(3, layout.columns)
        assertEquals(1, layout.rows)
    }

    @Test
    fun layoutNeverExceedsThreeByThreeOrDropsBelowOne() {
        assertEquals(9, layoutFor(2000, 2000).capacity)
        assertEquals(1, layoutFor(0, 0).capacity)
    }

    @Test
    fun rowsHoldAtMostTheColumnCountAndTheCapacity() {
        val cameras = (1..9).map { camera("c$it") }
        val rows = tileRows(cameras, WidgetLayout(columns = 2, rows = 2, showTime = true))
        assertEquals(listOf(listOf("c1", "c2"), listOf("c3", "c4")), rows.map { row -> row.map { it.id } })
        assertEquals(listOf(listOf("c1")), tileRows(cameras.take(1), layoutFor(250, 200)).map { r -> r.map { it.id } })
    }

    @Test
    fun onlyCamerasShownOnSomeWidgetAreRefreshed() {
        val ordered = orderForWidget(
            listOf(camera("a"), camera("b", favourite = true), camera("c"), camera("d"), camera("e")),
        )
        val small = WidgetLayout(1, 1, showTime = false)
        val medium = WidgetLayout(2, 1, showTime = true)
        assertEquals(listOf("a", "b"), camerasToRefresh(ordered, listOf(small, medium)).map { it.id })
        assertEquals(listOf("a"), camerasToRefresh(ordered, listOf(small)).map { it.id })
    }

    @Test
    fun nothingIsRefreshedWithoutWidgets() {
        assertTrue(camerasToRefresh(listOf(camera("a")), emptyList()).isEmpty())
    }

    @Test
    fun statusFollowsTheConnectionState() {
        assertEquals(WidgetStatus.Online, statusOf(camera("a")))
        assertEquals(WidgetStatus.Offline, statusOf(camera("a", online = false, status = CameraConnectionStatus.Offline)))
        assertEquals(WidgetStatus.Unknown, statusOf(camera("a", status = CameraConnectionStatus.Unknown)))
        assertEquals(WidgetStatus.Unknown, statusOf(camera("a", status = CameraConnectionStatus.Checking)))
    }

    private val utc = ZoneId.of("UTC")
    private val noon = ZonedDateTime.of(2026, 12, 2, 12, 0, 0, 0, utc).toInstant().toEpochMilli()

    private fun timeOf(capturedAt: Long?) = formatSnapshotTime(noon, capturedAt, utc, Locale.UK)

    @Test
    fun aSnapshotFromTodayShowsItsClockTime() {
        assertEquals("12:00", timeOf(noon))
        assertEquals("08:05", timeOf(noon - (3 * 60 + 55) * 60_000L))
        assertEquals("00:00", timeOf(noon - 12 * 60 * 60_000L))
    }

    @Test
    fun anOlderSnapshotShowsItsDate() {
        assertEquals("1 Dec", timeOf(noon - 12 * 60 * 60_000L - 1))
        assertEquals("28 Nov", timeOf(noon - 4 * 24 * 60 * 60_000L))
    }

    @Test
    fun theDayBoundaryFollowsTheTimeZone() {
        val london = ZoneId.of("Europe/London")
        val tokyo = ZoneId.of("Asia/Tokyo")
        val lateEvening = ZonedDateTime.of(2026, 12, 2, 22, 0, 0, 0, utc).toInstant().toEpochMilli()
        val now = lateEvening + 30 * 60_000L
        assertEquals("22:00", formatSnapshotTime(now, lateEvening, london, Locale.UK))
        assertEquals("07:00", formatSnapshotTime(now, lateEvening, tokyo, Locale.UK))
    }

    @Test
    fun thereIsNoTimeWithoutASnapshot() {
        assertNull(timeOf(null))
    }

    @Test
    fun bitmapsAreSampledDownToTheWidgetLimit() {
        assertEquals(1, sampleSizeFor(320, 180, 320))
        assertEquals(1, sampleSizeFor(500, 300, 320))
        assertEquals(2, sampleSizeFor(640, 360, 320))
        assertEquals(4, sampleSizeFor(1920, 1080, 320))
    }

    @Test
    fun signatureChangesForANewSnapshotOrStatusButNotForUnrelatedCameraFields() {
        val cameras = listOf(camera("a"))
        val snapshot = { at: Long -> mapOf("a" to Snapshot("a", File("a.jpg"), at)) }
        val base = signatureOf(cameras, snapshot(1))

        assertEquals(base, signatureOf(cameras.map { it.copy(url = "rtsp://other") }, snapshot(1)))
        assertNotEquals(base, signatureOf(cameras, snapshot(2)))
        assertNotEquals(base, signatureOf(cameras, emptyMap()))
        assertNotEquals(base, signatureOf(cameras.map { it.copy(online = false, connectionStatus = CameraConnectionStatus.Offline) }, snapshot(1)))
        assertNotEquals(base, signatureOf(cameras.map { it.copy(favourite = true) }, snapshot(1)))
    }

    @Test
    fun hidingImagesRedrawsButNewSnapshotsThenChangeNothing() {
        val cameras = listOf(camera("a"))
        val snapshot = { at: Long -> mapOf("a" to Snapshot("a", File("a.jpg"), at)) }

        assertNotEquals(signatureOf(cameras, snapshot(1)), signatureOf(cameras, snapshot(1), hideImages = true))
        assertEquals(signatureOf(cameras, snapshot(1), hideImages = true), signatureOf(cameras, snapshot(2), hideImages = true))
        assertNotEquals(
            signatureOf(cameras, snapshot(1), hideImages = true),
            signatureOf(cameras.map { it.copy(online = false, connectionStatus = CameraConnectionStatus.Offline) }, snapshot(1), hideImages = true),
        )
    }

    @Test
    fun signatureIgnoresCamerasBeyondWhatAnyWidgetCanShow() {
        val many = (1..12).map { camera("c$it") }
        val withChangedLast = many.dropLast(1) + many.last().copy(online = false, connectionStatus = CameraConnectionStatus.Offline)
        assertEquals(signatureOf(many, emptyMap()), signatureOf(withChangedLast, emptyMap()))
    }

    @Test
    fun throttleWaitsOutTheRestOfTheInterval() {
        val throttle = UpdateThrottle(60_000)
        assertEquals(0, throttle.waitMs(now = 5))
        throttle.markPushed(now = 1_000)
        assertEquals(60_000, throttle.waitMs(now = 1_000))
        assertEquals(30_000, throttle.waitMs(now = 31_000))
        assertEquals(0, throttle.waitMs(now = 61_000))
        assertEquals(0, throttle.waitMs(now = 500_000))
    }

    @Test
    fun throttleToleratesTheClockMovingBackwards() {
        val throttle = UpdateThrottle(60_000)
        throttle.markPushed(now = 100_000)
        assertEquals(60_000, throttle.waitMs(now = 0))
    }
}
