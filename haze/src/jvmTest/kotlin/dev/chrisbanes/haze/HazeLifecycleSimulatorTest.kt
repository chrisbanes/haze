// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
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
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter

@OptIn(ExperimentalCoroutinesApi::class)
class HazeLifecycleSimulatorTest {
  @Test
  fun seededOperations_conserveCaptureDemandAndReleaseLayers() = runTest {
    val originalFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    try {
      seededLifecycleTraces(Operation.entries, firstSeed = 2029) { replay(it) }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = originalFlag
    }
  }

  private fun TestScope.replay(operations: List<Operation>): LifecycleTraceFailure? {
    var model = Model()
    HazeFeatureFlags.isPlatformBackdropEnabled = model.platformEnabled
    val tree = Tree(model)
    val scene = LifecycleTestScene(coroutineContext) { tree.Content() }
    var freshTree by mutableStateOf<Tree?>(null)
    val freshScene = LifecycleTestScene(coroutineContext) {
      freshTree?.let { fresh -> key(fresh) { fresh.Content() } }
    }
    var step = -1
    var failure: LifecycleTraceFailure? = null
    try {
      settle(scene)
      tree.verify(model)
      for (operation in operations) {
        step++
        val before = model
        model = model.after(operation)
        HazeFeatureFlags.isPlatformBackdropEnabled = model.platformEnabled
        tree.apply(operation, model)
        val trimmed = if (operation == Operation.TrimMemory) tree.trimMemory() else emptyList()
        val nativeChecks = tree.nativeChecks

        // The failed frame runs before the post-draw coroutine has registered the source demand.
        testScheduler.runCurrent()
        scene.frame()
        if (model.failOnThisFrame) {
          verifyLifecycleInvariant("fallback demand during draw") {
            assertThat(tree.demandAtFailure).isEqualTo(0)
          }
          testScheduler.runCurrent()
          scene.frame()
          verifyLifecycleInvariant("fallback demand on the next frame") {
            assertThat(tree.consumerCount).isEqualTo(model.demand)
          }
        }
        settle(scene)
        verifyLifecycleInvariant("lifecycle trim restores renderer output") {
          assertThat(trimmed.all { it.canDrawRetainedOutput() }).isTrue()
        }
        if (before.stickyFallback && model.stickyFallback && !model.reattached) {
          verifyLifecycleInvariant("sticky fallback avoids probing the native backend") {
            assertThat(tree.nativeChecks).isEqualTo(nativeChecks)
          }
        }
        tree.verify(model)
        val fresh = Tree(model)
        freshTree = fresh
        // Use the same effective backend as the existing attachment, including a sticky fallback.
        HazeFeatureFlags.isPlatformBackdropEnabled = !model.stickyFallback
        settle(freshScene)
        HazeFeatureFlags.isPlatformBackdropEnabled = model.platformEnabled
        fresh.verify(model)
        verifyLifecycleInvariant("convergence with a fresh tree") {
          assertThat(tree.observation()).isEqualTo(fresh.observation())
        }
        freshTree = null
        settle(freshScene)
        fresh.verifyReleased()
      }
    } catch (error: LifecycleInvariantFailure) {
      failure = LifecycleTraceFailure(step, error.message.orEmpty(), checkNotNull(error.cause))
    } finally {
      scene.close()
      freshScene.close()
      testScheduler.runCurrent()
    }
    if (failure != null) return failure
    return try {
      tree.verifyReleased()
      null
    } catch (error: LifecycleInvariantFailure) {
      LifecycleTraceFailure(step, error.message.orEmpty(), checkNotNull(error.cause))
    }
  }

  private fun TestScope.settle(scene: LifecycleTestScene) {
    repeat(3) {
      testScheduler.runCurrent()
      scene.frame()
    }
    testScheduler.runCurrent()
  }

