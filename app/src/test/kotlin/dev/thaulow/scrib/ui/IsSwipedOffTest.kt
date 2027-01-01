package dev.thaulow.scrib.ui

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val BUTTON = Rect(left = 100f, top = 200f, right = 148f, bottom = 248f)
private const val THRESHOLD = 24f

class IsSwipedOffUpTest {
  @Test
  fun `not swiped off while the finger is still on the button`() {
    assertFalse(isSwipedOff(BUTTON, SwipeDirection.UP, posY = 220f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `not swiped off just above the button but inside the threshold`() {
    assertFalse(isSwipedOff(BUTTON, SwipeDirection.UP, posY = 190f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `not swiped off exactly at the threshold`() {
    assertFalse(isSwipedOff(BUTTON, SwipeDirection.UP, posY = 176f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `swiped off once past the threshold`() {
    assertTrue(isSwipedOff(BUTTON, SwipeDirection.UP, posY = 175f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `swiped off far above the bar`() {
    assertTrue(isSwipedOff(BUTTON, SwipeDirection.UP, posY = 0f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `swiping the wrong way never counts`() {
    assertFalse(isSwipedOff(BUTTON, SwipeDirection.UP, posY = 400f, thresholdPx = THRESHOLD))
  }
}

class IsSwipedOffDownTest {
  @Test
  fun `not swiped off while the finger is still on the button`() {
    assertFalse(isSwipedOff(BUTTON, SwipeDirection.DOWN, posY = 220f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `not swiped off just below the button but inside the threshold`() {
    assertFalse(isSwipedOff(BUTTON, SwipeDirection.DOWN, posY = 260f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `not swiped off exactly at the threshold`() {
    assertFalse(isSwipedOff(BUTTON, SwipeDirection.DOWN, posY = 272f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `swiped off once past the threshold`() {
    assertTrue(isSwipedOff(BUTTON, SwipeDirection.DOWN, posY = 273f, thresholdPx = THRESHOLD))
  }

  @Test
  fun `swiping the wrong way never counts`() {
    assertFalse(isSwipedOff(BUTTON, SwipeDirection.DOWN, posY = 0f, thresholdPx = THRESHOLD))
  }
}

class IsSwipedOffDegenerateBoundsTest {
  @Test
  fun `an unmeasured button is never swiped off`() {
    // Bounds start at Rect.Zero before the first layout pass.
    assertFalse(isSwipedOff(Rect.Zero, SwipeDirection.UP, posY = -100f, thresholdPx = THRESHOLD))
    assertFalse(isSwipedOff(Rect.Zero, SwipeDirection.DOWN, posY = 100f, thresholdPx = THRESHOLD))
  }
}

class SwipeThresholdTest {
  @Test
  fun `a downward swipe can finish within a gesture navigation inset`() {
    val room = 24f
    val threshold = swipeThreshold(SwipeDirection.DOWN, THRESHOLD, room)
    assertTrue(isSwipedOff(BUTTON, SwipeDirection.DOWN, posY = BUTTON.bottom + room - 1f, thresholdPx = threshold))
  }

  @Test
  fun `the full distance applies when there is room below`() {
    assertEquals(THRESHOLD, swipeThreshold(SwipeDirection.DOWN, THRESHOLD, roomBelowPx = 300f))
  }

  @Test
  fun `room below does not affect upward swipes`() {
    assertEquals(THRESHOLD, swipeThreshold(SwipeDirection.UP, THRESHOLD, roomBelowPx = 0f))
  }
}
