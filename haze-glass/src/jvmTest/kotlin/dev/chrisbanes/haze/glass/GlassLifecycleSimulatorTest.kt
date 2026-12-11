// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.LifecycleInvariantFailure
import dev.chrisbanes.haze.test.LifecycleTestScene
import dev.chrisbanes.haze.test.LifecycleTraceFailure
import dev.chrisbanes.haze.test.seededLifecycleTraces
import dev.chrisbanes.haze.test.testGraphicsContext
import dev.chrisbanes.haze.test.verifyLifecycleInvariant
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class GlassLifecycleSimulatorTest {
  @Test
  fun seededInteractions_preserveGlassMembershipAndResetPressOnDetach() = runTest {
    seededLifecycleTraces(Operation.entries, firstSeed = 3029, defaultSeedCount = 24) { replay(it) }
  }

  private fun TestScope.replay(operations: List<Operation>): LifecycleTraceFailure? {
    var model = Model()
    val tree = Tree()
    var step = -1
    return try {
      LifecycleTestScene(coroutineContext) { tree.Content() }.use { scene ->
        fun settle() {
          repeat(3) {
            testScheduler.runCurrent()
            scene.frame()
          }
          testScheduler.runCurrent()
        }
        settle()
        tree.verify(model)
        for (operation in operations) {
          step++
          val previous = model
          model = model.after(operation)
          tree.apply(operation, previous, model)
          val trimmed = if (operation == Operation.TrimMemory) tree.trimMemory() else emptyMap()
          if (model != previous || operation == Operation.TrimMemory) settle()
          tree.verifyTrimRecovery(trimmed)
          tree.verify(model)
        }
      }
      verifyLifecycleInvariant("Glass tree releases source captures") {
        assertThat(tree.graphics.releasedLayers.toSet()).isEqualTo(tree.graphics.createdLayers.toSet())
      }
      null
    } catch (error: LifecycleInvariantFailure) {
      LifecycleTraceFailure(step, error.message.orEmpty(), checkNotNull(error.cause))
    }
  }

  private class Tree {
    private val owner = object : LifecycleOwner {
      override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
        currentState = Lifecycle.State.STARTED
      }
    }
    val graphics = testGraphicsContext()
    private val haze = HazeState()
    private val input = HazeInput.Sources(haze)
    private val interactions = MutableInteractionSource()
    private val press = PressInteraction.Press(Offset(8f, 8f))
    private val style = GlassStyle {
      pressed { animate(snap(), snap()) { lightingIntensity(1f) } }
    }
    private var model by mutableStateOf(Model())
    private val renderers = arrayOfNulls<GlassRuntimeEffect>(2)
    private val factories = List(renderers.size) { index ->
      HazeEffectFactory {
        GlassHazeEffectFactory.createRenderer().also { renderers[index] = it as GlassRuntimeEffect }
      }
    }

    @Composable
    fun Content() {
      CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalGraphicsContext provides graphics) {
        Box(Modifier.size(72.dp)) {
          Box(Modifier.size(72.dp).hazeSource(haze).background(Color.Blue))
          Box(Modifier.size(72.dp).hazeGlassContainer(mergeDistance = 0.dp)) {
            Member(0, x = 8, group = "pair")
            if (model.mount != Mount.Detached) {
              ReusableContentHost(model.mount == Mount.Active) {
                Member(1, x = model.x, group = if (model.grouped) "pair" else null)
              }
            }
          }
        }
      }
    }

    @Composable
    private fun Member(index: Int, x: Int, group: String?) {
      Box(
        Modifier.offset(x.dp, 12.dp).size(16.dp).hazeGlass(
          factory = factories[index],
          input = input,
          style = style,
          performanceMode = null,
          expandLayerBounds = false,
          interactionSource = if (index == 1) interactions else null,
          interactionReducedMotionPolicy = GlassReducedMotionPolicy.Full,
          memberTransition = GlassMemberTransition.None,
          groupKey = group,
        ),
      )
    }

    fun apply(operation: Operation, previous: Model, next: Model) {
      model = next
      if (next.pressed && !previous.pressed) {
        interactions.tryEmit(press)
      } else if (previous.pressed && next.mount == Mount.Active) {
        when (operation) {
          Operation.Release -> interactions.tryEmit(PressInteraction.Release(press))
          Operation.Cancel -> interactions.tryEmit(PressInteraction.Cancel(press))
          else -> Unit
        }
      }
    }

    private fun container() = checkNotNull(renderers[0]?.memberBindingForTest?.node?.container)

    fun trimMemory(): Map<GlassRuntimeEffect, GraphicsLayer> {
      val configured = container().renderer.runtimeSurfaces
      val runtimes = configured + renderers.filterNotNull()
      val sourceLayers = runtimes.mapNotNull { runtime ->
        (runtime.delegate as? RetainedStageGlassDelegate)?.layers?.source?.let { runtime to it }
      }.toMap()
      owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
      verifyLifecycleInvariant("Glass lifecycle stop releases retained runtime source layers") {
        assertThat(sourceLayers.values.all { it.isReleased }).isTrue()
      }
      owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
      // A member can still have a cached local layer after the group takes over its draw.
      return sourceLayers.filterKeys { it in configured }
    }

    fun verifyTrimRecovery(trimmed: Map<GlassRuntimeEffect, GraphicsLayer>) {
      verifyLifecycleInvariant("Glass redraw rebuilds trimmed runtime source layers") {
        for ((runtime, previous) in trimmed) {
          val restored = (runtime.delegate as? RetainedStageGlassDelegate)?.layers?.source
          assertThat(restored != null && restored !== previous && !restored.isReleased).isTrue()
        }
      }
    }

    fun verify(expected: Model) {
      val liveMembers = container().model.surfaces.flatMap { it.groups }
      val active = expected.mount == Mount.Active
      val expectedGroups = when {
        !active -> listOf(1)
        expected.grouped -> listOf(2)
        else -> listOf(1, 1)
      }
      verifyLifecycleInvariant("Glass groups contain precisely the mounted members") {
        assertThat(liveMembers.map { it.size }.sorted()).isEqualTo(expectedGroups)
      }
      verifyLifecycleInvariant("Glass renderer owns the current press only while attached") {
        val second = renderers[1]
        assertThat(second?.attachedContextForTest != null).isEqualTo(active)
        val intensity = second?.interactionRenderState(Size(16f, 16f))?.lightingIntensity ?: 0f
        assertThat(intensity).isEqualTo(if (expected.pressed) 1f else 0f)
      }
      verifyLifecycleInvariant("Glass source keeps one live capture across group changes") {
        assertThat((graphics.createdLayers.toSet() - graphics.releasedLayers.toSet()).size).isEqualTo(1)
      }
    }
  }

  private enum class Mount { Active, Deactivated, Detached }
  private enum class Operation { Press, Release, Cancel, ToggleGroup, Move, Attach, Detach, Deactivate, Reactivate, TrimMemory }

  private data class Model(
    val mount: Mount = Mount.Active,
    val grouped: Boolean = false,
    val pressed: Boolean = false,
    val x: Int = 32,
  ) {
    fun after(operation: Operation): Model = when (operation) {
      Operation.Press -> if (mount == Mount.Active) copy(pressed = true) else this
      Operation.Release, Operation.Cancel -> copy(pressed = false)
      Operation.ToggleGroup -> copy(grouped = !grouped)
      Operation.Move -> copy(x = if (x == 32) 40 else 32)
      Operation.Attach -> if (mount == Mount.Detached) copy(mount = Mount.Active) else this
      Operation.Detach -> copy(mount = Mount.Detached, pressed = false)
      Operation.Deactivate -> if (mount == Mount.Active) copy(mount = Mount.Deactivated, pressed = false) else this
      Operation.Reactivate -> if (mount == Mount.Deactivated) copy(mount = Mount.Active) else this
      Operation.TrimMemory -> this
    }
  }
}
