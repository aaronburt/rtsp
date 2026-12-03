package uk.co.aaronburt.rtsp.discovery.onvif

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnvifAuthTest {
    @Test
    fun passwordDigestFollowsTheUsernameTokenProfile() {
        val nonce = ByteArray(16) { it.toByte() }
        assertEquals("PyTqsmcF+jiuvN/2mqOjIwm6pac=", WsSecurity.passwordDigest(nonce, "2026-12-03T00:00:00Z", "secret"))
    }

    @Test
    fun headerCarriesTheUsernameDigestAndSecondPrecisionCreatedTime() {
        val header = WsSecurity.header(
            OnvifCredentials("ad<min", "secret"),
            Instant.parse("2026-12-03T00:00:00.789Z"),
            ByteArray(16) { it.toByte() },
        )
        assertTrue(header.contains("<wsse:Username>ad&lt;min</wsse:Username>"))
        assertTrue(header.contains(">PyTqsmcF+jiuvN/2mqOjIwm6pac=</wsse:Password>"))
        assertTrue(header.contains("<wsu:Created>2026-12-03T00:00:00Z</wsu:Created>"))
        // The header must be well-formed inside an envelope.
        OnvifXml.parse(OnvifSoapClient.envelope(header, "<tds:GetDeviceInformation/>"))
    }

    @Test
    fun digestMatchesTheRfc2617Example() {
        val challenge = HttpDigest.parseChallenge(
            "Digest realm=\"testrealm@host.com\", qop=\"auth,auth-int\", " +
                "nonce=\"dcd98b7102dd2f0e8b11d0f600bfb0c093\", opaque=\"5ccc069c403ebaf9f0171e9517f40e41\"",
        )!!
        val header = HttpDigest.authorization(
            "GET", "/dir/index.html", "Mufasa", "Circle Of Life", challenge, cnonce = "0a4f113b",
        )
        assertTrue(header, header.contains("response=\"6629fae49393a05397450978507c4ef1\""))
        assertTrue(header.contains("qop=auth, nc=00000001, cnonce=\"0a4f113b\""))
        assertTrue(header.contains("opaque=\"5ccc069c403ebaf9f0171e9517f40e41\""))
    }

    @Test
    fun basicChallengesAreNotDigest() {
        assertNull(HttpDigest.parseChallenge("Basic realm=\"camera\""))
    }
}
