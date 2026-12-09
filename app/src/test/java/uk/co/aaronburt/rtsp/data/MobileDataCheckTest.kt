package uk.co.aaronburt.rtsp.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileDataCheckTest {
    @Test
    fun cellularAloneIsMobileData() {
        assertTrue(isMobileData(cellular = true, wifi = false, ethernet = false))
    }

    @Test
    fun wifiOrEthernetIsNot() {
        assertFalse(isMobileData(cellular = false, wifi = true, ethernet = false))
        assertFalse(isMobileData(cellular = true, wifi = true, ethernet = false))
        assertFalse(isMobileData(cellular = false, wifi = false, ethernet = true))
    }
}
