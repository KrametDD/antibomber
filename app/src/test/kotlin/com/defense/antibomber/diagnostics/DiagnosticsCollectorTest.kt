package com.defense.antibomber.diagnostics

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.FilterLog
import com.defense.antibomber.ShieldTileService
import com.defense.antibomber.SmsAppRole
import com.defense.antibomber.SmsDeliveryPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DiagnosticsCollectorTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        DiagnosticsErrorLog.clear()
        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        DiagnosticsErrorLog.clear()
    }

    @Test
    fun errorBufferKeepsOnlyLastFiftyEntriesInOrder() {
        var tick = FIXED_EPOCH_MS
        val buffer = DiagnosticErrorBuffer(
            maxEntries = EXPECTED_BUFFER_LIMIT,
            clock = { tick++ },
        )

        for (index in 1..OVERFLOW_INSERT_COUNT) {
            buffer.record("Tag$index", "IllegalStateException", "failure #$index")
        }

        val snapshot = buffer.snapshot()
        assertEquals(EXPECTED_BUFFER_LIMIT, snapshot.size)
        assertEquals("Tag$FIRST_RETAINED_INDEX", snapshot.first().tag)
        assertEquals("failure #$FIRST_RETAINED_INDEX", snapshot.first().sanitizedMessage)
        assertEquals("Tag$OVERFLOW_INSERT_COUNT", snapshot.last().tag)
        assertEquals("failure #$OVERFLOW_INSERT_COUNT", snapshot.last().sanitizedMessage)
        for (i in 1 until snapshot.size) {
            assertTrue(snapshot[i].timestampMs > snapshot[i - 1].timestampMs)
        }
    }

    @Test
    fun sanitizerRedactsPhoneNumbersTokensNewlinesAndTruncates() {
        val raw = "Failed for +7 (999) 123-45-67 and 89991234567\n" +
            "Header Authorization: Bearer secretToken12345 " +
            "ghp_abc1234567890XYZ github_pat_11AAABBB_9999 token=topSecretValue99"

        val sanitized = DiagnosticsSanitizer.sanitizeMessage(raw)

        assertFalse(sanitized.contains("999"))
        assertFalse(sanitized.contains("123-45-67"))
        assertFalse(sanitized.contains("89991234567"))
        assertFalse(sanitized.contains("secretToken"))
        assertFalse(sanitized.contains("ghp_"))
        assertFalse(sanitized.contains("github_pat_"))
        assertFalse(sanitized.contains("topSecretValue"))
        assertFalse(sanitized.contains("\n"))
        assertFalse(sanitized.contains("\r"))
        assertTrue(sanitized.contains(DiagnosticsSanitizer.REDACTED_NUMBER))
        assertTrue(sanitized.contains(DiagnosticsSanitizer.REDACTED_TOKEN))

        val bearerOnly = DiagnosticsSanitizer.sanitizeMessage("Auth failed: Bearer secret")
        assertEquals("Auth failed: [REDACTED_TOKEN]", bearerOnly)

        val httpCodePreserved = DiagnosticsSanitizer.sanitizeMessage("HTTP 403 rate limit on attempt 2")
        assertEquals("HTTP 403 rate limit on attempt 2", httpCodePreserved)

        val longInput = "a".repeat(LONG_MESSAGE_LENGTH)
        val truncated = DiagnosticsSanitizer.sanitizeMessage(longInput)
        assertEquals(DiagnosticsSanitizer.MAX_MESSAGE_LENGTH, truncated.length)
        assertTrue(truncated.endsWith("..."))
    }

    @Test
    fun textReportExcludesPrivatePrefsAndIncludesSafeState() {
        val sensitivePhone = "+7 (999) 123-45-67"
        val sensitiveRawPhone = "89991234567"
        val sensitiveSender = "SecretBankSender"
        val sensitiveSmsBody = "Ваш код подтверждения 482910 никому не сообщайте"
        val blockedLogJson = """[{"sender":"$sensitiveSender","address":"$sensitivePhone",""" +
            """"body":"$sensitiveSmsBody","reason":"DISCARD","time":"12:00"}]"""

        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(FilterLog.KEY_SHIELD_ENABLED, true)
            .putString(FilterLog.KEY_DELIVERY_MODE, SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST.name)
            .putBoolean(FilterLog.KEY_KEEP_INTERCEPTED, true)
            .putBoolean(FilterLog.KEY_ALLOW_CONTACTS, false)
            .putString(FilterLog.KEY_ALLOW_LIST, "$sensitiveSender\n$sensitivePhone")
            .putString(FilterLog.KEY_BLOCK_LIST, "SpammerCorp\n$sensitiveRawPhone")
            .putString("blocked_log_json", blockedLogJson)
            .commit()

        DiagnosticsErrorLog.record(
            tag = "UpdateManager",
            throwable = IllegalStateException("Call $sensitivePhone with Bearer secret_abc123"),
        )

        val snapshot = DiagnosticsCollector.collect(context, nowMillis = FIXED_EPOCH_MS)
        val report = DiagnosticsCollector.collectTextReport(context)

        // Must never leak sender lists, phone numbers, SMS bodies, or tokens
        assertFalse(report.contains(sensitivePhone))
        assertFalse(report.contains(sensitiveRawPhone))
        assertFalse(report.contains(sensitiveSender))
        assertFalse(report.contains("SpammerCorp"))
        assertFalse(report.contains(sensitiveSmsBody))
        assertFalse(report.contains("482910"))
        assertFalse(report.contains("secret_abc123"))

        // Must include app version, SDK, SMS role status, permissions, shield mode, and sanitized error
        assertTrue(report.contains("package_name: ${snapshot.app.packageName}"))
        assertTrue(report.contains("version_name: ${snapshot.app.versionName}"))
        assertTrue(report.contains("version_code: ${snapshot.app.versionCode}"))
        assertTrue(report.contains("android_sdk: ${Build.VERSION.SDK_INT}"))
        assertTrue(report.contains("is_default_sms_app: ${SmsAppRole.isHeld(context)}"))
        assertTrue(report.contains("read_contacts: ${snapshot.permissions.readContacts}"))
        assertTrue(report.contains("post_notifications: ${snapshot.permissions.postNotifications}"))
        assertTrue(report.contains("notifications_enabled: ${snapshot.permissions.notificationsEnabled}"))
        assertTrue(report.contains("request_install_packages: ${snapshot.permissions.requestInstallPackages}"))
        assertTrue(report.contains("enabled: true"))
        assertTrue(report.contains("delivery_mode: DISCARD_OUTSIDE_ALLOWLIST"))
        assertTrue(report.contains("keep_intercepted: true"))
        assertTrue(report.contains("allow_contacts: false"))
        assertTrue(report.contains("[UpdateManager] IllegalStateException"))
        assertTrue(report.contains(DiagnosticsSanitizer.REDACTED_NUMBER))
        assertTrue(report.contains(DiagnosticsSanitizer.REDACTED_TOKEN))
    }

    @Test
    fun formatReportReSanitizesDirectErrorEntries() {
        val snapshot = DiagnosticsCollector.collect(
            context = context,
            errors = listOf(
                DiagnosticError(
                    timestampMs = FIXED_EPOCH_MS,
                    tag = "Manual",
                    exceptionClass = "RuntimeException",
                    sanitizedMessage = "Phone +7 (999) 123-45-67 token=ghp_1234567890",
                ),
            ),
            nowMillis = FIXED_EPOCH_MS,
        )

        val report = DiagnosticsCollector.formatReport(snapshot)

        assertTrue(report.contains("2026-12-02T19:46:44Z"))
        assertFalse(report.contains("123-45-67"))
        assertFalse(report.contains("ghp_1234567890"))
        assertTrue(report.contains(DiagnosticsSanitizer.REDACTED_NUMBER))
        assertTrue(report.contains(DiagnosticsSanitizer.REDACTED_TOKEN))
    }

    @Test
    fun shieldTileRequestSyncDoesNotThrowInRobolectric() {
        ShieldTileService.requestSync(context)
        ShieldTileService.requestSync(null)

        DiagnosticsErrorLog.clear()
        val failingContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String {
                throw SecurityException("Tile sync denied for +7 (999) 123-45-67")
            }
        }
        ShieldTileService.requestSync(failingContext)

        val errors = DiagnosticsErrorLog.snapshot()
        assertEquals(1, errors.size)
        assertEquals("ShieldTileService", errors.first().tag)
        assertEquals("SecurityException", errors.first().exceptionClass)
        assertFalse(errors.first().sanitizedMessage.contains("999"))
        assertTrue(errors.first().sanitizedMessage.contains(DiagnosticsSanitizer.REDACTED_NUMBER))
    }

    @Test
    fun exporterFormatsFileNameWritesToUriAndBuildsShareIntent() {
        val fileName = DiagnosticsExporter.suggestedFileName(FIXED_EPOCH_MS)
        assertEquals("antibomber-diagnostics-20261202-194644.txt", fileName)

        val outputFile = File(context.cacheDir, fileName)
        val report = "sample-diagnostics-report"
        val writeResult = DiagnosticsExporter.writeToUri(context, Uri.fromFile(outputFile), report)
        assertTrue(writeResult.isSuccess)
        assertEquals(report, outputFile.readText())
        outputFile.delete()

        val directIntent = DiagnosticsExporter.createShareIntent(report)
        assertEquals(Intent.ACTION_SEND, directIntent.action)
        assertEquals("text/plain", directIntent.type)
        assertEquals(report, directIntent.getStringExtra(Intent.EXTRA_TEXT))

        val chooserIntent = DiagnosticsExporter.createShareIntent(report, chooserTitle = "Share diagnostics")
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        assertNotNull(chooserIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
    }

    companion object {
        private const val EXPECTED_BUFFER_LIMIT = 50
        private const val OVERFLOW_INSERT_COUNT = 70
        private const val FIRST_RETAINED_INDEX = 21
        private const val LONG_MESSAGE_LENGTH = 350
        private val FIXED_EPOCH_MS: Long = Instant.parse("2026-12-02T19:46:44Z").toEpochMilli()
    }
}
