// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.blur

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.skiaPaint
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotNull
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.PlatformContext
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.test.ContextTest
import kotlin.math.abs
import kotlin.test.Test

class CombinedNoiseTintRenderEffectTest : ContextTest() {

  @Test
  fun combinedEffect_matchesSeparateNoiseAndTintGraph() {
    for (case in PARITY_CASES) {
      val params = params(
        blurRadius = case.blurRadius,
        noiseFactor = case.noiseFactor,
        contentOffset = case.contentOffset,
        colorEffects = listOf(HazeColorEffect.tint(case.tint)),
      )

      var fusedInvocations = 0
      var fusedCreated: PlatformRenderEffect? = null
      val fusedEffect = createRenderEffect(
        context = PlatformContext.INSTANCE,
        density = Density(1f),
        params = params,
      ) { ctx, input, noise, tint ->
        fusedInvocations++
        createCombinedNoiseTintRenderEffectOrNull(ctx, input, noise, tint).also { fusedCreated = it }
      }

      assertThat(fusedInvocations, "$case fused invocations").isEqualTo(1)
      assertThat(fusedCreated, "$case fused effect").isNotNull()

      val separateEffect = createRenderEffect(
        context = PlatformContext.INSTANCE,
        density = Density(1f),
        params = params,
        combinedNoiseTint = { _, _, _, _ -> null },
      )

      val fusedPixels = raster(fusedEffect, params, translucentContent = case.translucentContent)
      val separatePixels = raster(separateEffect, params, translucentContent = case.translucentContent)

      val tolerance = if (case.translucentContent) TRANSLUCENT_TOLERANCE else TOLERANCE
      assertThat(maxChannelDifference(fusedPixels, separatePixels), "$case max channel difference")
        .isLessThanOrEqualTo(tolerance)
    }
  }

  @Test
  fun retainedEffects_keepTheirOwnUniforms() {
    val paramsA = params(
      noiseFactor = 0.25f,
      colorEffects = listOf(HazeColorEffect.tint(Color.Red.copy(alpha = 0.35f))),
    )
    val paramsB = params(
      noiseFactor = 0.85f,
      colorEffects = listOf(HazeColorEffect.tint(P3_TINT)),
    )

    val fusedA = createRenderEffect(PlatformContext.INSTANCE, Density(1f), paramsA)
    val fusedB = createRenderEffect(PlatformContext.INSTANCE, Density(1f), paramsB)

    // Churn the shared compiled RuntimeEffect with other uniforms.
    repeat(24) { index ->
      val churnParams = params(
        noiseFactor = (index + 1) / 24f,
        colorEffects = listOf(HazeColorEffect.tint(Color.Green.copy(alpha = (index + 1) / 24f))),
      )
      createRenderEffect(PlatformContext.INSTANCE, Density(1f), churnParams)
    }

    val separateA = createRenderEffect(PlatformContext.INSTANCE, Density(1f), paramsA) { _, _, _, _ -> null }
    val separateB = createRenderEffect(PlatformContext.INSTANCE, Density(1f), paramsB) { _, _, _, _ -> null }

    val pixelsA = raster(fusedA, paramsA)
    val pixelsB = raster(fusedB, paramsB)
    val pixelsAAgain = raster(fusedA, paramsA)
    val referenceA = raster(separateA, paramsA)
    val referenceB = raster(separateB, paramsB)

    assertThat(maxChannelDifference(pixelsA, referenceA), "A vs reference").isLessThanOrEqualTo(TOLERANCE)
    assertThat(maxChannelDifference(pixelsB, referenceB), "B vs reference").isLessThanOrEqualTo(TOLERANCE)
    assertThat(maxChannelDifference(pixelsAAgain, referenceA), "A again vs reference").isLessThanOrEqualTo(TOLERANCE)
    assertThat(maxChannelDifference(pixelsA, pixelsB), "A vs B differ").isGreaterThan(0.1f)
  }

  @Test
  fun controls_noiseAndTintChangeOutput() {
    val tint = Color(0.2f, 0.5f, 0.8f, 0.4f)
    val withNoiseParams = params(noiseFactor = 1f, colorEffects = listOf(HazeColorEffect.tint(tint)))
    val withoutNoiseParams = params(noiseFactor = 0f, colorEffects = listOf(HazeColorEffect.tint(tint)))
    val opaqueTintParams = params(noiseFactor = 0.5f, colorEffects = listOf(HazeColorEffect.tint(Color.Green)))

    val withNoise = raster(createRenderEffect(PlatformContext.INSTANCE, Density(1f), withNoiseParams), withNoiseParams)
    val withoutNoise = raster(createRenderEffect(PlatformContext.INSTANCE, Density(1f), withoutNoiseParams), withoutNoiseParams)
    val opaqueTint = raster(createRenderEffect(PlatformContext.INSTANCE, Density(1f), opaqueTintParams), opaqueTintParams)

    assertThat(maxChannelDifference(withNoise, withoutNoise), "noise changes output").isGreaterThan(0.02f)
    assertThat(maxChannelDifference(withNoise, opaqueTint), "tint changes output").isGreaterThan(0.1f)
  }

