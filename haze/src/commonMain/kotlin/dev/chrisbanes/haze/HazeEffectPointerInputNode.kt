// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.unit.IntSize

internal class HazeEffectPointerInputNode(
  private val interactiveRenderer: () -> HazeEffectRendererInteraction?,
  private val lifecycleScope: () -> HazeEffectLifecycleScope,
) : Modifier.Node(), PointerInputModifierNode {
  private var cancellationDelivered = false

  override fun onPointerEvent(
    pointerEvent: PointerEvent,
    pass: PointerEventPass,
    bounds: IntSize,
  ) {
    if (pass == PointerEventPass.Final) {
      cancellationDelivered = false
      interactiveRenderer()?.onPointerEvent(pointerEvent, lifecycleScope())
    }
  }

  override fun onCancelPointerInput() {
    cancel(interactiveRenderer())
  }

  fun cancel(renderer: HazeEffectRendererInteraction?) {
    if (!cancellationDelivered) {
      cancellationDelivered = true
      renderer?.onCancelPointerInput(lifecycleScope())
    }
  }
}
