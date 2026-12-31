package dev.thaulow.scrib.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt

internal val CHIP_VERTICAL_GAP = 8.dp
internal const val CHIP_FADE_MS = 100
internal val CHIP_SLIDE_OFFSET = 4.dp
internal const val CHIP_MOVE_MS = 120
internal val CHIP_MAX_WIDTH = 200.dp

/** How far past a button's edge the finger has to travel before its promoted action takes over. */
internal val PROMOTE_SWIPE_THRESHOLD = 24.dp

/** Corner icon marking a button that has a promoted action. */
private val PROMOTED_ICON_SIZE = 12.dp
private val PROMOTED_ICON_INSET = 4.dp
private const val PROMOTED_ICON_ALPHA = 0.35f

internal enum class PromoteDirection { UP, DOWN }

/**
 * A second action reachable from the same button by swiping off it in [direction], rather than by
 * spending another slot in the bar.
 */
internal data class PromotedAction(
  val label: String,
  val contentDescription: String,
  val icon: ImageVector,
  val direction: PromoteDirection,
  val onInvoke: () -> Unit,
)

internal data class BarButtonSpec(
  val label: String,
  val contentDescription: String,
  val enabled: Boolean,
  val onInvoke: () -> Unit,
  val icon: ImageVector,
  val interactionSource: MutableInteractionSource,
  val promoted: PromotedAction? = null,
)

@Stable
internal class BarBoundsState(
  rowIndex: List<Int>,
) {
  val rowIndex: List<Int> = rowIndex.toList()
  val tightBounds = mutableStateListOf<Rect>().apply { repeat(rowIndex.size) { add(Rect.Zero) } }
  private val lastButtonCoords: MutableList<LayoutCoordinates?> = MutableList(rowIndex.size) { null }
  private var barCoords: LayoutCoordinates? = null
  var barWidthPx by mutableIntStateOf(0)
    private set

  /** Space between the bar and the bottom of the screen. */
  var roomBelowPx = 0f
    private set

  fun reportBar(coords: LayoutCoordinates) {
    barCoords = coords
    barWidthPx = coords.size.width
    if (coords.isAttached) {
      val root = coords.findRootCoordinates()
      roomBelowPx = root.size.height - root.localBoundingBoxOf(coords, clipBounds = false).bottom
    }
    lastButtonCoords.forEachIndexed { i, bc ->
      if (bc != null && bc.isAttached && coords.isAttached) {
        tightBounds[i] = coords.localBoundingBoxOf(bc, clipBounds = false)
      }
    }
  }

  fun reportButton(
    index: Int,
    coords: LayoutCoordinates,
  ) {
    if (index !in lastButtonCoords.indices) return
    lastButtonCoords[index] = coords
    val bar = barCoords
    if (bar != null && bar.isAttached && coords.isAttached) {
      tightBounds[index] = bar.localBoundingBoxOf(coords, clipBounds = false)
    }
  }
}

internal fun computeArmedZones(
  tightBounds: List<Rect>,
  rowIndex: List<Int>,
  barWidthPx: Float,
): List<Rect>? {
  if (tightBounds.isEmpty() || tightBounds.size != rowIndex.size) return null
  if (tightBounds.any { it.width <= 0f || it.height <= 0f }) return null
  if (barWidthPx <= 0f) return null
  val zones = MutableList(tightBounds.size) { Rect.Zero }
  val byRow = rowIndex.indices.groupBy { rowIndex[it] }
  for ((_, indices) in byRow) {
    val sorted = indices.sortedBy { tightBounds[it].center.x }
    for ((order, idx) in sorted.withIndex()) {
      val rect = tightBounds[idx]
      val left =
        if (order == 0) {
          0f
        } else {
          val prev = sorted[order - 1]
          (tightBounds[idx].center.x + tightBounds[prev].center.x) / 2f
        }
      val right =
        if (order == sorted.lastIndex) {
          barWidthPx
        } else {
          val next = sorted[order + 1]
          (tightBounds[idx].center.x + tightBounds[next].center.x) / 2f
        }
      zones[idx] = Rect(left, rect.top, right, rect.bottom)
    }
  }
  return zones
}

/**
 * True once [posY] has cleared [rect] by [thresholdPx] in [direction].
 *
 * The swipe has to leave the button *outward*, away from the bar — up from the top row, down from
 * the bottom row — so it can never be confused with sliding sideways to a neighbouring button.
 */
internal fun isPromoted(
  rect: Rect,
  direction: PromoteDirection,
  posY: Float,
  thresholdPx: Float,
): Boolean {
  if (rect.height <= 0f) return false
  return when (direction) {
    PromoteDirection.UP -> posY < rect.top - thresholdPx
    PromoteDirection.DOWN -> posY > rect.bottom + thresholdPx
  }
}

/**
 * How far a swipe in [direction] has to go. With gesture navigation and no keyboard there is only
 * about [thresholdPx] below the bar, so a downward swipe must settle for half of what is there.
 */
