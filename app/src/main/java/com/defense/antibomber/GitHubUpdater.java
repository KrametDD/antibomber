package com.defense.antibomber;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.defense.antibomber.diagnostics.DiagnosticsErrorLog;
import com.defense.antibomber.updater.GitHubReleaseClient;
import com.defense.antibomber.updater.GitHubUrlValidator;
import com.defense.antibomber.updater.ReleaseInfo;
import com.defense.antibomber.updater.UpdateErrorCode;
import com.defense.antibomber.updater.UpdateManager;
import com.defense.antibomber.updater.UpdateState;
import com.defense.antibomber.updater.UpdateStateObserver;

import org.fossify.messages.R;

import java.io.File;

public final class GitHubUpdater {
    static final int REQUEST_INSTALL_PERMISSION = 102;

    private UpdateStateObserver observer;
    private AlertDialog activeDialog;
    private AlertDialog progressDialog;
    private ProgressBar progressBar;
    private TextView progressStatusView;
    private UpdateState renderedDialogState;

    public GitHubUpdater() {
    }

    public static String getCurrentVersionName(Context context) {
        return UpdateManager.getCurrentVersionName(context);
    }

    public void checkForUpdates(Activity activity) {
        UpdateManager manager = attachIfNeeded(activity);
        if (manager != null) {
            manager.checkForUpdates();
        }
    }

    public void resumePendingInstall(Activity activity) {
        UpdateManager manager = attachIfNeeded(activity);
        if (manager != null) {
            manager.refreshPendingInstall();
        }
    }

    private UpdateManager attachIfNeeded(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        UpdateManager manager = UpdateManager.getInstance(activity);
        if (observer != null && observer.isAttachedTo(activity)) {
            return manager;
        }
        if (observer != null) {
            observer.detach();
        }
        observer = UpdateStateObserver.observe(
                activity,
                manager,
                this::renderState,
                this::dismissAllDialogs
        );
        return manager;
    }

    private void renderState(Activity activity, UpdateState state) {
        UpdateManager manager = UpdateManager.getInstance(activity);
        if (state instanceof UpdateState.Idle) {
            dismissAllDialogs();
        } else if (state instanceof UpdateState.Checking) {
            showCheckingDialog(activity, manager, state);
        } else if (state instanceof UpdateState.UpToDate) {
            dismissAllDialogs();
            String currentVersion = ((UpdateState.UpToDate) state).getCurrentVersion();
            Toast.makeText(
                    activity,
                    activity.getString(R.string.ab_update_up_to_date, currentVersion),
                    Toast.LENGTH_LONG
            ).show();
            manager.dismissState();
        } else if (state instanceof UpdateState.Available) {
            showAvailableDialog(activity, manager, (UpdateState.Available) state);
        } else if (state instanceof UpdateState.Downloading) {
            showOrUpdateProgressDialog(activity, manager, (UpdateState.Downloading) state);
        } else if (state instanceof UpdateState.Verifying) {
            showOrUpdateVerifyingDialog(activity, manager);
        } else if (state instanceof UpdateState.WaitingInstallPermission) {
            showInstallPermissionDialog(activity, manager, (UpdateState.WaitingInstallPermission) state);
        } else if (state instanceof UpdateState.ReadyToInstall) {
            dismissAllDialogs();
            UpdateState.ReadyToInstall ready = manager.consumeReadyToInstall();
            if (ready != null) {
                launchSystemInstaller(activity, ready.getApkFile());
            }
        } else if (state instanceof UpdateState.Error) {
            showErrorDialog(activity, manager, (UpdateState.Error) state);
        }
    }

    private void showCheckingDialog(Activity activity, UpdateManager manager, UpdateState state) {
        if (isShowingSameDialog(state)) {
            return;
        }
        dismissAllDialogs();
        activeDialog = new AlertDialog.Builder(activity)
                .setMessage(R.string.ab_update_checking)
                .setCancelable(false)
                .setNegativeButton(android.R.string.cancel, (d, w) -> manager.cancel())
                .create();
        renderedDialogState = state;
        activeDialog.show();
    }

