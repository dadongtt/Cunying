package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class ToolbarScrollGestureTest {
    @Test fun parentConsumptionIsNotAlsoAppliedToThePage() {
        val finger = FingerScrollCoordinates()
        finger.begin(1000f, 500f)
        assertEquals(20, finger.delta(980f))
        assertEquals(500f, finger.move(980f, 20), .001f)
        assertEquals(480f, finger.move(950f, 10), .001f)
        assertEquals(470f, finger.move(940f, 0), .001f)
        // Finger moved 60px: toolbar consumed 30px and the page consumed 30px.
        assertEquals(30f, 500f - finger.localY, .001f)
    }
    @Test fun smallReverseMotionDoesNotBounceTheToolbar() {
        val gate = ToolbarScrollGesture(24f)
        assertEquals(15, gate.filter(15))
        repeat(5) { assertEquals(0, gate.filter(-3)) }
        assertEquals(-10, gate.filter(-10)) // Only the current 10px, not a 25px catch-up jump.
        assertEquals(-5, gate.filter(-5))
        assertEquals(0, gate.filter(2))
        assertEquals(-3, gate.filter(-3))
    }
    @Test fun nextTouchStartsWithNoOldDirectionOrCoordinates() {
        val gate = ToolbarScrollGesture(24f)
        gate.filter(100); gate.reset()
        assertEquals(-2, gate.filter(-2))
        val finger = FingerScrollCoordinates()
        finger.begin(900f, 300f); finger.move(800f, 50)
        finger.begin(500f, 200f)
        assertEquals(200f, finger.move(480f, 20), .001f)
    }
    @Test fun playerControlsAndHorizontalWidgetsAreExcludedFromHistorySwipes() {
        val script = HistorySwipeGesture.targetGuardScript(10f, 20f, 100)
        assertTrue(script.contains(".dplayer"))
        assertTrue(script.contains("[role=\"slider\"]"))
        assertTrue(script.contains("scrollWidth>el.clientWidth"))
    }
}
