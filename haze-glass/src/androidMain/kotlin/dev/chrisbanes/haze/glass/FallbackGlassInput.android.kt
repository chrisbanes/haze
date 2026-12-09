// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import android.os.Build
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import dev.chrisbanes.haze.HazeEffectInputSnapshot
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.createBlurRenderEffect

internal actual fun DrawScope.supportsFallbackGlassBlur(): Boolean =
  Build.VERSION.SDK_INT in 31..32 && drawContext.canvas.nativeCanvas.isHardwareAccelerated

internal actual fun HazeEffectRuntimeDrawScope.fallbackGlassInputRefreshSnapshot(): HazeEffectInputSnapshot? =
  // Android 12 can retain the old filtered pixels despite a new recording of the input (#1731).
  if (Build.VERSION.SDK_INT == 31) inputSnapshot else null

internal actual fun createFallbackGlassInputEffect(blurRadiusPx: Float, depth: Float): PlatformRenderEffect? {
  return if (blurRadiusPx > 0f && depth > 0f) {
    createGlassDepthInputRenderEffect(
      sharp = null,
      blur = createBlurRenderEffect(blurRadiusPx, blurRadiusPx, TileMode.Clamp),
      depth = depth,
    )
  } else {
    null
  }
}
