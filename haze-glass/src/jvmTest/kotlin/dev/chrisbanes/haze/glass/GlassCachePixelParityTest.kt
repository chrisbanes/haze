// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import assertk.assertions.isGreaterThan
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.BlurTestGradientBox
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class GlassCachePixelParityTest : ContextTest() {
  @Test
  fun retainedGlassStages_matchFreshPixelsAfterStyleSourceAndGeometryMutations() = runComposeUiTest {
    val initial = Scene()
    val tinted = initial.copy(tint = Color.Yellow.copy(alpha = 0.4f))
    val newDepth = tinted.copy(depth = 0.15f)
    val newSource = newDepth.copy(stripe = Color.Cyan)
    val newGeometry = newSource.copy(offset = 44, blurRadius = 0)
    val scenes = listOf(initial, tinted, newDepth, newSource, newGeometry, initial)
    val scene = mutableStateOf(initial)
    val warm = GlassRuntimeEffect()
    val effect = mutableStateOf(warm)
    setContent {
      val current = scene.value
      val state = remember { HazeState() }
      Box(Modifier.size(188.dp, 144.dp).testTag("glass-scene")) {
        Box(Modifier.fillMaxSize().hazeSource(state)) {
          BlurTestGradientBox(Modifier.fillMaxSize())
          Box(Modifier.offset(x = 70.dp).size(12.dp, 144.dp).background(current.stripe))
        }
        key(effect.value) {
          val factory = remember { HazeEffectFactory { effect.value } }
          Box(
            Modifier.offset(current.offset.dp, 24.dp).size(112.dp, 88.dp).hazeGlass(
              factory = factory,
              input = HazeInput.Sources(state),
              style = remember(current) { current.style() },
              performanceMode = HazePerformanceMode.Quality,
              expandLayerBounds = true,
              interactionSource = null,
            ),
          )
        }
      }
    }

    val capture = { onNodeWithTag("glass-scene").captureToImage().toPixelMap().buffer }
    val original = capture()
    val delegate = warm.delegate as RetainedStageGlassDelegate
    val stages = delegate.stageRecordCounts
    assertThat(stages.source).isGreaterThan(0)
    assertThat(stages.blur).isGreaterThan(0)
    assertThat(stages.optical).isGreaterThan(0)
    runOnIdle { checkNotNull(warm.attachedContextForTest).invalidateDraw() }
    assertThat(capture().contentEquals(original)).isTrue()
    assertThat(delegate.stageRecordCounts).isEqualTo(stages)

    val warmed = scenes.map {
      runOnIdle { scene.value = it }
      capture().also { assertThat(warm.delegate).isSameInstanceAs(delegate) }
    }
    scenes.forEachIndexed { index, target ->
      val fresh = GlassRuntimeEffect()
      runOnIdle {
        scene.value = target
        effect.value = fresh
      }
      val expected = capture()
      assertThat((fresh.delegate as RetainedStageGlassDelegate).stageRecordCounts.optical).isGreaterThan(0)
      assertThat(warmed[index].indices.count { warmed[index][it] != expected[it] }, "Stale Glass pixels for $target")
        .isEqualTo(0)
      if (index > 0) {
        assertThat(expected.contentEquals(warmed[index - 1]), "Visible mutation $target").isFalse()
      }
    }
  }

  private data class Scene(
    val tint: Color = Color.Transparent,
    val depth: Float = 0.65f,
    val stripe: Color = Color.White,
    val offset: Int = 28,
    val blurRadius: Int = 12,
  ) {
    fun style() = GlassStyle {
      shape(RoundedCornerShape(16.dp))
      tint(tint)
      optics(
        GlassOptics(
          refractionStrength = 0.5f,
          refractionDisplacement = 12.dp,
          depth = OpticalSizeValue.Fixed(depth),
          blurRadius = OpticalSizeValue.Fixed(blurRadius.dp),
        ),
      )
    }
  }
}
