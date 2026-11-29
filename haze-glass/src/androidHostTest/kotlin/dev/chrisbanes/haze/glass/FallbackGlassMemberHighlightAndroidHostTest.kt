// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class, dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.ScreenshotTest
import dev.chrisbanes.haze.test.runScreenshotTest
import org.junit.Test
import org.robolectric.annotation.Config

/** The fallback renderer lights each merged member from its own static light, like a standalone surface. */
@Config(sdk = [31])
class FallbackGlassMemberHighlightAndroidHostTest : ScreenshotTest() {
  @Test
  fun mergedCluster_eachMemberHighlightsItsOwnLightCorner() = runScreenshotTest {
    val state = HazeState()
    val effects = List(2) { GlassRuntimeEffect() }
    var density = 0f
    setContent {
      density = LocalDensity.current.density
      Box(Modifier.fillMaxSize().testTag("root").background(Color.Black)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Black))
        Box(Modifier.fillMaxSize().hazeGlassContainer(40.dp)) {
          // 20 dp apart, so they merge; lit from opposite corners, so they only merge without light in the key.
          Box(Modifier.offset(40.dp, 40.dp).size(100.dp).hazeGlass(effects[0], state, style(Alignment.TopStart)))
          Box(Modifier.offset(160.dp, 40.dp).size(100.dp).hazeGlass(effects[1], state, style(Alignment.BottomEnd)))
        }
      }
    }
    val pixels = captureRootPixels()
    val container = checkNotNull(effects.first().memberBindingForTest?.node?.container)
    assertThat(container.renderer.runtimeSurfaces.size).isEqualTo(1)
    assertThat(container.renderer.runtimeSurfaces.single().delegate).isInstanceOf<FallbackGlassDelegate>()
    fun lum(xDp: Int, yDp: Int) = pixels[(xDp * density).toInt(), (yDp * density).toInt()].red
    // Points 10 dp inside each member's corners.
    val firstLit = lum(50, 50)
    val firstFar = lum(130, 130)
    val secondLit = lum(250, 130)
    val secondFar = lum(170, 50)
    assertThat(firstLit, "first member's TopStart corner").isGreaterThan(firstFar + 0.05f)
    assertThat(secondLit, "second member's BottomEnd corner").isGreaterThan(secondFar + 0.05f)
  }

  private fun Modifier.hazeGlass(effect: GlassRuntimeEffect, state: HazeState, style: GlassStyle): Modifier = hazeGlass(
    factory = HazeEffectFactory { effect },
    input = HazeInput.Sources(state),
    style = style,
    performanceMode = null,
    expandLayerBounds = true,
    interactionSource = null,
  )

  // Only the static highlight draws: no edges, colours or shadow.
  private fun style(light: Alignment) = GlassStyle {
    noBuiltInEdges()
    lightPosition(light)
    backgroundColor(Color.Transparent)
    tint(Color.Transparent)
    specularIntensity(1f)
    edgeSoftness(0.dp)
    edgeShadow(Color.Transparent)
    ambientResponse(0f)
  }
}
