// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.blur

import android.os.Build
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.InternalHazeApi

internal actual fun BlurVisualEffect.updateDelegate(
  context: HazeEffectRuntimeDrawScope,
  drawScope: DrawScope,
): BlurVisualEffect.Delegate {
  val isHardwareAccelerated = drawScope.drawContext.canvas.nativeCanvas.isHardwareAccelerated
  val supportsRenderEffect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
  if (supportsRenderEffect && isHardwareAccelerated) hasSelectedHardwareCanvas = true
  val blurEnabled = blurEnabled
  val useSoftwareDrawDelegate = blurEnabled && supportsRenderEffect && !isHardwareAccelerated
  if (!needsDelegateSelection && usesSoftwareDrawDelegate == useSoftwareDrawDelegate) return delegate
  usesSoftwareDrawDelegate = useSoftwareDrawDelegate
  val current = selectedDelegate

  if (blurEnabled && supportsRenderEffect && isHardwareAccelerated) {
    return when (current) {
      is RenderEffectBlurVisualEffectDelegate -> current
      else -> RenderEffectBlurVisualEffectDelegate(this)
    }
  }

  if (blurEnabled && !renderScriptInitializationFailed) {
    val newDelegate = when (current) {
      is RenderScriptBlurVisualEffectDelegate -> current
      else -> RenderScriptBlurVisualEffectDelegate.createOrNull(this, context)
    }
    if (newDelegate != null) {
      return newDelegate
    }
    renderScriptInitializationFailed = true
  }

  // If we reach here, this is the fallback case of using a scrim
  return if (current is ScrimBlurVisualEffectDelegate) {
    current
  } else {
    ScrimBlurVisualEffectDelegate(this)
  }
}
