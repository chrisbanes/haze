// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isNotEqualTo
import dev.chrisbanes.haze.glass.ContinuousRoundedCornerShape
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.GlassReducedMotionPolicy
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.GlassTransformPivot
import dev.chrisbanes.haze.glass.OpticalSizeValue
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.glass.hazeGlassContainer
import dev.chrisbanes.haze.test.ScreenshotUiTest
import kotlin.math.abs

internal enum class GlassContainerScene { Merged, Separate, MixedColours, MixedKeys, Overflow, Nested, InteractiveRest, InteractivePressed, Overlap, Grouped, InsetLazyRow, RimHighlight, MixedLight, EdgeOutline, EdgeOutlineSidesOnly, EdgeOutlineQuarterTopAndBottom }

/** [fallback] asserts the fallback renderer's hard union, which draws no bridge. */
internal fun ScreenshotUiTest.assertGlassContainerScene(scene: GlassContainerScene, fallback: Boolean = false) {
  val interactionSource = MutableInteractionSource()
  // MixedLight first draws its members standalone, as the reference for the merged lighting.
  val enabled = mutableStateOf(scene != GlassContainerScene.MixedLight)
  setContent { GlassContainerScreenshotScene(scene, enabled.value, interactionSource = interactionSource) }
  waitForIdle()
  val standalone = if (enabled.value) {
    null
  } else {
    captureSettledRootPixels().also {
      enabled.value = true
      waitForIdle()
    }
  }
  val rest = if (scene == GlassContainerScene.InteractivePressed) captureRootPixels() else null
  if (rest != null) {
    interactionSource.tryEmit(PressInteraction.Press(Offset(50f, 40f)))
    waitForIdle()
  }
  val pixels = captureRootPixels()
  when (scene) {
    GlassContainerScene.Merged, GlassContainerScene.MixedColours -> {
      val bridge = pixels[149, 110]
      if (fallback) {
        assertThat(abs(bridge.red - bridge.blue)).isLessThan(2f / 255f)
      } else {
        assertThat(bridge.red).isGreaterThan(0.3f)
        assertThat(bridge.blue).isGreaterThan(0.3f)
        assertThat(bridge.green).isLessThan(0.8f)
      }
      assertThat(pixels[80, 110].red).isGreaterThan(pixels[80, 110].blue)
      assertThat(pixels[220, 110].blue).isGreaterThan(pixels[220, 110].red)
    }
    GlassContainerScene.Separate -> {
      if (fallback) {
        assertThat(pixels[149, 110]).isEqualTo(sceneBackground(149, 110))
      } else {
        // At half the merge distance, the stretched edges touch with antialiasing, but no filled bridge.
        assertThat(pixels[149, 110].green).isGreaterThan(0.8f)
        assertThat(pixels[149, 60]).isEqualTo(sceneBackground(149, 60))
      }
    }
    GlassContainerScene.MixedKeys -> assertThat(pixels[149, 110]).isEqualTo(sceneBackground(149, 110))
    GlassContainerScene.RimHighlight -> {
      // Each member's top edge is lit, while its outer left side matches the interior.
      for (x in listOf(90, 209)) {
        assertThat(pixels[x, 61].luminance(), "top edge at x=$x").isGreaterThan(pixels[x, 100].luminance() + 0.1f)
      }
      assertThat(abs(pixels[41, 100].luminance() - pixels[90, 100].luminance())).isLessThan(0.03f)
    }
    GlassContainerScene.MixedLight -> {
      // Opposite light alignments still merge; separate members leave the gap as backdrop, as in MixedKeys.
      assertThat(pixels[149, 110]).isNotEqualTo(sceneBackground(149, 110))
      // Each member's outer third, away from the bridge, is lit as when it stands alone. The 2px
      // antialiased edge is excluded: the merged field's coverage differs slightly from a path.
      val reference = checkNotNull(standalone)
      for (xs in listOf(42 until 74, 226 until 258)) {
        for (x in xs) for (y in 62 until 138) {
          val a = pixels[x, y]
          val b = reference[x, y]
          assertThat(maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue)), "($x, $y)").isLessThan(2f / 255f)
        }
      }
    }
    GlassContainerScene.EdgeOutline -> {
      // The first member's left edge is at x = 40; the outline darkens just outside it.
      assertThat(pixels[38, 100].luminance()).isLessThan(pixels[30, 100].luminance() - 0.1f)
    }
    GlassContainerScene.EdgeOutlineSidesOnly, GlassContainerScene.EdgeOutlineQuarterTopAndBottom ->
      assertDirectionalEdgeOutline(pixels, scene, fallback)
    GlassContainerScene.Grouped -> {
      // The members are 120px apart, far beyond the merge distance, so only the group fills the gap.
      // The first member's red tint covers the whole group, including the second member's bounds.
      val between = pixels[180, 90]
      assertThat(between).isNotEqualTo(sceneBackground(180, 90))
      assertThat(between.red).isGreaterThan(between.blue)
      assertThat(pixels[280, 90].red).isGreaterThan(pixels[280, 90].blue)
      for ((x, y) in listOf(180 to 40, 180 to 140)) assertThat(pixels[x, y], "outside group at ($x, $y)").isEqualTo(sceneBackground(x, y))
    }
    GlassContainerScene.InsetLazyRow -> {
      // The list spans x 40..320. Scrolled by 40px, two chips are half out of it. Glass stays inside.
      for ((x, y) in listOf(20 to 120, 330 to 120)) assertThat(pixels[x, y], "outside list at ($x, $y)").isEqualTo(sceneBackground(x, y))
      for ((x, y) in listOf(60 to 120, 300 to 120)) assertThat(pixels[x, y].red, "inside list at ($x, $y)").isGreaterThan(pixels[x, y].blue)
    }
    GlassContainerScene.Overflow -> {
      assertThat(pixels[52, 110].green).isLessThan(0.5f)
      assertThat(pixels[154, 110]).isEqualTo(sceneBackground(154, 110))
    }
    GlassContainerScene.Nested -> {
      assertThat(pixels[145, 110]).isEqualTo(sceneBackground(145, 110))
      assertThat(pixels[200, 110].green).isLessThan(0.5f)
    }
    GlassContainerScene.Overlap -> {
      // Both pixels sit on the same checker colour; the overlap shows the first member's tint once.
      val overlap = pixels[120, 110]
      val firstOnly = pixels[72, 110]
      for ((actual, expected) in listOf(overlap.red to firstOnly.red, overlap.green to firstOnly.green, overlap.blue to firstOnly.blue)) {
        assertThat(abs(actual - expected)).isLessThan(2f / 255f)
      }
      assertThat(pixels[190, 150].blue).isGreaterThan(pixels[190, 150].red)
      assertThat(pixels[150, 70]).isEqualTo(sceneBackground(150, 70))
    }
    GlassContainerScene.InteractiveRest, GlassContainerScene.InteractivePressed -> {
      val bridge = pixels[144, 110]
      assertThat(bridge.red).isGreaterThan(0.3f)
      assertThat(bridge.blue).isGreaterThan(0.3f)
      if (rest != null) {
        assertThat(pixels[90, 100].luminance()).isGreaterThan(rest[90, 100].luminance())
        for ((x, y) in listOf(200 to 100, 248 to 110, 200 to 62)) assertThat(pixels[x, y], "B at ($x, $y)").isEqualTo(rest[x, y])
        // Inside A's layout rect but outside its 0.95 scaled rect, A's tint gives way to the backdrop.
        assertThat(pixels[41, 110]).isEqualTo(sceneBackground(41, 110))
      }
    }
  }
  // Opaque label strokes are replayed above the entire material phase.
  val (labelX, labelY) = when (scene) {
    GlassContainerScene.Overflow -> 28 to 68
    GlassContainerScene.InsetLazyRow -> 96 to 88
    else -> 48 to 68
  }
  assertThat(pixels[labelX, labelY]).isEqualTo(Color.White)
  captureRoot()
}

