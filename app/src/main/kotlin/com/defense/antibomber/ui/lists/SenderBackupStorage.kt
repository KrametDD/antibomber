package com.defense.antibomber.ui.lists

import android.content.Context
import android.net.Uri
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.diagnostics.DiagnosticsErrorLog
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

sealed interface BackupReadResult {
    data class Success(val content: String) : BackupReadResult

    data object TooLarge : BackupReadResult

    data object BinaryOrUnsupported : BackupReadResult

    data object ReadError : BackupReadResult
}

interface SenderBackupIo {
    fun writeText(uri: Uri, content: String): Result<Unit>

    fun readText(uri: Uri): BackupReadResult
}

class AndroidSenderBackupIo(
    context: Context,
) : SenderBackupIo {
    private val appContext: Context = context.applicationContext ?: context

    override fun writeText(uri: Uri, content: String): Result<Unit> {
        return SenderBackupStorage.writeToUri(appContext, uri, content)
    }

    override fun readText(uri: Uri): BackupReadResult {
        return SenderBackupStorage.readFromUri(appContext, uri)
    }
}

object SenderBackupStorage {
    const val MAX_IMPORT_FILE_BYTES: Int = 2 * 1024 * 1024

    private const val LOG_TAG = "SenderBackupStorage"
    private const val JSON_FILE_PREFIX = "antibomber-senders-"
    private const val ALLOW_FILE_PREFIX = "antibomber-allow-"
    private const val BLOCK_FILE_PREFIX = "antibomber-block-"
    private const val JSON_EXTENSION = ".json"
    private const val TXT_EXTENSION = ".txt"
    private const val MIME_TYPE_JSON = "application/json"
    private const val MIME_TYPE_TEXT_PLAIN = "text/plain"
    private const val READ_BUFFER_SIZE = 8192
    private const val NULL_BYTE: Byte = 0

    private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyyMMdd-HHmmss", Locale.US)
        .withZone(ZoneOffset.UTC)

    fun suggestedFileName(
        format: SenderBackupFormat,
        listType: SenderListType,
        nowMillis: Long = System.currentTimeMillis(),
    ): String {
        val timestamp = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(nowMillis))
        return when (format) {
            SenderBackupFormat.JSON_ALL -> "$JSON_FILE_PREFIX$timestamp$JSON_EXTENSION"
            SenderBackupFormat.TXT_ACTIVE -> when (listType) {
                SenderListType.ALLOW -> "$ALLOW_FILE_PREFIX$timestamp$TXT_EXTENSION"
                SenderListType.BLOCK -> "$BLOCK_FILE_PREFIX$timestamp$TXT_EXTENSION"
            }
        }
    }

    fun mimeType(format: SenderBackupFormat): String {
        return when (format) {
            SenderBackupFormat.JSON_ALL -> MIME_TYPE_JSON
            SenderBackupFormat.TXT_ACTIVE -> MIME_TYPE_TEXT_PLAIN
        }
    }

    fun writeToUri(context: Context, uri: Uri, content: String): Result<Unit> {
        val appContext = context.applicationContext ?: context
        return try {
            val stream = appContext.contentResolver.openOutputStream(uri)
                ?: throw IOException("Unable to open output stream for URI")
            stream.use { output ->
                output.write(content.toByteArray(StandardCharsets.UTF_8))
                output.flush()
            }
            Result.success(Unit)
        } catch (e: IOException) {
            DiagnosticsErrorLog.record(LOG_TAG, e)
            Result.failure(e)
        } catch (e: SecurityException) {
            DiagnosticsErrorLog.record(LOG_TAG, e)
            Result.failure(e)
        } catch (e: IllegalArgumentException) {
            DiagnosticsErrorLog.record(LOG_TAG, e)
            Result.failure(e)
        }
    }

    fun readFromUri(
        context: Context,
        uri: Uri,
        maxBytes: Int = MAX_IMPORT_FILE_BYTES,
    ): BackupReadResult {
        val appContext = context.applicationContext ?: context
        val limit = maxBytes.coerceAtLeast(0)
        return try {
            val stream = appContext.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open input stream for URI")
            stream.use { input ->
                readStreamBounded(input = input, maxBytes = limit)
            }
        } catch (e: IOException) {
            DiagnosticsErrorLog.record(LOG_TAG, e)
            BackupReadResult.ReadError
        } catch (e: SecurityException) {
            DiagnosticsErrorLog.record(LOG_TAG, e)
            BackupReadResult.ReadError
        } catch (e: IllegalArgumentException) {
            DiagnosticsErrorLog.record(LOG_TAG, e)
            BackupReadResult.ReadError
        }
    }

    private fun readStreamBounded(
        input: InputStream,
        maxBytes: Int,
    ): BackupReadResult {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER_SIZE)
        var totalRead = 0

        while (true) {
            val maxToRead = minOf(buffer.size, (maxBytes - totalRead) + 1)
            val bytesRead = input.read(buffer, 0, maxToRead)
            if (bytesRead == -1) break
            if (bytesRead > maxBytes - totalRead) {
                return BackupReadResult.TooLarge
            }
            if (containsNullByte(buffer, bytesRead)) {
                return BackupReadResult.BinaryOrUnsupported
            }
            output.write(buffer, 0, bytesRead)
            totalRead += bytesRead
        }
        return BackupReadResult.Success(String(output.toByteArray(), StandardCharsets.UTF_8))
    }

    private fun containsNullByte(buffer: ByteArray, length: Int): Boolean {
        for (index in 0 until length) {
            if (buffer[index] == NULL_BYTE) {
                return true
            }
        }
        return false
    }
}
