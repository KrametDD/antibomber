package com.defense.antibomber.security

import androidx.appcompat.app.AppCompatActivity

open class AntiBomberActivity : AppCompatActivity() {
    protected open val requiresAppLock: Boolean = true

    override fun onResume() {
        super.onResume()
        if (requiresAppLock) {
            AppLockHelper.enforceAppLock(this)
        }
    }
}
