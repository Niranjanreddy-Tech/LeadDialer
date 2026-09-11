package com.adyapan.leaddialer

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/**
 * ThemeManager — Dark mode removed. App always runs in Light mode.
 */
object ThemeManager {

    /** Always force Light mode — dark mode feature removed */
    fun applyTheme(context: Context) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
    }
}
