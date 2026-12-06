// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.LocalSystemTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.SystemTheme
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isCloseTo
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isNotNull
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectDrawScope
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeEffectInputSnapshot
import dev.chrisbanes.haze.HazeEffectLifecycleScope
import dev.chrisbanes.haze.HazeEffectRenderer
import dev.chrisbanes.haze.HazeEffectRendererDrawHooks
import dev.chrisbanes.haze.HazeEffectRendererLifecycle
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeSampling
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.PlatformContext
import dev.chrisbanes.haze.TrimMemoryLevel
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.test.ContextTest
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import sun.misc.Unsafe

@OptIn(ExperimentalTestApi::class, InternalHazeApi::class)
class FallbackGlassDelegateTest : ContextTest() {

  @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
  @Suppress("DEPRECATION")
  @Test
  fun reducedTransparency_stableClearObservesActualAppearanceOnBothFallbacks() = runComposeUiTest {
    val appearance = mutableStateOf(SystemTheme.Light)
    val shared = GlassStyle.clear.then {
      fallbackColor(Color.Transparent)
      tint(Color.Transparent)
      backgroundColor(Color.Transparent)
      specularIntensity(0f)
      ambientResponse(0f)
      edgeShadow(Color.Transparent)
    }
    val effects = List(2) { GlassRuntimeEffect().apply { style = shared } }
    val factories = effects.map { effect ->
      val visual = FallbackOnlyVisualEffect(effect, FallbackGlassDelegate(effect))
      HazeEffectFactory<Unit> { visual }
    }
    setContent {
      CompositionLocalProvider(
        LocalSystemTheme provides appearance.value,
        LocalGlassAccessibilitySettings provides GlassAccessibilitySettings(reduceTransparency = true),
      ) {
        Column {
          factories.forEachIndexed { index, factory ->
            Box(Modifier.size(120.dp).testTag("fallback$index").hazeEffect(factory, HazeInput.Content, Unit))
          }
        }
      }
    }
    fun pixels() = (0..1).map { onNodeWithTag("fallback$it").captureToImage().toPixelMap()[55, 55] }
    assertThat(pixels()).isEqualTo(listOf(Color.White, Color.White))
    runOnIdle { appearance.value = SystemTheme.Dark }
    waitForIdle()
    assertThat(pixels()).isEqualTo(listOf(Color.Black, Color.Black))
    runOnIdle { appearance.value = SystemTheme.Light }
    waitForIdle()
    assertThat(pixels()).isEqualTo(listOf(Color.White, Color.White))
  }

