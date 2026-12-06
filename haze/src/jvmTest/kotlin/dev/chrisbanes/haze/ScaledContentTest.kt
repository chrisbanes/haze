// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalComposeUiApi::class, InternalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.runtime.CompositionLocal
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.SkiaGraphicsContext
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import assertk.assertions.prop
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope

class ScaledContentTest {
  init {
    registerSkikoComposeImplementation()
  }

  @Test
  fun translate_finiteOffset_translatesBlock() {
    val pixels = render {
      translate(Offset(10f, 20f)) { drawRect(Color.Red, size = Size(5f, 5f)) }
    }

    assertThat(pixels[12, 22]).isEqualTo(Color.Red)
    assertThat(pixels[2, 2]).isEqualTo(Color.Transparent)
  }

  @Test
  fun translate_zeroOffset_runsBlockUntranslated() {
    var runs = 0
    val pixels = render {
      translate(Offset.Zero) {
        runs++
        drawRect(Color.Red, size = Size(5f, 5f))
      }
    }

    assertThat(runs).isEqualTo(1)
    assertThat(pixels[2, 2]).isEqualTo(Color.Red)
  }

  @Test
  fun translate_nonFiniteOffset_runsBlockUntranslated() {
    for (offset in listOf(
      Offset(Float.NaN, 0f),
      Offset(0f, Float.POSITIVE_INFINITY),
      Offset(Float.NEGATIVE_INFINITY, Float.NaN),
    )) {
      var runs = 0
      val pixels = render {
        translate(offset) {
          runs++
          drawRect(Color.Red, size = Size(5f, 5f))
        }
      }

      assertThat(runs, name = "runs for $offset").isEqualTo(1)
      assertThat(pixels[2, 2], name = "pixel for $offset").isEqualTo(Color.Red)
    }
  }

  @Test
  fun drawScaledContent_scalesByTheLargerAxisRatioAndTranslates() {
    val pixels = render {
      // max(40 / 20, 40 / 10) = 4, so the 2x2 rect covers 4..12 after the offset.
      drawScaledContent(offset = Offset(4f, 4f), scaledSize = Size(20f, 10f)) {
        drawRect(Color.Red, size = Size(2f, 2f))
      }
    }

    assertThat(pixels[6, 6]).isEqualTo(Color.Red)
    assertThat(pixels[11, 11]).isEqualTo(Color.Red)
    assertThat(pixels[13, 13]).isEqualTo(Color.Transparent)
    assertThat(pixels[2, 2]).isEqualTo(Color.Transparent)
  }

  @Test
  fun drawScaledContent_clipsToTheScopeOnlyWhenAsked() {
    fun pixelOutsideScope(clip: Boolean): Color = render(scopeSize = Size(20f, 20f)) {
      drawScaledContent(offset = Offset.Zero, scaledSize = Size(10f, 10f), clip = clip) {
        drawRect(Color.Red, size = Size(20f, 20f))
      }
    }[30, 30]

    assertThat(pixelOutsideScope(clip = true)).isEqualTo(Color.Transparent)
    assertThat(pixelOutsideScope(clip = false)).isEqualTo(Color.Red)
  }

  @Test
  fun drawScaledContent_perAxisScaleRestoresPixelsAfterOffsetAndClipsInOutputSpace() {
    val pixels = render(scopeSize = Size(20f, 20f)) {
      drawScaledContent(Offset(2f, 3f), ScaleFactor(0.5f, 0.25f)) {
        drawRect(Color.Red, size = Size(10f, 5f))
      }
    }
    assertThat(pixels[3, 4]).isEqualTo(Color.Red)
    assertThat(pixels[19, 19]).isEqualTo(Color.Red)
    assertThat(pixels[1, 4]).isEqualTo(Color.Transparent)
    assertThat(pixels[20, 19]).isEqualTo(Color.Transparent)
  }

