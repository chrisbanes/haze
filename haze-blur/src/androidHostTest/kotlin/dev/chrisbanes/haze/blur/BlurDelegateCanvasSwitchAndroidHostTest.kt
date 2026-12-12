// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.blur

import android.graphics.Bitmap
import android.graphics.RenderNode
import android.os.Build
import android.renderscript.RSRuntimeException
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocal
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectInputSnapshot
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeSampling
import dev.chrisbanes.haze.PlatformContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild

/** The same attached node chooses a compatible delegate for each canvas. */
@RunWith(RobolectricTestRunner::class)
class BlurDelegateCanvasSwitchAndroidHostTest {
  @Suppress("DEPRECATION")
  @Test
  @Config(sdk = [35])
  fun renderScriptInitializationFailure_retriesOnlyAfterReattach() {
    val scope = HostLifecycleScope(ApplicationProvider.getApplicationContext())
    val effect = BlurVisualEffect()
    val context = CanvasSwitchContext(
      graphicsContext = object : GraphicsContext {
        override fun createGraphicsLayer(): GraphicsLayer = error("Only selecting the delegate")
        override fun releaseGraphicsLayer(layer: GraphicsLayer) = error("Only selecting the delegate")
      },
    )
    val configurations = listOf(4.dp, 8.dp, 12.dp).map { radius ->
      BlurConfiguration(HazeBlurStyle { blurRadius(radius) }, HazePerformanceMode.Quality)
    }
    val fingerprint = Build.FINGERPRINT
    val create = SharedRenderScript.create
    var attempts = 0
    var fail = true
    try {
      ShadowBuild.setFingerprint("device")
      SharedRenderScript.create = { platformContext ->
        attempts++
        if (fail) throw RSRuntimeException("Injected RenderScript initialization failure")
        create(platformContext)
      }

      for (expectedAttempts in 1..2) {
        effect.attach(scope)
        for (configuration in configurations) {
          effect.update(scope, configuration, HazeSampling.FullResolution)
          context.prepare(effect, configuration, hardware = false)
          assertThat(effect.delegate).isInstanceOf<ScrimBlurVisualEffectDelegate>()
        }
        assertThat(attempts).isEqualTo(expectedAttempts)
        effect.detach()
      }

      fail = false
      effect.attach(scope)
      val configuration = configurations.last()
      effect.update(scope, configuration, HazeSampling.FullResolution)
      context.prepare(effect, configuration, hardware = false)

      assertThat(attempts).isEqualTo(3)
      assertThat(effect.delegate).isInstanceOf<RenderScriptBlurVisualEffectDelegate>()
    } finally {
      effect.detach()
      SharedRenderScript.create = create
      ShadowBuild.setFingerprint(fingerprint)
    }
  }

  @Test
  @Config(sdk = [35])
  fun canvasSwitch_hardwareSoftwareHardware_reselectsAndReusesDelegate() {
    val scope = HostLifecycleScope(ApplicationProvider.getApplicationContext())
    val effect = BlurVisualEffect()
    val configuration = BlurConfiguration(HazeBlurStyle, HazePerformanceMode.Quality)
    effect.attach(scope)
    effect.update(scope, configuration, HazeSampling.FullResolution)
    val context = CanvasSwitchContext()

    context.prepare(effect, configuration, hardware = true)
    val hardwareDelegate = effect.delegate
    assertThat(hardwareDelegate).isInstanceOf<RenderEffectBlurVisualEffectDelegate>()
    context.prepare(effect, configuration, hardware = true)
    assertThat(effect.delegate).isSameInstanceAs(hardwareDelegate)

    context.prepare(effect, configuration, hardware = false)
    val softwareDelegate = effect.delegate
    // Robolectric disables RenderScript, so the software fallback is the scrim here.
    assertThat(softwareDelegate).isInstanceOf<ScrimBlurVisualEffectDelegate>()
    context.prepare(effect, configuration, hardware = false)
    assertThat(effect.delegate).isSameInstanceAs(softwareDelegate)

    context.prepare(effect, configuration, hardware = true)
    assertThat(effect.delegate).isInstanceOf<RenderEffectBlurVisualEffectDelegate>()
  }