internal fun promoteThreshold(
  direction: PromoteDirection,
  thresholdPx: Float,
  roomBelowPx: Float,
): Float =
  when (direction) {
    PromoteDirection.UP -> thresholdPx
    PromoteDirection.DOWN -> minOf(thresholdPx, roomBelowPx / 2f).coerceAtLeast(0f)
  }

@Composable
internal fun BarButton(
  spec: BarButtonSpec,
  index: Int,
  bounds: BarBoundsState,
  modifier: Modifier = Modifier,
) {
  val indication = LocalIndication.current
  val rippleModifier =
    if (spec.enabled) {
      Modifier.indication(spec.interactionSource, indication)
    } else {
      Modifier
    }
  Box(
    modifier =
      modifier
        .size(48.dp)
        .semantics(mergeDescendants = true) {
          contentDescription = spec.contentDescription
          role = Role.Button
          if (!spec.enabled) {
            disabled()
          } else {
            onClick(label = spec.label) {
              spec.onInvoke()
              true
            }
            // The promoted action is only reachable by swiping, which a screen reader user
            // cannot perform on the bar; expose it as a custom action so it stays available.
            val promoted = spec.promoted
            if (promoted != null) {
              customActions =
                listOf(
                  CustomAccessibilityAction(promoted.contentDescription) {
                    promoted.onInvoke()
                    true
                  },
                )
            }
          }
        }.then(rippleModifier)
        .onGloballyPositioned { coords -> bounds.reportButton(index, coords) },
    contentAlignment = Alignment.Center,
  ) {
    val tint =
      if (spec.enabled) {
        LocalContentColor.current
      } else {
        LocalContentColor.current.copy(alpha = 0.38f)
      }
    Icon(
      imageVector = spec.icon,
      contentDescription = null,
      tint = tint,
    )
    if (spec.promoted != null) {
      Icon(
        imageVector = spec.promoted.icon,
        contentDescription = null,
        modifier =
          Modifier
            .align(Alignment.TopEnd)
            .padding(PROMOTED_ICON_INSET)
            .size(PROMOTED_ICON_SIZE),
        tint = LocalContentColor.current.copy(alpha = PROMOTED_ICON_ALPHA),
      )
    }
  }
}

@Composable
internal fun PreviewChip(
  armedIdx: Int?,
  armedPromoted: Boolean,
  specs: List<BarButtonSpec>,
  bounds: BarBoundsState,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  var chipWidth by remember { mutableIntStateOf(0) }
  var chipHeight by remember { mutableIntStateOf(0) }
  val gapPx = with(density) { CHIP_VERTICAL_GAP.roundToPx() }

  // Held past disarm so the fade-out keeps the label it had rather than snapping.
  var lastIdx by remember { mutableStateOf<Int?>(null) }
  var lastPromoted by remember { mutableStateOf(false) }
  if (armedIdx != null) {
    lastIdx = armedIdx
    lastPromoted = armedPromoted
  }
  val displayIdx = armedIdx ?: lastIdx
  val displayPromoted = if (armedIdx != null) armedPromoted else lastPromoted

  val displayLabel: String
  val displayEnabled: Boolean
  val displayCenterX: Float
  if (displayIdx != null && displayIdx in specs.indices && displayIdx in bounds.tightBounds.indices) {
    val spec = specs[displayIdx]
    val rect = bounds.tightBounds[displayIdx]
    displayLabel = if (displayPromoted) spec.promoted?.label ?: spec.label else spec.label
    displayEnabled = spec.enabled
    displayCenterX = rect.center.x
  } else {
    displayLabel = ""
    displayEnabled = true
    displayCenterX = 0f
  }

  val barWidthPx = bounds.barWidthPx
  val targetX =
    run {
      val unclamped = displayCenterX - chipWidth / 2f
      val maxX = max(0f, (barWidthPx - chipWidth).toFloat())
      unclamped.coerceIn(0f, maxX)
    }
  val animatedX by animateFloatAsState(
    targetValue = targetX,
    animationSpec = tween(CHIP_MOVE_MS),
    label = "chip-x",
  )

  Box(
    modifier =
      modifier
        .offset { IntOffset(animatedX.roundToInt(), -(chipHeight + gapPx)) }
        .onSizeChanged {
          chipWidth = it.width
          chipHeight = it.height
        }.semantics { hideFromAccessibility() },
  ) {
    AnimatedVisibility(
      visible = armedIdx != null,
      enter =
        fadeIn(tween(CHIP_FADE_MS)) +
          slideInVertically(tween(CHIP_FADE_MS)) {
            with(density) { CHIP_SLIDE_OFFSET.roundToPx() }
          },
      exit = fadeOut(tween(CHIP_FADE_MS)),
    ) {
      val labelColor =
        if (displayEnabled) {
          MaterialTheme.colorScheme.onSurface
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        }
      Surface(
        shape = MaterialTheme.shapes.small,
        tonalElevation = 2.dp,
      ) {
        Text(
          text = displayLabel,
          modifier =
            Modifier
              .widthIn(max = CHIP_MAX_WIDTH)
              .padding(horizontal = 12.dp, vertical = 6.dp),
          style = MaterialTheme.typography.labelMedium,
          color = labelColor,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}
