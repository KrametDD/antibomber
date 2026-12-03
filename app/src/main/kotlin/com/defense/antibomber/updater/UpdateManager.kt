package com.defense.antibomber.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.defense.antibomber.diagnostics.DiagnosticsErrorLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.fossify.messages.BuildConfig
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

class UpdateManager(
    private val releaseClient: GitHubReleaseClient,
    private val httpClient: UpdateHttpClient,
    private val updatesDir: File,
    private val currentVersionProvider: () -> String,
    private val canRequestPackageInstallsProvider: () -> Boolean,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val errorLogger: (String, Throwable) -> Unit = { tag, err ->
        DiagnosticsErrorLog.record(tag, err)
    },
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val operationLock = Any()
    private var activeJob: Job? = null

    fun checkForUpdates() {
        launchExclusive(initialState = UpdateState.Checking) { emit ->
            val nextState = UpdateCheckRunner.execute(
                releaseClient = releaseClient,
                currentVersionProvider = currentVersionProvider,
                errorLogger = errorLogger,
            )
            emit(nextState)
        }
    }

    fun downloadAndVerify(release: ReleaseInfo) {
        launchExclusive(initialState = UpdateState.Downloading(INDETERMINATE_PERCENT, release)) { emit ->
            val finalState = UpdateDownloadRunner.execute(
                release = release,
                releaseClient = releaseClient,
                httpClient = httpClient,
                updatesDir = updatesDir,
                canRequestPackageInstallsProvider = canRequestPackageInstallsProvider,
                errorLogger = errorLogger,
                onState = emit,
            )
            emit(finalState)
        }
    }

    fun cancel() {
        val jobToCancel: Job?
        synchronized(operationLock) {
            jobToCancel = activeJob
            activeJob = null
            _state.value = UpdateState.Idle
        }
        jobToCancel?.cancel()
        UpdateFileStorage.deletePartFiles(updatesDir)
    }

    fun onInstallPermissionResult() {
        refreshPendingInstall()
    }

    fun refreshPendingInstall() {
        synchronized(operationLock) {
            when (val current = _state.value) {
                is UpdateState.WaitingInstallPermission -> {
                    if (!current.apkFile.exists()) {
                        _state.value = UpdateState.Idle
                    } else if (canRequestPackageInstallsProvider()) {
                        _state.value = UpdateState.ReadyToInstall(current.apkFile, current.release)
                    }
                }
                is UpdateState.ReadyToInstall -> {
                    if (!current.apkFile.exists()) {
                        _state.value = UpdateState.Idle
                    }
                }
                else -> Unit
            }
        }
    }

    fun consumeReadyToInstall(): UpdateState.ReadyToInstall? {
        synchronized(operationLock) {
            val current = _state.value
            if (current is UpdateState.ReadyToInstall) {
                _state.value = UpdateState.Idle
                return current
            }
            return null
        }
    }

    fun dismissState() {
        synchronized(operationLock) {
            when (_state.value) {
                is UpdateState.ReadyToInstall,
                is UpdateState.UpToDate,
                is UpdateState.Error,
                is UpdateState.Available,
                is UpdateState.WaitingInstallPermission,
                -> _state.value = UpdateState.Idle
                UpdateState.Idle,
                UpdateState.Checking,
                is UpdateState.Downloading,
                is UpdateState.Verifying,
                -> Unit
            }
        }
    }

    private fun launchExclusive(
        initialState: UpdateState,
        block: suspend ((UpdateState) -> Unit) -> Unit,
    ) {
        synchronized(operationLock) {
            val active = activeJob?.isActive == true ||
                _state.value is UpdateState.Checking ||
                _state.value is UpdateState.Downloading ||
                _state.value is UpdateState.Verifying
            if (active) return
            _state.value = initialState
            lateinit var launchedJob: Job
            val emitIfCurrent: (UpdateState) -> Unit = { newState ->
                synchronized(operationLock) {
                    if (activeJob === launchedJob && launchedJob.isActive) {
                        _state.value = newState
                    }
                }
            }
            launchedJob = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    block(emitIfCurrent)
                } finally {
                    synchronized(operationLock) {
                        if (activeJob === launchedJob) {
                            activeJob = null
                        }
                    }
                }
            }
            activeJob = launchedJob
            launchedJob.start()
        }
    }

    companion object {
        const val LOG_TAG: String = "UpdateManager"
        const val UPDATES_DIR_NAME: String = "updates"
        const val UPDATE_APK_NAME: String = "antibomber-update.apk"
        const val UPDATE_APK_PART_NAME: String = "antibomber-update.apk.part"
        const val MAX_APK_BYTES: Long = 128L * 1024L * 1024L

        private const val INDETERMINATE_PERCENT = -1
        private const val FILE_PROVIDER_SUFFIX = ".provider"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        @Volatile
        private var instance: UpdateManager? = null

        @JvmStatic
        fun getInstance(context: Context): UpdateManager {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                instance ?: run {
                    val appContext = context.applicationContext
                    val httpClient = HttpUrlConnectionUpdateClient()
                    val releaseClient = GitHubReleaseClient(
                        context = appContext,
                        httpClient = httpClient,
                    )
                    UpdateManager(
                        releaseClient = releaseClient,
                        httpClient = httpClient,
                        updatesDir = File(appContext.cacheDir, UPDATES_DIR_NAME),
                        currentVersionProvider = { getCurrentVersionName(appContext) },
                        canRequestPackageInstallsProvider = {
                            Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                                appContext.packageManager.canRequestPackageInstalls()
                        },
                    )
                }.also { instance = it }
            }
        }

        @JvmStatic
        fun getCurrentVersionName(context: Context): String {
            val appContext = context.applicationContext ?: context
            val packageVersion = try {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.packageManager.getPackageInfo(
                        appContext.packageName,
                        PackageManager.PackageInfoFlags.of(0L),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    appContext.packageManager.getPackageInfo(appContext.packageName, 0)
                }
                info.versionName?.trim()?.takeIf { it.isNotEmpty() }
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            return packageVersion ?: BuildConfig.VERSION_NAME
        }

        @JvmStatic
        fun createInstallIntent(context: Context, apkFile: File): Intent {
            val appContext = context.applicationContext ?: context
            val apkUri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}$FILE_PROVIDER_SUFFIX",
                apkFile,
            )
            return Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}

