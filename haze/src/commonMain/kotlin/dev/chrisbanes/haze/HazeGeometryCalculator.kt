// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.ui.geometry.MutableRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.unit.toSize
import kotlin.math.max
import kotlin.math.min

/** Tracks the effect's coordinate space and computes its local drawing bounds. */
internal class HazeGeometryCalculator {
  var coordinates: LayoutCoordinates? = null
  var positionStrategy: HazePositionStrategy = HazePositionStrategy.Local

  var position: Offset = Offset.Unspecified
    private set
  var rootBounds: Rect = Rect.Zero
    private set

  private val screenToEffectTransform = Matrix()
  private var hasScreenToEffectTransform = false
  private val areaTransforms = mutableMapOf<HazeArea, Matrix>()
  private val areaTransformScratch = Matrix()

  private val boundsScratch = MutableRect(0f, 0f, 0f, 0f)

  // These immutable bounds can be handed to renderer hooks. Reuse them while their edges agree.
  private var effectRootBounds = Rect.Zero
  private var sourceBounds = Rect.Zero
  private var nodeBounds = Rect.Zero
  private var nodeClipBounds = Rect.Zero
  private var rendererLayerBounds = Rect.Zero
  private var clippedLayerBounds = Rect.Zero
  private var layerBounds = Rect.Zero
  private var visibleLayerBounds = Rect.Zero

  fun updatePosition(coordinates: LayoutCoordinates) {
    position = coordinates.positionForHaze(positionStrategy)
  }

  fun updateRootGeometry(coordinates: LayoutCoordinates) {
    hasScreenToEffectTransform = positionStrategy == HazePositionStrategy.Screen &&
      coordinates.safeTransformToScreen(screenToEffectTransform)
    if (hasScreenToEffectTransform) screenToEffectTransform.invert()

    val root = coordinates.findRootCoordinates()
    rootBounds = rootBounds.withOffsetAndSize(root.positionForHaze(positionStrategy), root.size.toSize())
  }

  fun clearAreaTransforms() {
    areaTransforms.clear()
  }

  fun clearScreenTransform() {
    hasScreenToEffectTransform = false
  }

  /** The attached effect's root for the Local strategy, which is the only strategy that uses it. */
  fun localEffectRoot(): LayoutCoordinates? =
    coordinates?.takeIf { positionStrategy == HazePositionStrategy.Local && it.isAttached }?.findRootCoordinates()

  fun updateAreaTransforms(areas: List<HazeArea>, effectRoot: LayoutCoordinates?): Boolean {
    var changed = areaTransforms.keys.removeAll { it !in areas }
    val scratch = areaTransformScratch
    for (area in areas) {
      calculateSourceTransformInEffect(area, effectRoot, scratch)
      if (areaTransforms[area]?.values?.contentEquals(scratch.values) != true) {
        // Snapshots and callers can retain the previous matrix.
        areaTransforms[area] = Matrix(scratch.values.copyOf())
        changed = true
      }
    }
    return changed
  }

  fun sourceTransformInEffect(area: HazeArea): Matrix =
    areaTransforms[area] ?: Matrix().also { calculateSourceTransformInEffect(area, localEffectRoot(), it) }

  /** Writes [area]'s transform into [transform]; [effectRoot] is the attached effect's root. */
  private fun calculateSourceTransformInEffect(
    area: HazeArea,
    effectRoot: LayoutCoordinates?,
    transform: Matrix,
  ) {
    val effectCoordinates = coordinates
    val sourceCoordinates = area.observedLayoutCoordinates
    if (effectCoordinates != null && sourceCoordinates != null) {
      if (
        positionStrategy == HazePositionStrategy.Local &&
        effectRoot != null &&
        sourceCoordinates.isAttached &&
        sourceCoordinates.findRootCoordinates() === effectRoot
      ) {
        transform.reset()
        effectCoordinates.transformFrom(sourceCoordinates, transform)
        return
      }

      if (
        positionStrategy == HazePositionStrategy.Screen &&
        hasScreenToEffectTransform &&
        sourceCoordinates.safeTransformToScreen(transform)
      ) {
        transform *= screenToEffectTransform
        return
      }
    }

    transform.reset()
    val sourcePosition = area.coordinates.positionFor(positionStrategy)
    if (sourcePosition.isSpecified && position.isSpecified) {
      val relativePosition = sourcePosition - position
      transform.translate(relativePosition.x, relativePosition.y)
    }
  }

  fun rootBoundsInEffect(effectRoot: LayoutCoordinates?): Rect {
    val effectCoordinates = coordinates
    if (
      positionStrategy == HazePositionStrategy.Local &&
      effectCoordinates != null &&
      effectRoot?.isAttached == true
    ) {
      return effectCoordinates.localBoundingBoxOf(effectRoot, clipBounds = false)
    }

    if (positionStrategy == HazePositionStrategy.Screen && hasScreenToEffectTransform) {
      boundsScratch.set(rootBounds)
      screenToEffectTransform.map(boundsScratch)
      effectRootBounds = effectRootBounds.withEdges(boundsScratch.left, boundsScratch.top, boundsScratch.right, boundsScratch.bottom)
      return effectRootBounds
    }

    if (!position.isSpecified) return Rect.Zero
    effectRootBounds = effectRootBounds.withOffsetAndSize(rootBounds.topLeft - position, rootBounds.size)
    return effectRootBounds
  }

