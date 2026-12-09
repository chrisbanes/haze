// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import dev.chrisbanes.haze.test.verifyHazeFactoryContract
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class CustomFactoryContractTest {
  @Test
  fun customFactory_obeysTheSharedRendererContractAndReceivesOrderedHooks() = runTest {
    val owner = object : LifecycleOwner {
      override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }
    val renderers = mutableListOf<Renderer>()
    val customFactory = HazeEffectFactory<Float> { Renderer().also(renderers::add) }
    verifyHazeFactoryContract(
      coroutineContext = coroutineContext,
      dispatchPendingWork = testScheduler::runCurrent,
      provideLocals = { CompositionLocalProvider(LocalLifecycleOwner provides owner, content = it) },
      recordFactory = { record -> HazeEffectFactory { (customFactory.createRenderer() as Renderer).also(record) } },
      effect = { factory, opacity -> Modifier.hazeEffect(factory, HazeInput.Content, opacity) },
      trimLevels = TrimMemoryLevel.entries,
      trimLevelsThatReleaseOutput = TrimMemoryLevel.entries.toSet(),
      trim = Renderer::onTrimMemory,
      hasRetainedOutput = Renderer::retained,
      expectEqual = { name, actual, expected -> assertThat(actual, name).isEqualTo(expected) },
    )

    val drawHooks = listOf("prepare", "draw", "foreground")
    for ((index, renderer) in renderers.withIndex()) {
      assertThat(renderer.events.take(2)).containsExactly("attach", "update")
      assertThat(renderer.events.takeLast(2)).containsExactly("detach", "dispose")
      val wasEnabled = index != 2
      assertThat(renderer.events.filter { it in drawHooks }.chunked(3).distinct())
        .isEqualTo(if (wasEnabled) listOf(drawHooks) else emptyList())
      assertThat(renderer.drawingOpacity.distinct()).isEqualTo(if (wasEnabled) listOf(1f) else emptyList())
    }
    val expectedTrims = TrimMemoryLevel.entries.flatMap { listOf(it, it) }
    assertThat(renderers.take(2).map { it.trimLevels }).containsExactly(expectedTrims, expectedTrims)
  }

  private class Renderer :
    HazeEffectRenderer<Float>,
    HazeEffectRendererLifecycle<Float>,
    HazeEffectRendererDrawHooks<Float> {
    val events = mutableListOf<String>()
    val drawingOpacity = mutableListOf<Float>()
    val trimLevels = mutableListOf<TrimMemoryLevel>()
    private var lifecycleScope: HazeEffectLifecycleScope? = null
    var retained = false
      private set

    override fun attach(scope: HazeEffectLifecycleScope) {
      lifecycleScope = scope
      events += "attach"
    }

    override fun update(scope: HazeEffectLifecycleScope, style: Float, sampling: HazeSampling) {
      events += "update"
    }

    override fun shouldPrepareDraw(style: Float): Boolean = style != 0f

    override fun HazeEffectRuntimeDrawScope.prepareDraw(style: Float) {
      events += "prepare"
      drawingOpacity += style
    }

    override fun HazeEffectDrawScope.draw(style: Float) {
      events += "draw"
      drawingOpacity += style
      retained = true
      drawRect(Color.Red)
    }

    override fun HazeEffectRuntimeDrawScope.drawForeground(style: Float) {
      events += "foreground"
      drawingOpacity += style
    }

    override fun onTrimMemory(level: TrimMemoryLevel) {
      trimLevels += level
      retained = false
      lifecycleScope?.invalidateDraw()
    }

    override fun detach() {
      events += "detach"
      retained = false
      lifecycleScope = null
    }

    override fun dispose() {
      events += "dispose"
    }
  }
}