internal object UpdateCheckRunner {
    suspend fun execute(
        releaseClient: GitHubReleaseClient,
        currentVersionProvider: () -> String,
        errorLogger: (String, Throwable) -> Unit,
    ): UpdateState {
        return try {
            val currentVersion = currentVersionProvider()
            val release = releaseClient.fetchLatestRelease()
            currentCoroutineContext().ensureActive()
            evaluateRelease(currentVersion, release, errorLogger)
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateException) {
            recordAndBuildError(e, e.code, GitHubReleaseClient.RELEASES_PAGE_URL, errorLogger)
        } catch (e: IOException) {
            recordAndBuildError(e, UpdateErrorCode.NETWORK, GitHubReleaseClient.RELEASES_PAGE_URL, errorLogger)
        } catch (e: SecurityException) {
            recordAndBuildError(e, UpdateErrorCode.UNKNOWN, GitHubReleaseClient.RELEASES_PAGE_URL, errorLogger)
        } catch (e: IllegalArgumentException) {
            recordAndBuildError(e, UpdateErrorCode.UNKNOWN, GitHubReleaseClient.RELEASES_PAGE_URL, errorLogger)
        } catch (e: IllegalStateException) {
            recordAndBuildError(e, UpdateErrorCode.UNKNOWN, GitHubReleaseClient.RELEASES_PAGE_URL, errorLogger)
        }
    }

    fun trustedFallbackUrl(url: String?): String {
        return if (GitHubUrlValidator.isTrustedUrl(url)) {
            url.orEmpty()
        } else {
            GitHubReleaseClient.RELEASES_PAGE_URL
        }
    }

    suspend fun recordAndBuildError(
        error: Throwable,
        code: UpdateErrorCode,
        fallbackUrl: String,
        errorLogger: (String, Throwable) -> Unit,
    ): UpdateState.Error {
        currentCoroutineContext().ensureActive()
        errorLogger(UpdateManager.LOG_TAG, error)
        val message = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        return UpdateState.Error(
            message = message,
            fallbackUrl = fallbackUrl,
            code = code,
        )
    }

    private fun evaluateRelease(
        currentVersion: String,
        release: ReleaseInfo,
        errorLogger: (String, Throwable) -> Unit,
    ): UpdateState {
        if (!VersionComparator.isNewer(release.version, currentVersion)) {
            return UpdateState.UpToDate(currentVersion)
        }
        val apkUrl = release.apkUrl
        if (apkUrl.isNullOrBlank()) {
            val err = UpdateException(UpdateErrorCode.NO_APK, "Release has no APK asset")
            errorLogger(UpdateManager.LOG_TAG, err)
            return UpdateState.Error(
                message = err.message.orEmpty(),
                fallbackUrl = trustedFallbackUrl(release.htmlUrl),
                code = UpdateErrorCode.NO_APK,
            )
        }
        if (!GitHubUrlValidator.isTrustedUrl(apkUrl)) {
            val err = UpdateException(UpdateErrorCode.UNTRUSTED_URL, "Untrusted APK URL")
            errorLogger(UpdateManager.LOG_TAG, err)
            return UpdateState.Error(
                message = err.message.orEmpty(),
                fallbackUrl = trustedFallbackUrl(release.htmlUrl),
                code = UpdateErrorCode.UNTRUSTED_URL,
            )
        }
        return UpdateState.Available(currentVersion = currentVersion, release = release)
    }
}

