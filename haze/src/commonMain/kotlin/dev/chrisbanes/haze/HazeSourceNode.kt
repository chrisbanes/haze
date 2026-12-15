// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class, ExperimentalHazeApi::class, ExperimentalAtomicApi::class)

package dev.chrisbanes.haze

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.ObserverHandle
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.updateLayerBlock
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.toSize
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Marks Haze APIs that are experimental and may change without notice. */
@RequiresOptIn(message = "Experimental Haze API", level = RequiresOptIn.Level.WARNING)
public annotation class ExperimentalHazeApi

internal enum class HazeTraversableNodeKeys {
  Effect,
  Source,
}

internal class HazeSourceNode(
  state: HazeState,
  zIndex: Float = 0f,
  key: Any? = null,
  inputSharing: HazeInputSharing = HazeInputSharing.Never,
  inputSharingOutsets: LayerOutsets = LayerOutsets.Zero,
) : Modifier.Node(),
  CompositionLocalConsumerModifierNode,
  GlobalPositionAwareModifierNode,
  LayoutAwareModifierNode,
  LayoutModifierNode,
  DrawModifierNode,
  TraversableNode,
  ObserverModifierNode {

  override val traverseKey: Any
    get() = HazeTraversableNodeKeys.Source

  internal val area = HazeArea()

  init {
    area.zIndex = zIndex
  }

  internal var zIndex: Float = zIndex
    set(value) {
      field = value
      area.zIndex = value
    }

  internal var state: HazeState = state
    set(value) {
      if (value === field) return
      val attachedToState = area in field.areas
      if (attachedToState) {
        // Detach ourselves from the old HazeState
        field.removeArea(area)
      }
      field = value
      if (attachedToState) {
        // Finally re-attach ourselves to the new state
        value.addArea(area)
      }
      if (isAttached) {
        onObservedReadsChanged()
        invalidateDraw()
        invalidatePlacement()
      }
    }

  internal var key: Any?
    get() = area.key
    set(value) {
      area.key = value
    }

  init {
    this.key = key
  }

  // State, so draw observes it: invalidateDraw() alone does not re-run this node's draw.
  internal var inputSharing: HazeInputSharing by mutableStateOf(inputSharing)
  internal var inputSharingOutsets: LayerOutsets by mutableStateOf(inputSharingOutsets)

  private var hasCaptureDemand = false

  private var preDrawJob: Job? = null
  private var regularPreDrawPending = false
  private var snapshotApplyPending = false
  private var snapshotApplyObserver: ObserverHandle? = null

  /**
   * We manually invalidate when things have changed
   */
  override val shouldAutoInvalidate: Boolean = false

  override fun onAttach() {
    HazeLogger.d(TAG) { "onAttach. Adding HazeArea: $area" }
    state.addArea(area)
    clearHazeAreaLayerOnStop()

    onObservedReadsChanged()
  }

  override fun onObservedReadsChanged() {
    var observedCaptureDemand = false
    observeReads {
      observedCaptureDemand = state.hasSourceDemand
      // Observe pre-draw listeners only. Position is now updated directly in onPositioned.
      if (area.preDrawListeners.isEmpty()) {
        disablePreDrawListener()
      } else {
        enablePreDrawListener()
      }
    }
    if (hasCaptureDemand != observedCaptureDemand) {
      hasCaptureDemand = observedCaptureDemand
      if (hasCaptureDemand) {
        invalidateDraw()
      } else {
        area.releaseLayer()
      }
    }
  }

  override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) {
      // Isolate captures from sibling redraws. Observing demand in placement also recreates
      // the layer when capture resumes, invalidating its parent so this source draws before
      // a reattached sibling effect tries to consume it.
      if (state.hasSourceDemand && area.hasCaptureDemand) {
        placeable.placeWithLayer(0, 0)
      } else {
        placeable.place(0, 0)
      }
    }
  }

  private fun enablePreDrawListener() {
    if (area.preDrawListeners.any { it.needsSnapshotApplyObservation(area) }) {
      enableSnapshotApplyObserver()
    } else {
      disableSnapshotApplyObserver()
    }
    schedulePreDraw()
  }

  private fun enableSnapshotApplyObserver() {
    if (snapshotApplyObserver != null || !isAttached) return

    val nodeScope = coroutineScope
    // Per registration: a launch cancelled by detach must not leave a later registration gated.
    val dispatchPending = AtomicBoolean(false)

    // Store a sentinel before registering: Snapshot.registerApplyObserver advances the global
    // snapshot and can synchronously re-enter this node via onObservedReadsChanged().
    snapshotApplyObserver = RegisteringSnapshotApplyObserver
    // Descendant layer-property changes may not redraw this node, but their snapshot writes
    // still need to refresh effects hosted in another window, and on API 31 effects in the same
    // window too (see observesSameWindowSourceSnapshots).
    val handle = try {
      Snapshot.registerApplyObserver { _, _ ->
        if (!isAttached) return@registerApplyObserver
        if (!dispatchPending.compareAndSet(false, true)) return@registerApplyObserver

        nodeScope.launch {
          dispatchPending.store(false)
          if (isAttached) {
            schedulePreDraw(snapshotApplied = true)
          }
        }
      }
    } catch (t: Throwable) {
      if (snapshotApplyObserver === RegisteringSnapshotApplyObserver) {
        snapshotApplyObserver = null
      }
      throw t
    }

    if (snapshotApplyObserver === RegisteringSnapshotApplyObserver && isAttached) {
      snapshotApplyObserver = handle
    } else {
      if (snapshotApplyObserver === RegisteringSnapshotApplyObserver) {
        snapshotApplyObserver = null
      }
      handle.dispose()
    }
  }

  private fun disableSnapshotApplyObserver() {
    snapshotApplyObserver?.dispose()
    snapshotApplyObserver = null
  }

  private fun schedulePreDraw(snapshotApplied: Boolean = false) {
    if (!isAttached || area.preDrawListeners.isEmpty()) return
    if (snapshotApplied) {
      snapshotApplyPending = true
    } else {
      regularPreDrawPending = true
    }
    if (preDrawJob?.isActive != true) {
      preDrawJob = launchPreDraw()
    }
  }

  private fun launchPreDraw(): Job = coroutineScope.launch {
    withFrameNanos {
      HazeLogger.d(TAG) { "onPreDraw" }
      val regularPreDraw = regularPreDrawPending
      val snapshotApplied = snapshotApplyPending
      regularPreDrawPending = false
      snapshotApplyPending = false
      area.notifyPreDrawListeners(
        regularPreDraw = regularPreDraw,
        snapshotApplied = snapshotApplied,
      )
    }
  }

  private fun disablePreDrawListener() {
    disableSnapshotApplyObserver()
    regularPreDrawPending = false
    snapshotApplyPending = false
    preDrawJob?.cancel()
    preDrawJob = null
  }

  override fun onPlaced(coordinates: LayoutCoordinates) {
    Snapshot.withoutReadObservation {
      // onPlaced is needed before first draw because onGloballyPositioned can arrive
      // after screenshot tests capture the first frame (#433).
      //
      // Lazy-list scroll can update local/root positions every placement while
      // onGloballyPositioned is too sparse for sticky haze headers (#994). Keep
      // screen coordinates guarded/authoritative via onGloballyPositioned, but
      // allow local coordinates to refresh from placement.
      onPositioned(
        coordinates = coordinates,
        source = "onPlaced",
        updateScreenPosition = area.coordinates.screenPosition.isUnspecified,
      )
      // A lazy child can change its own layer during placement without re-recording this source.
      // Legacy software effects need a fresh source layer and content version for the next blur.
      if (shouldRefreshHazeSourceLayerOnPlacement() && area.contentLayer != null) {
        area.releaseLayer()
        invalidateDraw()
      }
    }
  }

  override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
    onPositioned(
      coordinates = coordinates,
      source = "onGloballyPositioned",
      updateScreenPosition = true,
    )
  }

  private fun onPositioned(
    coordinates: LayoutCoordinates,
    source: String,
    updateScreenPosition: Boolean,
  ) {
    if (!isAttached) {
      // This shouldn't happen, but it does...
      // https://github.com/chrisbanes/haze/issues/665
      return
    }

    area.updateLayoutCoordinates(coordinates)
    // Write both local and screen positions so effects can use either coordinate space
    area.coordinates.localPosition = coordinates.positionInRoot()
    if (updateScreenPosition) {
      area.coordinates.screenPosition = coordinates.safePositionOnScreen()
    }
    area.size = coordinates.size.toSize()
    area.windowId = getWindowId()

    HazeLogger.d(TAG) {
      "$source: localPosition=${area.coordinates.localPosition}, " +
        "screenPosition=${area.coordinates.screenPosition}, size=${area.size}"
    }
  }

  override fun ContentDrawScope.draw() {
    var isContentDrawing = false
    try {
      HazeLogger.d(TAG) { "start draw()" }

      if (!isAttached) {
        // This shouldn't happen, but it does...
        // https://github.com/chrisbanes/haze/issues/665
        return
      }

      if (!hasCaptureDemand || !area.hasCaptureDemand) {
        area.releaseLayer()
        drawContentSafely()
        return
      }

      isContentDrawing = true
      area.contentDrawing = true

      if (size.minDimension.roundToInt() >= 1) {
        val graphicsContext = currentValueOf(LocalGraphicsContext)

        val contentLayer = area.contentLayer
          ?.takeUnless { it.isReleased }
          ?: graphicsContext.createGraphicsLayer().also {
            area.contentLayer = it
            HazeLogger.d(TAG) { "Updated contentLayer in HazeArea: $area" }
          }

        // Reads the consumer count, so crossing the sharing threshold redraws this source. Every
        // draw sets the strategy and outsets, so deactivating restores normal compositing.
        val sharing = inputSharing.isActive(area.captureConsumerCount)
        // Offscreen, so the content renders once for the window and every effect.
        contentLayer.compositingStrategy = if (sharing) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        val outsets = if (sharing) inputSharingOutsets else LayerOutsets.Zero
        // Rounded outward, so the declared outsets are never cut short.
        val left = ceil(outsets.left.toPx()).toInt()
        val top = ceil(outsets.top.toPx()).toInt()
        val right = ceil(outsets.right.toPx()).toInt()
        val bottom = ceil(outsets.bottom.toPx()).toInt()
        contentLayer.setOutsets(left, top, right, bottom)
        val outsetBounds = if (left == 0 && top == 0 && right == 0 && bottom == 0) {
          null
        } else {
          Rect(-left.toFloat(), -top.toFloat(), size.width + right, size.height + bottom)
        }
        area.inputBounds = outsetBounds

        // First we draw the composable content into a graphics layer
        trace("HazeSource.record") {
          contentLayer.record {
            if (outsetBounds != null) {
              // Offscreen clips to the layer bounds, but Skia doesn't clip to its outsets. Clip
              // explicitly, so every platform agrees.
              clipRect(outsetBounds.left, outsetBounds.top, outsetBounds.right, outsetBounds.bottom) {
                this@draw.drawContentSafely()
              }
            } else {
              this@draw.drawContentSafely()
            }
            HazeLogger.d(TAG) { "Drawn content into layer: $contentLayer" }
          }
        }

        area.contentVersion++

        // Now we draw `content` into the window canvas
        drawLayer(contentLayer)
        HazeLogger.d(TAG) { "Drawn layer to canvas: $contentLayer" }
      } else {
        HazeLogger.d(TAG) { "No capture demand, so drawing content direct to canvas" }
        // A previously recorded layer must not remain available after capture demand disappears or
        // this source becomes too small. Effects may retain their own output separately.
        area.releaseLayer()
        // If we're not using graphics layers, just call drawContent and return early
        drawContentSafely()
      }
    } finally {
      if (isContentDrawing) {
        area.contentDrawing = false
      }
      HazeLogger.d(TAG) { "end draw()" }

      Snapshot.withoutReadObservation {
        if (area.preDrawListeners.isNotEmpty()) {
          enablePreDrawListener()
        }
      }
    }
  }

  override fun onDetach() {
    HazeLogger.d(TAG) { "onDetach. Removing HazeArea: $area" }
    disablePreDrawListener()
    area.reset()
    area.releaseLayer()
    state.removeArea(area)
  }

  override fun onReset() {
    // The placement layer must not retain a reference to the capture released below.
    updateLayerBlock(null)
    invalidatePlacement()
    HazeLogger.d(TAG) { "onReset. Resetting HazeArea: $area" }
    disablePreDrawListener()
    area.releaseLayer()
    area.reset()
  }

  internal fun HazeArea.releaseLayer() {
    // Skips the composition-local read on idle draws, which call this every frame.
    if (contentLayer != null) releaseContentLayer(currentValueOf(LocalGraphicsContext))
  }

  private companion object {
    const val TAG = "HazeSource"
  }

  private object RegisteringSnapshotApplyObserver : ObserverHandle {
    override fun dispose() = Unit
  }
}

internal expect fun HazeSourceNode.clearHazeAreaLayerOnStop()

internal expect fun shouldRefreshHazeSourceLayerOnPlacement(): Boolean
