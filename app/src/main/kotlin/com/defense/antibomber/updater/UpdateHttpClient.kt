package com.defense.antibomber.updater

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

data class HttpTextResponse(
    val statusCode: Int,
    val finalUrl: String,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    fun header(name: String): String? {
        return headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }
}

interface HttpDownloadStream : Closeable {
    val statusCode: Int
    val finalUrl: String
    val contentLength: Long
    val inputStream: InputStream
}

interface UpdateHttpClient {
    suspend fun getText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = MAX_TEXT_BYTES,
    ): HttpTextResponse

    suspend fun openStream(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): HttpDownloadStream

    suspend fun resolveFinalUrl(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String

    companion object {
        const val MAX_TEXT_BYTES: Int = 256 * 1024
        const val CONNECT_TIMEOUT_MS: Int = 10_000
        const val READ_TIMEOUT_MS: Int = 20_000
        const val MAX_REDIRECTS: Int = 5
        const val USER_AGENT: String = "AntiBomber-Android"
    }
}

class HttpUrlConnectionUpdateClient(
    private val connectTimeoutMs: Int = UpdateHttpClient.CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = UpdateHttpClient.READ_TIMEOUT_MS,
    private val maxRedirects: Int = UpdateHttpClient.MAX_REDIRECTS,
    private val connectionFactory: (String) -> HttpURLConnection = { targetUrl ->
        URL(targetUrl).openConnection() as HttpURLConnection
    },
) : UpdateHttpClient {

    override suspend fun getText(
        url: String,
        headers: Map<String, String>,
        maxBytes: Int,
    ): HttpTextResponse {
        val opened = openValidatedConnection(url, METHOD_GET, headers)
        return try {
            val responseHeaders = HttpConnectionHelpers.extractHeaders(opened.connection)
            val body = readResponseBody(opened.connection, opened.statusCode, maxBytes)
            HttpTextResponse(
                statusCode = opened.statusCode,
                finalUrl = opened.finalUrl,
                body = body,
                headers = responseHeaders,
            )
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw UpdateException(UpdateErrorCode.NETWORK, e.message ?: "Network read error", e)
        } finally {
            opened.close()
        }
    }

    override suspend fun openStream(
        url: String,
        headers: Map<String, String>,
    ): HttpDownloadStream {
        val opened = openValidatedConnection(url, METHOD_GET, headers)
        return try {
            val stream = if (opened.statusCode in HTTP_OK_START..HTTP_OK_END) {
                opened.connection.inputStream
            } else {
                opened.connection.errorStream ?: ByteArrayInputStream(ByteArray(0))
            }
            HttpUrlConnectionDownloadStream(
                statusCode = opened.statusCode,
                finalUrl = opened.finalUrl,
                contentLength = opened.connection.contentLengthLong,
                inputStream = stream,
                openedConnection = opened,
            )
        } catch (e: UpdateException) {
            opened.close()
            throw e
        } catch (e: IOException) {
            opened.close()
            currentCoroutineContext().ensureActive()
            throw UpdateException(UpdateErrorCode.NETWORK, e.message ?: "Network stream error", e)
        }
    }

    override suspend fun resolveFinalUrl(
        url: String,
        headers: Map<String, String>,
    ): String {
        var opened = openValidatedConnection(url, METHOD_HEAD, headers)
        if (opened.statusCode == HTTP_METHOD_NOT_ALLOWED || opened.statusCode == HTTP_NOT_IMPLEMENTED) {
            opened.close()
            opened = openValidatedConnection(url, METHOD_GET, headers)
        }
        return try {
            HttpConnectionHelpers.validateResolvedStatus(opened.statusCode)
            opened.finalUrl
        } finally {
            opened.close()
        }
    }

    private suspend fun openValidatedConnection(
        startUrl: String,
        method: String,
        headers: Map<String, String>,
    ): OpenedConnection {
        var currentUrl = startUrl
        for (redirect in 0..maxRedirects) {
            currentCoroutineContext().ensureActive()
            HttpConnectionHelpers.requireTrustedUrl(currentUrl)

            val conn = configureConnection(currentUrl, method, headers)
            val cancelHandle = attachCancellationAction(currentCoroutineContext()[Job]) {
                conn.disconnect()
            }
            val statusCode = readResponseCode(conn, cancelHandle)

            if (statusCode in REDIRECT_STATUS_CODES) {
                val location = conn.getHeaderField(HEADER_LOCATION)
                cancelHandle.dispose()
                conn.disconnect()
                if (redirect == maxRedirects) {
                    throw UpdateException(UpdateErrorCode.NETWORK, "Too many redirects")
                }
                currentUrl = GitHubUrlValidator.resolveTrustedRedirect(currentUrl, location)
                continue
            }

            return OpenedConnection(
                connection = conn,
                finalUrl = currentUrl,
                statusCode = statusCode,
                cancelHandle = cancelHandle,
            )
        }
        throw UpdateException(UpdateErrorCode.NETWORK, "Too many redirects")
    }

    private fun configureConnection(
        url: String,
        method: String,
        headers: Map<String, String>,
    ): HttpURLConnection {
        val conn = connectionFactory(url)
        conn.instanceFollowRedirects = false
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.requestMethod = method
        conn.setRequestProperty(HEADER_USER_AGENT, UpdateHttpClient.USER_AGENT)
        for ((key, value) in headers) {
            conn.setRequestProperty(key, value)
        }
        return conn
    }

    private suspend fun readResponseCode(
        conn: HttpURLConnection,
        cancelHandle: DisposableHandle?,
    ): Int {
        return try {
            conn.responseCode
        } catch (e: IOException) {
            cancelHandle?.dispose()
            conn.disconnect()
            currentCoroutineContext().ensureActive()
            throw UpdateException(UpdateErrorCode.NETWORK, e.message ?: "Network request failed", e)
        }
    }

    private suspend fun readResponseBody(
        conn: HttpURLConnection,
        statusCode: Int,
        maxBytes: Int,
    ): String {
        if (statusCode == HTTP_NOT_MODIFIED || statusCode == HTTP_NO_CONTENT) {
            return ""
        }
        if (statusCode in HTTP_OK_START..HTTP_OK_END) {
            return HttpConnectionHelpers.readLimitedText(conn.inputStream, maxBytes)
        }
        val errorStream = conn.errorStream ?: return ""
        return try {
            HttpConnectionHelpers.readLimitedText(errorStream, maxBytes)
        } catch (_: IOException) {
            ""
        }
    }

    private class OpenedConnection(
        val connection: HttpURLConnection,
        val finalUrl: String,
        val statusCode: Int,
        private val cancelHandle: DisposableHandle?,
    ) : Closeable {
        override fun close() {
            cancelHandle?.dispose()
            connection.disconnect()
        }
    }

    private class HttpUrlConnectionDownloadStream(
        override val statusCode: Int,
        override val finalUrl: String,
        override val contentLength: Long,
        override val inputStream: InputStream,
        private val openedConnection: OpenedConnection,
    ) : HttpDownloadStream {
        override fun close() {
            try {
                inputStream.close()
            } finally {
                openedConnection.close()
            }
        }
    }

    companion object {
        private const val METHOD_GET = "GET"
        private const val METHOD_HEAD = "HEAD"
        private const val HEADER_LOCATION = "Location"
        private const val HEADER_USER_AGENT = "User-Agent"

        private const val HTTP_OK_START = 200
        private const val HTTP_OK_END = 299
        private const val HTTP_NO_CONTENT = 204
        private const val HTTP_MOVED_PERM = 301
        private const val HTTP_MOVED_TEMP = 302
        private const val HTTP_SEE_OTHER = 303
        private const val HTTP_NOT_MODIFIED = 304
        private const val HTTP_TEMP_REDIRECT = 307
        private const val HTTP_PERM_REDIRECT = 308
        private const val HTTP_METHOD_NOT_ALLOWED = 405
        private const val HTTP_NOT_IMPLEMENTED = 501

        private val REDIRECT_STATUS_CODES = setOf(
            HTTP_MOVED_PERM,
            HTTP_MOVED_TEMP,
            HTTP_SEE_OTHER,
            HTTP_TEMP_REDIRECT,
            HTTP_PERM_REDIRECT,
        )
    }
}

