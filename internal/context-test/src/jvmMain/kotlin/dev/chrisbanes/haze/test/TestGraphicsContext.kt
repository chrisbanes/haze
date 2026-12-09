// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.SkiaGraphicsContext
import androidx.compose.ui.platform.registerSkikoComposeImplementation

@OptIn(InternalComposeUiApi::class)
fun testGraphicsContext(): CountingGraphicsContext {
  registerSkikoComposeImplementation()
  return CountingGraphicsContext(SkiaGraphicsContext())
}