  @Test
  fun reducedTransparency_downgradeInputDoesNotLeakThroughSingletonOrWinningMergedMember() = runComposeUiTest {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        tint(Color.Transparent)
        backgroundColor(Color.Transparent)
        edgeSoftness(0.dp)
        edgeShadow(Color.Transparent)
        specularIntensity(0f)
        ambientResponse(0f)
      }
      appearanceReader = { GlassSystemAppearance.Light }
    }
    val fallback = FallbackGlassDelegate(effect)
    setContent {
      CompositionLocalProvider(LocalGlassAccessibilitySettings provides GlassAccessibilitySettings(reduceTransparency = true)) {
        FallbackTestContent(FallbackOnlyVisualEffect(effect, fallback, forceInput = true)) {
          Box(Modifier.size(120.dp).background(Color.Red))
        }
      }
    }
    fun pixels() = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()
    assertThat(pixels()[55, 55]).isEqualTo(Color.White)
    effect.mergedField = GlassMergedField(
      listOf(
        GlassMergedMember(Rect(0f, 0f, 90f, 120f), CornerRadii.zero, Color.Transparent, Color.Transparent, fallbackBaseColor = Color.White),
        GlassMergedMember(Rect(60f, 0f, 120f, 120f), CornerRadii.zero, Color.Transparent, Color.Transparent),
      ),
      40f, Size(120f, 120f),
    )
    val merged = pixels()
    assertThat(merged[55, 55]).isEqualTo(Color.White)
    assertThat(merged[75, 55]).isEqualTo(Color.White)
    assertThat(merged[110, 55]).isEqualTo(Color.Red)
  }

  @Test
  fun reducedTransparency_livePolicyHidesDetailedInputAndPreservesFades() = runComposeUiTest {
    val source = mutableStateOf(Color.Red)
    val settings = mutableStateOf(GlassAccessibilitySettings(reduceTransparency = true))
    val appearance = mutableStateOf(GlassSystemAppearance.Light)
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        fallbackColor(Color.Transparent)
        backgroundColor(Color.Transparent)
        tint(Color.Transparent)
        specularIntensity(0f)
        ambientResponse(0f)
        edgeShadow(Color.Transparent)
        edgeSoftness(0.dp)
        contrast(0f)
        whitePoint(0f)
        chromaMultiplier(1f)
        noBuiltInEdges()
      }
      accessibilitySettings = GlassAccessibilitySettings(reduceTransparency = true)
    }
    // A hoisted custom style can evaluate identically in both appearances; policy still changes.
    val hoistedStyle = effect.style
    assertThat(resolveGlassStyleValues(GlassStyle, hoistedStyle, GlassSystemAppearance.Light))
      .isEqualTo(resolveGlassStyleValues(GlassStyle, hoistedStyle, GlassSystemAppearance.Dark))
    effect.appearanceReader = { appearance.value }
    val fallback = FallbackGlassDelegate(effect)
    setContent {
      CompositionLocalProvider(LocalGlassAccessibilitySettings provides settings.value) {
        FallbackTestContent(FallbackOnlyVisualEffect(effect, fallback)) {
          Box(
            Modifier.size(120.dp).drawBehind {
              for (x in 0 until 12) for (y in 0 until 12) {
                drawRect(
                  if ((x + y) % 2 == 0) source.value else Color.Blue,
                  topLeft = Offset(x * 10f, y * 10f),
                  size = Size(10f, 10f),
                )
              }
            },
          )
        }
      }
    }
    fun pixel() = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()[55, 55]
    assertThat(pixel()).isEqualTo(Color.White)
    runOnIdle { source.value = Color.Green }
    assertThat(pixel()).isEqualTo(Color.White)
    runOnIdle { appearance.value = GlassSystemAppearance.Dark }
    assertThat(pixel()).isEqualTo(Color.Black)
    runOnIdle { settings.value = GlassAccessibilitySettings(true, reducedTransparencyFallbackColor = Color.Yellow) }
    assertThat(pixel()).isEqualTo(Color.Yellow)
    effect.style = effect.style.then { alpha(0.5f) }
    assertThat(abs(pixel().alpha - 0.5f)).isLessThan(0.02f)
    effect.style = effect.style.then { alpha(0f) }
    assertThat(pixel().alpha).isEqualTo(0f)
    effect.style = effect.style.then {
      alpha(1f)
      backgroundColor(Color.White)
    }
    runOnIdle { settings.value = GlassAccessibilitySettings() }
    assertThat(pixel()).isEqualTo(Color.Green)
    runOnIdle { source.value = Color.Red }
    assertThat(pixel()).isEqualTo(Color.Red)
  }

  @Test
  fun boundedFractionalAlpha_preparesAndReusesGroupLayer() {
    val effect = GlassRuntimeEffect().apply { style = style.then { alpha(0.5f) } }
    val delegate = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(100f, 100f))

    delegate.prepare(context)
    val first = checkNotNull(delegate.groupAlphaForTest().layer)
    delegate.prepare(context)

    assertThat(delegate.groupAlphaForTest().layer).isSameInstanceAs(first)
    assertThat(context.graphicsContext.createdLayers).isEqualTo(listOf(first))
  }

  @Test
  fun alphaZero_skipsFirstPreparationAndRetainsExistingFallbackGroupLayer() {
    val effect = GlassRuntimeEffect().apply { style = style.then { alpha(0f) } }
    val delegate = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(100f, 100f))

    delegate.prepare(context)

    assertThat(delegate.preparedDrawForTest()).isNull()
    assertThat(context.graphicsContext.createdLayers).isEqualTo(emptyList())

    effect.style = effect.style.then { alpha(0.5f) }
    delegate.prepare(context)
    val groupLayer = checkNotNull(delegate.groupAlphaForTest().layer)
    val prepared = checkNotNull(delegate.preparedDrawForTest())

    effect.style = effect.style.then { alpha(0f) }
    delegate.prepare(context)

    assertThat(delegate.preparedDrawForTest()).isSameInstanceAs(prepared)
    assertThat(delegate.groupAlphaForTest().layer).isSameInstanceAs(groupLayer)
    assertThat(context.graphicsContext.createdLayers).isEqualTo(listOf(groupLayer))
    assertThat(context.graphicsContext.releasedLayers).isEqualTo(emptyList())
  }

  @Test
  fun fallbackGroup_exceedingDimension_usesDirectAlphaWithoutAllocation() {
    val effect = GlassRuntimeEffect().apply { style = style.then { alpha(0.5f) } }
    val delegate = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(4097f, 1f))

    delegate.prepare(context)

    assertThat(delegate.groupAlphaForTest().isAvailable).isFalse()
    assertThat(context.graphicsContext.createdLayers).isEqualTo(emptyList())
  }

  @Test
  fun fallbackGroup_atExactPixelBoundary_isAllowed() {
    val effect = GlassRuntimeEffect().apply { style = style.then { alpha(0.5f) } }
    val delegate = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(4096f, 4096f))

    delegate.prepare(context)

    assertThat(delegate.groupAlphaForTest().isAvailable).isTrue()
  }

  @Test
  fun fallbackGroup_exceedingDimensionAndPixelLimit_usesDirectAlphaWithoutAllocation() {
    val effect = GlassRuntimeEffect().apply { style = style.then { alpha(0.5f) } }
    val delegate = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(4096f, 4097f))

    delegate.prepare(context)

    assertThat(delegate.groupAlphaForTest().isAvailable).isFalse()
    assertThat(context.graphicsContext.createdLayers).isEqualTo(emptyList())
  }

  @Test
  fun directAlphaDegradation_scalesEveryFallbackContribution() = runComposeUiTest {
    fun assertDirectAlphaHalvesContribution(
      effect: GlassRuntimeEffect,
      sample: Offset,
      activateInteraction: Boolean = false,
    ) {
      effect.style = effect.style.then { fallbackColor(Color.Transparent) }
      val fallback = FallbackGlassDelegate(effect)
      val visualEffect = FallbackOnlyVisualEffect(effect, fallback)
      setContent { FallbackTestContent(visualEffect) }
      waitForIdle()
      if (activateInteraction) {
        effect.setPressedForTest(sample)
        waitForIdle()
      }
      val opaque = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()[
        sample.x.toInt(),
        sample.y.toInt(),
      ]

      effect.style = effect.style.then { alpha(0.5f) }
      visualEffect.disableGroupPreparation()
      waitForIdle()
      val direct = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()[
        sample.x.toInt(),
        sample.y.toInt(),
      ]

      assertThat(fallback.groupAlphaForTest().isAvailable).isFalse()
      assertThat(opaque.alpha).isGreaterThan(0.01f)
      assertThat(abs(direct.alpha - opaque.alpha / 2f)).isLessThan(0.03f)
    }

    assertDirectAlphaHalvesContribution(
      effect = GlassRuntimeEffect().apply {
        style = style.then {
          backgroundColor(Color.Red)
          tint(Color.Transparent)
          specularIntensity(0f)
          edgeSoftness(0.dp)
        }
      },
      sample = Offset(60f, 60f),
    )
    assertDirectAlphaHalvesContribution(
      effect = GlassRuntimeEffect().apply {
        style = style.then {
          tint(Color.Red)
          specularIntensity(0f)
          edgeSoftness(0.dp)
        }
      },
      sample = Offset(60f, 60f),
    )
    assertDirectAlphaHalvesContribution(
      effect = GlassRuntimeEffect().apply {
        style = style.then {
          tint(Color.Transparent)
          specularIntensity(1f)
          edgeSoftness(0.dp)
          lightPosition(Alignment.Center)
        }
      },
      sample = Offset(60f, 60f),
    )
    assertDirectAlphaHalvesContribution(
      effect = GlassRuntimeEffect().apply {
        style = style.then {
          tint(Color.Transparent)
          specularIntensity(0f)
          ambientResponse(1f)
          edgeSoftness(8.dp)
        }
      },
      sample = Offset(2f, 60f),
    )
    assertDirectAlphaHalvesContribution(
      effect = GlassRuntimeEffect().apply {
        style = style.then {
          tint(Color.Transparent)
          specularIntensity(0f)
          edgeSoftness(0.dp)
          pressed { lightingIntensity(1f) }
        }
      },
      sample = Offset(60f, 60f),
      activateInteraction = true,
    )
  }

  @Test
  fun fallbackColor_automaticExplicitAndTransparentRenderInOrder() = runComposeUiTest {
    val effect = GlassRuntimeEffect().apply {
      appearanceReader = { GlassSystemAppearance.Light }
      style = GlassStyle {
        optics(GlassOptics(blurRadius = OpticalSizeValue.Fixed(25.dp), depth = OpticalSizeValue.Fixed(1f)))
        shape(RoundedCornerShape(0.dp))
        specularIntensity(0f)
        ambientResponse(0f)
        edgeSoftness(0.dp)
        edgeShadow(Color.Transparent)
      }
    }
    val visual = FallbackOnlyVisualEffect(effect, FallbackGlassDelegate(effect))
    setContent { FallbackTestContent(visual) }
    fun pixel() = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()[60, 60]
    assertThat(pixel()).isEqualTo(Color.White)
    effect.style = effect.style.then { fallbackColor(Color.Transparent) }
    assertThat(pixel().alpha).isEqualTo(0f)
    effect.style = effect.style.then { fallbackColor(Color.Red.copy(alpha = 0.4f)) }
    assertThat(pixel().alpha).isGreaterThan(0.39f)
    assertThat(pixel().red).isGreaterThan(pixel().green)
    effect.style = effect.style.then { alpha(0.5f) }
    assertThat(pixel().alpha).isLessThan(0.21f)
    assertThat(pixel().alpha).isGreaterThan(0.19f)
  }

  @Test
  fun clearFallback_sameBackdropIsIdenticalAcrossAppearanceChanges() = runComposeUiTest {
    val appearance = mutableStateOf(GlassSystemAppearance.Light)
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle.clear
      appearanceReader = { appearance.value }
    }
    val visual = FallbackOnlyVisualEffect(effect, FallbackGlassDelegate(effect))
    setContent { FallbackTestContent(visual) { Box(Modifier.size(120.dp).background(Color.Red)) } }
    fun pixels() = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()
    val light = pixels()
    runOnIdle { appearance.value = GlassSystemAppearance.Dark }
    val dark = pixels()
    for (y in 10 until 110 step 20) for (x in 10 until 110 step 20) {
      assertThat(dark[x, y]).isEqualTo(light[x, y])
    }
  }

  @Test
  fun fallbackColor_appliesToReplayedInputWithoutHidingBackgroundContract() = runComposeUiTest {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        backgroundColor(Color.White)
        fallbackColor(Color.Blue.copy(alpha = 0.5f))
        shape(RoundedCornerShape(0.dp))
        specularIntensity(0f)
        ambientResponse(0f)
        edgeSoftness(0.dp)
        edgeShadow(Color.Transparent)
      }
    }
    val visual = FallbackOnlyVisualEffect(effect, FallbackGlassDelegate(effect))
    setContent {
      FallbackTestContent(visual) { Box(Modifier.size(40.dp).background(Color.Red)) }
    }
    val pixel = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()[60, 60]
    assertThat(pixel.red).isCloseTo(0.5f, 2f / 255f)
    assertThat(pixel.green).isCloseTo(0f, 2f / 255f)
    assertThat(pixel.blue).isCloseTo(0.5f, 2f / 255f)
  }

  @Test
  fun fallbackColor_mergedOverlapUsesFirstMemberOnce() = runComposeUiTest {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        fallbackColor(Color.Transparent)
        specularIntensity(0f)
        ambientResponse(0f)
        edgeSoftness(0.dp)
        edgeShadow(Color.Transparent)
      }
    }
    val visual = FallbackOnlyVisualEffect(effect, FallbackGlassDelegate(effect))
    setContent { FallbackTestContent(visual) }
    effect.mergedField = GlassMergedField(
      listOf(
        GlassMergedMember(Rect(0f, 0f, 90f, 120f), CornerRadii.zero, Color.Transparent, Color.Transparent, fallbackColor = Color.Red.copy(alpha = 0.5f)),
        GlassMergedMember(Rect(60f, 0f, 120f, 120f), CornerRadii.zero, Color.Transparent, Color.Transparent, fallbackColor = Color.Blue.copy(alpha = 0.5f)),
      ),
      40f, Size(120f, 120f),
    )
    val pixels = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()
    assertThat(pixels[75, 60]).isEqualTo(pixels[30, 60])
    assertThat(pixels[75, 60].red).isGreaterThan(pixels[75, 60].blue)
    assertThat(pixels[105, 60].blue).isGreaterThan(pixels[105, 60].red)
  }

  @Test
  fun fallbackEdge_tracksCardinalLightAndKeepsOppositeWeaker() = runComposeUiTest {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        fallbackColor(Color.Transparent)
        shape(RoundedCornerShape(0.dp))
        specularIntensity(0f)
        ambientResponse(1f)
        edgeSoftness(8.dp)
        edgeShadow(Color.Transparent)
      }
    }
    val visual = FallbackOnlyVisualEffect(effect, FallbackGlassDelegate(effect))
    setContent { FallbackTestContent(visual) }
    val directions = listOf(
      Offset(0f, 60f) to (Offset(2f, 60f) to Offset(117f, 60f)),
      Offset(120f, 60f) to (Offset(117f, 60f) to Offset(2f, 60f)),
      Offset(60f, 0f) to (Offset(60f, 2f) to Offset(60f, 117f)),
      Offset(60f, 120f) to (Offset(60f, 117f) to Offset(60f, 2f)),
    )
    for (opacity in listOf(1f, 0.5f)) {
      if (opacity < 1f) visual.disableGroupPreparation()
      for ((light, points) in directions) {
        effect.style = effect.style.then {
          alpha(opacity)
          lightPosition(exactLightAlignment(light))
        }
        val pixels = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()
        val (near, opposite) = points
        assertThat(pixels[near.x.toInt(), near.y.toInt()].alpha)
          .isGreaterThan(pixels[opposite.x.toInt(), opposite.y.toInt()].alpha)
      }
    }
  }

  @Test
  fun backgroundColor_compositesBehindCapturedContent() = runComposeUiTest {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        fallbackColor(Color.Transparent)
        backgroundColor(Color.White)
        tint(Color.Transparent)
        specularIntensity(0f)
        ambientResponse(0f)
        edgeSoftness(0.dp)
        shape(RoundedCornerShape(0.dp))
      }
    }
    val fallback = FallbackGlassDelegate(effect)
    val visualEffect = FallbackOnlyVisualEffect(effect, fallback)

    setContent {
      FallbackTestContent(visualEffect) {
        Box(Modifier.size(40.dp).background(Color.Red))
      }
    }
    waitForIdle()

    val pixels = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()
    assertThat(pixels[60, 60]).isEqualTo(Color.Red)
    assertThat(pixels[10, 10]).isEqualTo(Color.White)
  }

  @Test
  fun directAlphaDegradation_appliesAlphaToReplayedInput() = runComposeUiTest {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        backgroundColor(Color.White)
        tint(Color.Transparent)
        specularIntensity(0f)
        ambientResponse(0f)
        edgeSoftness(0.dp)
        shape(RoundedCornerShape(0.dp))
      }
    }
    val fallback = FallbackGlassDelegate(effect)
    val visualEffect = FallbackOnlyVisualEffect(effect, fallback)

    setContent {
      FallbackTestContent(visualEffect) {
        Box(Modifier.size(40.dp).background(Color.Red.copy(alpha = 0.5f)))
      }
    }
    waitForIdle()

    effect.style = effect.style.then { alpha(0.5f) }
    visualEffect.disableGroupPreparation()
    waitForIdle()

    val pixel = onNodeWithTag(FALLBACK_TAG).captureToImage().toPixelMap()[60, 60]
    assertThat(pixel.alpha).isLessThan(0.85f)
  }

  @Test
  fun foregroundLighting_drawsOverOpaqueContent() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        tint(Color.Transparent)
        specularIntensity(1f)
        ambientResponse(0f)
        edgeSoftness(0.dp)
        lightPosition(Alignment.Center)
      }
    }
    val fallback = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(120f, 120f))
    val image = ImageBitmap(120, 120)
    CanvasDrawScope().draw(
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
      canvas = Canvas(image),
      size = context.size,
    ) {
      with(fallback) {
        prepareDraw(context)
        draw(context)
      }
      drawRect(Color.Black)
      with(fallback) { drawForeground(context) }
    }

    assertThat(image.toPixelMap()[60, 60].red).isGreaterThan(0.01f)
  }

  @Test
  fun squareShape_drawsNothingOutsideNodeBounds() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        shape(RoundedCornerShape(0.dp))
        specularIntensity(1f)
        ambientResponse(1f)
        edgeSoftness(8.dp)
        edgeShadow(Color.Black)
        // The outline intentionally sits half outside the shape.
        edgeOutline(Color.Transparent, 0.dp)
        lightPosition(Alignment.TopStart)
      }
    }
    val fallback = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(120f, 120f))
    val image = ImageBitmap(160, 160)
    CanvasDrawScope().draw(
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
      canvas = Canvas(image),
      size = context.size,
    ) {
      translate(20f, 20f) {
        with(fallback) {
          prepareDraw(context)
          draw(context)
          drawForeground(context)
        }
      }
    }

    val pixels = image.toPixelMap()
    assertThat(pixels[30, 30].alpha).isGreaterThan(0f)
    for (i in 20 until 140) {
      assertThat(pixels[19, i]).isEqualTo(Color.Transparent)
      assertThat(pixels[140, i]).isEqualTo(Color.Transparent)
      assertThat(pixels[i, 19]).isEqualTo(Color.Transparent)
      assertThat(pixels[i, 140]).isEqualTo(Color.Transparent)
    }
  }

  @Test
  fun stablePrepare_reusesResourcesUntilTheirSemanticInputsChange() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        tint(Color.Red)
        specularIntensity(1f)
        ambientResponse(1f)
        edgeSoftness(8.dp)
        shape(RoundedCornerShape(12.dp))
      }
    }
    val delegate = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(100f, 100f))

    delegate.prepare(context)
    val first = delegate.preparedResourcesForTest()
    assertThat(first.style).isSameInstanceAs(effect.resolvePreparedStyle(context))
    delegate.prepare(context)
    val stable = delegate.preparedResourcesForTest()

    assertThat(stable.prepared).isSameInstanceAs(first.prepared)
    assertThat(stable.style).isSameInstanceAs(first.style)
    assertThat(stable.shapePath).isSameInstanceAs(first.shapePath)
    assertThat(stable.highlightBrush).isSameInstanceAs(first.highlightBrush)
    assertThat(stable.edgeBrush).isSameInstanceAs(first.edgeBrush)
    assertThat(stable.edgeStroke).isSameInstanceAs(first.edgeStroke)
    assertThat(stable.edgeShadowBrush).isSameInstanceAs(first.edgeShadowBrush)

    effect.style = effect.style.then { lightPosition(exactLightAlignment(Offset(24f, 36f))) }
    delegate.prepare(context)
    val movedLight = delegate.preparedResourcesForTest()

    assertThat(movedLight.prepared).isNotSameInstanceAs(stable.prepared)
    assertThat(movedLight.highlightBrush).isNotSameInstanceAs(stable.highlightBrush)
    assertThat(movedLight.shapePath).isSameInstanceAs(stable.shapePath)
    assertThat(movedLight.edgeBrush).isNotSameInstanceAs(stable.edgeBrush)
    assertThat(movedLight.edgeStroke).isSameInstanceAs(stable.edgeStroke)
    assertThat(movedLight.edgeShadowBrush).isSameInstanceAs(stable.edgeShadowBrush)

    effect.style = effect.style.then { ambientResponse(0.5f) }
    delegate.prepare(context)
    val changedEdge = delegate.preparedResourcesForTest()

    assertThat(changedEdge.highlightBrush).isSameInstanceAs(movedLight.highlightBrush)
    assertThat(changedEdge.edgeBrush).isNotSameInstanceAs(movedLight.edgeBrush)
    assertThat(changedEdge.edgeStroke).isSameInstanceAs(movedLight.edgeStroke)
    assertThat(changedEdge.edgeShadowBrush).isSameInstanceAs(movedLight.edgeShadowBrush)
    assertThat(changedEdge.shapePath).isSameInstanceAs(movedLight.shapePath)

    effect.style = effect.style.then { edgeSoftness(0.dp) }
    delegate.prepare(context)
    val noEdge = delegate.preparedResourcesForTest()

    assertThat(noEdge.edgeBrush).isNull()
    assertThat(noEdge.edgeDirectBrush).isNull()
    assertThat(noEdge.edgeStroke).isNotNull()
    assertThat(noEdge.edgeShadowBrush).isNotNull()

    effect.style = effect.style.then { edgeSoftness(8.dp) }
    delegate.prepare(context)
    val restoredEdge = delegate.preparedResourcesForTest()

    assertThat(restoredEdge.edgeBrush).isNotNull()
    assertThat(restoredEdge.edgeDirectBrush).isNotNull()
    assertThat(restoredEdge.edgeStroke).isNotNull()
  }

  @Test
  fun edgeOutline_unchangedOutline_reusesStroke() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        tint(Color.Red)
        edgeOutline(Color.Black, 2.dp)
      }
    }
    val delegate = FallbackGlassDelegate(effect)
    val context = FallbackRecordingContext(size = Size(100f, 100f))
    fun stroke(): Any? = checkNotNull(delegate.preparedDrawForTest()).run {
      javaClass.getDeclaredField("edgeOutlineStroke").let { field ->
        field.isAccessible = true
        field.get(this)
      }
    }

    delegate.prepare(context)
    val first = checkNotNull(stroke())
    // A light move rebuilds the prepared draw but leaves the outline unchanged.
    effect.style = effect.style.then { lightPosition(exactLightAlignment(Offset(24f, 36f))) }
    delegate.prepare(context)

    assertThat(stroke()).isSameInstanceAs(first)
  }

  private fun FallbackGlassDelegate.prepare(context: FallbackRecordingContext) {
    CanvasDrawScope().draw(
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
      canvas = Canvas(ImageBitmap(1, 1)),
      size = context.size,
    ) {
      with(this@prepare) { prepareDraw(context) }
    }
  }

  private fun FallbackGlassDelegate.groupAlphaForTest(): RetainedGlassGroupAlphaLayer =
    javaClass.getDeclaredField("groupAlpha").run {
      isAccessible = true
      get(this@groupAlphaForTest) as RetainedGlassGroupAlphaLayer
    }

  private fun FallbackGlassDelegate.preparedDrawForTest(): Any? =
    javaClass.getDeclaredField("preparedDraw").run {
      isAccessible = true
      get(this@preparedDrawForTest)
    }

  private fun FallbackGlassDelegate.preparedResourcesForTest(): PreparedResourcesForTest {
    val prepared = javaClass.getDeclaredField("preparedDraw").run {
      isAccessible = true
      get(this@preparedResourcesForTest)
    }
    checkNotNull(prepared)
    fun field(name: String): Any? = prepared.javaClass.getDeclaredField(name).run {
      isAccessible = true
      get(prepared)
    }
    return PreparedResourcesForTest(
      prepared = prepared,
      style = field("style"),
      shapePath = field("shapePath"),
      highlightBrush = field("highlightBrush"),
      edgeBrush = field("edgeBrush"),
      edgeDirectBrush = field("edgeDirectBrush"),
      edgeStroke = field("edgeStroke"),
      edgeShadowBrush = field("edgeShadowBrush"),
    )
  }

  @Composable
  private fun FallbackTestContent(
    fallbackVisualEffect: FallbackOnlyVisualEffect,
    content: @Composable () -> Unit = {},
  ) {
    val factory = remember(fallbackVisualEffect) {
      HazeEffectFactory<Unit> { fallbackVisualEffect }
    }
    Box(
      Modifier
        .size(120.dp)
        .testTag(FALLBACK_TAG)
        .hazeEffect(
          factory = factory,
          input = HazeInput.Content,
          style = Unit,
          sampling = HazeSampling.FullResolution,
        ),
      contentAlignment = Alignment.Center,
    ) {
      content()
    }
  }
}

