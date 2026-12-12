// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class, dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeFeatureFlags
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeLogger
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.ScreenshotTest
import dev.chrisbanes.haze.test.runScreenshotTest
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

class GlassContainerRenderAndroidHostTest : ScreenshotTest() {
  @Test
  @Config(sdk = [35])
  fun sdk35_clusterUsesOneRuntimeAndRetainsBridgeAtBalancedScale() = assertCluster()

  @Test
  @Config(sdk = [37])
  fun sdk37_clusterUsesOneRuntimeAndRetainsBridgeAtBalancedScale() = assertCluster()

  @Test
  @Config(sdk = [35])
  fun sdk35_continuousClusterUsesOneRuntimeAndRetainsBridge() = assertCluster(continuous = true)

  @Test
  @Config(sdk = [37])
  fun sdk37_continuousClusterUsesOneRuntimeAndRetainsBridge() = assertCluster(continuous = true)

  @Test
  @Config(sdk = [37], qualifiers = "w2100dp-h2300dp-mdpi")
  fun sdk37_nativeOverlap_releasesOnlyPresentedRim() = runScreenshotTest {
    val previous = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val state = HazeState()
      val effects = List(2) { GlassRuntimeEffect() }
      val backdrop = GlassRuntimeEffect()
      val rimStyle = style(Color.Green).then {
        edgeOutline(Color.Transparent, 0.dp)
        rimHighlight(1f, 3.dp, 0f)
      }
      val showBackdrop = mutableStateOf(false)
      val memberHeight = mutableStateOf(1980.dp)
      setContent {
        Box(Modifier.size(2000.dp)) {
          Box(Modifier.size(2000.dp).hazeSource(state).background(Color.White))
          Box(Modifier.size(2000.dp).hazeGlassContainer(10.dp)) {
            // The merged bounds include the merge distance on all four sides.
            effects.forEachIndexed { index, effect ->
              Box(
                Modifier.offset((10 + index * 990).dp, 10.dp).size(990.dp, memberHeight.value)
                  .hazeGlass(HazeEffectFactory { effect }, HazeInput.Sources(state), rimStyle, HazePerformanceMode.Quality, true, null),
              )
            }
            if (showBackdrop.value) {
              Box(
                Modifier.offset(100.dp, 100.dp).size(100.dp)
                  .hazeGlass(HazeEffectFactory { backdrop }, HazeInput.Backdrop(), style(Color.Blue), HazePerformanceMode.Quality, true, null),
              )
            }
          }
        }
      }
      val owner = checkNotNull(effects.first().memberBindingForTest?.node?.container)
      val merged = owner.renderer.runtimeSurfaces.single()
      val render = checkNotNull(merged.preparedRender)
      assertThat(render.params.coordinates.scaleFactor).isEqualTo(1f)
      assertThat(render.params.coordinates.sampleSize).isEqualTo(Size(2000f, 2000f))
      assertThat(render.plan.retainedPixelCountOrNull()).isEqualTo(16_008_004L)
      val layers = (merged.delegate as FusedGlassDelegate).layers
      val cached = checkNotNull(layers.presentedRim)

      showBackdrop.value = true
      composeTestRule.runOnIdle { composeTestRule.activity.window.decorView.invalidate() }
      waitForIdle()

      assertThat(cached.isReleased).isTrue()
      assertThat(layers.presentedRim).isNull()
      composeTestRule.runOnIdle {
        assertThat(owner.renderer.canComposeNativeSurfaces(Rect(0f, 0f, 2000f, 2000f))).isTrue()
        // A second component sharing the capture fits with the rim. It must not undo the drop.
        assertThat(owner.renderer.canComposeNativeSurfaces(Rect(1800f, 0f, 2000f, 200f))).isTrue()
        assertThat(layers.presentedRim).isNull()
        checkNotNull(merged.attachedContextForTest).invalidateDraw()
      }
      waitForIdle()
      assertThat(layers.presentedRim).isNull()
      val retained = listOf(layers.source, layers.optical, layers.rim).sumOf {
        val size = checkNotNull(it).size
        size.width.toLong() * size.height
      }
      assertThat(retained).isEqualTo(12_000_000L)
      val backdropPixels = checkNotNull(backdrop.preparedRender?.plan?.retainedPixelCountOrNull())
      assertThat(retained + backdropPixels + 2000L * 2000).isLessThanOrEqualTo(MAX_GLASS_RETAINED_PIXELS)

      // Check the direct rim before capture can switch it to a RenderEffect.
      assertThat(checkNotNull(layers.rim).renderEffect).isNull()
      val pixels = captureRootPixels()
      assertThat(pixels[150, 150].blue, "native-only Backdrop").isGreaterThan(0.95f)
      assertThat(pixels[150, 150].green).isLessThan(0.1f)
      assertThat(pixels[300, 300].red, "merged source Glass").isLessThan(0.1f)
      assertThat(pixels[300, 300].green).isGreaterThan(0.95f)
      // The white highlight adds red to the green surface just inside its top edge at y = 10.
      assertThat(pixels[300, 11].red - pixels[300, 20].red, "uncached rim highlight").isGreaterThan(0.5f)

      // The Backdrop still overlaps, but the smaller cluster fits even with its cache.
      memberHeight.value = 1380.dp
      composeTestRule.runOnIdle {
        assertThat(merged.preparedRender?.params?.coordinates?.sampleSize).isEqualTo(Size(2000f, 1400f))
        assertThat(owner.renderer.canComposeNativeSurfaces(Rect(0f, 0f, 2000f, 1400f))).isTrue()
        checkNotNull(merged.attachedContextForTest).invalidateDraw()
      }
      waitForIdle()
      assertThat(layers.presentedRim).isNotNull()
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previous
    }
  }

  // A smaller plan releases the larger presented rim instead of holding it until the rim settles.
  @Test
  @Config(sdk = [37])
  fun sdk37_shrinkingCluster_releasesLargerPresentedRim() = runScreenshotTest(size = Size(360f, 240f)) {
    val state = HazeState()
    val effects = List(2) { GlassRuntimeEffect() }
    val memberHeight = mutableStateOf(80.dp)
    setContent {
      Box(Modifier.size(360.dp, 240.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(360.dp, 240.dp).hazeSource(state).background(Color.White))
        Box(Modifier.size(360.dp, 240.dp).hazeGlassContainer(40.dp)) {
          effects.forEachIndexed { index, effect ->
            Box(
              Modifier.offset((40 + index * 110).dp, 60.dp).size(100.dp, memberHeight.value)
                .hazeGlass(HazeEffectFactory { effect }, HazeInput.Sources(state), style(Color.Green), HazePerformanceMode.Balanced, true, null),
            )
          }
        }
      }
    }
    waitForIdle()
    val owner = checkNotNull(effects.first().memberBindingForTest?.node?.container)
    val delegate = owner.renderer.runtimeSurfaces.single().delegate as FusedGlassDelegate
    val large = checkNotNull(delegate.layers.presentedRim)
    assertThat(large.compositingStrategy).isEqualTo(CompositingStrategy.Offscreen)

    memberHeight.value = 40.dp
    waitForIdle()

    assertThat(large.isReleased).isTrue()
    val small = checkNotNull(delegate.layers.presentedRim)
    assertThat(small.size.height).isLessThan(large.size.height)
  }

  private fun assertCluster(continuous: Boolean = false) = runScreenshotTest(size = Size(360f, 240f)) {
    val state = HazeState()
    val effects = List(2) { GlassRuntimeEffect() }
    setContent {
      Box(Modifier.size(360.dp, 240.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(360.dp, 240.dp).hazeSource(state).background(Color.White))
        Box(Modifier.size(360.dp, 240.dp).hazeGlassContainer(40.dp)) {
          effects.forEachIndexed { index, effect ->
            Box(
              Modifier.offset((40 + index * 110).dp, 60.dp).size(100.dp, 80.dp)
                .hazeGlass(HazeEffectFactory { effect }, HazeInput.Sources(state), style(Color.Green, continuous), HazePerformanceMode.Balanced, true, null),
            )
          }
        }
      }
    }
    val pixels = captureRootPixels()
    val bounds = onNodeWithTag("root").fetchSemanticsNode().boundsInRoot
    val pixel = pixels[(bounds.left + 145f * bounds.width / 360f).roundToInt(), (bounds.top + 100f * bounds.height / 240f).roundToInt()]
    assertThat(pixel.green).isGreaterThan(0.95f)
    assertThat(pixel.red).isLessThan(0.1f)
    assertThat(pixel.blue).isLessThan(0.1f)
    val owner = checkNotNull(effects.first().memberBindingForTest?.node?.container)
    assertThat(owner.renderer.runtimeSurfaces.size).isEqualTo(1)
    val runtime = owner.renderer.runtimeSurfaces.single()
    val params = checkNotNull(runtime.preparedRender).params
    assertThat(checkNotNull(params.mergedField).members.size).isEqualTo(2)
    assertThat(continuousCorners(params.cornerRadii, params.mergedField)).isEqualTo(continuous)
    assertThat((runtime.delegate as FusedGlassDelegate).fusedInputKey?.cornerShader?.isContinuous).isEqualTo(continuous)
    assertThat(params.coordinates.scaleFactor).isEqualTo(HazePerformanceMode.Balanced.resolveGlassInputScale())
    assertThat((runtime.delegate as FusedGlassDelegate).layers.source?.isReleased).isNotNull().isFalse()
    // A capture draws the rim through its RenderEffect, which frees the retained copy. Back on
    // the hardware canvas, the direct rim schedules a follow-up frame that rasterizes it at node
    // resolution with nothing else changing, and keeps it between frames. Robolectric's SDK 35
    // runtime draws no hardware frame after the capture, so only SDK 37 observes the promotion.
    waitForIdle()
    if (Build.VERSION.SDK_INT >= 37) {
      val layers = (runtime.delegate as FusedGlassDelegate).layers
      assertThat(checkNotNull(layers.rim).renderEffect).isNull()
      assertThat(checkNotNull(layers.rim).compositingStrategy).isEqualTo(CompositingStrategy.Auto)
      assertThat(checkNotNull(layers.presentedRim).compositingStrategy).isEqualTo(CompositingStrategy.Offscreen)
    }
  }

  @Test
  @Config(sdk = [35])
  fun sdk35_clusterRimHighlightDrawsTopEdgeNotSides() = assertClusterRimHighlight(continuous = false)

  @Test
  @Config(sdk = [35])
  fun sdk35_continuousClusterRimHighlightDrawsTopEdgeNotSides() = assertClusterRimHighlight(continuous = true)

  private fun assertClusterRimHighlight(continuous: Boolean) = runScreenshotTest(size = Size(360f, 240f)) {
    val state = HazeState()
    val effects = List(2) { GlassRuntimeEffect() }
    val highlighted = style(Color.Blue, continuous).then { rimHighlight(1f, 3.dp, 0f) }
    setContent {
      Box(Modifier.size(360.dp, 240.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(360.dp, 240.dp).hazeSource(state).background(Color.White))
        Box(Modifier.size(360.dp, 240.dp).hazeGlassContainer(40.dp)) {
          effects.forEachIndexed { index, effect ->
            Box(
              Modifier.offset((40 + index * 110).dp, 60.dp).size(100.dp, 80.dp)
                .hazeGlass(HazeEffectFactory { effect }, HazeInput.Sources(state), highlighted, HazePerformanceMode.Balanced, true, null),
            )
          }
        }
      }
    }
    val pixels = captureRootPixels()
    val bounds = onNodeWithTag("root").fetchSemanticsNode().boundsInRoot
    fun at(x: Float, y: Float) = pixels[(bounds.left + x * bounds.width / 360f).roundToInt(), (bounds.top + y * bounds.height / 240f).roundToInt()]
    val owner = checkNotNull(effects.first().memberBindingForTest?.node?.container)
    assertThat(owner.renderer.runtimeSurfaces.size).isEqualTo(1)
    val params = checkNotNull(owner.renderer.runtimeSurfaces.single().preparedRender).params
    assertThat(continuousCorners(params.cornerRadii, params.mergedField)).isEqualTo(continuous)
    // The interior shows the blue tint rather than the white background, so the cluster drew.
    assertThat(at(90f, 100f).red).isLessThan(0.1f)
    // A missing top edge here means the merged rim exceeded the SDK 35 shader budget.
    assertThat(at(90f, 61f).luminance() - at(41f, 100f).luminance()).isGreaterThan(0.1f)
  }

  @Test
  @Config(sdk = [35])
  fun sdk35_pressedMergedMembers_drawPerMemberLighting() = assertPressedLighting()

  @Test
  @Config(sdk = [37])
  fun sdk37_pressedMergedMembers_drawPerMemberLighting() = assertPressedLighting()

  private fun assertPressedLighting() = runScreenshotTest(size = Size(360f, 240f)) {
    val state = HazeState()
    val sources = List(2) { MutableInteractionSource() }
    val effects = List(2) { GlassRuntimeEffect() }
    val lit = style(Color.Green).then(GlassStyle { pressed { lightingIntensity(1f) } })
    setContent {
      Box(Modifier.size(360.dp, 240.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(360.dp, 240.dp).hazeSource(state).background(Color.White))
        Box(Modifier.size(360.dp, 240.dp).hazeGlassContainer(40.dp)) {
          effects.forEachIndexed { index, effect ->
            Box(
              Modifier.offset((40 + index * 110).dp, 60.dp).size(100.dp, 80.dp)
                .hazeGlass(HazeEffectFactory { effect }, HazeInput.Sources(state), lit, HazePerformanceMode.Quality, true, sources[index]),
            )
          }
        }
      }
    }
    val bounds = onNodeWithTag("root").fetchSemanticsNode().boundsInRoot
    fun PixelMap.at(x: Float) = this[(bounds.left + x * bounds.width / 360f).roundToInt(), (bounds.top + 100f * bounds.height / 240f).roundToInt()]
    val rest = captureRootPixels()
    sources.forEach { source ->
      runBlocking { source.emit(PressInteraction.Press(Offset(50f, 40f))) }
      waitForIdle()
    }
    val pressed = captureRootPixels()
    val owner = checkNotNull(effects.first().memberBindingForTest?.node?.container)
    assertThat(owner.renderer.runtimeSurfaces.size).isEqualTo(1)
    for (x in listOf(90f, 200f)) {
      assertThat(pressed.at(x).luminance(), "luminance at x=$x").isGreaterThan(rest.at(x).luminance())
    }
  }

  @Test
  @Config(sdk = [35])
  fun capDiagnostic_emitsOnceUntilExcessMembershipChanges() = runScreenshotTest(size = Size(780f, 180f)) {
    val previous = HazeLogger.enabled
    HazeLogger.enabled = true
    ShadowLog.clear()
    try {
      val count = mutableStateOf(6)
      val effects = List(7) { GlassRuntimeEffect() }
      val state = HazeState()
      setContent {
        Box(Modifier.size(780.dp, 180.dp).background(Color.White)) {
          Box(Modifier.size(780.dp, 180.dp).hazeSource(state).background(Color.White))
          Box(Modifier.size(780.dp, 180.dp).hazeGlassContainer(40.dp)) {
            repeat(count.value) { index ->
              Box(
                Modifier.offset((10 + index * 110).dp, 50.dp).size(100.dp, 80.dp)
                  .hazeGlass(HazeEffectFactory { effects[index] }, HazeInput.Sources(state), style(Color.Blue), HazePerformanceMode.Quality, true, null),
              )
            }
          }
        }
      }
      captureRootPixels()
      val afterAttach = ShadowLog.getLogsForTag("GlassContainer").count { "cap 4 by 2" in it.msg }
      assertThat(afterAttach).isEqualTo(1)
      repeat(2) {
        composeTestRule.runOnIdle { composeTestRule.activity.window.decorView.invalidate() }
        waitForIdle()
      }
      assertThat(ShadowLog.getLogsForTag("GlassContainer").count { "cap 4 by 2" in it.msg }).isEqualTo(1)
      composeTestRule.runOnIdle { count.value = 7 }
      waitForIdle()
      // The container reclusters in a draw, and the new member's transition needs a second one.
      repeat(2) { captureRootPixels() }
      assertThat(ShadowLog.getLogsForTag("GlassContainer").count { "cap 4 by 3" in it.msg }).isEqualTo(1)
    } finally {
      HazeLogger.enabled = previous
    }
  }

  private fun style(colour: Color, continuous: Boolean = false) = GlassStyle {
    optics(GlassOptics(refractionStrength = 0f, refractionDisplacement = 0.dp, refractionDetailIntensity = 0f, depth = OpticalSizeValue.Fixed(0f), blurRadius = OpticalSizeValue.Fixed(0.dp)))
    tint(colour)
    if (continuous) shape(ContinuousRoundedCornerShape(12.dp)) else shape(RoundedCornerShape(0.dp))
    edgeSoftness(0.dp)
    edgeShadow(Color.Transparent)
    specularIntensity(0f)
    ambientResponse(0f)
    chromaticAberrationStrength(0f)
  }
}
