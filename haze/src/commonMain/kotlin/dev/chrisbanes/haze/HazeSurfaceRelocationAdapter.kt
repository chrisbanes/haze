// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.LayoutCoordinates
import kotlin.jvm.JvmInline
import kotlin.math.ceil
import kotlin.math.floor

/** Prepares and draws a member's material in its surface owner's coordinates. */
internal class HazeSurfaceRelocationAdapter(
  private val node: HazeEffectNode,
  private val backdrop: HazeBackdropController,
) {
  var backdropPreparation = SurfaceBackdropPreparation.Unprepared
    private set

  // Whether the last native preparation produced a capture, so a member over the composition budget
  // can report its capture without preparing again.
  private var hasSurfaceNativeCapture = false

  fun resetNativeCapture() {
    hasSurfaceNativeCapture = false
  }

  fun boundsInOwner(owner: LayoutCoordinates?): Rect? {
    val member = surfaceCoordinates(owner) ?: return null
    return checkNotNull(owner).localBoundingBoxOf(member, clipBounds = false)
  }

  /** This member's coordinates while it can draw relocated into [owner]; null when [boundsInOwner] is. */
  private fun surfaceCoordinates(owner: LayoutCoordinates?): LayoutCoordinates? {
    val member = node.placedCoordinates ?: return null
    if (owner?.isAttached != true || node.size.minDimension <= 0f) return null
    return member
  }

  fun completeDraw() {
    surfaceDrawTransform = null
    node.onPostDraw()
  }
  fun nativeEligible(): Boolean = !backdrop.usesFallback || backdrop.canRecoverSurfaceBudget

  /** Null means no drawable geometry (unlike an empty resolved selection). */
  fun inputEntries(owner: LayoutCoordinates?): List<HazeSurfaceInputEntry>? {
    val transform = surfaceTransform(owner) ?: return null
    return node.areas.mapNotNull { area ->
      val layer = area.drawableContentLayer ?: return@mapNotNull null
      require(!area.isContentDrawing) { "A relocated effect cannot sample its drawing ancestor source" }
      val source = Snapshot.withoutReadObservation { node.sourceTransformInEffect(area) }
      // Apply source-to-member followed by member-to-owner, keeping both matrices unchanged.
      HazeSurfaceInputEntry(area, layer, Matrix(source.values.copyOf()).also { it *= transform })
    }
  }

  private fun surfaceTransform(owner: LayoutCoordinates?): Matrix? {
    val member = surfaceCoordinates(owner) ?: return null
    return Matrix().also { checkNotNull(owner).transformFrom(member, it) }
  }

  /** This member's [surfaceTransform] from its footprint, which the same owner pass's draw reuses. */
  private var surfaceDrawTransform: Matrix? = null

  /**
   * [matrix] is this member's [surfaceTransform]. A translation, as a scrolled member's is, applies
   * as one: concatenating a matrix allocates a platform matrix on every call.
   */
  private fun <T> withSurfaceScope(scope: DrawScope, matrix: Matrix, block: ContentDrawScope.() -> T): T? {
    var result: T? = null
    val translates = matrix.isTranslationOnly()
    scope.withTransform({ if (translates) translate(matrix.values[Matrix.TranslateX], matrix.values[Matrix.TranslateY]) else transform(matrix) }) {
      val previousSize = drawContext.size
      drawContext.size = node.size
      try {
        val relocated = object : ContentDrawScope, DrawScope by this {
          override fun drawContent() = Unit
        }
        result = relocated.block()
      } finally {
        drawContext.size = previousSize
      }
    }
    return result
  }

  /** Prepares portable members in the same batch as native footprints, without output geometry. */
  fun preparePortableDraw(scope: DrawScope, owner: LayoutCoordinates?): Boolean {
    val matrix = surfaceTransform(owner) ?: return false
    node.refreshRelocatedDrawInputs()
    val layerSize = node.layerSize
    if (!layerSize.isSpecified || layerSize.minDimension <= 0f) return false
    surfaceDrawTransform = matrix
    if (node.shouldPrepareRelocatedDraw()) {
      withSurfaceScope(scope, matrix) { node.prepareRelocatedDraw(this) }
    }
    return true
  }

  fun footprint(scope: DrawScope, owner: LayoutCoordinates?): HazeSurfaceFootprint? {
    backdropPreparation = backdropPreparation.startFootprint()
    // Layout cannot change before the owner draws this member in the same pass. Stored before any
    // early return, so a draw never reuses a previous pass's transform.
    surfaceDrawTransform = surfaceTransform(owner)
    val matrix = surfaceDrawTransform ?: return null
    node.refreshRelocatedDrawInputs()
    if (!node.layerSize.isSpecified || node.layerSize.minDimension <= 0f) return null
    val interaction = node.currentContentTransform()
    val layerSize = node.layerSize
    val layerOffset = node.layerOffset
    // The Android adapter floors/ceils these bounds before native sampling and output.
    val layer = Rect(floor(-layerOffset.x), floor(-layerOffset.y), ceil(layerSize.width - layerOffset.x), ceil(layerSize.height - layerOffset.y))
    var material = layer
    // A temporary composition-budget rejection can recover without detaching the member.
    // Real native setup/draw failures keep the existing attachment-sticky fallback policy.
    var native = node.explicitInput is HazeInput.Backdrop && nativeEligible()
    if (native) {
      try {
        val renderer = backdrop.rendererForDraw()
        if (renderer?.isSupported(scope.drawContext.canvas) != true || !node.supportsRelocatedBackdrop) {
          backdrop.discardSurfaceBudgetRecovery()
          hasSurfaceNativeCapture = false
          backdrop.activateFallback(failed = false)
          native = false
        }
      } catch (exception: Exception) {
        backdrop.discardSurfaceBudgetRecovery()
        hasSurfaceNativeCapture = false
        HazeLogger.d(TAG, exception) { "Relocated backdrop support check failed" }
        backdrop.activateFallback(failed = true)
        native = false
      }
    }
    // A temporarily rejected member keeps drawing its portable fallback until the owner restores
    // native, so it measures its capture with the material's current transform instead of preparing
    // the effect again.
    val awaitingNative = native && backdrop.canRecoverSurfaceBudget && hasSurfaceNativeCapture
    if (native && !awaitingNative) {
      backdropPreparation = backdropPreparation.startPreparation()
      val effect = try {
        withSurfaceScope(scope, matrix) { node.prepareRelocatedBackdrop(this) }
      } catch (exception: Exception) {
        backdrop.discardSurfaceBudgetRecovery()
        HazeLogger.d(TAG, exception) { "Relocated backdrop preparation failed" }
        backdrop.activateFallback(failed = true)
        native = false
        null
      }
      backdropPreparation = backdropPreparation.finishPreparation(effect)
      hasSurfaceNativeCapture = effect != null
    }
    val captureTransform = if (awaitingNative) {
      withSurfaceScope(scope, matrix) { node.relocatedBackdropMaterialTransform(this) }
    } else {
      backdropPreparation.effect?.materialTransform
    }
    captureTransform?.let { material = material.scaledByContentTransform(it) }
    if (!native && node.shouldPrepareRelocatedDraw()) {
      withSurfaceScope(scope, matrix) { node.prepareRelocatedDraw(this) }
    }
    val output = matrix.map(layer.scaledByContentTransform(interaction))
    // A declined effect reports no capture: its draw falls back to content for this frame.
    val capture = if (native && captureTransform != null) {
      // HWUI snapshots the transformed node subset with roundOut(), then filters only that image.
      // Convert that pixel-rounded root footprint back to owner coordinates, including affine scale.
      val inRoot = checkNotNull(node.lastKnownCoordinates).transformToRoot().map(material.scaledByContentTransform(interaction))
      val rounded = Rect(floor(inRoot.left), floor(inRoot.top), ceil(inRoot.right), ceil(inRoot.bottom))
      checkNotNull(owner).transformToRoot().also { it.invert() }.map(rounded)
    } else {
      null
    }
    return HazeSurfaceFootprint(
      output = if (capture != null) unionSurfaceBounds(output, capture) else output,
      nativeCapture = capture,
    )
  }

  fun usePortableInput(failed: Boolean = false, temporary: Boolean = true) {
    if (node.explicitInput is HazeInput.Backdrop) {
      if (!backdrop.usePortableSurfaceInput(failed, temporary)) hasSurfaceNativeCapture = false
    }
    backdropPreparation = SurfaceBackdropPreparation.Unprepared
  }

  fun restoreInput() {
    if (!node.isAttached || node.explicitInput !is HazeInput.Backdrop || !backdrop.canRecoverSurfaceBudget) return
    val previousSources = node.resolvedSourcesInput()
    backdrop.restoreNativeSelection()
    node.refreshRestoredSourceSelection(previousSources)
  }

  fun draw(scope: DrawScope, owner: LayoutCoordinates?) {
    node.withRelocatedDraw {
      try {
        val matrix = surfaceDrawTransform ?: surfaceTransform(owner) ?: return
        withSurfaceScope(scope, matrix) { with(node) { drawRelocatedEffect() } }
      } finally {
        backdropPreparation = SurfaceBackdropPreparation.Unprepared
        surfaceDrawTransform = null
      }
    }
  }

  private companion object {
    private const val TAG = "HazeEffect"
  }
}

/** A footprint's preparation result, represented by the effect itself or a sentinel. */
@JvmInline
internal value class SurfaceBackdropPreparation private constructor(private val result: Any?) {
  val effect: HazeEffectBackdrop? get() = result as? HazeEffectBackdrop
  val wasPrepared: Boolean get() = result != null

  // A draw can still consume a capture already stored by an earlier footprint.
  fun startFootprint(): SurfaceBackdropPreparation = if (result === NoEffect) Unprepared else this

  // The draw must not invoke the preparation callback again, even if it produces no effect.
  fun startPreparation(): SurfaceBackdropPreparation = if (wasPrepared) this else Declined

  fun finishPreparation(effect: HazeEffectBackdrop?): SurfaceBackdropPreparation =
    if (effect != null) SurfaceBackdropPreparation(effect) else if (wasPrepared) Declined else Unprepared

  private object NoEffect

  companion object {
    val Unprepared = SurfaceBackdropPreparation(null)
    private val Declined = SurfaceBackdropPreparation(NoEffect)
  }
}