  @Test
  @Config(sdk = [35])
  fun sourceGap_afterHardwareDrawAndResizeKeepsRetainedSoftwareOutput() {
    val scope = HostLifecycleScope(ApplicationProvider.getApplicationContext())
    val effect = BlurVisualEffect()
    val configuration = BlurConfiguration(HazeBlurStyle, HazePerformanceMode.Quality)
    val context = CanvasSwitchContext()
    effect.attach(scope)
    effect.update(scope, configuration, HazeSampling.FullResolution)
    try {
      context.draw(effect, configuration, canvas(hardware = true))
      // A resize reaches the renderer as retained-output invalidation.
      effect.invalidateRetainedOutput()
      val softwareDelegate = context.drawRetainedSoftwareOutput(effect, configuration)

      assertThat(context.hasDrawableInput).isFalse()
      // The node asks for retained output before preparing the next canvas.
      assertThat(effect.shouldDrawRetainedOutput(), "should draw the retained software frame").isTrue()
      assertThat(effect.canDrawRetainedOutput()).isTrue()
      context.draw(effect, configuration, canvas(hardware = false))
      assertThat(effect.delegate).isSameInstanceAs(softwareDelegate)
      assertThat(softwareDelegate.drawCount).isEqualTo(2)
      assertThat(effect.shouldDrawRetainedOutput()).isTrue()
    } finally {
      effect.detach()
    }
  }

  @Test
  @Config(sdk = [35])
  fun sourceGap_emptySoftwareDrawKeepsRetainedHardwareOutput() {
    val scope = HostLifecycleScope(ApplicationProvider.getApplicationContext())
    val effect = BlurVisualEffect()
    val configuration = BlurConfiguration(HazeBlurStyle, HazePerformanceMode.Quality)
    val context = CanvasSwitchContext()
    effect.attach(scope)
    effect.update(scope, configuration, HazeSampling.FullResolution)
    try {
      val hardwareDelegate = context.drawRetainedOutput(effect, configuration, hardware = true)
      assertThat(context.hasDrawableInput).isFalse()
      context.draw(effect, configuration, canvas(hardware = false))
      assertThat(effect.delegate).isInstanceOf<ScrimBlurVisualEffectDelegate>()
      assertThat(effect.delegate.canDrawRetainedOutput()).isFalse()
      assertThat(hardwareDelegate.canDrawRetainedOutput()).isTrue()

      assertThat(effect.shouldDrawRetainedOutput(), "should draw the retained hardware frame").isTrue()
      assertThat(effect.canDrawRetainedOutput()).isTrue()
    } finally {
      effect.detach()
    }
  }

  @Test
  @Config(sdk = [35])
  fun sourceGap_hardwareDrawAfterRetainedSoftwareDrawDrawsNothing() {
    val scope = HostLifecycleScope(ApplicationProvider.getApplicationContext())
    val effect = BlurVisualEffect()
    val configuration = BlurConfiguration(HazeBlurStyle, HazePerformanceMode.Quality)
    effect.attach(scope)
    effect.update(scope, configuration, HazeSampling.FullResolution)
    val context = CanvasSwitchContext()
    try {
      context.prepare(effect, configuration, hardware = true)
      val hardwareDelegate = effect.delegate

      context.drawRetainedSoftwareOutput(effect, configuration)
      assertThat(hardwareDelegate.canDrawRetainedOutput()).isFalse()

      assertThat(effect.shouldDrawRetainedOutput()).isTrue()
      assertThat(effect.canDrawRetainedOutput()).isTrue()
      assertThat(context.hasDrawableInput).isFalse()
      val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
      val inputChecksBeforeDraw = context.drawableInputChecks
      context.draw(effect, configuration, canvas(hardware = true, bitmap = bitmap))
      assertThat(effect.delegate).isSameInstanceAs(hardwareDelegate)
      assertThat(context.drawableInputChecks).isEqualTo(inputChecksBeforeDraw + 1)
      assertThat(bitmap.getPixel(32, 32)).isEqualTo(Color.Transparent.toArgb())
      assertThat(effect.shouldDrawRetainedOutput()).isFalse()
      assertThat(effect.canDrawRetainedOutput()).isFalse()
    } finally {
      effect.detach()
    }
  }

