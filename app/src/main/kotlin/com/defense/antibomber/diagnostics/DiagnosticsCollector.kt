package com.defense.antibomber.diagnostics

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import com.defense.antibomber.FilterLog
import com.defense.antibomber.SmsAppRole
import com.defense.antibomber.SmsDeliveryPolicy
import org.fossify.messages.BuildConfig
import java.time.Instant
import java.time.format.DateTimeFormatter

data class DiagnosticAppInfo(
    val versionName: String,
    val versionCode: Long,
    val packageName: String,
)

data class DiagnosticDeviceInfo(
    val androidSdk: Int,
    val androidRelease: String,
    val manufacturer: String,
    val model: String,
)

data class DiagnosticPermissions(
    val readContacts: Boolean,
    val postNotifications: Boolean,
    val notificationsEnabled: Boolean,
    val requestInstallPackages: Boolean,
)

data class DiagnosticShieldState(
    val enabled: Boolean,
    val deliveryMode: SmsDeliveryPolicy.Mode,
    val isLegacyHistoryMode: Boolean,
    val keepIntercepted: Boolean,
    val allowContacts: Boolean,
)

data class DiagnosticsSnapshot(
    val app: DiagnosticAppInfo,
    val device: DiagnosticDeviceInfo,
    val isDefaultSmsApp: Boolean,
    val permissions: DiagnosticPermissions,
    val shield: DiagnosticShieldState,
    val errors: List<DiagnosticError>,
    val collectedAtMs: Long,
)

object DiagnosticsCollector {
    private const val LOG_TAG = "DiagnosticsCollector"

    @JvmStatic
    @JvmOverloads
    fun collect(
        context: Context,
        errors: List<DiagnosticError> = DiagnosticsErrorLog.snapshot(),
        nowMillis: Long = System.currentTimeMillis(),
    ): DiagnosticsSnapshot {
        val appContext = context.applicationContext ?: context
        return DiagnosticsSnapshot(
            app = readAppInfo(appContext),
            device = readDeviceInfo(),
            isDefaultSmsApp = SmsAppRole.isHeld(appContext),
            permissions = readPermissions(appContext),
            shield = readShieldState(appContext),
            errors = errors.toList(),
            collectedAtMs = nowMillis,
        )
    }

    @JvmStatic
    fun formatReport(snapshot: DiagnosticsSnapshot): String {
        return buildString {
            appendLine("=== AntiBomber Diagnostics ===")
            appendLine("generated_at_utc: ${formatUtcTimestamp(snapshot.collectedAtMs)}")
            appendLine()
            appendLine("[App]")
            appendLine("package_name: ${snapshot.app.packageName}")
            appendLine("version_name: ${snapshot.app.versionName}")
            appendLine("version_code: ${snapshot.app.versionCode}")
            appendLine()
            appendLine("[Device]")
            appendLine("android_sdk: ${snapshot.device.androidSdk}")
            appendLine("android_release: ${snapshot.device.androidRelease}")
            appendLine("manufacturer: ${snapshot.device.manufacturer}")
            appendLine("model: ${snapshot.device.model}")
            appendLine()
            appendLine("[SMS Role]")
            appendLine("is_default_sms_app: ${snapshot.isDefaultSmsApp}")
            appendLine()
            appendLine("[Permissions]")
            appendLine("read_contacts: ${snapshot.permissions.readContacts}")
            appendLine("post_notifications: ${snapshot.permissions.postNotifications}")
            appendLine("notifications_enabled: ${snapshot.permissions.notificationsEnabled}")
            appendLine("request_install_packages: ${snapshot.permissions.requestInstallPackages}")
            appendLine()
            appendLine("[Shield]")
            appendLine("enabled: ${snapshot.shield.enabled}")
            appendLine("delivery_mode: ${snapshot.shield.deliveryMode.name}")
            appendLine("legacy_history_mode: ${snapshot.shield.isLegacyHistoryMode}")
            appendLine("keep_intercepted: ${snapshot.shield.keepIntercepted}")
            appendLine("allow_contacts: ${snapshot.shield.allowContacts}")
            appendLine()
            appendLine("[Errors (count=${snapshot.errors.size})]")
            if (snapshot.errors.isEmpty()) {
                appendLine("none")
            } else {
                snapshot.errors.forEach { error ->
                    val ts = formatUtcTimestamp(error.timestampMs)
                    val tag = DiagnosticsSanitizer.sanitizeLabel(error.tag)
                    val type = DiagnosticsSanitizer.sanitizeLabel(error.exceptionClass)
                    val msg = DiagnosticsSanitizer.sanitizeMessage(error.sanitizedMessage)
                    val suffix = if (msg.isNotEmpty()) ": $msg" else ""
                    appendLine("- $ts [$tag] $type$suffix")
                }
            }
        }
    }

    @JvmStatic
    fun collectTextReport(context: Context): String = formatReport(collect(context))

    private fun readAppInfo(context: Context): DiagnosticAppInfo {
        val packageName = context.packageName
        val packageInfo = getPackageInfoCompat(context, packageName)
        val versionName = packageInfo?.versionName?.takeIf { it.isNotBlank() } ?: BuildConfig.VERSION_NAME
        val versionCode = packageInfo?.let { PackageInfoCompat.getLongVersionCode(it) }
            ?: BuildConfig.VERSION_CODE.toLong()
        return DiagnosticAppInfo(
            versionName = versionName,
            versionCode = versionCode,
            packageName = packageName,
        )
    }

    private fun getPackageInfoCompat(context: Context, packageName: String): PackageInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
        } catch (e: PackageManager.NameNotFoundException) {
            DiagnosticsErrorLog.record(LOG_TAG, e)
            null
        }
    }

    private fun readDeviceInfo(): DiagnosticDeviceInfo {
        return DiagnosticDeviceInfo(
            androidSdk = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
        )
    }

    private fun readPermissions(context: Context): DiagnosticPermissions {
        val readContacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        val postNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val notificationsEnabled = notificationManager?.areNotificationsEnabled() ?: false
        val requestInstallPackages = try {
            context.packageManager.canRequestPackageInstalls()
        } catch (e: SecurityException) {
            DiagnosticsErrorLog.record(LOG_TAG, e)
            false
        }
        return DiagnosticPermissions(
            readContacts = readContacts,
            postNotifications = postNotifications,
            notificationsEnabled = notificationsEnabled,
            requestInstallPackages = requestInstallPackages,
        )
    }

    private fun readShieldState(context: Context): DiagnosticShieldState {
        // Strictly targeted reads only; never access prefs.all or sender/log keys.
        val prefs = context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(FilterLog.KEY_SHIELD_ENABLED, false)
        val storedMode = prefs.getString(FilterLog.KEY_DELIVERY_MODE, null)
        val deliveryMode = SmsDeliveryPolicy.readMode(storedMode)
        val isLegacyHistoryMode = SmsDeliveryPolicy.isLegacyHistoryMode(storedMode)
        val keepIntercepted = prefs.getBoolean(FilterLog.KEY_KEEP_INTERCEPTED, isLegacyHistoryMode)
        val allowContacts = prefs.getBoolean(FilterLog.KEY_ALLOW_CONTACTS, true)
        return DiagnosticShieldState(
            enabled = enabled,
            deliveryMode = deliveryMode,
            isLegacyHistoryMode = isLegacyHistoryMode,
            keepIntercepted = keepIntercepted,
            allowContacts = allowContacts,
        )
    }

    private fun formatUtcTimestamp(timestampMs: Long): String {
        return DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(timestampMs))
    }
}
