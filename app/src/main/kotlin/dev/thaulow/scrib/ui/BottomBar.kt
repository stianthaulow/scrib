package dev.thaulow.scrib.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val CHIP_SHOW_DELAY_MS = 200L

/** A button in the bar: what a tap on it does, and optionally a second action reached by swiping off it. */
internal data class BarAction(
  val label: String,
  val contentDescription: String,
  val icon: ImageVector,
  val onInvoke: () -> Unit,
  val enabled: Boolean = true,
  val swipeAction: SwipeAction? = null,
)

/**
 * A second action reachable from the same button by swiping off it, away from the bar, rather than
 * by spending another slot in the bar.
 */
internal data class SwipeAction(
  val label: String,
  val contentDescription: String,
  val icon: ImageVector,
  val onInvoke: () -> Unit,
)

@Composable
internal fun BottomBar(
  topRow: List<BarAction>,
  bottomRow: List<BarAction>,
  modifier: Modifier = Modifier,
) {
  val scope = rememberCoroutineScope()

  val actions = topRow + bottomRow
  val bounds =
    remember(topRow.size, bottomRow.size) {
      BarBoundsState(List(topRow.size) { 0 } + List(bottomRow.size) { 1 })
    }
  val interactionSources = remember(bounds) { List(actions.size) { MutableInteractionSource() } }

  val actionsRef by rememberUpdatedState(actions)
  var armedIdx by remember { mutableStateOf<Int?>(null) }
  var armedSwiped by remember { mutableStateOf(false) }

  Box(modifier = modifier.fillMaxWidth()) {
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .onGloballyPositioned { coords -> bounds.reportBar(coords) }
          .pointerInput(bounds) {
            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = false)

              fun hitTest(pos: Offset): Int? {
                val zones =
                  computeArmedZones(
                    bounds.tightBounds.toList(),
                    bounds.rowIndex,
                    bounds.barWidthPx.toFloat(),
                  ) ?: return null
                val idx = zones.indexOfFirst { it.contains(pos) }
                return if (idx >= 0) idx else null
              }

              var current: Int? = null
              // Last button actually under the finger; survives the finger leaving the bar so we
              // still know which button is being swiped off.
              var anchor: Int? = null
              var swiped = false
              val fullThresholdPx = SWIPE_THRESHOLD.toPx()
              val pressByIdx = HashMap<Int, CompletableDeferred<Boolean>>()
              var chipShown = false
              var pendingShow: Job? = null

              fun isSwipedOffAt(
                idx: Int?,
                pos: Offset,
              ): Boolean {
                if (idx == null) return false
                val action = actionsRef[idx]
                if (!action.enabled || action.swipeAction == null) return false
                val direction = if (bounds.rowIndex[idx] == 0) SwipeDirection.UP else SwipeDirection.DOWN
                val rect = bounds.tightBounds.getOrNull(idx) ?: return false
                val threshold = swipeThreshold(direction, fullThresholdPx, bounds.roomBelowPx)
                return isSwipedOff(rect, direction, pos.y, threshold)
              }

              fun startPress(idx: Int?) {
                if (idx == null) return
                if (!actionsRef[idx].enabled) return
                val interactionSource = interactionSources[idx]
                val press = PressInteraction.Press(Offset.Unspecified)
                val end = CompletableDeferred<Boolean>()
                pressByIdx[idx] = end
                scope.launch {
                  interactionSource.emit(press)
                  val release = end.await()
                  interactionSource.emit(
                    if (release) PressInteraction.Release(press) else PressInteraction.Cancel(press),
                  )
                }
              }

              fun endPress(
                idx: Int?,
                cancel: Boolean,
              ) {
                if (idx == null) return
                val end = pressByIdx.remove(idx) ?: return
                end.complete(!cancel)
              }

              try {
                val initial = hitTest(down.position)
                current = initial
                anchor = initial
                startPress(initial)
                pendingShow =
                  scope.launch {
                    delay(CHIP_SHOW_DELAY_MS)
                    chipShown = true
                    armedIdx = current
                    armedSwiped = swiped
                  }

                while (true) {
                  val event = awaitPointerEvent()
                  val change: PointerInputChange =
                    event.changes.firstOrNull { it.id == down.id } ?: continue
                  if (change.changedToUp()) {
                    val final = current
                    if (final != null && actionsRef[final].enabled) {
                      val action = if (swiped) actionsRef[final].swipeAction else null
                      if (action != null) action.onInvoke() else actionsRef[final].onInvoke()
                    }
                    endPress(current, cancel = false)
                    current = null
                    change.consume()
                    return@awaitEachGesture
                  }
                  if (change.isConsumed) {
                    return@awaitEachGesture
                  }
                  val hit = hitTest(change.position)
                  if (hit != null) anchor = hit
                  // Only a finger that has left every zone can be swiping off the bar.
                  val nextSwiped = hit == null && isSwipedOffAt(anchor, change.position)
                  val next = if (nextSwiped) anchor else hit
                  if (next != current) {
                    endPress(current, cancel = false)
                    current = next
                    startPress(next)
                  }
                  if (nextSwiped != swiped) {
                    swiped = nextSwiped
                    // The chip is the only signal that the button changed meaning, so show it
                    // straight away rather than waiting out the hold delay.
                    if (nextSwiped) {
                      pendingShow.cancel()
                      chipShown = true
                    }
                  }
                  if (chipShown) {
                    armedIdx = current
                    armedSwiped = swiped
                  }
                }
              } finally {
                pendingShow?.cancel()
                endPress(current, cancel = true)
                armedIdx = null
                chipShown = false
                swiped = false
              }
            }
          },
    ) {
      for ((row, rowActions) in listOf(topRow, bottomRow).withIndex()) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceEvenly,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          for ((i, action) in rowActions.withIndex()) {
            val idx = if (row == 0) i else topRow.size + i
            BarButton(action = action, interactionSource = interactionSources[idx], index = idx, bounds = bounds)
          }
        }
      }
    }

    PreviewChip(
      armedIdx = armedIdx,
      armedSwiped = armedSwiped,
      actions = actions,
      bounds = bounds,
      modifier = Modifier.align(Alignment.TopStart),
    )
  }
}
