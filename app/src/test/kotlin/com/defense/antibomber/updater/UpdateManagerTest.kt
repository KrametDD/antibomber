package com.defense.antibomber.updater

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateManagerTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun checkForUpdatesParsesJsonSelectsFossApkAndTransitionsToAvailable() = runTest {
        val updatesDir = tempFolder.newFolder("updates-available")
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                HttpTextResponse(
                    statusCode = HTTP_OK,
                    finalUrl = url,
                    body = RELEASE_JSON_WITH_DIGEST,
                    headers = mapOf("ETag" to ETAG_V290),
                )
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            currentVersion = "2.9.0-beta.1",
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        val states = mutableListOf<UpdateState>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.state.collect { states.add(it) }
        }

        manager.checkForUpdates()
        advanceUntilIdle()
        collector.cancel()

        assertEquals(3, states.size)
        assertEquals(UpdateState.Idle, states[0])
        assertEquals(UpdateState.Checking, states[1])
        val available = states[2] as UpdateState.Available
        assertEquals("2.9.0-beta.1", available.currentVersion)
        assertEquals("2.9.0", available.release.version)
        assertEquals("antibomber-v2.9.0-foss-release.apk", available.release.apkFileName)
        assertEquals(SAMPLE_APK_SIZE, available.release.sizeBytes)
        assertEquals(SAMPLE_SHA256, available.release.sha256)
        assertEquals(SAMPLE_SHA_ASSET_URL, available.release.sha256AssetUrl)
    }

    @Test
    fun checkForUpdatesTransitionsToUpToDateIncludingPreReleaseComparison() = runTest {
        val updatesDir = tempFolder.newFolder("updates-uptodate")
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                HttpTextResponse(
                    statusCode = HTTP_OK,
                    finalUrl = url,
                    body = RELEASE_JSON_PRERELEASE,
                )
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            currentVersion = "2.9.0",
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        val states = mutableListOf<UpdateState>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.state.collect { states.add(it) }
        }

        manager.checkForUpdates()
        advanceUntilIdle()
        collector.cancel()

        assertEquals(
            listOf(
                UpdateState.Idle,
                UpdateState.Checking,
                UpdateState.UpToDate("2.9.0"),
            ),
            states,
        )
    }

    @Test
    fun etagCachingSendsIfNoneMatchAndUsesCachedReleaseOnHttp304() = runTest {
        val updatesDir = tempFolder.newFolder("updates-etag")
        val receivedHeaders = mutableListOf<Map<String, String>>()
        var requestCount = 0
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, headers, _ ->
                receivedHeaders.add(headers)
                requestCount++
                if (requestCount == 1) {
                    HttpTextResponse(
                        statusCode = HTTP_OK,
                        finalUrl = url,
                        body = RELEASE_JSON_WITH_SIDECAR_ONLY,
                        headers = mapOf("ETag" to ETAG_V290),
                    )
                } else {
                    HttpTextResponse(
                        statusCode = HTTP_NOT_MODIFIED,
                        finalUrl = url,
                        body = "",
                    )
                }
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            currentVersion = "2.8.0",
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        manager.checkForUpdates()
        advanceUntilIdle()
        val firstState = manager.state.value as UpdateState.Available
        assertNull(firstState.release.sha256)
        assertEquals(SAMPLE_SHA_ASSET_URL, firstState.release.sha256AssetUrl)

        manager.dismissState()
        assertEquals(UpdateState.Idle, manager.state.value)

        manager.checkForUpdates()
        advanceUntilIdle()
        val secondState = manager.state.value as UpdateState.Available

        assertEquals(firstState.release, secondState.release)
        assertNull(receivedHeaders[0]["If-None-Match"])
        assertEquals(ETAG_V290, receivedHeaders[1]["If-None-Match"])
    }

    @Test
    fun fallbackOnHttp403UsesExpandedAssetsAndTransitionsToAvailable() = runTest {
        val updatesDir = tempFolder.newFolder("updates-403-expanded")
        val expandedHtml = """
            <div>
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
            onResolveFinalUrl = { _ -> "https://github.com/KrametDD/antibomber/releases/tag/v2.9" },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            currentVersion = "2.8",
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        manager.checkForUpdates()
        advanceUntilIdle()

        val state = manager.state.value as UpdateState.Available
        assertEquals("v2.9", state.release.tagName)
        assertEquals("2.9", state.release.version)
        assertEquals("antibomber-v2.9-foss-release.apk", state.release.apkFileName)
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-foss-release.apk",
            state.release.apkUrl,
        )
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-foss-release.apk.sha256",
            state.release.sha256AssetUrl,
        )
    }

    @Test
    fun fallbackOnHttp403FallsBackToCanonicalApkNameWhenExpandedAssetsEmpty() = runTest {
        val updatesDir = tempFolder.newFolder("updates-403-canonical")
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                when (url) {
                    GitHubReleaseClient.RELEASES_API_URL -> {
                        HttpTextResponse(statusCode = HTTP_FORBIDDEN, finalUrl = url, body = "")
                    }
                    else -> HttpTextResponse(statusCode = HTTP_OK, finalUrl = url, body = "<html></html>")
                }
            },
            onResolveFinalUrl = { _ -> "https://github.com/KrametDD/antibomber/releases/tag/v2.9" },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            currentVersion = "2.8",
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        manager.checkForUpdates()
        advanceUntilIdle()

        val state = manager.state.value as UpdateState.Available
        assertEquals("v2.9", state.release.tagName)
        assertEquals("antibomber-v2.9-foss-release.apk", state.release.apkFileName)
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-foss-release.apk",
            state.release.apkUrl,
        )
        assertEquals(
            "https://github.com/KrametDD/antibomber/releases/download/v2.9/antibomber-v2.9-foss-release.apk.sha256",
            state.release.sha256AssetUrl,
        )
    }

    @Test
    fun downloadAndVerifyWithMatchingSha256CreatesApkAndTransitionsToReadyToInstall() = runTest {
        val updatesDir = tempFolder.newFolder("updates-sha-ok")
        val apkBytes = "fake-antibomber-apk-payload-v2.9.0".toByteArray(StandardCharsets.UTF_8)
        val expectedSha = sha256Hex(apkBytes)
        val loggedErrors = mutableListOf<Pair<String, Throwable>>()

        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                HttpTextResponse(
                    statusCode = HTTP_OK,
                    finalUrl = url,
                    body = "$expectedSha  antibomber-v2.9.0-foss-release.apk\n",
                )
            },
            onOpenStream = { url ->
                FakeDownloadStream(
                    finalUrl = url,
                    contentLength = apkBytes.size.toLong(),
                    inputStream = ByteArrayInputStream(apkBytes),
                )
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            canRequestPackageInstalls = { true },
            dispatcher = StandardTestDispatcher(testScheduler),
            errorLogger = { tag, err -> loggedErrors.add(tag to err) },
        )
        val release = sampleRelease(sha256 = null, sha256AssetUrl = SAMPLE_SHA_ASSET_URL)

        val states = mutableListOf<UpdateState>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.state.collect { states.add(it) }
        }

        manager.downloadAndVerify(release)
        advanceUntilIdle()
        collector.cancel()

        assertTrue(states.any { it is UpdateState.Downloading })
        assertTrue(states.any { it is UpdateState.Verifying })
        val ready = manager.state.value as UpdateState.ReadyToInstall
        assertTrue(ready.apkFile.exists())
        assertEquals(UpdateManager.UPDATE_APK_NAME, ready.apkFile.name)
        assertArrayEquals(apkBytes, ready.apkFile.readBytes())
        assertFalse(File(updatesDir, UpdateManager.UPDATE_APK_PART_NAME).exists())
        assertTrue(loggedErrors.isEmpty())

        val consumed = manager.consumeReadyToInstall()
        assertNotNull(consumed)
        assertEquals(UpdateState.Idle, manager.state.value)
    }

    @Test
    fun downloadAndVerifyWithMismatchedSha256DeletesPartLogsErrorAndSetsChecksumMismatch() = runTest {
        val updatesDir = tempFolder.newFolder("updates-sha-mismatch")
        val apkBytes = "corrupted-apk-bytes".toByteArray(StandardCharsets.UTF_8)
        val loggedErrors = mutableListOf<Pair<String, Throwable>>()

        val fakeHttp = FakeUpdateHttpClient(
            onOpenStream = { url ->
                FakeDownloadStream(
                    finalUrl = url,
                    contentLength = apkBytes.size.toLong(),
                    inputStream = ByteArrayInputStream(apkBytes),
                )
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            dispatcher = StandardTestDispatcher(testScheduler),
            errorLogger = { tag, err -> loggedErrors.add(tag to err) },
        )
        val release = sampleRelease(sha256 = SAMPLE_SHA256)

        manager.downloadAndVerify(release)
        advanceUntilIdle()

        val errorState = manager.state.value as UpdateState.Error
        assertEquals(UpdateErrorCode.CHECKSUM_MISMATCH, errorState.code)
        assertFalse(File(updatesDir, UpdateManager.UPDATE_APK_PART_NAME).exists())
        assertFalse(File(updatesDir, UpdateManager.UPDATE_APK_NAME).exists())
        assertEquals(1, loggedErrors.size)
        assertEquals(UpdateManager.LOG_TAG, loggedErrors[0].first)
    }

    @Test
    fun downloadAndVerifyWithoutSha256SetsChecksumMissingError() = runTest {
        val updatesDir = tempFolder.newFolder("updates-sha-missing")
        val loggedErrors = mutableListOf<Pair<String, Throwable>>()
        val fakeHttp = FakeUpdateHttpClient()
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            dispatcher = StandardTestDispatcher(testScheduler),
            errorLogger = { tag, err -> loggedErrors.add(tag to err) },
        )
        val release = sampleRelease(sha256 = null, sha256AssetUrl = null)

        manager.downloadAndVerify(release)
        advanceUntilIdle()

        val errorState = manager.state.value as UpdateState.Error
        assertEquals(UpdateErrorCode.CHECKSUM_MISSING, errorState.code)
        assertEquals(1, loggedErrors.size)
    }

    @Test
    fun cancelInterruptsBlockingDownloadClosesStreamDeletesPartAndReturnsToIdle() {
        val updatesDir = tempFolder.newFolder("updates-cancel")
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val readBlockedLatch = CountDownLatch(1)
        val unblockLatch = CountDownLatch(1)
        val streamClosed = AtomicBoolean(false)
        val loggedErrors = mutableListOf<Pair<String, Throwable>>()

        val blockingInput = object : InputStream() {
            private var sentFirstChunk = false

            override fun read(): Int = -1

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!sentFirstChunk) {
                    sentFirstChunk = true
                    val chunk = "partial-apk-data".toByteArray(StandardCharsets.UTF_8)
                    val count = minOf(chunk.size, len)
                    System.arraycopy(chunk, 0, b, off, count)
                    return count
                }
                readBlockedLatch.countDown()
                unblockLatch.await(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                throw IOException("Stream closed")
            }

            override fun close() {
                unblockLatch.countDown()
            }
        }

        val fakeHttp = FakeUpdateHttpClient(
            onOpenStream = { url ->
                FakeDownloadStream(
                    finalUrl = url,
                    contentLength = BLOCKING_TOTAL_BYTES,
                    inputStream = blockingInput,
                    onClose = {
                        streamClosed.set(true)
                        unblockLatch.countDown()
                    },
                )
            },
        )

        try {
            val manager = createManager(
                httpClient = fakeHttp,
                updatesDir = updatesDir,
                dispatcher = dispatcher,
                errorLogger = { tag, err -> loggedErrors.add(tag to err) },
            )
            val release = sampleRelease(sha256 = SAMPLE_SHA256)

            manager.downloadAndVerify(release)
            assertTrue(readBlockedLatch.await(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertTrue(File(updatesDir, UpdateManager.UPDATE_APK_PART_NAME).exists())

            manager.cancel()

            executor.shutdown()
            assertTrue(executor.awaitTermination(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS))

            assertTrue(streamClosed.get())
            assertEquals(UpdateState.Idle, manager.state.value)
            assertFalse(File(updatesDir, UpdateManager.UPDATE_APK_PART_NAME).exists())
            assertFalse(File(updatesDir, UpdateManager.UPDATE_APK_NAME).exists())
            assertTrue(loggedErrors.isEmpty())
        } finally {
            unblockLatch.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun waitingInstallPermissionTransitionsToReadyToInstallAfterPermissionGranted() = runTest {
        val updatesDir = tempFolder.newFolder("updates-permission")
        val apkBytes = "valid-apk-for-permission-flow".toByteArray(StandardCharsets.UTF_8)
        val expectedSha = sha256Hex(apkBytes)
        var canInstall = false

        val fakeHttp = FakeUpdateHttpClient(
            onOpenStream = { url ->
                FakeDownloadStream(
                    finalUrl = url,
                    contentLength = apkBytes.size.toLong(),
                    inputStream = ByteArrayInputStream(apkBytes),
                )
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            canRequestPackageInstalls = { canInstall },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val release = sampleRelease(sha256 = expectedSha)

        manager.downloadAndVerify(release)
        advanceUntilIdle()

        val waiting = manager.state.value as UpdateState.WaitingInstallPermission
        assertTrue(waiting.apkFile.exists())
        assertEquals(release, waiting.release)

        manager.onInstallPermissionResult()
        assertTrue(manager.state.value is UpdateState.WaitingInstallPermission)

        canInstall = true
        manager.onInstallPermissionResult()

        val ready = manager.state.value as UpdateState.ReadyToInstall
        assertEquals(waiting.apkFile, ready.apkFile)
        assertEquals(release, ready.release)
    }

    @Test
    fun refreshPendingInstallResetsToIdleWhenApkFileDisappeared() = runTest {
        val updatesDir = tempFolder.newFolder("updates-missing-apk")
        val apkBytes = "apk-to-be-deleted".toByteArray(StandardCharsets.UTF_8)
        val expectedSha = sha256Hex(apkBytes)

        val fakeHttp = FakeUpdateHttpClient(
            onOpenStream = { url ->
                FakeDownloadStream(
                    finalUrl = url,
                    contentLength = apkBytes.size.toLong(),
                    inputStream = ByteArrayInputStream(apkBytes),
                )
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            canRequestPackageInstalls = { false },
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        manager.downloadAndVerify(sampleRelease(sha256 = expectedSha))
        advanceUntilIdle()

        val waiting = manager.state.value as UpdateState.WaitingInstallPermission
        assertTrue(waiting.apkFile.delete())

        manager.refreshPendingInstall()
        assertEquals(UpdateState.Idle, manager.state.value)
    }

    @Test
    fun checkForUpdatesIgnoresDuplicateCallWhileActive() = runTest {
        val updatesDir = tempFolder.newFolder("updates-dedup")
        var callCount = 0
        val fakeHttp = FakeUpdateHttpClient(
            onGetText = { url, _, _ ->
                callCount++
                HttpTextResponse(
                    statusCode = HTTP_OK,
                    finalUrl = url,
                    body = RELEASE_JSON_WITH_DIGEST,
                )
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            currentVersion = "2.8.0",
            dispatcher = StandardTestDispatcher(testScheduler),
        )

        manager.checkForUpdates()
        manager.checkForUpdates()
        advanceUntilIdle()

        assertEquals(1, callCount)
        assertTrue(manager.state.value is UpdateState.Available)
    }

    @Test
    fun downloadAndVerifyRejectsApkExceedingSizeLimit() = runTest {
        val updatesDir = tempFolder.newFolder("updates-size-limit")
        val loggedErrors = mutableListOf<Pair<String, Throwable>>()
        val fakeHttp = FakeUpdateHttpClient(
            onOpenStream = { url ->
                FakeDownloadStream(
                    finalUrl = url,
                    contentLength = UpdateManager.MAX_APK_BYTES + 1L,
                    inputStream = ByteArrayInputStream(ByteArray(0)),
                )
            },
        )
        val manager = createManager(
            httpClient = fakeHttp,
            updatesDir = updatesDir,
            dispatcher = StandardTestDispatcher(testScheduler),
            errorLogger = { tag, err -> loggedErrors.add(tag to err) },
        )

        manager.downloadAndVerify(sampleRelease(sha256 = SAMPLE_SHA256))
        advanceUntilIdle()

        val error = manager.state.value as UpdateState.Error
        assertEquals(UpdateErrorCode.SIZE_LIMIT_EXCEEDED, error.code)
        assertEquals(1, loggedErrors.size)
        assertFalse(File(updatesDir, UpdateManager.UPDATE_APK_PART_NAME).exists())
    }

    private fun createManager(
        httpClient: UpdateHttpClient,
        updatesDir: File,
        currentVersion: String = "2.8.0",
        canRequestPackageInstalls: () -> Boolean = { true },
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        errorLogger: (String, Throwable) -> Unit = { _, _ -> },
    ): UpdateManager {
        val releaseClient = GitHubReleaseClient(httpClient = httpClient)
        return UpdateManager(
            releaseClient = releaseClient,
            httpClient = httpClient,
            updatesDir = updatesDir,
            currentVersionProvider = { currentVersion },
            canRequestPackageInstallsProvider = canRequestPackageInstalls,
            ioDispatcher = dispatcher,
            errorLogger = errorLogger,
        )
    }

    private fun sampleRelease(
        sha256: String?,
        sha256AssetUrl: String? = null,
    ): ReleaseInfo {
        return ReleaseInfo(
            tagName = "v2.9.0",
            version = "2.9.0",
            htmlUrl = "https://github.com/KrametDD/antibomber/releases/tag/v2.9.0",
            notes = "Release notes",
            apkUrl = "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/" +
                "antibomber-v2.9.0-foss-release.apk",
            apkFileName = "antibomber-v2.9.0-foss-release.apk",
            sizeBytes = SAMPLE_APK_SIZE,
            sha256 = sha256,
            sha256AssetUrl = sha256AssetUrl,
        )
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and BYTE_MASK
            if (v < HEX_PAD_THRESHOLD) sb.append('0')
            sb.append(Integer.toHexString(v))
        }
        return sb.toString()
    }

    private class FakeUpdateHttpClient(
        private val onGetText: suspend (String, Map<String, String>, Int) -> HttpTextResponse = { url, _, _ ->
            HttpTextResponse(statusCode = HTTP_NOT_FOUND, finalUrl = url, body = "")
        },
        private val onOpenStream: suspend (String) -> HttpDownloadStream = {
            error("openStream not stubbed")
        },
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
        ): HttpDownloadStream = onOpenStream(url)

        override suspend fun resolveFinalUrl(
            url: String,
            headers: Map<String, String>,
        ): String = onResolveFinalUrl(url)
    }

    private class FakeDownloadStream(
        override val finalUrl: String,
        override val contentLength: Long,
        override val inputStream: InputStream,
        override val statusCode: Int = HTTP_OK,
        private val onClose: () -> Unit = {},
    ) : HttpDownloadStream {
        override fun close() {
            onClose()
            inputStream.close()
        }
    }

    companion object {
        private const val HTTP_OK = 200
        private const val HTTP_NOT_MODIFIED = 304
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val SAMPLE_APK_SIZE = 12_345_678L
        private const val BLOCKING_TOTAL_BYTES = 1024L * 1024L
        private const val WAIT_TIMEOUT_SECONDS = 3L
        private const val BYTE_MASK = 0xFF
        private const val HEX_PAD_THRESHOLD = 0x10
        private const val ETAG_V290 = "W/\"etag-v290\""
        private const val SAMPLE_SHA256 =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        private const val SAMPLE_SHA_ASSET_URL =
            "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/" +
                "antibomber-v2.9.0-foss-release.apk.sha256"

        private val RELEASE_JSON_WITH_DIGEST = """
            {
              "tag_name": "v2.9.0",
              "html_url": "https://github.com/KrametDD/antibomber/releases/tag/v2.9.0",
              "body": "Release notes",
              "assets": [
                {
                  "name": "antibomber-v2.9.0-universal.apk",
                  "browser_download_url": "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber-v2.9.0-universal.apk",
                  "size": 999
                },
                {
                  "name": "antibomber-v2.9.0-foss-release.apk",
                  "browser_download_url": "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber-v2.9.0-foss-release.apk",
                  "size": 12345678,
                  "digest": "sha256:0123456789ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef"
                },
                {
                  "name": "antibomber-v2.9.0-foss-release.apk.sha256",
                  "browser_download_url": "$SAMPLE_SHA_ASSET_URL",
                  "size": 128
                }
              ]
            }
        """.trimIndent()

        private val RELEASE_JSON_WITH_SIDECAR_ONLY = """
            {
              "tag_name": "v2.9.0",
              "html_url": "https://github.com/KrametDD/antibomber/releases/tag/v2.9.0",
              "body": "Sidecar notes",
              "assets": [
                {
                  "name": "antibomber-v2.9.0-foss-release.apk",
                  "browser_download_url": "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber-v2.9.0-foss-release.apk",
                  "size": 12345678
                },
                {
                  "name": "antibomber-v2.9.0-foss-release.apk.sha256",
                  "browser_download_url": "$SAMPLE_SHA_ASSET_URL",
                  "size": 128
                }
              ]
            }
        """.trimIndent()

        private val RELEASE_JSON_PRERELEASE = """
            {
              "tag_name": "v2.9.0-rc.1",
              "html_url": "https://github.com/KrametDD/antibomber/releases/tag/v2.9.0-rc.1",
              "body": "RC",
              "assets": [
                {
                  "name": "antibomber-v2.9.0-rc.1-foss-release.apk",
                  "browser_download_url": "https://github.com/KrametDD/antibomber/releases/download/v2.9.0-rc.1/antibomber-v2.9.0-rc.1-foss-release.apk",
                  "size": 12345678
                }
              ]
            }
        """.trimIndent()
    }
}
