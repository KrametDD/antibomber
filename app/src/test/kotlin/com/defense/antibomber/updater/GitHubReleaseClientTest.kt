package com.defense.antibomber.updater

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class GitHubReleaseClientTest {

    @Test
    fun parsesReleaseJsonSelectsFossApkAndCachesEtagFor304() = runTest {
        val receivedHeaders = mutableListOf<Map<String, String>>()
        var callCount = 0
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { _, headers, _ ->
                receivedHeaders.add(headers)
                callCount++
                if (callCount == 1) {
                    HttpTextResponse(
                        statusCode = HTTP_OK,
                        finalUrl = GitHubReleaseClient.RELEASES_API_URL,
                        body = SAMPLE_RELEASE_JSON,
                        headers = mapOf("ETag" to SAMPLE_ETAG),
                    )
                } else {
                    HttpTextResponse(
                        statusCode = HTTP_NOT_MODIFIED,
                        finalUrl = GitHubReleaseClient.RELEASES_API_URL,
                        body = "",
                        headers = emptyMap(),
                    )
                }
            },
        )
        val client = GitHubReleaseClient(httpClient = fakeHttp)

        val first = client.fetchLatestRelease()
        val second = client.fetchLatestRelease()

        assertEquals("v2.9.0", first.tagName)
        assertEquals("2.9.0", first.version)
        assertEquals("https://github.com/KrametDD/antibomber/releases/tag/v2.9.0", first.htmlUrl)
        assertEquals("Release notes", first.notes)
        assertEquals("antibomber-v2.9.0-foss-release.apk", first.apkFileName)
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber-v2.9.0-foss-release.apk",
            first.apkUrl,
        )
        assertEquals(SAMPLE_APK_SIZE, first.sizeBytes)
        assertEquals(SAMPLE_SHA256, first.sha256)
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/" +
                "antibomber-v2.9.0-foss-release.apk.sha256",
            first.sha256AssetUrl,
        )

        assertEquals(first, second)
        assertNull(receivedHeaders[0]["If-None-Match"])
        assertEquals(SAMPLE_ETAG, receivedHeaders[1]["If-None-Match"])
    }

    @Test
    fun api404ThrowsNoReleases() = runTest {
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                HttpTextResponse(statusCode = HTTP_NOT_FOUND, finalUrl = url, body = "")
            },
        )
        val client = GitHubReleaseClient(httpClient = fakeHttp)

        try {
            client.fetchLatestRelease()
            fail("Expected NO_RELEASES UpdateException")
        } catch (e: UpdateException) {
            assertEquals(UpdateErrorCode.NO_RELEASES, e.code)
        }
    }

    @Test
    fun api403FallsBackToExpandedAssetsAndRejectsUntrustedLinks() = runTest {
        val expandedHtml = """
            <div>
              <a href="https://evil.com/antibomber-v2.9-foss-release.apk">evil</a>
              <a href="/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-universal.apk">other</a>
              <a href="/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-foss-release.apk">foss</a>
              <a href="/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-foss-release.apk.sha256">sha</a>
            </div>
        """.trimIndent()

        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                when (url) {
                    GitHubReleaseClient.RELEASES_API_URL -> {
                        HttpTextResponse(statusCode = HTTP_FORBIDDEN, finalUrl = url, body = "")
                    }
                    "${GitHubReleaseClient.EXPANDED_ASSETS_URL_PREFIX}v2.9" -> {
                        HttpTextResponse(statusCode = HTTP_OK, finalUrl = url, body = expandedHtml)
                    }
                    else -> HttpTextResponse(statusCode = HTTP_NOT_FOUND, finalUrl = url, body = "")
                }
            },
            onResolveFinalUrl = { _ ->
                "https://github.com/KrametDD/antibomber/releases/tag/v2.9"
            },
        )
        val client = GitHubReleaseClient(httpClient = fakeHttp)

        val release = client.fetchLatestRelease()

        assertEquals("v2.9", release.tagName)
        assertEquals("2.9", release.version)
        assertEquals("https://github.com/KrametDD/antibomber/releases/tag/v2.9", release.htmlUrl)
        assertEquals("antibomber-v2.9-foss-release.apk", release.apkFileName)
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-foss-release.apk",
            release.apkUrl,
        )
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-foss-release.apk.sha256",
            release.sha256AssetUrl,
        )
    }

    @Test
    fun api429FallsBackToCanonicalReleaseUrlsWhenExpandedAssetsHasNoTrustedLinks() = runTest {
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                when (url) {
                    GitHubReleaseClient.RELEASES_API_URL -> {
                        HttpTextResponse(statusCode = HTTP_TOO_MANY_REQUESTS, finalUrl = url, body = "")
                    }
                    else -> {
                        HttpTextResponse(
                            statusCode = HTTP_OK,
                            finalUrl = url,
                            body = "<a href=\"https://evil.com/fake-foss.apk\">fake</a>",
                        )
                    }
                }
            },
            onResolveFinalUrl = { _ ->
                "https://github.com/KrametDD/antibomber/releases/tag/v2.9.1"
            },
        )
        val client = GitHubReleaseClient(httpClient = fakeHttp)

        val release = client.fetchLatestRelease()

        assertEquals("v2.9.1", release.tagName)
        assertEquals("2.9.1", release.version)
        assertEquals("antibomber-v2.9.1-foss-release.apk", release.apkFileName)
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9.1/antibomber-v2.9.1-foss-release.apk",
            release.apkUrl,
        )
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9.1/" +
                "antibomber-v2.9.1-foss-release.apk.sha256",
            release.sha256AssetUrl,
        )
    }

    @Test
    fun fetchExpectedSha256ParsesHexAndRejectsUntrustedUrl() = runTest {
        val shaUrl = "https://github.com/KrametDD/antibomber/releases/download/v2.9/app.apk.sha256"
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                HttpTextResponse(
                    statusCode = HTTP_OK,
                    finalUrl = url,
                    body = "${SAMPLE_SHA256.uppercase()}  antibomber-v2.9-foss-release.apk\n",
                )
            },
        )
        val client = GitHubReleaseClient(httpClient = fakeHttp)

        assertEquals(SAMPLE_SHA256, client.fetchExpectedSha256(shaUrl))

        try {
            client.fetchExpectedSha256("https://evil.com/app.apk.sha256")
            fail("Expected UNTRUSTED_URL UpdateException")
        } catch (e: UpdateException) {
            assertEquals(UpdateErrorCode.UNTRUSTED_URL, e.code)
        }
    }

    @Test
    fun httpUrlConnectionClientValidatesRedirectsAndEnforcesTextSizeLimit() = runTest {
        val redirectedUrl = "https://objects.githubusercontent.com/asset/checksum.sha256"
        val client = HttpUrlConnectionUpdateClient(
            connectionFactory = { requestedUrl ->
                when (requestedUrl) {
                    "https://github.com/KrametDD/antibomber/releases/download/v2.9/app.sha256" -> {
                        StubHttpURLConnection(
                            url = requestedUrl,
                            code = HTTP_FOUND,
                            headers = mapOf("Location" to redirectedUrl),
                        )
                    }
                    redirectedUrl -> {
                        StubHttpURLConnection(
                            url = requestedUrl,
                            code = HTTP_OK,
                            body = SAMPLE_SHA256,
                            headers = mapOf("ETag" to SAMPLE_ETAG),
                        )
                    }
                    else -> {
                        StubHttpURLConnection(
                            url = requestedUrl,
                            code = HTTP_FOUND,
                            headers = mapOf("Location" to "https://evil.com/hijack"),
                        )
                    }
                }
            },
        )

        val response = client.getText(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9/app.sha256",
        )
        assertEquals(HTTP_OK, response.statusCode)
        assertEquals(redirectedUrl, response.finalUrl)
        assertEquals(SAMPLE_SHA256, response.body)
        assertEquals(SAMPLE_ETAG, response.header("etag"))

        try {
            client.getText("https://github.com/KrametDD/antibomber/releases/latest")
            fail("Expected UNTRUSTED_URL on redirect to evil.com")
        } catch (e: UpdateException) {
            assertEquals(UpdateErrorCode.UNTRUSTED_URL, e.code)
        }

        try {
            client.getText(
                url = redirectedUrl,
                maxBytes = SMALL_MAX_BYTES,
            )
            fail("Expected SIZE_LIMIT_EXCEEDED")
        } catch (e: UpdateException) {
            assertEquals(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, e.code)
        }
    }

    private class FakeUpdateHttpClient(
        private val onGetText: suspend (String, Map<String, String>, Int) -> HttpTextResponse,
        private val onResolveFinalUrl: suspend (String) -> String = { it },
    ) : UpdateHttpClient {
        override suspend fun getText(
            url: String,
            headers: Map<String, String>,
            maxBytes: Int,
        ): HttpTextResponse = onGetText(url, headers, maxBytes)

        override suspend fun openStream(
            url: String,
            headers: Map<String, String>,
        ): HttpDownloadStream {
            error("Not used in this test")
        }

        override suspend fun resolveFinalUrl(
            url: String,
            headers: Map<String, String>,
        ): String = onResolveFinalUrl(url)
    }

    private class StubHttpURLConnection(
        url: String,
        private val code: Int,
        private val body: String = "",
        private val headers: Map<String, String> = emptyMap(),
    ) : HttpURLConnection(URL(url)) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = code
        override fun getHeaderField(name: String?): String? {
            if (name == null) return null
            return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        }

        override fun getHeaderFields(): MutableMap<String, MutableList<String>> {
            return headers.entries.associate { (k, v) -> k to mutableListOf(v) }.toMutableMap()
        }

        override fun getInputStream(): InputStream {
            return ByteArrayInputStream(body.toByteArray(StandardCharsets.UTF_8))
        }
    }

    companion object {
        private const val HTTP_OK = 200
        private const val HTTP_FOUND = 302
        private const val HTTP_NOT_MODIFIED = 304
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val SMALL_MAX_BYTES = 16
        private const val SAMPLE_APK_SIZE = 12_345_678L
        private const val SAMPLE_ETAG = "W/\"etag-v290\""
        private const val SAMPLE_SHA256 =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        private val SAMPLE_RELEASE_JSON = """
            {
              "tag_name": "v2.9.0",
              "html_url": "https://github.com/KrametDD/antibomber/releases/tag/v2.9.0",
              "body": "  Release notes  ",
              "assets": [
                {
                  "name": "antibomber-v2.9.0-generic.apk",
                  "browser_download_url": "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber-v2.9.0-generic.apk",
                  "size": 1000
                },
                {
                  "name": "antibomber-v2.9.0-foss-release.apk",
                  "browser_download_url": "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber-v2.9.0-foss-release.apk",
                  "size": 12345678,
                  "digest": "sha256:0123456789ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef"
                },
                {
                  "name": "antibomber-v2.9.0-foss-release.apk.sha256",
                  "browser_download_url": "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber-v2.9.0-foss-release.apk.sha256",
                  "size": 128
                }
              ]
            }
        """.trimIndent()
    }
}
