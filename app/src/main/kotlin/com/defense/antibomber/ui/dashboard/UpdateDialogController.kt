package com.defense.antibomber.ui.dashboard

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import com.defense.antibomber.diagnostics.DiagnosticsErrorLog
import com.defense.antibomber.updater.GitHubReleaseClient
import com.defense.antibomber.updater.GitHubUrlValidator
import com.defense.antibomber.updater.ReleaseInfo
import com.defense.antibomber.updater.UpdateErrorCode
import com.defense.antibomber.updater.UpdateManager
import com.defense.antibomber.updater.UpdateState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.fossify.messages.R
import org.fossify.messages.databinding.AntibomberUpdateProgressBinding

class UpdateDialogController(
    private val activity: FragmentActivity,
    private val onDownload: (ReleaseInfo) -> Unit,
    private val onCancel: () -> Unit,
    private val onDismissState: () -> Unit,
    private val onConsumeReadyToInstall: () -> UpdateState.ReadyToInstall?,
    private val onRequestInstallPermission: (Intent) -> Unit,
    private val onShowMessage: (String) -> Unit = { message ->
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    },
) {
    private var activeDialog: AlertDialog? = null
    private var renderedDialogState: UpdateState? = null
    private var progressDialog: AlertDialog? = null
    private var progressBinding: AntibomberUpdateProgressBinding? = null
    private var renderedProgressState: UpdateState? = null

    fun render(state: UpdateState) {
        if (activity.isFinishing || activity.isDestroyed) {
            dismissAll()
            return
        }
        when (state) {
            UpdateState.Idle -> dismissAll()
            UpdateState.Checking,
            is UpdateState.Downloading,
            is UpdateState.Verifying,
            -> showProgressState(state)
            is UpdateState.UpToDate -> {
                dismissAll()
                onShowMessage(activity.getString(R.string.ab_update_up_to_date, state.currentVersion))
                onDismissState()
            }
            is UpdateState.Available -> showAvailable(state)
            is UpdateState.WaitingInstallPermission -> showWaitingInstallPermission(state)
            is UpdateState.ReadyToInstall -> handleReadyToInstall()
            is UpdateState.Error -> showError(state)
        }
    }

    fun dismissAll() {
        val currentActive = activeDialog
        activeDialog = null
        renderedDialogState = null
        dismissQuietly(currentActive)

        val currentProgress = progressDialog
        progressDialog = null
        progressBinding = null
        renderedProgressState = null
        dismissQuietly(currentProgress)
    }

    private fun showProgressState(state: UpdateState) {
        if (progressDialog?.isShowing == true && renderedProgressState == state) {
            return
        }
        val currentActive = activeDialog
        activeDialog = null
        renderedDialogState = null
        dismissQuietly(currentActive)

        val dialog: AlertDialog
        val binding: AntibomberUpdateProgressBinding
        val existingDialog = progressDialog
        val existingBinding = progressBinding
        if (existingDialog != null && existingDialog.isShowing && existingBinding != null) {
            dialog = existingDialog
            binding = existingBinding
        } else {
            dismissQuietly(existingDialog)
            binding = AntibomberUpdateProgressBinding.inflate(LayoutInflater.from(activity))
            dialog = MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ab_update_checking_title)
                .setView(binding.root)
                .setCancelable(false)
                .setNegativeButton(R.string.ab_update_cancel) { _, _ -> onCancel() }
                .create()
            dialog.setCanceledOnTouchOutside(false)
            dialog.setOnDismissListener { dismissed ->
                if (progressDialog === dismissed) {
                    progressDialog = null
                    progressBinding = null
                    renderedProgressState = null
                }
            }
            progressDialog = dialog
            progressBinding = binding
            dialog.show()
        }

        val (title, statusText, percent) = when (state) {
            UpdateState.Checking -> Triple(
                activity.getString(R.string.ab_update_checking_title),
                activity.getString(R.string.ab_update_checking),
                null,
            )
            is UpdateState.Downloading -> {
                val titleText = activity.getString(R.string.ab_update_available_title, state.release.version)
                if (state.isIndeterminate) {
                    Triple(titleText, activity.getString(R.string.ab_update_downloading), null)
                } else {
                    val clamped = state.percent.coerceIn(0, MAX_PROGRESS)
                    Triple(titleText, activity.getString(R.string.ab_update_downloading_pct, clamped), clamped)
                }
            }
            is UpdateState.Verifying -> Triple(
                activity.getString(R.string.ab_update_available_title, state.release.version),
                activity.getString(R.string.ab_update_verifying),
                null,
            )
            else -> return
        }
        dialog.setTitle(title)
        binding.updateProgressStatus.text = statusText
        applyProgressIndicator(binding.updateProgressIndicator, percent)
        renderedProgressState = state
    }

    private fun applyProgressIndicator(indicator: LinearProgressIndicator, percent: Int?) {
        indicator.max = MAX_PROGRESS
        if (percent == null) {
            if (!indicator.isIndeterminate) {
                val prevVisibility = indicator.visibility
                indicator.visibility = View.INVISIBLE
                indicator.isIndeterminate = true
                indicator.visibility = prevVisibility
            }
        } else {
            if (indicator.isIndeterminate) {
                indicator.isIndeterminate = false
            }
            indicator.progress = percent.coerceIn(0, MAX_PROGRESS)
        }
    }

    private fun showAvailable(state: UpdateState.Available) {
        if (activeDialog?.isShowing == true && renderedDialogState == state) {
            return
        }
        dismissAll()
        val release = state.release
        val notes = release.notes.trim().ifEmpty { activity.getString(R.string.ab_update_no_notes) }
        val sizeLabel = formatFileSize(activity, release.sizeBytes)
        val body = activity.getString(
            R.string.ab_update_available_body,
            state.currentVersion,
            sizeLabel,
            notes,
        )
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.ab_update_available_title, release.version))
            .setMessage(body)
            .setPositiveButton(R.string.ab_update_install_now) { _, _ -> onDownload(release) }
            .setNeutralButton(R.string.ab_update_open_github) { _, _ ->
                openTrustedUrl(release.htmlUrl)
                onDismissState()
            }
            .setNegativeButton(R.string.ab_update_later) { _, _ -> onDismissState() }
            .setOnCancelListener { onDismissState() }
            .create()
        dialog.setOnDismissListener { dismissed ->
            if (activeDialog === dismissed) {
                activeDialog = null
                renderedDialogState = null
            }
        }
        activeDialog = dialog
        renderedDialogState = state
        dialog.show()
    }

    private fun showWaitingInstallPermission(state: UpdateState.WaitingInstallPermission) {
        if (activeDialog?.isShowing == true && renderedDialogState == state) {
            return
        }
        dismissAll()
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ab_update_permission_title)
            .setMessage(R.string.ab_update_permission_message)
            .setPositiveButton(R.string.ab_update_open_settings) { _, _ ->
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("$PACKAGE_URI_SCHEME${activity.packageName}"),
                )
                try {
                    onRequestInstallPermission(permIntent)
                } catch (e: ActivityNotFoundException) {
                    DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e)
                    onShowMessage(activity.getString(R.string.ab_update_installer_failed))
                } catch (e: SecurityException) {
                    DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e)
                    onShowMessage(activity.getString(R.string.ab_update_installer_failed))
                }
            }
            .setNegativeButton(R.string.ab_update_cancel) { _, _ -> onDismissState() }
            .setOnCancelListener { onDismissState() }
            .create()
        dialog.setOnDismissListener { dismissed ->
            if (activeDialog === dismissed) {
                activeDialog = null
                renderedDialogState = null
            }
        }
        activeDialog = dialog
        renderedDialogState = state
        dialog.show()
    }

    private fun handleReadyToInstall() {
        dismissAll()
        val ready = onConsumeReadyToInstall() ?: return
        try {
            val installIntent = UpdateManager.createInstallIntent(activity, ready.apkFile)
            activity.startActivity(installIntent)
        } catch (e: ActivityNotFoundException) {
            DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e)
            onShowMessage(activity.getString(R.string.ab_update_installer_failed))
        } catch (e: IllegalArgumentException) {
            DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e)
            onShowMessage(activity.getString(R.string.ab_update_installer_failed))
        } catch (e: SecurityException) {
            DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e)
            onShowMessage(activity.getString(R.string.ab_update_installer_failed))
        }
    }

    private fun showError(state: UpdateState.Error) {
        if (activeDialog?.isShowing == true && renderedDialogState == state) {
            return
        }
        dismissAll()
        val message = resolveErrorMessage(activity, state)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ab_update_error_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> onDismissState() }
            .setNeutralButton(R.string.ab_update_open_github) { _, _ ->
                openTrustedUrl(state.fallbackUrl)
                onDismissState()
            }
            .setOnCancelListener { onDismissState() }
            .create()
        dialog.setOnDismissListener { dismissed ->
            if (activeDialog === dismissed) {
                activeDialog = null
                renderedDialogState = null
            }
        }
        activeDialog = dialog
        renderedDialogState = state
        dialog.show()
    }

    private fun openTrustedUrl(url: String?) {
        val target = if (GitHubUrlValidator.isTrustedUrl(url)) {
            url.orEmpty()
        } else {
            GitHubReleaseClient.RELEASES_PAGE_URL
        }
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
        } catch (e: ActivityNotFoundException) {
            DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e)
        } catch (e: SecurityException) {
            DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e)
        }
    }

    private fun dismissQuietly(dialog: AlertDialog?) {
        if (dialog == null || !dialog.isShowing) return
        try {
            dialog.dismiss()
        } catch (_: IllegalArgumentException) {
            // Window may already be detached during activity teardown.
        } catch (_: IllegalStateException) {
            // Dialog may already be dismissed.
        }
    }

    companion object {
        private const val MAX_PROGRESS = 100
        private const val PACKAGE_URI_SCHEME = "package:"

        fun formatFileSize(context: Context, sizeBytes: Long): String {
            return if (sizeBytes <= 0L) {
                context.getString(R.string.ab_update_size_unknown)
            } else {
                Formatter.formatShortFileSize(context, sizeBytes)
            }
        }

        fun resolveErrorMessage(context: Context, error: UpdateState.Error): String = when (error.code) {
            UpdateErrorCode.NO_RELEASES -> context.getString(R.string.ab_update_no_releases)
            UpdateErrorCode.NO_APK -> context.getString(R.string.ab_update_no_apk)
            UpdateErrorCode.CHECKSUM_MISSING -> context.getString(R.string.ab_update_checksum_missing)
            UpdateErrorCode.CHECKSUM_MISMATCH -> context.getString(R.string.ab_update_checksum_mismatch)
            UpdateErrorCode.RATE_LIMITED -> context.getString(R.string.ab_update_rate_limited)
            UpdateErrorCode.UNTRUSTED_URL -> context.getString(R.string.ab_update_untrusted_url)
            UpdateErrorCode.SIZE_LIMIT_EXCEEDED -> context.getString(R.string.ab_update_size_limit_exceeded)
            UpdateErrorCode.INSTALL_FAILED -> context.getString(R.string.ab_update_installer_failed)
            UpdateErrorCode.NETWORK,
            UpdateErrorCode.UNKNOWN,
            -> {
                val details = error.message.ifBlank { error.code.name }
                context.getString(R.string.ab_update_network_error, details)
            }
        }
    }
}
