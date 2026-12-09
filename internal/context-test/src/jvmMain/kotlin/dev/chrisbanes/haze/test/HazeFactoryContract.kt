// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.coroutines.CoroutineContext

/** Runs the same mounted renderer contract in modules that each own a different factory type. */
fun <Factory, Renderer : Any, TrimLevel> verifyHazeFactoryContract(
  coroutineContext: CoroutineContext,
  dispatchPendingWork: () -> Unit,
  provideLocals: @Composable (@Composable () -> Unit) -> Unit,
  recordFactory: ((Renderer) -> Unit) -> Factory,
  effect: (Factory, Float) -> Modifier,
  trimLevels: List<TrimLevel>,
  trimLevelsThatReleaseOutput: Set<TrimLevel>,
  trim: (Renderer, TrimLevel) -> Unit,
  hasRetainedOutput: (Renderer) -> Boolean,
  expectEqual: (String, actual: Any?, expected: Any?) -> Unit,
) {
  val renderers = mutableListOf<Renderer>()
  val factory = recordFactory { renderers += it }
  var mounted by mutableStateOf(true)
  var firstEnabled by mutableStateOf(true)
  LifecycleTestScene(coroutineContext) {
    provideLocals {
      ReusableContentHost(mounted) {
        // A cached display list makes a new frame insufficient to trigger an effect draw.
        Row(Modifier.graphicsLayer()) {
          Box(Modifier.size(32.dp).then(effect(factory, if (firstEnabled) 1f else 0f)).background(Color.Blue))
          Box(Modifier.size(32.dp).then(effect(factory, if (firstEnabled) 0f else 1f)).background(Color.Blue))
        }
      }
    }
  }.use { scene ->
    fun pixels(): List<Int> {
      dispatchPendingWork()
      scene.frame()
      dispatchPendingWork()
      return scene.pixels(listOf(IntOffset(16, 16), IntOffset(48, 16)))
    }

    val initial = pixels()
    expectEqual("shared factory creates two node-owned renderers", renderers.toSet().size, 2)
    expectEqual("zero alpha draws the original content", initial[1], Color.Blue.toArgb())
    expectEqual("an initially gated renderer produces no retained output", hasRetainedOutput(renderers[1]), false)
    expectEqual("enabled effect changes the original content", initial[0] != initial[1], true)

    firstEnabled = false
    val swapped = pixels()
    expectEqual("updating each renderer swaps the enabled and gated output", swapped, initial.reversed())
    expectEqual("style updates reuse both renderers", renderers.size, 2)
    val enabledRenderer = renderers[1]
    expectEqual("the enabled renderer produces retained output", hasRetainedOutput(enabledRenderer), true)

    for (level in trimLevels) {
      renderers.forEach { trim(it, level) }
      expectEqual("retained output immediately after $level", hasRetainedOutput(enabledRenderer), level !in trimLevelsThatReleaseOutput)
      val afterFirstTrim = renderers.map(hasRetainedOutput)
      renderers.forEach { trim(it, level) }
      expectEqual("trimming twice at $level is idempotent", renderers.map(hasRetainedOutput), afterFirstTrim)
      expectEqual("effect recovers on the next draw after $level", pixels(), swapped)
      expectEqual("the next draw restores retained output after $level", hasRetainedOutput(enabledRenderer), true)
    }

    mounted = false
    expectEqual("deactivated nodes draw nothing", pixels(), listOf(0, 0))
    expectEqual("detach releases the original renderers' output", renderers.any(hasRetainedOutput), false)

    mounted = true
    expectEqual("reattach renders the current style again", pixels(), swapped)
    expectEqual("reattachment gives both nodes fresh renderers", renderers.toSet().size, 4)

    mounted = false
    pixels()
    expectEqual("final disposal releases every renderer's output", renderers.any(hasRetainedOutput), false)
  }
}
