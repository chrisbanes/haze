// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.blur

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import assertk.assertThat
import assertk.assertions.isEqualTo
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeEffectRendererRetainedOutput
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.TrimMemoryLevel
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.test.verifyHazeFactoryContract
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class BlurFactoryContractTest {
  @Test
  fun blurFactory_obeysTheSharedRendererContract() = runTest {
    val owner = object : LifecycleOwner {
      override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }
    verifyHazeFactoryContract(
      coroutineContext = coroutineContext,
      dispatchPendingWork = testScheduler::runCurrent,
      provideLocals = { CompositionLocalProvider(LocalLifecycleOwner provides owner, content = it) },
      recordFactory = { record -> HazeEffectFactory { HazeBlurFactory.createRenderer().also(record) } },
      effect = { factory, opacity ->
        Modifier.hazeEffect(
          factory = factory,
          input = HazeInput.Content,
          style = BlurConfiguration(
            HazeBlurStyle {
              alpha(opacity)
              blurRadius(4.dp)
              colorEffects(listOf(HazeColorEffect.tint(Color.Red)))
            },
            performanceMode = null,
          ),
        )
      },
      trimLevels = TrimMemoryLevel.entries,
      trimLevelsThatReleaseOutput = setOf(TrimMemoryLevel.MODERATE, TrimMemoryLevel.COMPLETE),
      trim = { renderer, level -> renderer.onTrimMemory(level) },
      hasRetainedOutput = { (it as HazeEffectRendererRetainedOutput).canDrawRetainedOutput() },
      expectEqual = { name, actual, expected -> assertThat(actual, name).isEqualTo(expected) },
    )
  }
}
