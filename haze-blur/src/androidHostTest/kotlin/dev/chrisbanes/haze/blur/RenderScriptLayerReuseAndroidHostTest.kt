// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.blur

import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.each
import assertk.assertions.isCloseTo
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isNotEmpty
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectDrawScope
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeEffectRenderer
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeSampling
import dev.chrisbanes.haze.TrimMemoryLevel
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.test.CountingGraphicsContext
import dev.chrisbanes.haze.test.ScreenshotTest
import dev.chrisbanes.haze.test.ScreenshotUiTest
import dev.chrisbanes.haze.test.runScreenshotTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import org.robolectric.annotation.Config

/**
 * The RenderScript presentation block runs through [RenderScriptBlurVisualEffectDelegate.drawPresentation]
 * so it can be driven without a RenderScript surface. With [PresentationFactory.fullDrawSize] set, the
 * delegate's whole draw runs instead; tests that reach the Surface replace its write and the blur.
 * Blurred pixels need the surface and are covered by the device test.
 */
class RenderScriptLayerReuseAndroidHostTest : ScreenshotTest() {
  private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

  @Test
  @Config(sdk = [35])
  fun drawPresentation_nonuniformCaptureScale_usesUnpaddedGeometryAndOffset() = runScreenshotTest {
    val h = Harness(PLAIN)
    h.factory.captureScale = ScaleFactor(0.6f, 0.3f)
    h.factory.offset = Offset(5f, 7f)
    h.factory.paddedOutput = true
    setContent { h.Content() }
    val pixels = frame()

    // The unpadded 60x24 capture represents 100x80 logical pixels; the allocation is 64x32.
    // At x=45, the capture samples x=(45.5+5)*0.6=30.3, halfway through the gradient.
    assertThat(pixels[45, 20].red).isCloseTo(0.495f, 0.025f)
    assertThat(pixels[45, 20].green).isCloseTo(0.505f, 0.025f)
    // A black stripe at capture y=18..21 maps to output y=53..63, independently of x.
    assertThat(pixels[45, 58].red).isCloseTo(0f, 0.025f)
    assertThat(pixels[45, 58].blue).isCloseTo(0f, 0.025f)
  }

