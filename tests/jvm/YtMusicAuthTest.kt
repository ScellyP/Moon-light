package com.scell.moonlight

import java.io.File

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("ok - $name") else { failures++; println("FAIL - $name") }
}

fun main() {
    println("--- Running YtMusicAuthTest ---")

    // 1. Missing cookie file
    val nonExistentDir = File("non_existent_directory_for_testing")
    val missingRes = YtMusicAuth.buildHeaders(nonExistentDir)
    check("missing cookie file returns MissingCookies", missingRes is YtMusicAuth.Result.Failure.MissingCookies)

    // 2. Empty cookie file
    val tmpDir = File(System.getProperty("java.io.tmpdir"), "ytm_auth_test_${System.currentTimeMillis()}")
    tmpDir.mkdirs()
    val emptyFile = File(tmpDir, YtMusicAuth.COOKIE_FILE_NAME)
    emptyFile.writeText("")
    val emptyRes = YtMusicAuth.buildHeaders(tmpDir)
    check("empty cookie file returns MissingCookies", emptyRes is YtMusicAuth.Result.Failure.MissingCookies)

    // 3. Cookie file with no SAPISID or auth cookies
    val noAuthFile = File(tmpDir, "no_auth.txt")
    noAuthFile.writeText(
        """# Netscape HTTP Cookie File
.youtube.com	TRUE	/	TRUE	1893456000	VISITOR_INFO1_LIVE	sample_visitor
.youtube.com	TRUE	/	TRUE	1893456000	PREF	f1=50000000
"""
    )
    val noAuthRes = YtMusicAuth.buildHeadersFromFile(noAuthFile)
    check("cookies without SAPISID returns SessionExpired", noAuthRes is YtMusicAuth.Result.Failure.SessionExpired)

    // 4. Valid cookie file with SAPISID and SID
    val fixedTime = 1700000000L
    val validCookieFile = File(tmpDir, YtMusicAuth.COOKIE_FILE_NAME)
    validCookieFile.writeText(
        """# Netscape HTTP Cookie File
# Test cookie file generated for Moonlight YtMusicAuth unit test
.youtube.com	TRUE	/	TRUE	1893456000	SAPISID	test_sapisid_token
.youtube.com	TRUE	/	TRUE	1893456000	SID	test_sid_token
.google.com	TRUE	/	TRUE	1893456000	__Secure-3PSID	test_3psid_token
"""
    )

    val validRes = YtMusicAuth.buildHeaders(tmpDir, timestampSec = fixedTime)
    check("valid cookies return Success", validRes is YtMusicAuth.Result.Success)

    if (validRes is YtMusicAuth.Result.Success) {
        // Expected hash for: "1700000000 test_sapisid_token https://music.youtube.com"
        // echo -n "1700000000 test_sapisid_token https://music.youtube.com" | sha1sum
        val expectedHash = YtMusicAuth.computeSapisidHash("test_sapisid_token", fixedTime, "https://music.youtube.com")
        check("computed auth header matches", validRes.authorizationHeader == expectedHash)
        check("auth header starts with SAPISIDHASH 1700000000_", validRes.authorizationHeader.startsWith("SAPISIDHASH 1700000000_"))

        // Check Cookie header contains our cookies
        val cookieHeader = validRes.cookieHeader
        check("cookie header contains SAPISID", cookieHeader.contains("SAPISID=test_sapisid_token"))
        check("cookie header contains SID", cookieHeader.contains("SID=test_sid_token"))
        check("cookie header contains __Secure-3PSID", cookieHeader.contains("__Secure-3PSID=test_3psid_token"))

        // Check required WEB_REMIX headers
        check("Origin is https://music.youtube.com", validRes.headers["Origin"] == "https://music.youtube.com")
        check("Referer is https://music.youtube.com/", validRes.headers["Referer"] == "https://music.youtube.com/")
        check("Content-Type is application/json", validRes.headers["Content-Type"] == "application/json")
        check("User-Agent is present", !validRes.headers["User-Agent"].isNullOrBlank())
    }

    // 5. Fallback to __Secure-3PAPISID when SAPISID is not present
    val fallbackFile = File(tmpDir, "fallback.txt")
    fallbackFile.writeText(
        """# Netscape HTTP Cookie File
.youtube.com	TRUE	/	TRUE	1893456000	__Secure-3PAPISID	fallback_token_999
.youtube.com	TRUE	/	TRUE	1893456000	SID	test_sid
"""
    )
    val fallbackRes = YtMusicAuth.buildHeadersFromFile(fallbackFile, timestampSec = fixedTime)
    check("fallback to __Secure-3PAPISID succeeds", fallbackRes is YtMusicAuth.Result.Success)
    if (fallbackRes is YtMusicAuth.Result.Success) {
        check("used fallback token in hash", fallbackRes.sapisid == "fallback_token_999")
    }

    // 6. Status code inspection
    check("401 gives SessionExpired", YtMusicAuth.checkStatus(401) is YtMusicAuth.Result.Failure.SessionExpired)
    check("403 gives SessionExpired", YtMusicAuth.checkStatus(403) is YtMusicAuth.Result.Failure.SessionExpired)
    val rej = YtMusicAuth.checkStatus(429)
    check("429 gives Rejected", rej is YtMusicAuth.Result.Failure.Rejected && rej.statusCode == 429)
    check("200 gives null", YtMusicAuth.checkStatus(200) == null)

    // Clean up temporary test files
    tmpDir.deleteRecursively()

    if (failures > 0) {
        println("$failures checks failed")
        System.exit(1)
    }
    println("all checks passed")
}
