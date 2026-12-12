// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import assertk.assertThat
import assertk.assertions.isCloseTo
import assertk.assertions.isEqualTo
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isTrue
import dev.chrisbanes.haze.test.seededCases
import kotlin.test.Test

class GlassGeometryPropertyTest {
  @Test
  fun memberStandaloneWeights_gapJustBelowMergeDistance_staysInRange() {
    assertThat(weightAtGap(Float.fromBits(0x3f7ffffc))).isLessThanOrEqualTo(1f)
  }

  @Test
  fun memberStandaloneWeights_gapIncreasesByOneUlp_doesNotDecrease() {
    val gap = Float.fromBits(0x3f7ffffc)
    assertThat(weightAtGap(gap)).isLessThanOrEqualTo(weightAtGap(Float.fromBits(gap.toBits() + 1)))
  }

  @Test
  fun memberStandaloneWeights_areBoundedAndNonDecreasingAcrossNearestGaps() {
    seededCases({
      val randomGaps = List(4) { nextFloat() * 2f }
      val boundaryGaps = List(2) { Float.fromBits(1f.toBits() + nextInt(-128, 129)) }
      (randomGaps + boundaryGaps).sorted()
    }) { gaps ->
      val weights = gaps.map(::weightAtGap)
      assertThat(weights.all { it in 0f..1f }).isTrue()
      assertThat(weights).isEqualTo(weights.sorted())
    }
  }

  @Test
  fun cornerRadii_fitEdgesAndMirrorBetweenLayoutDirections() {
    seededCases({
      Triple(
        Size(nextInt(1, 801) / 8f, nextInt(1, 801) / 8f),
        List(4) { nextInt(0, 1001) / 8f },
        nextFloat(),
      )
    }) { (size, radii, smoothing) ->
      val shape = ContinuousRoundedCornerShape(radii[0], radii[1], radii[2], radii[3], smoothing)
      val ltr = shape.resolveCornerRadiiPx(size, Density(1f), LayoutDirection.Ltr)
      val rtl = shape.resolveCornerRadiiPx(size, Density(1f), LayoutDirection.Rtl)
      assertThat(rtl.topRight).isCloseTo(ltr.topLeft, 0.0001f)
      assertThat(rtl.topLeft).isCloseTo(ltr.topRight, 0.0001f)
      assertThat(rtl.bottomLeft).isCloseTo(ltr.bottomRight, 0.0001f)
      assertThat(rtl.bottomRight).isCloseTo(ltr.bottomLeft, 0.0001f)
      for (resolved in listOf(ltr, rtl)) {
        val fitted = resolved.fitSmoothingTo(size)
        assertThat(fitted.withoutSmoothing()).isEqualTo(resolved.withoutSmoothing())
        assertThat(fitted.extents().isRadiusDisjoint(size, slack = 0.0001f)).isTrue()
      }
    }
  }

  @Test
  fun scaledMergedField_hasPositiveRectsAndFiniteUniforms() {
    seededCases({
      val count = nextInt(1, 5)
      val rects = List(count) {
        Rect(
          Offset(nextInt(-100, 101) / 4f, nextInt(-100, 101) / 4f),
          Size(nextInt(1, 201) / 4f, nextInt(1, 201) / 4f),
        )
      }
      Triple(rects, nextInt(1, 25) / 8f, nextFloat())
    }) { (rects, scale, smoothing) ->
      val members = rects.map { rect ->
        val radii = ContinuousRoundedCornerShape(topStart = rect.minDimension / 2f, smoothing = smoothing)
          .resolveCornerRadiiPx(rect.size, Density(1f), LayoutDirection.Ltr)
        GlassMergedMember(rect, radii, Color.White, Color.Black)
      }
      val exact = members.withExactCorners()
      assertThat(exact.map { it.cornerRadii.withoutSmoothing() })
        .isEqualTo(members.map { it.cornerRadii.withoutSmoothing() })
      assertThat(exact.withExactCorners()).isEqualTo(exact)
      val field = GlassMergedField(exact, mergeDistancePx = 8f, opticalSize = Size(20f, 20f)).scaled(scale)
      assertThat(field.mergeDistancePx).isEqualTo(8f * scale)
      assertThat(field.opticalSize).isEqualTo(Size(20f * scale, 20f * scale))
      field.members.zip(members).forEach { (scaled, original) ->
        assertThat(scaled.rect.width).isEqualTo(original.rect.width * scale)
        assertThat(scaled.rect.height).isEqualTo(original.rect.height * scale)
      }
      val uniforms = ArrayCapturingUniforms()
      uniforms.setMergedFieldUniforms(field, includeLighting = true, includeOptics = true)
      assertThat(uniforms.arrays.getValue("memberRects").all(Float::isFinite)).isTrue()
      assertThat(uniforms.arrays.values.all { it.all(Float::isFinite) }).isTrue()
    }
  }

