package com.defense.antibomber.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

object DiagnosticsExporter {
    private const val LOG_TAG = "DiagnosticsExporter"
    private const val FILE_PREFIX = "antibomber-diagnostics-"
    private const val FILE_EXTENSION = ".txt"
    private const val MIME_TYPE_TEXT_PLAIN = "text/plain"

    private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyyMMdd-HHmmss", Locale.US)
        .withZone(ZoneOffset.UTC)

    @JvmStatic
    @JvmOverloads
    fun suggestedFileName(nowMillis: Long = System.currentTimeMillis()): String {
        val timestamp = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(nowMillis))
        return "$FILE_PREFIX$timestamp$FILE_EXTENSION"
    }

    @JvmStatic
    fun writeToUri(context: Context, uri: Uri, report: String): Result<Unit> {
        val appContext = context.applicationContext ?: context
        return try {
            val stream = appContext.contentResolver.openOutputStream(uri)
                ?: throw IOException("Unable to open output stream for URI")
            stream.use { output ->
                output.write(report.toByteArray(StandardCharsets.UTF_8))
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

    @JvmStatic
    @JvmOverloads
    fun createShareIntent(report: String, chooserTitle: String? = null): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = MIME_TYPE_TEXT_PLAIN
            putExtra(Intent.EXTRA_TEXT, report)
        }
        return if (chooserTitle != null) {
            Intent.createChooser(sendIntent, chooserTitle)
        } else {
            sendIntent
        }
    }
}