internal fun ScreenshotUiTest.assertGlassContainerRemovalRestoresOutsidePixels() {
  val enabled = mutableStateOf(false)
  setContent { GlassContainerScreenshotScene(GlassContainerScene.Merged, enabled.value) }
  waitForIdle()
  val outside = captureRootPixels().colours()
  assertThat(captureRootPixels()[149, 110]).isEqualTo(sceneBackground(149, 110))
  enabled.value = true
  waitForIdle()
  assertThat(captureRootPixels()[149, 110].green).isLessThan(0.8f)
  enabled.value = false
  waitForIdle()
  assertThat(captureRootPixels().colours()).isEqualTo(outside)
}

/** Grows B out of A ([grow]) or retracts it into A, capturing the first, middle and settled frames. */
internal fun ScreenshotUiTest.assertGlassContainerTransitionSequence(grow: Boolean) {
  val present = mutableStateOf(!grow)
  setContent { GlassContainerScreenshotScene(GlassContainerScene.Merged, secondPresent = present.value, transitionSpec = tween(300, easing = LinearEasing)) }
  waitForIdle()
  mainClock.autoAdvance = false
  present.value = grow
  mainClock.advanceTimeByFrame()
  waitForIdle()
  var pixels = captureRootPixels()
  if (grow) {
    assertThat(pixels[220, 110].blue - pixels[220, 110].red).isLessThan(0.05f)
    assertThat(pixels[80, 110].red).isGreaterThan(pixels[80, 110].blue)
  } else {
    assertMerged(pixels)
  }
  captureRoot("frame0")
  // About nine whole 16ms frames of the 300ms transition. The container reclusters in a draw, and
  // the Android host clock draws only for a capture, so draw once after the first frame, where the
  // new member composes and its transition starts, rather than only at the end of the jump.
  mainClock.advanceTimeBy(16)
  waitForIdle()
  captureRootPixels()
  mainClock.advanceTimeBy(134)
  waitForIdle()
  pixels = captureRootPixels()
  // B's tint is mid-interpolation from A's red, so it is mixed rather than blue-dominant.
  assertThat(pixels[190, 110].blue).isGreaterThan(0.3f)
  assertThat(pixels[190, 110]).isNotEqualTo(sceneBackground(190, 110))
  if (grow) {
    assertThat(pixels[149, 110]).isNotEqualTo(sceneBackground(149, 110))
  } else {
    assertThat(pixels[240, 110]).isEqualTo(sceneBackground(240, 110))
  }
  captureRoot("frame150")
  mainClock.advanceTimeBy(320)
  waitForIdle()
  pixels = captureRootPixels()
  if (grow) {
    assertMerged(pixels)
  } else {
    assertThat(pixels[220, 110]).isEqualTo(sceneBackground(220, 110))
    assertThat(pixels[80, 110].red).isGreaterThan(pixels[80, 110].blue)
  }
  captureRoot("settled")
}

