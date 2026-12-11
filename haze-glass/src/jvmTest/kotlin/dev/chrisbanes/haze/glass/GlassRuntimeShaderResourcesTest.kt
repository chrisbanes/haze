// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import assertk.assertThat
import assertk.assertions.isEqualTo
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test

class GlassRuntimeShaderResourcesTest : ContextTest() {
  private val size = Size(240f, 80f)
  private val coordinates = GlassCoordinates(size, Offset.Zero, size, 1f)

  @Test
  fun updateStageShaderVariant_reportsWhichProgramsTheChangeInvalidates() {
    val resources = GlassRuntimeShaderResources(GlassRuntimeEffect(), PlatformGlassRuntimeEffectFactory)
    val circular = render(cornerRadii = CornerRadii(8f, 8f, 8f, 8f))
    val merged = render(field = mergedField(mergedMember(20f, 20f, 100f, 40f), mergedMember(130f, 20f, 100f, 40f)))
    val outset = render(cornerRadii = CornerRadii(8f, 8f, 8f, 8f), coordinates = coordinates.copy(pixelAligned = true))
    val continuous = render(cornerRadii = CornerRadii(8f, 8f, 8f, 8f, 0.6f, 0.6f, 0.6f, 0.6f))
    assertThat(merged.cornerShader).isEqualTo(GlassCornerShader.Circular)
    assertThat(continuous.cornerShader).isEqualTo(GlassCornerShader.Continuous)

    // The defaults are the circular, unmerged, no-outset variant.
    assertThat(resources.updateStageShaderVariant(circular)).isEqualTo(GlassStageShaderVariantChange.Unchanged)
    assertThat(resources.updateStageShaderVariant(merged)).isEqualTo(GlassStageShaderVariantChange.MergedOnly)
    assertThat(resources.updateStageShaderVariant(merged)).isEqualTo(GlassStageShaderVariantChange.Unchanged)
    assertThat(resources.updateStageShaderVariant(circular)).isEqualTo(GlassStageShaderVariantChange.MergedOnly)
    assertThat(resources.updateStageShaderVariant(outset)).isEqualTo(GlassStageShaderVariantChange.CornerOrCoverageOutset)
    assertThat(resources.updateStageShaderVariant(continuous)).isEqualTo(GlassStageShaderVariantChange.CornerOrCoverageOutset)
    assertThat(resources.stageShadersCornerShader).isEqualTo(GlassCornerShader.Continuous)
  }

  private fun render(
    cornerRadii: CornerRadii = CornerRadii(0f, 0f, 0f, 0f),
    field: GlassMergedField? = null,
    coordinates: GlassCoordinates = this.coordinates,
  ): GlassPreparedRender {
    val style = resolveGlassStyle(GlassRuntimeEffect(), size, Density(1f), LayoutDirection.Ltr)
    return buildGlassPreparedRender(
      params = buildGlassRenderParams(style.copy(mergedField = field), coordinates).copy(cornerRadii = cornerRadii),
      interactionUniforms = GlassInteractionUniforms(Offset.Zero, 0f, 0f, 1f, 0f),
      alpha = 1f,
      outputSize = IntSize(240, 80),
    )
  }
}
