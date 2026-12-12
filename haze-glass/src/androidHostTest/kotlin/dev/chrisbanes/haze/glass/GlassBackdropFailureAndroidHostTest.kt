// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawContext
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.AndroidComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectDrawScope
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeEffectRenderer
import dev.chrisbanes.haze.HazeEffectRendererDrawHooks
import dev.chrisbanes.haze.HazeEffectRendererLifecycle
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.HazeFeatureFlags
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.RuntimeShaderRenderEffectException
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.ContextTest
import dev.chrisbanes.haze.test.CountingGraphicsContext
import kotlin.test.Test
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [37])
class GlassBackdropFailureAndroidHostTest : ContextTest() {
  @Test
  fun nativeBackdrop_shaderFailureSwitchesToSourceGlass() = assertNativeFailure(HazeState())

  @Test
  fun nativeBackdrop_shaderFailureWithoutFallbackDrawsContent() = assertNativeFailure(null)

  @Test
  fun nativeBackdrop_lightingWithoutPatchDrawsGlassTint() = runAndroidComposeUiTest<ComponentActivity> {
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val style = GlassStyle.regular.then {
        shape(RoundedCornerShape(12.dp))
        optics(GlassOptics(blurRadius = OpticalSizeValue.Fixed(0.dp)))
        tint(Color.Green.copy(alpha = 0.25f))
        pressed { lightingIntensity(1f) }
        interactionLightRadiusFraction(0f)
      }
      setContent {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          Box(Modifier.fillMaxSize().background(Color.Red))
          Box(Modifier.size(120.dp).hazeGlass(input = HazeInput.Backdrop(), style = style))
        }
      }

      assertThat(captureCenter().green).isGreaterThan(0.15f)
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun prepareBackdrop_lightingWithoutPatchRendersBaseGlassAndReusesLayers() {
    testBackdropPreparation { delegate, context, graphics ->
      val opticalEffect = with(delegate) { prepareBackdrop(context) }
      assertThat(opticalEffect).isNotNull()
      assertThat(delegate.layers.interactionLighting).isNull()
      assertThat(graphics.createdLayers.size).isEqualTo(1)
      val rim = graphics.createdLayers.single()
      assertThat(rim.isReleased).isFalse()

      val nextOpticalEffect = with(delegate) { prepareBackdrop(context) }
      assertThat(nextOpticalEffect).isSameInstanceAs(opticalEffect)
      assertThat(graphics.createdLayers.size).isEqualTo(1)
      assertThat(rim.isReleased).isFalse()
      assertThat(delegate.rimRecordCount).isEqualTo(1)
    }
  }

  @Test
  fun prepareBackdrop_rimRecordingFailureReleasesForegroundLayers() {
    testBackdropPreparation { delegate, context, graphics ->
      val failure = IllegalStateException("Injected rim recording failure")
      val drawScope = object : DrawScope by this {
        override val drawContext: DrawContext get() = throw failure
      }
      val result = runCatching { with(delegate) { drawScope.prepareBackdrop(context) } }

      assertThat(result.exceptionOrNull()).isSameInstanceAs(failure)
      assertThat(graphics.createdLayers.size).isEqualTo(1)
      assertThat(delegate.layers.isEmpty).isTrue()
      graphics.createdLayers.forEach { assertThat(it.isReleased).isTrue() }
    }
  }

  private fun assertNativeFailure(fallback: HazeState?) = runAndroidComposeUiTest<ComponentActivity> {
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      var rejectShader = false
      var rejectionCount = 0
      val effect = GlassRuntimeEffect().apply {
        runtimeEffectFactory = GlassRuntimeEffectFactory { create ->
          if (rejectShader) {
            rejectionCount++
            throw RuntimeShaderRenderEffectException(IllegalStateException("Injected shader failure"))
          }
          create()
        }
      }
      val factory = HazeEffectFactory<GlassNodeConfiguration> { effect }
      val style = mutableStateOf(
        GlassStyle.regular.then {
          shape(RoundedCornerShape(12.dp))
          optics(GlassOptics(blurRadius = OpticalSizeValue.Fixed(0.dp)))
          tint(Color.Green.copy(alpha = 0.25f))
          fallbackColor(Color.Blue)
        },
      )
      setContent {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          val source = fallback?.let { Modifier.hazeSource(it) } ?: Modifier
          Box(source.fillMaxSize().background(Color.Red))
          Box(
            Modifier.size(120.dp).hazeEffect(
              factory = factory,
              input = HazeInput.Backdrop(fallback),
              style = GlassNodeConfiguration(style.value, interactionSource = null),
              expandLayerBounds = true,
            ),
          )
        }
      }

