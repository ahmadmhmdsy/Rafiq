package app.rafiq

import app.rafiq.core.contracts.PairingLink
import app.rafiq.domain.PairingLinkParser
import app.rafiq.domain.PairingParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class PairingLinkParserTest {

    private fun buildLink(
        scheme: String = "rafiq",
        host: String = "pair",
        version: String? = "1",
        baseUrl: String? = "https://rafiq.example.com",
        code: String? = "TESTCODE",
        serverId: String? = "srv_fake",
    ): String {
        val params = buildList {
            version?.let { add("v=${enc(it)}") }
            baseUrl?.let { add("u=${enc(it)}") }
            code?.let { add("c=${enc(it)}") }
            serverId?.let { add("s=${enc(it)}") }
        }.joinToString("&")
        return if (params.isEmpty()) "$scheme://$host" else "$scheme://$host?$params"
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    @Test
    fun `parses valid https pairing link in release and debug`() {
        val raw = "  " + buildLink(baseUrl = "https://rafiq.example.com:8443/") + "  "
        val expected = PairingLink(
            baseUrl = "https://rafiq.example.com:8443",
            code = "TESTCODE",
            serverId = "srv_fake",
        )

        assertEquals(expected, PairingLinkParser(isDebug = false).parseOrNull(raw))
        assertEquals(expected, PairingLinkParser(isDebug = true).parseOrNull(raw))
    }

    @Test
    fun `rejects non-rafiq schemes and non-pair hosts`() {
        val debugParser = PairingLinkParser(isDebug = true)

        val httpScheme = debugParser.parseResult(buildLink(scheme = "http"))
        assertTrue(httpScheme is PairingParseResult.Invalid)
        assertEquals(
            PairingParseResult.Reason.INVALID_SCHEME,
            (httpScheme as PairingParseResult.Invalid).reason,
        )

        val httpsScheme = debugParser.parseResult(buildLink(scheme = "https"))
        assertTrue(httpsScheme is PairingParseResult.Invalid)

        val wrongHost = debugParser.parseResult(buildLink(host = "connect"))
        assertTrue(wrongHost is PairingParseResult.Invalid)
        assertEquals(
            PairingParseResult.Reason.INVALID_HOST,
            (wrongHost as PairingParseResult.Invalid).reason,
        )
    }

    @Test
    fun `rejects v other than 1`() {
        val parser = PairingLinkParser(isDebug = true)

        for (badVersion in listOf("0", "2", "1.0", "abc")) {
            val result = parser.parseResult(buildLink(version = badVersion))
            assertTrue("Expected failure for v=$badVersion", result is PairingParseResult.Invalid)
            assertEquals(
                PairingParseResult.Reason.UNSUPPORTED_VERSION,
                (result as PairingParseResult.Invalid).reason,
            )
        }
    }

    @Test
    fun `rejects missing or blank parameters`() {
        val parser = PairingLinkParser(isDebug = true)

        val cases = listOf(
            buildLink(version = null),
            buildLink(baseUrl = null),
            buildLink(code = null),
            buildLink(serverId = null),
            buildLink(version = ""),
            buildLink(baseUrl = "  "),
            buildLink(code = ""),
            buildLink(serverId = ""),
            "rafiq://pair",
            "",
        )
        for (raw in cases) {
            assertNull("Expected null for raw='$raw'", parser.parseOrNull(raw))
        }
    }

    @Test
    fun `allows http for 10_0_2_2 localhost and private ipv4 only in debug builds`() {
        val debugParser = PairingLinkParser(isDebug = true)
        val releaseParser = PairingLinkParser(isDebug = false)

        val allowedDebugUrls = listOf(
            "http://10.0.2.2:7432",
            "http://localhost:7432",
            "http://127.0.0.1:7432",
            "http://10.0.0.42:7432",
            "http://172.16.0.10:7432",
            "http://172.31.255.254:7432",
            "http://192.168.1.50:7432",
        )

        for (url in allowedDebugUrls) {
            val raw = buildLink(baseUrl = url)
            val parsedDebug = debugParser.parseOrNull(raw)
            assertEquals("Expected debug accept for $url", url, parsedDebug?.baseUrl)

            val parsedRelease = releaseParser.parseResult(raw)
            assertTrue("Expected release reject for $url", parsedRelease is PairingParseResult.Invalid)
            assertEquals(
                PairingParseResult.Reason.INSECURE_BASE_URL,
                (parsedRelease as PairingParseResult.Invalid).reason,
            )
        }
    }

    @Test
    fun `rejects http for public hosts and out-of-range ipv4 even in debug`() {
        val debugParser = PairingLinkParser(isDebug = true)

        val rejectedDebugUrls = listOf(
            "http://example.com:7432",
            "http://8.8.8.8:7432",
            "http://11.0.0.1:7432",
            "http://172.15.255.255:7432",
            "http://172.32.0.1:7432",
            "http://192.169.1.1:7432",
            "http://192.168.1.999:7432",
            "ftp://192.168.1.10:21",
            "ws://localhost:7432",
            "https:///missing-host",
        )

        for (url in rejectedDebugUrls) {
            val raw = buildLink(baseUrl = url)
            assertNull("Expected reject in debug for $url", debugParser.parseOrNull(raw))
        }
    }
}
