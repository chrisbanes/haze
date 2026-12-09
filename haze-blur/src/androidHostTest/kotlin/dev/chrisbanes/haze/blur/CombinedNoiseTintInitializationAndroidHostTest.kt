// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.blur

import android.content.Context
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.createBlurRenderEffect
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(InternalHazeApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31, 35])
class CombinedNoiseTintInitializationAndroidHostTest : ContextTest() {
  @Test
  fun combinedNoiseTint_initializesOnlyWhenSupportedAndUsed() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    context.createNoiseShader()
    if (Build.VERSION.SDK_INT < 33) {
      assertThat(CombinedNoiseTintEffect.isInitialized()).isFalse()
    }

    val input = checkNotNull(createBlurRenderEffect(1f, 1f, TileMode.Clamp))
    val combined = createCombinedNoiseTintRenderEffectOrNull(context, input, 0.1f, Color.Red)
    if (Build.VERSION.SDK_INT >= 33) {
      assertThat(combined).isNotNull()
      assertThat(CombinedNoiseTintEffect.isInitialized()).isTrue()
    } else {
      assertThat(combined).isNull()
      assertThat(CombinedNoiseTintEffect.isInitialized()).isFalse()
    }
  }
}
