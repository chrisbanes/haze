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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isLessThan
import assertk.assertions.isNotNull
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.ContextTest
import kotlin.math.abs
import kotlin.test.Test
import kotlinx.coroutines.runBlocking

class GlassRefractionDetailCoverageRecordingTest : ContextTest() {

  @Test
  fun baseRefractionDetailCoverage_appliesEffectAndMatchesSourceDrawnCoverage() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    var graphicsContext: GraphicsContext? = null
    var density = Density(1f)
    var layoutDirection = LayoutDirection.Ltr
    val style = neutralDetailStyle()

    setContent {
      graphicsContext = LocalGraphicsContext.current
      density = LocalDensity.current
      layoutDirection = LocalLayoutDirection.current
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(UNIFORM_GRAY)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(UNIFORM_GRAY))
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

    val pixels = onNodeWithTag("scene").captureToImage().toPixelMap()
    val delegate = effect.delegate
    assertThat(delegate).isInstanceOf<RetainedStageGlassDelegate>()
    val skikoDelegate = delegate as RetainedStageGlassDelegate
    assertThat(skikoDelegate.stageRecordCounts.detail).isGreaterThan(0)

    // With uniform gray behind neutral optics, optical * (1 - detailAlpha) + detailAlpha * gray
    // must stay flat gray. If the coverage pass is skipped, optical + detail brightens the rim.
    assertUniformGrayInside(pixels, left = 36, top = 32, right = 164, bottom = 128)

