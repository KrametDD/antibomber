package com.defense.antibomber.security

import android.app.Activity
import android.content.Context
import org.fossify.commons.activities.maybeLaunchAppUnlockActivity
import org.fossify.commons.extensions.appLockManager
import org.fossify.commons.helpers.REQUEST_APP_UNLOCK

object AppLockHelper {
    @JvmStatic
    fun enforceAppLock(activity: Activity) {
        activity.maybeLaunchAppUnlockActivity(REQUEST_APP_UNLOCK)
    }

    @JvmStatic
    fun isLocked(context: Context): Boolean = context.appLockManager.isLocked()
}
