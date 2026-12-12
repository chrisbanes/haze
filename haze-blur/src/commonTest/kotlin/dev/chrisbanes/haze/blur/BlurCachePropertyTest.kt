// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.blur

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.createOffsetRenderEffect
import dev.chrisbanes.haze.test.ContextTest
import dev.chrisbanes.haze.test.seededCases
import kotlin.test.Test

class BlurCachePropertyTest : ContextTest() {
  @Test
  fun renderEffectCacheKey_canonicalizesOnlyUnusedGeometryAndInvisibleNoise() {
    seededCases({ Triple(nextInt(1, 100), nextFloat(), nextFloat()) }) { (extent, noise, densityScale) ->
      val density = Density(1f + densityScale)
      val zero = params(extent).renderEffectCacheKey(density)
      for (invisible in listOf(0f, -0f, -noise, Float.NaN, Float.NEGATIVE_INFINITY)) {
        val key = params(extent, change = Change.ContentSize, noise = invisible).renderEffectCacheKey(density)
        assertThat(key).isEqualTo(zero)
        assertThat(key.noiseFactor).isEqualTo(0f)
      }
      for (geometry in listOf(Change.ContentSize, Change.ContentOffset, Change.CaptureSize)) {
        assertThat(params(extent, change = geometry).renderEffectCacheKey(density)).isEqualTo(zero)
        val progressive = params(extent, progressive = true).renderEffectCacheKey(density)
        assertThat(params(extent, change = geometry, progressive = true).renderEffectCacheKey(density))
          .isNotEqualTo(progressive)
      }
      assertThat(params(extent, noise = noise + 0.01f).renderEffectCacheKey(density)).isNotEqualTo(zero)
    }
  }

  @Test
  fun blurRenderEffectSlot_hitsOnlyForAnEqualCacheKeyAndCurrentGeneration() {
    val effect = createOffsetRenderEffect(1f, 0f)
    val slot = BlurRenderEffectSlot()
    seededCases({
      SlotCase(nextInt(1, 100), nextInt(1, 5) / 2f, nextBoolean(), Change.entries.random(this), nextInt())
    }) { (extent, densityScale, progressive, change, generation) ->
      val stored = params(extent, progressive = progressive)
      val identical = params(extent, progressive = progressive)
      val candidate = params(extent, change, progressive)
      slot.store(generation, densityScale, stored, effect)
      assertThat(slot.lookup(generation, densityScale, identical)).isSameInstanceAs(effect)

      val lookupDensity = if (change == Change.Density) densityScale + 1f else densityScale
      val hit = slot.lookup(generation, lookupDensity, candidate)
      val storedKey = stored.renderEffectCacheKey(Density(densityScale))
      val candidateKey = candidate.renderEffectCacheKey(Density(lookupDensity))
      if (hit != null) assertThat(candidateKey).isEqualTo(storedKey)
      if (candidateKey != storedKey) assertThat(hit).isNull()

      assertThat(slot.lookup(generation + 1, densityScale, identical)).isNull()
      slot.reset()
      assertThat(slot.lookup(generation, densityScale, identical)).isNull()
    }
  }

  private fun params(
    extent: Int,
    change: Change? = null,
    progressive: Boolean = false,
    noise: Float = 0f,
  ) = RenderEffectParams(
    blurRadius = if (change == Change.Radius) (extent + 1).dp else extent.dp,
    noiseFactor = if (change == Change.Noise) 0.5f else noise,
    scale = if (change == Change.Scale) 0.75f else 0.5f,
    captureScale = if (change == Change.CaptureScale) ScaleFactor(0.5f, 0.75f) else ScaleFactor(0.5f, 0.5f),
    captureSize = if (change == Change.CaptureSize) Size(extent + 1f, extent.toFloat()) else Size(extent.toFloat(), extent.toFloat()),
    colorEffects = listOf(HazeColorEffect.tint(if (change == Change.Tint) Color.Blue else Color.Red)),
    colorEffectsAlphaModulate = if (change == Change.TintAlpha) 0.5f else 1f,
    backgroundColor = if (change == Change.Background) Color.White else Color.Transparent,
    contentSize = if (change == Change.ContentSize) Size(extent + 0.25f, 20f) else Size(extent.toFloat(), 20f),
    contentOffset = if (change == Change.ContentOffset) Offset(-0.5f, 0.5f) else Offset.Zero,
    mask = if (change == Change.Mask) SolidColor(Color.White) else null,
    progressiveMask = if (change == Change.ProgressiveMask) SolidColor(Color.Black) else null,
    retainInputWhenMasked = change == Change.Retain,
    progressive = if (progressive != (change == Change.Progressive)) HazeProgressive.LinearGradient() else null,
    blurTileMode = if (change == Change.TileMode) TileMode.Decal else TileMode.Clamp,
  )

  private fun BlurRenderEffectSlot.lookup(generation: Int, density: Float, p: RenderEffectParams) = lookup(
    generation, density, p.blurRadius, p.noiseFactor, p.scale, p.captureScale, p.captureSize,
    p.colorEffects, p.colorEffectsAlphaModulate, p.backgroundColor, p.contentSize, p.contentOffset,
    p.mask, p.progressiveMask, p.retainInputWhenMasked, p.progressive, p.blurTileMode,
  )

  private data class SlotCase(
    val extent: Int,
    val density: Float,
    val progressive: Boolean,
    val change: Change,
    val generation: Int,
  )

  private enum class Change {
    Radius,
    Noise,
    Scale,
    CaptureScale,
    CaptureSize,
    Tint,
    TintAlpha,
    Background,
    ContentSize,
    ContentOffset,
    Mask,
    ProgressiveMask,
    Retain,
    Progressive,
    TileMode,
    Density,
  }
}