  @Test
  @Config(sdk = [30, 35])
  fun sourceGap_softwareOnlyDrawReportsRetainedOutput() {
    val scope = HostLifecycleScope(ApplicationProvider.getApplicationContext())
    val effect = BlurVisualEffect()
    val configuration = BlurConfiguration(HazeBlurStyle, HazePerformanceMode.Quality)
    val context = CanvasSwitchContext()
    effect.attach(scope)
    effect.update(scope, configuration, HazeSampling.FullResolution)
    try {
      context.drawRetainedSoftwareOutput(effect, configuration)

      assertThat(effect.shouldDrawRetainedOutput()).isTrue()
      assertThat(effect.canDrawRetainedOutput()).isTrue()
    } finally {
      effect.detach()
    }
  }

  @Test
  @Config(sdk = [35])
  fun sourceGap_softwareDrawAfterReattachReportsRetainedOutput() {
    val scope = HostLifecycleScope(ApplicationProvider.getApplicationContext())
    val effect = BlurVisualEffect()
    val configuration = BlurConfiguration(HazeBlurStyle, HazePerformanceMode.Quality)
    val context = CanvasSwitchContext()
    effect.attach(scope)
    effect.update(scope, configuration, HazeSampling.FullResolution)
    context.draw(effect, configuration, canvas(hardware = true))
    effect.detach()

    effect.attach(scope)
    effect.update(scope, configuration, HazeSampling.FullResolution)
    try {
      context.drawRetainedSoftwareOutput(effect, configuration)

      assertThat(effect.shouldDrawRetainedOutput()).isTrue()
      assertThat(effect.canDrawRetainedOutput()).isTrue()
    } finally {
      effect.detach()
    }
  }

  @Test
  @Config(sdk = [35])
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @OptIn(ExperimentalTestApi::class)
  fun canvasSwitch_alternatingDrawsKeepHardwareDelegateAndItsLayer() =
    runAndroidComposeUiTest<ComponentActivity> {
      lateinit var graphicsContext: GraphicsContext
      setContent { graphicsContext = LocalGraphicsContext.current }
      runOnIdle {
        val scope = HostLifecycleScope(ApplicationProvider.getApplicationContext())
        val configuration = BlurConfiguration(
          HazeBlurStyle { fallbackColorEffect(HazeColorEffect.tint(Color.Red)) },
          HazePerformanceMode.Quality,
        )
        val context = CanvasSwitchContext(graphicsContext = graphicsContext)
        val effect = BlurVisualEffect()
        effect.attach(scope)
        effect.update(scope, configuration, HazeSampling.FullResolution)
        try {
          val recording = RenderNode("Blur canvas switch")
          fun drawHardware() {
            val previousDraws = context.drawableInputChecks
            val canvas = recording.beginRecording(64, 64)
            try {
              context.draw(effect, configuration, Canvas(canvas))
            } finally {
              recording.endRecording()
            }
            assertThat(context.drawableInputChecks).isEqualTo(previousDraws + 1)
          }

          drawHardware()
          val hardwareDelegate = effect.delegate as RenderEffectBlurVisualEffectDelegate
          val hardwareLayer = checkNotNull(hardwareDelegate.scaledContentLayer)
          assertThat(hardwareLayer.renderEffect).isNotNull()
          repeat(3) {
            val software = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            context.draw(effect, configuration, Canvas(android.graphics.Canvas(software)))
            assertThat(effect.delegate).isInstanceOf<ScrimBlurVisualEffectDelegate>()
            assertThat(software.getPixel(32, 32)).isEqualTo(Color.Red.toArgb())
            assertThat(hardwareDelegate.scaledContentLayer).isSameInstanceAs(hardwareLayer)
            assertThat(hardwareLayer.isReleased, "the software draw released the hardware layer").isFalse()

            drawHardware()
            assertThat(effect.delegate).isSameInstanceAs(hardwareDelegate)
            assertThat(hardwareDelegate.scaledContentLayer).isSameInstanceAs(hardwareLayer)
            assertThat(hardwareLayer.renderEffect).isNotNull()
          }
          recording.discardDisplayList()
        } finally {
          effect.detach()
        }
      }
    }
}

