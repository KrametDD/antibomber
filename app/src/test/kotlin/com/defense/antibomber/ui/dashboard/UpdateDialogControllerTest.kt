package com.defense.antibomber.ui.dashboard

import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.defense.antibomber.diagnostics.DiagnosticsErrorLog
import com.defense.antibomber.updater.GitHubReleaseClient
import com.defense.antibomber.updater.ReleaseInfo
import com.defense.antibomber.updater.UpdateErrorCode
import com.defense.antibomber.updater.UpdateManager
import com.defense.antibomber.updater.UpdateState
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.fossify.messages.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "en")
class UpdateDialogControllerTest {

    @Before
    fun setUp() {
        ShadowDialog.reset()
        DiagnosticsErrorLog.clear()
    }

    @After
    fun tearDown() {
        ShadowDialog.reset()
        DiagnosticsErrorLog.clear()
    }

    @Test
    fun progressTransitionsReuseSingleDialogAndCancelInvokesCallback() {
        val activity = createHostActivity()
        var cancelClicks = 0
        val controller = UpdateDialogController(
            activity = activity,
            onDownload = {},
            onCancel = { cancelClicks++ },
            onDismissState = {},
            onConsumeReadyToInstall = { null },
            onRequestInstallPermission = {},
            onShowMessage = {},
        )
        val release = sampleRelease()

        controller.render(UpdateState.Checking)
        val checkingDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(checkingDialog.isShowing)
        val statusView = requireNotNull(checkingDialog.findViewById<TextView>(R.id.updateProgressStatus))
        val indicator = requireNotNull(
            checkingDialog.findViewById<LinearProgressIndicator>(R.id.updateProgressIndicator),
        )
        assertEquals(activity.getString(R.string.ab_update_checking), statusView.text.toString())
        assertTrue(indicator.isIndeterminate)

        controller.render(UpdateState.Downloading(PROGRESS_FIRST, release))
        assertSame(checkingDialog, ShadowDialog.getLatestDialog())
        assertEquals(1, ShadowDialog.getShownDialogs().size)
        assertFalse(indicator.isIndeterminate)
        assertEquals(PROGRESS_FIRST, indicator.progress)
        assertEquals(activity.getString(R.string.ab_update_downloading_pct, PROGRESS_FIRST), statusView.text.toString())

        controller.render(UpdateState.Downloading(PROGRESS_SECOND, release))
        assertSame(checkingDialog, ShadowDialog.getLatestDialog())
        assertEquals(1, ShadowDialog.getShownDialogs().size)
        assertFalse(indicator.isIndeterminate)
        assertEquals(PROGRESS_SECOND, indicator.progress)
        assertEquals(
            activity.getString(R.string.ab_update_downloading_pct, PROGRESS_SECOND),
            statusView.text.toString(),
        )

        controller.render(UpdateState.Verifying(release))
        assertSame(checkingDialog, ShadowDialog.getLatestDialog())
        assertEquals(1, ShadowDialog.getShownDialogs().size)
        assertTrue(indicator.isIndeterminate)
        assertEquals(activity.getString(R.string.ab_update_verifying), statusView.text.toString())

        checkingDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(activity.mainLooper).idle()
        assertEquals(1, cancelClicks)
    }

