package app.stillwater.ai.harness.remote

import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * TLS for a paired host (#78): the owner's desktop or homelab usually has a self-signed certificate, so instead of
 * trusting certificate authorities Wave Pool pins the exact certificate the owner confirmed at pairing (its SHA-256
 * fingerprint, compared with what the host shows). A connection presenting any other certificate fails during the
 * handshake, before a password or prompt is sent.
 */
object PinnedTls {
    /** `AB:CD:…`, the form `openssl x509 -noout -fingerprint -sha256` prints. */
    fun fingerprint(certificate: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString(":") { "%02X".format(it) }

    /**
     * Normalises a fingerprint typed or pasted by the owner (case, spaces, colons, or openssl's whole
     * `sha256 Fingerprint=…` line); null when it isn't SHA-256.
     */
    fun normalize(fingerprint: String): String? {
        val hex = fingerprint.substringAfter('=').filter { it.isLetterOrDigit() }.uppercase()
        if (hex.length != 64 || hex.any { it !in "0123456789ABCDEF" }) return null
        return hex.chunked(2).joinToString(":")
    }

    /** A client that accepts only the certificate with [pin] (and any host name, since the pin is the identity). */
    fun client(base: OkHttpClient, pin: String): OkHttpClient {
        val expected = requireNotNull(normalize(pin)) { "Not a SHA-256 fingerprint" }
        val trust = PinTrustManager { chain ->
            val actual = fingerprint(chain.first())
            if (actual != expected) throw CertificateException("The host's certificate changed ($actual). Pair it again if you replaced it.")
        }
        return base.newBuilder()
            .sslSocketFactory(context(trust).socketFactory, trust)
            .hostnameVerifier { _, session ->
                (session.peerCertificates.firstOrNull() as? X509Certificate)?.let(::fingerprint) == expected
            }
            .build()
    }

    /**
     * Connects to [url] once to read the certificate the host presents, for the owner to compare before pairing.
     * Nothing but the TLS handshake and an unauthenticated GET is sent.
     */
    suspend fun presentedFingerprint(base: OkHttpClient, url: String): String {
        var seen: String? = null
        val trust = PinTrustManager { chain -> seen = fingerprint(chain.first()) }
        val client = base.newBuilder()
            .sslSocketFactory(context(trust).socketFactory, trust)
            .hostnameVerifier { _, _ -> true }
            .followRedirects(false)
            .build()
        val request = Request.Builder().url(url).build()
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: java.io.IOException) = cont.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    response.close()
                    cont.resume(Unit)
                }
            })
        }
        return seen ?: throw SSLPeerUnverifiedException("The host didn't present a certificate")
    }

    private fun context(trust: X509TrustManager): SSLContext =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }

    private class PinTrustManager(private val check: (Array<X509Certificate>) -> Unit) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("Wave Pool doesn't accept client connections here")

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (chain.isEmpty()) throw CertificateException("No certificate")
            check(chain)
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
