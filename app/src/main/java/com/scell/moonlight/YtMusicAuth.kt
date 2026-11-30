package com.scell.moonlight

import java.io.File
import java.security.MessageDigest

/**
 * YouTube Music authentication and header builder.
 *
 * Reads YouTube cookies saved by [YouTubeSignIn] from `filesDir/youtube_cookies.txt`
 * (Netscape format) and generates authenticated HTTP request headers for YouTube Music's
 * WEB_REMIX API.
 *
 * Computes the `SAPISIDHASH` Authorization header:
 *   SAPISIDHASH <timestamp>_<sha1(timestamp + " " + sapisid + " " + origin)>
 *
 * Designed with zero Android dependencies so it can be tested on a plain JVM.
 */
object YtMusicAuth {

    const val COOKIE_FILE_NAME = "youtube_cookies.txt"
    const val DEFAULT_ORIGIN = "https://music.youtube.com"
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    /** Cookies that indicate an active authenticated YouTube session. */
    val AUTH_COOKIES = setOf("SAPISID", "__Secure-3PAPISID", "SID", "__Secure-3PSID")

    sealed class Result {
        data class Success(
            val headers: Map<String, String>,
            val sapisid: String,
            val cookies: Map<String, String>
        ) : Result() {
            val cookieHeader: String get() = headers["Cookie"].orEmpty()
            val authorizationHeader: String get() = headers["Authorization"].orEmpty()
        }

        sealed class Failure(val message: String) : Result() {
            object MissingCookies : Failure("Cookie file does not exist or is empty")
            object SessionExpired : Failure("Session expired: sign-in cookies are missing or invalid")
            data class Rejected(val statusCode: Int, val details: String = "YouTube rejected request with HTTP $statusCode") : Failure(details)
        }
    }

    /** Path to the cookie file inside the app's files directory. */
    fun cookieFile(filesDir: File): File = File(filesDir, COOKIE_FILE_NAME)

    /** Parses a Netscape format cookies.txt file into a cookie-name -> cookie-value map. */
    fun parseCookies(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        return try {
            parseCookieLines(file.readLines())
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** Parses raw lines from a Netscape cookie file. */
    fun parseCookieLines(lines: List<String>): Map<String, String> {
        val cookies = LinkedHashMap<String, String>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split('\t')
            if (parts.size >= 7) {
                val name = parts[5].trim()
                val value = parts[6].trim()
                if (name.isNotEmpty()) {
                    cookies[name] = value
                }
            }
        }
        return cookies
    }

    /** Parses a raw Netscape cookie file content string. */
    fun parseCookieString(content: String): Map<String, String> =
        parseCookieLines(content.lines())

    /**
     * Computes the `SAPISIDHASH` Authorization header value:
     *   SAPISIDHASH <timestamp>_<sha1(timestamp + " " + sapisid + " " + origin)>
     */
    fun computeSapisidHash(
        sapisid: String,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        origin: String = DEFAULT_ORIGIN
    ): String {
        val payload = "$timestampSec $sapisid $origin"
        val md = MessageDigest.getInstance("SHA-1")
        val digest = md.digest(payload.toByteArray(Charsets.UTF_8))
        val hash = digest.joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${timestampSec}_$hash"
    }

    /** Builds the full HTTP request headers map from an existing cookies map. */
    fun buildHeaders(
        cookies: Map<String, String>,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        origin: String = DEFAULT_ORIGIN
    ): Result {
        if (cookies.isEmpty()) {
            return Result.Failure.MissingCookies
        }

        // SAPISID is required for computing SAPISIDHASH; fall back to __Secure-3PAPISID if needed
        val sapisid = cookies["SAPISID"] ?: cookies["__Secure-3PAPISID"]
        if (sapisid.isNullOrBlank()) {
            return Result.Failure.SessionExpired
        }

        val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val authHeader = computeSapisidHash(sapisid, timestampSec, origin)

        val headers = linkedMapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "*/*",
            "Accept-Language" to "en-US,en;q=0.9",
            "Content-Type" to "application/json",
            "Origin" to origin,
            "Referer" to "$origin/",
            "X-Origin" to origin,
            "Cookie" to cookieHeader,
            "Authorization" to authHeader
        )

        return Result.Success(
            headers = headers,
            sapisid = sapisid,
            cookies = cookies
        )
    }

    /** Reads the cookie file from [filesDir] and builds request headers. */
    fun buildHeaders(
        filesDir: File,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        origin: String = DEFAULT_ORIGIN
    ): Result {
        val file = cookieFile(filesDir)
        if (!file.isFile || file.length() == 0L) {
            return Result.Failure.MissingCookies
        }
        val cookies = parseCookies(file)
        if (cookies.isEmpty()) {
            return Result.Failure.MissingCookies
        }
        return buildHeaders(cookies, timestampSec, origin)
    }

    /** Reads the given cookie [file] directly and builds request headers. */
    fun buildHeadersFromFile(
        file: File,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        origin: String = DEFAULT_ORIGIN
    ): Result {
        if (!file.isFile || file.length() == 0L) {
            return Result.Failure.MissingCookies
        }
        val cookies = parseCookies(file)
        if (cookies.isEmpty()) {
            return Result.Failure.MissingCookies
        }
        return buildHeaders(cookies, timestampSec, origin)
    }

    /**
     * Inspects an HTTP response status code.
     * Returns an appropriate [Result.Failure] if the status indicates an auth rejection or expired session,
     * or null if the response was acceptable.
     */
    fun checkStatus(statusCode: Int): Result.Failure? = when (statusCode) {
        401 -> Result.Failure.SessionExpired
        403 -> Result.Failure.SessionExpired
        in 400..599 -> Result.Failure.Rejected(statusCode)
        else -> null
    }
}
