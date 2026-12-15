package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class PullRefreshGestureTest {
    @Test fun reachesTheFixedThresholdOnReleaseAndOnlyRefreshesOnce() {
        val gesture = PullRefreshGesture(10f, 72f)
        gesture.start(50f, 100f, true)
        assertTrue(gesture.move(50f, 136f, true, 1) { true })
        assertEquals(0.5f, gesture.progress, 0.001f)
        assertTrue(gesture.move(50f, 172f, true, 1) { true })
        assertEquals(1f, gesture.progress, 0.001f)
        assertTrue(gesture.release(172f))
        assertFalse(gesture.release(172f))
    }
    @Test fun shortPullDoesNotRefresh() {
        val gesture = PullRefreshGesture(10f, 72f)
        gesture.start(50f, 100f, true)
        gesture.move(50f, 171f, true, 1) { true }
        assertFalse(gesture.release(171f))
    }
    @Test fun pullingBackBeforeReleaseDisarmsRefresh() {
        val gesture = PullRefreshGesture(10f, 72f)
        gesture.start(50f, 100f, true)
        gesture.move(50f, 190f, true, 1) { true }
        assertEquals(1f, gesture.progress, 0.001f)
        gesture.move(50f, 136f, true, 1) { true }
        assertEquals(0.5f, gesture.progress, 0.001f)
        assertFalse(gesture.release(136f))
    }
    @Test fun reachingTopDuringAnExistingScrollDoesNotRefresh() {
        val gesture = PullRefreshGesture(10f, 72f)
        gesture.start(50f, 100f, false)
        assertFalse(gesture.move(50f, 800f, true, 1) { error("Ordinary scrolling must not inspect the pull-to-refresh target") })
        assertFalse(gesture.release(800f))
    }

    @Test fun onlyADownwardPullChecksThePageTarget() {
        val gesture = PullRefreshGesture(10f, 72f)
        gesture.start(50f, 100f, true)
        assertFalse(gesture.move(51f, 103f, true, 1) { error("A tap must not inspect the target") })
        assertTrue(gesture.move(51f, 142f, true, 1) { true })
        assertTrue(gesture.move(51f, 172f, true, 1) { error("An owned pull already has an approved target") })
        assertTrue(gesture.release(172f))
    }
    @Test fun videoControlsAndMultipleFingersDoNotRefresh() {
        val gesture = PullRefreshGesture(10f, 72f)
        gesture.start(50f, 100f, true)
        assertFalse(gesture.move(50f, 500f, true, 1) { false })
        assertFalse(gesture.release(500f))
        gesture.start(50f, 100f, true)
        gesture.move(50f, 400f, true, 1) { true }
        assertFalse(gesture.move(50f, 500f, true, 2) { true })
        assertFalse(gesture.release(500f))
    }
    @Test fun horizontalGestureDoesNotBecomeARefresh() {
        val gesture = PullRefreshGesture(10f, 72f)
        gesture.start(50f, 100f, true)
        assertFalse(gesture.move(150f, 110f, true, 1) { true })
        assertFalse(gesture.move(150f, 700f, true, 1) { true })
        assertFalse(gesture.release(700f))
    }
}
