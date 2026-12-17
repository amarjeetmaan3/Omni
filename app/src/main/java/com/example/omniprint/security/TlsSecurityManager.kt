package com.example.omniprint.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

data class CertificateInspection(
    val host: String,
    val port: Int,
    val sha256Fingerprint: String,
    val subjectDn: String,
    val issuerDn: String,
    val validFromMs: Long,
    val validUntilMs: Long,
    val trustedBySystemCa: Boolean,
    val hostnameMatches: Boolean
)

/**
 * Provides strict TLS certificate & hostname verification for IPPS, eSCL HTTPS, and Cloud Relay,
 * plus optional explicit SHA-256 certificate pinning for self-signed LAN printers.
 */
object TlsSecurityManager {

    private val systemTrustManager: X509TrustManager by lazy {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    /**
     * Builds an OkHttpClient enforcing system CA verification + default hostname verification.
     * If [pinnedSha256] is supplied (explicitly trusted by user for a self-signed LAN printer),
     * verifies either system CA trust OR an exact SHA-256 leaf certificate fingerprint match
     * for [expectedHost] only — never blindly trusting arbitrary certificates.
     */
    fun buildClient(
        pinnedSha256: String? = null,
        expectedHost: String? = null
    ): OkHttpClient {
        val normalizedPin = pinnedSha256?.let(::normalizeFingerprint)
        if (normalizedPin.isNullOrBlank()) {
            return OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build()
        }

        val pinningTrustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                systemTrustManager.checkClientTrusted(chain, authType)
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) {
                    throw CertificateException("Empty server certificate chain.")
                }
                val systemMatched = try {
                    systemTrustManager.checkServerTrusted(chain, authType)
                    true
                } catch (_: CertificateException) {
                    false
                }
                if (systemMatched) return

                val leafFp = normalizeFingerprint(sha256Fingerprint(chain[0]))
                val expectedBytes = normalizedPin.toByteArray(StandardCharsets.US_ASCII)
                val actualBytes = leafFp.toByteArray(StandardCharsets.US_ASCII)
                if (!MessageDigest.isEqual(expectedBytes, actualBytes)) {
                    throw CertificateException("Server certificate SHA-256 ($leafFp) does not match pinned fingerprint.")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = systemTrustManager.acceptedIssuers
        }

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(pinningTrustManager), SecureRandom())
        }

        val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        val hostVerifier = HostnameVerifier { hostname, session ->
            if (defaultVerifier.verify(hostname, session)) return@HostnameVerifier true
            // When user explicitly pinned the exact cert for this specific printer host,
            // verify the peer cert presented in this TLS session also matches the pinned SHA-256.
            val hostMatch = expectedHost.isNullOrBlank() || hostname.equals(expectedHost, ignoreCase = true)
            if (!hostMatch) return@HostnameVerifier false
            val peerLeaf = session.peerCertificates.firstOrNull() as? X509Certificate ?: return@HostnameVerifier false
            val actualFp = normalizeFingerprint(sha256Fingerprint(peerLeaf))
            MessageDigest.isEqual(
                normalizedPin.toByteArray(StandardCharsets.US_ASCII),
                actualFp.toByteArray(StandardCharsets.US_ASCII)
            )
        }

        return OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .sslSocketFactory(sslContext.socketFactory, pinningTrustManager)
            .hostnameVerifier(hostVerifier)
            .build()
    }

    /**
     * Connects to a TLS endpoint solely to inspect its X.509 certificate metadata and trust status
     * without exchanging application data.
     */
    fun inspectServerCertificate(host: String, port: Int): CertificateInspection? {
        var capturedChain: Array<out X509Certificate>? = null
        val inspectorTm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                capturedChain = chain
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return try {
            val ctx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(inspectorTm), SecureRandom())
            }
            val factory: SSLSocketFactory = ctx.socketFactory
            (factory.createSocket() as SSLSocket).use { socket ->
                socket.connect(InetSocketAddress(host, port), 3500)
                socket.soTimeout = 3500
                socket.startHandshake()
                val session = socket.session
                val chain = capturedChain ?: session.peerCertificates.filterIsInstance<X509Certificate>().toTypedArray()
                val leaf = chain.firstOrNull() ?: return null
                val systemOk = try {
                    systemTrustManager.checkServerTrusted(chain, "RSA")
                    true
                } catch (_: Exception) {
                    false
                }
                val hostOk = HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)
                CertificateInspection(
                    host = host,
                    port = port,
                    sha256Fingerprint = sha256Fingerprint(leaf),
                    subjectDn = leaf.subjectX500Principal.name,
                    issuerDn = leaf.issuerX500Principal.name,
                    validFromMs = leaf.notBefore.time,
                    validUntilMs = leaf.notAfter.time,
                    trustedBySystemCa = systemOk,
                    hostnameMatches = hostOk
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    fun sha256Fingerprint(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString(":") { "%02X".format(it) }
    }

    fun normalizeFingerprint(fp: String): String =
        fp.trim().uppercase().replace(":", "").replace(" ", "")
}

/**
 * Android KeyStore AES-256-GCM encryption for local credential storage +
 * portable AES-256-GCM envelope encryption for Cloud Print payloads.
 */
object CryptoHelper {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "omniprint_cloud_cred_key_v1"
    private const val PREFS_NAME = "omniprint_secure_tokens"

    private fun getOrCreateKeyStoreKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun saveSecretToken(context: Context, keyId: String, plainSecret: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (plainSecret.isBlank()) {
            prefs.edit().remove(keyId).apply()
            return
        }
        val secretKey = getOrCreateKeyStoreKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plainSecret.toByteArray(StandardCharsets.UTF_8))
        val combined = Base64.encodeToString(iv + ciphertext, Base64.NO_WRAP)
        prefs.edit().putString(keyId, combined).apply()
    }

    fun loadSecretToken(context: Context, keyId: String): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encoded = prefs.getString(keyId, null) ?: return null
        return try {
            val raw = Base64.decode(encoded, Base64.NO_WRAP)
            if (raw.size <= 12) return null
            val iv = raw.copyOfRange(0, 12)
            val ct = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKeyStoreKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun deleteSecretToken(context: Context, keyId: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(keyId).apply()
    }

    /**
     * Encrypts a Cloud Print payload using AES-256-GCM derived via PBKDF2-HMAC-SHA256
     * from the endpoint secret token + random 16-byte salt + 12-byte IV.
     * Output format: [16-byte salt][12-byte iv][ciphertext + 16-byte GCM tag].
     */
    fun encryptPayloadAesGcm(plainBytes: ByteArray, passphrase: String): ByteArray {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, 65536, 256)
        val keyBytes = factory.generateSecret(spec).encoded
        val key = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plainBytes)
        return salt + iv + encrypted
    }

    fun decryptPayloadAesGcm(envelope: ByteArray, passphrase: String): ByteArray {
        require(envelope.size > 28) { "Invalid encrypted payload envelope." }
        val salt = envelope.copyOfRange(0, 16)
        val iv = envelope.copyOfRange(16, 28)
        val cipherBytes = envelope.copyOfRange(28, envelope.size)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, 65536, 256)
        val keyBytes = factory.generateSecret(spec).encoded
        val key = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(cipherBytes)
    }
}