  @Test
  fun withPositiveSize_reopensCollapsedEdgesAtTheOriginAndAtLargeOffsets() {
    seededCases({
      val left = nextInt(-100, 101) / 4f
      val top = nextInt(-100, 101) / 4f
      Rect(left, top, left + nextInt(0, 2), top + nextInt(0, 2))
    }) { rect ->
      val repaired = rect.withPositiveSize()
      assertThat(repaired.topLeft).isEqualTo(rect.topLeft)
      assertThat(repaired.width > 0f && repaired.height > 0f).isTrue()
      assertThat(repaired.right).isEqualTo(if (rect.width > 0f) rect.right else nextFloatAbove(rect.left))
      assertThat(repaired.bottom).isEqualTo(if (rect.height > 0f) rect.bottom else nextFloatAbove(rect.top))
    }
  }

  @Test
  fun calculateLayerBounds_translatesWithInputAndCoversIt() {
    val effect = GlassRuntimeEffect()
    seededCases({
      Triple(
        Rect(Offset(nextInt(-100, 101) / 4f, nextInt(-100, 101) / 4f), Size(nextInt(8, 500) / 4f, nextInt(8, 500) / 4f)),
        Offset(nextInt(-100, 101) / 4f, nextInt(-100, 101) / 4f),
        nextInt(4, 17) / 4f,
      )
    }) { (rect, shift, density) ->
      val bounds = effect.calculateLayerBounds(rect, Density(density))
      val translated = effect.calculateLayerBounds(rect.translate(shift), Density(density))
      assertThat(bounds.left <= rect.left && bounds.top <= rect.top).isTrue()
      assertThat(bounds.right >= rect.right && bounds.bottom >= rect.bottom).isTrue()
      assertThat(translated.left).isCloseTo(bounds.left + shift.x, 0.0001f)
      assertThat(translated.top).isCloseTo(bounds.top + shift.y, 0.0001f)
      assertThat(translated.right).isCloseTo(bounds.right + shift.x, 0.0001f)
      assertThat(translated.bottom).isCloseTo(bounds.bottom + shift.y, 0.0001f)
    }
  }

  private fun nextFloatAbove(value: Float): Float = when {
    value < 0f -> Float.fromBits(value.toBits() - 1)
    value > 0f -> Float.fromBits(value.toBits() + 1)
    else -> MIN_GLASS_RENDER_VALUE
  }

  private fun weightAtGap(gap: Float): Float = GlassMergedField(
    members = listOf(
      GlassMergedMember(Rect(-1f, 0f, 0f, 1f), CornerRadii.zero, Color.Transparent, Color.Transparent),
      GlassMergedMember(Rect(gap, 0f, 2f, 1f), CornerRadii.zero, Color.Transparent, Color.Transparent),
    ),
    mergeDistancePx = 1f,
    opticalSize = Size(1f, 1f),
  ).memberStandaloneWeights().first()
}
