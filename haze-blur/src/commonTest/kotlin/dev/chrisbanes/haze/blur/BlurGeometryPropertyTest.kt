// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.blur

import androidx.compose.animation.core.Easing
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.test.ContextTest
import kotlin.math.ceil
import kotlin.test.Test

class BlurGeometryPropertyTest : ContextTest() {
  @Test
  fun progressiveCaptureCrop_clampsEachAxisAndRoundsOnlyUnboundedSize() {
    seededCases({
      CropInput(
        Size(nextInt(0, 241) / 4f, nextInt(0, 241) / 4f),
        Offset(nextInt(-160, 161) / 4f, nextInt(-160, 161) / 4f),
        ScaleFactor(nextInt(1, 16) / 8f, nextInt(1, 16) / 8f),
        Size(nextInt(0, 161) / 4f, nextInt(0, 161) / 4f),
      )
    }) { (size, offset, scale, allocation) ->
      val x = offset.x * scale.scaleX
      val y = offset.y * scale.scaleY
      val width = size.width * scale.scaleX
      val height = size.height * scale.scaleY
      val crop = progressiveCaptureCrop(size, offset, scale, allocation)
      assertThat(crop.left in 0f..crop.right && crop.right <= allocation.width).isTrue()
      assertThat(crop.top in 0f..crop.bottom && crop.bottom <= allocation.height).isTrue()
      assertThat(crop.width).isEqualTo((minOf(x + width, allocation.width) - maxOf(x, 0f)).coerceAtLeast(0f))
      assertThat(crop.height).isEqualTo((minOf(y + height, allocation.height) - maxOf(y, 0f)).coerceAtLeast(0f))
      assertThat(progressiveCaptureCrop(size, offset, scale, Size.Unspecified))
        .isEqualTo(Rect(Offset(x, y), Size(ceil(width), ceil(height))))
    }
  }

  @Test
  fun bandMasks_reuseOnlyUnchangedGeometryAndKeepDrawStepsBounded() {
    val canvas = Canvas(ImageBitmap(1, 1))
    val scope = CanvasDrawScope()
    seededCases({ Triple(nextInt(1, 129), nextInt(8, 33), nextBoolean()) }) { (length, step, descending) ->
      val size = Size(1f, length.toFloat())
      val progressive = HazeProgressive.LinearGradient(
        start = Offset.Zero,
        end = Offset(0f, size.height),
        startIntensity = if (descending) 1f else 0f,
        endIntensity = if (descending) 0f else 1f,
      )
      val cache = BandMasks()
      val brushes = mutableListOf<Brush>()
      scope.draw(Density(1f), LayoutDirection.Ltr, canvas, size) {
        drawProgressiveWithMultipleLayers(progressive, step.dp, cache) { brush, intensity ->
          brushes += brush
          assertThat(intensity in 0f..1f).isTrue()
        }
      }
      val expectedSteps = maxOf(2, (length + step - 1) / step)
      assertThat(brushes.size).isEqualTo(expectedSteps + 1)
      assertThat(cache.buildCount).isEqualTo(brushes.size)
      val modifiedIntensity = progressive.copy(easing = Easing { if (it < 0.5f) -0.25f else 1.25f })
      var drawIndex = 0
      scope.draw(Density(1f), LayoutDirection.Ltr, canvas, size) {
        drawProgressiveWithMultipleLayers(modifiedIntensity, step.dp, cache) { brush, intensity ->
          assertThat(brush).isSameInstanceAs(brushes[drawIndex++])
          assertThat(intensity in 0f..1f).isTrue()
        }
      }
      assertThat(drawIndex).isEqualTo(brushes.size)
      assertThat(cache.buildCount).isEqualTo(brushes.size)
      val firstBand = if (descending) expectedSteps else 0
      assertThat(cache.maskFor(progressive.copy(end = progressive.end + Offset(1f, 0f)), expectedSteps, firstBand))
        .isNotSameInstanceAs(brushes.first())
    }
  }

  private data class CropInput(val size: Size, val offset: Offset, val scale: ScaleFactor, val allocation: Size)
}