    @Test
    fun availableFormatsSizeViaLocaleFormatterWithoutHardcodedMbAndTriggersDownload() {
        val activity = createHostActivity()
        var downloadedRelease: ReleaseInfo? = null
        var dismissCount = 0
        val controller = UpdateDialogController(
            activity = activity,
            onDownload = { downloadedRelease = it },
            onCancel = {},
            onDismissState = { dismissCount++ },
            onConsumeReadyToInstall = { null },
            onRequestInstallPermission = {},
            onShowMessage = {},
        )

        val release = sampleRelease(sizeBytes = SAMPLE_APK_SIZE_BYTES, notes = "Bug fixes")
        val availableState = UpdateState.Available(currentVersion = "2.8.0", release = release)
        controller.render(availableState)

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        val messageView = requireNotNull(dialog.findViewById<TextView>(android.R.id.message))
        val expectedSize = Formatter.formatShortFileSize(activity, SAMPLE_APK_SIZE_BYTES)
        val bodyText = messageView.text.toString()
        assertTrue(bodyText.contains(expectedSize))
        assertFalse(bodyText.contains("МБ"))
        assertTrue(bodyText.contains("Bug fixes"))

        // Re-delivering the same Available state does not recreate the dialog.
        controller.render(availableState)
        assertSame(dialog, ShadowDialog.getLatestDialog())
        assertEquals(1, ShadowDialog.getShownDialogs().size)

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(activity.mainLooper).idle()
        assertEquals(release, downloadedRelease)

        // Unknown size and blank notes use localized resources; untrusted URL falls back to releases page.
        val unknownSizeRelease = sampleRelease(
            sizeBytes = 0L,
            notes = "   ",
            htmlUrl = "https://evil.example.com/phish",
        )
        controller.render(UpdateState.Available(currentVersion = "2.8.0", release = unknownSizeRelease))
        val secondDialog = ShadowDialog.getLatestDialog() as AlertDialog
        val secondBody = requireNotNull(secondDialog.findViewById<TextView>(android.R.id.message)).text.toString()
        assertTrue(secondBody.contains(activity.getString(R.string.ab_update_size_unknown)))
        assertTrue(secondBody.contains(activity.getString(R.string.ab_update_no_notes)))

        secondDialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(activity.mainLooper).idle()
        val browserIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(browserIntent)
        assertEquals(Intent.ACTION_VIEW, browserIntent.action)
        assertEquals(GitHubReleaseClient.RELEASES_PAGE_URL, browserIntent.dataString)
        assertEquals(1, dismissCount)
    }