  private class Tree(initial: Model) {
    private val haze = HazeState()
    private val sourceInput = HazeInput.Sources(haze, retention = HazeSourceRetention.ClearWhenUnavailable)
    private val backdropInput = HazeInput.Backdrop(sourceInput)
    private val graphics = testGraphicsContext()
    private val scroll = ScrollState(initial.scroll)
    private val owner = object : LifecycleOwner {
      override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
        currentState = Lifecycle.State.STARTED
      }
    }

    private var model by mutableStateOf(initial)
    private val effects = arrayOfNulls<HazeEffectNode>(2)
    private val attachedEffects get() = effects.filterNotNull().filter { it.isAttached }
    val consumerCount get() = haze.areas.sumOf { it.captureConsumerCount }
    private val observedAreas = mutableSetOf<HazeArea>()
    private val observedContentLayers = mutableSetOf<GraphicsLayer>()
    var nativeChecks = 0
      private set
    var demandAtFailure: Int? = null
      private set
    private var failedInDraw = false

    private val backend = object : HazeBackdropRenderer {
      override fun isSupported(canvas: Canvas): Boolean {
        nativeChecks++
        return true
      }

      override fun configure(bounds: Rect, clip: Rect?, effect: PlatformRenderEffect, alpha: Float): Boolean = true

      override fun draw(canvas: Canvas): Boolean {
        if (!model.nativeHealthy) failedInDraw = true
        return model.nativeHealthy
      }

      override fun release() = Unit
    }

