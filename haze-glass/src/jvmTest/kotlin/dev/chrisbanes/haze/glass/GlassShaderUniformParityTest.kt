// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.skiaShader
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.each
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.test.ShaderUniformUploads
import kotlin.test.Test
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader

class GlassShaderUniformParityTest {
  @Test
  fun fusedSharpDetail_uploadsEachUniformExactlyOnce() {
    val params = params(merged = true, GlassCornerShader.Continuous, outset = true)
    val uniforms = ArrayCapturingUniforms()
    uniforms.setFusedUniforms(
      params.opticalEffectKey(),
      params.refractionDetailEffectKey(),
      interactionUniforms,
      circularOptics = true,
      MergedFieldUniformScratch(),
    )

    assertThat(uniforms.uploads.counts.values).each { it.isEqualTo(1) }
  }

  @Test
  fun fusedShaders_compileAndMatchUploads() {
    for (variant in opticalVariants()) {
      val (merged, corner, outset, interactive) = variant
      val params = params(merged, corner, outset)
      for (sharpDetail in booleans) {
        val optical = params.opticalEffectKey()
        val detail = if (sharpDetail) params.refractionDetailEffectKey() else null
        val interaction = if (interactive) interactionUniforms else null
        val source = GlassShaders.buildFused(interactive, sharpDetail, merged, corner.isContinuous, outset, corner.isOverlapping)
        verify("fused $variant sharpDetail=$sharpDetail", source) {
          setFusedUniforms(optical, detail, interaction, circularOptics = false, MergedFieldUniformScratch())
        }
        if (corner.isContinuous) {
          val circular = GlassShaders.buildFusedWithCircularOptics(interactive, sharpDetail, merged, outset, corner.isOverlapping)
          verify("fused circular optics $variant sharpDetail=$sharpDetail", circular) {
            setFusedUniforms(optical, detail, interaction, circularOptics = true, MergedFieldUniformScratch())
          }
        }
      }
    }
  }

  @Test
  fun opticalShaders_compileAndMatchUploads() {
    for (variant in opticalVariants()) {
      val (merged, corner, outset, interactive) = variant
      val source = GlassShaders.buildOptical(interactive, merged, corner.isContinuous, outset, corner.isOverlapping)
      verify("optical $variant", source) {
        val key = params(merged, corner, outset).opticalEffectKey()
        if (interactive) {
          setInteractiveOpticalUniforms(key, interactionUniforms, MergedFieldUniformScratch())
        } else {
          setOpticalUniforms(key)
        }
      }
    }
  }

  @Test
  fun refractionDetailShaders_compileAndMatchUploads() {
    for (variant in opticalVariants()) {
      val (merged, corner, outset, interactive) = variant
      val key = params(merged, corner, outset).refractionDetailEffectKey()
      val interaction = if (interactive) interactionUniforms else null
      for (coverageOnly in booleans) {
        val source = GlassShaders.buildRefractionDetail(interactive, coverageOnly, merged, corner.isContinuous, outset, corner.isOverlapping)
        verify("refraction detail $variant coverageOnly=$coverageOnly", source) {
          setRefractionDetailStageUniforms(key, interaction, MergedFieldUniformScratch())
        }
      }
      if (corner.isContinuous) {
        val circular = GlassShaders.buildRefractionDetailWithCircularOptics(interactive, merged, outset, corner.isOverlapping)
        verify("refraction detail circular optics $variant", circular) {
          setRefractionDetailStageUniforms(key, interaction, MergedFieldUniformScratch(), circularOptics = true)
        }
      }
    }
  }

  @Test
  fun rimShaders_compileAndMatchRenderEffectAndBrushUploads() {
    for (merged in booleans) {
      for (corner in GlassCornerShader.entries) {
        val source = GlassShaders.buildRim(merged, corner.isContinuous, corner.isOverlapping)
        val key = params(merged, corner).rimEffectKey()
        verify("rim render effect merged=$merged corner=$corner", source) {
          setRimUniforms(key, rasterized = true)
        }
        // The brush has no RenderEffect input. The rim declares content but never samples it.
        verify("rim brush merged=$merged corner=$corner", source, unusedDeclarations = setOf(GLASS_CONTENT_SHADER_NAME)) {
          setRimUniforms(key)
        }
      }
    }
  }

  @Test
  fun interactionShaders_compileAndMatchUploads() {
    for (merged in booleans) {
      for (corner in GlassCornerShader.entries) {
        val source = GlassShaders.buildInteractionLighting(merged, corner.isContinuous, corner.isOverlapping)
        val params = params(merged, corner)
        val key = GlassInteractionLightingKey(params.coordinates, params.edgeSoftnessPx, params.cornerRadii, params.mergedField)
        verify("interaction lighting merged=$merged corner=$corner", source) {
          setInteractionLightingUniforms(key, interactionUniforms)
        }
      }
    }
    verify("interaction output", GlassShaders.buildInteractionOutputComposite()) {
      setInteractionOutputUniforms(interactionUniforms, featherWidth = 8f)
    }
  }

