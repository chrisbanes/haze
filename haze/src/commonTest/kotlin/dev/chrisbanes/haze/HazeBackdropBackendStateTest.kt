// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import kotlin.test.Test

class HazeBackdropBackendStateTest {

  @Test
  fun disabledAttachment_selectsFallbackImmediately() {
    val state = HazeBackdropBackendState()

    state.attach(platformBackdropEnabled = false)

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.FallbackUnavailable)
    assertThat(state.usesFallback).isTrue()
  }

  @Test
  fun enabledAttachment_remainsUndecidedUntilCapabilityResolution() {
    val state = HazeBackdropBackendState()

    state.attach(platformBackdropEnabled = true)

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.Undecided)
    assertThat(state.usesFallback).isFalse()
  }

  @Test
  fun nativeSelection_remainsNativeWhileAvailable() {
    val state = HazeBackdropBackendState()

    state.resolve(nativeAvailable = true)
    state.resolve(nativeAvailable = true)

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.Native)
    assertThat(state.usesFallback).isFalse()
  }

  @Test
  fun nativeSelection_downgradesWhenPlatformBecomesUnavailable() {
    val state = HazeBackdropBackendState()
    state.resolve(nativeAvailable = true)

    state.resolve(nativeAvailable = false)

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.FallbackUnavailable)
    assertThat(state.usesFallback).isTrue()
  }

  @Test
  fun unavailableSelection_remainsStickyWhenNativeBecomesAvailable() {
    val state = HazeBackdropBackendState()

    state.resolve(nativeAvailable = false)
    state.resolve(nativeAvailable = true)

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.FallbackUnavailable)
    assertThat(state.usesFallback).isTrue()
  }

  @Test
  fun nativeFailure_remainsStickyAcrossLaterResolution() {
    val state = HazeBackdropBackendState()
    state.resolve(nativeAvailable = true)

    state.fail()
    state.resolve(nativeAvailable = true)

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.FallbackFailed)
    assertThat(state.usesFallback).isTrue()
  }

  @Test
  fun allowSurfaceBudgetRecovery_unavailableFallbackRemainsRecoverableUntilDiscarded() {
    val state = HazeBackdropBackendState()
    state.resolve(nativeAvailable = false)

    state.allowSurfaceBudgetRecovery()

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.FallbackSurfaceBudget)
    assertThat(state.usesFallback).isTrue()
    assertThat(state.canRecoverSurfaceBudget).isTrue()

    state.discardSurfaceBudgetRecovery()

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.FallbackUnavailable)
    assertThat(state.canRecoverSurfaceBudget).isFalse()
  }

  @Test
  fun allowSurfaceBudgetRecovery_keepsFailedFallbackSticky() {
    val state = HazeBackdropBackendState()
    state.fail()

    state.allowSurfaceBudgetRecovery()

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.FallbackFailed)
    assertThat(state.canRecoverSurfaceBudget).isFalse()
  }

  @Test
  fun allowSurfaceBudgetRecovery_keepsUndecidedAndNativeSelections() {
    val state = HazeBackdropBackendState()

    state.allowSurfaceBudgetRecovery()
    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.Undecided)

    state.resolve(nativeAvailable = true)
    state.allowSurfaceBudgetRecovery()
    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.Native)
  }

  @Test
  fun reset_returnsToUndecidedForNewAttachment() {
    val state = HazeBackdropBackendState()
    state.resolve(nativeAvailable = false)

    state.reset()

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.Undecided)
    assertThat(state.usesFallback).isFalse()
  }

  @Test
  fun reset_allowsNewAttachmentDecision() {
    val state = HazeBackdropBackendState()
    state.attach(platformBackdropEnabled = false)

    state.reset()
    state.attach(platformBackdropEnabled = true)

    assertThat(state.selection).isEqualTo(HazeBackdropBackendSelection.Undecided)
  }
}