  @Test
  fun ineligibleStyles_skipCombinedPath() {
    val tint = HazeColorEffect.tint(Color.Red.copy(alpha = 0.5f))
    val ineligible = listOf(
      params(noiseFactor = 0f, colorEffects = listOf(tint)),
      params(noiseFactor = 0.5f, colorEffects = listOf(tint), mask = SolidColor(Color.Black)),
      params(noiseFactor = 0.5f, colorEffects = listOf(tint), progressiveMask = SolidColor(Color.Black)),
      params(noiseFactor = 0.5f, colorEffects = listOf(tint), progressive = HazeProgressive.verticalGradient()),
      params(noiseFactor = 0.5f, colorEffects = listOf(tint, tint)),
      params(noiseFactor = 0.5f, colorEffects = listOf(HazeColorEffect.tint(Color.Red, BlendMode.Multiply))),
    )

    for (params in ineligible) {
      var invocations = 0
      createRenderEffect(PlatformContext.INSTANCE, Density(1f), params) { _, _, _, _ ->
        invocations++
        error("Combined path must not run for ineligible params: $params")
      }
      assertThat(invocations, "invocations for $params").isEqualTo(0)
    }
  }

  private fun params(
    blurRadius: Dp = 8.dp,
    noiseFactor: Float,
    contentOffset: Offset = Offset.Zero,
    colorEffects: List<HazeColorEffect>,
    mask: Brush? = null,
    progressiveMask: Brush? = null,
    progressive: HazeProgressive? = null,
  ): RenderEffectParams = RenderEffectParams(
    blurRadius = blurRadius,
    noiseFactor = noiseFactor,
    scale = 1f,
    contentSize = Size(LAYER_SIZE.toFloat(), LAYER_SIZE.toFloat()),
    contentOffset = contentOffset,
    colorEffects = colorEffects,
    colorEffectsAlphaModulate = 1f,
    mask = mask,
    progressiveMask = progressiveMask,
    progressive = progressive,
    blurTileMode = TileMode.Clamp,
  )

  private fun raster(
    effect: PlatformRenderEffect,
    params: RenderEffectParams,
    translucentContent: Boolean = false,
  ): PixelMap {
    val width = (params.contentSize.width + params.contentOffset.x * 2f).toInt()
    val height = (params.contentSize.height + params.contentOffset.y * 2f).toInt()
    val bounds = Rect(0f, 0f, width.toFloat(), height.toFloat())
    return ImageBitmap(width, height).also { bitmap ->
      with(Canvas(bitmap)) {
        saveLayer(bounds, Paint().apply { skiaPaint.imageFilter = effect })
        drawChecker(width, height, translucent = translucentContent)
        restore()
      }
    }.toPixelMap()
  }

  private fun Canvas.drawChecker(width: Int, height: Int, translucent: Boolean) {
    val tileW = width / 4f
    val tileH = height / 4f
    for (x in 0..3) {
      for (y in 0..3) {
        val baseColor = if ((x + y) % 2 == 0) Color(0xFF2050C0) else Color(0xFFE0A030)
        val color = if (translucent) baseColor.copy(alpha = 0.4f) else baseColor
        drawRect(
          rect = Rect(x * tileW, y * tileH, (x + 1) * tileW, (y + 1) * tileH),
          paint = Paint().apply { this.color = color },
        )
      }
    }
  }

  private fun maxChannelDifference(first: PixelMap, second: PixelMap): Float {
    assertThat(first.width).isEqualTo(second.width)
    assertThat(first.height).isEqualTo(second.height)
    var maxDiff = 0f
    for (y in 0 until first.height) {
      for (x in 0 until first.width) {
        val a = first[x, y]
        val b = second[x, y]
        val diff = maxOf(
          abs(a.red - b.red),
          abs(a.green - b.green),
          abs(a.blue - b.blue),
          abs(a.alpha - b.alpha),
        )
        if (diff > maxDiff) maxDiff = diff
      }
    }
    return maxDiff
  }

  private data class ParityCase(
    val tint: Color,
    val noiseFactor: Float,
    val translucentContent: Boolean = false,
    val contentOffset: Offset = Offset.Zero,
    val blurRadius: Dp = 8.dp,
  )

  private companion object {
    const val TOLERANCE = 2f / 255f

    // The separate graph quantises between noise, SoftLight, and tint passes; unpremultiplying
    // translucent output in PixelMap amplifies a 1-LSB premultiplied difference up to 3/255.
    const val TRANSLUCENT_TOLERANCE = 3f / 255f
    const val LAYER_SIZE = 48

    val SRGB_TRANSLUCENT = Color(0.2f, 0.6f, 0.9f, 0.4f)
    val P3_TINT = Color(0.9f, 0.2f, 0.1f, 0.5f, ColorSpaces.DisplayP3)

    val PARITY_CASES = listOf(
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 0.15f),
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 0.5f),
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 1f),
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 0.35f, translucentContent = true),
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 1f, translucentContent = true),
      ParityCase(tint = Color.Red.copy(alpha = 0.25f), noiseFactor = 0.4f, contentOffset = Offset(8f, 6f)),
      ParityCase(tint = Color.Red.copy(alpha = 0.25f), noiseFactor = 1f, contentOffset = Offset(8f, 6f)),
      ParityCase(tint = Color.Green, noiseFactor = 0.5f),
      ParityCase(tint = Color.Green, noiseFactor = 1f),
      ParityCase(tint = P3_TINT, noiseFactor = 0.4f),
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 0.5f, blurRadius = 0.dp),
    )
  }
}
