// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.blur

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.Shader.TileMode.REPEAT
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ScaleFactor
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.PlatformContext
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.createBlendRenderEffect
import dev.chrisbanes.haze.createColorFilterRenderEffect
import dev.chrisbanes.haze.createRuntimeEffect
import dev.chrisbanes.haze.createRuntimeShaderRenderEffect
import dev.chrisbanes.haze.createShaderRenderEffect
import dev.chrisbanes.haze.then
import dev.chrisbanes.haze.trace
import dev.chrisbanes.haze.wrapRuntimeShaderConstruction

private var noiseTexture: Bitmap? = null

internal actual fun ShaderBrush.createScaledShader(size: Size, scale: ScaleFactor, offset: Offset): Shader {
  val shader = createShader(size)
  if (scale.scaleX == 1f && scale.scaleY == 1f && offset == Offset.Zero) return shader

  if (!isCustomShaderBrush()) {
    return shader.apply { setLocalMatrix(Matrix().apply { setValues(floatArrayOf(scale.scaleX, 0f, offset.x, 0f, scale.scaleY, offset.y, 0f, 0f, 1f)) }) }
  }
  if (Build.VERSION.SDK_INT >= 33) {
    return wrapRuntimeShaderConstruction {
      RuntimeShader(
        """
          uniform shader source;
          uniform float2 scale;
          uniform float2 origin;
          half4 main(float2 coord) { return source.eval((coord - origin) / scale); }
        """.trimIndent(),
      )
    }.apply {
      setInputShader("source", shader)
      setFloatUniform("scale", scale.scaleX, scale.scaleY)
      setFloatUniform("origin", offset.x, offset.y)
    }
  }
  error("API 31/32 custom shaders require logical output-stage styling")
}

internal actual fun BlurVisualEffect.constrainInputScaleForBrushes(scale: Float): Float {
  if (Build.VERSION.SDK_INT !in 31..32 || scale == 1f) return scale

  // API 31–32 cannot transform an arbitrary shader without changing its local matrices.
  // Keep capture and filtering at the same full resolution for these brushes.
  return if (hasCustomShaderBrush()) BLUR_FULL_RESOLUTION_SCALE else scale
}

/**
 * Whether a mask, progressive brush or brush tint uses a custom shader, which API 31–32 and the
 * runtime-shader fallback draw logically.
 */
internal fun BlurVisualEffect.hasCustomShaderBrush(): Boolean =
  mask?.isCustomShaderBrush() == true ||
    (progressive as? HazeProgressive.Brush)?.brush?.isCustomShaderBrush() == true ||
    colorEffects.any { it is TintBrushHazeColorEffect && it.brush.isCustomShaderBrush() }

internal fun Context.getNoiseTexture(): Bitmap {
  val cached = noiseTexture
  if (cached != null && !cached.isRecycled) {
    return cached
  }

  return BitmapFactory.decodeResource(resources, R.drawable.haze_noise).also { decoded ->
    noiseTexture = decoded
  }
}

// One texel per pixel of the surface the noise is drawn on; scaling the texture enlarges the grain.
internal fun Context.createNoiseShader(): BitmapShader = BitmapShader(getNoiseTexture(), REPEAT, REPEAT)

@RequiresApi(31)
internal actual fun createCombinedNoiseTintRenderEffectOrNull(
  context: PlatformContext,
  input: PlatformRenderEffect,
  noiseFactor: Float,
  tintColor: Color,
): PlatformRenderEffect? {
  if (Build.VERSION.SDK_INT < 33) return null

  return trace("HazeBlur.combinedNoiseTint") {
    // Animated styles miss the node effect cache every frame; compile this source once per process.
    val postProcess = createRuntimeShaderRenderEffect(
      effect = CombinedNoiseTintEffect.value,
      shaderNames = arrayOf("content"),
      inputs = arrayOf(null),
    ) {
      setChildShader("noise", context.createNoiseShader())
      setFloatUniform("noiseAlpha", noiseFactor.coerceIn(0f, 1f))
      // Keep the packed sRGB tint that the per-effect RuntimeShader received.
      setColorUniform("tintColor", Color(tintColor.toArgb()))
    }
    input.then(postProcess)
  }
}

internal val CombinedNoiseTintEffect = lazy(LazyThreadSafetyMode.NONE) {
  createRuntimeEffect(COMBINED_NOISE_TINT_SKSL)
}

@RequiresApi(31)
internal actual fun createNoiseEffect(
  context: PlatformContext,
  noiseFactor: Float,
  mask: Shader?,
): PlatformRenderEffect {
  val noiseAlpha = noiseFactor.coerceIn(0f, 1f)
  val baseNoiseEffect = createShaderRenderEffect(context.createNoiseShader())
  val noiseEffect = if (noiseAlpha < 1f) {
    val matrix = ColorMatrix().apply { setScale(1f, 1f, 1f, noiseAlpha) }
    createColorFilterRenderEffect(ColorMatrixColorFilter(matrix), baseNoiseEffect)
  } else {
    baseNoiseEffect
  }

  return when {
    mask != null -> {
      // If we have a mask, we need to apply it to the noise bitmap shader via a blend mode
      createBlendRenderEffect(
        blendMode = BlendMode.SrcIn,
        background = createShaderRenderEffect(mask),
        foreground = noiseEffect,
      )
    }
    else -> noiseEffect
  }
}
