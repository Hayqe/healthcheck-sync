package com.mikweb.healthchecksync

import com.mikweb.healthchecksync.core.*
import org.junit.Assert.*
import org.junit.Test

class PairingTest {
    private val tok = "hc_" + "A1b2C3d4E5".repeat(4) + "xyz12"

    @Test fun parsesValidLink() {
        val r = PairingParser.parseLink("healthcheck://pair?server=https%3A%2F%2Fcloud.example.org%2Fnextcloud&token=$tok&v=1")
        assertTrue(r is PairingResult.Ok)
        val p = (r as PairingResult.Ok).pairing
        assertEquals("https://cloud.example.org/nextcloud", p.server)
        assertEquals(tok, p.token)
    }

    @Test fun trimsTrailingSlashAndWhitespace() {
        val r = PairingParser.parseLink("  healthcheck://pair?server=https%3A%2F%2Fcloud.example.org%2F&token=$tok&v=1\n")
        assertEquals("https://cloud.example.org", ((r as PairingResult.Ok).pairing).server)
    }

    @Test fun rejectsForeignScheme() {
        val r = PairingParser.parseLink("https://evil.example/pair?server=x&token=$tok")
        assertEquals(PairingResult.Invalid(PairingResult.Reason.NOT_A_LINK), r)
    }

    @Test fun rejectsMissingParts() {
        assertEquals(PairingResult.Invalid(PairingResult.Reason.MISSING_SERVER), PairingParser.parseLink("healthcheck://pair?token=$tok"))
        assertEquals(PairingResult.Invalid(PairingResult.Reason.MISSING_TOKEN), PairingParser.parseLink("healthcheck://pair?server=https%3A%2F%2Fa.example"))
        assertEquals(PairingResult.Invalid(PairingResult.Reason.BAD_TOKEN), PairingParser.parseLink("healthcheck://pair?server=https%3A%2F%2Fa.example&token=nope"))
    }

    @Test fun httpsOnlyByDefault() {
        val r = PairingParser.parseLink("healthcheck://pair?server=http%3A%2F%2Fcloud.example.org&token=$tok")
        assertEquals(PairingResult.Invalid(PairingResult.Reason.INSECURE), r)
    }

    @Test fun httpAllowedOnlyForPrivateHostsWithUnsafeLan() {
        val lan = PairingParser.parseLink("healthcheck://pair?server=http%3A%2F%2F192.168.1.88%3A8080&token=$tok", unsafeLan = true)
        assertTrue(lan is PairingResult.Ok)
        val pub = PairingParser.parseLink("healthcheck://pair?server=http%3A%2F%2Fcloud.example.org&token=$tok", unsafeLan = true)
        assertEquals(PairingResult.Invalid(PairingResult.Reason.INSECURE), pub)
        val noSwitch = PairingParser.parseLink("healthcheck://pair?server=http%3A%2F%2F192.168.1.88&token=$tok", unsafeLan = false)
        assertEquals(PairingResult.Invalid(PairingResult.Reason.INSECURE), noSwitch)
    }

    @Test fun debugBuildAllowsEmulatorHost() {
        assertTrue(PairingParser.build("http://10.0.2.2:8099", tok, false, debugBuild = true) is PairingResult.Ok)
        assertTrue(PairingParser.build("http://10.0.2.2:8099", tok, false, debugBuild = false) is PairingResult.Invalid)
    }

    @Test fun manualEntryAddsHttps() {
        val r = PairingParser.build("cloud.example.org/", tok, false, false) as PairingResult.Ok
        assertEquals("https://cloud.example.org", r.pairing.server)
    }

    @Test fun rejectsQueryOrCredentialsInServer() {
        assertTrue(PairingParser.build("https://user:pw@cloud.example.org", tok, false, false) is PairingResult.Invalid)
        assertTrue(PairingParser.build("https://cloud.example.org?x=1", tok, false, false) is PairingResult.Invalid)
    }

    @Test fun privateHostDetection() {
        listOf("localhost", "127.0.0.1", "10.1.2.3", "192.168.0.5", "172.16.0.1", "172.31.255.1", "nas.local").forEach { assertTrue(it, UrlPolicy.isPrivateHost(it)) }
        listOf("8.8.8.8", "172.32.0.1", "example.org", "11.0.0.1").forEach { assertFalse(it, UrlPolicy.isPrivateHost(it)) }
    }

    @Test fun parseAnyPicksLinkOrManual() {
        assertTrue(PairingParser.parseAny("healthcheck://pair?server=https%3A%2F%2Fa.example&token=$tok", "", false, false) is PairingResult.Ok)
        assertTrue(PairingParser.parseAny("https://a.example", tok, false, false) is PairingResult.Ok)
    }

    @Test fun withIndexPhpInsertsBeforeAppPath() {
        assertEquals("https://cloud.example.org/index.php/apps/healthcheck/api/ingest",
            UrlPolicy.withIndexPhp("https://cloud.example.org/apps/healthcheck/api/ingest"))
        assertEquals("https://cloud.example.org/index.php/apps/healthcheck/api/ingest/ping",
            UrlPolicy.withIndexPhp("https://cloud.example.org/apps/healthcheck/api/ingest/ping"))
        assertEquals("https://cloud.example.org/nextcloud/index.php/apps/healthcheck/api/ingest",
            UrlPolicy.withIndexPhp("https://cloud.example.org/nextcloud/apps/healthcheck/api/ingest"))
    }

    @Test fun withIndexPhpLeavesOthersAlone() {
        val already = "https://cloud.example.org/index.php/apps/healthcheck/api/ingest"
        assertEquals(already, UrlPolicy.withIndexPhp(already))
        assertEquals("https://cloud.example.org", UrlPolicy.withIndexPhp("https://cloud.example.org"))
    }
}
