// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.blur

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.BlurTestGradientBox
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class BlurCachePixelParityTest : ContextTest() {
  @Test
  fun retainedBlurStages_matchFreshPixelsAfterStyleSourceAndGeometryMutations() = runComposeUiTest {
    val initial = Scene()
    val tinted = initial.copy(tint = Color.Yellow.copy(alpha = 0.4f))
    val newRadius = tinted.copy(radius = 22)
    val newSource = newRadius.copy(stripe = Color.Cyan)
    val newGeometry = newSource.copy(offset = 44, progressive = HazeProgressive.verticalGradient())
    val scenes = listOf(initial, tinted, newRadius, newSource, newGeometry, initial)
    val scene = mutableStateOf(initial)
    val warm = BlurVisualEffect()
    val effect = mutableStateOf(warm)
    setContent {
      val current = scene.value
      val state = remember { HazeState() }
      Box(Modifier.size(188.dp, 144.dp).testTag("blur-scene")) {
        Box(Modifier.fillMaxSize().hazeSource(state)) {
          BlurTestGradientBox(Modifier.fillMaxSize())
          Box(Modifier.offset(x = 70.dp).size(12.dp, 144.dp).background(current.stripe))
        }
        key(effect.value) {
          val factory = remember { HazeEffectFactory { effect.value } }
          Box(
            Modifier.offset(current.offset.dp, 24.dp).size(112.dp, 88.dp).hazeEffect(
              factory = factory,
              input = HazeInput.Sources(state),
              style = remember(current) { BlurConfiguration(current.style(), HazePerformanceMode.Quality) },
            ),
          )
        }
      }
    }

    val capture = { onNodeWithTag("blur-scene").captureToImage().toPixelMap().buffer }
    val original = capture()
    val delegate = warm.delegate as RenderEffectBlurVisualEffectDelegate
    val layer = checkNotNull(delegate.scaledContentLayer)
    assertThat(delegate.effectSlot.platformEffect).isNotNull()
    val warmed = scenes.map {
      runOnIdle { scene.value = it }
      capture().also {
        assertThat(warm.delegate).isSameInstanceAs(delegate)
        assertThat(delegate.scaledContentLayer).isSameInstanceAs(layer)
        assertThat(delegate.retainedOutputAvailableForTest).isTrue()
      }
    }
    assertThat(warmed.first().contentEquals(original)).isTrue()

    scenes.forEachIndexed { index, target ->
      val fresh = BlurVisualEffect()
      runOnIdle {
        scene.value = target
        effect.value = fresh
      }
      val expected = capture()
      assertThat((fresh.delegate as RenderEffectBlurVisualEffectDelegate).retainedOutputAvailableForTest).isTrue()
      assertThat(warmed[index].indices.count { warmed[index][it] != expected[it] }, "Stale Blur pixels for $target")
        .isEqualTo(0)
      if (index > 0) {
        assertThat(expected.contentEquals(warmed[index - 1]), "Visible mutation $target").isFalse()
      }
    }
  }

  private data class Scene(
    val tint: Color = Color.Transparent,
    val radius: Int = 6,
    val stripe: Color = Color.White,
    val offset: Int = 28,
    val progressive: HazeProgressive? = null,
  ) {
    fun style() = HazeBlurStyle {
      blurRadius(radius.dp)
      noiseFactor(0f)
      colorEffects(listOf(HazeColorEffect.tint(tint)))
      progressive(progressive)
    }
  }
}