private data class PreparedResourcesForTest(
  val prepared: Any,
  val style: Any?,
  val shapePath: Any?,
  val highlightBrush: Any?,
  val edgeBrush: Any?,
  val edgeDirectBrush: Any?,
  val edgeStroke: Any?,
  val edgeShadowBrush: Any?,
)

private const val FALLBACK_TAG = "fallback"

private class FallbackOnlyVisualEffect(
  private val glass: GlassRuntimeEffect,
  private val fallback: FallbackGlassDelegate,
  private val forceInput: Boolean = false,
) :
  HazeEffectRenderer<Unit>,
  HazeEffectRendererLifecycle<Unit>,
  HazeEffectRendererDrawHooks<Unit> {
  private var prepareGroup = true

  fun disableGroupPreparation() {
    prepareGroup = false
    fallback.onTrimMemory(checkNotNull(glass.attachedContextForTest), TrimMemoryLevel.UI_HIDDEN)
  }

  override fun HazeEffectRuntimeDrawScope.prepareDraw(style: Unit) {
    val context = this
    with(fallback) { prepareDraw(context) }
    if (!prepareGroup) {
      fallback.releaseGroupWithoutInvalidation(context)
    }
  }

  override fun HazeEffectDrawScope.draw(style: Unit) {
    val context = this as HazeEffectRuntimeDrawScope
    if (glass.alpha > 0f) with(fallback) { draw(context, forceInput = forceInput) }
  }

  override fun HazeEffectRuntimeDrawScope.drawForeground(style: Unit) {
    val context = this
    if (glass.alpha > 0f) with(fallback) { drawForeground(context) }
  }

  override fun attach(scope: HazeEffectLifecycleScope) {
    glass.attach(scope)
    fallback.attach()
  }

  override fun update(
    scope: HazeEffectLifecycleScope,
    style: Unit,
    sampling: HazeSampling,
  ) {
    glass.update(
      scope,
      GlassNodeConfiguration(
        style = glass.style,
        interactionSource = glass.interactionSource,
      ),
      sampling,
    )
  }

  override fun detach() {
    fallback.detach()
    glass.detach()
  }

  private fun FallbackGlassDelegate.releaseGroupWithoutInvalidation(
    context: HazeEffectRuntimeDrawScope,
  ) {
    val groupAlpha = javaClass.getDeclaredField("groupAlpha").run {
      isAccessible = true
      get(this@releaseGroupWithoutInvalidation) as RetainedGlassGroupAlphaLayer
    }
    groupAlpha.release(context.requireGraphicsContext())
  }
}

