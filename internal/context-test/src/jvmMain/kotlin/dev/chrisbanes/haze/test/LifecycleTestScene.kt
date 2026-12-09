// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalComposeUiApi::class)
class LifecycleTestScene(
  coroutineContext: CoroutineContext,
  content: @Composable () -> Unit,
) : AutoCloseable {
  private val scene = ImageComposeScene(72, 72, density = Density(1f), coroutineContext = coroutineContext + NoMotion, content = content)
  private var frameTimeNanos = 0L

  fun frame() {
    render().close()
  }

  fun pixels(positions: List<IntOffset>): List<Int> = render().use { image ->
    org.jetbrains.skia.Bitmap.makeFromImage(image).use { bitmap ->
      positions.map { bitmap.getColor(it.x, it.y) }
    }
  }

  private fun render(): org.jetbrains.skia.Image {
    frameTimeNanos += 16_666_667L
    return scene.render(frameTimeNanos)
  }

  override fun close() = scene.close()
}
