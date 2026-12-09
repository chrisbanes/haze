// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)

package dev.chrisbanes.haze

import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

internal class HazeBackdropController(
  private val node: HazeEffectNode,
  private val createRenderer: () -> HazeBackdropRenderer?,
) {
  private val backendState = HazeBackdropBackendState()
  private var platformEnabledAtAttach = false
  private var renderer: HazeBackdropRenderer? = null

  private val sourceDemandKey = Any()
  private var sourceDemandState: HazeState? = null
  private val captureConsumer = Any()
  private var captureDemandAreas: List<HazeArea> = emptyList()
  var captureDemandDeferred: Boolean = false
    private set

  val usesFallback: Boolean get() = backendState.usesFallback
  val canRecoverSurfaceBudget: Boolean get() = backendState.canRecoverSurfaceBudget

  fun attach(platformBackdropEnabled: Boolean) {
    platformEnabledAtAttach = platformBackdropEnabled
    backendState.attach(platformBackdropEnabled)
  }

  fun leaveBackdropInput() {
    releaseRenderer()
    if (canRecoverSurfaceBudget) {
      // A budget rejection is temporary; restore the attach-time selection.
      backendState.attach(platformEnabledAtAttach)
    }
  }

  fun detach() {
    releaseRenderer()
    backendState.reset()
  }

  fun rendererForDraw(): HazeBackdropRenderer? =
    renderer ?: createRenderer()?.also { renderer = it }

  fun selectNative() {
    backendState.resolve(nativeAvailable = true)
  }

  fun onDeclinedEffect() {
    // A renderer can decline individual frames. Only an undecided node with a source fallback
    // switches to it; any other node keeps its selection for the next frame.
    if (
      backendState.selection == HazeBackdropBackendSelection.Undecided &&
      (node.explicitInput as? HazeInput.Backdrop)?.fallback != null
    ) {
      activateFallback(failed = false)
    }
  }

  fun activateFallback(failed: Boolean) {
    val input = node.explicitInput
    val previousSources = node.resolvedSourcesInput()
    if (failed) {
      backendState.fail()
    } else {
      backendState.resolve(nativeAvailable = false)
    }
    HazeLogger.d(TAG) {
      val selection = if (canRecoverSurfaceBudget) {
        HazeBackdropBackendSelection.FallbackUnavailable
      } else {
        backendState.selection
      }
      "Backdrop selected $selection; " +
        if (node.resolvedSourcesInput() == null) "drawing content unchanged" else "using source fallback"
    }
    releaseRenderer()
    node.coroutineScope.launch {
      yield()
      if (!node.isAttached || node.explicitInput !== input || !usesFallback) return@launch
      // Source and capture demand are snapshot state and must be updated outside the draw pass.
      node.refreshBackdropFallbackSources(previousSources)
    }
  }

  fun usePortableSurfaceInput(failed: Boolean, temporary: Boolean): Boolean {
    // Budget rejection cannot make an attachment-sticky fallback recoverable. Re-activating
    // one would refresh sources and invalidate the owner every pass.
    val recoverable = temporary && !failed && (canRecoverSurfaceBudget || !usesFallback)
    if (!usesFallback || (failed && canRecoverSurfaceBudget)) {
      activateFallback(failed)
    }
    if (recoverable) {
      backendState.allowSurfaceBudgetRecovery()
    } else {
      discardSurfaceBudgetRecovery()
    }
    return recoverable
  }

  fun discardSurfaceBudgetRecovery() {
    backendState.discardSurfaceBudgetRecovery()
  }

  fun restoreNativeSelection() {
    discardSurfaceBudgetRecovery()
    releaseRenderer()
    backendState.attach(platformEnabledAtAttach)
  }

  private fun releaseRenderer() {
    runCatching { renderer?.release() }
      .onFailure { HazeLogger.d(TAG, it) { "Failed to release backdrop renderer" } }
    renderer = null
  }

  fun reconcileSourceDemand() {
    if (captureDemandDeferred) return
    val demandState = node.resolvedSourcesInput()?.state
    if (!node.isAttached) return
    if (sourceDemandState !== demandState) {
      sourceDemandState?.removeSourceDemand(sourceDemandKey)
      demandState?.addSourceDemand(sourceDemandKey)
      sourceDemandState = demandState
    }
  }

  fun unregisterSourceDemand() {
    sourceDemandState?.removeSourceDemand(sourceDemandKey)
    sourceDemandState = null
  }

  fun syncCaptureDemand() {
    val desiredAreas = desiredCaptureDemandAreas()
    if (captureDemandAreas === desiredAreas) return
    for (area in captureDemandAreas) {
      if (area !in desiredAreas) area.removeCaptureConsumer(captureConsumer)
    }
    for (area in desiredAreas) {
      if (area !in captureDemandAreas) area.addCaptureConsumer(captureConsumer)
    }
    captureDemandAreas = desiredAreas
  }

  private fun desiredCaptureDemandAreas(): List<HazeArea> =
    if (node.resolvedSourcesInput() != null) node.areas else emptyList()

  inline fun withDeferredCaptureDemand(block: () -> Unit) {
    if (captureDemandDeferred) {
      block()
      return
    }
    // Keep input and geometry current for this frame while deferring the snapshot writes.
    captureDemandDeferred = true
    try {
      block()
    } finally {
      captureDemandDeferred = false
    }
    if (!node.isAttached) return
    val demandState = node.resolvedSourcesInput()?.state
    if (sourceDemandState === demandState && captureDemandAreas === desiredCaptureDemandAreas()) return
    node.coroutineScope.launch {
      yield()
      if (!node.isAttached) return@launch
      // An input change can leave demand registered for the previous source.
      reconcileSourceDemand()
      syncCaptureDemand()
    }
  }

  private companion object {
    const val TAG = "HazeEffect"
  }
}