  @Test
  fun createScaledContentLayer_fillCaptureUsesIntegerOutlinesAndCoversPixels() {
    for ((size, factor, capture) in listOf(
      Triple(Size(21f, 19f), 0.4f, IntSize(8, 8)), Triple(Size(21f, 19f), 0.5f, IntSize(11, 10)),
      Triple(Size(21f, 19f), 0.75f, IntSize(16, 14)), Triple(Size(21f, 19f), 1f, IntSize(21, 19)),
      Triple(Size(20f, 20f), 0.4f, IntSize(8, 8)), Triple(Size(20f, 20f), 0.5f, IntSize(10, 10)),
      Triple(Size(20f, 20f), 0.75f, IntSize(15, 15)), Triple(Size(20f, 20f), 1f, IntSize(20, 20)),
      Triple(Size(21f, 21f), 0.4f, IntSize(8, 8)), Triple(Size(21f, 21f), 0.5f, IntSize(11, 11)),
      Triple(Size(21f, 21f), 0.75f, IntSize(16, 16)), Triple(Size(21f, 21f), 1f, IntSize(21, 21)),
    )) {
      val context = FakeRuntimeDrawScope(onDrawInput = { drawRect(Color.Red, size = size) })
      val layer = checkNotNull(
        context.createScaledContentLayer(
          context = context,
          backgroundColor = Color.Transparent,
          scaleFactor = factor,
          layerSize = size,
          fillCapture = true,
        ),
      )
      assertThat(layer.size).isEqualTo(capture)
      assertThat(layer.outline).isInstanceOf<Outline.Rectangle>()
        .prop(Outline.Rectangle::rect).isEqualTo(Rect(0f, 0f, capture.width.toFloat(), capture.height.toFloat()))
      val pixels = render(scopeSize = Size(capture.width.toFloat(), capture.height.toFloat())) { drawLayer(layer) }
      for (y in 0 until capture.height) for (x in 0 until capture.width) {
        assertThat(pixels[x, y], "capture $size at $factor pixel ($x,$y)").isEqualTo(Color.Red)
      }
      context.graphicsContext.releaseGraphicsLayer(layer)
    }
  }

  @Test
  fun createScaledContentLayer_emptyScaledSize_returnsNullWithoutCreatingALayer() {
    val context = FakeRuntimeDrawScope()

    val layer = context.createScaledContentLayer(
      context = context,
      backgroundColor = Color.Red,
      scaleFactor = 0.01f,
      layerSize = Size(10f, 10f),
    )

    assertThat(layer).isNull()
    assertThat(context.createdLayers).isEqualTo(0)
  }

  @Test
  fun createScaledContentLayer_recordingThrows_releasesCreatedLayer() {
    val context = FakeRuntimeDrawScope(
      onDrawInput = { throw RuntimeShaderRenderEffectException(IllegalStateException("record")) },
    )
    fun capture(existing: GraphicsLayer?) = context.createScaledContentLayer(
      context = context,
      backgroundColor = Color.Red,
      scaleFactor = 1f,
      layerSize = Size(10f, 10f),
      existingLayer = existing,
    )

    assertFailure { capture(existing = null) }.isInstanceOf<RuntimeShaderRenderEffectException>()
    assertThat(context.graphicsContext.created.single().isReleased).isTrue()

    // A live layer the caller passed in stays the caller's to release.
    val existing = context.graphicsContext.createGraphicsLayer()
    assertFailure { capture(existing = existing) }.isInstanceOf<RuntimeShaderRenderEffectException>()
    assertThat(existing.isReleased).isFalse()
    assertThat(context.createdLayers).isEqualTo(2)
    context.graphicsContext.releaseGraphicsLayer(existing)
  }

  @Test
  fun createScaledContentLayer_reusesALiveLayerAndReplacesAReleasedOne() {
    val context = FakeRuntimeDrawScope()
    fun capture(existing: GraphicsLayer?): GraphicsLayer = checkNotNull(
      context.createScaledContentLayer(
        context = context,
        backgroundColor = Color.Red,
        scaleFactor = 1f,
        layerSize = Size(10f, 10f),
        existingLayer = existing,
      ),
    )

    val first = capture(existing = null)
    assertThat(capture(existing = first)).isSameInstanceAs(first)

    context.graphicsContext.releaseGraphicsLayer(first)
    val third = capture(existing = first)

    assertThat(third).isNotSameInstanceAs(first)
    assertThat(third.isReleased).isFalse()
    assertThat(context.createdLayers).isEqualTo(2)
  }

  @Test
  fun createScaledContentLayer_roundsTheOutlineOutwardFromTheCaptureSize() {
    val context = FakeRuntimeDrawScope()

    // 21 * 0.4 = 8.4: the capture rounds to 8px, the outline outward to 9px.
    val layer = checkNotNull(
      context.createScaledContentLayer(
        context = context,
        backgroundColor = Color.Red,
        scaleFactor = 0.4f,
        layerSize = Size(21f, 21f),
      ),
    )

    assertThat(layer.size).isEqualTo(IntSize(8, 8))
    assertThat(layer.outline).isInstanceOf<Outline.Rectangle>()
      .prop(Outline.Rectangle::rect).isEqualTo(Rect(0f, 0f, 9f, 9f))
  }

