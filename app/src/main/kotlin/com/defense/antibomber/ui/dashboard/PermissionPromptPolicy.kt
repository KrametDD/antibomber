package com.defense.antibomber.ui.dashboard

import android.content.SharedPreferences
import android.os.Build

enum class PermissionPromptAction {
    ALREADY_GRANTED,
    REQUEST_RUNTIME,
    OPEN_APP_SETTINGS,
    OPEN_NOTIFICATION_SETTINGS,
}

enum class ManagedPermission(val denialPrefKey: String) {
    READ_CONTACTS("perm_permanently_denied_contacts"),
    POST_NOTIFICATIONS("perm_permanently_denied_notifications"),
}

interface PermissionDenialStore {
    fun isPermanentlyDenied(permission: ManagedPermission): Boolean

    fun setPermanentlyDenied(permission: ManagedPermission, denied: Boolean)
}

class SharedPrefsPermissionDenialStore(
    private val prefs: SharedPreferences,
) : PermissionDenialStore {
    override fun isPermanentlyDenied(permission: ManagedPermission): Boolean {
        return prefs.getBoolean(permission.denialPrefKey, false)
    }

    override fun setPermanentlyDenied(permission: ManagedPermission, denied: Boolean) {
        if (prefs.getBoolean(permission.denialPrefKey, false) != denied) {
            prefs.edit().putBoolean(permission.denialPrefKey, denied).apply()
        }
    }
}

class InMemoryPermissionDenialStore : PermissionDenialStore {
    private val flags = mutableMapOf<ManagedPermission, Boolean>()

    override fun isPermanentlyDenied(permission: ManagedPermission): Boolean {
        return flags[permission] == true
    }

    override fun setPermanentlyDenied(permission: ManagedPermission, denied: Boolean) {
        flags[permission] = denied
    }
}

class PermissionPromptPolicy(
    private val store: PermissionDenialStore,
) {
    constructor(prefs: SharedPreferences) : this(SharedPrefsPermissionDenialStore(prefs))

    fun decideContactsAction(
        isGranted: Boolean,
        shouldShowRationale: Boolean,
    ): PermissionPromptAction {
        if (isGranted) {
            store.setPermanentlyDenied(ManagedPermission.READ_CONTACTS, false)
            return PermissionPromptAction.ALREADY_GRANTED
        }
        if (shouldShowRationale || !store.isPermanentlyDenied(ManagedPermission.READ_CONTACTS)) {
            return PermissionPromptAction.REQUEST_RUNTIME
        }
        return PermissionPromptAction.OPEN_APP_SETTINGS
    }

    fun decideNotificationsAction(
        sdkInt: Int,
        notificationsEnabled: Boolean,
        hasPostNotificationsPermission: Boolean,
        shouldShowRationale: Boolean,
    ): PermissionPromptAction {
        if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
            return if (notificationsEnabled) {
                PermissionPromptAction.ALREADY_GRANTED
            } else {
                PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS
            }
        }
        if (hasPostNotificationsPermission) {
            store.setPermanentlyDenied(ManagedPermission.POST_NOTIFICATIONS, false)
            return if (notificationsEnabled) {
                PermissionPromptAction.ALREADY_GRANTED
            } else {
                PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS
            }
        }
        if (shouldShowRationale || !store.isPermanentlyDenied(ManagedPermission.POST_NOTIFICATIONS)) {
            return PermissionPromptAction.REQUEST_RUNTIME
        }
        return PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS
    }

    fun onPermissionResult(
        permission: ManagedPermission,
        granted: Boolean,
        shouldShowRationale: Boolean,
    ) {
        val permanentlyDenied = !granted && !shouldShowRationale
        store.setPermanentlyDenied(permission, permanentlyDenied)
    }

    fun syncGranted(
        permission: ManagedPermission,
        isGranted: Boolean,
    ) {
        if (isGranted) {
            store.setPermanentlyDenied(permission, false)
        }
    }

    fun syncEnvironment(environment: SystemEnvironment) {
        syncGranted(ManagedPermission.READ_CONTACTS, environment.hasContactsPermission)
        if (environment.sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            syncGranted(ManagedPermission.POST_NOTIFICATIONS, environment.hasPostNotificationsPermission)
        }
    }
}