private fun assertMerged(pixels: PixelMap) {
  val bridge = pixels[149, 110]
  assertThat(bridge.red).isGreaterThan(0.3f)
  assertThat(bridge.blue).isGreaterThan(0.3f)
  assertThat(bridge.green).isLessThan(0.8f)
  assertThat(pixels[80, 110].red).isGreaterThan(pixels[80, 110].blue)
  assertThat(pixels[220, 110].blue).isGreaterThan(pixels[220, 110].red)
}

/**
 * Each probe is half a pixel outside an edge: (side, top) for the rounded, circle, continuous and
 * merged members, laid out in [GlassContainerScreenshotScene].
 */
private val directionalOutlineProbes = listOf(
  (39 to 90) to (90 to 59),
  (241 to 90) to (211 to 59),
  (281 to 90) to (312 to 59),
  (39 to 192) to (90 to 161),
)

private fun assertDirectionalEdgeOutline(pixels: PixelMap, scene: GlassContainerScene, fallback: Boolean) {
  // How much of the backdrop the black outline covers; 1 is a fully opaque line.
  fun darkening(x: Int, y: Int): Float = 1f - pixels[x, y].red / sceneBackground(x, y).red
  for ((side, top) in directionalOutlineProbes) {
    val sideDarkening = darkening(side.first, side.second)
    val topDarkening = darkening(top.first, top.second)
    if (fallback) {
      // Limited renderers draw a uniform outline at the mean of the side and top strengths.
      val mean = (1f + scene.outlineTopAndBottomStrength) / 2f
      assertThat(abs(sideDarkening - mean), "side at $side").isLessThan(0.08f)
      assertThat(abs(topDarkening - sideDarkening), "top at $top").isLessThan(0.03f)
    } else if (scene == GlassContainerScene.EdgeOutlineSidesOnly) {
      assertThat(sideDarkening, "side at $side").isGreaterThan(0.5f)
      assertThat(topDarkening, "top at $top").isLessThan(0.02f)
    } else {
      assertThat(sideDarkening, "side at $side").isGreaterThan(0.5f)
      assertThat(topDarkening / sideDarkening, "top at $top").isGreaterThan(0.15f)
      assertThat(topDarkening / sideDarkening, "top at $top").isLessThan(0.35f)
    }
  }
  if (!fallback && scene == GlassContainerScene.EdgeOutlineSidesOnly) {
    // The circle's 45 degree edge blends halfway between its side and top.
    val diagonal = darkening(232, 68) / darkening(241, 90)
    assertThat(diagonal).isGreaterThan(0.3f)
    assertThat(diagonal).isLessThan(0.7f)
  }
}