  @Test
  fun mergedBackgroundShaders_compileAndMatchUploads() {
    for (corner in GlassCornerShader.entries) {
      val source = GlassShaders.buildMergedBackground(corner.isContinuous, corner.isOverlapping)
      val params = params(merged = true, corner)
      val uniforms = ArrayCapturingUniforms()
      compile("merged background corner=$corner", source).use { effect ->
        RuntimeShaderBuilder(effect).use { builder ->
          val provider = SkiaGlassMergedBackgroundShaderProvider(effect, builder, uniforms)
          provider(params.coordinates.materialOrigin, checkNotNull(params.mergedField))?.skiaShader?.close()
        }
      }
      assertThat(uniforms.uploads.diff(source), "merged background corner=$corner").isEmpty()
    }
  }

  @Test
  fun glassBlurShaders_compileAndMatchUploads() {
    for (horizontal in booleans) {
      for (progressive in booleans) {
        for (clamp in booleans) {
          val source = GlassShaders.buildBlur(horizontal, progressive, clamp)
          val key = params(merged = false, GlassCornerShader.Circular, outset = clamp)
            .copy(progressive = if (progressive) HazeProgressive.verticalGradient() else null)
            .blurEffectKey()
          val kernel = if (horizontal) key.plan.horizontalKernel else key.plan.verticalKernel
          Shader.makeEmpty().use { mask ->
            verify("blur horizontal=$horizontal progressive=$progressive clamp=$clamp", source) {
              setGlassBlurUniforms(key, kernel, size.width, size.height, if (progressive) mask.asComposeShader() else null)
            }
          }
        }
      }
    }
  }

  @Test
  fun uniformProbe_reportsMissingUndeclaredAndWrongSizeUploads() {
    val uniforms = ArrayCapturingUniforms()
    UniformArrayProbe.set(uniforms, count = 2)
    uniforms.setFloatUniform("unexpected", 1f)
    uniforms.setFloatUniform("values", floatArrayOf(1f))
    assertThat(uniforms.uploads.diff(UniformArrayProbe.SOURCE)).containsExactly(
      "Missing uniform: content (shader)",
      "Uniform type mismatch: values declared float[16], uploaded [float[16], float[1]]",
      "Undeclared upload: unexpected ([float[1]])",
    )
  }

  @Test
  fun uniformProbe_reportsDeclarationsThatDoNotMatchTheParser() {
    val source = """
      // uniform float commentedOut;
      uniform float supported;
      uniform float first, second;
      uniform float4 values[SLOT_COUNT];
      uniform highp float opacity;
      /* uniform float alsoCommentedOut; */
    """
    assertThat(ShaderUniformUploads().diff(source)).containsExactly(
      "Uniform parser read 1 of 4 declarations",
    )
  }

  private fun verify(
    variant: String,
    source: String,
    unusedDeclarations: Set<String> = emptySet(),
    upload: ArrayCapturingUniforms.() -> Unit,
  ) {
    compile(variant, source).close()
    val uniforms = ArrayCapturingUniforms()
    if (GLASS_CONTENT_SHADER_NAME !in unusedDeclarations) {
      // The RenderEffect factory binds this child via its named inputs, outside the upload lambda.
      Shader.makeEmpty().use { uniforms.setChildShader(GLASS_CONTENT_SHADER_NAME, it.asComposeShader()) }
    }
    uniforms.upload()
    assertThat(uniforms.uploads.diff(source, unusedDeclarations), variant).isEmpty()
  }

  private fun compile(variant: String, source: String): RuntimeEffect = try {
    RuntimeEffect.makeForShader(source)
  } catch (e: RuntimeException) {
    throw AssertionError("Skiko could not compile $variant", e)
  }

  private fun opticalVariants() = sequence {
    for (merged in booleans) {
      for (corner in GlassCornerShader.entries) {
        for (outset in booleans) {
          for (interactive in booleans) yield(OpticalVariant(merged, corner, outset, interactive))
        }
      }
    }
  }

  private fun params(merged: Boolean, corner: GlassCornerShader, outset: Boolean = false): GlassRenderParams {
    val radii = when (corner) {
      GlassCornerShader.Circular -> CornerRadii(10f, 10f, 10f, 10f)
      GlassCornerShader.Continuous -> CornerRadii(10f, 10f, 10f, 10f, 1f, 1f, 1f, 1f)
      GlassCornerShader.Overlapping -> CornerRadii(44f, 0f, 44f, 0f, 1f, 0f, 1f, 0f)
    }
    val field = if (merged) {
      mergedField(
        mergedMember(0f, 0f, 48f, 48f).copy(cornerRadii = radii),
        mergedMember(45f, 0f, 48f, 48f).copy(cornerRadii = radii),
      )
    } else {
      null
    }
    val coordinates = GlassCoordinates(
      size,
      Offset(3f, 2f),
      size,
      1f,
      pixelAligned = outset,
      captureBounds = if (outset) Rect(Offset.Zero, size) else null,
    )
    return buildGlassRenderParams(style, coordinates).copy(cornerRadii = radii, mergedField = field)
  }

  private data class OpticalVariant(
    val merged: Boolean,
    val corner: GlassCornerShader,
    val outset: Boolean,
    val interactive: Boolean,
  )

  private val size = Size(96f, 64f)
  private val style = resolveGlassStyle(GlassRuntimeEffect(), size, Density(1f), LayoutDirection.Ltr)
  private val interactionUniforms = GlassInteractionUniforms(Offset(16f, 12f), 24f, 0.5f, 1.5f, 0.2f)
  private val booleans = listOf(false, true)
}
