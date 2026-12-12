// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import dev.chrisbanes.haze.test.seededCases
import kotlin.test.Test

class GlassDirtyMaskPropertyTest {
  @Test
  fun mask_matchesSetAlgebraAcrossAll64Bits() {
    seededCases({
      val a = nextLong()
      val flags = nextLong()
      val b = if (nextBoolean()) a and flags else flags
      Triple(a, b, nextLong())
    }) { (a, b, c) ->
      val set = a.bits()
      val flags = b.bits()
      val mask = GlassDirtyMask(a)
      assertThat(mask + b).isEqualTo((set union flags).toMask())
      assertThat(mask - b).isEqualTo((set subtract flags).toMask())
      assertThat(b in mask).isEqualTo(set.containsAll(flags))
      assertThat(mask.any(b)).isEqualTo((set intersect flags).isNotEmpty())
      assertThat((mask + b) + c).isEqualTo((mask + c) + b)
      assertThat((mask - b) - c).isEqualTo(mask - (b or c))
      assertThat(mask + 0L).isEqualTo(mask)
      assertThat((mask - a).isEmpty()).isTrue()
      assertThat(0L in mask).isTrue()
    }
  }

  @Test
  fun dirtyFields_areDistinctSingleBits() {
    assertThat(fields.map(Long::countOneBits)).isEqualTo(List(fields.size) { 1 })
    assertThat(fields.toSet().size).isEqualTo(fields.size)
  }

  @Test
  fun compositeFlags_preserveFieldMembership() {
    val layerBoundsFlags = listOf(
      GlassDirtyFields.Optics,
      GlassDirtyFields.ChromaticAberration,
      GlassDirtyFields.EdgeSoftness,
      GlassDirtyFields.Shape,
      GlassDirtyFields.InteractionLayerBounds,
      GlassDirtyFields.Accessibility,
      GlassDirtyFields.MergedField,
      GlassDirtyFields.OpticalSize,
      GlassDirtyFields.DrawOutset,
    )
    assertThat(GlassDirtyFields.All).isEqualTo(fields.combined())
    assertThat(GlassDirtyFields.InvalidateFlags)
      .isEqualTo((fields - GlassDirtyFields.InteractionLayerBounds).combined())
    assertThat(GlassDirtyFields.LayerBoundsFlags).isEqualTo(layerBoundsFlags.combined())
    assertThat(GlassDirtyFields.StyleResolutionFlags)
      .isEqualTo((fields - GlassDirtyFields.InteractionLayerBounds - GlassDirtyFields.Interaction).combined())
    assertThat(GlassDirtyFields.ClipDecisionFlags)
      .isEqualTo(GlassDirtyFields.Shape or GlassDirtyFields.EdgeSoftness or GlassDirtyFields.Accessibility)
    assertThat(GlassDirtyFields.DelegateSelectionFlags).isEqualTo(GlassDirtyFields.RuntimeEffectFactory)
  }

  private val fields = listOf(
    GlassDirtyFields.Optics,
    GlassDirtyFields.SpecularIntensity,
    GlassDirtyFields.AmbientResponse,
    GlassDirtyFields.BackgroundColor,
    GlassDirtyFields.Tint,
    GlassDirtyFields.EdgeSoftness,
    GlassDirtyFields.EdgeShadow,
    GlassDirtyFields.LightPosition,
    GlassDirtyFields.ChromaticAberration,
    GlassDirtyFields.Shape,
    GlassDirtyFields.SurfaceProfile,
    GlassDirtyFields.ChromaticAberrationMode,
    GlassDirtyFields.Alpha,
    GlassDirtyFields.Contrast,
    GlassDirtyFields.WhitePoint,
    GlassDirtyFields.ChromaMultiplier,
    GlassDirtyFields.ContentNormalBlend,
    GlassDirtyFields.SpecularExponent,
    GlassDirtyFields.FresnelExponent,
    GlassDirtyFields.Style,
    GlassDirtyFields.InteractionLayerBounds,
    GlassDirtyFields.Interaction,
    GlassDirtyFields.RuntimeEffectFactory,
    GlassDirtyFields.PerformanceMode,
    GlassDirtyFields.Accessibility,
    GlassDirtyFields.MergedField,
    GlassDirtyFields.OpticalSize,
    GlassDirtyFields.DrawOutset,
    GlassDirtyFields.RimHighlight,
    GlassDirtyFields.EdgeOutline,
  )

  private fun List<Long>.combined(): Long = fold(0L) { mask, field -> mask or field }

  private fun Long.bits(): Set<Int> = (0..63).filterTo(mutableSetOf()) { this and (1L shl it) != 0L }

  private fun Set<Int>.toMask(): GlassDirtyMask = GlassDirtyMask(fold(0L) { value, bit -> value or (1L shl bit) })
}
