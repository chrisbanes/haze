// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.blur

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.skiaShader
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ScaleFactor
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.PlatformContext
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.createBlendRenderEffect
import dev.chrisbanes.haze.createColorFilterRenderEffect
import dev.chrisbanes.haze.createFractalNoiseShader
import dev.chrisbanes.haze.createRuntimeEffect
import dev.chrisbanes.haze.createRuntimeShaderRenderEffect
import dev.chrisbanes.haze.createShaderRenderEffect
import dev.chrisbanes.haze.then
import dev.chrisbanes.haze.trace
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.Matrix33

internal actual fun ShaderBrush.createScaledShader(size: Size, scale: ScaleFactor, offset: Offset): Shader {
  val shader = createShader(size)
  return if (scale.scaleX == 1f && scale.scaleY == 1f && offset == Offset.Zero) {
    shader
  } else {
    shader.skiaShader
      .makeWithLocalMatrix(Matrix33(scale.scaleX, 0f, offset.x, 0f, scale.scaleY, offset.y, 0f, 0f, 1f))
      .asComposeShader()
  }
}

internal actual fun BlurVisualEffect.constrainInputScaleForBrushes(scale: Float): Float = scale

private val NOISE_SHADER by lazy(LazyThreadSafetyMode.NONE) {
  createFractalNoiseShader(
    baseFrequencyX = 0.45f,
    baseFrequencyY = 0.45f,
    numOctaves = 4,
    seed = 2.0f,
  )
}

internal actual fun createCombinedNoiseTintRenderEffectOrNull(
  context: PlatformContext,
  input: PlatformRenderEffect,
  noiseFactor: Float,
  tintColor: Color,
): PlatformRenderEffect? = trace("HazeBlur.combinedNoiseTint") {
  // Animated styles miss the node effect cache every frame; compile this source once per process.
  val postProcess = createRuntimeShaderRenderEffect(
    effect = CombinedNoiseTintEffect.value,
    shaderNames = arrayOf("content"),
    inputs = arrayOf(null),
  ) {
    setChildShader("noise", NOISE_SHADER)
    setFloatUniform("noiseAlpha", noiseFactor.coerceIn(0f, 1f))
    // Match the packed sRGB tint that the separate color filter path applies via toArgb().
    setColorUniform("tintColor", Color(tintColor.toArgb()))
  }
  input.then(postProcess)
}

internal val CombinedNoiseTintEffect = lazy(LazyThreadSafetyMode.NONE) {
  createRuntimeEffect(COMBINED_NOISE_TINT_SKSL)
}

internal actual fun createNoiseEffect(
  context: PlatformContext,
  noiseFactor: Float,
  mask: Shader?,
): PlatformRenderEffect {
  val source = createShaderRenderEffect(NOISE_SHADER)

  val noiseEffect = if (noiseFactor < 1f) {
    val matrix = ColorMatrix(
      1f, 0f, 0f, 0f, 0f,
      0f, 1f, 0f, 0f, 0f,
      0f, 0f, 1f, 0f, 0f,
      0f, 0f, 0f, noiseFactor, 0f,
    )

    createColorFilterRenderEffect(ColorFilter.makeMatrix(matrix), source)
  } else {
    source
  }

  return when {
    mask != null -> {
      createBlendRenderEffect(
        blendMode = BlendMode.SrcIn,
        background = createShaderRenderEffect(mask),
        foreground = noiseEffect,
      )
    }

    else -> {
      noiseEffect
    }
  }
}