    private void showAvailableDialog(Activity activity, UpdateManager manager, UpdateState.Available state) {
        if (isShowingSameDialog(state)) {
            return;
        }
        dismissAllDialogs();
        ReleaseInfo release = state.getRelease();
        String notes = release.getNotes().isEmpty()
                ? activity.getString(R.string.ab_update_no_notes)
                : release.getNotes();
        String sizeLabel = formatFileSize(activity, release.getSizeBytes());
        String body = activity.getString(
                R.string.ab_update_available_body,
                state.getCurrentVersion(),
                sizeLabel,
                notes
        );

        activeDialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.ab_update_available_title, release.getVersion()))
                .setMessage(body)
                .setNegativeButton(R.string.ab_update_later, (d, w) -> manager.dismissState())
                .setNeutralButton(R.string.ab_update_open_github, (d, w) -> {
                    openUrl(activity, release.getHtmlUrl());
                    manager.dismissState();
                })
                .setPositiveButton(R.string.ab_update_install_now, (d, w) -> manager.downloadAndVerify(release))
                .setOnCancelListener(d -> manager.dismissState())
                .create();
        renderedDialogState = state;
        activeDialog.show();
    }

    private void showOrUpdateProgressDialog(
            Activity activity,
            UpdateManager manager,
            UpdateState.Downloading state
    ) {
        ensureProgressDialog(activity, manager);
        if (state.isIndeterminate()) {
            progressBar.setIndeterminate(true);
            progressStatusView.setText(R.string.ab_update_downloading);
        } else {
            progressBar.setIndeterminate(false);
            progressBar.setProgress(state.getPercent());
            progressStatusView.setText(activity.getString(R.string.ab_update_downloading_pct, state.getPercent()));
        }
    }

    private void showOrUpdateVerifyingDialog(Activity activity, UpdateManager manager) {
        ensureProgressDialog(activity, manager);
        progressBar.setIndeterminate(true);
        progressStatusView.setText(R.string.ab_update_verifying);
    }

    private void ensureProgressDialog(Activity activity, UpdateManager manager) {
        dismissActiveDialog();
        if (progressDialog != null && progressDialog.isShowing()) {
            return;
        }
        float density = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * density);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad, pad, pad);

        progressStatusView = new TextView(activity);
        progressStatusView.setText(R.string.ab_update_downloading);
        container.addView(progressStatusView);

        progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setMax(100);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        barParams.topMargin = Math.round(12 * density);
        container.addView(progressBar, barParams);

        progressDialog = new AlertDialog.Builder(activity)
                .setView(container)
                .setCancelable(false)
                .setNegativeButton(android.R.string.cancel, (d, w) -> manager.cancel())
                .create();
        progressDialog.show();
    }

    private void showInstallPermissionDialog(
            Activity activity,
            UpdateManager manager,
            UpdateState.WaitingInstallPermission state
    ) {
        if (isShowingSameDialog(state)) {
            return;
        }
        dismissAllDialogs();
        activeDialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.ab_update_permission_title)
                .setMessage(R.string.ab_update_permission_message)
                .setNegativeButton(android.R.string.cancel, (d, w) -> manager.dismissState())
                .setPositiveButton(R.string.ab_update_open_settings, (d, w) -> openInstallPermissionSettings(activity))
                .setOnCancelListener(d -> manager.dismissState())
                .create();
        renderedDialogState = state;
        activeDialog.show();
    }

    private void showErrorDialog(Activity activity, UpdateManager manager, UpdateState.Error error) {
        if (isShowingSameDialog(error)) {
            return;
        }
        dismissAllDialogs();
        String message = resolveErrorMessage(activity, error);
        activeDialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.ab_update_error_title)
                .setMessage(message)
                .setNegativeButton(android.R.string.ok, (d, w) -> manager.dismissState())
                .setNeutralButton(R.string.ab_update_open_github, (d, w) -> {
                    openUrl(activity, error.getFallbackUrl());
                    manager.dismissState();
                })
                .setOnCancelListener(d -> manager.dismissState())
                .create();
        renderedDialogState = error;
        activeDialog.show();
    }

    private boolean isShowingSameDialog(UpdateState state) {
        return activeDialog != null && activeDialog.isShowing() && state.equals(renderedDialogState);
    }

    private void dismissActiveDialog() {
        dismissQuietly(activeDialog);
        activeDialog = null;
        renderedDialogState = null;
    }

    private void dismissAllDialogs() {
        dismissActiveDialog();
        dismissQuietly(progressDialog);
        progressDialog = null;
        progressBar = null;
        progressStatusView = null;
    }

    private static String resolveErrorMessage(Activity activity, UpdateState.Error error) {
        UpdateErrorCode code = error.getCode();
        if (code == UpdateErrorCode.NO_RELEASES) {
            return activity.getString(R.string.ab_update_no_releases);
        }
        if (code == UpdateErrorCode.NO_APK) {
            return activity.getString(R.string.ab_update_no_apk);
        }
        if (code == UpdateErrorCode.CHECKSUM_MISSING) {
            return activity.getString(R.string.ab_update_checksum_missing);
        }
        if (code == UpdateErrorCode.CHECKSUM_MISMATCH) {
            return activity.getString(R.string.ab_update_checksum_mismatch);
        }
        if (code == UpdateErrorCode.INSTALL_FAILED) {
            return activity.getString(R.string.ab_update_installer_failed);
        }
        String details = error.getMessage().isEmpty() ? code.name() : error.getMessage();
        return activity.getString(R.string.ab_update_network_error, details);
    }

    private static String formatFileSize(Activity activity, long sizeBytes) {
        if (sizeBytes <= 0L) {
            return "—";
        }
        return Formatter.formatShortFileSize(activity, sizeBytes);
    }

    private static void openInstallPermissionSettings(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        try {
            Intent permIntent = new Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())
            );
            activity.startActivityForResult(permIntent, REQUEST_INSTALL_PERMISSION);
        } catch (ActivityNotFoundException e) {
            DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e);
            Toast.makeText(activity, R.string.ab_update_installer_failed, Toast.LENGTH_LONG).show();
        }
    }

    private static void launchSystemInstaller(Activity activity, File apkFile) {
        try {
            Intent installIntent = UpdateManager.createInstallIntent(activity, apkFile);
            activity.startActivity(installIntent);
        } catch (ActivityNotFoundException | IllegalArgumentException | SecurityException e) {
            DiagnosticsErrorLog.record(UpdateManager.LOG_TAG, e);
            Toast.makeText(activity, R.string.ab_update_installer_failed, Toast.LENGTH_LONG).show();
        }
    }

    private static void openUrl(Activity activity, String url) {
        String target = GitHubUrlValidator.INSTANCE.isTrustedUrl(url)
                ? url
                : GitHubReleaseClient.RELEASES_PAGE_URL;
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(target)));
        } catch (ActivityNotFoundException ignored) { }
    }

    private static void dismissQuietly(AlertDialog dialog) {
        try {
            if (dialog != null && dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (IllegalArgumentException ignored) { }
    }
}