private class CanvasSwitchContext(
  private val drawScope: CanvasDrawScope = CanvasDrawScope(),
  private val graphicsContext: GraphicsContext? = null,
) : HazeEffectRuntimeDrawScope, DrawScope by drawScope {
  override val modifierSize: Size = Size(64f, 64f)
  override val modifierBounds: Rect = Rect(Offset.Zero, modifierSize)
  override val sampling: HazeSampling = HazeSampling.FullResolution
  override val layerSize: Size = modifierSize
  override val layerOffset: Offset = Offset.Zero
  var drawableInputChecks = 0
    private set
  override val hasDrawableInput: Boolean
    get() {
      drawableInputChecks++
      return graphicsContext != null
    }
  override val inputSnapshot: HazeEffectInputSnapshot? = null
  override val coroutineScope: CoroutineScope = CoroutineScope(EmptyCoroutineContext)

  fun prepare(effect: BlurVisualEffect, configuration: BlurConfiguration, hardware: Boolean) {
    drawScope.draw(Density(1f), LayoutDirection.Ltr, canvas(hardware), modifierSize) {
      with(effect) { this@CanvasSwitchContext.prepareDraw(configuration) }
    }
  }

  fun drawRetainedSoftwareOutput(effect: BlurVisualEffect, configuration: BlurConfiguration): RetainedOutputDelegate {
    // Robolectric selects a scrim. Supply retained output as RenderScript would on a device.
    return drawRetainedOutput(effect, configuration, hardware = false)
  }

  fun drawRetainedOutput(
    effect: BlurVisualEffect,
    configuration: BlurConfiguration,
    hardware: Boolean,
  ): RetainedOutputDelegate {
    prepare(effect, configuration, hardware)
    val delegate = RetainedOutputDelegate()
    effect.delegate = delegate
    draw(effect, configuration, canvas(hardware))
    assertThat(delegate.canDrawRetainedOutput()).isTrue()
    return delegate
  }

  fun draw(effect: BlurVisualEffect, configuration: BlurConfiguration, canvas: Canvas) {
    drawScope.draw(
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
      canvas = canvas,
      size = modifierSize,
    ) {
      with(effect) { this@CanvasSwitchContext.prepareDraw(configuration) }
      with(effect) { this@CanvasSwitchContext.draw(configuration) }
    }
  }

  override fun requirePlatformContext(): PlatformContext =
    ApplicationProvider.getApplicationContext()

  override fun requireGraphicsContext() = checkNotNull(graphicsContext)
  override fun requireDensity(): Density = Density(1f)

  @Suppress("UNCHECKED_CAST")
  override fun <T> currentValueOf(local: CompositionLocal<T>): T = HazeBlurStyle as T
  override fun invalidateDraw() = Unit
  override fun drawInput() = Unit
  override fun DrawScope.drawInput() = drawRect(Color.Blue)
}

private class RetainedOutputDelegate : BlurVisualEffect.Delegate {
  var drawCount = 0
    private set

  override fun DrawScope.draw(context: HazeEffectRuntimeDrawScope) {
    drawCount++
  }

  override fun canDrawRetainedOutput() = drawCount > 0
}

private fun canvas(
  hardware: Boolean,
  bitmap: Bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888),
): Canvas = Canvas(
  object : android.graphics.Canvas(bitmap) {
    override fun isHardwareAccelerated() = hardware
  },
)
