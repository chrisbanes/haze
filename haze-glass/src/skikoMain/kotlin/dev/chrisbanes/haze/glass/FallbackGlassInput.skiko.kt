// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.chrisbanes.haze.HazeEffectInputSnapshot
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.PlatformRenderEffect

internal actual fun DrawScope.supportsFallbackGlassBlur(): Boolean = false
internal actual fun HazeEffectRuntimeDrawScope.fallbackGlassInputRefreshSnapshot(): HazeEffectInputSnapshot? = null
internal actual fun createFallbackGlassInputEffect(blurRadiusPx: Float, depth: Float): PlatformRenderEffect? = null