private object HttpConnectionHelpers {
    private const val TEXT_BUFFER_BYTES = 4096
    private const val HTTP_OK_START = 200
    private const val HTTP_OK_END = 299
    private const val HTTP_FORBIDDEN = 403
    private const val HTTP_NOT_FOUND = 404
    private const val HTTP_TOO_MANY_REQUESTS = 429

    fun requireTrustedUrl(url: String) {
        if (!GitHubUrlValidator.isTrustedUrl(url)) {
            throw UpdateException(UpdateErrorCode.UNTRUSTED_URL, "Untrusted URL")
        }
    }

    suspend fun readLimitedText(stream: InputStream, maxBytes: Int): String {
        val output = ByteArrayOutputStream()
        BufferedInputStream(stream).use { input ->
            copyLimited(input, output, maxBytes)
        }
        return String(output.toByteArray(), StandardCharsets.UTF_8)
    }

    private suspend fun copyLimited(
        input: InputStream,
        output: ByteArrayOutputStream,
        maxBytes: Int,
    ) {
        val buffer = ByteArray(TEXT_BUFFER_BYTES)
        var total = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw UpdateException(
                    UpdateErrorCode.SIZE_LIMIT_EXCEEDED,
                    "Response exceeds $maxBytes bytes",
                )
            }
            output.write(buffer, 0, read)
        }
    }

    fun extractHeaders(conn: HttpURLConnection): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val rawHeaders = conn.headerFields ?: return result
        rawHeaders.forEach { (key, values) ->
            val firstValue = values?.firstOrNull { it.isNotEmpty() }
            if (key != null && firstValue != null) {
                result[key] = firstValue
            }
        }
        return result
    }

    fun validateResolvedStatus(statusCode: Int) {
        if (statusCode in HTTP_OK_START..HTTP_OK_END) return
        val errorCode = when (statusCode) {
            HTTP_NOT_FOUND -> UpdateErrorCode.NO_RELEASES
            HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS -> UpdateErrorCode.RATE_LIMITED
            else -> UpdateErrorCode.NETWORK
        }
        throw UpdateException(errorCode, "HTTP $statusCode")
    }
}

internal fun attachCancellationAction(
    parentJob: Job?,
    onCancel: () -> Unit,
): DisposableHandle {
    if (parentJob == null) {
        return DisposableHandle {}
    }
    val disposed = AtomicBoolean(false)
    val watcher = CoroutineScope(parentJob + Dispatchers.Unconfined).launch(
        start = CoroutineStart.UNDISPATCHED,
    ) {
        try {
            awaitCancellation()
        } finally {
            if (disposed.compareAndSet(false, true)) {
                onCancel()
            }
        }
    }
    return DisposableHandle {
        disposed.set(true)
        watcher.cancel()
    }
}