    @Composable
    fun Content() {
      CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalGraphicsContext provides graphics) {
        Box(
          Modifier.size(72.dp).drawWithContent {
            failedInDraw = false
            drawContent()
            if (failedInDraw) demandAtFailure = consumerCount
          },
        ) {
          Box(Modifier.size(64.dp, 48.dp).verticalScroll(scroll)) {
            Box(
              Modifier.size(64.dp, 72.dp)
                .then(if (model.sourceAttached) Modifier.hazeSource(haze) else Modifier)
                .background(Color.Red),
            )
          }
          if (model.mount != Mount.Detached) {
            ReusableContentHost(model.mount == Mount.Active) {
              val input = when (model.input) {
                Input.Content -> HazeInput.Content
                Input.Sources -> sourceInput
                Input.Backdrop -> backdropInput
              }
              repeat(effects.size) { index ->
                Box(
                  Modifier.offset((model.x + index * 28).dp, 12.dp).size(model.size.dp)
                    .then(EffectElement(input, { backend }))
                    .captureEffectNode { effects[index] = it }
                    .background(Color.Blue),
                )
              }
            }
          }
        }
      }
    }

    fun apply(operation: Operation, next: Model) {
      demandAtFailure = null
      if (operation == Operation.Scroll) scroll.dispatchRawDelta((next.scroll - model.scroll).toFloat())
      model = next
      if (operation == Operation.ToggleNativeHealth) {
        attachedEffects.forEach { it.invalidateVisualEffectDraw() }
      }
    }

    fun trimMemory(): List<Renderer> {
      val renderers = attachedEffects.map { it.typedEffectRenderer as Renderer }
      val trimCounts = renderers.map { it.trimCount }
      val retained = renderers.mapNotNull { renderer -> renderer.output?.let { renderer to it } }
      owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
      verifyLifecycleInvariant("lifecycle stop trims each attached renderer and releases its output") {
        assertThat(renderers.map { it.trimCount }).isEqualTo(trimCounts.map { it + 1 })
        assertThat(retained.all { (_, layer) -> layer.isReleased }).isTrue()
      }
      verifyLifecycleInvariant("lifecycle trim preserves source demand and the selected backdrop backend") {
        assertThat(haze.hasSourceDemand).isEqualTo(model.demandsSource)
        if (model.input == Input.Backdrop) {
          assertThat(attachedEffects.all { it.surfaceRelocation.nativeEligible() == !model.stickyFallback }).isTrue()
        }
      }
      owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
      return retained.map { it.first }
    }

    fun verify(expected: Model) {
      val area = haze.areas.singleOrNull()
      area?.let(observedAreas::add)
      val activeEffects = attachedEffects
      val contentLayers = if (expected.input == Input.Content) {
        activeEffects.mapNotNull { it.areas.singleOrNull()?.contentLayer }.toSet()
      } else {
        emptySet()
      }
      observedContentLayers += contentLayers
      verifyLifecycleInvariant("mounted source and effect") {
        assertThat(haze.areas.size).isEqualTo(if (expected.sourceAttached) 1 else 0)
        assertThat(activeEffects.size).isEqualTo(if (expected.mount == Mount.Active) effects.size else 0)
      }
      verifyLifecycleInvariant("shared factory creates one renderer per node") {
        assertThat(activeEffects.mapNotNull { it.typedEffectRenderer }.distinct().size).isEqualTo(activeEffects.size)
      }
      verifyLifecycleInvariant("exact capture consumer count") {
        assertThat(haze.hasSourceDemand).isEqualTo(expected.demandsSource)
        for (record in observedAreas) {
          assertThat(record.captureConsumerCount).isEqualTo(if (record === area) expected.demand else 0)
        }
      }
      verifyLifecycleInvariant("source layer at zero demand") {
        observedAreas.filter { it.captureConsumerCount == 0 }.forEach { assertThat(it.contentLayer).isNull() }
        assertThat(area?.contentLayer != null).isEqualTo(expected.demand > 0)
      }
      verifyLifecycleInvariant("live layers match the current owners") {
        val live = graphics.createdLayers.toSet() - graphics.releasedLayers.toSet()
        assertThat(live).isEqualTo(setOfNotNull(area?.contentLayer))
        assertThat(observedContentLayers.filterNot { it.isReleased }.toSet()).isEqualTo(contentLayers)
      }
      if (expected.mount == Mount.Active && expected.input == Input.Backdrop) {
        verifyLifecycleInvariant("backdrop selection") {
          assertThat(activeEffects.all { it.surfaceRelocation.nativeEligible() == !expected.stickyFallback }).isTrue()
        }
      }
    }

    fun verifyReleased() {
      verifyLifecycleInvariant("layers released at tree disposal") {
        assertThat(graphics.releasedLayers.toSet()).isEqualTo(graphics.createdLayers.toSet())
        assertThat(observedContentLayers.filterNot { it.isReleased }).isEmpty()
      }
    }

    fun observation() = Observation(
      sourcePosition = haze.areas.singleOrNull()?.coordinates?.localPosition,
      sourceLayerSize = haze.areas.singleOrNull()?.contentLayer?.size,
      demand = consumerCount,
      effects = attachedEffects.map {
        EffectObservation(it.position, it.size, it.layerSize, it.layerOffset, it.hasDrawableInput())
      },
    )
  }

  private data class Observation(
    val sourcePosition: Offset?,
    val sourceLayerSize: IntSize?,
    val demand: Int,
    val effects: List<EffectObservation>,
  )

  private data class EffectObservation(
    val position: Offset,
    val size: Size,
    val layerSize: Size,
    val layerOffset: Offset,
    val hasDrawableInput: Boolean,
  )

  private data class EffectElement(
    val input: HazeInput,
    val backend: () -> HazeBackdropRenderer,
  ) : ModifierNodeElement<HazeEffectNode>() {
    override fun create() = HazeEffectNode(backend).also(::update)

    override fun update(node: HazeEffectNode) {
      node.explicitInput = input
      node.updateTypedEffect(Factory, Unit, HazeSampling.Default)
      node.update()
    }
  }

  private object Factory : HazeEffectFactory<Unit> {
    override fun createRenderer(): HazeEffectRenderer<Unit> = Renderer()
  }

  private class Renderer :
    HazeEffectRenderer<Unit>,
    HazeEffectRendererBackdrop<Unit>,
    HazeEffectRendererDrawHooks<Unit>,
    HazeEffectRendererLifecycle<Unit>,
    HazeEffectRendererRetainedOutput {
    private var lifecycleScope: HazeEffectLifecycleScope? = null
    var output: GraphicsLayer? = null
      private set
    var trimCount = 0
      private set

    override fun attach(scope: HazeEffectLifecycleScope) {
      lifecycleScope = scope
    }

    override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()

    override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop =
      HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP))

    override fun HazeEffectRuntimeDrawScope.drawForeground(style: Unit) {
      val layer = output ?: requireGraphicsContext().createGraphicsLayer().also { created ->
        created.record(size = IntSize(1, 1)) { drawRect(Color.Green) }
        output = created
      }
      drawLayer(layer)
    }

    override fun canDrawRetainedOutput(): Boolean = output?.isReleased == false

    override fun clearRetainedOutput() {
      output?.let { checkNotNull(lifecycleScope).requireGraphicsContext().releaseGraphicsLayer(it) }
      output = null
    }

    override fun onTrimMemory(level: TrimMemoryLevel) {
      if (level == TrimMemoryLevel.MODERATE) trimCount++
      clearRetainedOutput()
      lifecycleScope?.invalidateDraw()
    }

    override fun detach() {
      clearRetainedOutput()
      lifecycleScope = null
    }
  }

  private enum class Mount { Active, Deactivated, Detached }
  private enum class Input { Content, Sources, Backdrop }

  private enum class Operation {
    Attach,
    Detach,
    Deactivate,
    Reactivate,
    ToggleSource,
    Move,
    Resize,
    Scroll,
    UseContent,
    UseSources,
    UseBackdrop,
    TogglePlatformBackdrop,
    ToggleNativeHealth,
    TrimMemory,
  }

  private data class Model(
    val mount: Mount = Mount.Active,
    val sourceAttached: Boolean = true,
    val input: Input = Input.Content,
    val x: Int = 8,
    val size: Int = 20,
    val scroll: Int = 0,
    val platformEnabled: Boolean = true,
    val nativeHealthy: Boolean = true,
    val stickyFallback: Boolean = false,
    val failOnThisFrame: Boolean = false,
    val reattached: Boolean = false,
  ) {
    val demandsSource: Boolean
      get() = mount == Mount.Active && (input == Input.Sources || input == Input.Backdrop && stickyFallback)
    val demand: Int get() = if (sourceAttached && demandsSource) 2 else 0

    fun after(operation: Operation): Model {
      val next = when (operation) {
        Operation.Attach -> if (mount == Mount.Detached) copy(mount = Mount.Active) else this
        Operation.Detach -> copy(mount = Mount.Detached)
        Operation.Deactivate -> if (mount == Mount.Active) copy(mount = Mount.Deactivated) else this
        Operation.Reactivate -> if (mount == Mount.Deactivated) copy(mount = Mount.Active) else this
        Operation.ToggleSource -> copy(sourceAttached = !sourceAttached)
        Operation.Move -> copy(x = if (x == 8) 16 else 8)
        Operation.Resize -> copy(size = if (size == 20) 24 else 20)
        Operation.Scroll -> copy(scroll = if (scroll == 0) 16 else 0)
        Operation.UseContent -> copy(input = Input.Content)
        Operation.UseSources -> copy(input = Input.Sources)
        Operation.UseBackdrop -> copy(input = Input.Backdrop)
        Operation.TogglePlatformBackdrop -> copy(platformEnabled = !platformEnabled)
        Operation.ToggleNativeHealth -> copy(nativeHealthy = !nativeHealthy)
        Operation.TrimMemory -> this
      }
      val reattached = mount != Mount.Active && next.mount == Mount.Active
      val alreadyFallback = if (reattached) !next.platformEnabled else stickyFallback
      val failsNow = next.mount == Mount.Active && next.input == Input.Backdrop && !alreadyFallback && !next.nativeHealthy
      return next.copy(
        stickyFallback = alreadyFallback || failsNow,
        failOnThisFrame = failsNow,
        reattached = reattached,
      )
    }
  }
}
