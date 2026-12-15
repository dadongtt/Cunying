package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import androidx.appcompat.app.AppCompatDelegate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class ThemePreferencesTest {
    private val values = mutableMapOf<String, Boolean>()
    private val configuration = mock(Configuration::class.java)
    private val resources = mock(Resources::class.java)
    private val context = mock(Context::class.java)
    private val preferences = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private lateinit var helper: SharedPrefHelper

    @Before
    fun setUp() {
        `when`(context.resources).thenReturn(resources)
        `when`(resources.configuration).thenReturn(configuration)
        `when`(context.getSharedPreferences(SharedPrefHelper.PREF_KEY, Context.MODE_PRIVATE))
            .thenReturn(preferences)
        `when`(preferences.getBoolean(anyString(), anyBoolean())).thenAnswer {
            values[it.getArgument<String>(0)] ?: it.getArgument<Boolean>(1)
        }
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.putBoolean(anyString(), anyBoolean())).thenAnswer {
            values[it.getArgument<String>(0)] = it.getArgument<Boolean>(1)
            editor
        }
        configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO
        helper = SharedPrefHelper(context, AppUtil())
    }

    @Test
    fun freshInstallFollowsTheSystemInsteadOfForcingDark() {
        assertTrue(helper.isAutoTheme())
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, helper.getThemeNightMode())
        assertFalse(helper.isDarkMode())
    }

    @Test
    fun automaticThemeKeepsFollowingWhenSystemAppearanceChanges() {
        configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        assertTrue(helper.isDarkMode())
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, helper.getThemeNightMode())

        configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO
        assertFalse(helper.isDarkMode())
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, helper.getThemeNightMode())
    }

    @Test
    fun nightDetectionIgnoresOtherConfigurationBits() {
        configuration.uiMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES
        assertTrue(AppUtil().getSystemDefaultThemeIsDark(context))
        configuration.uiMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_NO
        assertFalse(AppUtil().getSystemDefaultThemeIsDark(context))
    }

    @Test
    fun savedManualLightModeStaysLightWhenSystemIsDark() {
        helper.setIsAutoTheme(false)
        helper.setIsDarkMode(false)
        configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        assertFalse(helper.isDarkMode())
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, helper.getThemeNightMode())
    }

    @Test
    fun savedManualDarkModeStaysDarkWhenSystemIsLight() {
        helper.setIsAutoTheme(false)
        helper.setIsDarkMode(true)
        assertTrue(helper.isDarkMode())
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, helper.getThemeNightMode())
    }

    @Test
    fun enablingAutomaticThemeDoesNotOverwriteTheManualChoice() {
        helper.setIsAutoTheme(false)
        helper.setIsDarkMode(false)
        helper.setIsAutoTheme(true)
        configuration.uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        assertTrue(helper.isDarkMode())
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, helper.getThemeNightMode())

        helper.setIsAutoTheme(false)
        assertFalse(helper.isDarkMode())
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, helper.getThemeNightMode())
    }

    @Test
    fun oldSavedDarkFlagDoesNotDisableTheNewAutomaticDefault() {
        values["IS_DARK_MODE"] = true
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, helper.getThemeNightMode())
        assertFalse(helper.isDarkMode())
    }
}