  /** Reads every area's size so placing a source re-runs geometry. */
  fun sourceBounds(areas: List<HazeArea>): Rect? {
    var left = Float.POSITIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    for (area in areas) {
      if (!area.size.isSpecified) continue
      val transform = sourceTransformInEffect(area)
      // Shared input is clipped to its outset bounds rather than the layout bounds.
      val input = area.inputBounds
      if (input != null) {
        boundsScratch.set(input)
      } else {
        val size = area.size
        boundsScratch.set(0f, 0f, size.width, size.height)
      }
      transform.map(boundsScratch)
      left = min(left, boundsScratch.left)
      top = min(top, boundsScratch.top)
      right = max(right, boundsScratch.right)
      bottom = max(bottom, boundsScratch.bottom)
    }
    // An inverted union means every selected source is unpositioned: treat it as no sources.
    if (!(left <= right && top <= bottom)) return null
    sourceBounds = sourceBounds.withEdges(left, top, right, bottom)
    return sourceBounds
  }

  fun nodeBounds(size: Size): Rect {
    nodeBounds = nodeBounds.withOffsetAndSize(Offset.Zero, size)
    return nodeBounds
  }

  fun nodeClipBounds(bounds: Rect, outset: Float): Rect {
    nodeClipBounds = nodeClipBounds.withEdges(
      bounds.left - outset,
      bounds.top - outset,
      bounds.right + outset,
      bounds.bottom + outset,
    )
    return nodeClipBounds
  }

  fun rendererLayerBounds(bounds: Rect, required: Rect): Rect {
    rendererLayerBounds = rendererLayerBounds.withOffsetAndSize(bounds.topLeft + required.topLeft, required.size)
    return rendererLayerBounds
  }

  fun clipSourceLayerBounds(expanded: Rect, root: Rect, source: Rect, clipToSources: Boolean): Rect {
    boundsScratch.set(expanded)
    if (clipToSources) boundsScratch.intersect(source.left, source.top, source.right, source.bottom)
    // Extend edges that sources reach and leave the other edges open. Movement of an effect
    // and its sources together across a root edge then leaves their layer bounds unchanged.
    boundsScratch.intersect(
      if (source.left <= root.left) source.left else Float.NEGATIVE_INFINITY,
      if (source.top <= root.top) source.top else Float.NEGATIVE_INFINITY,
      if (source.right >= root.right) source.right else Float.POSITIVE_INFINITY,
      if (source.bottom >= root.bottom) source.bottom else Float.POSITIVE_INFINITY,
    )
    return cacheClippedLayerBounds()
  }

  fun clipBackdropLayerBounds(expanded: Rect, root: Rect): Rect {
    boundsScratch.set(expanded)
    boundsScratch.intersect(root.left, root.top, root.right, root.bottom)
    return cacheClippedLayerBounds()
  }

  private fun cacheClippedLayerBounds(): Rect {
    clippedLayerBounds = clippedLayerBounds.withEdges(boundsScratch.left, boundsScratch.top, boundsScratch.right, boundsScratch.bottom)
    return clippedLayerBounds
  }

  fun layerBounds(size: Size, offset: Offset): Rect {
    layerBounds = layerBounds.withOffsetAndSize(Offset.Zero - offset, size)
    return layerBounds
  }

  fun visibleLayerBounds(size: Size, offset: Offset, root: Rect): Rect {
    boundsScratch.set(layerBounds(size, offset))
    boundsScratch.intersect(root.left, root.top, root.right, root.bottom)
    visibleLayerBounds = if (boundsScratch.isEmpty) {
      Rect.Zero
    } else {
      visibleLayerBounds.withEdges(boundsScratch.left, boundsScratch.top, boundsScratch.right, boundsScratch.bottom)
    }
    return visibleLayerBounds
  }
}

internal val HazeArea.observedLayoutCoordinates: LayoutCoordinates?
  get() {
    // Observe callbacks whose origin and size are unchanged but whose local transform changed.
    coordinateVersion
    return layoutCoordinates
  }

private fun MutableRect.set(rect: Rect) = set(rect.left, rect.top, rect.right, rect.bottom)

private fun Rect.withOffsetAndSize(offset: Offset, size: Size): Rect =
  withEdges(offset.x, offset.y, offset.x + size.width, offset.y + size.height)

private fun Rect.withEdges(left: Float, top: Float, right: Float, bottom: Float): Rect = if (
  this.left.toBits() == left.toBits() &&
  this.top.toBits() == top.toBits() &&
  this.right.toBits() == right.toBits() &&
  this.bottom.toBits() == bottom.toBits()
) {
  this
} else {
  Rect(left, top, right, bottom)
}
