// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze

import android.graphics.RuntimeShader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import assertk.assertThat
import assertk.assertions.containsExactly
import dev.chrisbanes.haze.test.RecordingRuntimeShader
import dev.chrisbanes.haze.test.RecordingRuntimeShaderRenderEffect
import org.jetbrains.skia.RuntimeEffect
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecordingRuntimeShader::class, RecordingRuntimeShaderRenderEffect::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class ShaderUniformParityAndroidHostTest {
  @Test
  fun progressiveBlurPasses_compileAndMatchUploadsInBothLoopModes() {
    val directions = listOf(false, true)
    val mask = LinearGradientShader(Offset.Zero, Offset(16f, 0f), listOf(Color.Black, Color.Transparent))
    for (repeatEdge in listOf(false, true)) {
      val passes = RecordingRuntimeShader.captureEffects {
        createProgressiveBlurRenderEffect(12f, Size(32f, 24f), Offset(2f, 3f), mask, Offset.Zero, repeatEdge)
      }

      assertThat(passes.map { it.source }).containsExactly(
        makeProgressiveBlurSksl(vertical = false, avoidLoopBreak = false),
        makeProgressiveBlurSksl(vertical = true, avoidLoopBreak = false),
      )
      for ((vertical, pass) in directions.zip(passes)) {
        for (avoidLoopBreak in listOf(false, true)) {
          pass.assertParity(
            variant = "progressive blur vertical=$vertical avoidLoopBreak=$avoidLoopBreak repeatEdge=$repeatEdge",
            source = makeProgressiveBlurSksl(vertical, avoidLoopBreak),
            compile = RuntimeEffect.Companion::makeForShader,
          )
        }
      }
    }
  }

  @Test
  fun legacyFractalNoise_compilesAndMatchesUploads() {
    // The released Android symbol is hidden from Kotlin source callers.
    val factory = Class.forName("dev.chrisbanes.haze.Shader_androidKt").getDeclaredMethod(
      "createFractalNoiseShader",
      Float::class.javaPrimitiveType,
      Float::class.javaPrimitiveType,
      Int::class.javaPrimitiveType,
      Float::class.javaPrimitiveType,
    )
    RecordingRuntimeShader.captureShader {
      factory.invoke(null, 0.45f, 0.45f, 4, 2f) as RuntimeShader
    }.assertParity("legacy fractal noise", compile = RuntimeEffect.Companion::makeForShader)
  }
}
