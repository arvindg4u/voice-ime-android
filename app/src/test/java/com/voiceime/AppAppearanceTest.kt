package com.voiceime

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppAppearanceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun reset() {
        context.getSharedPreferences("app_appearance", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun defaultsToSystemAndHandlesUnknownValues() {
        assertEquals(AppAppearance.SYSTEM, AppAppearance.read(context))
        context.getSharedPreferences("app_appearance", Context.MODE_PRIVATE)
            .edit().putString("theme", "unknown").commit()
        assertEquals(AppAppearance.SYSTEM, AppAppearance.read(context))
    }

    @Test
    fun eachAppearancePersists() {
        AppAppearance.entries.forEach {
            AppAppearance.write(context, it)
            assertEquals(it, AppAppearance.read(context))
        }
    }

    @Test
    fun oledUsesDarkModeWithoutChangingSystemDefault() {
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppAppearance.OLED.nightMode)
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppAppearance.SYSTEM.nightMode)
    }
}
