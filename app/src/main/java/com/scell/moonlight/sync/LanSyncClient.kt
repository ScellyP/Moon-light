package com.scell.moonlight.sync

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URL
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * TLS-pinned HTTPS client talking to Moonlight Desktop's LanSyncServer (/api/v1 endpoints).
 * Enforces certificate SHA-256 pinning and satisfies android:usesCleartextTraffic="false".
 */
class LanSyncClient {

    data class PublicInfo(
        val deviceId: String,
        val deviceName: String,
        val pairingActive: Boolean,
        val certSha256: String,
        val syncStamp: String = "",
    )

    fun fetchPublicInfo(
        host: String,
        port: Int,
        expectedCertSha256: String? = null,
        expectedCertPrefix: String? = null,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 30_000,
    ): PublicInfo {
        val observed = arrayOfNulls<String>(1)
        val conn = openPinned(
            url = "https://$host:$port/api/v1/info",
            method = "GET",
            expectedSha256 = expectedCertSha256,
            expectedPrefix = expectedCertPrefix,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            observedShaOut = observed,
        )
        return try {
            val code = conn.responseCode
            val body = readBody(conn, code)
            if (code !in 200..299) throw IllegalStateException("Server returned HTTP $code: $body")
            val root = JSONObject(body)
            val dev = root.getJSONObject("device")
            PublicInfo(
                deviceId = dev.getString("deviceId"),
                deviceName = dev.getString("deviceName"),
                pairingActive = root.optBoolean("pairingActive", false),
                certSha256 = observed[0] ?: root.optString("certSha256"),
                syncStamp = root.optString("syncStamp", ""),
            )
        } finally {
            conn.disconnect()
        }
    }

    fun pair(
        host: String,
        port: Int,
        androidDeviceId: String,
        androidDeviceName: String,
        pin: String,
        expectedCertSha256: String? = null,
        expectedCertPrefix: String? = null,
    ): PairedPcPeer {
        val observed = arrayOfNulls<String>(1)
        val conn = openPinned(
            url = "https://$host:$port/api/v1/pair",
            method = "POST",
            expectedSha256 = expectedCertSha256,
            expectedPrefix = expectedCertPrefix,
            observedShaOut = observed,
        ).apply {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        return try {
            val payload = JSONObject()
                .put("deviceId", androidDeviceId)
                .put("deviceName", androidDeviceName)
                .put("platform", "android")
                .put("pin", pin.trim())
                .toString()
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = readBody(conn, code)
            if (code !in 200..299) {
                val msg = try { JSONObject(body).optString("error") } catch (_: Exception) { body }
                throw IllegalStateException(msg.ifBlank { "Pairing failed (HTTP $code)" })
            }
            val resp = JSONObject(body)
            val pinnedSha = observed[0] ?: resp.getString("certSha256")
            if (!expectedCertSha256.isNullOrBlank() && !LanSyncRefs.constantTimeEqualsHex(pinnedSha, expectedCertSha256)) {
                throw SecurityException("Pinned TLS certificate mismatch")
            }
            PairedPcPeer(
                deviceId = resp.getString("deviceId"),
                deviceName = resp.getString("deviceName"),
                host = host,
                port = port,
                certSha256 = pinnedSha,
                token = resp.getString("token"),
                lastSyncAtMs = 0L,
            )
        } finally {
            conn.disconnect()
        }
    }

    fun fetchManifest(peer: PairedPcPeer): JSONObject {
        val conn = openPinned(
            url = "https://${peer.host}:${peer.port}/api/v1/manifest",
            method = "GET",
            expectedSha256 = peer.certSha256,
            token = peer.token,
        )
        return try {
            val code = conn.responseCode
            val body = readBody(conn, code)
            if (code == 401) throw SecurityException("This phone is no longer connected to the PC. Please connect again.")
            if (code !in 200..299) throw IllegalStateException("Could not check playlists on PC (error $code)")
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    fun headExists(peer: PairedPcPeer, urlPath: String): Boolean {
        val conn = openPinned(
            url = "https://${peer.host}:${peer.port}$urlPath",
            method = "HEAD",
            expectedSha256 = peer.certSha256,
            token = peer.token,
        )
        return try {
            val code = conn.responseCode
            if (code == 401) throw SecurityException("This phone is no longer connected to the PC. Please connect again.")
            code in 200..299
        } finally {
            conn.disconnect()
        }
    }

    fun downloadWithResume(
        peer: PairedPcPeer,
        urlPath: String,
        stagingDir: File,
        targetFile: File,
        expectedSha256: String,
        expectedSize: Long,
        onBytes: (Long) -> Unit = {},
    ) {
        stagingDir.mkdirs()
        val key = LanSyncRefs.sha256Hex(urlPath).take(16)
        val part = File(stagingDir, "$key.part")
        val existingBytes = if (part.isFile) part.length() else 0L
        val resumeOffset = if (expectedSize > 0L && existingBytes in 1 until expectedSize) existingBytes else 0L

        val conn = openPinned(
            url = "https://${peer.host}:${peer.port}$urlPath",
            method = "GET",
            expectedSha256 = peer.certSha256,
            token = peer.token,
            readTimeoutMs = 120_000,
        ).apply {
            if (resumeOffset > 0L) setRequestProperty("Range", "bytes=$resumeOffset-")
        }

        try {
            val code = conn.responseCode
            if (code == 401) throw SecurityException("Unauthorized: device was unpaired on PC.")
            if (code == 416) {
                part.delete()
                throw IllegalStateException("Range mismatch; retry file download.")
            }
            if (code !in 200..299) throw IllegalStateException("Download failed (HTTP $code)")

            val append = code == 206 && resumeOffset > 0L
            conn.inputStream.buffered().use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        onBytes(n.toLong())
                    }
                }
            }

            if (expectedSize > 0L && part.length() != expectedSize) {
                part.delete()
                throw IllegalStateException("Downloaded size mismatch (expected $expectedSize, got ${part.length()})")
            }
            val actualSha = LanSyncRefs.sha256File(part)
            if (expectedSha256.isNotBlank() && !LanSyncRefs.constantTimeEqualsHex(actualSha, expectedSha256)) {
                part.delete()
                throw IllegalStateException("SHA-256 verification failed for ${targetFile.name}")
            }

            targetFile.parentFile?.mkdirs()
            if (targetFile.exists()) targetFile.delete()
            if (!part.renameTo(targetFile)) {
                part.copyTo(targetFile, overwrite = true)
                part.delete()
            }
        } finally {
            conn.disconnect()
        }
    }

