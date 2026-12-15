// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.blur

import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradient
import androidx.compose.ui.graphics.RadialGradient
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.SweepGradient
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFold
import dev.chrisbanes.haze.HazeLogger
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.PlatformContext
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.RuntimeShaderRenderEffectException
import dev.chrisbanes.haze.asBrush
import dev.chrisbanes.haze.blendForeground
import dev.chrisbanes.haze.createBlendColorFilter
import dev.chrisbanes.haze.createBlendRenderEffect
import dev.chrisbanes.haze.createBlurRenderEffect
import dev.chrisbanes.haze.createColorFilterRenderEffect
import dev.chrisbanes.haze.createOffsetRenderEffect
import dev.chrisbanes.haze.createProgressiveBlurRenderEffect
import dev.chrisbanes.haze.createShaderRenderEffect
import dev.chrisbanes.haze.isRuntimeShaderRenderEffectSupported
import dev.chrisbanes.haze.then
import dev.chrisbanes.haze.toPlatformColorFilter

@RequiresApi(31)
internal fun createRenderEffect(
  context: PlatformContext,
  density: Density,
  params: RenderEffectParams,
  combinedNoiseTint: (PlatformContext, PlatformRenderEffect, Float, Color) -> PlatformRenderEffect? =
    ::createCombinedNoiseTintRenderEffectOrNull,
): PlatformRenderEffect {
  val blurRadius = params.blurRadius * params.scale
  require(blurRadius >= 0.dp) { "blurRadius needs to be equal or greater than 0.dp" }
  val scale = params.captureScale
  val size = ceil(Size(params.contentSize.width * scale.scaleX, params.contentSize.height * scale.scaleY))
  val offset = Offset(params.contentOffset.x * scale.scaleX, params.contentOffset.y * scale.scaleY)

  val blurRadiusPx = params.resolveBlurRadiusPx(density)
  val progressiveBrush = params.progressive?.asBrush()
  val progressiveShader = progressiveBrush?.toShader(params.contentSize, scale)
  val positionedProgressiveShader = if (params.noiseFactor.hasVisibleNoise() || params.colorEffects.isNotEmpty()) {
    if (offset == Offset.Zero) progressiveShader else progressiveBrush?.toShader(params.contentSize, scale, offset)
  } else {
    null
  }

  val input: PlatformRenderEffect? = if (
    params.backgroundColor.isSpecified && params.backgroundColor.alpha > 0f
  ) {
    Brush.linearGradient(listOf(params.backgroundColor, params.backgroundColor))
      .toShader(size)
      ?.let(::createShaderRenderEffect)
      ?.let { background ->
        createBlendRenderEffect(
          blendMode = BlendMode.SrcOver,
          background = background,
          foreground = createOffsetRenderEffect(0f, 0f),
        )
      }
  } else {
    null
  }

  val blur = if (progressiveShader != null && isRuntimeShaderRenderEffectSupported()) {
    // If we've been provided with a progressive/gradient blur shader, we need to use
    // our custom blur via a runtime shader (requires runtime shader support)
    val crop = progressiveCaptureCrop(params.contentSize, params.contentOffset, scale, params.captureSize)
    val progressive = createProgressiveBlurRenderEffect(
      blurRadiusPx = blurRadiusPx,
      size = crop.size,
      offset = crop.topLeft,
      mask = progressiveShader,
      maskOrigin = offset,
      // Gate on the requested scale: Quality's capture scale dips below 1 when a fractional layer
      // rounds down, but Quality must not repeat its edge.
      repeatEdge = params.scale < 1f,
    )
    input?.then(progressive) ?: progressive
  } else {
    // Platform-specific blur creation
    createBlurRenderEffect(
      radiusX = blurRadiusPx,
      radiusY = blurRadiusPx,
      tileMode = params.blurTileMode,
      input = input,
    ) ?: input ?: createOffsetRenderEffect(0f, 0f)
  }

  val combinedNoiseTintEffect = params.combinedNoiseTintColor()?.let { tintColor ->
    try {
      combinedNoiseTint(context, blur, params.noiseFactor, tintColor)
    } catch (failure: RuntimeShaderRenderEffectException) {
      // The combined pass is an optimisation: the separate noise and tint graph below is equivalent.
      HazeLogger.d(BlurVisualEffect.TAG) { "Combined noise/tint pass unavailable, composing separately: $failure" }
      null
    }
  }

  val styled = combinedNoiseTintEffect ?: run {
    val blurWithNoise = if (params.noiseFactor.hasVisibleNoise()) {
      blur.blendForeground(
        foreground = createNoiseEffect(
          context = context,
          noiseFactor = params.noiseFactor,
          mask = positionedProgressiveShader,
        ),
        blendMode = BlendMode.Softlight,
        // Only the mask lives in content coordinates. Unmasked noise stays in layer coordinates;
        // offsetting it would shift it off the expanded layer.
        offset = Offset.Zero,
      )
    } else {
      blur
    }

    blurWithNoise.withTints(
      params.colorEffects,
      params.contentSize,
      scale,
      offset,
      params.colorEffectsAlphaModulate,
      positionedProgressiveShader,
    )
  }

  val progressiveMasked = styled
    .withMask(params.progressiveMask, params.contentSize, scale, offset)
    .let { masked ->
      if (params.retainInputWhenMasked && params.progressiveMask != null) {
        createOffsetRenderEffect(0f, 0f).blendForeground(masked, BlendMode.SrcOver)
      } else {
        masked
      }
    }

  // The user's mask fades the complete output, including any retained input.
  return progressiveMasked.withMask(params.mask, params.contentSize, scale, offset)
}