@OptIn(InternalHazeApi::class)
private class FallbackRecordingContext(
  override val size: Size,
) :
  HazeEffectRuntimeDrawScope,
  HazeEffectLifecycleScope,
  androidx.compose.ui.graphics.drawscope.DrawScope by CanvasDrawScope() {
  override val modifierSize: Size get() = size
  override val modifierBounds: Rect get() = Rect(Offset.Zero, size)
  override val sampling: HazeSampling = HazeSampling.FullResolution
  override val layerSize: Size = size
  val graphicsContext = FallbackTestGraphicsContext()
  override val layerOffset: Offset = Offset.Zero
  override val hasDrawableInput: Boolean = true
  override val inputSnapshot: HazeEffectInputSnapshot = FallbackInputSnapshot
  override val coroutineScope: CoroutineScope = object : CoroutineScope {
    override val coroutineContext: CoroutineContext = EmptyCoroutineContext
  }

  override fun requirePlatformContext(): PlatformContext = error("Unused in fallback tests")
  override fun requireDensity(): Density = Density(1f)
  override fun <T> currentValueOf(local: androidx.compose.runtime.CompositionLocal<T>): T {
    @Suppress("UNCHECKED_CAST")
    return LayoutDirection.Ltr as T
  }
  override fun requireGraphicsContext(): GraphicsContext = graphicsContext
  override fun drawInput() = Unit
  override fun androidx.compose.ui.graphics.drawscope.DrawScope.drawInput() = Unit
  override fun invalidateDraw() = Unit
  override fun invalidateLayerBounds() = Unit
}

@OptIn(InternalHazeApi::class)
private object FallbackInputSnapshot : HazeEffectInputSnapshot

private class FallbackTestGraphicsContext : GraphicsContext {
  val createdLayers = mutableListOf<GraphicsLayer>()
  val releasedLayers = mutableListOf<GraphicsLayer>()

  override fun createGraphicsLayer(): GraphicsLayer =
    (fallbackUnsafe.allocateInstance(GraphicsLayer::class.java) as GraphicsLayer).also {
      createdLayers += it
    }

  override fun releaseGraphicsLayer(layer: GraphicsLayer) {
    releasedLayers += layer
  }
}

private val fallbackUnsafe: Unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").run {
  isAccessible = true
  get(null) as Unsafe
}
