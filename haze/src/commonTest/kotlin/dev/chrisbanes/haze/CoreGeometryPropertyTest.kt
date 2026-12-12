// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import dev.chrisbanes.haze.test.seededCases
import kotlin.random.Random
import kotlin.test.Test

class CoreGeometryPropertyTest {
  @Test
  fun isTranslationOnly_rejectsEveryNonTranslationMatrixEntry() {
    seededCases({
      val translation = offset()
      val index = (0..15).filter { it != Matrix.TranslateX && it != Matrix.TranslateY }.random(this)
      Triple(translation, index, nextInt(1, 1024) / 256f)
    }) { (translation, index, change) ->
      val matrix = Matrix().apply { translate(translation.x, translation.y) }
      assertThat(matrix.isTranslationOnly()).isTrue()
      matrix.values[index] += change
      assertThat(matrix.isTranslationOnly()).isFalse()
    }
  }

  @Test
  fun hazeCoordinates_localAndScreenUpdatesStayIndependent() {
    seededCases({ Triple(offset(), offset(), offset()) }) { (local, screen, replacement) ->
      val coordinates = HazeCoordinates(local, screen)
      assertThat(coordinates.positionFor(HazePositionStrategy.Local)).isEqualTo(local)
      assertThat(coordinates.positionFor(HazePositionStrategy.Screen)).isEqualTo(screen)
      coordinates.localPosition = replacement
      assertThat(coordinates.positionFor(HazePositionStrategy.Auto)).isEqualTo(replacement)
      assertThat(coordinates.positionFor(HazePositionStrategy.Screen)).isEqualTo(screen)
      coordinates.screenPosition = replacement
      coordinates.localPosition = Offset.Unspecified
      assertThat(coordinates.positionFor(HazePositionStrategy.Local)).isEqualTo(Offset.Unspecified)
      assertThat(coordinates.positionFor(HazePositionStrategy.Screen)).isEqualTo(replacement)
    }
  }

  @Test
  fun scaledByContentTransform_fixesPivotAndCommutesWithTranslation() {
    seededCases({
      Triple(
        rect(),
        Size(nextInt(1, 13) / 4f, nextInt(1, 13) / 4f),
        offset(),
      )
    }) { (rect, scale, shift) ->
      val pivot = rect.topLeft
      val transform = HazeEffectContentTransform(scale.width, scale.height, pivot)
      val scaled = rect.scaledByContentTransform(transform)
      assertThat(scaled.topLeft).isEqualTo(pivot)
      assertThat(scaled.size).isEqualTo(Size(rect.width * scale.width, rect.height * scale.height))
      val shiftedTransform = HazeEffectContentTransform(scale.width, scale.height, pivot + shift)
      assertThat(rect.translate(shift).scaledByContentTransform(shiftedTransform))
        .isEqualTo(scaled.translate(shift))
      assertThat(rect.scaledByContentTransform(HazeEffectContentTransform.Identity)).isEqualTo(rect)
    }
  }

  @Test
  fun unionSurfaceBounds_isTheLeastCoveringRectangle() {
    seededCases({ Triple(rect(), rect(), rect()) }) { (a, b, c) ->
      val union = unionSurfaceBounds(a, b)
      assertThat(union).isEqualTo(unionSurfaceBounds(b, a))
      assertThat(unionSurfaceBounds(a, a)).isEqualTo(a)
      assertThat(unionSurfaceBounds(union, c)).isEqualTo(unionSurfaceBounds(a, unionSurfaceBounds(b, c)))
      for (rect in listOf(a, b)) {
        assertThat(union.left <= rect.left && union.top <= rect.top).isTrue()
        assertThat(union.right >= rect.right && union.bottom >= rect.bottom).isTrue()
      }
      assertThat(union.left in listOf(a.left, b.left) && union.top in listOf(a.top, b.top)).isTrue()
      assertThat(union.right in listOf(a.right, b.right) && union.bottom in listOf(a.bottom, b.bottom)).isTrue()
    }
  }

  private fun Random.offset() = Offset(nextInt(-400, 401) / 4f, nextInt(-400, 401) / 4f)

  private fun Random.rect() = Rect(offset(), Size(nextInt(81) / 4f, nextInt(81) / 4f))
}
