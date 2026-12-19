package app.stillwater.ai.harness.remote

import java.io.IOException
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** #78: a paired host's certificate is pinned; a different certificate fails before anything is sent. */
class PinnedTlsTest {
    private val hostCert = HeldCertificate.Builder().commonName("homelab").addSubjectAlternativeName("localhost").build()
    private val otherCert = HeldCertificate.Builder().commonName("impostor").addSubjectAlternativeName("localhost").build()
    private val server = MockWebServer()

    @Before fun start() {
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(hostCert).build().sslSocketFactory())
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        server.start()
    }

    @After fun stop() = server.close()

    private fun get(client: OkHttpClient) = client.newCall(Request.Builder().url(server.url("/global/health")).build()).execute()

    @Test fun `fingerprints are normalised from what the owner pastes`() {
        val hex = "ab".repeat(32)
        val expected = List(32) { "AB" }.joinToString(":")
        assertEquals(expected, PinnedTls.normalize(hex))
        assertEquals(expected, PinnedTls.normalize(" " + hex.chunked(2).joinToString(":") + "\n"))
        assertEquals(expected, PinnedTls.normalize("sha256 Fingerprint=" + hex.uppercase().chunked(2).joinToString(":")))
        assertNull(PinnedTls.normalize("ab".repeat(20)))
        assertNull(PinnedTls.normalize("zz".repeat(32)))
    }

    @Test fun `the presented certificate is read for the owner to compare`() = runBlocking {
        assertEquals(PinnedTls.fingerprint(hostCert.certificate), PinnedTls.presentedFingerprint(OkHttpClient(), server.url("/").toString()))
    }

    @Test fun `the pinned certificate is accepted`() {
        get(PinnedTls.client(OkHttpClient(), PinnedTls.fingerprint(hostCert.certificate))).use { assertEquals("ok", it.body.string()) }
    }

    @Test fun `any other certificate fails the handshake and sends no request`() {
        try {
            get(PinnedTls.client(OkHttpClient(), PinnedTls.fingerprint(otherCert.certificate))).close()
            fail("A different certificate was accepted")
        } catch (e: IOException) {
            // OkHttp tries every address of localhost (IPv4 and IPv6) and reports the last failure; the handshake
            // refusal is then among the suppressed exceptions.
            assertTrue(e.stackTraceToString(), failures(e).any { it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException })
        }
        assertEquals(0, server.requestCount)
    }

    /** [e] with its causes and suppressed exceptions, recursively. */
    private fun failures(e: Throwable): List<Throwable> =
        listOf(e) + listOfNotNull(e.cause).flatMap(::failures) + e.suppressed.flatMap(::failures)

    @Test fun `a pin that isn't a fingerprint is refused`() {
        try {
            PinnedTls.client(OkHttpClient(), "not a fingerprint")
            fail("Accepted a bad pin")
        } catch (_: IllegalArgumentException) {
        }
    }
}