    @Test
    fun waitingInstallPermissionBuildsManageUnknownAppSourcesIntent() {
        val activity = createHostActivity()
        var capturedIntent: Intent? = null
        var dismissCount = 0
        val controller = UpdateDialogController(
            activity = activity,
            onDownload = {},
            onCancel = {},
            onDismissState = { dismissCount++ },
            onConsumeReadyToInstall = { null },
            onRequestInstallPermission = { capturedIntent = it },
            onShowMessage = {},
        )
        val apkFile = File(activity.cacheDir, "${UpdateManager.UPDATES_DIR_NAME}/update.apk")
        val state = UpdateState.WaitingInstallPermission(apkFile = apkFile, release = sampleRelease())

        controller.render(state)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)

        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(activity.mainLooper).idle()
        val permIntent = requireNotNull(capturedIntent)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, permIntent.action)
        assertEquals("package:${activity.packageName}", permIntent.dataString)

        controller.render(state)
        val secondDialog = ShadowDialog.getLatestDialog() as AlertDialog
        secondDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(activity.mainLooper).idle()
        assertEquals(1, dismissCount)
    }

    @Test
    fun readyToInstallConsumesStateAndLaunchesPackageInstaller() {
        val activity = createHostActivity()
        val updatesDir = File(activity.cacheDir, UpdateManager.UPDATES_DIR_NAME).apply { mkdirs() }
        val apkFile = File(updatesDir, UpdateManager.UPDATE_APK_NAME).apply { writeText("apk-payload") }
        val readyState = UpdateState.ReadyToInstall(apkFile = apkFile, release = sampleRelease())
        var consumedCount = 0
        val messages = mutableListOf<String>()

        val controller = UpdateDialogController(
            activity = activity,
            onDownload = {},
            onCancel = {},
            onDismissState = {},
            onConsumeReadyToInstall = {
                consumedCount++
                readyState
            },
            onRequestInstallPermission = {},
            onShowMessage = { messages.add(it) },
        )

        controller.render(readyState)

        assertEquals(1, consumedCount)
        val installIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(installIntent)
        assertEquals(Intent.ACTION_VIEW, installIntent.action)
        assertEquals(APK_MIME_TYPE, installIntent.type)
        assertTrue(installIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(messages.isEmpty())

        // Invalid path outside FileProvider triggers safe catch and DiagnosticsErrorLog recording.
        val outsideFile = File("/nonexistent-root/outside.apk")
        val badReady = UpdateState.ReadyToInstall(apkFile = outsideFile, release = sampleRelease())
        val failingController = UpdateDialogController(
            activity = activity,
            onDownload = {},
            onCancel = {},
            onDismissState = {},
            onConsumeReadyToInstall = { badReady },
            onRequestInstallPermission = {},
            onShowMessage = { messages.add(it) },
        )
        failingController.render(badReady)

        assertEquals(listOf(activity.getString(R.string.ab_update_installer_failed)), messages)
        assertTrue(DiagnosticsErrorLog.snapshot().any { it.tag == UpdateManager.LOG_TAG })
        apkFile.delete()
    }

    @Test
    fun errorMapsAllUpdateErrorCodesToLocalizedResources() {
        val activity = createHostActivity()
        val expectedMessages = mapOf(
            UpdateErrorCode.NO_RELEASES to activity.getString(R.string.ab_update_no_releases),
            UpdateErrorCode.NO_APK to activity.getString(R.string.ab_update_no_apk),
            UpdateErrorCode.CHECKSUM_MISSING to activity.getString(R.string.ab_update_checksum_missing),
            UpdateErrorCode.CHECKSUM_MISMATCH to activity.getString(R.string.ab_update_checksum_mismatch),
            UpdateErrorCode.RATE_LIMITED to activity.getString(R.string.ab_update_rate_limited),
            UpdateErrorCode.UNTRUSTED_URL to activity.getString(R.string.ab_update_untrusted_url),
            UpdateErrorCode.SIZE_LIMIT_EXCEEDED to activity.getString(R.string.ab_update_size_limit_exceeded),
            UpdateErrorCode.INSTALL_FAILED to activity.getString(R.string.ab_update_installer_failed),
            UpdateErrorCode.NETWORK to activity.getString(R.string.ab_update_network_error, "timeout"),
            UpdateErrorCode.UNKNOWN to activity.getString(R.string.ab_update_network_error, "timeout"),
        )
        assertEquals(UpdateErrorCode.values().toSet(), expectedMessages.keys)

        UpdateErrorCode.values().forEach { code ->
            val resolved = UpdateDialogController.resolveErrorMessage(
                context = activity,
                error = UpdateState.Error(message = "timeout", code = code),
            )
            assertEquals("Mismatch for $code", expectedMessages.getValue(code), resolved)
        }

        val controller = UpdateDialogController(
            activity = activity,
            onDownload = {},
            onCancel = {},
            onDismissState = {},
            onConsumeReadyToInstall = { null },
            onRequestInstallPermission = {},
            onShowMessage = {},
        )
        controller.render(
            UpdateState.Error(
                message = "rate limit",
                fallbackUrl = GitHubReleaseClient.RELEASES_PAGE_URL,
                code = UpdateErrorCode.RATE_LIMITED,
            ),
        )
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val messageView = requireNotNull(dialog.findViewById<TextView>(android.R.id.message))
        assertEquals(activity.getString(R.string.ab_update_rate_limited), messageView.text.toString())
    }

    @Test
    fun upToDateAndDismissAllCloseActiveDialogsWithoutLeak() {
        val activity = createHostActivity()
        val messages = mutableListOf<String>()
        var dismissCount = 0
        val controller = UpdateDialogController(
            activity = activity,
            onDownload = {},
            onCancel = {},
            onDismissState = { dismissCount++ },
            onConsumeReadyToInstall = { null },
            onRequestInstallPermission = {},
            onShowMessage = { messages.add(it) },
        )

        controller.render(UpdateState.Checking)
        val progressDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(progressDialog.isShowing)

        controller.render(UpdateState.UpToDate("2.9.0"))
        assertFalse(progressDialog.isShowing)
        assertEquals(listOf(activity.getString(R.string.ab_update_up_to_date, "2.9.0")), messages)
        assertEquals(1, dismissCount)

        controller.render(UpdateState.Available("2.8.0", sampleRelease()))
        val availableDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(availableDialog.isShowing)

        controller.dismissAll()
        assertFalse(availableDialog.isShowing)

        controller.render(UpdateState.Downloading(PROGRESS_FIRST, sampleRelease()))
        val downloadDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(downloadDialog.isShowing)

        controller.dismissAll()
        assertFalse(downloadDialog.isShowing)
    }

    @Test
    fun diagnosticsControllerSharesSavesToUriAndDismissesCleanly() {
        val activity = createHostActivity()
        val dispatcher = UnconfinedTestDispatcher()
        val messages = mutableListOf<String>()
        var requestedFileName: String? = null
        val sampleReport = "=== AntiBomber Diagnostics ===\nversion: 2.9.0"
        val outputFile = File(activity.cacheDir, "diag-test-report.txt")

        val controller = DiagnosticsUiController(
            activity = activity,
            onLaunchSaveFile = { requestedFileName = it },
            onShowMessage = { messages.add(it) },
            ioDispatcher = dispatcher,
            reportCollector = { sampleReport },
            fileNameProvider = { "antibomber-diagnostics-20261202-120000.txt" },
        )

        controller.showExportOptions()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        val messageView = requireNotNull(dialog.findViewById<TextView>(android.R.id.message))
        assertEquals(activity.getString(R.string.ab_diagnostics_privacy_note), messageView.text.toString())

        // Test Save to file action passes suggested filename to SAF callback.
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        shadowOf(activity.mainLooper).idle()
        assertEquals("antibomber-diagnostics-20261202-120000.txt", requestedFileName)

        // Test Share action launches chooser with ACTION_SEND and collected report.
        controller.showExportOptions()
        val shareDialog = ShadowDialog.getLatestDialog() as AlertDialog
        shareDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(activity.mainLooper).idle()

        val chooserIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(chooserIntent)
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        val innerIntent = chooserIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertNotNull(innerIntent)
        assertEquals(Intent.ACTION_SEND, innerIntent?.action)
        assertEquals(sampleReport, innerIntent?.getStringExtra(Intent.EXTRA_TEXT))

        // Test writeReportToUri writes report and emits success message.
        controller.writeReportToUri(Uri.fromFile(outputFile))
        shadowOf(activity.mainLooper).idle()
        assertEquals(sampleReport, outputFile.readText())
        assertEquals(listOf(activity.getString(R.string.ab_diagnostics_saved)), messages)
        outputFile.delete()

        // Test writeReportToUri failure emits failure result.
        var failureResult: Result<Unit>? = null
        val failingController = DiagnosticsUiController(
            activity = activity,
            ioDispatcher = dispatcher,
            reportCollector = { sampleReport },
            reportWriter = { _, _, _ -> Result.failure(IOException("disk full")) },
        )
        failingController.writeReportToUri(Uri.fromFile(outputFile)) { failureResult = it }
        shadowOf(activity.mainLooper).idle()
        assertTrue(failureResult?.isFailure == true)

        // Test dismiss() closes open dialog cleanly.
        controller.showExportOptions()
        val openDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(openDialog.isShowing)
        controller.dismiss()
        assertFalse(openDialog.isShowing)
    }

    private fun createHostActivity(): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_AntiBomber)
        return controller.setup().get()
    }

    private fun sampleRelease(
        sizeBytes: Long = SAMPLE_APK_SIZE_BYTES,
        notes: String = "Release notes",
        htmlUrl: String = GitHubReleaseClient.RELEASES_PAGE_URL,
    ): ReleaseInfo = ReleaseInfo(
        tagName = "v2.9.0",
        version = "2.9.0",
        htmlUrl = htmlUrl,
        notes = notes,
        apkUrl = "https://github.com/KrametDD/antibomber/releases/download/v2.9.0/antibomber.apk",
        apkFileName = "antibomber.apk",
        sizeBytes = sizeBytes,
    )

    companion object {
        private const val PROGRESS_FIRST = 35
        private const val PROGRESS_SECOND = 70
        private const val SAMPLE_APK_SIZE_BYTES = 2_500_000L
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
