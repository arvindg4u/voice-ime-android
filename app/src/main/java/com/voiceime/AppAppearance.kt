package com.voiceime

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate

/** Appearance is scoped to the app's activities; the keyboard keeps its own theme. */
internal enum class AppAppearance(val storageValue: String, val nightMode: Int) {
    SYSTEM("system", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
    LIGHT("light", AppCompatDelegate.MODE_NIGHT_NO),
    DARK("dark", AppCompatDelegate.MODE_NIGHT_YES),
    OLED("oled", AppCompatDelegate.MODE_NIGHT_YES);

    companion object {
        private const val PREFS = "app_appearance"
        private const val KEY = "theme"

        fun read(context: Context): AppAppearance {
            val value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.storageValue == value } ?: SYSTEM
        }

        fun write(context: Context, appearance: AppAppearance) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, appearance.storageValue).apply()
        }

        /** Call before super.onCreate so AppCompat inflates with the right theme. */
        fun applyTo(activity: AppCompatActivity) {
            val appearance = read(activity)
            activity.delegate.localNightMode = appearance.nightMode
            if (appearance == OLED) activity.setTheme(R.style.Theme_VoiceIme_Settings_Oled)
        }
    }
}