internal fun Float.hasVisibleNoise(): Boolean = this > 0f

internal fun RenderEffectParams.combinedNoiseTintColor(): Color? {
  if (!noiseFactor.hasVisibleNoise() || progressive != null || mask != null || progressiveMask != null) {
    return null
  }
  val tint = colorEffects.singleOrNull() as? TintColorHazeColorEffect ?: return null
  if (tint.blendMode != BlendMode.SrcOver) return null

  return tint.resolveColor(colorEffectsAlphaModulate)
}

internal const val COMBINED_NOISE_TINT_SKSL = """
  uniform shader content;
  uniform shader noise;
  uniform float noiseAlpha;
  layout(color) uniform half4 tintColor;

  half guardedDivide(half numerator, half denominator) {
    return denominator == 0.0 ? 0.0 : numerator / denominator;
  }

  half softLightComponent(half2 source, half2 destination) {
    if (2.0 * source.x <= source.y) {
      return guardedDivide(
        destination.x * destination.x * (source.y - 2.0 * source.x),
        destination.y
      ) + (1.0 - destination.y) * source.x
        + destination.x * (-source.y + 2.0 * source.x + 1.0);
    } else if (4.0 * destination.x <= destination.y) {
      half destinationSquared = destination.x * destination.x;
      half destinationCubed = destinationSquared * destination.x;
      half destinationAlphaSquared = destination.y * destination.y;
      half destinationAlphaCubed = destinationAlphaSquared * destination.y;
      return guardedDivide(
        destinationAlphaSquared
          * (source.x - destination.x * (3.0 * source.y - 6.0 * source.x - 1.0))
          + 12.0 * destination.y * destinationSquared * (source.y - 2.0 * source.x)
          - 16.0 * destinationCubed * (source.y - 2.0 * source.x)
          - destinationAlphaCubed * source.x,
        destinationAlphaSquared
      );
    } else {
      return destination.x * (source.y - 2.0 * source.x + 1.0)
        + source.x
        - sqrt(destination.y * destination.x) * (source.y - 2.0 * source.x)
        - destination.y * source.x;
    }
  }

  half4 softLight(half4 source, half4 destination) {
    if (destination.a == 0.0) {
      return source;
    }
    return half4(
      softLightComponent(source.ra, destination.ra),
      softLightComponent(source.ga, destination.ga),
      softLightComponent(source.ba, destination.ba),
      source.a + (1.0 - source.a) * destination.a
    );
  }

  half4 main(float2 coord) {
    half4 blurred = content.eval(coord);
    half4 noiseColor = noise.eval(coord) * noiseAlpha;
    half4 withNoise = softLight(noiseColor, blurred);
    half4 tint = tintColor.rgb1 * tintColor.a;
    return tint + withNoise * (1.0 - tintColor.a);
  }
"""

