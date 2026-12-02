package com.defense.antibomber;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.fossify.messages.R;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class GitHubUpdater {
    static final int REQUEST_INSTALL_PERMISSION = 102;

    private static final String RELEASES_API_URL =
            "https://api.github.com/repos/KrametDD/antibomber/releases/latest";
    private static final String RELEASES_PAGE_URL =
            "https://github.com/KrametDD/antibomber/releases";
    private static final String USER_AGENT = "AntiBomber-Android";
    private static final String UPDATES_DIR = "updates";
    private static final String UPDATE_APK_NAME = "antibomber-update.apk";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final int MAX_REDIRECTS = 5;
    private static final long MAX_APK_BYTES = 128L * 1024L * 1024L;
    private static final int MAX_TEXT_BYTES = 256 * 1024;
    private static final Pattern SHA256_PATTERN = Pattern.compile("\\b([0-9a-fA-F]{64})\\b");

    private final AtomicBoolean busy = new AtomicBoolean(false);
    private File pendingInstallFile;
    private boolean waitingInstallPermission;

    public static String getCurrentVersionName(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (info.versionName != null && !info.versionName.trim().isEmpty()) {
                return info.versionName.trim();
            }
        } catch (PackageManager.NameNotFoundException ignored) { }
        return "2.8";
    }

    public void checkForUpdates(Activity activity) {
        if (!busy.compareAndSet(false, true)) return;

        WeakReference<Activity> activityRef = new WeakReference<>(activity);
        String currentVersion = getCurrentVersionName(activity);
        AlertDialog checkingDialog = new AlertDialog.Builder(activity)
                .setMessage(R.string.ab_update_checking)
                .setCancelable(false)
                .create();
        checkingDialog.show();

        new Thread(() -> {
            try {
                ReleaseInfo release = fetchLatestRelease();
                runOnUi(activityRef, ui -> {
                    dismissQuietly(checkingDialog);
                    busy.set(false);
                    if (release == null) {
                        Toast.makeText(ui, R.string.ab_update_no_releases, Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (compareVersions(release.version, currentVersion) <= 0) {
                        Toast.makeText(
                                ui,
                                ui.getString(R.string.ab_update_up_to_date, currentVersion),
                                Toast.LENGTH_LONG
                        ).show();
                        return;
                    }
                    if (release.apkUrl == null) {
                        showErrorWithGitHub(ui, ui.getString(R.string.ab_update_no_apk), release.htmlUrl);
                        return;
                    }
                    showUpdateAvailableDialog(ui, currentVersion, release);
                });
            } catch (Exception e) {
                String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                runOnUi(activityRef, ui -> {
                    dismissQuietly(checkingDialog);
                    busy.set(false);
                    showErrorWithGitHub(
                            ui,
                            ui.getString(R.string.ab_update_network_error, message),
                            RELEASES_PAGE_URL
                    );
                });
            }
        }, "github-update-check").start();
    }

    public void resumePendingInstall(Activity activity) {
        if (!waitingInstallPermission || pendingInstallFile == null || !pendingInstallFile.exists()) {
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || activity.getPackageManager().canRequestPackageInstalls()) {
            waitingInstallPermission = false;
            File apk = pendingInstallFile;
            pendingInstallFile = null;
            launchSystemInstaller(activity, apk);
        }
    }

    private void showUpdateAvailableDialog(Activity activity, String currentVersion, ReleaseInfo release) {
        String notes = release.notes.isEmpty()
                ? activity.getString(R.string.ab_update_no_notes)
                : release.notes;
        String sizeLabel = formatMegabytes(release.sizeBytes);
        String body = activity.getString(
                R.string.ab_update_available_body,
                currentVersion,
                sizeLabel,
                notes
        );

        new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.ab_update_available_title, release.version))
                .setMessage(body)
                .setNegativeButton(R.string.ab_update_later, null)
                .setNeutralButton(R.string.ab_update_open_github, (d, w) -> openUrl(activity, release.htmlUrl))
                .setPositiveButton(R.string.ab_update_install_now, (d, w) -> downloadAndInstall(activity, release))
                .show();
    }

    private void downloadAndInstall(Activity activity, ReleaseInfo release) {
        if (!busy.compareAndSet(false, true)) return;
        WeakReference<Activity> activityRef = new WeakReference<>(activity);

        float density = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * density);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad, pad, pad);

        TextView statusView = new TextView(activity);
        statusView.setText(R.string.ab_update_downloading);
        container.addView(statusView);

        ProgressBar progressBar = new ProgressBar(
                activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setMax(100);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barParams.topMargin = Math.round(12 * density);
        container.addView(progressBar, barParams);

        AlertDialog progressDialog = new AlertDialog.Builder(activity)
                .setView(container)
                .setCancelable(false)
                .create();
        progressDialog.show();

        Context appContext = activity.getApplicationContext();
        new Thread(() -> {
            try {
                String expectedSha256 = release.sha256;
                if (expectedSha256 == null && release.sha256AssetUrl != null) {
                    expectedSha256 = fetchExpectedSha256(release.sha256AssetUrl);
                }
                if (expectedSha256 == null) {
                    throw new UpdateException(appContext.getString(R.string.ab_update_checksum_missing));
                }

                File apkFile = downloadApkWithSha256(appContext, release.apkUrl, expectedSha256,
                        percent -> runOnUi(activityRef, ui -> {
                            if (percent >= 0) {
                                progressBar.setIndeterminate(false);
                                progressBar.setProgress(percent);
                                statusView.setText(ui.getString(R.string.ab_update_downloading_pct, percent));
                            } else {
                                progressBar.setIndeterminate(true);
                                statusView.setText(R.string.ab_update_verifying);
                            }
                        }));

                runOnUi(activityRef, ui -> {
                    dismissQuietly(progressDialog);
                    busy.set(false);
                    triggerInstall(ui, apkFile);
                });
            } catch (Exception e) {
                String errorText = e instanceof UpdateException
                        ? e.getMessage()
                        : appContext.getString(R.string.ab_update_network_error,
                                e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                runOnUi(activityRef, ui -> {
                    dismissQuietly(progressDialog);
                    busy.set(false);
                    showErrorWithGitHub(ui, errorText, release.htmlUrl);
                });
            }
        }, "github-update-download").start();
    }

    private void triggerInstall(Activity activity, File apkFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallFile = apkFile;
            waitingInstallPermission = true;
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.ab_update_permission_title)
                    .setMessage(R.string.ab_update_permission_message)
                    .setNegativeButton(android.R.string.cancel, (d, w) -> {
                        waitingInstallPermission = false;
                        pendingInstallFile = null;
                    })
                    .setPositiveButton(R.string.ab_update_open_settings, (d, w) -> {
                        try {
                            Intent permIntent = new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName())
                            );
                            activity.startActivityForResult(permIntent, REQUEST_INSTALL_PERMISSION);
                        } catch (ActivityNotFoundException e) {
                            Toast.makeText(activity, R.string.ab_update_installer_failed, Toast.LENGTH_LONG).show();
                        }
                    })
                    .show();
            return;
        }
        launchSystemInstaller(activity, apkFile);
    }

    private void launchSystemInstaller(Activity activity, File apkFile) {
        try {
            Uri apkUri = FileProvider.getUriForFile(
                    activity,
                    activity.getPackageName() + ".provider",
                    apkFile
            );
            Intent installIntent = new Intent(Intent.ACTION_VIEW);
            installIntent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            installIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(installIntent);
        } catch (Exception e) {
            Toast.makeText(activity, R.string.ab_update_installer_failed, Toast.LENGTH_LONG).show();
        }
    }

    private ReleaseInfo fetchLatestRelease() throws Exception {
        HttpURLConnection conn = openValidatedConnection(RELEASES_API_URL, "application/vnd.github+json");
        try {
            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                return null;
            }
            if (status < 200 || status >= 300) {
                throw new IOException("HTTP " + status);
            }
            String body = readText(conn.getInputStream());
            JSONObject json = new JSONObject(body);
            String tag = json.optString("tag_name", "").trim();
            String version = normalizeVersion(tag);
            if (version.isEmpty()) {
                return null;
            }
            String htmlUrl = json.optString("html_url", RELEASES_PAGE_URL);
            if (!isTrustedGitHubUrl(htmlUrl)) {
                htmlUrl = RELEASES_PAGE_URL;
            }
            String notes = json.optString("body", "").trim();

            JSONArray assets = json.optJSONArray("assets");
            String apkUrl = null;
            String apkName = null;
            long apkSize = 0L;
            String digestSha256 = null;

            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) continue;
                    String name = asset.optString("name", "");
                    String url = asset.optString("browser_download_url", "");
                    if (!name.toLowerCase(Locale.ROOT).endsWith(".apk") || !isTrustedGitHubUrl(url)) {
                        continue;
                    }
                    boolean isPreferredFoss = name.toLowerCase(Locale.ROOT).contains("foss");
                    if (apkUrl == null || isPreferredFoss) {
                        apkUrl = url;
                        apkName = name;
                        apkSize = asset.optLong("size", 0L);
                        digestSha256 = extractSha256FromDigest(asset.optString("digest", ""));
                        if (isPreferredFoss) break;
                    }
                }
            }

            String shaAssetUrl = null;
            if (assets != null && apkName != null && digestSha256 == null) {
                String expectedSidecar = (apkName + ".sha256").toLowerCase(Locale.ROOT);
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) continue;
                    String name = asset.optString("name", "").toLowerCase(Locale.ROOT);
                    String url = asset.optString("browser_download_url", "");
                    if ((name.equals(expectedSidecar) || name.endsWith(".sha256")) && isTrustedGitHubUrl(url)) {
                        shaAssetUrl = url;
                        break;
                    }
                }
            }

            return new ReleaseInfo(version, htmlUrl, notes, apkUrl, apkSize, digestSha256, shaAssetUrl);
        } finally {
            conn.disconnect();
        }
    }

    private String fetchExpectedSha256(String shaUrl) throws IOException {
        HttpURLConnection conn = openValidatedConnection(shaUrl, "text/plain");
        try {
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("HTTP " + status);
            }
            String text = readText(conn.getInputStream());
            Matcher matcher = SHA256_PATTERN.matcher(text);
            return matcher.find() ? matcher.group(1).toLowerCase(Locale.ROOT) : null;
        } finally {
            conn.disconnect();
        }
    }

    private File downloadApkWithSha256(Context context, String apkUrl, String expectedSha256,
                                       ProgressCallback callback) throws Exception {
        File updatesDir = new File(context.getCacheDir(), UPDATES_DIR);
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            throw new IOException("Cannot create updates dir");
        }
        File[] oldFiles = updatesDir.listFiles();
        if (oldFiles != null) {
            for (File file : oldFiles) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }

        File partFile = new File(updatesDir, UPDATE_APK_NAME + ".part");
        File targetFile = new File(updatesDir, UPDATE_APK_NAME);

        HttpURLConnection conn = openValidatedConnection(apkUrl, "application/octet-stream");
        try {
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("HTTP " + status);
            }
            long totalBytes = conn.getContentLengthLong();
            if (totalBytes > MAX_APK_BYTES) {
                throw new IOException("APK exceeds size limit");
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16 * 1024];
            long downloaded = 0L;
            int lastPct = -1;

            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 FileOutputStream out = new FileOutputStream(partFile)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    downloaded += read;
                    if (downloaded > MAX_APK_BYTES) {
                        throw new IOException("APK exceeds size limit");
                    }
                    out.write(buffer, 0, read);
                    digest.update(buffer, 0, read);
                    if (totalBytes > 0) {
                        int pct = (int) Math.min(100, (downloaded * 100L) / totalBytes);
                        if (pct != lastPct) {
                            lastPct = pct;
                            callback.onProgress(pct);
                        }
                    }
                }
                out.flush();
            }

            callback.onProgress(-1);
            String actualSha256 = toHex(digest.digest());
            if (!expectedSha256.equalsIgnoreCase(actualSha256)) {
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
                throw new UpdateException(context.getString(R.string.ab_update_checksum_mismatch));
            }
            if (!partFile.renameTo(targetFile)) {
                throw new IOException("Cannot finalize downloaded APK");
            }
            return targetFile;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection openValidatedConnection(String startUrl, String accept) throws IOException {
        String currentUrl = startUrl;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            if (!isTrustedGitHubUrl(currentUrl)) {
                throw new IOException("Untrusted host");
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(currentUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            if (accept != null) {
                conn.setRequestProperty("Accept", accept);
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("Empty redirect location");
                }
                currentUrl = URI.create(currentUrl).resolve(location.trim()).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    static boolean isTrustedGitHubUrl(String urlString) {
        if (urlString == null || urlString.trim().isEmpty()) return false;
        try {
            URI uri = URI.create(urlString.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost();
            if (host == null) return false;
            String lower = host.toLowerCase(Locale.ROOT);
            return "github.com".equals(lower)
                    || "api.github.com".equals(lower)
                    || lower.endsWith(".githubusercontent.com");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static int compareVersions(String latestRaw, String currentRaw) {
        String latest = normalizeVersion(latestRaw);
        String current = normalizeVersion(currentRaw);
        if (latest.equals(current)) return 0;

        String[] a = latest.split("\\.");
        String[] b = current.split("\\.");
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int va = i < a.length ? parseIntSafe(a[i]) : 0;
            int vb = i < b.length ? parseIntSafe(b[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return latest.compareTo(current);
    }

    private static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim();
        if (cleaned.startsWith("v") || cleaned.startsWith("V")) {
            cleaned = cleaned.substring(1);
        }
        int dash = cleaned.indexOf('-');
        if (dash >= 0) {
            cleaned = cleaned.substring(0, dash);
        }
        return cleaned.trim();
    }

    private static int parseIntSafe(String part) {
        String digits = part.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0;
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String extractSha256FromDigest(String digest) {
        if (digest == null) return null;
        String trimmed = digest.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("sha256:")) {
            trimmed = trimmed.substring("sha256:".length()).trim();
        }
        return SHA256_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

    private static String readText(InputStream stream) throws IOException {
        try (InputStream in = new BufferedInputStream(stream);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > MAX_TEXT_BYTES) {
                    throw new IOException("Response too large");
                }
                out.write(buf, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xFF;
            if (v < 0x10) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    private static String formatMegabytes(long bytes) {
        if (bytes <= 0L) return "—";
        return String.format(Locale.US, "%.1f МБ", bytes / (1024.0 * 1024.0));
    }

    private static void showErrorWithGitHub(Activity activity, String message, String releaseUrl) {
        new AlertDialog.Builder(activity)
                .setTitle(R.string.ab_update_error_title)
                .setMessage(message)
                .setNegativeButton(android.R.string.ok, null)
                .setNeutralButton(R.string.ab_update_open_github, (d, w) -> openUrl(activity, releaseUrl))
                .show();
    }

    private static void openUrl(Activity activity, String url) {
        String target = isTrustedGitHubUrl(url) ? url : RELEASES_PAGE_URL;
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(target)));
        } catch (ActivityNotFoundException ignored) { }
    }

    private static void runOnUi(WeakReference<Activity> ref, UiTask task) {
        Activity activity = ref.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(() -> {
            Activity ui = ref.get();
            if (ui != null && !ui.isFinishing() && !ui.isDestroyed()) {
                task.run(ui);
            }
        });
    }

    private static void dismissQuietly(AlertDialog dialog) {
        try {
            if (dialog != null && dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (IllegalArgumentException ignored) { }
    }

    private interface UiTask {
        void run(Activity activity);
    }

    private interface ProgressCallback {
        void onProgress(int percent);
    }

    private static final class ReleaseInfo {
        final String version;
        final String htmlUrl;
        final String notes;
        final String apkUrl;
        final long sizeBytes;
        final String sha256;
        final String sha256AssetUrl;

        ReleaseInfo(String version, String htmlUrl, String notes, String apkUrl,
                    long sizeBytes, String sha256, String sha256AssetUrl) {
            this.version = version;
            this.htmlUrl = htmlUrl;
            this.notes = notes;
            this.apkUrl = apkUrl;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
            this.sha256AssetUrl = sha256AssetUrl;
        }
    }

    private static final class UpdateException extends IOException {
        UpdateException(String message) {
            super(message);
        }
    }
}