private val GlassContainerScene.outlineTopAndBottomStrength: Float
  get() = if (this == GlassContainerScene.EdgeOutlineSidesOnly) 0f else 0.25f

private fun PixelMap.colours(): List<Color> = List(width * height) { this[it % width, it / width] }

private fun sceneBackground(x: Int, y: Int): Color =
  if ((x / 12 + y / 12) % 2 == 0) Color.White else Color(0xFFDDDDDD)

private fun sceneStyle(
  tint: Color,
  background: Color = Color.Transparent,
  clear: Boolean = false,
  shape: RoundedCornerShape = RoundedCornerShape(12.dp),
): GlassStyle =
  (if (clear) GlassStyle.clear else GlassStyle.regular).then {
    // Geometry and tint comparisons exclude built-in edges; edge scenes add their own below.
    edgeOutline(Color.Transparent, 0.dp)
    rimHighlight(0f, 0.dp, 0f)
    optics(GlassOptics(refractionStrength = 0f, refractionDisplacement = 0.dp, refractionDetailIntensity = 0f, depth = OpticalSizeValue.Fixed(0f), blurRadius = OpticalSizeValue.Fixed(0.dp)))
    tint(tint)
    backgroundColor(background)
    shape(shape)
    edgeSoftness(0.dp)
    edgeShadow(Color.Transparent)
    specularIntensity(0f)
    ambientResponse(0f)
    chromaticAberrationStrength(0f)
    contrast(0f)
    whitePoint(0f)
    chromaMultiplier(1f)
  }