internal expect fun createCombinedNoiseTintRenderEffectOrNull(
  context: PlatformContext,
  input: PlatformRenderEffect,
  noiseFactor: Float,
  tintColor: Color,
): PlatformRenderEffect?

/**
 * Creates the platform-specific noise effect.
 * - On Android: Uses a bitmap texture shader
 * - On Skiko: Uses a fractal noise shader
 */
internal expect fun createNoiseEffect(
  context: PlatformContext,
  noiseFactor: Float,
  mask: Shader?,
): PlatformRenderEffect

private fun PlatformRenderEffect.withTints(
  effects: List<HazeColorEffect>,
  size: Size,
  scale: ScaleFactor,
  offset: Offset,
  alphaModulate: Float = 1f,
  mask: Shader? = null,
): PlatformRenderEffect = effects.fastFold(this) { acc, effect ->
  acc.withColorEffect(effect, size, scale, offset, alphaModulate, mask)
}

private fun PlatformRenderEffect.withColorEffect(
  effect: HazeColorEffect,
  size: Size,
  scale: ScaleFactor,
  offset: Offset,
  alphaModulate: Float = 1f,
  mask: Shader? = null,
): PlatformRenderEffect {
  return when (effect) {
    is TintBrushHazeColorEffect -> withBrushTint(effect, size, scale, offset, alphaModulate, mask)
    is TintColorHazeColorEffect -> withColorTint(effect, alphaModulate, mask)
    is ColorFilterHazeColorEffect -> withColorFilter(effect, alphaModulate, mask)
  }
}

/**
 * Applies a brush-based tint with optional mask.
 *
 * Order: brush → alphaModulate → mask → blend
 */
private fun PlatformRenderEffect.withBrushTint(
  effect: TintBrushHazeColorEffect,
  size: Size,
  scale: ScaleFactor,
  offset: Offset,
  alphaModulate: Float,
  mask: Shader?,
): PlatformRenderEffect {
  val tintBrush = effect.brush.toShader(size, scale, offset) ?: return this

  return applyMaskAndBlend(
    baseEffect = createShaderRenderEffect(tintBrush).withAlphaModulate(alphaModulate),
    blendMode = effect.blendMode,
    mask = mask,
  )
}

/**
 * Applies a color-based tint with optional mask.
 *
 * Order: color → alphaModulate → mask → blend
 */
private fun PlatformRenderEffect.withColorTint(
  effect: TintColorHazeColorEffect,
  alphaModulate: Float,
  mask: Shader?,
): PlatformRenderEffect {
  if (effect.blendMode == BlendMode.Dst) return this
  val tintColor = effect.resolveColor(alphaModulate) ?: return this

  val tintArgb = tintColor.toArgb()
  if (mask != null) {
    val maskedTint = createColorFilterRenderEffect(
      colorFilter = createBlendColorFilter(tintArgb, BlendMode.SrcIn),
      input = createShaderRenderEffect(mask),
    )
    return blendForeground(
      foreground = maskedTint,
      blendMode = effect.blendMode,
    )
  }
  if (effect.blendMode == BlendMode.DstIn && (tintArgb ushr 24) == 255) return this
  return createColorFilterRenderEffect(
    colorFilter = createBlendColorFilter(tintArgb, effect.blendMode),
    input = this,
  )
}

internal fun TintColorHazeColorEffect.resolveColor(alphaModulate: Float): Color? {
  val resolved = when {
    alphaModulate < 1f -> color.copy(alpha = color.alpha * alphaModulate)
    else -> color
  }
  return resolved.takeIf { it.alpha >= 0.005f }
}

/**
 * Applies a color filter effect with optional mask.
 *
 * Order: colorFilter → alphaModulate → mask → blend
 */
