package com.defense.antibomber.ui.dashboard

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.defense.antibomber.diagnostics.DiagnosticsCollector
import com.defense.antibomber.diagnostics.DiagnosticsErrorLog
import com.defense.antibomber.diagnostics.DiagnosticsExporter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fossify.messages.R

class DiagnosticsUiController(
    private val activity: FragmentActivity,
    private val onLaunchSaveFile: (suggestedFileName: String) -> Unit = {},
    private val onShowMessage: (String) -> Unit = { message ->
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val reportCollector: (Context) -> String = DiagnosticsCollector::collectTextReport,
    private val reportWriter: (Context, Uri, String) -> Result<Unit> = DiagnosticsExporter::writeToUri,
    private val fileNameProvider: () -> String = { DiagnosticsExporter.suggestedFileName() },
) {
    private var exportDialog: AlertDialog? = null
    private var shareJob: Job? = null
    private var saveJob: Job? = null

    fun showExportOptions(
        onSaveFile: (suggestedFileName: String) -> Unit = onLaunchSaveFile,
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            dismiss()
            return
        }
        if (exportDialog?.isShowing == true) {
            return
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ab_diagnostics_title)
            .setMessage(R.string.ab_diagnostics_privacy_note)
            .setPositiveButton(R.string.ab_diagnostics_share) { _, _ -> shareReport() }
            .setNeutralButton(R.string.ab_diagnostics_save_file) { _, _ -> onSaveFile(fileNameProvider()) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { dismissed ->
            if (exportDialog === dismissed) {
                exportDialog = null
            }
        }
        exportDialog = dialog
        dialog.show()
    }

    fun writeReportToUri(
        uri: Uri,
        onResult: ((Result<Unit>) -> Unit)? = null,
    ) {
        val appContext = activity.applicationContext
        saveJob?.cancel()
        saveJob = activity.lifecycleScope.launch {
            val result = writeReportToUriSuspend(appContext, uri)
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (onResult != null) {
                onResult(result)
            } else {
                val messageRes = if (result.isSuccess) {
                    R.string.ab_diagnostics_saved
                } else {
                    R.string.ab_diagnostics_save_failed
                }
                onShowMessage(activity.getString(messageRes))
            }
        }
    }

    suspend fun writeReportToUriSuspend(uri: Uri): Result<Unit> {
        return writeReportToUriSuspend(activity.applicationContext, uri)
    }

    fun dismiss() {
        shareJob?.cancel()
        shareJob = null
        val current = exportDialog
        exportDialog = null
        if (current != null && current.isShowing) {
            try {
                current.dismiss()
            } catch (_: IllegalArgumentException) {
                // Window may already be detached during activity teardown.
            } catch (_: IllegalStateException) {
                // Dialog may already be dismissed.
            }
        }
    }

    private fun shareReport() {
        val appContext = activity.applicationContext
        shareJob?.cancel()
        shareJob = activity.lifecycleScope.launch {
            val report = withContext(ioDispatcher) {
                reportCollector(appContext)
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val chooserTitle = activity.getString(R.string.ab_diagnostics_share)
            val shareIntent = DiagnosticsExporter.createShareIntent(report, chooserTitle)
            try {
                activity.startActivity(shareIntent)
            } catch (e: ActivityNotFoundException) {
                DiagnosticsErrorLog.record(LOG_TAG, e)
                onShowMessage(activity.getString(R.string.ab_diagnostics_share_failed))
            } catch (e: SecurityException) {
                DiagnosticsErrorLog.record(LOG_TAG, e)
                onShowMessage(activity.getString(R.string.ab_diagnostics_share_failed))
            }
        }
    }

    private suspend fun writeReportToUriSuspend(appContext: Context, uri: Uri): Result<Unit> {
        return withContext(ioDispatcher) {
            val report = reportCollector(appContext)
            reportWriter(appContext, uri, report)
        }
    }

    companion object {
        private const val LOG_TAG = "DiagnosticsUiController"
    }
}
