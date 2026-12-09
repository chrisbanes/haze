// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)

package dev.chrisbanes.haze

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

internal interface HazeBackdropHost {
  val explicitInput: HazeInput?
  val isAttached: Boolean
  val coroutineScope: CoroutineScope
  val areas: List<HazeArea>
  fun resolvedSourcesInput(useBackdropFallback: Boolean): HazeInput.Sources?
  fun refreshBackdropFallbackSources(previousSources: HazeInput.Sources?)
}

internal class HazeBackdropController(
  private val host: HazeBackdropHost,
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
      (host.explicitInput as? HazeInput.Backdrop)?.fallback != null
    ) {
      activateFallback(failed = false)
    }
  }

  fun activateFallback(failed: Boolean) {
    val input = host.explicitInput
    val previousSources = host.resolvedSourcesInput(usesFallback)
    if (failed) {
      backendState.fail()
    } else {
      backendState.resolve(nativeAvailable = false)
    }
    HazeLogger.d(TAG) {
      "Backdrop selected ${backendState.selection}; " +
        if (host.resolvedSourcesInput(usesFallback) == null) "drawing content unchanged" else "using source fallback"
    }
    releaseRenderer()
    host.coroutineScope.launch {
      yield()
      if (!host.isAttached || host.explicitInput !== input || !usesFallback) return@launch
      // Source and capture demand are snapshot state and must be updated outside the draw pass.
      host.refreshBackdropFallbackSources(previousSources)
    }
  }

  fun usePortableSurfaceInput(failed: Boolean, temporary: Boolean): Boolean {
    // A group may include already failed/unavailable neighbours. Budget rejection cannot make
    // their attachment-sticky fallback recoverable. Re-activating one would refresh sources
    // and invalidate the owner every pass.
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
    val demandState = host.resolvedSourcesInput(usesFallback)?.state
    if (!host.isAttached) return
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
    if (host.resolvedSourcesInput(usesFallback) != null) host.areas else emptyList()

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
    if (!host.isAttached) return
    val demandState = host.resolvedSourcesInput(usesFallback)?.state
    if (sourceDemandState === demandState && captureDemandAreas === desiredCaptureDemandAreas()) return
    host.coroutineScope.launch {
      yield()
      if (!host.isAttached) return@launch
      // An input change can leave demand registered for the previous source.
      reconcileSourceDemand()
      syncCaptureDemand()
    }
  }

  private companion object {
    const val TAG = "HazeEffect"
  }
}