  @Test
  @Config(sdk = [35])
  fun drawPresentation_nonuniformCaptureScale_appliesMaskAndAlphaOnce() = runScreenshotTest {
    val h = Harness(
      HazeBlurStyle {
        noiseFactor(0f)
        alpha(0.5f)
        mask(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), endY = 100f))
      },
    )
    h.factory.captureScale = ScaleFactor(0.6f, 0.3f)
    h.factory.offset = Offset(5f, 7f)
    h.factory.paddedOutput = true
    setContent { h.Content() }
    val pixels = frame()

    // At this row the output has green=0.505; one mask and alpha composite over white.
    val alpha = 0.5f * (1f - 20.5f / 100f)
    assertThat(pixels[45, 20].green).isCloseTo(1f - alpha * (1f - 0.505f), 0.025f)
    assertThat(pixels[45, 20].blue).isCloseTo(1f, 0.025f)
  }

  @Test
  @Config(sdk = [35])
  fun drawPresentation_repeatedDraws_reuseOnePresentationLayer() = runScreenshotTest {
    val h = Harness(PLAIN)
    setContent { h.Content() }
    frame()
    val layer = checkNotNull(h.delegate.presentationLayer.layer)

    repeat(4) { h.redraw(this) }

    assertThat(h.factory.draws).isEqualTo(5)
    assertThat(h.delegate.presentationLayer.layer).isNotNull().isSameInstanceAs(layer)
    assertThat(layer.isReleased).isFalse()
  }

  @Test
  @Config(sdk = [35])
  fun drawPresentation_maskAddedThenRemoved_restoresTheCompositingStrategy() = runScreenshotTest {
    val h = Harness(PLAIN)
    setContent { h.Content() }
    frame()
    val layer = checkNotNull(h.delegate.presentationLayer.layer)
    assertThat(layer.compositingStrategy).isEqualTo(CompositingStrategy.Auto)
    assertThat(layer.alpha).isEqualTo(1f)

    h.update(MASKED)
    h.redraw(this)
    assertThat(layer.compositingStrategy).isEqualTo(CompositingStrategy.Offscreen)
    assertThat(layer.alpha).isEqualTo(0.5f)

    h.update(PLAIN)
    h.redraw(this)
    assertThat(h.delegate.presentationLayer.layer).isNotNull().isSameInstanceAs(layer)
    assertThat(layer.compositingStrategy).isEqualTo(CompositingStrategy.Auto)
    assertThat(layer.alpha).isEqualTo(1f)
  }

  @Test
  @Config(sdk = [35])
  fun drawPresentation_afterStyleChanges_matchesAFreshDelegate() = runScreenshotTest {
    val h = Harness(MASKED)
    setContent { h.Content() }
    frame()
    h.update(PLAIN)
    h.redraw(this)
    h.update(MASKED)
    h.redraw(this)
    h.update(NOISY)
    val reused = h.redraw(this)

    h.attachment++
    val fresh = frame()

    assertThat(maxDifference(reused, fresh)).isLessThan(0.01f)
  }

  @Test
  @Config(sdk = [35])
  fun drawPresentation_halfAlpha_compositesTheOutputOnce() = runScreenshotTest {
    val h = Harness(HALF_ALPHA)
    setContent { h.Content() }

    // The output is opaque magenta at its left edge over a white root: half alpha leaves 0.5 green,
    // and a second composite of the same layer would leave 0.25.
    val pixels = frame()

    assertThat(pixels[4, 40].green).isCloseTo(0.5f, 0.06f)
  }

  @Test
  @Config(sdk = [30])
  fun drawPresentation_saturationColorFilter_desaturatesTheOutput() = runScreenshotTest {
    val h = Harness(DESATURATED)
    setContent { h.Content() }

    // The output is magenta at its left edge. Filtering it gives grey; filtering a white rectangle
    // instead would cover the output with white.
    val pixel = frame()[4, 40]

    assertThat(pixel.red).isCloseTo(pixel.green, 0.03f)
    assertThat(pixel.green).isCloseTo(pixel.blue, 0.03f)
    assertThat(pixel.red).isLessThan(0.9f)
  }

  @Test
  @Config(sdk = [30])
  fun drawPresentation_colorFilterAfterTint_filtersTheTintedOutput() = runScreenshotTest {
    val h = Harness(TINTED_THEN_DESATURATED)
    setContent { h.Content() }

    // The half-alpha blue tint turns the magenta edge into about (0.5, 0, 1), which desaturates to
    // a luminance of about 0.18. Without the tint the filtered output would be about 0.29.
    val pixel = frame()[4, 40]

    assertThat(pixel.red).isCloseTo(pixel.green, 0.03f)
    assertThat(pixel.green).isCloseTo(pixel.blue, 0.03f)
    assertThat(pixel.red).isCloseTo(0.18f, 0.04f)
  }

  @Test
  @Config(sdk = [30])
  fun drawPresentation_progressiveContentInput_drawsTheInputAtTheClearEnd() = runScreenshotTest {
    val h = Harness(PROGRESSIVE, contentColor = Color.Green)
    // Stretch the 256px output across the whole 100dp node.
    val nodePx = 100 * context.resources.displayMetrics.density
    h.factory.captureScale = ScaleFactor(256 / nodePx, 256 / nodePx)
    setContent { h.Content() }
    val pixels = frame()

    // Sample mid-height at 5% and 95% of the node.
    val y = (nodePx / 2).toInt()

    // Core does not draw the content behind this delegate, so the clear end must show the input.
    val clear = pixels[(nodePx * 0.05f).toInt(), y]
    assertThat(clear.green).isGreaterThan(0.8f)
    assertThat(clear.red).isLessThan(0.2f)
    assertThat(clear.blue).isLessThan(0.2f)
    // The blurred end shows the output gradient, whose blue is 1 throughout, not the green input.
    assertThat(pixels[(nodePx * 0.95f).toInt(), y].blue).isGreaterThan(0.8f)
  }

  @Test
  @Config(sdk = [35])
  fun drawPresentation_withNoise_buildsTheShaderOnce() = runScreenshotTest {
    val h = Harness(NOISY)
    setContent { h.Content() }
    frame()
    repeat(4) { h.redraw(this) }
    assertThat(h.delegate.noiseShaders.buildCount).isEqualTo(1)

    // The noise does not follow the capture scale, so a new scale keeps the shader.
    h.factory.captureScale = ScaleFactor(0.5f, 0.5f)
    h.redraw(this)
    assertThat(h.delegate.noiseShaders.buildCount).isEqualTo(1)
  }

  @Test
  @Config(sdk = [35])
  fun clearRetainedOutput_releasesThePresentationLayerAndNoiseShader() =
    assertReleased { it.clearRetainedOutput() }

  @Test
  @Config(sdk = [35])
  fun onTrimMemory_moderate_releasesThePresentationLayerAndNoiseShader() =
    assertReleased { it.onTrimMemory(HostLifecycleScope(context), TrimMemoryLevel.MODERATE) }

  @Test
  @Config(sdk = [35])
  fun detach_releasesThePresentationLayerAndNoiseShader() = assertReleased { it.detach() }

  @Test
  @Config(sdk = [35])
  fun invalidateRetainedOutput_keepsTheLayersAndNoiseShaderForTheNextDraw() = runScreenshotTest {
    val h = Harness(NOISY)
    setContent { h.Content() }
    frame()
    val graphicsContext = CountingGraphicsContext(checkNotNull(h.factory.graphicsContext))
    val capture = h.delegate.captureLayer.acquire(graphicsContext)
    val padded = h.delegate.paddedLayer.acquire(graphicsContext, key = 1L)
    val presentation = checkNotNull(h.delegate.presentationLayer.layer)

    h.delegate.invalidateRetainedOutput()
    h.redraw(this)

    assertThat(h.delegate.captureLayer.layer).isNotNull().isSameInstanceAs(capture)
    assertThat(h.delegate.paddedLayer.layer).isNotNull().isSameInstanceAs(padded)
    assertThat(h.delegate.presentationLayer.layer).isNotNull().isSameInstanceAs(presentation)
    assertThat(capture.isReleased).isFalse()
    assertThat(padded.isReleased).isFalse()
    assertThat(graphicsContext.releasedLayers).isEmpty()
    assertThat(presentation.isReleased).isFalse()
    assertThat(h.delegate.noiseShaders.buildCount).isEqualTo(1)
  }

  @Test
  @Config(sdk = [35])
  fun draw_withAnEmptyScaledSize_releasesTheKeptCaptureAndPaddedLayers() = runScreenshotTest {
    val h = Harness(NOISY)
    setContent { h.Content() }
    frame()
    val graphicsContext = CountingGraphicsContext(checkNotNull(h.factory.graphicsContext))
    val capture = h.delegate.captureLayer.acquire(graphicsContext)
    val padded = h.delegate.paddedLayer.acquire(graphicsContext, key = 1L)

    // An empty layer creates no capture, so the full draw stops before it starts an update.
    h.factory.fullDrawSize = Size.Zero
    h.delegate.invalidateRetainedOutput()
    h.redraw(this)

    assertThat(capture.isReleased).isTrue()
    assertThat(padded.isReleased).isTrue()
    assertThat(graphicsContext.releasedLayers).containsExactlyInAnyOrder(capture, padded)
    assertThat(h.delegate.captureLayer.layer).isNull()
    assertThat(h.delegate.paddedLayer.layer).isNull()
  }

  @Test
  @Config(sdk = [35])
  fun draw_firstCaptureIsPending_presentsTintAndNoise() = runScreenshotTest {
    val h = Harness(
      HazeBlurStyle {
        blurRadius(24.dp)
        noiseFactor(1f)
        colorEffects(listOf(HazeColorEffect.tint(Color.Red.copy(alpha = 0.5f))))
      },
    )
    h.factory.fullDrawSize = Size(100f, 100f)
    h.factory.onDelegate = { delegate ->
      // Keep the job suspended until disposal by leaving the Surface buffer undelivered.
      delegate.writeToSurface = { _, _, _ -> }
    }
    setContent { h.Content() }
    val pixels = frame()

    assertThat(h.delegate.currentJob?.isActive).isNotNull().isTrue()
    assertThat(h.delegate.canDrawRetainedOutput()).isFalse()
    val center = pixels[50, 50]
    assertThat(center.red - center.green, "red tint").isCloseTo(0.5f, 0.01f)
    val green = (20..80).map { x -> pixels[x, 50].green }
    assertThat(green.max() - green.min(), "grain contrast").isGreaterThan(0.02f)
  }

  @Test
  @Config(sdk = [35])
  fun draw_zeroRadiusTo40Dp_presentsTheLiveCaptureAtItsRecordedScale() = runScreenshotTest {
    val h = Harness(redCapture(0.dp))
    h.factory.fullDrawSize = Size(100f, 100f)
    setContent { h.Content() }
    frame()
    val presented = h.recordPresentations()
    var held = CountDownLatch(1)
    h.delegate.applyBlur = { _, _ -> held.await(10, TimeUnit.SECONDS) }
    try {
      // 40dp is above RenderScript's 25px cap at this density, so the capture scale drops.
      h.update(redCapture(40.dp))
      val step = h.redraw(this)
      repeat(2) { h.redraw(this) }

      assertThat(h.delegate.currentJob?.isActive).isNotNull().isTrue()
      assertThat(presented.filter { it.first != it.second }, "mis-scaled presentations").isEmpty()
      // The capture now covers about 23px; presented at the old scale, this pixel would stay white.
      assertThat(step[60, 50].red).isCloseTo(1f, 0.05f)
      assertThat(step[60, 50].green).isCloseTo(0f, 0.05f)

      held.countDown()
      h.awaitJob(this)
      h.redraw(this)
      assertThat(h.delegate.canDrawRetainedOutput()).isTrue()
      val (scale40, captured40) = presented.last()
      assertThat(scale40).isEqualTo(captured40)

      // A blurred output keeps presenting its own scale while the next capture is in flight.
      held = CountDownLatch(1)
      val before = presented.size
      h.update(redCapture(80.dp))
      repeat(2) { h.redraw(this) }
      val pending = presented.drop(before)
      assertThat(pending).isNotEmpty()
      assertThat(pending.map { it.first }).each { it.isEqualTo(scale40) }
      assertThat(pending.map { it.second }).each { it.isNotEqualTo(scale40) }
    } finally {
      held.countDown()
    }
  }

  @Test
  @Config(sdk = [35])
  fun invalidateRetainedOutput_afterZeroRadius_presentsNothingUntilTheNextOutput() = runScreenshotTest {
    val h = Harness(redCapture(0.dp))
    h.factory.fullDrawSize = Size(100f, 100f)
    setContent { h.Content() }
    frame()
    val presented = h.recordPresentations()
    val held = CountDownLatch(1)
    h.delegate.applyBlur = { _, _ -> held.await(10, TimeUnit.SECONDS) }
    try {
      h.delegate.invalidateRetainedOutput()
      h.update(redCapture(40.dp))
      repeat(2) { h.redraw(this) }
      assertThat(presented).isEmpty()

      held.countDown()
      h.awaitJob(this)
      h.redraw(this)
      assertThat(presented).isNotEmpty()
      assertThat(presented.filter { it.first != it.second }, "mis-scaled presentations").isEmpty()
    } finally {
      held.countDown()
    }
  }

  @Test
  @Config(sdk = [35])
  fun onTrimMemory_background_keepsThePresentationLayerAndNoiseShader() = runScreenshotTest {
    val h = Harness(NOISY)
    setContent { h.Content() }
    frame()
    val layer = checkNotNull(h.delegate.presentationLayer.layer)

    h.delegate.onTrimMemory(HostLifecycleScope(context), TrimMemoryLevel.BACKGROUND)
    h.redraw(this)

    assertThat(h.delegate.presentationLayer.layer).isNotNull().isSameInstanceAs(layer)
    assertThat(h.delegate.noiseShaders.buildCount).isEqualTo(1)
  }

  private fun assertReleased(release: (RenderScriptBlurVisualEffectDelegate) -> Unit) = runScreenshotTest {
    val h = Harness(NOISY)
    setContent { h.Content() }
    frame()
    val layer = checkNotNull(h.delegate.presentationLayer.layer)
    assertThat(h.delegate.noiseShaders.buildCount).isEqualTo(1)

    release(h.delegate)

    assertThat(layer.isReleased).isTrue()
    assertThat(h.delegate.presentationLayer.layer).isNull()

    h.redraw(this)
    assertThat(h.delegate.presentationLayer.layer).isNotNull().isNotSameInstanceAs(layer)
    assertThat(h.delegate.noiseShaders.buildCount).isEqualTo(2)
  }

  /**
   * Draws the presentation of one RenderScript delegate with a Blur runtime styled by [update], over
   * an optional [contentColor] input.
   */
  private inner class Harness(initial: HazeBlurStyle, private val contentColor: Color? = null) {
    val effect = BlurVisualEffect()
    val factory = PresentationFactory(effect)
    private var tick by mutableStateOf(0)
    var attachment by mutableStateOf(0)

    val delegate get() = checkNotNull(factory.delegate)

    init {
      update(initial)
    }

    fun update(style: HazeBlurStyle) {
      effect.update(
        HostLifecycleScope(context),
        BlurConfiguration(style, HazePerformanceMode.Quality),
        HazeSampling.FullResolution,
      )
    }

    /**
     * Simulates the Surface write and records every presentation as (presented, captured) scales.
     * Call after the first frame, which builds the delegate.
     */
    fun recordPresentations(): List<Pair<ScaleFactor, ScaleFactor>> {
      val presented = mutableListOf<Pair<ScaleFactor, ScaleFactor>>()
      delegate.writeToSurface = { rs, _, _ -> rs.receiveInputBuffer {} }
      delegate.onPresentForTest = { output, capture -> presented += output to capture }
      return presented
    }

    /** Waits for the update in flight: its later steps resume off the frame. */
    fun awaitJob(test: ScreenshotUiTest) = test.run {
      val deadline = System.nanoTime() + 10_000_000_000L
      while (delegate.currentJob?.isActive == true && System.nanoTime() < deadline) {
        waitForIdle()
        Thread.sleep(10)
      }
      assertThat(delegate.currentJob?.isActive == true).isFalse()
    }

    /** Forces the next frame to run the renderer's draw again. */
    fun redraw(test: ScreenshotUiTest) = test.run {
      tick++
      frame()
    }

    @androidx.compose.runtime.Composable
    fun Content() {
      key(attachment) {
        Box(Modifier.fillMaxSize().background(Color.White)) {
          Box(
            Modifier.size(100.dp).hazeEffect(
              factory = factory,
              input = HazeInput.Content,
              style = tick,
            ).then(contentColor?.let { Modifier.background(it) } ?: Modifier),
          )
        }
      }
    }
  }

  private class PresentationFactory(val effect: BlurVisualEffect) : HazeEffectFactory<Int> {
    var captureScale = ScaleFactor(1f, 1f)
    var offset = Offset.Zero
    var paddedOutput = false

    /** When set, runs the delegate's whole draw over a layer of this size instead of only its presentation. */
    var fullDrawSize: Size? = null
    var onDelegate: (RenderScriptBlurVisualEffectDelegate) -> Unit = {}
    var draws = 0
      private set

    /** The delegate of the latest renderer, built by its first draw. */
    var delegate: RenderScriptBlurVisualEffectDelegate? = null
      private set

    /** The graphics context of the latest draw. */
    var graphicsContext: GraphicsContext? = null
      private set

    override fun createRenderer(): HazeEffectRenderer<Int> = object : HazeEffectRenderer<Int> {
      private var own: RenderScriptBlurVisualEffectDelegate? = null
      private var output: GraphicsLayer? = null
      private var outputOwner: GraphicsContext? = null

      override fun HazeEffectDrawScope.draw(style: Int) {
        val runtime = this as HazeEffectRuntimeDrawScope
        val graphicsContext = runtime.requireGraphicsContext()
        this@PresentationFactory.graphicsContext = graphicsContext
        val current = own ?: RenderScriptBlurVisualEffectDelegate(
          effect,
          graphicsContext,
          runtime.requirePlatformContext(),
        ).also {
          onDelegate(it)
          own = it
          delegate = it
        }
        val layer = output ?: graphicsContext.createGraphicsLayer().also {
          it.record(if (paddedOutput) IntSize(64, 32) else IntSize(256, 256)) {
            if (paddedOutput) {
              drawRect(Color.Yellow)
              drawRect(Brush.horizontalGradient(listOf(Color.Magenta, Color.Cyan), endX = 60f), size = Size(60f, 24f))
              drawRect(Color.Black, topLeft = Offset(0f, 18f), size = Size(60f, 3f))
            } else {
              drawRect(Brush.horizontalGradient(listOf(Color.Magenta, Color.Cyan)))
            }
          }
          output = it
          outputOwner = graphicsContext
        }
        with(current) {
          val fullDrawSize = fullDrawSize
          if (fullDrawSize != null) {
            draw(
              object : HazeEffectRuntimeDrawScope by runtime {
                override val layerSize: Size = fullDrawSize
                override val hasDrawableInput: Boolean = true
              },
            )
          } else {
            drawPresentation(runtime, layer, offset, captureScale)
          }
        }
        draws++
      }

      // Haze disposes the renderer on a new attachment and at teardown; release what it owns.
      override fun dispose() {
        own?.detach()
        output?.takeUnless { it.isReleased }?.let { outputOwner?.releaseGraphicsLayer(it) }
        output = null
      }
    }
  }
}

