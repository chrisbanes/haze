// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.RuntimeShaderUniformProvider
import dev.chrisbanes.haze.asUniformProvider
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

internal actual fun createGlassDepthInputRenderEffect(
  sharp: PlatformRenderEffect?,
  blur: PlatformRenderEffect?,
  depth: Float,
): PlatformRenderEffect? = null

internal actual val supportsFusedGlassRenderEffect: Boolean = false

// A Skiko layer replays its picture through saveLayer on every draw.
internal actual val retainsOffscreenGlassLayers: Boolean = false

// Compiled once per process and shared by every provider. A RuntimeEffect is immutable; each provider
// keeps its own RuntimeShaderBuilder. Never close() these: providers only drop their references.
private val GlassRimEffect by lazyGlassProgram { RuntimeEffect.makeForShader(GlassShaders.buildRim(false)) }
private val GlassMergedRimEffect by lazyGlassProgram { RuntimeEffect.makeForShader(GlassShaders.buildRim(true)) }
private val GlassMergedBackgroundEffect by lazyGlassProgram {
  RuntimeEffect.makeForShader(GlassShaders.buildMergedBackground())
}
private val GlassContinuousRimEffect by lazyGlassProgram {
  RuntimeEffect.makeForShader(GlassShaders.buildRim(merged = false, continuous = true))
}
private val GlassContinuousMergedRimEffect by lazyGlassProgram {
  RuntimeEffect.makeForShader(GlassShaders.buildRim(merged = true, continuous = true))
}
private val GlassContinuousMergedBackgroundEffect by lazyGlassProgram {
  RuntimeEffect.makeForShader(GlassShaders.buildMergedBackground(continuous = true))
}
private val GlassOverlappingRimEffect by lazyGlassProgram {
  RuntimeEffect.makeForShader(GlassShaders.buildRim(continuous = true, overlapping = true))
}
private val GlassOverlappingMergedRimEffect by lazyGlassProgram {
  RuntimeEffect.makeForShader(GlassShaders.buildRim(merged = true, continuous = true, overlapping = true))
}
private val GlassOverlappingMergedBackgroundEffect by lazyGlassProgram {
  RuntimeEffect.makeForShader(GlassShaders.buildMergedBackground(continuous = true, overlapping = true))
}

internal actual fun createGlassRimBrushProvider(merged: Boolean, corners: GlassCornerShader): GlassRimBrushProvider? {
  val effect = when (corners) {
    GlassCornerShader.Circular -> if (merged) GlassMergedRimEffect else GlassRimEffect
    GlassCornerShader.Continuous -> if (merged) GlassContinuousMergedRimEffect else GlassContinuousRimEffect
    GlassCornerShader.Overlapping -> if (merged) GlassOverlappingMergedRimEffect else GlassOverlappingRimEffect
  } ?: return null
  return runCatchingGlassRim { SkiaGlassRimBrushProvider(effect) }.getOrNull()
}

internal class SkiaGlassRimBrushProvider(
  internal val effect: RuntimeEffect,
  private val builder: RuntimeShaderBuilder = RuntimeShaderBuilder(effect),
  private val uniforms: RuntimeShaderUniformProvider = builder.asUniformProvider(),
) : GlassRimBrushProvider {
  private val scratch = MergedFieldUniformScratch()

  override fun invoke(key: GlassRimEffectKey): Brush? {
    uniforms.setRimUniforms(key, scratch = scratch)
    return runCatchingGlassRim {
      // Skia snapshots the uniforms, so each recorded rim needs its own shader.
      ShaderBrush(builder.makeShader().asComposeShader())
    }.getOrNull()
  }
}

internal actual fun DrawScope.supportsGlassRimBrush(): Boolean = true

internal actual fun createGlassMergedBackgroundShaderProvider(
  corners: GlassCornerShader,
): GlassMergedBackgroundShaderProvider? {
  val effect = when (corners) {
    GlassCornerShader.Circular -> GlassMergedBackgroundEffect
    GlassCornerShader.Continuous -> GlassContinuousMergedBackgroundEffect
    GlassCornerShader.Overlapping -> GlassOverlappingMergedBackgroundEffect
  } ?: return null
  return runCatchingGlassRim { SkiaGlassMergedBackgroundShaderProvider(effect) }.getOrNull()
}

internal class SkiaGlassMergedBackgroundShaderProvider(
  internal val effect: RuntimeEffect,
  private val builder: RuntimeShaderBuilder = RuntimeShaderBuilder(effect),
  private val uniforms: RuntimeShaderUniformProvider = builder.asUniformProvider(),
) : GlassMergedBackgroundShaderProvider {
  private val scratch = MergedFieldUniformScratch()

  override fun invoke(materialOrigin: Offset, field: GlassMergedField): Shader? {
    uniforms.setFloatUniform("materialOrigin", materialOrigin.x, materialOrigin.y)
    uniforms.setMergedFieldUniforms(field, includeBackground = true, scratch = scratch)
    return runCatchingGlassRim { builder.makeShader().asComposeShader() }.getOrNull()
  }
}
