// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter

@OptIn(ExperimentalCoroutinesApi::class)
class HazeEffectStateTransitionsTest {
  @Test
  fun dispose_clearsTheBindingBeforeDisposingTheRenderer() {
    lateinit var binding: HazeEffectRendererBinding<Unit>
    var rendererDuringDisposal: HazeEffectRenderer<Unit>? = null
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit> {
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        override fun dispose() {
          rendererDuringDisposal = binding.renderer
        }
      }
    }
    val renderer = factory.createRenderer()
    binding = HazeEffectRendererBinding(factory, Unit, HazeSampling.Default, renderer)

    binding.dispose()

    assertThat(rendererDuringDisposal).isNull()
    assertThat(binding.renderer).isNull()
  }

  @Test
  fun startFootprint_keepsAnEffectThatHasNotBeenDrawn() {
    val effect = HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP))
    val prepared = SurfaceBackdropPreparation.Unprepared.startPreparation().finishPreparation(effect)

    assertThat(prepared.startFootprint().effect).isSameInstanceAs(effect)
  }

  @Test
  fun pointerCancellation_isDeliveredOnceForEachGesture() {
    val notifications = mutableListOf<String>()
    val renderer = object : HazeEffectRendererInteraction {
      override val observesPointerEvents: Boolean = true
      override fun onPointerEvent(event: PointerEvent, scope: HazeEffectLifecycleScope) {
        notifications += "event"
      }
      override fun onCancelPointerInput(scope: HazeEffectLifecycleScope) {
        notifications += "cancel"
      }
    }
    val scope = HazeEffectLifecycleScopeImpl(HazeEffectNode())
    val pointer = HazeEffectPointerInputNode({ renderer }, { scope })

    repeat(2) {
      pointer.onPointerEvent(PointerEvent(emptyList()), PointerEventPass.Final, IntSize(10, 10))
      pointer.onCancelPointerInput()
      pointer.onCancelPointerInput()
    }

    assertThat(notifications).containsExactly("event", "cancel", "event", "cancel")
  }

  @Test
  fun updateAreaTransforms_reportsRemovalWithoutChangesToRemainingAreas() {
    val calculator = HazeGeometryCalculator()
    val first = HazeArea()
    val second = HazeArea()

    calculator.updateAreaTransforms(listOf(first, second), effectRoot = null)

    assertThat(calculator.updateAreaTransforms(listOf(first), effectRoot = null)).isTrue()
    assertThat(calculator.updateAreaTransforms(listOf(first), effectRoot = null)).isFalse()
  }

  @Test
  fun clearScreenTransform_stopsUsingThePreviousScreenMatrix() {
    val coordinates = ScreenCoordinates()
    val calculator = HazeGeometryCalculator().apply {
      positionStrategy = HazePositionStrategy.Screen
      updatePosition(coordinates)
      updateRootGeometry(coordinates)
    }
    assertThat(calculator.rootBoundsInEffect(null)).isEqualTo(Rect(0f, 0f, 10f, 10f))

    calculator.clearScreenTransform()

    assertThat(calculator.rootBoundsInEffect(null)).isEqualTo(Rect(0f, 0f, 20f, 20f))
  }

  @Test
  fun withDeferredCaptureDemand_yieldsBeforeApplyingSourceAndAreaDemand() = runTest {
    val state = HazeState()
    val area = HazeArea()
    val host = SelectionHost(this)
    val selection = HazeSourceSelectionController(host)

    selection.withDeferredCaptureDemand {
      host.explicitInput = HazeInput.Sources(state)
      host.areas = listOf(area)
    }
    val intervening = mutableListOf<Boolean>()
    launch {
      intervening += state.hasSourceDemand
      intervening += area.hasCaptureDemand
    }
    runCurrent()

    assertThat(intervening).containsExactly(false, false)
    assertThat(state.hasSourceDemand).isTrue()
    assertThat(area.hasCaptureDemand).isTrue()
  }

  @Test
  fun activateFallback_skipsTheRefreshWhenDetachedDuringYield() = runTest {
    verifyFallbackRefreshSkipped(this) { host, _ -> host.isAttached = false }
  }

  @Test
  fun activateFallback_skipsTheRefreshWhenTheInputChangesDuringYield() = runTest {
    verifyFallbackRefreshSkipped(this) { host, _ -> host.explicitInput = HazeInput.Content }
  }

  @Test
  fun activateFallback_skipsTheRefreshWhenNativeSelectionIsRestoredDuringYield() = runTest {
    verifyFallbackRefreshSkipped(this) { _, backdrop -> backdrop.restoreNativeSelection() }
  }

  private fun verifyFallbackRefreshSkipped(
    scope: TestScope,
    changeDuringYield: (SelectionHost, HazeBackdropController) -> Unit,
  ) {
    val state = HazeState()
    val host = SelectionHost(scope).apply { explicitInput = HazeInput.Backdrop(state) }
    val backdrop = HazeBackdropController(host, HazeSourceSelectionController(host)) { null }
    host.backdrop = backdrop
    backdrop.attach(platformBackdropEnabled = true)

    backdrop.activateFallback(failed = false)
    scope.launch {
      assertThat(host.sourceStateUpdates).isEqualTo(0)
      changeDuringYield(host, backdrop)
    }
    scope.runCurrent()
    assertThat(host.sourceStateUpdates).isEqualTo(0)
  }

  private class SelectionHost(override val coroutineScope: CoroutineScope) : HazeBackdropHost, HazeSourceSelectionHost {
    override val node = object : Modifier.Node() {}
    override val traverseKey: Any = HazeTraversableNodeKeys.Effect
    override var isAttached = true
    override var explicitInput: HazeInput? = null
    override var areas: List<HazeArea> = emptyList()
    override val usesBackdropFallback: Boolean get() = backdrop?.usesFallback == true
    var backdrop: HazeBackdropController? = null
    var sourceStateUpdates = 0
      private set

    override fun clearRetainedOutput() = Unit
    override fun applySourceState(state: HazeState?) {
      sourceStateUpdates++
    }
    override fun onObservedSourceSelectionChanged() = Unit
    override fun onBackdropFallbackSourcesChanged() = Unit
  }

  private class ScreenCoordinates : LayoutCoordinates {
    override val size = IntSize(20, 20)
    override val providedAlignmentLines = emptySet<androidx.compose.ui.layout.AlignmentLine>()
    override val parentLayoutCoordinates: LayoutCoordinates? = null
    override val parentCoordinates: LayoutCoordinates? = null
    override val isAttached: Boolean = true

    override fun localToScreen(relativeToLocal: Offset): Offset = relativeToLocal * 2f
    override fun transformToScreen(matrix: Matrix) = matrix.scale(2f, 2f)
    override fun screenToLocal(relativeToScreen: Offset): Offset = error("Unexpected screenToLocal")
    override fun windowToLocal(relativeToWindow: Offset): Offset = error("Unexpected windowToLocal")
    override fun localToWindow(relativeToLocal: Offset): Offset = error("Unexpected localToWindow")
    override fun localToRoot(relativeToLocal: Offset): Offset = error("Unexpected localToRoot")
    override fun localPositionOf(sourceCoordinates: LayoutCoordinates, relativeToSource: Offset): Offset =
      error("Unexpected localPositionOf")
    override fun localBoundingBoxOf(sourceCoordinates: LayoutCoordinates, clipBounds: Boolean): Rect =
      error("Unexpected localBoundingBoxOf")
    override fun get(alignmentLine: androidx.compose.ui.layout.AlignmentLine): Int = error("Unexpected alignment line")
  }
}