      val nativePixel = captureCenter()
      assertThat(nativePixel.green).isGreaterThan(0.15f)
      val nativeDelegate = effect.delegate
      assertThat(nativeDelegate).isInstanceOf<FusedGlassDelegate>()
      assertThat(effect.lastDrawDelegateForTest).isNull()
      runOnIdle {
        rejectShader = true
        style.value = style.value.then { shape(ContinuousRoundedCornerShape(12.dp)) }
      }
      captureCenter()

      repeat(2) {
        runOnIdle { checkNotNull(effect.attachedContextForTest).invalidateDraw() }
        val pixel = captureCenter()
        assertThat(rejectionCount).isEqualTo(1)
        if (fallback != null) {
          assertThat(effect.lastDrawDelegateForTest).isNotNull().isInstanceOf<FallbackGlassDelegate>()
          assertThat(pixel.blue).isGreaterThan(0.5f)
        } else {
          assertThat(effect.lastDrawDelegateForTest).isNull()
          assertThat(effect.delegate).isSameInstanceAs(nativeDelegate)
          assertThat(pixel.toArgb()).isEqualTo(Color.Red.toArgb())
        }
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  private fun testBackdropPreparation(
    test: DrawScope.(FusedGlassDelegate, HazeEffectRuntimeDrawScope, CountingGraphicsContext) -> Unit,
  ) = runAndroidComposeUiTest<ComponentActivity> {
    val effect = GlassRuntimeEffect()
    val style = GlassStyle.regular.then {
      specularIntensity(1f)
      pressed { lightingIntensity(1f) }
      interactionLightRadiusFraction(0f)
    }
    lateinit var scope: HazeEffectRuntimeDrawScope
    val factory = HazeEffectFactory {
      object :
        HazeEffectRenderer<GlassNodeConfiguration> by effect,
        HazeEffectRendererLifecycle<GlassNodeConfiguration> by effect,
        HazeEffectRendererDrawHooks<GlassNodeConfiguration> by effect {
        override fun HazeEffectRuntimeDrawScope.prepareDraw(style: GlassNodeConfiguration) {
          scope = this
        }

        override fun HazeEffectDrawScope.draw(style: GlassNodeConfiguration) = Unit
      }
    }
    setContent {
      Box(
        Modifier.size(120.dp).hazeEffect(
          factory = factory,
          input = HazeInput.Content,
          style = GlassNodeConfiguration(style, interactionSource = null),
          expandLayerBounds = true,
        ),
      )
    }
    captureCenter()

    runOnIdle {
      val graphics = CountingGraphicsContext(scope.requireGraphicsContext())
      val context = object : HazeEffectRuntimeDrawScope by scope {
        override fun requireGraphicsContext(): GraphicsContext = graphics
      }
      val delegate = FusedGlassDelegate(effect)
      try {
        effect.prepareRenderBudget(context, runtimeShaderSupported = true, backdrop = true)
        CanvasDrawScope().draw(context.requireDensity(), context.layoutDirection, Canvas(ImageBitmap(1, 1)), context.modifierSize) {
          test(delegate, context, graphics)
        }
      } finally {
        delegate.release()
      }
    }
  }

  private fun AndroidComposeUiTest<ComponentActivity>.captureCenter(): Color = runOnIdle {
    val window = checkNotNull(activity).window
    val view = window.decorView
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    try {
      var result = -1
      PixelCopy.request(window, bitmap, { result = it }, Handler(Looper.getMainLooper()))
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertThat(result).isEqualTo(PixelCopy.SUCCESS)
      Color(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
    } finally {
      bitmap.recycle()
    }
  }
}
