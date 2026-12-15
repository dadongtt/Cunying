package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class HistorySwipeGestureTest {
    private fun gesture() = HistorySwipeGesture(12f,96f).apply { start(0f,0f,0) }

    @Test fun rightSwipeUsesOnlyExistingBackHistoryAndFiresOnce() {
        val swipe=gesture()
        assertTrue(swipe.move(130f,5f,150,1,{ true }) { it == -1 })
        assertEquals(-1,swipe.end(140f,6f,250))
        assertNull(swipe.end(140f,6f,300))
    }

    @Test fun leftSwipeUsesOnlyExistingForwardHistory() {
        val swipe=gesture()
        assertTrue(swipe.move(-130f,5f,150,1,{ true }) { it == 1 })
        assertEquals(1,swipe.end(-140f,6f,250))
    }

    @Test fun noMatchingHistoryDoesNotClaimTheTouchOrNavigate() {
        val backOnly=gesture()
        assertFalse(backOnly.move(-200f,0f,150,1,{ true }) { it == -1 })
        assertNull(backOnly.end(-200f,0f,200))
        val empty=gesture()
        assertFalse(empty.move(200f,0f,150,1,{ true }) { false })
        assertNull(empty.end(200f,0f,200))
    }

    @Test fun verticalScrollCannotTurnIntoANavigationMidGesture() {
        val swipe=gesture()
        assertFalse(swipe.move(5f,70f,100,1,{ error("Vertical scroll must not inspect the horizontal gesture target") }) {
            error("Vertical scroll must not query navigation history")
        })
        assertTrue(swipe.vertical)
        assertFalse(swipe.move(250f,80f,200,1,{ true }) { error("Vertical scroll must stay with the webpage") })
        assertNull(swipe.end(260f,80f,250))
    }

    @Test fun horizontalControlsAndUnresolvedTargetsAreLeftToTheWebpage() {
        val swipe=gesture()
        assertFalse(swipe.move(200f,0f,150,1,{ false }) { error("Protected targets must not query navigation history") })
        assertNull(swipe.end(210f,0f,250))
    }

    @Test fun tapsSmallDragsAndDiagonalsDoNotNavigate() {
        val tap=gesture()
        assertFalse(tap.move(5f,2f,100,1,{ error("A tap must not inspect the target") }) {
            error("A tap must not query navigation history")
        })
        assertNull(tap.end(5f,2f,200))
        val small=gesture()
        assertTrue(small.move(40f,0f,100,1,{ true }) { true })
        assertNull(small.end(50f,0f,200))
        val diagonal=gesture()
        assertFalse(diagonal.move(100f,70f,100,1,{ true }) { error("A diagonal drag must not query navigation history") })
        assertNull(diagonal.end(150f,100f,200))
    }

    @Test fun pinchLongPressAndCanceledStreamsDoNotNavigate() {
        val pinch=gesture()
        assertTrue(pinch.move(120f,0f,100,1,{ true }) { true })
        assertFalse(pinch.move(150f,0f,150,2,{ true }) { true })
        assertNull(pinch.end(200f,0f,200))
        val held=gesture()
        assertFalse(held.move(200f,0f,1100,1,{ true }) { true })
        assertNull(held.end(200f,0f,1200))
        val canceled=gesture()
        canceled.move(120f,0f,100,1,{ true }) { true }
        canceled.cancel()
        assertNull(canceled.end(200f,0f,200))
    }

    @Test fun reversingDirectionBeforeReleaseDoesNotAccidentallyNavigate() {
        val swipe=gesture()
        assertTrue(swipe.move(120f,0f,100,1,{ true }) { true })
        assertNull(swipe.end(-150f,0f,250))
    }

    @Test fun acceptedHorizontalSwipeQueriesItsDirectionOnceBeforeRelease() {
        val swipe = gesture()
        val requested = mutableListOf<Int>()
        val hasHistory: (Int) -> Boolean = { requested.add(it); true }
        assertTrue(swipe.move(-45f, 5f, 100, 1, { true }, hasHistory))
        assertTrue(swipe.move(-130f, 5f, 150, 1, { error("An owned gesture already has an approved target") }, hasHistory))
        assertEquals(listOf(1), requested)
        assertEquals(1, swipe.end(-140f, 6f, 250))
    }
}
