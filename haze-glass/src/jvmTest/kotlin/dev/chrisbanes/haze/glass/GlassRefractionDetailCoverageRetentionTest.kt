// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(
  androidx.compose.ui.test.ExperimentalTestApi::class,
  dev.chrisbanes.haze.ExperimentalHazeApi::class,
  dev.chrisbanes.haze.InternalHazeApi::class,
)

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test
import kotlinx.coroutines.runBlocking

class GlassRefractionDetailCoverageRetentionTest : ContextTest() {

  @Test
  fun sourceOnlyChange_reusesBaseAndInteractionCoverageWhileRerecordingSharpDetail() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    val interactionSource = MutableInteractionSource()
    val sourceColor = mutableStateOf(Color(0xFFEF315A))
    val style = interactiveDetailStyle()

    setContent {
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(Color.Black)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(sourceColor.value))
        Box(
          Modifier
            .offset(32.dp, 28.dp)
            .size(136.dp, 104.dp)
            .hazeGlass(
              factory = HazeEffectFactory { effect },
              input = HazeInput.Sources(state),
              style = style,
              performanceMode = HazePerformanceMode.Quality,
              expandLayerBounds = true,
              interactionSource = interactionSource,
            ),
        )
      }
    }

    waitForIdle()
    runBlocking { interactionSource.emit(PressInteraction.Press(Offset(68f, 52f))) }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    val delegate = effect.delegate
    assertThat(delegate).isInstanceOf<RetainedStageGlassDelegate>()
    val skikoDelegate = delegate as RetainedStageGlassDelegate

    val beforeSource = skikoDelegate.sourceRecordCount
    val beforeDetail = skikoDelegate.detailRecordCount
    val beforeBaseCoverage = skikoDelegate.refractionDetailCoverageRecordCount
    val beforeInteractionDetail = skikoDelegate.interactionDetailRecordCount
    val beforeInteractionCoverage = skikoDelegate.interactionDetailCoverageRecordCount
    val beforeInteractionComposite = skikoDelegate.interactionCompositeRecordCount
    val beforeBaseCoverageLayer = checkNotNull(skikoDelegate.layers.refractionDetailCoverage)
    val beforeInteractionCoverageLayer = checkNotNull(skikoDelegate.layers.interactionRefractionDetailCoverage)

    assertThat(beforeSource).isGreaterThan(0)
    assertThat(beforeBaseCoverage).isGreaterThan(0)
    assertThat(beforeInteractionCoverage).isGreaterThan(0)
    assertThat(beforeInteractionComposite).isGreaterThan(0)

    runOnIdle { sourceColor.value = Color(0xFF22A8D8) }
    waitForIdle()
    runOnIdle { checkNotNull(effect.attachedContextForTest).invalidateDraw() }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    assertThat(skikoDelegate.sourceRecordCount).isGreaterThan(beforeSource)
    assertThat(skikoDelegate.refractionDetailCoverageRecordCount).isEqualTo(beforeBaseCoverage)
    assertThat(skikoDelegate.interactionDetailCoverageRecordCount).isEqualTo(beforeInteractionCoverage)
    assertThat(skikoDelegate.layers.refractionDetailCoverage).isSameInstanceAs(beforeBaseCoverageLayer)
    assertThat(skikoDelegate.layers.interactionRefractionDetailCoverage)
      .isSameInstanceAs(beforeInteractionCoverageLayer)
    assertThat(skikoDelegate.detailRecordCount).isGreaterThan(beforeDetail)
    assertThat(skikoDelegate.interactionDetailRecordCount).isGreaterThan(beforeInteractionDetail)
    assertThat(skikoDelegate.interactionCompositeRecordCount).isGreaterThan(beforeInteractionComposite)
  }

  @Test
  fun effectKeyChange_rerecordsBaseCoverageLayer() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    val style = mutableStateOf(baseDetailStyle(detailIntensity = 1f))

    setContent {
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(Color.Black)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(Color(0xFF808080)))
        Box(
          Modifier
            .offset(32.dp, 28.dp)
            .size(136.dp, 104.dp)
            .hazeGlass(
              factory = HazeEffectFactory { effect },
              input = HazeInput.Sources(state),
              style = style.value,
              performanceMode = HazePerformanceMode.Quality,
              expandLayerBounds = true,
              interactionSource = null,
            ),
        )
      }
    }

    onNodeWithTag("scene").captureToImage()
    val skikoDelegate = effect.delegate as RetainedStageGlassDelegate
    val beforeCoverage = skikoDelegate.refractionDetailCoverageRecordCount
    val beforeDetail = skikoDelegate.detailRecordCount
    val beforeLayer = checkNotNull(skikoDelegate.layers.refractionDetailCoverage)
    val beforeEffect = beforeLayer.renderEffect
    val beforeSize = beforeLayer.size
    assertThat(beforeCoverage).isGreaterThan(0)

    runOnIdle { style.value = baseDetailStyle(detailIntensity = 0.5f) }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    assertThat(skikoDelegate.layers.refractionDetailCoverage).isSameInstanceAs(beforeLayer)
    assertThat(beforeLayer.size).isEqualTo(beforeSize)
    assertThat(skikoDelegate.refractionDetailCoverageRecordCount).isEqualTo(beforeCoverage + 1)
    assertThat(skikoDelegate.detailRecordCount).isEqualTo(beforeDetail + 3)
    assertThat(beforeLayer.renderEffect).isNotEqualTo(beforeEffect)
  }

  @Test
  fun effectKeyChange_rerecordsInteractionCoverageLayer() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    val interactionSource = MutableInteractionSource()
    val style = mutableStateOf(interactiveDetailStyle(detailIntensity = 1f))

    setContent {
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(Color.Black)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(Color(0xFF808080)))
        Box(
          Modifier
            .offset(32.dp, 28.dp)
            .size(136.dp, 104.dp)
            .hazeGlass(
              factory = HazeEffectFactory { effect },
              input = HazeInput.Sources(state),
              style = style.value,
              performanceMode = HazePerformanceMode.Quality,
              expandLayerBounds = true,
              interactionSource = interactionSource,
            ),
        )
      }
    }

    waitForIdle()
    runBlocking { interactionSource.emit(PressInteraction.Press(Offset(68f, 52f))) }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    val skikoDelegate = effect.delegate as RetainedStageGlassDelegate
    val beforeInteractionCoverage = skikoDelegate.interactionDetailCoverageRecordCount
    val beforeLayer = checkNotNull(skikoDelegate.layers.interactionRefractionDetailCoverage)
    val beforeEffect = beforeLayer.renderEffect
    val beforePatchSize = checkNotNull(skikoDelegate.preparedInteractionPatchForTest).bounds.size
    assertThat(beforeInteractionCoverage).isGreaterThan(0)

    // Changing detailIntensity alters the local detail key without changing the patch size.
    runOnIdle { style.value = interactiveDetailStyle(detailIntensity = 0.5f) }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    assertThat(skikoDelegate.layers.interactionRefractionDetailCoverage).isSameInstanceAs(beforeLayer)
    assertThat(checkNotNull(skikoDelegate.preparedInteractionPatchForTest).bounds.size)
      .isEqualTo(beforePatchSize)
    assertThat(skikoDelegate.interactionDetailCoverageRecordCount).isEqualTo(beforeInteractionCoverage + 1)
    assertThat(beforeLayer.renderEffect).isNotEqualTo(beforeEffect)
  }

  @Test
  fun sampleSizeChange_rerecordsBaseCoverageLayer() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    val glassSize = mutableStateOf(DpSize(136.dp, 104.dp))
    val style = baseDetailStyle()

    setContent {
      Box(Modifier.size(240.dp, 200.dp).testTag("scene").background(Color.Black)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(Color(0xFF808080)))
        Box(
          Modifier
            .offset(32.dp, 28.dp)
            .size(glassSize.value)
            .hazeGlass(
              factory = HazeEffectFactory { effect },
              input = HazeInput.Sources(state),
              style = style,
              performanceMode = HazePerformanceMode.Quality,
              expandLayerBounds = true,
              interactionSource = null,
            ),
        )
      }
    }

    onNodeWithTag("scene").captureToImage()
    val skikoDelegate = effect.delegate as RetainedStageGlassDelegate
    val beforeCoverage = skikoDelegate.refractionDetailCoverageRecordCount
    val beforeLayer = checkNotNull(skikoDelegate.layers.refractionDetailCoverage)
    val beforeSize = beforeLayer.size
    assertThat(beforeCoverage).isGreaterThan(0)

    runOnIdle { glassSize.value = DpSize(164.dp, 120.dp) }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    assertThat(skikoDelegate.layers.refractionDetailCoverage).isSameInstanceAs(beforeLayer)
    assertThat(beforeLayer.size).isNotEqualTo(beforeSize)
    assertThat(skikoDelegate.refractionDetailCoverageRecordCount).isEqualTo(beforeCoverage + 1)
  }

  @Test
  fun interactionPatchSizeChange_rerecordsInteractionCoverageLayer() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    val interactionSource = MutableInteractionSource()
    val style = mutableStateOf(interactiveDetailStyle(interactionRadiusFraction = 0.25f))

    setContent {
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(Color.Black)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(Color(0xFF808080)))
        Box(
          Modifier
            .offset(32.dp, 28.dp)
            .size(136.dp, 104.dp)
            .hazeGlass(
              factory = HazeEffectFactory { effect },
              input = HazeInput.Sources(state),
              style = style.value,
              performanceMode = HazePerformanceMode.Quality,
              expandLayerBounds = true,
              interactionSource = interactionSource,
            ),
        )
      }
    }

    waitForIdle()
    runBlocking { interactionSource.emit(PressInteraction.Press(Offset(68f, 52f))) }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    val skikoDelegate = effect.delegate as RetainedStageGlassDelegate
    val beforeBaseCoverage = skikoDelegate.refractionDetailCoverageRecordCount
    val beforeInteractionCoverage = skikoDelegate.interactionDetailCoverageRecordCount
    val beforeLayer = checkNotNull(skikoDelegate.layers.interactionRefractionDetailCoverage)
    val beforePatchSize = checkNotNull(skikoDelegate.preparedInteractionPatchForTest).bounds.size
    assertThat(beforeInteractionCoverage).isGreaterThan(0)

    runOnIdle { style.value = interactiveDetailStyle(interactionRadiusFraction = 0.45f) }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    val afterPatchSize = checkNotNull(skikoDelegate.preparedInteractionPatchForTest).bounds.size
    assertThat(afterPatchSize).isNotEqualTo(beforePatchSize)
    assertThat(skikoDelegate.layers.interactionRefractionDetailCoverage).isSameInstanceAs(beforeLayer)
    assertThat(beforeLayer.size).isEqualTo(afterPatchSize)
    assertThat(skikoDelegate.interactionDetailCoverageRecordCount).isEqualTo(beforeInteractionCoverage + 1)
    assertThat(skikoDelegate.refractionDetailCoverageRecordCount).isEqualTo(beforeBaseCoverage)
  }

  @Test
  fun releasedBaseCoverageLayer_rerecordsBaseCoverageLayer() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    var graphicsContext: GraphicsContext? = null
    val style = baseDetailStyle()

    setContent {
      graphicsContext = LocalGraphicsContext.current
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(Color.Black)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(Color(0xFF808080)))
        Box(
          Modifier
            .offset(32.dp, 28.dp)
            .size(136.dp, 104.dp)
            .hazeGlass(
              factory = HazeEffectFactory { effect },
              input = HazeInput.Sources(state),
              style = style,
              performanceMode = HazePerformanceMode.Quality,
              expandLayerBounds = true,
              interactionSource = null,
            ),
        )
      }
    }

    onNodeWithTag("scene").captureToImage()
    val skikoDelegate = effect.delegate as RetainedStageGlassDelegate
    val beforeCoverage = skikoDelegate.refractionDetailCoverageRecordCount
    val beforeLayer = checkNotNull(skikoDelegate.layers.refractionDetailCoverage)
    assertThat(beforeCoverage).isGreaterThan(0)

    runOnIdle {
      checkNotNull(graphicsContext).releaseGraphicsLayer(beforeLayer)
      checkNotNull(effect.attachedContextForTest).invalidateDraw()
    }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    val afterLayer = skikoDelegate.layers.refractionDetailCoverage
    assertThat(beforeLayer.isReleased).isTrue()
    assertThat(afterLayer).isNotNull().isNotSameInstanceAs(beforeLayer)
    assertThat(checkNotNull(afterLayer).isReleased).isFalse()
    assertThat(skikoDelegate.refractionDetailCoverageRecordCount).isEqualTo(beforeCoverage + 1)
    assertThat(skikoDelegate.recordedRefractionDetailCoverage.layer).isSameInstanceAs(afterLayer)
  }

  @Test
  fun releasedInteractionCoverageLayer_rerecordsInteractionCoverageLayer() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    val interactionSource = MutableInteractionSource()
    var graphicsContext: GraphicsContext? = null
    val style = interactiveDetailStyle()

    setContent {
      graphicsContext = LocalGraphicsContext.current
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(Color.Black)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(Color(0xFF808080)))
        Box(
          Modifier
            .offset(32.dp, 28.dp)
            .size(136.dp, 104.dp)
            .hazeGlass(
              factory = HazeEffectFactory { effect },
              input = HazeInput.Sources(state),
              style = style,
              performanceMode = HazePerformanceMode.Quality,
              expandLayerBounds = true,
              interactionSource = interactionSource,
            ),
        )
      }
    }

    waitForIdle()
    runBlocking { interactionSource.emit(PressInteraction.Press(Offset(68f, 52f))) }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    val skikoDelegate = effect.delegate as RetainedStageGlassDelegate
    val beforeBaseCoverage = skikoDelegate.refractionDetailCoverageRecordCount
    val beforeInteractionCoverage = skikoDelegate.interactionDetailCoverageRecordCount
    val beforeComposite = skikoDelegate.interactionCompositeRecordCount
    val beforeLayer = checkNotNull(skikoDelegate.layers.interactionRefractionDetailCoverage)
    assertThat(beforeInteractionCoverage).isGreaterThan(0)

    runOnIdle {
      checkNotNull(graphicsContext).releaseGraphicsLayer(beforeLayer)
      checkNotNull(effect.attachedContextForTest).invalidateDraw()
    }
    waitForIdle()
    onNodeWithTag("scene").captureToImage()

    val afterLayer = skikoDelegate.layers.interactionRefractionDetailCoverage
    assertThat(beforeLayer.isReleased).isTrue()
    assertThat(afterLayer).isNotNull().isNotSameInstanceAs(beforeLayer)
    assertThat(checkNotNull(afterLayer).isReleased).isFalse()
    assertThat(skikoDelegate.interactionDetailCoverageRecordCount).isEqualTo(beforeInteractionCoverage + 1)
    assertThat(skikoDelegate.refractionDetailCoverageRecordCount).isEqualTo(beforeBaseCoverage)
    assertThat(skikoDelegate.interactionCompositeRecordCount).isGreaterThan(beforeComposite)
    assertThat(skikoDelegate.recordedInteractionDetailCoverage.layer).isSameInstanceAs(afterLayer)
  }

  private fun baseDetailStyle(
    displacement: Dp = 12.dp,
    detailIntensity: Float = 1f,
  ): GlassStyle = GlassStyle {
    shape(ContinuousRoundedCornerShape(16.dp))
    tint(Color.Transparent)
    backgroundColor(Color.Transparent)
    edgeSoftness(0.dp)
    edgeShadow(Color.Transparent)
    specularIntensity(0f)
    ambientResponse(0f)
    chromaticAberrationStrength(0f)
    contrast(0f)
    whitePoint(0f)
    chromaMultiplier(1f)
    noBuiltInEdges()
    optics(
      GlassOptics(
        refractionStrength = 0.5f,
        refractionDisplacement = displacement,
        refractionDetailIntensity = detailIntensity,
        depth = OpticalSizeValue.Fixed(0.65f),
        blurRadius = OpticalSizeValue.Fixed(12.dp),
      ),
    )
  }

  private fun interactiveDetailStyle(
    displacement: Dp = 12.dp,
    detailIntensity: Float = 1f,
    interactionRadiusFraction: Float? = null,
  ): GlassStyle = baseDetailStyle(
    displacement = displacement,
    detailIntensity = detailIntensity,
  ).then {
    interactionRadiusFraction?.let { interactionLightRadiusFraction(it) }
    pressed {
      refractionMultiplier(1.5f)
    }
  }
}
