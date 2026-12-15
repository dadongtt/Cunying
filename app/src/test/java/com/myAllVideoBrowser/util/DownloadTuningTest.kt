package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences

import com.myAllVideoBrowser.util.downloaders.DownloadKind
import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter
import org.junit.Assert.*
import org.junit.Test
import org.mockito.ArgumentMatchers.*
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class DownloadTuningTest {
    @Test fun candidateProofTimeoutIsConfigurableAndCannotExceedPlaylistTimeout() {
        assertEquals(8, DownloadTuning.Snapshot()[Parameter.CANDIDATE_PROBE])
        val short = DownloadTuning.Snapshot(mapOf(Parameter.CANDIDATE_PROBE to 20, Parameter.PLAYLIST to 5))
        assertEquals(5, short[Parameter.CANDIDATE_PROBE])
        assertEquals(5, short.maximum(Parameter.CANDIDATE_PROBE))
        assertEquals(3, short.minimum(Parameter.CANDIDATE_PROBE))
    }
    @Test fun defaultsAndBoundsRespectSettingsDependencies() {
        val defaults = DownloadTuning.Snapshot()
        assertTrue(defaults.automaticRefresh)
        assertEquals(5, defaults[Parameter.REFRESH_AFTER])
        assertEquals(10, defaults[Parameter.REFRESH_INTERVAL])
        assertEquals(1, defaults[Parameter.COOLDOWN])
        assertEquals(16, defaults.segmentSlots(16))
        assertEquals(4, defaults.recoverySlots(16))
        val saved = mapOf(Parameter.HOST to 12, Parameter.CALL to 15, Parameter.READ to 40,
            Parameter.REFRESH_AFTER to 50, Parameter.REFRESH_INTERVAL to 10)
        val limited = DownloadTuning.Snapshot(saved + (Parameter.GLOBAL to 1))
        assertEquals(1, limited.maximum(Parameter.HOST))
        assertEquals(1, limited.segmentSlots(16))
        assertEquals(1, limited.recoverySlots(16))
        assertEquals(40, limited.minimum(Parameter.CALL))
        assertEquals(40, limited[Parameter.CALL])
        assertEquals(50, limited[Parameter.REFRESH_INTERVAL])
        assertEquals(12, DownloadTuning.Snapshot(saved).recoverySlots(16))
    }

    @Test fun migrationKeepsExplicitSettingsAndRetiresTheTwoOldCounters() {
        val values = mutableMapOf<String, Any>("FAILURE_LIMIT" to 4, "ATTEMPTS" to 2,
            "STALL_LIMIT" to 60, "COOLDOWN" to 7, "REFRESH_INTERVAL" to 20)
        val context = preferencesContext(values)
        try {
            val upgraded = DownloadTuning.read(context)
            assertEquals(4, upgraded[Parameter.FAILURE_LIMIT])
            assertEquals(7, upgraded[Parameter.COOLDOWN])
            assertEquals(20, upgraded[Parameter.REFRESH_INTERVAL])
            assertFalse(values.containsKey("ATTEMPTS"))
            assertFalse(values.containsKey("STALL_LIMIT"))
            assertEquals(upgraded.diagnostic(), DownloadTuning.read(context).diagnostic())
        } finally { DownloadTuning.read(preferencesContext(mutableMapOf())) }
    }

    @Test fun aSavedOldAttemptCountBecomesTheSingleFailureLimit() {
        try {
            val upgraded = DownloadTuning.read(preferencesContext(mutableMapOf("ATTEMPTS" to 3)))
            assertEquals(3, upgraded[Parameter.FAILURE_LIMIT])
        } finally { DownloadTuning.read(preferencesContext(mutableMapOf())) }
    }

    @Test fun theGlobalLimitKeepsTheInstallDefaultWhenTheUserResetsTheirOverride() {
        val existing = preferencesContext(mutableMapOf())
        val fresh = preferencesContext(mutableMapOf(), initialSegmentLimit = 12)
        try {
            assertEquals(16, DownloadTuning.read(existing)[Parameter.GLOBAL])
            assertEquals(12, DownloadTuning.read(fresh)[Parameter.GLOBAL])
            DownloadTuning.save(existing, Parameter.GLOBAL, 9)
            DownloadTuning.save(fresh, Parameter.GLOBAL, 14)
            assertEquals(9, DownloadTuning.read(existing)[Parameter.GLOBAL])
            assertEquals(14, DownloadTuning.read(fresh)[Parameter.GLOBAL])
            DownloadTuning.reset(existing)
            DownloadTuning.reset(fresh)
            assertEquals(16, DownloadTuning.read(existing)[Parameter.GLOBAL])
            assertEquals(12, DownloadTuning.read(fresh)[Parameter.GLOBAL])
        } finally { DownloadTuning.read(preferencesContext(mutableMapOf())) }
    }

    private fun preferencesContext(values: MutableMap<String, Any>, initialSegmentLimit: Int = 16): Context {
        val context = mock(Context::class.java)
        val preferences = mock(SharedPreferences::class.java)
        val editor = mock(SharedPreferences.Editor::class.java)
        val appPreferences = mock(SharedPreferences::class.java)
        `when`(context.getSharedPreferences(SharedPrefHelper.PREF_KEY, Context.MODE_PRIVATE)).thenReturn(appPreferences)
        `when`(appPreferences.getInt(DownloadTuning.INITIAL_SEGMENT_LIMIT_KEY, 16)).thenReturn(initialSegmentLimit)
        `when`(context.getSharedPreferences("download_tuning", Context.MODE_PRIVATE)).thenReturn(preferences)
        `when`(preferences.contains(anyString())).thenAnswer { values.containsKey(it.getArgument<String>(0)) }
        `when`(preferences.getInt(anyString(), anyInt())).thenAnswer {
            values[it.getArgument<String>(0)] as? Int ?: it.getArgument<Int>(1)
        }
        `when`(preferences.getBoolean(anyString(), anyBoolean())).thenAnswer {
            values[it.getArgument<String>(0)] as? Boolean ?: it.getArgument<Boolean>(1)
        }
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.putInt(anyString(), anyInt())).thenAnswer {
            values[it.getArgument<String>(0)] = it.getArgument<Int>(1)
            editor
        }
        `when`(editor.putBoolean(anyString(), anyBoolean())).thenAnswer {
            values[it.getArgument<String>(0)] = it.getArgument<Boolean>(1)
            editor
        }
        `when`(editor.remove(anyString())).thenAnswer {
            values.remove(it.getArgument<String>(0))
            editor
        }
        `when`(editor.clear()).thenAnswer { values.clear(); editor }
        return context
    }

    @Test fun mixedLibraryCountsUseMimeAndExtension() {
        val kinds = List(700) { DownloadKind.fromFile("clip_$it.mp4") } +
            DownloadKind.fromFile("stored", "image/webp") +
            DownloadKind.fromFile("sound.ogg") + DownloadKind.fromFile("archive.zip")
        assertEquals(mapOf(DownloadKind.VIDEO to 700, DownloadKind.IMAGE to 1,
            DownloadKind.AUDIO to 1, DownloadKind.OTHER to 1), kinds.groupingBy { it }.eachCount())
    }
}