  @Test
  fun createScaledContentLayer_backgroundShaderWinsAndInvisibleColoursDrawNothing() {
    val blue = LinearGradientShader(
      from = Offset.Zero,
      to = Offset(10f, 0f),
      colors = listOf(Color.Blue, Color.Blue),
    )

    assertThat(backgroundPixel(Color.Red)).isEqualTo(Color.Red)
    assertThat(backgroundPixel(Color.Red, blue)).isEqualTo(Color.Blue)
    assertThat(backgroundPixel(Color.Transparent)).isEqualTo(Color.Transparent)
    assertThat(backgroundPixel(Color.Unspecified)).isEqualTo(Color.Transparent)
  }

  @Test
  fun createScaledContentLayer_backgroundShaderReturningNull_drawsBackgroundColor() {
    val context = FakeRuntimeDrawScope()
    val pixels = render {
      drawLayer(
        checkNotNull(
          context.createScaledContentLayer(
            context = context,
            backgroundColor = Color.Red,
            scaleFactor = 1f,
            layerSize = Size(10f, 10f),
            backgroundShader = { null },
          ),
        ),
      )
    }

    assertThat(pixels[5, 5]).isEqualTo(Color.Red)
  }

  @Test
  fun createScaledContentLayer_backgroundShader_isInvokedInsideRecord() {
    val events = mutableListOf<String>()
    val context = FakeRuntimeDrawScope(onDrawInput = { events += "input" })

    context.createScaledContentLayer(
      context = context,
      backgroundColor = Color.Red,
      scaleFactor = 1f,
      layerSize = Size(10f, 10f),
      backgroundShader = {
        events += "shader"
        null
      },
    )

    assertThat(events).isEqualTo(listOf("shader", "input"))
  }

  private fun backgroundPixel(
    color: Color,
    shader: androidx.compose.ui.graphics.Shader? = null,
  ): Color {
    val context = FakeRuntimeDrawScope()
    var layer: GraphicsLayer? = null
    return render {
      layer = context.createScaledContentLayer(
        context = context,
        backgroundColor = color,
        scaleFactor = 1f,
        layerSize = Size(10f, 10f),
        backgroundShader = { shader },
      )
      drawLayer(checkNotNull(layer))
    }[5, 5]
  }

  private fun render(
    scopeSize: Size = Size(40f, 40f),
    block: DrawScope.() -> Unit,
  ): PixelMap {
    val bitmap = ImageBitmap(40, 40)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), scopeSize, block)
    return bitmap.toPixelMap()
  }

  private class CountingGraphicsContext : GraphicsContext {
    private val delegate = SkiaGraphicsContext()
    val created = mutableListOf<GraphicsLayer>()
    val createdLayers: Int get() = created.size

    override fun createGraphicsLayer(): GraphicsLayer = delegate.createGraphicsLayer().also { created += it }

    override fun releaseGraphicsLayer(layer: GraphicsLayer) = delegate.releaseGraphicsLayer(layer)
  }

  /** A runtime draw scope with configurable recorded input. */
  private class FakeRuntimeDrawScope(
    drawScope: CanvasDrawScope = CanvasDrawScope(),
    private val onDrawInput: DrawScope.() -> Unit = {},
  ) : HazeEffectRuntimeDrawScope, DrawScope by drawScope {
    val graphicsContext = CountingGraphicsContext()
    val createdLayers: Int get() = graphicsContext.createdLayers

    override val modifierBounds: Rect = Rect.Zero
    override val sampling: HazeSampling = HazeSampling.FullResolution
    override val modifierSize: Size = Size.Zero
    override val layerSize: Size = Size.Zero
    override val layerOffset: Offset = Offset.Zero
    override val hasDrawableInput: Boolean = true
    override val inputSnapshot: HazeEffectInputSnapshot? = null
    override val coroutineScope: CoroutineScope = CoroutineScope(EmptyCoroutineContext)

    override fun requirePlatformContext(): PlatformContext = error("Unused")
    override fun requireGraphicsContext(): GraphicsContext = graphicsContext
    override fun <T> currentValueOf(local: CompositionLocal<T>): T = error("Unused")
    override fun invalidateDraw() = Unit
    override fun drawInput() = Unit
    override fun DrawScope.drawInput() = this@FakeRuntimeDrawScope.onDrawInput(this)
  }
}
