package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.*
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class BrowserPreferencesTest {
    private val values = mutableMapOf<String, Any>()
    private val context = mock(Context::class.java)
    private val preferences = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private val position = mock(SharedPreferences::class.java)
    private val positionEditor = mock(SharedPreferences.Editor::class.java)
    private fun helper() = SharedPrefHelper(context, AppUtil())

    @Test fun savingAnIdenticalSessionSkipsTheWriteButScrollChangesAreRecorded() {
        val settings = helper()
        val page = BrowserSession.Page("tab", "https://site.test/article", "文章", 0, 4)
        val initial = BrowserSession(pages = listOf(page), selectedId = page.id)

        settings.saveBrowserSession(initial)
        settings.saveBrowserSession(initial.copy(pages = listOf(page.copy())))
        settings.saveBrowserSession(initial.copy(pages = listOf(page.copy(y = 19))))

        org.mockito.Mockito.verify(editor, org.mockito.Mockito.times(2)).putString(eq("BROWSER_SESSION"), anyString())
        assertEquals(19, helper().loadBrowserSession().pages.single().y)
    }

    @Before fun setUp() {
        `when`(context.getSharedPreferences(SharedPrefHelper.PREF_KEY, Context.MODE_PRIVATE)).thenReturn(preferences)
        `when`(context.getSharedPreferences("browser_ui", Context.MODE_PRIVATE)).thenReturn(position)
        `when`(position.edit()).thenReturn(positionEditor)
        `when`(preferences.all).thenAnswer { values.toMap() }
        `when`(preferences.getBoolean(anyString(), anyBoolean())).thenAnswer {
            values[it.getArgument<String>(0)] ?: it.getArgument<Boolean>(1)
        }
        `when`(preferences.getInt(anyString(), anyInt())).thenAnswer {
            values[it.getArgument<String>(0)] ?: it.getArgument<Int>(1)
        }
        `when`(preferences.getString(anyString(), nullable(String::class.java))).thenAnswer {
            values[it.getArgument<String>(0)] ?: it.getArgument<String?>(1)
        }
        `when`(editor.remove(anyString())).thenAnswer { values.remove(it.getArgument<String>(0)); editor }
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.putBoolean(anyString(), anyBoolean())).thenAnswer {
            values[it.getArgument<String>(0)] = it.getArgument<Boolean>(1); editor
        }
        `when`(editor.putInt(anyString(), anyInt())).thenAnswer {
            values[it.getArgument<String>(0)] = it.getArgument<Int>(1); editor
        }
        `when`(editor.putString(anyString(), anyString())).thenAnswer {
            values[it.getArgument<String>(0)] = it.getArgument<String>(1); editor
        }
    }

    @Test fun aFreshInstallUsesThePersonalDefaultsAndStillAllowsChanges() {
        val settings = helper()
        settings.initializeFreshInstallDefaults()
        assertEquals(20, settings.getPageScrollWidth())
        assertEquals(0, settings.getVideoDetectionTreshold())
        assertTrue(settings.browserMuted.value)
        assertTrue(settings.saveImageOnLongPress())
        assertTrue(settings.showQuickPageDownload())
        assertTrue(settings.getIsAdBlockOn())
        assertTrue(settings.isPageAdCleanupEnabled())
        assertTrue(settings.isSafeBrowsingEnabled())
        assertEquals(4, settings.getMaxSimultaneousDownloads())
        assertEquals(12, values["INITIAL_SEGMENT_LIMIT"])
        assertEquals(16, settings.getRegularDownloaderThreadCount())
        assertEquals(16, settings.getM3u8DownloaderThreadCount())
        assertFalse(settings.isShowActionButton())
        assertFalse(settings.showPageTopButton())
        assertFalse(settings.isConfirmExitEnabled())
        assertTrue(settings.getIsFirstStart())
        assertEquals(listOf(QuickAction.HOME, QuickAction.TABS, QuickAction.DOWNLOADS, QuickAction.BACK,
            QuickAction.FORWARD), settings.getToolLayout().navigation)
        assertEquals(listOf(QuickAction.HISTORY, QuickAction.BOOKMARKS, QuickAction.BOOKMARK, QuickAction.VIDEOS),
            settings.getToolLayout().tools.take(4))
        org.mockito.Mockito.verify(positionEditor).putFloat("resource_button_x", 1f)
        org.mockito.Mockito.verify(positionEditor).putFloat("resource_button_y", 0.7957597f)

        settings.setPageScrollWidth(12)
        settings.setShowQuickPageDownload(false)
        settings.setBrowserMuted(false)
        settings.setMaxSimultaneousDownloads(6)
        val relaunched = helper().apply { initializeFreshInstallDefaults() }
        assertEquals(12, relaunched.getPageScrollWidth())
        assertFalse(relaunched.showQuickPageDownload())
        assertFalse(relaunched.browserMuted.value)
        assertEquals(6, relaunched.getMaxSimultaneousDownloads())
    }

    @Test fun upgradeLeavesPersistedChoicesAndExistingImplicitDefaultsAlone() {
        values["IS_FIRST_START"] = false
        values["PAGE_SCROLL_WIDTH"] = 13
        val original = values.toMap()
        val settings = helper().apply { initializeFreshInstallDefaults() }
        assertEquals(original, values)
        assertEquals(13, settings.getPageScrollWidth())
        assertTrue(settings.showPageTopButton())
        assertFalse(settings.showQuickPageDownload())
        assertFalse(settings.browserMuted.value)
        assertEquals(8, settings.getMaxSimultaneousDownloads())
        org.mockito.Mockito.verifyNoInteractions(positionEditor)
    }

    @Test fun pageScrollWidthCanBeIncreasedBeyondThePreviousLimit() {
        val settings = helper()
        settings.setPageScrollWidth(30)
        assertEquals(30, helper().getPageScrollWidth())
        settings.setPageScrollWidth(48)
        assertEquals(32, settings.getPageScrollWidth())
        settings.setPageScrollWidth(2)
        assertEquals(4, settings.getPageScrollWidth())
    }

    @Test fun automaticUpdatesAreBlockedByDefaultAndAChosenOverrideSurvivesRestart() {
        assertTrue(helper().isAutomaticUpdateBlocked())
        helper().setAutomaticUpdateBlocked(false)
        assertFalse(helper().isAutomaticUpdateBlocked())
        helper().setAutomaticUpdateBlocked(true)
        assertTrue(helper().isAutomaticUpdateBlocked())
    }

    @Test fun allFiveSearchEngineChoicesSurviveRecreatingThePreferencesHelper() {
        assertEquals(BrowserSearchEngine.BAIDU, helper().getSearchEngine())
        for (engine in BrowserSearchEngine.entries) {
            helper().setSearchEngine(engine)
            assertEquals(engine, helper().getSearchEngine())
        }
    }

    @Test fun legacyLayoutsMigrateTogetherOnceAndPersonalSettingsSurvive() {
        values["NAVIGATION_ORDER"] = "downloads,home,forward,browser,back,menu"
        values["SHORTCUT_ORDER"] = "LOGS,NAVIGATION,CLEAN,DOWNLOAD_SETTINGS,VIDEOS"
        helper().setAutomaticUpdateBlocked(false)
        helper().setIsLockPortrait(true)
        val layout = helper().getToolLayout()
        assertEquals(QuickAction.DOWNLOADS, layout.navigation.first())
        assertEquals(listOf(QuickAction.LOGS, QuickAction.CLEAN, QuickAction.VIDEOS), layout.tools.take(3))
        assertFalse(values.containsKey("NAVIGATION_ORDER")); assertFalse(values.containsKey("SHORTCUT_ORDER"))
        assertNotNull(values["TOOL_LAYOUT"])
        assertEquals(layout, helper().getToolLayout())
        assertTrue(helper().getIsLockPortrait()); assertFalse(helper().isAutomaticUpdateBlocked())
    }
    @Test fun oneSavedLayoutKeepsHolesAndBothRegionsAcrossHelperRecreation() {
        val saved = helper().getToolLayout()
        val draft = saved.move(ToolLayout.Place(true, 0), ToolLayout.Place(false, 0))
        assertEquals(saved, helper().getToolLayout()) // Dismiss/cancel has nothing to persist.
        helper().setToolLayout(draft)
        assertEquals(draft, helper().getToolLayout())
        assertNull(helper().getToolLayout().navigation[0])
    }
    @Test fun corruptLayoutRecoversToACompleteLayoutAndFreshPreferencesUseDefaults() {
        assertEquals(ToolLayout.defaults, helper().getToolLayout())
        values["TOOL_LAYOUT"] = "corrupt"
        val restored = helper().getToolLayout()
        assertEquals(ToolLayout.defaults, restored)
        assertEquals(restored, ToolLayout.decode(values["TOOL_LAYOUT"] as String))
    }
}
