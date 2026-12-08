// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.layoutlib

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.tools.screenshot.PreviewTest
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

@PreviewTest
@Preview(widthDp = 160, heightDp = 112)
@Composable
fun BlurPreview() {
  SourceBehindEffect { input ->
    Modifier.hazeBlur(
      input = input,
      style = HazeBlurStyle {
        blurRadius(16.dp)
        noiseFactor(0f)
        colorEffects(emptyList())
      },
      performanceMode = HazePerformanceMode.Quality,
    )
  }
}

@PreviewTest
@Preview(widthDp = 160, heightDp = 112)
@Composable
fun GlassPreview() {
  SourceBehindEffect { input ->
    Modifier.hazeGlass(
      input = input,
      style = GlassStyle.regular,
      performanceMode = HazePerformanceMode.Quality,
    )
  }
}

@Composable
private fun SourceBehindEffect(effect: (HazeInput) -> Modifier) {
  val state = rememberHazeState()
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Canvas(Modifier.fillMaxSize().hazeSource(state)) {
      drawRect(Color(0xFF17143D))
      drawRect(Color(0xFFFBA71B), size = Size(size.width / 2, size.height))
      drawRect(
        Color(0xFF5EF0D7),
        topLeft = Offset(size.width / 2, size.height / 2),
        size = Size(size.width / 2, size.height / 2),
      )
    }
    Box(Modifier.size(112.dp, 72.dp).then(effect(HazeInput.Sources(state))))
  }
}