internal object UpdateDownloadRunner {
    private const val INDETERMINATE_PERCENT = -1
    private const val PERCENT_MAX = 100
    private const val DOWNLOAD_BUFFER_BYTES = 16 * 1024
    private const val SHA256_ALGORITHM = "SHA-256"
    private const val HEADER_ACCEPT = "Accept"
    private const val ACCEPT_OCTET_STREAM = "application/octet-stream"
    private const val HTTP_OK_START = 200
    private const val HTTP_OK_END = 299

    suspend fun execute(
        release: ReleaseInfo,
        releaseClient: GitHubReleaseClient,
        httpClient: UpdateHttpClient,
        updatesDir: File,
        canRequestPackageInstallsProvider: () -> Boolean,
        errorLogger: (String, Throwable) -> Unit,
        onState: (UpdateState) -> Unit,
    ): UpdateState {
        val fallbackUrl = UpdateCheckRunner.trustedFallbackUrl(release.htmlUrl)
        return try {
            val targetFile = downloadVerifyAndFinalize(
                release = release,
                releaseClient = releaseClient,
                httpClient = httpClient,
                updatesDir = updatesDir,
                onState = onState,
            )
            currentCoroutineContext().ensureActive()
            if (canRequestPackageInstallsProvider()) {
                UpdateState.ReadyToInstall(targetFile, release)
            } else {
                UpdateState.WaitingInstallPermission(targetFile, release)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateException) {
            UpdateCheckRunner.recordAndBuildError(e, e.code, fallbackUrl, errorLogger)
        } catch (e: IOException) {
            UpdateCheckRunner.recordAndBuildError(e, UpdateErrorCode.NETWORK, fallbackUrl, errorLogger)
        } catch (e: SecurityException) {
            UpdateCheckRunner.recordAndBuildError(e, UpdateErrorCode.UNKNOWN, fallbackUrl, errorLogger)
        } catch (e: IllegalArgumentException) {
            UpdateCheckRunner.recordAndBuildError(e, UpdateErrorCode.UNKNOWN, fallbackUrl, errorLogger)
        } catch (e: IllegalStateException) {
            UpdateCheckRunner.recordAndBuildError(e, UpdateErrorCode.UNKNOWN, fallbackUrl, errorLogger)
        } catch (e: NoSuchAlgorithmException) {
            UpdateCheckRunner.recordAndBuildError(e, UpdateErrorCode.UNKNOWN, fallbackUrl, errorLogger)
        } finally {
            UpdateFileStorage.deletePartFiles(updatesDir)
        }
    }

    private suspend fun downloadVerifyAndFinalize(
        release: ReleaseInfo,
        releaseClient: GitHubReleaseClient,
        httpClient: UpdateHttpClient,
        updatesDir: File,
        onState: (UpdateState) -> Unit,
    ): File {
        val apkUrl = requireTrustedApkUrl(release)
        val expectedSha256 = resolveExpectedSha256(release, releaseClient)
        currentCoroutineContext().ensureActive()

        UpdateFileStorage.prepareUpdatesDir(updatesDir)
        val partFile = File(updatesDir, UpdateManager.UPDATE_APK_PART_NAME)
        val targetFile = File(updatesDir, UpdateManager.UPDATE_APK_NAME)

        val actualSha256 = downloadApkToPart(httpClient, apkUrl, release, partFile, onState)
        currentCoroutineContext().ensureActive()

        onState(UpdateState.Verifying(release))
        if (!expectedSha256.equals(actualSha256, ignoreCase = true)) {
            partFile.delete()
            throw UpdateException(UpdateErrorCode.CHECKSUM_MISMATCH, "SHA-256 checksum mismatch")
        }
        return UpdateFileStorage.finalizeApkFile(partFile, targetFile)
    }

    private fun requireTrustedApkUrl(release: ReleaseInfo): String {
        val apkUrl = release.apkUrl
        if (apkUrl.isNullOrBlank()) {
            throw UpdateException(UpdateErrorCode.NO_APK, "APK URL is missing")
        }
        if (!GitHubUrlValidator.isTrustedUrl(apkUrl)) {
            throw UpdateException(UpdateErrorCode.UNTRUSTED_URL, "Untrusted APK URL")
        }
        return apkUrl
    }

    private suspend fun resolveExpectedSha256(
        release: ReleaseInfo,
        releaseClient: GitHubReleaseClient,
    ): String {
        val inlineSha = GitHubReleaseJsonParser.extractSha256FromDigest(release.sha256)
        if (inlineSha != null) return inlineSha

        val shaUrl = release.sha256AssetUrl
        val fetchedSha = if (!shaUrl.isNullOrBlank()) {
            releaseClient.fetchExpectedSha256(shaUrl)
        } else {
            null
        }
        return fetchedSha ?: throw UpdateException(
            UpdateErrorCode.CHECKSUM_MISSING,
            "SHA-256 checksum is missing",
        )
    }

    private suspend fun downloadApkToPart(
        httpClient: UpdateHttpClient,
        apkUrl: String,
        release: ReleaseInfo,
        partFile: File,
        onState: (UpdateState) -> Unit,
    ): String {
        val digest = MessageDigest.getInstance(SHA256_ALGORITHM)
        httpClient.openStream(apkUrl, mapOf(HEADER_ACCEPT to ACCEPT_OCTET_STREAM)).use { stream ->
            val closeHandle = attachCancellationAction(currentCoroutineContext()[Job]) {
                closeQuietly(stream)
            }
            try {
                readStreamToPart(stream, partFile, digest, release, onState)
            } finally {
                closeHandle.dispose()
            }
        }
        return UpdateFileStorage.toHex(digest.digest())
    }

    private suspend fun readStreamToPart(
        stream: HttpDownloadStream,
        partFile: File,
        digest: MessageDigest,
        release: ReleaseInfo,
        onState: (UpdateState) -> Unit,
    ) {
        if (stream.statusCode !in HTTP_OK_START..HTTP_OK_END) {
            throw UpdateException(UpdateErrorCode.NETWORK, "HTTP ${stream.statusCode}")
        }
        if (stream.contentLength > UpdateManager.MAX_APK_BYTES) {
            throw UpdateException(
                UpdateErrorCode.SIZE_LIMIT_EXCEEDED,
                "APK exceeds size limit (${UpdateManager.MAX_APK_BYTES} bytes)",
            )
        }
        BufferedInputStream(stream.inputStream).use { input ->
            FileOutputStream(partFile).use { output ->
                copyLoop(input, output, digest, stream.contentLength, release, onState)
            }
        }
    }

    private fun closeQuietly(stream: HttpDownloadStream) {
        try {
            stream.close()
        } catch (_: IOException) {
            // Stream may already be closed during cancellation.
        }
    }

    private suspend fun copyLoop(
        input: InputStream,
        output: FileOutputStream,
        digest: MessageDigest,
        totalBytes: Long,
        release: ReleaseInfo,
        onState: (UpdateState) -> Unit,
    ) {
        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
        var downloaded = 0L
        var lastPercent = INDETERMINATE_PERCENT
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read == -1) break
            downloaded += read
            if (downloaded > UpdateManager.MAX_APK_BYTES) {
                throw UpdateException(
                    UpdateErrorCode.SIZE_LIMIT_EXCEEDED,
                    "APK exceeds size limit (${UpdateManager.MAX_APK_BYTES} bytes)",
                )
            }
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            lastPercent = emitPercentIfChanged(downloaded, totalBytes, lastPercent, release, onState)
        }
        output.flush()
    }

    private fun emitPercentIfChanged(
        downloaded: Long,
        totalBytes: Long,
        lastPercent: Int,
        release: ReleaseInfo,
        onState: (UpdateState) -> Unit,
    ): Int {
        if (totalBytes <= 0L) return lastPercent
        val percent = ((downloaded * PERCENT_MAX) / totalBytes)
            .coerceIn(0L, PERCENT_MAX.toLong())
            .toInt()
        if (percent != lastPercent) {
            onState(UpdateState.Downloading(percent, release))
            return percent
        }
        return lastPercent
    }
}

internal object UpdateFileStorage {
    private const val PART_SUFFIX = ".part"
    private const val BYTE_MASK = 0xFF
    private const val HEX_SINGLE_DIGIT_LIMIT = 0x10

    fun prepareUpdatesDir(updatesDir: File) {
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            throw IOException("Cannot create updates directory")
        }
        updatesDir.listFiles()?.forEach { file ->
            file.delete()
        }
    }

    fun finalizeApkFile(partFile: File, targetFile: File): File {
        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (!partFile.renameTo(targetFile)) {
            throw IOException("Cannot finalize downloaded APK")
        }
        return targetFile
    }

    fun deletePartFiles(updatesDir: File) {
        val files = updatesDir.listFiles() ?: return
        for (file in files) {
            if (file.name.endsWith(PART_SUFFIX)) {
                file.delete()
            }
        }
    }

    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and BYTE_MASK
            if (v < HEX_SINGLE_DIGIT_LIMIT) sb.append('0')
            sb.append(Integer.toHexString(v))
        }
        return sb.toString()
    }
}