    val context = checkNotNull(graphicsContext)
    assertCoverageAndCompositeMatchSourceDrawnReference(
      graphicsContext = context,
      density = density,
      layoutDirection = layoutDirection,
      source = checkNotNull(skikoDelegate.layers.source),
      optical = checkNotNull(skikoDelegate.layers.optical),
      detail = checkNotNull(skikoDelegate.layers.refractionDetail),
      coverage = checkNotNull(skikoDelegate.layers.refractionDetailCoverage),
      composite = checkNotNull(skikoDelegate.layers.refractionComposite),
    )
  }

  @Test
  fun mergedBaseRefractionDetailCoverage_matchesSourceDrawnCoverageOnCheckerboard() = runComposeUiTest {
    val first = GlassRuntimeEffect()
    val second = GlassRuntimeEffect()
    val state = HazeState()
    var graphicsContext: GraphicsContext? = null
    var density = Density(1f)
    var layoutDirection = LayoutDirection.Ltr
    val style = neutralDetailStyle()

    setContent {
      graphicsContext = LocalGraphicsContext.current
      density = LocalDensity.current
      layoutDirection = LocalLayoutDirection.current
      Box(Modifier.size(320.dp, 200.dp).testTag("scene").background(Color.Black)) {
        Box(
          Modifier
            .fillMaxSize()
            .hazeSource(state)
            .drawBehind { drawCheckerboard(size) },
        )
        Box(Modifier.fillMaxSize().hazeGlassContainer(40.dp)) {
          Box(
            Modifier
              .offset(40.dp, 52.dp)
              .size(110.dp, 96.dp)
              .hazeGlass(
                factory = HazeEffectFactory { first },
                input = HazeInput.Sources(state),
                style = style,
                performanceMode = HazePerformanceMode.Quality,
                expandLayerBounds = true,
                interactionSource = null,
              ),
          )
          Box(
            Modifier
              .offset(130.dp, 52.dp)
              .size(110.dp, 96.dp)
              .hazeGlass(
                factory = HazeEffectFactory { second },
                input = HazeInput.Sources(state),
                style = style,
                performanceMode = HazePerformanceMode.Quality,
                expandLayerBounds = true,
                interactionSource = null,
              ),
          )
        }
      }
    }

    onNodeWithTag("scene").captureToImage()
    val owner = checkNotNull(first.memberBindingForTest?.node?.container)
    val runtime = owner.renderer.runtimeSurfaces.single()
    assertThat(runtime.delegate).isInstanceOf<RetainedStageGlassDelegate>()
    val skikoDelegate = runtime.delegate as RetainedStageGlassDelegate
    assertThat(skikoDelegate.stageRecordCounts.detail).isGreaterThan(0)

    assertCoverageAndCompositeMatchSourceDrawnReference(
      graphicsContext = checkNotNull(graphicsContext),
      density = density,
      layoutDirection = layoutDirection,
      source = checkNotNull(skikoDelegate.layers.source),
      optical = checkNotNull(skikoDelegate.layers.optical),
      detail = checkNotNull(skikoDelegate.layers.refractionDetail),
      coverage = checkNotNull(skikoDelegate.layers.refractionDetailCoverage),
      composite = checkNotNull(skikoDelegate.layers.refractionComposite),
    )
  }

  @Test
  fun interactionRefractionDetailCoverage_appliesEffectAndMatchesSourceDrawnCoverage() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    val interactionSource = MutableInteractionSource()
    var graphicsContext: GraphicsContext? = null
    var density = Density(1f)
    var layoutDirection = LayoutDirection.Ltr
    val style = neutralDetailStyle().then {
      pressed {
        refractionMultiplier(1.5f)
      }
    }

    setContent {
      graphicsContext = LocalGraphicsContext.current
      density = LocalDensity.current
      layoutDirection = LocalLayoutDirection.current
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(UNIFORM_GRAY)) {
        Box(Modifier.fillMaxSize().hazeSource(state).background(UNIFORM_GRAY))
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
    val press = PressInteraction.Press(Offset(68f, 52f))
    runBlocking { interactionSource.emit(press) }
    waitForIdle()

    val pixels = onNodeWithTag("scene").captureToImage().toPixelMap()
    val delegate = effect.delegate
    assertThat(delegate).isInstanceOf<RetainedStageGlassDelegate>()
    val skikoDelegate = delegate as RetainedStageGlassDelegate
    assertThat(skikoDelegate.interactionDetailRecordCount).isGreaterThan(0)
    assertThat(skikoDelegate.layers.interactionRefractionDetailCoverage).isNotNull()

    // On uniform gray with refractionMultiplier interaction (no whitePointDelta),
    // interaction optical * (1 - detailAlpha) + detailAlpha * gray must stay flat gray.
    assertUniformGrayInside(pixels, left = 36, top = 32, right = 164, bottom = 128)

    assertCoverageAndCompositeMatchSourceDrawnReference(
      graphicsContext = checkNotNull(graphicsContext),
      density = density,
      layoutDirection = layoutDirection,
      source = checkNotNull(skikoDelegate.layers.source),
      optical = checkNotNull(skikoDelegate.layers.interactionOptical),
      detail = checkNotNull(skikoDelegate.layers.interactionRefractionDetail),
      coverage = checkNotNull(skikoDelegate.layers.interactionRefractionDetailCoverage),
      composite = checkNotNull(skikoDelegate.layers.interactionRefractionComposite),
    )
  }

  @Test
  fun interactionRefractionDetailCoverage_matchesSourceDrawnCoverageOnCheckerboard() = runComposeUiTest {
    val effect = GlassRuntimeEffect()
    val state = HazeState()
    val interactionSource = MutableInteractionSource()
    var graphicsContext: GraphicsContext? = null
    var density = Density(1f)
    var layoutDirection = LayoutDirection.Ltr
    val style = neutralDetailStyle().then {
      pressed {
        refractionMultiplier(1.5f)
        whitePointDelta(0.25f)
      }
    }

    setContent {
      graphicsContext = LocalGraphicsContext.current
      density = LocalDensity.current
      layoutDirection = LocalLayoutDirection.current
      Box(Modifier.size(200.dp, 160.dp).testTag("scene").background(Color.Black)) {
        Box(
          Modifier
            .fillMaxSize()
            .hazeSource(state)
            .drawBehind { drawCheckerboard(size) },
        )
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
    val press = PressInteraction.Press(Offset(68f, 52f))
    runBlocking { interactionSource.emit(press) }
    waitForIdle()

    onNodeWithTag("scene").captureToImage()
    val skikoDelegate = effect.delegate as RetainedStageGlassDelegate
    assertThat(skikoDelegate.interactionDetailRecordCount).isGreaterThan(0)

    assertCoverageAndCompositeMatchSourceDrawnReference(
      graphicsContext = checkNotNull(graphicsContext),
      density = density,
      layoutDirection = layoutDirection,
      source = checkNotNull(skikoDelegate.layers.source),
      optical = checkNotNull(skikoDelegate.layers.interactionOptical),
      detail = checkNotNull(skikoDelegate.layers.interactionRefractionDetail),
      coverage = checkNotNull(skikoDelegate.layers.interactionRefractionDetailCoverage),
      composite = checkNotNull(skikoDelegate.layers.interactionRefractionComposite),
    )
  }

  private fun assertCoverageAndCompositeMatchSourceDrawnReference(
    graphicsContext: GraphicsContext,
    density: Density,
    layoutDirection: LayoutDirection,
    source: GraphicsLayer,
    optical: GraphicsLayer,
    detail: GraphicsLayer,
    coverage: GraphicsLayer,
    composite: GraphicsLayer,
  ) {
    val size = coverage.size
    assertThat(size.width).isGreaterThan(0)
    assertThat(size.height).isGreaterThan(0)

    val referenceCoverage = graphicsContext.createGraphicsLayer()
    val referenceComposite = graphicsContext.createGraphicsLayer()
    try {
      referenceCoverage.alpha = 1f
      referenceCoverage.blendMode = BlendMode.SrcOver
      referenceCoverage.renderEffect = coverage.renderEffect
      recordToLayer(density, layoutDirection, referenceCoverage, size) {
        source.alpha = 1f
        source.blendMode = BlendMode.SrcOver
        drawLayer(source)
      }

      val actualCoveragePixels = renderLayer(density, layoutDirection, coverage, size).toPixelMap()
      val expectedCoveragePixels = renderLayer(density, layoutDirection, referenceCoverage, size).toPixelMap()

      // Prove the coverage shader actually produced non-zero coverage alpha.
      val nonZeroCoverageCount = actualCoveragePixels.buffer.count { argb -> (argb ushr 24) > 0 }
      assertThat(nonZeroCoverageCount, "Coverage layer must contain non-zero alpha pixels").isGreaterThan(0)

      val coverageDiffCount = actualCoveragePixels.buffer.indices.count { i ->
        actualCoveragePixels.buffer[i] != expectedCoveragePixels.buffer[i]
      }
      assertThat(coverageDiffCount, "Coverage layer pixels must match source-drawn reference").isEqualTo(0)

      referenceComposite.alpha = 1f
      referenceComposite.blendMode = BlendMode.SrcOver
      referenceComposite.compositingStrategy = CompositingStrategy.Offscreen
      referenceComposite.renderEffect = null
      recordToLayer(density, layoutDirection, referenceComposite, size) {
        optical.blendMode = BlendMode.SrcOver
        drawLayer(optical)
        referenceCoverage.blendMode = BlendMode.DstOut
        drawLayer(referenceCoverage)
        detail.blendMode = BlendMode.Plus
        drawLayer(detail)
      }

      // Render composite without any output interaction RenderEffect so we compare the raw composite stage.
      val savedCompositeEffect = composite.renderEffect
      val actualCompositePixels = try {
        composite.renderEffect = null
        renderLayer(density, layoutDirection, composite, size).toPixelMap()
      } finally {
        composite.renderEffect = savedCompositeEffect
      }
      val expectedCompositePixels = renderLayer(density, layoutDirection, referenceComposite, size).toPixelMap()
      val compositeDiffCount = actualCompositePixels.buffer.indices.count { i ->
        actualCompositePixels.buffer[i] != expectedCompositePixels.buffer[i]
      }
      assertThat(compositeDiffCount, "Composite layer pixels must match source-drawn coverage reference").isEqualTo(0)
    } finally {
      graphicsContext.releaseGraphicsLayer(referenceCoverage)
      graphicsContext.releaseGraphicsLayer(referenceComposite)
    }
  }

  private fun assertUniformGrayInside(
    pixels: androidx.compose.ui.graphics.PixelMap,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
  ) {
    var maxDelta = 0f
    for (y in top until bottom) {
      for (x in left until right) {
        val c = pixels[x, y]
        maxDelta = maxOf(
          maxDelta,
          abs(c.red - UNIFORM_GRAY.red),
          abs(c.green - UNIFORM_GRAY.green),
          abs(c.blue - UNIFORM_GRAY.blue),
        )
      }
    }
    assertThat(maxDelta, "Uniform gray inside glass must not brighten from skipped coverage DstOut")
      .isLessThan(0.03f)
  }

  private fun recordToLayer(
    density: Density,
    layoutDirection: LayoutDirection,
    layer: GraphicsLayer,
    size: IntSize,
    block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit,
  ) {
    val scratch = ImageBitmap(1, 1)
    CanvasDrawScope().draw(density, layoutDirection, Canvas(scratch), size.toSize()) {
      recordGlassLayer(layer, size) { block() }
    }
  }

  private fun renderLayer(
    density: Density,
    layoutDirection: LayoutDirection,
    layer: GraphicsLayer,
    size: IntSize,
  ): ImageBitmap = ImageBitmap(size.width, size.height).also { bitmap ->
    val savedBlendMode = layer.blendMode
    try {
      layer.blendMode = BlendMode.SrcOver
      CanvasDrawScope().draw(density, layoutDirection, Canvas(bitmap), size.toSize()) {
        drawLayer(layer)
      }
    } finally {
      layer.blendMode = savedBlendMode
    }
  }

  private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCheckerboard(size: Size) {
    val tile = 10f
    var y = 0f
    var row = 0
    while (y < size.height) {
      var x = 0f
      var col = 0
      while (x < size.width) {
        drawRect(
          color = if ((row + col) % 2 == 0) Color(0xFFEF315A) else Color(0xFF22A8D8),
          topLeft = Offset(x, y),
          size = Size(minOf(tile, size.width - x), minOf(tile, size.height - y)),
        )
        x += tile
        col++
      }
      y += tile
      row++
    }
  }

  private fun neutralDetailStyle(): GlassStyle = GlassStyle {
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
        refractionDisplacement = 12.dp,
        refractionDetailIntensity = 1f,
        depth = OpticalSizeValue.Fixed(0.65f),
        blurRadius = OpticalSizeValue.Fixed(12.dp),
      ),
    )
  }

  private companion object {
    val UNIFORM_GRAY = Color(0xFF808080)
  }
}
