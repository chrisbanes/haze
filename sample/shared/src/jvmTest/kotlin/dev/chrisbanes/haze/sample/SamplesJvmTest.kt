// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.sample

import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isNotEqualTo
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalTestApi::class)
class SamplesJvmTest {
  @Test
  fun playgroundDirectLink_usesClearOnlyForTheInitialVisit() = runSkikoComposeUiTest(
    size = Size(540f, 640f),
    density = Density(1f),
    effectContext = NoMotion,
  ) {
    val samples = listOf(Sample.GlassPlayground)
    val launch = mapOf("sample" to "glass-playground", "effect" to "glass", "style" to "clear")
    val selection = resolveSampleLaunch(launch, samples) as SampleLaunchRequest.Selected
    setContent {
      Samples(appTitle = "Haze Samples", samples = samples, initialSelection = selection)
    }

    onNodeWithText("Clear").assertIsSelected()
    withContext(Dispatchers.Main) { onNodeWithContentDescription("Back").performClick() }
    withContext(Dispatchers.Main) { onNodeWithTag(Sample.GlassPlayground.title).performClick() }
    onNodeWithText("Regular").assertIsSelected()
  }

  @Test
  fun playgroundEmbedLink_startsInClearAndStillAllowsSelectingRegular() = runComposeUiTest(ComposeUiTestConfig(effectContext = NoMotion)) {
    val launch = mapOf("embed" to "true", "sample" to "glass-playground", "effect" to "glass", "style" to "clear")
    val selection = resolveSampleLaunch(launch, CommonSamples) as SampleLaunchRequest.Selected
    setContent { EmbeddedSample(selection) }

    onNodeWithContentDescription("Back").assertDoesNotExist()
    onNodeWithText("Clear").assertIsSelected()
    onNodeWithText("Regular").performClick().assertIsSelected()
  }

  @Test
  @OptIn(ExperimentalMaterial3Api::class)
  fun pressToGrowEmbedLink_joinsTheSurfacesUntilRelease() = runSkikoComposeUiTest(
    size = Size(720f, 480f),
    density = Density(2f),
  ) {
    val launch = mapOf("embed" to "true", "sample" to "glass-press-to-grow", "effect" to "glass")
    val selection = resolveSampleLaunch(launch, CommonSamples) as SampleLaunchRequest.Selected

    @Suppress("DEPRECATION") // The screenshot assertion needs full pressed opacity.
    val ripple = RippleConfiguration(
      color = Color.Magenta,
      rippleAlpha = RippleAlpha(draggedAlpha = 0f, focusedAlpha = 0f, hoveredAlpha = 0f, pressedAlpha = 1f),
    )
    setContent {
      CompositionLocalProvider(LocalRippleConfiguration provides ripple) {
        EmbeddedSample(selection)
      }
    }
    onNodeWithContentDescription("Back").assertDoesNotExist()

    val heart = onNodeWithContentDescription("Heart").assertIsDisplayed()
    val star = onNodeWithContentDescription("Star").assertIsDisplayed()
    val heartBounds = heart.fetchSemanticsNode().boundsInRoot
    val starBounds = star.fetchSemanticsNode().boundsInRoot
    assertThat(starBounds.left - heartBounds.right).isEqualTo(24f)
    val x = starBounds.left.toInt() - 1
    val y = starBounds.center.y.toInt()

    fun pixels() = onRoot().captureToImage().toPixelMap()

    val separated = pixels()[x, y]
    heart.performTouchInput { down(center) }
    mainClock.advanceTimeBy(1000)
    val held = pixels()
    // This point is in the gap, beyond the held control's maximum grown edge.
    assertThat(held[x, y]).isNotEqualTo(separated)
    // The ripple reaches above the resting button when its content scales.
    val grownRipple = held[heartBounds.center.x.toInt(), heartBounds.top.toInt() - 5]
    assertThat(grownRipple.red).isGreaterThan(grownRipple.green + 0.5f)
    heart.performTouchInput { up() }
    mainClock.advanceTimeBy(1000)
    assertThat(pixels()[x, y]).isEqualTo(separated)
  }

  // This test dispatches click actions to Main, which is provided by kotlinx-coroutines-swing here.
  @Test
  fun directLink_seedsNormalBackHistoryAndDoesNotReopenOnRecomposition() = runComposeUiTest {
    var appTitle by mutableStateOf("Haze Samples")
    val sample = Sample(route = "probe", title = "Probe", effects = listOf(SampleEffect.Glass)) { nav, effect ->
      Button(onClick = { nav.popBackStack() }) { Text("Exit ${effect.label} probe") }
    }
    val selection = resolveSampleLaunch(mapOf("sample" to "probe", "effect" to "glass"), listOf(sample))
      as SampleLaunchRequest.Selected
    setContent {
      Samples(appTitle = appTitle, samples = listOf(sample), initialSelection = selection)
    }

    onNodeWithText("Exit Glass probe").assertIsDisplayed()
    withContext(Dispatchers.Main) { onNodeWithText("Exit Glass probe").performClick() }
    onNodeWithTag("sample_list").assertIsDisplayed()
    onNodeWithText("Exit Glass probe").assertDoesNotExist()
    runOnIdle { appTitle = "Updated samples" }
    onNodeWithText("Exit Glass probe").assertDoesNotExist()
    withContext(Dispatchers.Main) { onNodeWithContentDescription("Back").performClick() }
    onNodeWithTag("sample_effect_glass").assertIsDisplayed()
    onNodeWithTag("sample_effect_blur").assertIsDisplayed()
  }

  @Test
  fun kamera_isRegisteredAndExposesBothBuiltInEffects() {
    assertThat(Samples).contains(Kamera)
    assertThat(Kamera.effects).isEqualTo(
      listOf(SampleEffect.Blur, SampleEffect.Glass),
    )
  }
}

private object NoMotion : MotionDurationScale {
  override val scaleFactor = 0f
}