    fun uploadFile(
        peer: PairedPcPeer,
        urlPath: String,
        sourceFile: File,
        onBytes: (Long) -> Unit = {},
    ) {
        val conn = openPinned(
            url = "https://${peer.host}:${peer.port}$urlPath",
            method = "POST",
            expectedSha256 = peer.certSha256,
            token = peer.token,
            readTimeoutMs = 120_000,
        ).apply {
            doOutput = true
            setFixedLengthStreamingMode(sourceFile.length())
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        try {
            sourceFile.inputStream().buffered().use { input ->
                conn.outputStream.buffered().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        onBytes(n.toLong())
                    }
                }
            }
            val code = conn.responseCode
            val body = readBody(conn, code)
            if (code == 401) throw SecurityException("Unauthorized: device was unpaired on PC.")
            if (code !in 200..299) throw IllegalStateException("Upload failed (HTTP $code): $body")
        } finally {
            conn.disconnect()
        }
    }

    fun postJson(
        peer: PairedPcPeer,
        urlPath: String,
        payload: JSONObject,
    ): JSONObject {
        return postJsonInternal(peer, urlPath, payload, allowNotFound = false) ?: JSONObject()
    }

    /** Posts JSON and returns null when the server returns HTTP 404 (older peer without endpoint). */
    fun postJsonAllowNotFound(
        peer: PairedPcPeer,
        urlPath: String,
        payload: JSONObject,
    ): JSONObject? {
        return postJsonInternal(peer, urlPath, payload, allowNotFound = true)
    }

    private fun postJsonInternal(
        peer: PairedPcPeer,
        urlPath: String,
        payload: JSONObject,
        allowNotFound: Boolean,
    ): JSONObject? {
        val conn = openPinned(
            url = "https://${peer.host}:${peer.port}$urlPath",
            method = "POST",
            expectedSha256 = peer.certSha256,
            token = peer.token,
        ).apply {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        return try {
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val body = readBody(conn, code)
            if (code == 401) throw SecurityException("This phone is no longer connected to the PC. Please connect again.")
            if (allowNotFound && code == 404) return null
            if (code !in 200..299) throw IllegalStateException("Could not sync with PC (error $code)")
            if (body.isBlank()) JSONObject() else JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun openPinned(
        url: String,
        method: String,
        expectedSha256: String? = null,
        expectedPrefix: String? = null,
        token: String? = null,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 30_000,
        observedShaOut: Array<String?>? = null,
    ): HttpsURLConnection {
        val trustMgr = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("Missing server certificate")
                val sha = LanSyncRefs.sha256Hex(leaf.encoded)
                observedShaOut?.set(0, sha)
                if (!expectedSha256.isNullOrBlank() && !LanSyncRefs.constantTimeEqualsHex(sha, expectedSha256)) {
                    throw CertificateException("Pinned TLS certificate mismatch")
                }
                if (!expectedPrefix.isNullOrBlank() && !sha.startsWith(expectedPrefix, ignoreCase = true)) {
                    throw CertificateException("TLS certificate prefix mismatch")
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustMgr), SecureRandom())
        }
        val verifier = HostnameVerifier { _, session ->
            val leaf = session.peerCertificates?.firstOrNull() as? X509Certificate ?: return@HostnameVerifier false
            val sha = LanSyncRefs.sha256Hex(leaf.encoded)
            observedShaOut?.set(0, sha)
            when {
                !expectedSha256.isNullOrBlank() -> LanSyncRefs.constantTimeEqualsHex(sha, expectedSha256)
                !expectedPrefix.isNullOrBlank() -> sha.startsWith(expectedPrefix, ignoreCase = true)
                else -> true
            }
        }
        return (URL(url).openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = ssl.socketFactory
            hostnameVerifier = verifier
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            useCaches = false
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
        }
    }

    private fun readBody(conn: HttpsURLConnection, code: Int): String {
        val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }
}
