package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.ToolLayout.Place
import org.junit.Assert.*
import org.junit.Test

class ShortcutOrderTest {
    private fun nav(index: Int) = Place(true, index)
    private fun tool(index: Int) = Place(false, index)
    private fun complete(layout: ToolLayout) {
        val all = layout.navigation.filterNotNull() + layout.tools
        assertEquals(5, layout.navigation.size)
        assertEquals(QuickAction.entries.toSet(), all.toSet())
        assertEquals(QuickAction.entries.size, all.size)
    }
    @Test fun oldDefaultAndCustomRelativeOrderMigrateWithoutObsoleteTools() {
        assertEquals(ToolLayout.defaults, ToolLayout.migrate(listOf("settings", "exit", "home", "back", "forward", "browser", "downloads"), emptyList()))
        val custom = ToolLayout.migrate(listOf("exit", "downloads", "settings", "forward", "home", "browser", "back"), listOf("LOGS", "NAVIGATION", "DOWNLOAD_SETTINGS", "CLEAN"))
        assertEquals(listOf(QuickAction.DOWNLOADS, QuickAction.FORWARD, QuickAction.HOME, QuickAction.TABS, QuickAction.BACK), custom.navigation)
        assertEquals(listOf(QuickAction.LOGS, QuickAction.CLEAN), custom.tools.take(2))
        assertTrue(custom.tools.contains(QuickAction.LOCK_PORTRAIT)); complete(custom)
    }
    @Test fun corruptedKeysDoNotShiftEmptySlotsAndNewActionsGoOnlyToTools() {
        val layout = ToolLayout.normalize(listOf(null, "LOGS", "LOGS", "removed", null), listOf("CLEAN", "CLEAN", "LOGS", "unknown"))
        assertEquals(listOf(null, QuickAction.LOGS, null, null, null), layout.navigation)
        assertEquals(QuickAction.CLEAN, layout.tools.first()); complete(layout)
        assertEquals(layout, ToolLayout.decode(layout.encode()))
        assertNull(ToolLayout.decode("broken"))
        assertNull(ToolLayout.decode("{\"version\":99}"))
    }
    @Test fun navigationToGridLeavesAHoleThatSurvivesRoundTripWithoutMutatingSavedLayout() {
        val saved = ToolLayout.defaults
        val moved = saved.move(nav(0), tool(2))
        assertNull(moved.navigation[0])
        assertEquals(saved.navigation.drop(1), moved.navigation.drop(1))
        assertEquals(QuickAction.BACK, moved.tools[2])
        assertEquals(QuickAction.BACK, saved.navigation[0])
        assertEquals(moved, ToolLayout.decode(moved.encode())); complete(moved)
    }
    @Test fun toolToOccupiedSlotSwapsDisplacedActionBackIntoItsOldGridPosition() {
        val original = ToolLayout.defaults
        val moved = original.move(tool(3), nav(1))
        assertEquals(original.tools[3], moved.navigation[1])
        assertEquals(original.navigation[1], moved.tools[3])
        assertEquals(original.tools.size, moved.tools.size); complete(moved)
    }
    @Test fun toolToEmptySlotAndNavigationSwapsPreserveAllFiveSlotPositions() {
        val empty = ToolLayout.defaults.move(nav(2), tool(0))
        val filled = empty.move(tool(1), nav(2))
        assertEquals(empty.tools[1], filled.navigation[2])
        assertEquals(empty.tools.size - 1, filled.tools.size)
        val swapped = empty.move(nav(0), nav(2))
        assertNull(swapped.navigation[0]); assertEquals(QuickAction.BACK, swapped.navigation[2]); complete(swapped); complete(filled)
    }
    @Test fun gridMovesAndTapSwapsKeepTheOtherRelativeOrder() {
        val original = ToolLayout.defaults
        val moved = original.move(tool(0), tool(1))
        assertEquals(listOf(original.tools[1], original.tools[0]), moved.tools.take(2))
        assertEquals(original.tools.drop(2), moved.tools.drop(2))
        val swapped = original.move(tool(0), tool(4), swapTools = true)
        assertEquals(original.tools[4], swapped.tools[0]); assertEquals(original.tools[0], swapped.tools[4]); complete(swapped)
    }
    @Test fun fixedMenuAndInvalidOrEmptySourcesCannotMoveOrLoseAnAction() {
        val layout = ToolLayout.defaults.move(nav(0), tool(0))
        assertEquals(layout, layout.move(nav(0), tool(1)))
        assertEquals(layout, layout.move(nav(5), tool(1)))
        assertEquals(layout, layout.move(tool(1), nav(5)))
        assertEquals(layout, layout.move(tool(-1), nav(0)))
        assertEquals(layout, layout.move(tool(0), tool(layout.tools.size + 1)))
    }
    @Test fun manyCrossRegionMovesKeepExactlyOneCopyAndAllEmptySlotsRemainOnRestart() {
        var layout = ToolLayout.defaults
        val random = java.util.Random(49)
        repeat(1000) {
            val from = if (random.nextBoolean()) nav(random.nextInt(6)) else tool(random.nextInt(layout.tools.size))
            val to = if (random.nextBoolean()) nav(random.nextInt(6)) else tool(random.nextInt(layout.tools.size + 1))
            layout = layout.move(from, to); complete(layout)
            assertEquals(layout, ToolLayout.decode(layout.encode()))
        }
        val empty = ToolLayout.normalize(List(5) { null }, emptyList())
        assertEquals(List<QuickAction?>(5) { null }, ToolLayout.decode(empty.encode())!!.navigation)
    }
}
