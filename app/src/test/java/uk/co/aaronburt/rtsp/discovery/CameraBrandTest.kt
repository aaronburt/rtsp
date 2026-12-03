package uk.co.aaronburt.rtsp.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraBrandTest {
    @Test
    fun detectsBrandsFromScopesAndHeaders() {
        assertEquals(CameraBrand.Hikvision, CameraBrand.detect("onvif://www.onvif.org/name/HIKVISION"))
        assertEquals(CameraBrand.Dahua, CameraBrand.detect(null, "Amcrest IP2M-841"))
        assertEquals(CameraBrand.Tapo, CameraBrand.detect("TP-Link Tapo C200"))
        assertEquals(CameraBrand.Reolink, CameraBrand.detect("RLC-810A Reolink"))
        assertEquals(CameraBrand.Uniview, CameraBrand.detect("UNV IPC2122"))
    }

    @Test
    fun shortKeywordsNeedAWholeWord() {
        assertNull(CameraBrand.detect("Universal Media Server"))
        assertNull(CameraBrand.detect("Rtsp Server/3.0"))
        assertNull(CameraBrand.detect(null, ""))
    }
}
