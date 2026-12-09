// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.blur

import android.content.Context
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.layout.ScaleFactor
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isNotNull
import dev.chrisbanes.haze.test.RecordingRuntimeShader
import dev.chrisbanes.haze.test.RecordingRuntimeShaderRenderEffect
import kotlin.test.Test
import org.jetbrains.skia.RuntimeEffect
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecordingRuntimeShader::class, RecordingRuntimeShaderRenderEffect::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class BlurShaderUniformParityAndroidHostTest {
  @Test
  fun combinedNoiseTint_compilesAndMatchesUploads() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val effects = RecordingRuntimeShader.captureEffects {
      val input = RenderEffect.createOffsetEffect(0f, 0f)
      assertThat(createCombinedNoiseTintRenderEffectOrNull(context, input, 0.5f, Color.Red)).isNotNull()
    }
    effects.single().assertParity("combined noise and tint", compile = RuntimeEffect.Companion::makeForShader)
  }

  @Test
  fun scaledCustomBrush_compilesAndMatchesUploads() {
    val brush = object : ShaderBrush() {
      override fun createShader(size: Size): Shader =
        LinearGradientShader(Offset.Zero, Offset(size.width, 0f), listOf(Color.Black, Color.Transparent))
    }

    RecordingRuntimeShader.captureShader {
      brush.createScaledShader(Size(32f, 24f), ScaleFactor(0.5f, 0.75f), Offset(2f, 3f)) as RuntimeShader
    }.assertParity("scaled custom brush", compile = RuntimeEffect.Companion::makeForShader)
  }
}