/** Separate regression scene: shared platform geometry, no matrix catalog enrollment. */
@Composable
private fun GlassContainerScreenshotScene(
  scene: GlassContainerScene,
  enabled: Boolean = true,
  interactionSource: MutableInteractionSource? = null,
  secondPresent: Boolean = true,
  transitionSpec: FiniteAnimationSpec<Float> = spring(),
) {
  CompositionLocalProvider(LocalDensity provides Density(1f)) {
    val state = remember { HazeState() }
    Box(Modifier.size(360.dp, 240.dp).background(Color.White)) {
      Canvas(Modifier.size(360.dp, 240.dp).hazeSource(state)) {
        for (y in 0 until 240 step 12) for (x in 0 until 360 step 12) {
          val colour = sceneBackground(x, y).let { if (scene == GlassContainerScene.MixedColours) it.copy(alpha = 0.25f) else it }
          drawRect(colour, Offset(x.toFloat(), y.toFloat()), Size(12f, 12f))
        }
      }
      Box(Modifier.size(360.dp, 240.dp).then(if (enabled && scene != GlassContainerScene.InsetLazyRow) Modifier.hazeGlassContainer(40.dp, memberTransitionSpec = transitionSpec) else Modifier)) {
        when (scene) {
          GlassContainerScene.InsetLazyRow -> LazyRow(
            state = rememberLazyListState(initialFirstVisibleItemScrollOffset = 40),
            // The container is on the list itself, so the clip must come first to cut its glass.
            modifier = Modifier.offset(40.dp, 80.dp).size(280.dp, 80.dp).clipToBounds().hazeGlassContainer(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(12) { GlassContainerSceneMember(state, 0, 0, 80, 80, sceneStyle(Color.Red)) }
          }
          GlassContainerScene.Overflow -> repeat(6) { index ->
            GlassContainerSceneMember(state, 20 + index * 34, 60, 30, 80, sceneStyle(if (index % 2 == 0) Color.Red else Color.Blue))
          }
          GlassContainerScene.Nested -> {
            GlassContainerSceneMember(state, 40, 60, 100, 80, sceneStyle(Color.Red))
            Box(Modifier.offset(150.dp, 60.dp).size(100.dp, 80.dp).hazeGlassContainer(40.dp)) {
              GlassContainerSceneMember(state, 0, 0, 45, 80, sceneStyle(Color.Blue))
              GlassContainerSceneMember(state, 55, 0, 45, 80, sceneStyle(Color.Red))
            }
          }
          GlassContainerScene.InteractiveRest, GlassContainerScene.InteractivePressed -> {
            // A 10px gap stays under the 20px bridge threshold while A is pressed to 0.95.
            val pressed = GlassStyle {
              pressed {
                scale(0.95f)
                lightingIntensity(1f)
              }
            }
            GlassContainerSceneMember(state, 40, 60, 100, 80, sceneStyle(Color.Red).then(pressed), interactionSource)
            GlassContainerSceneMember(state, 150, 60, 100, 80, sceneStyle(Color.Blue).then(pressed))
          }
          GlassContainerScene.Grouped -> {
            // Two capsules 120px apart share a group key, so they draw as one capsule over both rects.
            val capsule = RoundedCornerShape(percent = 50)
            GlassContainerSceneMember(state, 40, 60, 80, 60, sceneStyle(Color.Red, shape = capsule), groupKey = "pair")
            GlassContainerSceneMember(state, 240, 60, 80, 60, sceneStyle(Color.Blue, shape = capsule), groupKey = "pair")
          }
          GlassContainerScene.Overlap -> {
            GlassContainerSceneMember(state, 40, 60, 100, 80, sceneStyle(Color.Red.copy(alpha = 0.5f)))
            GlassContainerSceneMember(state, 110, 80, 100, 80, sceneStyle(Color.Blue.copy(alpha = 0.5f)))
          }
          GlassContainerScene.RimHighlight -> {
            val highlight = GlassStyle { rimHighlight(1f, 3.dp, 0f) }
            GlassContainerSceneMember(state, 40, 60, 100, 80, sceneStyle(Color.Red).then(highlight))
            GlassContainerSceneMember(state, 159, 60, 100, 80, sceneStyle(Color.Blue).then(highlight))
          }
          GlassContainerScene.MixedLight -> {
            fun lit(alignment: Alignment) = GlassStyle {
              lightPosition(alignment)
              specularIntensity(1f)
              specularExponent(6f)
              edgeSoftness(10.dp)
            }
            GlassContainerSceneMember(state, 40, 60, 100, 80, sceneStyle(Color.Red.copy(alpha = 0.5f)).then(lit(Alignment.TopStart)))
            GlassContainerSceneMember(state, 159, 60, 100, 80, sceneStyle(Color.Blue.copy(alpha = 0.5f)).then(lit(Alignment.BottomEnd)))
          }
          GlassContainerScene.EdgeOutline -> {
            val outline = GlassStyle { edgeOutline(Color.Black, 2.dp) }
            GlassContainerSceneMember(state, 40, 60, 100, 80, sceneStyle(Color.Red).then(outline))
            GlassContainerSceneMember(state, 159, 60, 100, 80, sceneStyle(Color.Blue).then(outline))
          }
          GlassContainerScene.EdgeOutlineSidesOnly, GlassContainerScene.EdgeOutlineQuarterTopAndBottom -> {
            val outline = GlassStyle {
              edgeOutline(Color.Black, 2.dp, topAndBottomStrength = scene.outlineTopAndBottomStrength)
            }
            // Separate members are 41px apart, beyond the merge distance; the bottom pair merges.
            GlassContainerSceneMember(state, 40, 60, 100, 60, sceneStyle(Color.Red, shape = RoundedCornerShape(16.dp)).then(outline))
            GlassContainerSceneMember(state, 181, 60, 60, 60, sceneStyle(Color.Blue, shape = RoundedCornerShape(percent = 50)).then(outline))
            GlassContainerSceneMember(
              state,
              282,
              60,
              60,
              60,
              sceneStyle(Color.Red).then {
                shape(ContinuousRoundedCornerShape(12.dp))
                edgeOutline(Color.Black, 2.dp, topAndBottomStrength = scene.outlineTopAndBottomStrength)
              },
            )
            GlassContainerSceneMember(state, 40, 162, 100, 60, sceneStyle(Color.Red).then(outline))
            GlassContainerSceneMember(state, 159, 162, 100, 60, sceneStyle(Color.Blue).then(outline))
          }
          else -> {
            val mixed = scene == GlassContainerScene.MixedColours
            GlassContainerSceneMember(state, 40, 60, 100, 80, sceneStyle(if (mixed) Color.Red.copy(alpha = 0.65f) else Color.Red, if (mixed) Color(0xFFFFCC99) else Color.Transparent))
            if (secondPresent) GlassContainerSceneMember(state, if (scene == GlassContainerScene.Separate) 160 else 159, 60, 100, 80, sceneStyle(if (mixed) Color.Blue.copy(alpha = 0.65f) else Color.Blue, if (mixed) Color(0xFF99CCFF) else Color.Transparent, scene == GlassContainerScene.MixedKeys))
          }
        }
      }
    }
  }
}

@Composable
private fun GlassContainerSceneMember(
  state: HazeState,
  x: Int,
  y: Int,
  width: Int,
  height: Int,
  style: GlassStyle,
  interactionSource: MutableInteractionSource? = null,
  groupKey: Any? = null,
) {
  Box(
    Modifier.offset(x.dp, y.dp).size(width.dp, height.dp).hazeGlass(
      input = HazeInput.Sources(state),
      style = style,
      performanceMode = HazePerformanceMode.Quality,
      interactionSource = interactionSource,
      interactionTransformPivot = GlassTransformPivot.Center,
      interactionReducedMotionPolicy = GlassReducedMotionPolicy.Full,
      groupKey = groupKey,
    ),
  ) {
    // Small opaque label marks leave the interior and inter-member bridge observable.
    Box(Modifier.offset(6.dp, 6.dp).size(12.dp, 4.dp).background(Color.White))
    Box(Modifier.offset(6.dp, 12.dp).size(18.dp, 4.dp).background(Color.White))
  }
}