private fun PlatformRenderEffect.withColorFilter(
  effect: ColorFilterHazeColorEffect,
  alphaModulate: Float,
  mask: Shader?,
): PlatformRenderEffect {
  val filterEffect = createColorFilterRenderEffect(
    colorFilter = effect.colorFilter.toPlatformColorFilter(),
    input = this,
  ).withAlphaModulate(alphaModulate)

  val maskedFilter = if (mask != null) {
    createBlendRenderEffect(
      blendMode = BlendMode.SrcIn,
      background = createShaderRenderEffect(mask),
      foreground = filterEffect,
    )
  } else {
    filterEffect
  }

  return blendForeground(
    foreground = maskedFilter,
    blendMode = effect.blendMode,
  )
}

/** Scales this effect's alpha by [alphaModulate], adding no node when it is at least 1. */
private fun PlatformRenderEffect.withAlphaModulate(alphaModulate: Float): PlatformRenderEffect {
  if (alphaModulate >= 1f) return this
  return createColorFilterRenderEffect(
    colorFilter = createBlendColorFilter(
      color = Color.Black.copy(alpha = alphaModulate).toArgb(),
      blendMode = BlendMode.DstIn,
    ),
    input = this,
  )
}

/**
 * Applies mask and blends with background.
 */
private fun PlatformRenderEffect.applyMaskAndBlend(
  baseEffect: PlatformRenderEffect,
  blendMode: BlendMode,
  mask: Shader?,
): PlatformRenderEffect {
  val effectWithMask = if (mask != null) {
    createBlendRenderEffect(
      blendMode = BlendMode.SrcIn,
      background = createShaderRenderEffect(mask),
      foreground = baseEffect,
    )
  } else {
    baseEffect
  }

  return blendForeground(
    foreground = effectWithMask,
    blendMode = blendMode,
  )
}

private fun PlatformRenderEffect.withMask(
  brush: Brush?,
  size: Size,
  scale: ScaleFactor,
  offset: Offset,
): PlatformRenderEffect {
  val shader = brush?.toShader(size, scale, offset) ?: return this
  return blendForeground(
    foreground = createShaderRenderEffect(shader),
    blendMode = BlendMode.DstIn,
    offset = Offset.Zero,
  )
}

private fun Brush.toShader(
  size: Size,
  scale: ScaleFactor = ScaleFactor(1f, 1f),
  offset: Offset = Offset.Zero,
): Shader? = when {
  this is ShaderBrush -> createScaledShader(size, scale, offset)
  this is SolidColor -> Brush.linearGradient(listOf(value, value)).toShader(size, scale, offset)
  else -> null
}

internal fun Brush.isCustomShaderBrush(): Boolean = this is ShaderBrush &&
  this !is LinearGradient && this !is RadialGradient && this !is SweepGradient

/** Resolves brush geometry in content coordinates before scaling the generated shader. */
internal expect fun ShaderBrush.createScaledShader(size: Size, scale: ScaleFactor, offset: Offset): Shader

internal expect fun BlurVisualEffect.constrainInputScaleForBrushes(scale: Float): Float

/** Only retained inputs intersect logical bounds with a finite capture allocation. */
internal fun progressiveCaptureCrop(contentSize: Size, contentOffset: Offset, scale: ScaleFactor, captureSize: Size): Rect {
  val origin = Offset(contentOffset.x * scale.scaleX, contentOffset.y * scale.scaleY)
  val size = Size(contentSize.width * scale.scaleX, contentSize.height * scale.scaleY)
  if (!captureSize.isSpecified) return Rect(origin, ceil(size))
  return Rect(
    left = origin.x.coerceIn(0f, captureSize.width),
    top = origin.y.coerceIn(0f, captureSize.height),
    right = ((contentOffset.x + contentSize.width) * scale.scaleX).coerceIn(0f, captureSize.width),
    bottom = ((contentOffset.y + contentSize.height) * scale.scaleY).coerceIn(0f, captureSize.height),
  )
}