private fun redCapture(radius: Dp) = HazeBlurStyle {
  noiseFactor(0f)
  backgroundColor(Color.Red)
  blurRadius(radius)
}

private val PLAIN = HazeBlurStyle {
  noiseFactor(0f)
}

private val PROGRESSIVE = HazeBlurStyle {
  noiseFactor(0f)
  progressive(HazeProgressive.horizontalGradient(easing = LinearEasing, startIntensity = 0f, endIntensity = 1f))
}

private val HALF_ALPHA = HazeBlurStyle {
  noiseFactor(0f)
  alpha(0.5f)
}

private val MASKED = HazeBlurStyle {
  noiseFactor(0f)
  alpha(0.5f)
  mask(Brush.verticalGradient(listOf(Color.Black, Color.Transparent)))
  colorEffects(listOf(HazeColorEffect.tint(Color.Red.copy(alpha = 0.3f))))
}

private val NOISY = HazeBlurStyle {
  noiseFactor(0.5f)
  alpha(0.75f)
  colorEffects(listOf(HazeColorEffect.tint(Color.Blue.copy(alpha = 0.2f))))
}

private val DESATURATE = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

private val DESATURATED = HazeBlurStyle {
  noiseFactor(0f)
  colorEffects(listOf(HazeColorEffect.colorFilter(DESATURATE)))
}

private val TINTED_THEN_DESATURATED = HazeBlurStyle {
  noiseFactor(0f)
  colorEffects(
    listOf(
      HazeColorEffect.tint(Color.Blue.copy(alpha = 0.5f)),
      HazeColorEffect.colorFilter(DESATURATE),
    ),
  )
}
