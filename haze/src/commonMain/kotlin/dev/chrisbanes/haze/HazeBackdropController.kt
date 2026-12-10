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
}

internal interface HazeBackdropSources {
  fun resolvedSourcesInput(useBackdropFallback: Boolean): HazeInput.Sources?
  fun refreshBackdropFallbackSources(previousSources: HazeInput.Sources?)
}

internal class HazeBackdropController(
  private val host: HazeBackdropHost,
  private val sources: HazeBackdropSources,
  private val createRenderer: () -> HazeBackdropRenderer?,
) {
  private val backendState = HazeBackdropBackendState()
  private var platformEnabledAtAttach = false
  private var renderer: HazeBackdropRenderer? = null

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
    val previousSources = sources.resolvedSourcesInput(usesFallback)
    if (failed) {
      backendState.fail()
    } else {
      backendState.resolve(nativeAvailable = false)
    }
    HazeLogger.d(TAG) {
      "Backdrop selected ${backendState.selection}; " +
        if (sources.resolvedSourcesInput(usesFallback) == null) "drawing content unchanged" else "using source fallback"
    }
    releaseRenderer()
    host.coroutineScope.launch {
      yield()
      if (!host.isAttached || host.explicitInput !== input || !usesFallback) return@launch
      // Source and capture demand are snapshot state and must be updated outside the draw pass.
      sources.refreshBackdropFallbackSources(previousSources)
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

  private companion object {
    const val TAG = "HazeEffect"
  }
}
