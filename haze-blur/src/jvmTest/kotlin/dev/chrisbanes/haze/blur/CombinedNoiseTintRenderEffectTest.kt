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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import assertk.assertAll
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotNull
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.PlatformContext
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.RuntimeShaderRenderEffectException
import dev.chrisbanes.haze.test.ContextTest
import kotlin.math.abs
import kotlin.test.Test

class CombinedNoiseTintRenderEffectTest : ContextTest() {

  @Test
  fun combinedEffect_matchesSeparateNoiseAndTintGraph() {
    assertAll {
      for (case in PARITY_CASES) {
        val params = params(
          blurRadius = case.blurRadius,
          noiseFactor = case.noiseFactor,
          scale = case.scale,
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

        val fusedPixels = raster(
          effect = fusedEffect,
          params = params,
          translucentContent = case.translucentContent,
          canvasScale = case.canvasScale,
          canvasTranslate = case.canvasTranslate,
          contentInset = case.contentInset,
        )
        val separatePixels = raster(
          effect = separateEffect,
          params = params,
          translucentContent = case.translucentContent,
          canvasScale = case.canvasScale,
          canvasTranslate = case.canvasTranslate,
          contentInset = case.contentInset,
        )

        assertThat(maxChannelDifference(fusedPixels, separatePixels), "$case max channel difference")
          .isLessThanOrEqualTo(case.maxTolerance)
        if (case.meanTolerance != null) {
          assertThat(maxAbsMeanChannelDifference(fusedPixels, separatePixels), "$case mean channel difference")
            .isLessThanOrEqualTo(case.meanTolerance)
        }
      }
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

  @Test
  fun combinedNoiseTint_injectedFailure_usesSeparateNoiseAndTint() {
    val params = params(
      blurRadius = 8.dp,
      noiseFactor = 0.5f,
      colorEffects = listOf(HazeColorEffect.tint(Color.Red.copy(alpha = 0.3f))),
    )
    assertThat(params.combinedNoiseTintColor()).isNotNull()

    var invocations = 0
    val fallbackEffect = createRenderEffect(
      context = PlatformContext.INSTANCE,
      density = Density(1f),
      params = params,
    ) { _, _, _, _ ->
      invocations++
      throw RuntimeShaderRenderEffectException(IllegalStateException("injected"))
    }
    val separateEffect = createRenderEffect(
      context = PlatformContext.INSTANCE,
      density = Density(1f),
      params = params,
      combinedNoiseTint = { _, _, _, _ -> null },
    )
    val unstyledParams = params(
      blurRadius = 8.dp,
      noiseFactor = 0f,
      colorEffects = emptyList(),
    )
    val unstyledEffect = createRenderEffect(
      context = PlatformContext.INSTANCE,
      density = Density(1f),
      params = unstyledParams,
    )

    val fallbackPixels = raster(fallbackEffect, params)
    val separatePixels = raster(separateEffect, params)
    val unstyledPixels = raster(unstyledEffect, unstyledParams)

    assertThat(invocations, "combined factory invocations").isEqualTo(1)
    assertThat(maxChannelDifference(fallbackPixels, separatePixels), "fallback matches separate graph")
      .isEqualTo(0f)
    assertThat(maxChannelDifference(separatePixels, unstyledPixels), "separate graph styles the blur")
      .isGreaterThan(0.05f)
  }

  private fun params(
    blurRadius: Dp = 8.dp,
    noiseFactor: Float,
    scale: Float = 1f,
    contentOffset: Offset = Offset.Zero,
    colorEffects: List<HazeColorEffect>,
    mask: Brush? = null,
    progressiveMask: Brush? = null,
    progressive: HazeProgressive? = null,
  ): RenderEffectParams = RenderEffectParams(
    blurRadius = blurRadius,
    noiseFactor = noiseFactor,
    scale = scale,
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
    canvasScale: Float = 1f,
    canvasTranslate: Offset = Offset.Zero,
    contentInset: Int = 0,
  ): PixelMap {
    val layerWidth = ((params.contentSize.width + params.contentOffset.x * 2f) * params.captureScale.scaleX).toInt()
    val layerHeight = ((params.contentSize.height + params.contentOffset.y * 2f) * params.captureScale.scaleY).toInt()
    val bitmapWidth = (layerWidth * canvasScale + canvasTranslate.x).toInt()
    val bitmapHeight = (layerHeight * canvasScale + canvasTranslate.y).toInt()
    val bounds = Rect(0f, 0f, layerWidth.toFloat(), layerHeight.toFloat())
    return ImageBitmap(bitmapWidth, bitmapHeight).also { bitmap ->
      with(Canvas(bitmap)) {
        if (canvasTranslate != Offset.Zero) {
          translate(canvasTranslate.x, canvasTranslate.y)
        }
        if (canvasScale != 1f) {
          scale(canvasScale, canvasScale)
        }
        saveLayer(bounds, Paint().apply { skiaPaint.imageFilter = effect })
        drawChecker(layerWidth, layerHeight, translucent = translucentContent, inset = contentInset)
        restore()
      }
    }.toPixelMap()
  }

  private fun Canvas.drawChecker(width: Int, height: Int, translucent: Boolean, inset: Int = 0) {
    val innerWidth = width - inset * 2
    val innerHeight = height - inset * 2
    val tileW = innerWidth / 4f
    val tileH = innerHeight / 4f
    for (x in 0..3) {
      for (y in 0..3) {
        val baseColor = if ((x + y) % 2 == 0) Color(0xFF2050C0) else Color(0xFFE0A030)
        val color = if (translucent) baseColor.copy(alpha = 0.4f) else baseColor
        drawRect(
          rect = Rect(
            left = inset + x * tileW,
            top = inset + y * tileH,
            right = inset + (x + 1) * tileW,
            bottom = inset + (y + 1) * tileH,
          ),
          paint = Paint().apply { this.color = color },
        )
      }
    }
  }

  private fun maxChannelDifference(first: PixelMap, second: PixelMap): Float {
    assertThat(first.width).isEqualTo(second.width)
    assertThat(first.height).isEqualTo(second.height)
    var maxDiff = 0
    for (y in 0 until first.height) {
      for (x in 0 until first.width) {
        val a = first[x, y].toArgb()
        val b = second[x, y].toArgb()
        val diff = maxOf(
          abs(((a ushr 24) and 0xff) - ((b ushr 24) and 0xff)),
          abs(((a ushr 16) and 0xff) - ((b ushr 16) and 0xff)),
          abs(((a ushr 8) and 0xff) - ((b ushr 8) and 0xff)),
          abs((a and 0xff) - (b and 0xff)),
        )
        if (diff > maxDiff) maxDiff = diff
      }
    }
    return maxDiff / 255f
  }

  private fun maxAbsMeanChannelDifference(first: PixelMap, second: PixelMap): Float {
    assertThat(first.width).isEqualTo(second.width)
    assertThat(first.height).isEqualTo(second.height)
    var sumR = 0.0
    var sumG = 0.0
    var sumB = 0.0
    var sumA = 0.0
    for (y in 0 until first.height) {
      for (x in 0 until first.width) {
        val a = first[x, y]
        val b = second[x, y]
        sumR += a.red - b.red
        sumG += a.green - b.green
        sumB += a.blue - b.blue
        sumA += a.alpha - b.alpha
      }
    }
    val pixels = (first.width * first.height).toDouble()
    return maxOf(
      abs(sumR / pixels),
      abs(sumG / pixels),
      abs(sumB / pixels),
      abs(sumA / pixels),
    ).toFloat()
  }

  private data class ParityCase(
    val tint: Color,
    val noiseFactor: Float,
    val translucentContent: Boolean = false,
    val contentOffset: Offset = Offset.Zero,
    val blurRadius: Dp = 8.dp,
    val scale: Float = 1f,
    val canvasScale: Float = 1f,
    val canvasTranslate: Offset = Offset.Zero,
    val contentInset: Int = 0,
    val maxTolerance: Float = if (translucentContent) TRANSLUCENT_TOLERANCE else TOLERANCE,
    val meanTolerance: Float? = null,
  )

  private companion object {
    const val TOLERANCE = 2f / 255f

    // The separate graph quantises between noise, SoftLight, and tint passes; unpremultiplying
    // translucent output in PixelMap amplifies a 1-LSB premultiplied difference up to 3/255.
    const val TRANSLUCENT_TOLERANCE = 3f / 255f

    // Premultiply rounding on translucent inset pixels.
    const val INSET_TOLERANCE = 4f / 255f

    // The noise grain is sampled at different positions under canvas scale.
    const val SCALED_CANVAS_TOLERANCE = 8f / 255f
    const val SCALED_CANVAS_MEAN_TOLERANCE = 1f / 255f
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
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 0.5f, scale = 0.5f),
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 0.5f, scale = 0.5f, contentOffset = Offset(8f, 6f)),
      ParityCase(
        tint = SRGB_TRANSLUCENT,
        noiseFactor = 0.5f,
        canvasScale = 1.5f,
        maxTolerance = SCALED_CANVAS_TOLERANCE,
        meanTolerance = SCALED_CANVAS_MEAN_TOLERANCE,
      ),
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 0.5f, canvasTranslate = Offset(7f, 5f)),
      ParityCase(
        tint = SRGB_TRANSLUCENT,
        noiseFactor = 0.5f,
        canvasScale = 0.5f,
        canvasTranslate = Offset(6f, 4f),
        maxTolerance = SCALED_CANVAS_TOLERANCE,
        meanTolerance = SCALED_CANVAS_MEAN_TOLERANCE,
      ),
      ParityCase(tint = SRGB_TRANSLUCENT, noiseFactor = 0.5f, contentInset = 8, maxTolerance = INSET_TOLERANCE),
      ParityCase(
        tint = SRGB_TRANSLUCENT,
        noiseFactor = 0.5f,
        blurRadius = 0.dp,
        contentInset = 8,
        maxTolerance = INSET_TOLERANCE,
      ),
    )
  }
}
