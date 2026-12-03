package com.defense.antibomber.ui.theme

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import com.defense.antibomber.FilterLog
import com.defense.antibomber.data.AntiBomberRepository

enum class AntiBomberThemeMode(
    val storageValue: String,
    val nightMode: Int,
) {
    SYSTEM(
        storageValue = AntiBomberRepository.THEME_MODE_SYSTEM,
        nightMode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
    ),
    LIGHT(
        storageValue = AntiBomberRepository.THEME_MODE_LIGHT,
        nightMode = AppCompatDelegate.MODE_NIGHT_NO,
    ),
    DARK(
        storageValue = AntiBomberRepository.THEME_MODE_DARK,
        nightMode = AppCompatDelegate.MODE_NIGHT_YES,
    );

    companion object {
        fun fromStorageValue(raw: String?): AntiBomberThemeMode {
            return when (raw) {
                AntiBomberRepository.THEME_MODE_LIGHT -> LIGHT
                AntiBomberRepository.THEME_MODE_DARK -> DARK
                AntiBomberRepository.THEME_MODE_SYSTEM -> SYSTEM
                else -> SYSTEM
            }
        }
    }
}

object AntiBomberTheme {
    fun fromStorageValue(raw: String?): AntiBomberThemeMode {
        return AntiBomberThemeMode.fromStorageValue(raw)
    }

    fun readMode(context: Context): AntiBomberThemeMode {
        val prefs = context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(
            AntiBomberRepository.KEY_THEME_MODE,
            AntiBomberRepository.THEME_MODE_SYSTEM,
        )
        return AntiBomberThemeMode.fromStorageValue(raw)
    }

    fun apply(mode: AntiBomberThemeMode) {
        if (AppCompatDelegate.getDefaultNightMode() != mode.nightMode) {
            AppCompatDelegate.setDefaultNightMode(mode.nightMode)
        }
    }

    fun applySaved(context: Context) {
        apply(readMode(context))
    }
}
