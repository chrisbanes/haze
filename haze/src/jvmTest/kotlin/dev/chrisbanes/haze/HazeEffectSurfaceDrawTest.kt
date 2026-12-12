// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class, androidx.compose.ui.test.ExperimentalTestApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.chrisbanes.haze

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.compositionLocalWithComputedDefaultOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import assertk.assertAll
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.each
import assertk.assertions.hasSize
import assertk.assertions.isBetween
import assertk.assertions.isCloseTo
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotEmpty
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.test.createTestWindow
import dev.chrisbanes.haze.test.registeredSnapshotApplyObservers
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter

class HazeEffectSurfaceDrawTest {
  @Test
  fun switchingToNativeBackdrop_releasesCaptureDemandBeforeSelectionRefresh() = runComposeUiTest {
    val state = HazeState()
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val factory = HazeEffectFactory {
        object : HazeEffectRenderer<Unit>, HazeEffectRendererBackdrop<Unit> {
          override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
          override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop =
            HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP))
        }
      }
      val effect = HazeEffectNode().apply {
        explicitInput = HazeInput.Sources(state)
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      setContent {
        Box(Modifier.size(80.dp)) {
          Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
          Box(Modifier.fillMaxSize().then(EffectElement(effect)))
        }
      }
      runOnIdle {
        val area = state.areas.single()
        assertThat(effect.areas).contains(area)
        assertThat(area.captureConsumerCount).isEqualTo(1)

        effect.explicitInput = HazeInput.Backdrop(state)
        // The modifier update has not rebuilt the selected areas yet.
        assertThat(effect.areas).contains(area)
        assertThat(state.hasSourceDemand).isFalse()
        assertThat(area.captureConsumerCount).isEqualTo(0)
        effect.update()
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun nativeBackdropFailure_releasesRendererBeforeClearingOutputForFallback() = runComposeUiTest {
    val state = HazeState()
    val events = mutableListOf<String>()
    var nativeDraws = 0
    val failDraw = mutableStateOf(false)
    val native = object : HazeBackdropRenderer {
      override fun isSupported(canvas: Canvas): Boolean = true
      override fun configure(bounds: Rect, clip: Rect?, effect: PlatformRenderEffect, alpha: Float): Boolean = true
      override fun draw(canvas: Canvas): Boolean {
        nativeDraws++
        return !failDraw.value
      }
      override fun release() {
        events += "release native renderer"
      }
    }
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererBackdrop<Unit>, HazeEffectRendererRetainedOutput {
        override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop =
          HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP))
        override fun canDrawRetainedOutput(): Boolean = false
        override fun invalidateRetainedOutput() = Unit
        override fun clearRetainedOutput() {
          events += "clear retained output"
        }
      }
    }
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val effect = HazeEffectNode { native }.apply {
        explicitInput = HazeInput.Backdrop(state)
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      setContent {
        Box(Modifier.size(80.dp)) {
          Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
          Box(
            Modifier.fillMaxSize()
              .drawWithContent {
                failDraw.value
                drawContent()
              }
              .then(EffectElement(effect)),
          )
        }
      }
      runOnIdle {
        assertThat(nativeDraws).isGreaterThan(0)
        events.clear()
        failDraw.value = true
      }
      waitUntil { state.hasSourceDemand }
      runOnIdle {
        assertThat(state.hasSourceDemand).isTrue()
        assertThat(events.firstOrNull()).isEqualTo("release native renderer")
        val clearEvents = events.drop(1)
        assertThat(clearEvents).isNotEmpty()
        assertThat(clearEvents).each { it.isEqualTo("clear retained output") }
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_boundsInvalidatedDuringPreparation_keepPreparedGeometryForCurrentDraw() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val preparedBounds = mutableListOf<Rect>()
    val drawnBounds = mutableListOf<Rect>()
    var expansion = 0f
    var invalidateDuringPreparation = false
    lateinit var lifecycle: HazeEffectLifecycleScope
    val native = object : HazeBackdropRenderer {
      override fun isSupported(canvas: Canvas): Boolean = true
      override fun configure(bounds: Rect, clip: Rect?, effect: PlatformRenderEffect, alpha: Float): Boolean {
        drawnBounds += bounds
        return true
      }
      override fun draw(canvas: Canvas): Boolean = true
      override fun release() = Unit
    }
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererBackdrop<Unit> {
        override fun attach(scope: HazeEffectLifecycleScope) {
          lifecycle = scope
          scope.surface.relocateTo(owner)
        }
        override fun HazeEffectLayoutScope.calculateLayerBounds(style: Unit): Rect = modifierBounds.inflate(expansion)
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop {
          preparedBounds += Rect(Offset.Zero - layerOffset, layerSize)
          if (invalidateDuringPreparation) {
            invalidateDuringPreparation = false
            expansion = 8f
            lifecycle.invalidateLayerBounds()
          }
          return HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP))
        }
      }
    }
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val effect = HazeEffectNode { native }.apply {
        explicitInput = HazeInput.Backdrop()
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).then(EffectElement(effect)))
        }
      }
      waitForIdle()
      runOnIdle {
        preparedBounds.clear()
        drawnBounds.clear()
        invalidateDuringPreparation = true
        owner.redraw()
      }
      waitForIdle()
      runOnIdle {
        assertThat(preparedBounds).isNotEmpty()
        assertThat(drawnBounds).isNotEmpty()
        assertThat(drawnBounds.first()).isEqualTo(preparedBounds.first())
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_rejectedIsolation_doesNotDrawNative() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val portable = SurfaceFactory(owner)
    val state = HazeState()
    var prepares = 0
    var configures = 0
    var demandBeforeRestoreDraw: Pair<Boolean, Int>? = null
    var demandAfterRestoreDraw: Pair<Boolean, Int>? = null
    val native = object : HazeBackdropRenderer {
      override fun isSupported(canvas: Canvas): Boolean = true
      override fun configure(bounds: Rect, clip: Rect?, effect: PlatformRenderEffect, alpha: Float): Boolean {
        configures++
        return true
      }
      override fun draw(canvas: Canvas): Boolean = true
      override fun release() = Unit
    }
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererBackdrop<Unit> {
        override fun attach(scope: HazeEffectLifecycleScope) = scope.surface.relocateTo(owner)
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop {
          prepares++
          return HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP))
        }
      }
    }
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val effect = HazeEffectNode { native }.apply {
        explicitInput = HazeInput.Backdrop(state)
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
          // The overlapping portable member makes the component require native isolation.
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).hazeEffect(portable, HazeInput.Content, Unit))
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).then(EffectElement(effect)))
        }
      }
      waitForIdle()
      val configuresBeforeRejection = runOnIdle {
        assertThat(configures).isGreaterThan(0)
        owner.canComposeNative = false
        owner.redraw()
        configures
      }
      waitForIdle()
      var overBudgetPrepares = 0
      var checksBefore = 0
      runOnIdle {
        overBudgetPrepares = prepares
        checksBefore = owner.nativeCompositionChecks
      }
      repeat(3) {
        runOnIdle { owner.redraw() }
        waitForIdle()
      }
      var configuresBefore = 0
      runOnIdle {
        assertThat(prepares).isEqualTo(overBudgetPrepares)
        // The reported capture keeps the component isolated, so the owner re-asks its budget.
        assertThat(owner.nativeCompositionChecks - checksBefore).isGreaterThanOrEqualTo(3)
        assertThat(state.areas.single().captureConsumerCount).isEqualTo(1)
        configuresBefore = configures
        owner.beforeRecord = {
          if (demandBeforeRestoreDraw == null) {
            demandBeforeRestoreDraw = Snapshot.withoutReadObservation {
              state.hasSourceDemand to state.areas.single().captureConsumerCount
            }
          }
        }
        owner.afterRecord = {
          if (demandAfterRestoreDraw == null) {
            demandAfterRestoreDraw = Snapshot.withoutReadObservation {
              state.hasSourceDemand to state.areas.single().captureConsumerCount
            }
          }
        }
        owner.canComposeNative = true
        owner.redraw()
      }
      waitForIdle()
      val configuresBeforeSaveLayerFailure = runOnIdle {
        assertThat(prepares).isGreaterThan(overBudgetPrepares)
        assertThat(configures).isGreaterThan(configuresBefore)
        assertAll {
          assertThat(demandBeforeRestoreDraw, "before native restore").isEqualTo(true to 1)
          assertThat(demandAfterRestoreDraw, "inside the native restore frame").isEqualTo(true to 1)
          assertThat(state.hasSourceDemand).isFalse()
          assertThat(state.areas.single().captureConsumerCount).isEqualTo(0)
        }
        owner.failNextSaveLayer = true
        owner.redraw()
        configures
      }
      waitForIdle()
      runOnIdle {
        assertThat(owner.failNextSaveLayer).isFalse()
        assertThat(state.hasSourceDemand).isTrue()
        assertThat(state.areas.single().captureConsumerCount).isEqualTo(1)
        assertAll {
          assertThat(configuresBefore - configuresBeforeRejection, "native configurations after budget rejection").isEqualTo(0)
          assertThat(configures - configuresBeforeSaveLayerFailure, "native configurations after saveLayer failure").isEqualTo(0)
        }
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_platformDisabled_budgetRejectionKeepsNativeIneligible() = runComposeUiTest {
    val owner = SurfaceOwnerNode().apply { resolveSurfaces = { emptyList() } }
    val member = SurfaceFactory(owner)
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = false
    try {
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(20.dp).hazeEffect(member, HazeInput.Backdrop(), Unit))
        }
      }
      runOnIdle {
        val effect = member.surface.node
        assertThat(effect.surfaceRelocation.nativeEligible()).isFalse()

        effect.surfaceRelocation.usePortableInput()

        assertThat(effect.surfaceRelocation.nativeEligible()).isFalse()
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_switchesInputWhileOverBudget_resumesNativeWithoutCaptureDemand() = runComposeUiTest {
    val state = HazeState()
    val backdrop = HazeInput.Backdrop(state)
    val input = mutableStateOf<HazeInput>(backdrop)
    // Keep the member out of owner draws so the input change is what restores native eligibility.
    val owner = SurfaceOwnerNode().apply { resolveSurfaces = { emptyList() } }
    val member = SurfaceFactory(owner)
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
          Box(Modifier.size(20.dp).hazeEffect(member, input.value, Unit))
        }
      }
      val effect = runOnIdle { member.surface.node.also { it.surfaceRelocation.usePortableInput() } }
      waitUntil { runOnUiThread { state.hasSourceDemand } }

      runOnIdle { input.value = HazeInput.Content }
      runOnIdle {
        assertThat(effect.explicitInput).isSameInstanceAs(HazeInput.Content)
        input.value = backdrop
      }
      runOnIdle {
        assertThat(effect.explicitInput).isSameInstanceAs(backdrop)
        assertThat(effect.surfaceRelocation.nativeEligible()).isTrue()
        assertThat(state.hasSourceDemand).isFalse()
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_inputChangesBeforeRestoreSync_releasesCaptureDemand() =
    verifyPendingRestoreDemandCleanup(detach = false)

  @Test
  fun relocatedBackdrop_detachesBeforeRestoreSync_releasesCaptureDemand() =
    verifyPendingRestoreDemandCleanup(detach = true)

  private fun verifyPendingRestoreDemandCleanup(detach: Boolean) = runComposeUiTest {
    val state = HazeState()
    val input = mutableStateOf<HazeInput>(HazeInput.Backdrop(state))
    val attached = mutableStateOf(true)
    // Drive input transitions directly so the owner cannot restore native during setup.
    val owner = SurfaceOwnerNode().apply { resolveSurfaces = { emptyList() } }
    val member = SurfaceFactory(owner)
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
          if (attached.value) {
            Box(Modifier.size(20.dp).hazeEffect(member, input.value, Unit))
          }
        }
      }
      val effect = runOnIdle { member.surface.node.also { it.surfaceRelocation.usePortableInput() } }
      waitUntil { runOnUiThread { state.areas.single().captureConsumerCount == 1 } }

      val dispatches = runOnIdle {
        val pending = holdNodeDispatches(effect)
        effect.surfaceRelocation.restoreInput()
        assertThat(effect.state).isNull()
        assertThat(state.hasSourceDemand, "source demand while restore sync is pending").isTrue()
        assertThat(state.areas.single().captureConsumerCount).isEqualTo(1)
        assertThat(pending).isNotEmpty()
        if (detach) {
          attached.value = false
        } else {
          input.value = HazeInput.Content
        }
        pending
      }
      runOnIdle {
        if (detach) {
          assertThat(effect.isAttached).isFalse()
        } else {
          assertThat(effect.explicitInput).isSameInstanceAs(HazeInput.Content)
        }
        while (dispatches.isNotEmpty()) dispatches.removeFirst().run()
        assertThat(state.hasSourceDemand, "source demand after restore sync").isFalse()
        assertThat(state.areas.single().captureConsumerCount).isEqualTo(0)
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_unsupportedAfterBudgetRejection_keepsPortableFallback() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    var supported = true
    var supportChecks = 0
    var nativeDraws = 0
    val native = object : HazeBackdropRenderer {
      override fun isSupported(canvas: Canvas): Boolean {
        supportChecks++
        return supported
      }
      override fun configure(bounds: Rect, clip: Rect?, effect: PlatformRenderEffect, alpha: Float): Boolean = true
      override fun draw(canvas: Canvas): Boolean {
        nativeDraws++
        return true
      }
      override fun release() = Unit
    }
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererBackdrop<Unit> {
        override fun attach(scope: HazeEffectLifecycleScope) = scope.surface.relocateTo(owner)
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop =
          HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP))
      }
    }
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val effect = HazeEffectNode { native }.apply {
        explicitInput = HazeInput.Backdrop()
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      val supportedNeighbor = HazeEffectNode {
        object : HazeBackdropRenderer by native {
          override fun isSupported(canvas: Canvas): Boolean = true
          override fun draw(canvas: Canvas): Boolean = true
        }
      }.apply {
        explicitInput = HazeInput.Backdrop()
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          // This member still requires native isolation when the first member loses support.
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).then(EffectElement(supportedNeighbor)))
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).then(EffectElement(effect)))
        }
      }
      val drawsBeforeRejection = runOnIdle {
        assertThat(nativeDraws).isGreaterThan(0)
        owner.canComposeNative = false
        owner.redraw()
        nativeDraws
      }
      val checksBeforeUnsupported = runOnIdle {
        assertThat(effect.usesBackdropFallback).isTrue()
        assertThat(effect.surfaceRelocation.nativeEligible()).isTrue()
        supported = false
        owner.redraw()
        supportChecks
      }
      val checksBeforeNextDraw = runOnIdle {
        assertThat(supportChecks).isGreaterThan(checksBeforeUnsupported)
        assertThat(effect.usesBackdropFallback).isTrue()
        supported = true
        owner.canComposeNative = true
        owner.redraw()
        supportChecks
      }
      runOnIdle {
        assertThat(nativeDraws).isEqualTo(drawsBeforeRejection)
        assertThat(supportChecks).isEqualTo(checksBeforeNextDraw)
        assertThat(effect.usesBackdropFallback).isTrue()
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_overBudget_recoveryFootprintUsesLiveMaterialTransform() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val portable = SurfaceFactory(owner)
    var scale = 1f
    var preparations = 0
    val native = object : HazeBackdropRenderer {
      override fun isSupported(canvas: Canvas): Boolean = true
      override fun configure(bounds: Rect, clip: Rect?, effect: PlatformRenderEffect, alpha: Float): Boolean = true
      override fun draw(canvas: Canvas): Boolean = true
      override fun release() = Unit
    }
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererBackdrop<Unit> {
        fun transform(size: Size) = HazeEffectContentTransform(scale, scale, size.center)
        override fun attach(scope: HazeEffectLifecycleScope) = scope.surface.relocateTo(owner)
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop {
          preparations++
          return HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP), materialTransform = transform(modifierSize))
        }
        override fun HazeEffectRuntimeDrawScope.backdropMaterialTransform(style: Unit) = transform(modifierSize)
      }
    }
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val effect = HazeEffectNode { native }.apply {
        explicitInput = HazeInput.Backdrop()
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          // The overlapping portable member makes the component require native isolation.
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).hazeEffect(portable, HazeInput.Content, Unit))
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).then(EffectElement(effect)))
        }
      }
      waitForIdle()
      val preparationsBeforeRejection = runOnIdle {
        owner.canComposeNative = false
        owner.redraw()
        preparations
      }
      waitForIdle()
      var unscaledLeft = 0f
      runOnIdle {
        // A member still on native input prepares before the owner makes this pass's budget decision.
        assertThat(preparations).isGreaterThan(preparationsBeforeRejection)
        unscaledLeft = checkNotNull(owner.lastCompositionBounds).left
        // The material grows while the member draws its fallback, then the budget allows recovery.
        scale = 2f
        owner.canComposeNative = true
        owner.redraw()
      }
      waitForIdle()
      runOnIdle {
        // 2x about the 20dp member's centre extends its capture 10dp past the unscaled edge.
        val expected = unscaledLeft - with(density) { 10.dp.toPx() }
        assertThat(checkNotNull(owner.lastCompositionBounds).left, "the recovery frame measures the scaled material")
          .isCloseTo(expected, 1f)
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_nativeFootprintRoundsOutFractionalRootEdges() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val portable = SurfaceFactory(owner)
    val native = object : HazeBackdropRenderer {
      override fun isSupported(canvas: Canvas): Boolean = true
      override fun configure(bounds: Rect, clip: Rect?, effect: PlatformRenderEffect, alpha: Float): Boolean = true
      override fun draw(canvas: Canvas): Boolean = true
      override fun release() = Unit
    }
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererBackdrop<Unit> {
        override fun attach(scope: HazeEffectLifecycleScope) = scope.surface.relocateTo(owner)
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop =
          HazeEffectBackdrop(ImageFilter.makeBlur(0f, 0f, FilterTileMode.CLAMP))
      }
    }
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val effect = HazeEffectNode { native }.apply {
        explicitInput = HazeInput.Backdrop()
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(
            Modifier.offset(20.dp, 20.dp)
              .graphicsLayer {
                translationX = 0.25f
                translationY = 0.75f
              }
              .size(20.dp)
              .then(EffectElement(effect)),
          )
          Box(Modifier.offset(22.dp, 22.dp).size(4.dp).hazeEffect(portable, HazeInput.Content, Unit))
        }
      }
      runOnIdle {
        val left = with(density) { 20.dp.roundToPx().toFloat() }
        val right = left + effect.size.width + 1f
        val bottom = left + effect.size.height + 1f
        assertThat(owner.lastCompositionBounds).isEqualTo(Rect(left, left, right, bottom))
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedBackdrop_declinedEffect_reportsNoCaptureAndPreparesOncePerPass() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val portable = SurfaceFactory(owner)
    var prepares = 0
    val native = object : HazeBackdropRenderer {
      override fun isSupported(canvas: Canvas): Boolean = true
      override fun configure(bounds: Rect, clip: Rect?, effect: PlatformRenderEffect, alpha: Float): Boolean = true
      override fun draw(canvas: Canvas): Boolean = true
      override fun release() = Unit
    }
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererBackdrop<Unit> {
        override fun attach(scope: HazeEffectLifecycleScope) = scope.surface.relocateTo(owner)
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit): HazeEffectBackdrop? {
          prepares++
          return null
        }
      }
    }
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val effect = HazeEffectNode { native }.apply {
        explicitInput = HazeInput.Backdrop()
        updateTypedEffect(factory, Unit, HazeSampling.Default)
      }
      setContent {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          // The overlapping portable member would require native isolation for a reported capture.
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).hazeEffect(portable, HazeInput.Content, Unit))
          Box(Modifier.offset(20.dp, 20.dp).size(20.dp).then(EffectElement(effect)))
        }
      }
      waitForIdle()
      runOnIdle {
        prepares = 0
        owner.draws = 0
        owner.nativeCompositionChecks = 0
        owner.redraw()
      }
      waitForIdle()
      runOnIdle {
        assertThat(owner.draws).isGreaterThan(0)
        assertThat(prepares).isEqualTo(owner.draws)
        assertThat(owner.nativeCompositionChecks).isEqualTo(0)
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun relocatedPortableMembers_prepareWholeBatchBeforeAnyDraw() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val prepared = mutableSetOf<SurfaceFactory>()
    var drewBeforeBatchWasPrepared = false
    listOf(first, second).forEach { member ->
      member.onPrepare = { prepared += member }
      member.onDraw = { if (prepared.size != 2) drewBeforeBatchWasPrepared = true }
    }
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(first, HazeInput.Content, Unit))
        Box(Modifier.offset(30.dp).size(20.dp).hazeEffect(second, HazeInput.Content, Unit))
      }
    }
    waitForIdle()
    runOnIdle {
      prepared.clear()
      first.draws = 0
      second.draws = 0
      drewBeforeBatchWasPrepared = false
      owner.redraw()
    }
    waitForIdle()
    runOnIdle {
      assertThat(first.draws).isGreaterThan(0)
      assertThat(second.draws).isGreaterThan(0)
      assertThat(drewBeforeBatchWasPrepared).isFalse()
    }
  }

  @Test
  fun onGloballyPositioned_confirmsAnUnplacedMemberWithoutMakingItDrawable() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    lateinit var node: HazeEffectNode
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Layout(
          content = {
            Box(
              Modifier.size(20.dp).hazeEffect(member, HazeInput.Content, Unit)
                .captureEffectNode { node = it },
            )
          },
        ) { measurables, constraints ->
          measurables.single().measure(constraints)
          layout(20, 20) {}
        }
      }
    }
    runOnIdle {
      val coordinates = checkNotNull(owner.surfaceCoordinates)
      assertThat(node.placedCoordinates).isNull()
      node.onUnplaced()
      val changesBeforeConfirmation = owner.fullChanges

      node.onGloballyPositioned(coordinates)

      // The first callback refreshes geometry and separately confirms the unplaced state.
      assertThat(owner.fullChanges - changesBeforeConfirmation).isEqualTo(2)
      assertThat(node.placedCoordinates).isNull()
      assertThat(node.surface.boundsInOwner()).isNull()
      node.onGloballyPositioned(coordinates)
      assertThat(owner.fullChanges - changesBeforeConfirmation).isEqualTo(2)
    }
  }

  @Test
  fun onUnplaced_previouslyPlacedMemberDoesNotNeedAnotherConfirmation() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(member, HazeInput.Content, Unit))
      }
    }
    runOnIdle {
      val node = member.surface.node
      val coordinates = checkNotNull(node.placedCoordinates)
      node.onUnplaced()
      val changesAfterUnplacement = owner.fullChanges

      node.onGloballyPositioned(coordinates)

      assertThat(node.placedCoordinates).isNull()
      assertThat(owner.fullChanges).isEqualTo(changesAfterUnplacement)
    }
  }

  @Test
  fun relocatedPortableMember_keepsAfterDrawBoundsRequestWhenBeforeDrawRequestOverlaps() =
    refreshOverlappingBoundsRequests(afterDrawFirst = true)

  @Test
  fun relocatedPortableMember_keepsBeforeDrawBoundsRequestWhenAfterDrawRequestOverlaps() =
    refreshOverlappingBoundsRequests(afterDrawFirst = false)

  private fun refreshOverlappingBoundsRequests(afterDrawFirst: Boolean) = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    setContent {
      Box(Modifier.size(100.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(member, HazeInput.Content, Unit))
      }
    }
    runOnIdle {
      val node = member.surface.node
      val size = member.scope.modifierSize
      val currentFrameBounds = Rect(Offset.Zero, size.copy(width = size.width + 10f))
      val nextFrameBounds = Rect(Offset.Zero, size.copy(width = size.width + 20f))
      member.layerBounds = currentFrameBounds
      if (afterDrawFirst) {
        node.withRelocatedDraw { member.scope.invalidateLayerBounds() }
        member.scope.invalidateLayerBounds()
      } else {
        member.scope.invalidateLayerBounds()
        node.withRelocatedDraw { member.scope.invalidateLayerBounds() }
      }

      node.refreshRelocatedDrawInputs()
      assertThat(node.layerSize).isEqualTo(currentFrameBounds.size)
      node.onPostDraw()

      member.layerBounds = nextFrameBounds
      node.refreshRelocatedDrawInputs()
      assertThat(node.layerSize).isEqualTo(nextFrameBounds.size)
    }
  }

  @Test
  fun relocatedPortableMember_refreshesBoundsChangedAfterChildRecording() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    var requested: Rect? = null
    var recording = false
    val preparedSizes = mutableListOf<Size>()
    owner.resolveSurfaces = {
      requested?.let {
        requested = null
        member.layerBounds = it
        member.scope.invalidateLayerBounds()
      }
      listOf(member.surface)
    }
    owner.afterRecord = { if (recording) preparedSizes += member.preparedLayerSize }
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(member, HazeInput.Content, Unit).background(Color.Red))
      }
    }
    waitForIdle()
    val expanded = runOnIdle {
      Rect(Offset.Zero, member.scope.modifierSize.copy(width = member.scope.modifierSize.width + 30f))
    }
    runOnIdle {
      requested = expanded
      recording = true
      owner.redraw()
    }
    waitForIdle()
    runOnIdle { assertThat(preparedSizes.first()).isEqualTo(expanded.size) }
  }

  @Test
  fun relocatedSourceSelection_includesEveryAreaAndIgnoresTheirOrder() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    val state = HazeState()
    val firstZ = mutableFloatStateOf(-1f)
    setContent {
      Box(Modifier.size(80.dp)) {
        Box(Modifier.fillMaxSize().hazeSource(state, zIndex = firstZ.floatValue, key = "first").background(Color.Red))
        Box(Modifier.fillMaxSize().hazeSource(state, key = "second").background(Color.Blue))
        Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
          Box(Modifier.size(20.dp).hazeEffect(member, HazeInput.Sources(state, HazeSourceSelection.All), Unit))
        }
      }
    }
    waitForIdle()
    val previous = runOnIdle {
      assertThat(member.surface.node.areas.first().key).isEqualTo("first")
      member.surface.inputSelection().also {
        assertThat(it).hasSize(2)
        firstZ.floatValue = 1f
      }
    }
    waitForIdle()
    runOnIdle {
      assertThat(member.surface.node.areas.first().key).isEqualTo("second")
      val current = member.surface.inputSelection()
      assertThat(current).isEqualTo(previous)
      assertThat(current.hashCode()).isEqualTo(previous.hashCode())
    }
  }

  @Test
  fun relocatedPortableMember_drawTimeSelectionRefresh_defersCaptureDemand() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    val state = HazeState()
    val selection = HazeSourceSelection.All.where { it.key == "selected" }
    val attached = mutableStateOf(true)
    setContent {
      Box(Modifier.size(80.dp)) {
        Box(Modifier.fillMaxSize().hazeSource(state, key = "selected").background(Color.Red))
        Box(Modifier.fillMaxSize().hazeSource(state, key = "other").background(Color.Blue))
        Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
          if (attached.value) {
            Box(Modifier.size(20.dp).hazeEffect(member, HazeInput.Sources(state, selection), Unit))
          }
        }
      }
    }
    waitForIdle()
    val (oldSource, newSource) = runOnIdle {
      state.areas.single { it.key == "selected" } to state.areas.single { it.key == "other" }
    }
    var selectionInDraw: Set<Any>? = null
    var consumersInDraw: Pair<Int, Int>? = null
    runOnIdle {
      assertThat(oldSource.captureConsumerCount to newSource.captureConsumerCount).isEqualTo(1 to 0)
      owner.resolveSurfaces = {
        // Change source metadata after child recording, before observers can refresh selection.
        oldSource.key = "previous"
        newSource.key = "selected"
        member.scope.invalidateLayerBounds()
        owner.resolveSurfaces = null
        listOf(member.surface)
      }
      owner.afterRecord = {
        if (selectionInDraw == null) {
          selectionInDraw = member.surface.inputSelection()
          consumersInDraw = Snapshot.withoutReadObservation {
            oldSource.captureConsumerCount to newSource.captureConsumerCount
          }
        }
      }
      owner.redraw()
    }
    waitUntil { runOnUiThread { newSource.captureConsumerCount == 1 } }
    val dispatches = runOnIdle {
      assertAll {
        assertThat(selectionInDraw).isEqualTo(setOf(newSource))
        assertThat(consumersInDraw, "inside the selection refresh frame").isEqualTo(1 to 0)
        assertThat(oldSource.captureConsumerCount to newSource.captureConsumerCount).isEqualTo(0 to 1)
        assertThat(state.hasSourceDemand).isTrue()
      }
      val pending = holdNodeDispatches(member.surface.node)
      owner.resolveSurfaces = {
        newSource.key = "unselected"
        member.scope.invalidateLayerBounds()
        owner.resolveSurfaces = null
        listOf(member.surface)
      }
      owner.redraw()
      pending
    }
    runOnIdle {
      assertThat(member.surface.inputSelection()).isEmpty()
      assertThat(newSource.captureConsumerCount).isEqualTo(1)
      assertThat(dispatches).isNotEmpty()
      attached.value = false
    }
    runOnIdle {
      assertThat(member.surface.node.isAttached).isFalse()
      while (dispatches.isNotEmpty()) dispatches.removeFirst().run()
      assertThat(oldSource.captureConsumerCount to newSource.captureConsumerCount).isEqualTo(0 to 0)
      assertThat(state.hasSourceDemand).isFalse()
    }
  }

  private fun holdNodeDispatches(node: Modifier.Node): ArrayDeque<Runnable> {
    val dispatches = ArrayDeque<Runnable>()
    val dispatcher = object : CoroutineDispatcher() {
      override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatches.addLast(block)
      }
    }
    // Keep Compose's attachment job while the test controls when its continuations run.
    Modifier.Node::class.java.getDeclaredField("scope").apply { isAccessible = true }
      .set(node, CoroutineScope(node.coroutineScope.coroutineContext + dispatcher))
    return dispatches
  }

  @Test
  fun relocatedPortableMember_emptyLayerAfterChildRecording_keepsDirtyBounds() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    var empty = false
    var dirtyAfterSkippedDraw: DirtyFields? = null
    owner.resolveSurfaces = {
      if (empty) {
        empty = false
        member.layerBounds = Rect.Zero
        member.scope.invalidateLayerBounds()
      }
      listOf(member.surface)
    }
    owner.afterRecord = {
      if (member.layerBounds == Rect.Zero && dirtyAfterSkippedDraw == null) {
        dirtyAfterSkippedDraw = member.surface.node.dirtyTracker
      }
    }
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(member, HazeInput.Content, Unit).background(Color.Red))
      }
    }
    waitForIdle()
    runOnIdle {
      member.draws = 0
      member.prepares = 0
      empty = true
      owner.redraw()
    }
    waitForIdle()
    runOnIdle {
      assertThat(member.draws).isEqualTo(0)
      assertThat(member.prepares).isEqualTo(0)
      assertThat(checkNotNull(dirtyAfterSkippedDraw).any(DirtyFields.VisualEffectLayerBounds)).isTrue()
    }
  }

  @Test
  fun relocatedPortableMember_withBackdropSibling_keepsDirtyBounds() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    val backdrop = SurfaceFactory(owner)
    var empty = false
    var dirtyAfterSkippedDraw: DirtyFields? = null
    owner.resolveSurfaces = {
      if (empty) {
        empty = false
        member.layerBounds = Rect.Zero
        member.scope.invalidateLayerBounds()
      }
      listOf(member.surface, backdrop.surface)
    }
    owner.afterRecord = {
      if (member.layerBounds == Rect.Zero && dirtyAfterSkippedDraw == null) {
        dirtyAfterSkippedDraw = member.surface.node.dirtyTracker
      }
    }
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(member, HazeInput.Content, Unit).background(Color.Red))
        Box(Modifier.offset(40.dp, 40.dp).size(20.dp).hazeEffect(backdrop, HazeInput.Backdrop(), Unit))
      }
    }
    waitForIdle()
    runOnIdle {
      member.draws = 0
      member.prepares = 0
      empty = true
      owner.redraw()
    }
    waitForIdle()
    runOnIdle {
      assertThat(member.draws).isEqualTo(0)
      assertThat(member.prepares).isEqualTo(0)
      assertThat(checkNotNull(dirtyAfterSkippedDraw).any(DirtyFields.VisualEffectLayerBounds)).isTrue()
    }
  }

  @Test
  fun configuredSurface_backdropMemberRequiresNativeCompositionWithPortableAnchor() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val portable = SurfaceFactory(owner)
    val backdrop = SurfaceFactory(owner)
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(portable, HazeInput.Content, Unit))
        Box(Modifier.offset(30.dp).size(20.dp).hazeEffect(backdrop, HazeInput.Backdrop(), Unit))
      }
    }
    waitForIdle()
    runOnIdle {
      val factory = HazeEffectFactory<Unit> {
        object : HazeEffectRenderer<Unit> {
          override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        }
      }
      val configured = portable.surface.createConfiguredSurface(
        factory,
        Unit,
        Rect(0f, 0f, 50f, 20f),
        listOf(portable.surface, backdrop.surface),
      )
      assertThat(configured.surface.hasBackdropInput).isTrue()
      configured.dispose()
    }
  }

  @Test
  fun configuredContent_combinesDistinctRecordingsAtNonzeroOffsetsOnce() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val red = SurfaceFactory(owner)
    val blue = SurfaceFactory(owner)
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    var created = 0
    var disposed = 0
    val factory = HazeEffectFactory<Unit> {
      created++
      object : HazeEffectRenderer<Unit> {
        override fun HazeEffectDrawScope.draw(style: Unit) {
          translate(left = 60f) { this@draw.drawInput() }
        }
        override fun dispose() {
          disposed++
        }
      }
    }
    owner.resolveSurfaces = {
      configured = configured ?: red.surface.createConfiguredSurface(factory, Unit, Rect(10f, 15f, 30f, 95f), listOf(red.surface, blue.surface))
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(180.dp).testTag("root").background(Color.White)) {
        Box(Modifier.offset(20.dp, 10.dp).size(160.dp).then(OwnerElement(owner))) {
          Box(Modifier.offset(10.dp, 15.dp).size(20.dp).hazeEffect(red, HazeInput.Content, Unit).background(Color.Red))
          Box(Modifier.offset(10.dp, 75.dp).size(20.dp).hazeEffect(blue, HazeInput.Content, Unit).background(Color.Blue))
        }
      }
    }
    val pixels = onNodeWithTag("root").captureToImage().toPixelMap()
    assertThat(pixels[95, 30]).isEqualTo(Color.Red)
    assertThat(pixels[95, 90]).isEqualTo(Color.Blue)
    assertThat(pixels[95, 60]).isEqualTo(Color.White)
    assertThat(created).isEqualTo(1)
    runOnIdle {
      configured?.dispose()
      configured?.dispose()
      owner.resolveSurfaces = null
    }
    assertThat(disposed).isEqualTo(1)
  }

  @Test
  fun configuredSurface_tracksItsOwnStaticAndDynamicLocals() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    val staticLocal = staticCompositionLocalOf { 0 }
    val dynamicLocal = compositionLocalOf { 0 }
    val drawLocal = staticCompositionLocalOf { 0 }
    val drawValue = mutableStateOf(0)
    val staticValue = mutableStateOf(1)
    val dynamicValue = mutableStateOf(2)
    val redrawSignal = mutableStateOf(false)
    var retainedScope: HazeEffectLifecycleScope? = null
    owner.beforeRecord = {
      if (redrawSignal.value) Unit
      retainedScope?.currentValueOf(staticLocal)
    }
    var updates = 0
    var result = 0
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
        override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
          updates++
          retainedScope = scope
          result = scope.currentValueOf(staticLocal) + scope.currentValueOf(dynamicLocal)
        }
        override fun HazeEffectDrawScope.draw(style: Unit) {
          retainedScope?.currentValueOf(drawLocal)
          drawInput()
        }
      }
    }
    owner.resolveSurfaces = {
      configured = configured ?: anchor.surface.createConfiguredSurface(factory, Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      configured.update(Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      CompositionLocalProvider(staticLocal provides staticValue.value, dynamicLocal provides dynamicValue.value, drawLocal provides drawValue.value) {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit).background(Color.Red))
        }
      }
    }
    waitForIdle()
    assertThat(result).isEqualTo(3)
    val anchorUpdates = anchor.updates
    val anchorLayouts = anchor.layouts
    val initial = updates
    runOnIdle { drawValue.value = 3 }
    waitForIdle()
    assertThat(updates).isEqualTo(initial)
    runOnIdle { owner.redraw() }
    waitForIdle()
    assertThat(updates).isEqualTo(initial)
    runOnIdle { redrawSignal.value = true }
    waitForIdle()
    assertThat(updates).isEqualTo(initial)
    runOnIdle { dynamicValue.value = 3 }
    waitForIdle()
    assertThat(result).isEqualTo(4)
    runOnIdle { dynamicValue.value = 2 }
    waitForIdle()
    assertThat(result).isEqualTo(3)
    runOnIdle { staticValue.value = 4 }
    waitForIdle()
    assertThat(result).isEqualTo(6)
    runOnIdle { dynamicValue.value = 8 }
    waitForIdle()
    assertThat(result).isEqualTo(12)
    repeat(3) { mainClock.advanceTimeByFrame() }
    waitForIdle()
    assertThat(anchor.updates).isEqualTo(anchorUpdates)
    assertThat(anchor.layouts).isEqualTo(anchorLayouts)
  }

  @Test
  fun configuredSurface_independentScopesUpdateOnlyTheirOwnRenderer() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    val anchorLocal = staticCompositionLocalOf { 0 }
    val anchorValue = mutableStateOf(10)
    var anchorResult = 0
    anchor.onUpdate = { anchorResult = it.currentValueOf(anchorLocal) }
    val firstLocal = staticCompositionLocalOf { 0 }
    val secondSource = compositionLocalOf { 0 }
    val secondLocal = compositionLocalWithComputedDefaultOf { secondSource.currentValue * 2 }
    val first = mutableStateOf(1)
    val second = mutableStateOf(2)
    val updates = IntArray(2)
    val values = IntArray(2)
    val configured = arrayOfNulls<HazeConfiguredEffectSurface<Unit>>(2)
    val factories = (0..1).map { index ->
      HazeEffectFactory<Unit> {
        object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
          override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
            updates[index]++
            values[index] = if (index == 0) scope.currentValueOf(firstLocal) else scope.currentValueOf(secondLocal)
          }
          override fun HazeEffectDrawScope.draw(style: Unit) {
            drawInput()
          }
        }
      }
    }
    owner.resolveSurfaces = {
      (0..1).map { index ->
        configured[index] = configured[index] ?: anchor.surface.createConfiguredSurface(factories[index], Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
        checkNotNull(configured[index]).surface
      }
    }
    setContent {
      CompositionLocalProvider(anchorLocal provides anchorValue.value, firstLocal provides first.value, secondSource provides second.value) {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit).background(Color.Red))
        }
      }
    }
    waitForIdle()
    assertThat(values.toList()).isEqualTo(listOf(1, 4))
    val initialAnchor = anchor.updates
    val initialSecond = updates[1]
    runOnIdle { first.value = 3 }
    waitForIdle()
    assertThat(values.toList()).isEqualTo(listOf(3, 4))
    assertThat(updates[1]).isEqualTo(initialSecond)
    runOnIdle { owner.redraw() }
    waitForIdle()
    val afterFirst = updates[0]
    runOnIdle { second.value = 4 }
    waitForIdle()
    assertThat(values.toList()).isEqualTo(listOf(3, 8))
    assertThat(updates[0]).isEqualTo(afterFirst)
    assertThat(anchor.updates).isEqualTo(initialAnchor)
    val firstBeforeAnchor = updates[0]
    val secondBeforeAnchor = updates[1]
    runOnIdle { anchorValue.value = 11 }
    waitForIdle()
    assertThat(anchorResult).isEqualTo(11)
    assertThat(updates[0]).isEqualTo(firstBeforeAnchor)
    assertThat(updates[1]).isEqualTo(secondBeforeAnchor)
  }

  @Test
  fun configuredSurface_conditionalDependenciesDropAndReenter() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    val localA = compositionLocalOf { 0 }
    val sourceB = compositionLocalOf { 0 }
    val localB = compositionLocalWithComputedDefaultOf { sourceB.currentValue }
    val a = mutableStateOf(1)
    val b = mutableStateOf(2)
    val selection = mutableStateOf(0)
    var updates = 0
    var value = 0
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
        override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
          updates++
          value = when (selection.value) {
            0 -> scope.currentValueOf(localA)
            1 -> scope.currentValueOf(localB)
            else -> 0
          }
        }
        override fun HazeEffectDrawScope.draw(style: Unit) {
          drawInput()
        }
      }
    }
    owner.resolveSurfaces = {
      configured = configured ?: anchor.surface.createConfiguredSurface(factory, Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      CompositionLocalProvider(localA provides a.value, sourceB provides b.value) {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit).background(Color.Red))
        }
      }
    }
    waitForIdle()
    assertThat(value).isEqualTo(1)
    runOnIdle { selection.value = 1 }
    waitForIdle()
    assertThat(value).isEqualTo(2)
    val beforeDropped = updates
    runOnIdle { a.value = 4 }
    waitForIdle()
    assertThat(updates).isEqualTo(beforeDropped)
    runOnIdle { b.value = 5 }
    waitForIdle()
    assertThat(value).isEqualTo(5)
    runOnIdle { selection.value = 2 }
    waitForIdle()
    val beforeEmpty = updates
    runOnIdle {
      a.value = 6
      b.value = 7
    }
    waitForIdle()
    assertThat(updates).isEqualTo(beforeEmpty)
    runOnIdle { selection.value = 0 }
    waitForIdle()
    assertThat(value).isEqualTo(6)
  }

  @Test
  fun configuredSurface_conditionalStaticLocalsDropAndReenter() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    val localA = staticCompositionLocalOf { 0 }
    val localB = staticCompositionLocalOf { 0 }
    val a = mutableStateOf(1)
    val b = mutableStateOf(2)
    val select = mutableStateOf(0)
    var result = 0
    var updates = 0
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
        override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
          updates++
          result = when (select.value) {
            0 -> scope.currentValueOf(localA)
            1 -> scope.currentValueOf(localB)
            else -> 0
          }
        }
        override fun HazeEffectDrawScope.draw(style: Unit) {
          drawInput()
        }
      }
    }
    owner.resolveSurfaces = {
      configured = configured ?: anchor.surface.createConfiguredSurface(factory, Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      CompositionLocalProvider(localA provides a.value, localB provides b.value) {
        Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit).background(Color.Red))
        }
      }
    }
    waitForIdle()
    assertThat(result).isEqualTo(1)
    runOnIdle { select.value = 1 }
    waitForIdle()
    assertThat(result).isEqualTo(2)
    val before = updates
    runOnIdle { a.value = 4 }
    waitForIdle()
    assertThat(updates).isEqualTo(before)
    runOnIdle { b.value = 5 }
    waitForIdle()
    assertThat(result).isEqualTo(5)
    runOnIdle { select.value = 2 }
    waitForIdle()
    val empty = updates
    runOnIdle {
      a.value = 6
      b.value = 7
    }
    waitForIdle()
    assertThat(updates).isEqualTo(empty)
    runOnIdle { select.value = 0 }
    waitForIdle()
    assertThat(result).isEqualTo(6)
  }

  @Test
  fun configuredSurface_retainedHandleResubscribesAfterAnchorReattachment() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    val active = mutableStateOf(true)
    val source = mutableStateOf(1)
    var updates = 0
    var result = 0
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    lateinit var dispatches: ArrayDeque<Runnable>
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
        override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
          updates++
          result = source.value
        }
        override fun HazeEffectDrawScope.draw(style: Unit) {
          drawInput()
        }
      }
    }
    owner.resolveSurfaces = {
      if (configured == null) {
        dispatches = holdNodeDispatches(anchor.surface.node)
        configured = anchor.surface.createConfiguredSurface(factory, Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      }
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        ReusableContentHost(active.value) {
          Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit).background(Color.Red))
        }
      }
    }
    waitForIdle()
    val original = checkNotNull(configured)
    assertThat(result).isEqualTo(1)
    mainClock.autoAdvance = false
    val beforeDetachUpdates = updates
    runOnIdle {
      assertThat(dispatches).isEmpty()
      Thread {
        Snapshot.withMutableSnapshot { source.value = 2 }
        Snapshot.sendApplyNotifications()
      }.apply {
        start()
        join()
      }
      assertThat(dispatches.size).isEqualTo(1)
      active.value = false
    }
    mainClock.advanceTimeByFrame()
    waitForIdle()
    assertThat(anchor.surface.node.isAttached).isFalse()
    val detachedUpdates = updates
    val detachedChanges = owner.changes
    assertThat(detachedUpdates).isEqualTo(beforeDetachUpdates)
    runOnIdle {
      while (dispatches.isNotEmpty()) dispatches.removeFirst().run()
    }
    repeat(3) { mainClock.advanceTimeByFrame() }
    waitForIdle()
    assertThat(updates).isEqualTo(detachedUpdates)
    assertThat(owner.changes).isEqualTo(detachedChanges)
    runOnIdle { active.value = true }
    mainClock.advanceTimeByFrame()
    waitForIdle()
    assertThat(configured).isSameInstanceAs(original)
    assertThat(result).isEqualTo(2)
    runOnIdle { source.value = 3 }
    mainClock.advanceTimeByFrame()
    waitForIdle()
    assertThat(result).isEqualTo(3)
  }

  @Test
  fun configuredSurface_declinedOutputWakesOnObservedState() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    val enabled = mutableStateOf(false)
    var active = false
    var prepares = 0
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererDrawHooks<Unit> {
        override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
          active = enabled.value
        }
        override fun shouldPrepareDraw(style: Unit): Boolean = active
        override fun HazeEffectRuntimeDrawScope.prepareDraw(style: Unit) {
          prepares++
        }
        override fun HazeEffectDrawScope.draw(style: Unit) {
          drawInput()
        }
      }
    }
    owner.resolveSurfaces = {
      configured = configured ?: anchor.surface.createConfiguredSurface(factory, Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit).background(Color.Red))
      }
    }
    waitForIdle()
    assertThat(prepares).isEqualTo(0)
    runOnIdle { enabled.value = true }
    waitForIdle()
    assertThat(prepares).isGreaterThan(0)
  }

  @Test
  fun configuredSurface_queuedSnapshotNotificationsRespectReplacementAndDisposal() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    val first = mutableStateOf(1)
    val second = mutableStateOf(2)
    var updates = 0
    var resolved = 0
    var ownerThread: Thread? = null
    var wrongThread = false
    var configured: HazeConfiguredEffectSurface<Int>? = null
    var registrationsBefore = 0
    val factory = HazeEffectFactory<Int> {
      object : HazeEffectRenderer<Int>, HazeEffectRendererLifecycle<Int> {
        override fun update(scope: HazeEffectLifecycleScope, style: Int, sampling: HazeSampling) {
          updates++
          if (ownerThread == null) ownerThread = Thread.currentThread()
          if (ownerThread !== Thread.currentThread()) wrongThread = true
          resolved = if (style == 0) first.value else second.value
        }
        override fun HazeEffectDrawScope.draw(style: Int) {
          drawInput()
        }
      }
    }
    owner.resolveSurfaces = {
      if (configured == null) {
        registrationsBefore = anchor.surface.node.configuredSurfaceCountForTest
        configured = anchor.surface.createConfiguredSurface(factory, 0, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      }
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit).background(Color.Red))
      }
    }
    waitForIdle()
    assertThat(resolved).isEqualTo(1)
    mainClock.autoAdvance = false
    var changesAfterReplacement = 0
    var updatesAfterReplacement = 0
    runOnIdle {
      Thread {
        Snapshot.withMutableSnapshot { first.value = 3 }
        Snapshot.sendApplyNotifications()
      }.apply {
        start()
        join()
      }
      checkNotNull(configured).update(1, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      changesAfterReplacement = owner.changes
      updatesAfterReplacement = updates
    }
    mainClock.advanceTimeByFrame()
    waitForIdle()
    assertThat(owner.changes).isEqualTo(changesAfterReplacement)
    assertThat(updates).isEqualTo(updatesAfterReplacement)
    assertThat(resolved).isEqualTo(2)
    val replacedUpdates = updates
    runOnIdle { first.value = 4 }
    mainClock.advanceTimeByFrame()
    waitForIdle()
    assertThat(updates).isEqualTo(replacedUpdates)
    runOnIdle { second.value = 5 }
    mainClock.advanceTimeByFrame()
    waitForIdle()
    assertThat(resolved).isEqualTo(5)
    runOnIdle {
      Thread {
        Snapshot.withMutableSnapshot { second.value = 6 }
        Snapshot.sendApplyNotifications()
      }.apply {
        start()
        join()
      }
      val node = anchor.surface.node
      assertThat(node.configuredSurfaceCountForTest).isEqualTo(registrationsBefore + 1)
      checkNotNull(configured).dispose()
      owner.resolveSurfaces = { emptyList() }
      assertThat(node.configuredSurfaceCountForTest, "configured registrations after disposal").isEqualTo(registrationsBefore)
    }
    val disposedUpdates = updates
    val disposedChanges = owner.changes
    mainClock.advanceTimeByFrame()
    waitForIdle()
    assertThat(updates).isEqualTo(disposedUpdates)
    assertThat(owner.changes).isEqualTo(disposedChanges)
    repeat(3) { mainClock.advanceTimeByFrame() }
    waitForIdle()
    assertThat(updates).isEqualTo(disposedUpdates)
    assertThat(owner.changes).isEqualTo(disposedChanges)
    assertThat(wrongThread).isFalse()
  }

  @Test
  fun configuredSurface_failedUpdateRetriesWithoutPublishingPartialConfiguration() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    val successful = mutableStateOf(1)
    val attempted = mutableStateOf(2)
    val successfulLocal = compositionLocalWithComputedDefaultOf { successful.value }
    val attemptedLocal = compositionLocalWithComputedDefaultOf { attempted.value }
    var shouldFail = false
    var result = 0
    var updates = 0
    lateinit var configured: HazeConfiguredEffectSurface<Int>
    val factory = HazeEffectFactory<Int> {
      object : HazeEffectRenderer<Int>, HazeEffectRendererLifecycle<Int> {
        override fun update(scope: HazeEffectLifecycleScope, style: Int, sampling: HazeSampling) {
          updates++
          val value = scope.currentValueOf(if (style == 1) successfulLocal else attemptedLocal)
          if (shouldFail) error("update failed")
          result = value
        }
        override fun HazeEffectDrawScope.draw(style: Int) {
          drawInput()
        }
      }
    }
    setContent {
      Box(Modifier.size(80.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit).background(Color.Red))
      }
    }
    waitForIdle()
    runOnIdle {
      configured = anchor.surface.createConfiguredSurface(factory, 1, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      shouldFail = true
      assertFailure { configured.update(2, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface)) }.isInstanceOf<IllegalStateException>()
      assertThat(result).isEqualTo(1)
      attempted.value = 5
      assertThat(configured.localsChangedForTest()).isFalse()
      successful.value = 6
      assertThat(configured.localsChangedForTest()).isTrue()
      shouldFail = false
      configured.update(1, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
    }
    waitForIdle()
    val baseline = updates
    runOnIdle { attempted.value = 8 }
    waitForIdle()
    assertThat(updates).isEqualTo(baseline)
    runOnIdle { successful.value = 7 }
    waitForIdle()
    assertThat(result).isEqualTo(7)
    runOnIdle { configured.dispose() }
  }

  @Test
  fun configuredSurface_failedInitialUpdateDisposesRendererAndAllowsFreshInstance() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    setContent {
      Box(Modifier.size(100.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit))
      }
    }
    waitForIdle()
    var detaches = 0
    var disposals = 0
    var attemptedUpdates = 0
    val attempted = mutableStateOf(1)
    val failing = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
        override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
          attemptedUpdates++
          attempted.value
          error("update failed")
        }
        override fun detach() {
          detaches++
        }
        override fun dispose() {
          disposals++
        }
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
      }
    }
    runOnIdle {
      val observersBefore = registeredSnapshotApplyObservers().size
      val registrationsBefore = anchor.surface.node.configuredSurfaceCountForTest
      assertFailure {
        anchor.surface.createConfiguredSurface(failing, Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
      }.isInstanceOf<IllegalStateException>()
      assertThat(registeredSnapshotApplyObservers().size).isEqualTo(observersBefore)
      assertThat(anchor.surface.node.configuredSurfaceCountForTest).isEqualTo(registrationsBefore)
    }
    assertThat(detaches).isEqualTo(1)
    assertThat(disposals).isEqualTo(1)
    runOnIdle { attempted.value = 2 }
    waitForIdle()
    assertThat(attemptedUpdates).isEqualTo(1)
    val freshState = mutableStateOf(1)
    var freshResult = 0
    val fresh = anchor.surface.createConfiguredSurface(
      HazeEffectFactory {
        object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
          override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
            freshResult = freshState.value
          }
          override fun HazeEffectDrawScope.draw(style: Unit) = Unit
        }
      },
      Unit,
      Rect(0f, 0f, 20f, 20f),
      listOf(anchor.surface),
    )
    waitForIdle()
    assertThat(freshResult).isEqualTo(1)
    runOnIdle { freshState.value = 3 }
    waitForIdle()
    assertThat(freshResult).isEqualTo(3)
    fresh.dispose()
  }

  @Test
  fun configuredSurface_attachFailurePreservesSuppressedCleanupFailures() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    setContent {
      Box(Modifier.size(100.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit))
      }
    }
    waitForIdle()
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
        override fun attach(scope: HazeEffectLifecycleScope) {
          error("attach")
        }
        override fun detach() {
          error("detach")
        }
        override fun dispose() {
          error("dispose")
        }
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
      }
    }
    val failure = runCatching {
      anchor.surface.createConfiguredSurface(factory, Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
    }.exceptionOrNull()
    assertThat(failure?.message).isEqualTo("attach")
    assertThat(failure?.suppressed?.map { it.message }).isEqualTo(listOf("detach", "dispose"))
  }

  @Test
  fun configuredSurface_lifecycleScope_doesNotExposeTheAnchorSurface() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val anchor = SurfaceFactory(owner)
    setContent {
      Box(Modifier.size(100.dp).then(OwnerElement(owner))) {
        Box(Modifier.size(20.dp).hazeEffect(anchor, HazeInput.Content, Unit))
      }
    }
    waitForIdle()
    val factory = HazeEffectFactory<Unit> {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit> {
        override fun attach(scope: HazeEffectLifecycleScope) {
          scope.surface
        }
        override fun HazeEffectDrawScope.draw(style: Unit) = Unit
      }
    }

    // The anchor member owns its own surface; a configured surface's scope must not hand it out.
    assertFailure {
      anchor.surface.createConfiguredSurface(factory, Unit, Rect(0f, 0f, 20f, 20f), listOf(anchor.surface))
    }.isInstanceOf<IllegalStateException>()
  }

  @Test
  fun nativeToPortableSwitch_drawsEffectWithinOneFrame() = runComposeUiTest {
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      val owner = SurfaceOwnerNode()
      val member = SurfaceFactory(owner)
      val state = HazeState()
      var configured: HazeConfiguredEffectSurface<Unit>? = null
      val ownerDrawsAtMemberDraw = mutableListOf<Int>()
      owner.resolveSurfaces = {
        configured = configured ?: member.surface.createConfiguredSurface(
          HazeEffectFactory {
            object : HazeEffectRenderer<Unit> {
              override fun HazeEffectDrawScope.draw(style: Unit) {
                ownerDrawsAtMemberDraw += owner.draws
                drawInput()
              }
            }
          },
          Unit, Rect(10f, 15f, 70f, 75f), listOf(member.surface),
        )
        listOf(checkNotNull(configured).surface)
      }
      setContent {
        Box(Modifier.size(160.dp).testTag("root").background(Color.White)) {
          Box(Modifier.size(160.dp).hazeSource(state).background(Color.Red))
          Box(Modifier.offset(20.dp, 10.dp).size(120.dp).then(OwnerElement(owner))) {
            Box(Modifier.offset(10.dp, 15.dp).size(60.dp).hazeEffect(member, HazeInput.Backdrop(state), Unit))
          }
        }
      }
      waitForIdle()
      // The Backdrop switched to its source fallback, which now asks the source to record.
      assertThat(state.areas.single().captureConsumerCount).isEqualTo(1)
      // The source records no layer while the Backdrop is native, so the first owner draw after the
      // switch can have no input. The accepted bound is that the effect first draws by the second
      // owner draw. This pins when it draws, not what the first frame contains.
      assertThat(ownerDrawsAtMemberDraw).isNotEmpty()
      assertThat(ownerDrawsAtMemberDraw.first()).isLessThanOrEqualTo(2)
      runOnIdle {
        configured?.dispose()
        owner.resolveSurfaces = null
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun configuredBackdropSourceFallback_nativeDisabled_drawCountSettlesAfterStartup() = runComposeUiTest {
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = false
    try {
      val owner = SurfaceOwnerNode()
      val first = SurfaceFactory(owner)
      val second = SurfaceFactory(owner)
      val state = HazeState()
      var rendererDraws = 0
      var configured: HazeConfiguredEffectSurface<Unit>? = null
      owner.resolveSurfaces = {
        configured = configured ?: first.surface.createConfiguredSurface(
          HazeEffectFactory {
            object : HazeEffectRenderer<Unit> {
              override fun HazeEffectDrawScope.draw(style: Unit) {
                rendererDraws++
                drawInput()
              }
            }
          },
          Unit, Rect(10f, 15f, 110f, 75f), listOf(first.surface, second.surface),
        )
        listOf(checkNotNull(configured).surface)
      }
      mainClock.autoAdvance = false
      setContent {
        Box(Modifier.size(160.dp).background(Color.White)) {
          Box(Modifier.size(160.dp).hazeSource(state).background(Color.Red))
          Box(Modifier.offset(20.dp, 10.dp).size(140.dp).then(OwnerElement(owner))) {
            Box(Modifier.offset(10.dp, 15.dp).size(30.dp).hazeEffect(first, HazeInput.Backdrop(state), Unit))
            Box(Modifier.offset(60.dp, 15.dp).size(30.dp).hazeEffect(second, HazeInput.Backdrop(state), Unit))
          }
        }
      }
      repeat(10) { mainClock.advanceTimeByFrame() }
      assertThat(rendererDraws).isGreaterThan(0)
      assertThat(state.areas.single().captureConsumerCount).isEqualTo(2)

      val ownerDraws = owner.draws
      val settledRendererDraws = rendererDraws
      repeat(10) { mainClock.advanceTimeByFrame() }
      assertThat(owner.draws).isEqualTo(ownerDraws)
      assertThat(rendererDraws).isEqualTo(settledRendererDraws)
      runOnIdle {
        configured?.dispose()
        owner.resolveSurfaces = null
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun configuredSources_deduplicatesSharedSelectedCaptureAlpha() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val state = HazeState()
    val input = HazeInput.Sources(state, HazeSourceSelection.All.where { it.key == "selected" })
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    owner.resolveSurfaces = {
      configured = configured ?: first.surface.createConfiguredSurface(
        HazeEffectFactory {
          object : HazeEffectRenderer<Unit> {
            override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
          }
        },
        Unit, Rect(10f, 15f, 80f, 45f), listOf(first.surface, second.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(160.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(160.dp).hazeSource(state, key = "selected").background(Color.Red.copy(alpha = 0.5f)))
        Box(Modifier.size(160.dp).hazeSource(state, key = "ignored").background(Color.Blue))
        Box(Modifier.size(160.dp).background(Color.White))
        Box(Modifier.offset(20.dp, 10.dp).size(120.dp).then(OwnerElement(owner))) {
          Box(Modifier.offset(10.dp, 15.dp).size(30.dp).hazeEffect(first, input, Unit))
          Box(Modifier.offset(50.dp, 15.dp).size(30.dp).hazeEffect(second, input, Unit))
        }
      }
    }
    val pixel = onNodeWithTag("root").captureToImage().toPixelMap()[65, 35]
    assertThat(pixel.red).isGreaterThan(0.95f)
    assertThat(pixel.green).isGreaterThan(0.45f)
    assertThat(pixel.green).isLessThan(0.55f)
    assertThat(pixel.blue).isGreaterThan(0.45f)
    runOnIdle {
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  @Test
  fun configuredSources_zeroSizeMemberWithSharedSelection_keepsMergedDraw() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val state = HazeState()
    val input = HazeInput.Sources(state, HazeSourceSelection.All.where { it.key == "selected" })
    val secondSize = mutableStateOf(0.dp)
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    var clusterDraws = 0
    owner.resolveSurfaces = {
      configured = configured ?: first.surface.createConfiguredSurface(
        HazeEffectFactory {
          object : HazeEffectRenderer<Unit> {
            override fun HazeEffectDrawScope.draw(style: Unit) {
              clusterDraws++
              drawInput()
            }
          }
        },
        Unit, Rect(10f, 15f, 80f, 45f), listOf(first.surface, second.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(160.dp).background(Color.White)) {
        Box(Modifier.size(160.dp).hazeSource(state, key = "selected").background(Color.Red))
        Box(Modifier.offset(20.dp, 10.dp).size(120.dp).then(OwnerElement(owner))) {
          Box(Modifier.offset(10.dp, 15.dp).size(30.dp).hazeEffect(first, input, Unit))
          Box(Modifier.offset(50.dp, 15.dp).size(secondSize.value).hazeEffect(second, input, Unit))
        }
      }
    }
    waitForIdle()
    assertThat(clusterDraws, "cluster draws while one member is zero-size").isGreaterThan(0)
    assertThat(first.draws).isEqualTo(0)
    val before = clusterDraws
    secondSize.value = 30.dp
    waitForIdle()
    assertThat(clusterDraws, "cluster keeps drawing once the member is drawable").isGreaterThan(before)
    assertThat(first.draws).isEqualTo(0)
    assertThat(second.draws).isEqualTo(0)
    runOnIdle {
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  @Test
  fun configuredSources_differentResolvedSelectionsDrawMembersSeparately() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val state = HazeState()
    // Equal Behind inputs select different sources under differently ordered ancestors.
    val input = HazeInput.Sources(state)
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    var clusterDraws = 0
    owner.resolveSurfaces = {
      configured = configured ?: first.surface.createConfiguredSurface(
        HazeEffectFactory {
          object : HazeEffectRenderer<Unit> {
            override fun HazeEffectDrawScope.draw(style: Unit) {
              clusterDraws++
              drawInput()
            }
          }
        },
        Unit, Rect(0f, 0f, 110f, 30f), listOf(first.surface, second.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(160.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(160.dp).hazeSource(state, zIndex = 0f).background(Color.Red))
        Box(Modifier.size(160.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(80.dp).hazeSource(state, zIndex = 1f)) {
            Box(Modifier.size(30.dp).hazeEffect(first, input, Unit))
          }
          Box(Modifier.offset(x = 80.dp).size(80.dp).hazeSource(state, zIndex = 2f)) {
            Box(Modifier.size(30.dp).hazeEffect(second, input, Unit))
          }
        }
      }
    }
    waitForIdle()
    assertThat(clusterDraws).isEqualTo(0)
    assertThat(first.draws).isGreaterThan(0)
    assertThat(second.draws).isGreaterThan(0)
    runOnIdle {
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  @Test
  fun configuredSurface_respectsMembersDisabledLayerExpansion() {
    for (expand in listOf(true, false)) {
      assertThat(configuredLayerOrigin(expand), "expandLayerBounds=$expand")
        .isEqualTo(if (expand) Offset(-10f, -10f) else Offset.Zero)
    }
  }

  private fun configuredLayerOrigin(expand: Boolean): Offset? {
    var origin: Offset? = null
    runComposeUiTest {
      val owner = SurfaceOwnerNode()
      val first = SurfaceFactory(owner)
      val second = SurfaceFactory(owner)
      var configured: HazeConfiguredEffectSurface<Unit>? = null
      owner.resolveSurfaces = {
        configured = configured ?: first.surface.createConfiguredSurface(
          HazeEffectFactory {
            object : HazeEffectRenderer<Unit> {
              override fun HazeEffectLayoutScope.calculateLayerBounds(style: Unit): Rect = modifierBounds.inflate(10f)
              override fun HazeEffectDrawScope.draw(style: Unit) {
                // The runtime scope reports the layer origin relative to the configured bounds.
                origin = Offset.Zero - modifierBounds.topLeft
              }
            }
          },
          Unit, Rect(0f, 0f, 60f, 30f), listOf(first.surface, second.surface),
        )
        listOf(checkNotNull(configured).surface)
      }
      setContent {
        Box(Modifier.size(100.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(30.dp).hazeEffect(first, HazeInput.Content, Unit, expandLayerBounds = expand))
          Box(Modifier.offset(x = 30.dp).size(30.dp).hazeEffect(second, HazeInput.Content, Unit, expandLayerBounds = expand))
        }
      }
      waitForIdle()
      runOnIdle {
        configured?.dispose()
        owner.resolveSurfaces = null
      }
    }
    return origin
  }

  @Test
  fun relocatedSources_drawBehindChildren_andRestoreOnRelease() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val state = HazeState()
    setContent {
      Box(Modifier.size(160.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(160.dp).hazeSource(state).background(Color.Red))
        Box(Modifier.fillMaxSize().background(Color.White))
        Box(Modifier.offset(20.dp, 10.dp).size(120.dp).then(OwnerElement(owner))) {
          Box(Modifier.offset(10.dp, 15.dp).size(60.dp).hazeEffect(factory, HazeInput.Sources(state), Unit)) {
            Box(Modifier.size(10.dp).background(Color.Blue))
          }
        }
      }
    }
    var pixels = onNodeWithTag("root").captureToImage().toPixelMap()
    assertThat(pixels[55, 50]).isEqualTo(Color.Red)
    assertThat(pixels[35, 30]).isEqualTo(Color.Blue)
    assertThat(factory.surface.boundsInOwner()).isEqualTo(Rect(10f, 15f, 70f, 75f))
    factory.surface.relocateTo(null)
    waitForIdle()
    pixels = onNodeWithTag("root").captureToImage().toPixelMap()
    assertThat(pixels[55, 50]).isEqualTo(Color.Red)
    assertThat(owner.releases).isEqualTo(1)
  }

  @Test
  fun relocatedContent_capturesEachMembersOwnPixels_andReplaysChildrenOnce() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val red = SurfaceFactory(owner, spill = true)
    val blue = SurfaceFactory(owner, spill = true)
    var redChildDraws = 0
    var blueChildDraws = 0
    var redBefore = 0
    var blueBefore = 0
    val recordedCounts = mutableListOf<Pair<Int, Int>>()
    owner.beforeRecord = {
      redBefore = redChildDraws
      blueBefore = blueChildDraws
    }
    owner.afterRecord = { recordedCounts += (redChildDraws - redBefore) to (blueChildDraws - blueBefore) }
    setContent {
      Box(Modifier.size(160.dp).testTag("root").background(Color.White).then(OwnerElement(owner))) {
        Box(
          Modifier.offset(10.dp, 10.dp).size(20.dp).hazeEffect(red, HazeInput.Content, Unit).drawWithContent {
            redChildDraws++
            drawContent()
          }.background(Color.Red),
        )
        Box(
          Modifier.offset(10.dp, 70.dp).size(20.dp).hazeEffect(blue, HazeInput.Content, Unit).drawWithContent {
            blueChildDraws++
            drawContent()
          }.background(Color.Blue),
        )
      }
    }
    val pixels = onNodeWithTag("root").captureToImage().toPixelMap()
    // Material copies each own-content capture beside the member; children replay at original bounds.
    assertThat(pixels[20, 20]).isEqualTo(Color.Red)
    assertThat(pixels[60, 20]).isEqualTo(Color.Red)
    assertThat(pixels[20, 80]).isEqualTo(Color.Blue)
    assertThat(pixels[60, 80]).isEqualTo(Color.Blue)
    assertThat(red.draws).isGreaterThan(0)
    assertThat(blue.draws).isGreaterThan(0)
    assertThat(redChildDraws).isGreaterThan(0)
    assertThat(blueChildDraws).isGreaterThan(0)
    for ((redCount, blueCount) in recordedCounts) {
      assertThat(redCount, "a member's own Content records at most once per owner frame").isLessThan(2)
      assertThat(blueCount, "replay does not execute member content again").isLessThan(2)
    }
  }

  @Test
  fun relocatedMember_notifiesOwnerOnlyWhenItsSurfaceGeometryChanges() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val state = HazeState()
    val groupX = mutableStateOf(0)
    val memberX = mutableStateOf(10)
    setContent {
      Box(Modifier.size(200.dp).background(Color.White)) {
        Box(Modifier.size(200.dp).hazeSource(state).background(Color.Red))
        Box(Modifier.offset { IntOffset(groupX.value, 10) }.size(120.dp).then(OwnerElement(owner))) {
          Box(
            Modifier.offset { IntOffset(memberX.value, 15) }.size(60.dp)
              .hazeEffect(factory, HazeInput.Sources(state), Unit),
          )
        }
      }
    }
    waitForIdle()

    // The owner and its member move together: the member is re-placed, but its bounds in the owner
    // and its layer bounds are unchanged.
    var changes = owner.changes
    groupX.value = 30
    waitForIdle()
    assertThat(owner.changes).isEqualTo(changes)

    changes = owner.changes
    val placements = owner.placementChanges
    val fullChanges = owner.fullChanges
    memberX.value = 20
    waitForIdle()
    assertThat(owner.changes).isGreaterThan(changes)
    assertThat(owner.placementChanges).isGreaterThan(placements)
    assertThat(owner.fullChanges).isEqualTo(fullChanges)
    assertThat(factory.surface.boundsInOwner()?.left).isEqualTo(20f)
  }

  @Test
  fun relocatedLayeredContentUpdate_redrawsOwnerWithoutSurfaceChange() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val tick = mutableIntStateOf(0)
    setContent {
      Box(Modifier.size(100.dp).background(Color.White).then(OwnerElement(owner))) {
        // The layer keeps the member's content invalidation from reaching the owner's draw.
        Box(Modifier.size(60.dp).graphicsLayer()) {
          Box(
            Modifier.size(40.dp)
              .hazeEffect(factory, HazeInput.Content, Unit)
              .drawBehind {
                tick.intValue
                drawRect(Color.Red)
              },
          )
        }
      }
    }
    waitForIdle()
    mainClock.autoAdvance = false
    repeat(3) { mainClock.advanceTimeByFrame() }
    val draws = owner.draws
    val fullChanges = owner.fullChanges

    tick.intValue++
    repeat(4) { mainClock.advanceTimeByFrame() }

    assertThat(owner.draws, "the owner redraws the member's new content").isEqualTo(draws + 1)
    assertThat(owner.fullChanges, "content alone does not change the surface").isEqualTo(fullChanges)
  }

  @Test
  fun relocatedMember_sizeScaleAndRotation_reportFullChanges() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val state = HazeState()
    val width = mutableStateOf(60)
    val scale = mutableStateOf(1f)
    val rotation = mutableStateOf(0f)
    setContent {
      Box(Modifier.size(200.dp)) {
        Box(Modifier.size(200.dp).hazeSource(state).background(Color.Red))
        Box(Modifier.size(200.dp).then(OwnerElement(owner))) {
          Box(
            Modifier.offset(40.dp, 40.dp).size(width.value.dp, 60.dp).graphicsLayer {
              scaleX = scale.value
              scaleY = scale.value
              rotationZ = rotation.value
            }.hazeEffect(factory, HazeInput.Sources(state), Unit),
          )
        }
      }
    }
    waitForIdle()
    var full = owner.fullChanges
    runOnIdle { width.value = 70 }
    waitForIdle()
    assertThat(owner.fullChanges, "size change").isGreaterThan(full)
    runOnIdle { width.value = 60 }
    waitForIdle()
    full = owner.fullChanges
    runOnIdle { scale.value = 0.8f }
    waitForIdle()
    assertThat(owner.fullChanges, "graphics-layer scale change").isGreaterThan(full)
    runOnIdle { scale.value = 1f }
    waitForIdle()
    full = owner.fullChanges
    // A square's 90-degree rotation leaves its local size and bounding rectangle unchanged.
    runOnIdle { rotation.value = 90f }
    waitForIdle()
    assertThat(owner.fullChanges, "graphics-layer rotation change").isGreaterThan(full)
  }

  @Test
  fun relocatedMember_sourceSelectionAndInputPolicy_reportFullChangesAtEqualBounds() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val state = HazeState()
    val picked = mutableStateOf("red")
    val retention = mutableStateOf<HazeSourceRetention>(HazeSourceRetention.KeepLastFrame)
    val x = mutableStateOf(10)
    val selection = HazeSourceSelection.All.where { it.key == picked.value }
    setContent {
      Box(Modifier.size(120.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(120.dp).hazeSource(state, key = "red").background(Color.Red))
        Box(Modifier.size(120.dp).hazeSource(state, key = "blue").background(Color.Blue))
        Box(Modifier.size(120.dp).background(Color.White))
        Box(Modifier.size(120.dp).then(OwnerElement(owner))) {
          Box(Modifier.offset { IntOffset(x.value, 10) }.size(60.dp).hazeEffect(factory, HazeInput.Sources(state, selection, retention.value), Unit))
        }
      }
    }
    waitForIdle()
    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[30, 30]).isEqualTo(Color.Red)
    var full = owner.fullChanges
    runOnIdle { picked.value = "blue" }
    waitForIdle()
    assertThat(owner.fullChanges).isGreaterThan(full)
    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[30, 30]).isEqualTo(Color.Blue)
    full = owner.fullChanges
    runOnIdle {
      retention.value = HazeSourceRetention.ClearWhenUnavailable
      x.value = 20
    }
    waitForIdle()
    assertThat(owner.fullChanges, "input policy change must survive a same-frame placement").isGreaterThan(full)
    assertThat(factory.surface.boundsInOwner()?.left).isEqualTo(20f)
  }

  @Test
  fun relocatedMember_layeredGroupMovedOverStaticSourceUpdatesPixels() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val state = HazeState()
    val groupX = mutableStateOf(0)
    setContent {
      Box(Modifier.size(160.dp).testTag("root").background(Color.White)) {
        Box(Modifier.size(60.dp).hazeSource(state).background(Color.Red))
        Box(Modifier.fillMaxSize().background(Color.White))
        // Layers keep the owner's recorded draw when the group moves: only the member is placed again
        // relative to the source, while its transform in the owner is unchanged.
        Box(Modifier.offset { IntOffset(groupX.value, 0) }.graphicsLayer {}.size(120.dp)) {
          Box(Modifier.size(120.dp).then(OwnerElement(owner))) {
            Box(Modifier.graphicsLayer {}.size(60.dp).hazeEffect(factory, HazeInput.Sources(state), Unit))
          }
        }
      }
    }
    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[30, 30]).isEqualTo(Color.Red)

    groupX.value = 60
    waitForIdle()

    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[90, 30]).isEqualTo(Color.White)
  }

  @Test
  fun relocatedMember_layeredCrossWindowSourceChangeRedrawsOwner() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val state = HazeState()
    val sourceColor = mutableStateOf(Color.Red)
    val sourceWindow = createTestWindow("SourceWindow")
    val effectWindow = createTestWindow("EffectWindow")
    try {
      setContent {
        Box(Modifier.size(160.dp).testTag("root").background(Color.White)) {
          CompositionLocalProvider(LocalAwtWindow provides sourceWindow) {
            Box(Modifier.size(60.dp).hazeSource(state).background(sourceColor.value))
          }
          // Hides the source so only the owner's recorded member output shows its color.
          Box(Modifier.fillMaxSize().background(Color.White))
          CompositionLocalProvider(LocalAwtWindow provides effectWindow) {
            Box(Modifier.size(120.dp).then(OwnerElement(owner))) {
              // The layer stands in for AnimatedVisibility: the member can redraw
              // without redrawing the owner.
              Box(Modifier.graphicsLayer {}.size(60.dp).hazeEffect(factory, HazeInput.Sources(state), Unit))
            }
          }
        }
      }
      waitForIdle()

      assertThat(state.areas.single().preDrawListeners).isNotEmpty()
      assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[30, 30]).isEqualTo(Color.Red)
      val before = owner.draws

      mainClock.advanceTimeByFrame()
      mainClock.advanceTimeByFrame()
      waitForIdle()
      assertThat(owner.draws).isEqualTo(before)

      sourceColor.value = Color.Blue
      waitForIdle()

      assertThat(owner.draws).isGreaterThan(before)
      assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[30, 30]).isEqualTo(Color.Blue)
    } finally {
      sourceWindow.dispose()
      effectWindow.dispose()
    }
  }

  @Test
  fun configuredSurface_unchangedMembersReuseTheInputSnapshotAcrossDraws() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val state = HazeState()
    val snapshots = mutableListOf<HazeEffectInputSnapshot>()
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    owner.resolveSurfaces = {
      configured = configured ?: first.surface.createConfiguredSurface(
        HazeEffectFactory {
          object : HazeEffectRenderer<Unit> {
            override fun HazeEffectDrawScope.draw(style: Unit) {
              snapshots.add(checkNotNull((this as HazeEffectRuntimeDrawScope).inputSnapshot))
              drawInput()
            }
          }
        },
        Unit, Rect(0f, 0f, 110f, 30f), listOf(first.surface, second.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(160.dp).background(Color.White)) {
        Box(Modifier.size(60.dp).hazeSource(state).background(Color.Red))
        Box(Modifier.size(160.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(30.dp).hazeEffect(first, HazeInput.Sources(state), Unit))
          Box(Modifier.offset(x = 80.dp).size(30.dp).hazeEffect(second, HazeInput.Sources(state), Unit))
        }
      }
    }
    waitForIdle()
    val drawsBefore = snapshots.size

    // Nothing the cluster reads has changed, so the owner's next draws find the same inputs.
    repeat(2) {
      runOnIdle { owner.redraw() }
      waitForIdle()
    }

    assertThat(snapshots.size, "cluster draws").isGreaterThan(drawsBefore + 1)
    assertThat(snapshots.last()).isSameInstanceAs(snapshots[snapshots.size - 2])
    assertThat(snapshots.last()).isSameInstanceAs(snapshots[drawsBefore - 1])
    runOnIdle {
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  @Test
  fun configuredSurface_inputSnapshotChangesWhenCrossWindowCaptureGenerationAdvances() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val state = HazeState()
    val layerAlpha = mutableFloatStateOf(1f)
    val snapshots = mutableListOf<HazeEffectInputSnapshot>()
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    owner.resolveSurfaces = {
      configured = configured ?: first.surface.createConfiguredSurface(
        HazeEffectFactory {
          object : HazeEffectRenderer<Unit> {
            override fun HazeEffectDrawScope.draw(style: Unit) {
              snapshots.add(checkNotNull((this as HazeEffectRuntimeDrawScope).inputSnapshot))
              drawInput()
            }
          }
        },
        Unit, Rect(0f, 0f, 110f, 30f), listOf(first.surface, second.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    val sourceWindow = createTestWindow("SourceWindow")
    val effectWindow = createTestWindow("EffectWindow")
    try {
      setContent {
        Box(Modifier.size(160.dp).background(Color.White)) {
          CompositionLocalProvider(LocalAwtWindow provides sourceWindow) {
            Box(Modifier.size(60.dp).hazeSource(state)) {
              // Changing this layer leaves the source's contentVersion unchanged.
              Box(Modifier.fillMaxSize().graphicsLayer { alpha = layerAlpha.floatValue }.background(Color.Red))
            }
          }
          CompositionLocalProvider(LocalAwtWindow provides effectWindow) {
            Box(Modifier.size(160.dp).then(OwnerElement(owner))) {
              Box(Modifier.size(30.dp).hazeEffect(first, HazeInput.Sources(state), Unit))
              Box(Modifier.offset(x = 80.dp).size(30.dp).hazeEffect(second, HazeInput.Sources(state), Unit))
            }
          }
        }
      }
      waitForIdle()

      val area = state.areas.single()
      val before = snapshots.last()
      val versionBefore = area.contentVersion
      val sizeBefore = area.size
      val drawsBefore = snapshots.size

      layerAlpha.floatValue = 0f
      mainClock.advanceTimeByFrame()
      mainClock.advanceTimeByFrame()
      waitForIdle()

      assertThat(area.contentVersion, "contentVersion").isEqualTo(versionBefore)
      assertThat(area.size, "size").isEqualTo(sizeBefore)
      assertThat(snapshots.size, "cluster draws").isGreaterThan(drawsBefore)
      assertThat(snapshots.last()).isNotEqualTo(before)
    } finally {
      runOnIdle {
        configured?.dispose()
        owner.resolveSurfaces = null
      }
      sourceWindow.dispose()
      effectWindow.dispose()
    }
  }

  @Test
  fun relocatedSources_movedSelectedSourceUpdatesPixelsWithoutSelectingSibling() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val state = HazeState()
    val offset = mutableStateOf(0.dp)
    val selection = HazeSourceSelection.All.where { it.key == "picked" }
    setContent {
      Box(Modifier.size(160.dp).testTag("root").background(Color.White)) {
        Box(Modifier.offset(offset.value, 0.dp).size(60.dp).hazeSource(state, key = "picked").background(Color.Red))
        Box(Modifier.fillMaxSize().hazeSource(state, key = "ignored").background(Color.Blue))
        Box(Modifier.fillMaxSize().background(Color.White))
        Box(Modifier.offset(20.dp, 10.dp).size(120.dp).then(OwnerElement(owner))) {
          Box(Modifier.offset(10.dp, 15.dp).size(60.dp).hazeEffect(factory, HazeInput.Sources(state, selection), Unit))
        }
      }
    }
    var pixels = onNodeWithTag("root").captureToImage().toPixelMap()
    assertThat(pixels[40, 40]).isEqualTo(Color.Red)
    assertThat(pixels[70, 40]).isEqualTo(Color.White)
    offset.value = 60.dp
    waitForIdle()
    pixels = onNodeWithTag("root").captureToImage().toPixelMap()
    assertThat(pixels[40, 40]).isEqualTo(Color.White)
    assertThat(pixels[70, 40]).isEqualTo(Color.Red)
  }

  @Test
  fun relocatedSources_keepLastFrameRetainsOutput_andMemberDetachReleasesOwner() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner, retainedColor = Color.Blue)
    val state = HazeState()
    val source = mutableStateOf(true)
    val member = mutableStateOf(true)
    setContent {
      Box(Modifier.size(100.dp).testTag("root").background(Color.White)) {
        if (source.value) Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
        Box(Modifier.fillMaxSize().background(Color.White))
        Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
          if (member.value) Box(Modifier.fillMaxSize().hazeEffect(factory, HazeInput.Sources(state), Unit))
        }
      }
    }
    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[50, 50]).isEqualTo(Color.Blue)
    source.value = false
    waitForIdle()
    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[50, 50]).isEqualTo(Color.Blue)
    member.value = false
    waitForIdle()
    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[50, 50]).isEqualTo(Color.White)
    assertThat(owner.releases).isEqualTo(1)
    assertThat(owner.surfaces.size).isEqualTo(0)
  }

  @Test
  fun relocatedSources_respectsUnavailableSourceRetention() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val factory = SurfaceFactory(owner)
    val state = HazeState()
    val present = mutableStateOf(true)
    setContent {
      Box(Modifier.size(100.dp).testTag("root").background(Color.White)) {
        if (present.value) Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
        Box(Modifier.fillMaxSize().background(Color.White))
        Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
          Box(Modifier.fillMaxSize().hazeEffect(factory, HazeInput.Sources(state, retention = HazeSourceRetention.ClearWhenUnavailable), Unit))
        }
      }
    }
    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[50, 50]).isEqualTo(Color.Red)
    present.value = false
    waitForIdle()
    assertThat(onNodeWithTag("root").captureToImage().toPixelMap()[50, 50]).isEqualTo(Color.White)
  }

  @Test
  fun relocatedSources_clearWhenUnavailableWithoutSources_portableBatchDoesNotPrepare() =
    clearWhenUnavailableWithoutSources(withBackdropNeighbour = false)

  @Test
  fun relocatedSources_clearWhenUnavailableWithoutSources_footprintBatchDoesNotPrepare() =
    clearWhenUnavailableWithoutSources(withBackdropNeighbour = true)

  private fun clearWhenUnavailableWithoutSources(withBackdropNeighbour: Boolean) = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    val state = HazeState()
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
          Box(Modifier.fillMaxSize().hazeEffect(member, HazeInput.Sources(state, retention = HazeSourceRetention.ClearWhenUnavailable), Unit))
          // A Backdrop member routes the batch through footprints instead of portable preparation.
          if (withBackdropNeighbour) Box(Modifier.size(20.dp).hazeEffect(SurfaceFactory(owner), HazeInput.Backdrop(), Unit))
        }
      }
    }
    waitForIdle()
    runOnIdle {
      member.prepares = 0
      member.draws = 0
      member.clears = 0
      owner.draws = 0
    }
    repeat(3) {
      runOnIdle { owner.redraw() }
      waitForIdle()
    }
    runOnIdle {
      assertThat(owner.draws).isGreaterThanOrEqualTo(3)
      assertThat(member.prepares).isEqualTo(0)
      assertThat(member.draws).isEqualTo(0)
      // The member still reaches the sourceless clear, so it was drawn rather than skipped.
      assertThat(member.clears).isGreaterThan(0)
    }
  }

  @OptIn(ExperimentalHazeApi::class)
  @Test
  fun drawableContentLayer_subpixelLogicalBoundsAgreeForBuiltInAndConfigured() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    val state = HazeState()
    var builtIn: HazeEffectNode? = null
    setContent {
      Box(Modifier.size(160.dp).background(Color.White)) {
        Box(
          Modifier.size(60.dp).hazeSource(state, inputSharing = HazeInputSharing.Always, inputSharingOutsets = LayerOutsets(4.dp)).background(Color.Red),
        )
        Box(Modifier.size(60.dp).hazeEffect(HazeEffectFactory<Unit> { DrawableInputRenderer() }, HazeInput.Sources(state), Unit).captureEffectNode { builtIn = it })
        Box(Modifier.size(160.dp).then(OwnerElement(owner))) {
          Box(Modifier.size(60.dp).hazeEffect(member, HazeInput.Sources(state), Unit))
        }
      }
    }
    waitForIdle()
    val node = checkNotNull(builtIn)
    val memberNode = member.surface.node
    val area = state.areas.single()
    val layer = checkNotNull(area.contentLayer)
    assertThat(area.inputBounds, "recorded input bounds").isNotNull()
    fun configuredAreas() = memberNode.surfaceRelocation.inputEntries(owner.surfaceCoordinates)?.map { it.area }.orEmpty()

    runOnIdle {
      area.size = Size(0.4f, 60f)
      assertThat(area.drawableContentLayer, "accessor with sub-pixel bounds").isNull()
      assertThat(node.hasDrawableSourceLayers(), "built-in preflight with sub-pixel bounds").isFalse()
      assertThat(configuredAreas(), "configured entries with sub-pixel bounds").isEmpty()
      area.size = Size(0.6f, 60f)
      assertThat(area.drawableContentLayer, "accessor once bounds round to a pixel").isSameInstanceAs(layer)
      assertThat(node.hasDrawableSourceLayers(), "built-in preflight once bounds round to a pixel").isTrue()
      assertThat(configuredAreas(), "configured entries once bounds round to a pixel").contains(area)
    }
  }

  @OptIn(ExperimentalHazeApi::class)
  @Test
  fun drawableSourceTransitions_builtInAndConfiguredAgreeForBothRetentions() {
    for (retention in listOf(HazeSourceRetention.KeepLastFrame, HazeSourceRetention.ClearWhenUnavailable)) {
      for (configuredPath in listOf(false, true)) {
        drawableSourceTransitions(retention, configuredPath)
      }
    }
  }

  @OptIn(ExperimentalHazeApi::class)
  private fun drawableSourceTransitions(retention: HazeSourceRetention, configuredPath: Boolean) = runComposeUiTest {
    val label = "$retention configured=$configuredPath"
    val owner = SurfaceOwnerNode()
    val member = SurfaceFactory(owner)
    val renderer = DrawableInputRenderer()
    val state = HazeState()
    val input = HazeInput.Sources(state, retention = retention)
    val sourceSize = mutableStateOf(60.dp)
    val sourcePresent = mutableStateOf(true)
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    owner.resolveSurfaces = {
      configured = configured ?: member.surface.createConfiguredSurface(
        HazeEffectFactory<Unit> { renderer }, Unit, Rect(0f, 0f, 60f, 60f), listOf(member.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(160.dp).background(Color.White)) {
        if (configuredPath) {
          Box(Modifier.size(160.dp).then(OwnerElement(owner))) {
            Box(Modifier.size(60.dp).hazeEffect(member, input, Unit))
          }
        } else {
          Box(Modifier.size(60.dp).hazeEffect(HazeEffectFactory<Unit> { renderer }, input, Unit))
        }
        if (sourcePresent.value) {
          Box(
            Modifier.size(sourceSize.value).hazeSource(state, inputSharing = HazeInputSharing.Always, inputSharingOutsets = LayerOutsets(4.dp)).background(Color.Red),
          )
        }
      }
    }
    fun assertAgreement() {
      assertThat(renderer.disagreements, "$label draws where hasDrawableInput differs from inputSnapshot").isEqualTo(0)
    }
    waitForIdle()
    assertThat(renderer.draws.lastOrNull(), "$label appears").isNotNull().isTrue()
    assertAgreement()

    fun assertUnavailable(phase: String, makeUnavailable: () -> Unit) {
      val clears = renderer.clears
      val drawsBefore = renderer.draws.size
      makeUnavailable()
      waitForIdle()
      assertAgreement()
      val later = renderer.draws.drop(drawsBefore)
      assertThat(later, "$label $phase: no drawable draw while unavailable").doesNotContain(true)
      if (retention == HazeSourceRetention.KeepLastFrame) {
        assertThat(renderer.clears, "$label $phase keeps retained output").isEqualTo(clears)
        assertThat(later, "$label $phase keeps drawing retained output").isNotEmpty()
      } else {
        assertThat(renderer.clears, "$label $phase clears retained output").isGreaterThan(clears)
      }
    }

    assertUnavailable("vanish") { sourceSize.value = 0.dp }
    val drawsBeforeReappear = renderer.draws.size
    sourceSize.value = 60.dp
    waitForIdle()
    assertAgreement()
    assertThat(renderer.draws.drop(drawsBeforeReappear), "$label reappears").contains(true)
    assertUnavailable("release") { sourcePresent.value = false }
    runOnIdle {
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  @Test
  fun configuredSources_clearWhenUnavailableWithoutSources_doesNotPrepare() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val cluster = DrawableInputRenderer()
    val state = HazeState()
    val input = HazeInput.Sources(state, retention = HazeSourceRetention.ClearWhenUnavailable)
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    owner.resolveSurfaces = {
      configured = configured ?: first.surface.createConfiguredSurface(
        HazeEffectFactory<Unit> { cluster },
        Unit,
        Rect(0f, 0f, 100f, 100f),
        listOf(first.surface, second.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
          Box(Modifier.size(50.dp).hazeEffect(first, input, Unit))
          Box(Modifier.size(50.dp).hazeEffect(second, input, Unit))
        }
      }
    }
    waitForIdle()
    runOnIdle {
      cluster.prepares = 0
      cluster.draws.clear()
      cluster.clears = 0
      owner.draws = 0
    }
    repeat(3) {
      runOnIdle { owner.redraw() }
      waitForIdle()
    }
    runOnIdle {
      assertThat(owner.draws).isGreaterThanOrEqualTo(3)
      assertThat(cluster.prepares).isEqualTo(0)
      assertThat(cluster.draws).isEmpty()
      assertThat(cluster.clears).isGreaterThan(0)
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  @Test
  fun configuredBackdropFallback_clearWhenUnavailableWithoutSources_preparesClearsAndSkipsDraw() = runComposeUiTest {
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = false
    try {
      val owner = SurfaceOwnerNode()
      val first = SurfaceFactory(owner)
      val second = SurfaceFactory(owner)
      val cluster = DrawableInputRenderer()
      val state = HazeState()
      val input = HazeInput.Backdrop(
        fallback = HazeInput.Sources(state, retention = HazeSourceRetention.ClearWhenUnavailable),
      )
      var configured: HazeConfiguredEffectSurface<Unit>? = null
      owner.resolveSurfaces = {
        configured = configured ?: first.surface.createConfiguredSurface(
          HazeEffectFactory<Unit> { cluster },
          Unit,
          Rect(0f, 0f, 100f, 100f),
          listOf(first.surface, second.surface),
        )
        listOf(checkNotNull(configured).surface)
      }
      setContent {
        Box(Modifier.size(100.dp)) {
          Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
            Box(Modifier.size(50.dp).hazeEffect(first, input, Unit))
            Box(Modifier.size(50.dp).hazeEffect(second, input, Unit))
          }
        }
      }
      waitForIdle()
      runOnIdle {
        cluster.prepares = 0
        cluster.draws.clear()
        cluster.clears = 0
        owner.draws = 0
      }
      repeat(3) {
        runOnIdle { owner.redraw() }
        waitForIdle()
      }
      runOnIdle {
        assertThat(owner.draws).isGreaterThanOrEqualTo(3)
        assertThat(cluster.prepares).isGreaterThanOrEqualTo(3)
        assertThat(cluster.draws).isEmpty()
        assertThat(cluster.clears).isGreaterThan(0)
        configured?.dispose()
        owner.resolveSurfaces = null
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
    }
  }

  @Test
  fun configuredSources_clearWhenUnavailable_transitionsSourceAvailability() {
    for (merged in listOf(false, true)) {
      clearWhenUnavailableSourceTransitions(merged)
    }
  }

  private fun clearWhenUnavailableSourceTransitions(merged: Boolean) = runComposeUiTest {
    val label = "merged=$merged"
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val cluster = DrawableInputRenderer()
    val state = HazeState()
    val input = HazeInput.Sources(state, retention = HazeSourceRetention.ClearWhenUnavailable)
    val sourcePresent = mutableStateOf(false)
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    if (merged) {
      owner.resolveSurfaces = {
        configured = configured ?: first.surface.createConfiguredSurface(
          HazeEffectFactory<Unit> { cluster },
          Unit,
          Rect(0f, 0f, 100f, 100f),
          listOf(first.surface, second.surface),
        )
        listOf(checkNotNull(configured).surface)
      }
    }
    fun prepares() = if (merged) cluster.prepares else first.prepares
    fun draws() = if (merged) cluster.draws.size else first.draws
    fun clears() = if (merged) cluster.clears else first.clears

    setContent {
      Box(Modifier.size(100.dp)) {
        if (sourcePresent.value) {
          Box(Modifier.fillMaxSize().hazeSource(state).background(Color.Red))
        }
        Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
          Box(Modifier.size(50.dp).hazeEffect(first, input, Unit))
          if (merged) {
            Box(Modifier.size(50.dp).hazeEffect(second, input, Unit))
          }
        }
      }
    }
    waitForIdle()
    runOnIdle {
      assertThat(prepares(), "$label initial prepares").isEqualTo(0)
      assertThat(draws(), "$label initial draws").isEqualTo(0)
      assertThat(clears(), "$label initial clears").isGreaterThan(0)
    }

    sourcePresent.value = true
    waitForIdle()
    runOnIdle {
      assertThat(prepares(), "$label after source added prepares").isGreaterThan(0)
      assertThat(draws(), "$label after source added draws").isGreaterThan(0)
      if (merged) {
        assertThat(cluster.draws, "$label after source added drawable").contains(true)
      }
    }

    var preparesBeforeRemoval = 0
    var drawsBeforeRemoval = 0
    var clearsBeforeRemoval = 0
    runOnIdle {
      preparesBeforeRemoval = prepares()
      drawsBeforeRemoval = draws()
      clearsBeforeRemoval = clears()
    }
    sourcePresent.value = false
    waitForIdle()
    runOnIdle {
      assertThat(prepares(), "$label removal frame prepares").isEqualTo(preparesBeforeRemoval)
      assertThat(draws(), "$label removal frame draws").isEqualTo(drawsBeforeRemoval)
      assertThat(clears(), "$label removal frame clears").isGreaterThan(clearsBeforeRemoval)
    }
    repeat(2) {
      runOnIdle { owner.redraw() }
      waitForIdle()
    }
    runOnIdle {
      assertThat(prepares(), "$label sourceless redraw prepares").isEqualTo(preparesBeforeRemoval)
      assertThat(draws(), "$label sourceless redraw draws").isEqualTo(drawsBeforeRemoval)
      assertThat(clears(), "$label sourceless redraw clears").isGreaterThan(clearsBeforeRemoval)
    }

    var preparesBeforeReturn = 0
    var drawsBeforeReturn = 0
    runOnIdle {
      preparesBeforeReturn = prepares()
      drawsBeforeReturn = draws()
    }
    sourcePresent.value = true
    waitForIdle()
    runOnIdle {
      assertThat(prepares(), "$label after source return prepares").isGreaterThan(preparesBeforeReturn)
      assertThat(draws(), "$label after source return draws").isGreaterThan(drawsBeforeReturn)
      if (merged) {
        assertThat(cluster.draws.drop(drawsBeforeReturn), "$label after source return drawable").contains(true)
      }
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  @Test
  fun configuredSources_keepLastFrameWithoutSources_stillPrepares() = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val cluster = DrawableInputRenderer()
    val state = HazeState()
    val input = HazeInput.Sources(state, retention = HazeSourceRetention.KeepLastFrame)
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    owner.resolveSurfaces = {
      configured = configured ?: first.surface.createConfiguredSurface(
        HazeEffectFactory<Unit> { cluster },
        Unit,
        Rect(0f, 0f, 100f, 100f),
        listOf(first.surface, second.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(100.dp)) {
        Box(Modifier.fillMaxSize().then(OwnerElement(owner))) {
          Box(Modifier.size(50.dp).hazeEffect(first, input, Unit))
          Box(Modifier.size(50.dp).hazeEffect(second, input, Unit))
        }
      }
    }
    waitForIdle()
    runOnIdle {
      cluster.prepares = 0
      owner.draws = 0
    }
    repeat(2) {
      runOnIdle { owner.redraw() }
      waitForIdle()
    }
    runOnIdle {
      assertThat(owner.draws).isGreaterThanOrEqualTo(2)
      assertThat(cluster.prepares).isGreaterThanOrEqualTo(2)
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  @Test
  fun configuredSources_translationOrder_matchesDirectCoordinatesAndPixels() = configuredSourceOrderProof(HazePositionStrategy.Local, transformed = false)

  @Test
  fun configuredSources_noncommutingLocalOrder_matchesDirectCoordinates() = configuredSourceOrderProof(HazePositionStrategy.Local, transformed = true)

  @Test
  fun configuredSources_noncommutingScreenOrder_matchesDirectCoordinates() = configuredSourceOrderProof(HazePositionStrategy.Screen, transformed = true)

  @Test
  fun configuredSources_noncommutingLocalOrder_drawsFeaturesAtDirectPositions() = configuredSourceOrderProof(HazePositionStrategy.Local, transformed = true, verifyCoordinates = false)

  @Test
  fun configuredSources_noncommutingScreenOrder_drawsFeaturesAtDirectPositions() = configuredSourceOrderProof(HazePositionStrategy.Screen, transformed = true, verifyCoordinates = false)

  private fun configuredSourceOrderProof(strategy: HazePositionStrategy, transformed: Boolean, verifyCoordinates: Boolean = true) = runComposeUiTest {
    val owner = SurfaceOwnerNode()
    val first = SurfaceFactory(owner)
    val second = SurfaceFactory(owner)
    val standalone = SurfaceFactory(owner, relocate = false)
    val state = HazeState().also { it.positionStrategy = strategy }
    val input = HazeInput.Sources(state, HazeSourceSelection.All.where { it.key == "selected" })
    var sourceCoordinates: LayoutCoordinates? = null
    var standaloneCoordinates: LayoutCoordinates? = null
    var configured: HazeConfiguredEffectSurface<Unit>? = null
    val bounds = Rect(10f, 15f, 600f, 420f)
    val features = listOf(Rect(280f, 210f, 320f, 250f), Rect(370f, 270f, 390f, 330f), Rect(720f, 190f, 740f, 220f))
    owner.resolveSurfaces = {
      configured = configured ?: first.surface.createConfiguredSurface(
        HazeEffectFactory {
          object : HazeEffectRenderer<Unit> {
            override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
          }
        },
        Unit, bounds, listOf(first.surface, second.surface),
      )
      listOf(checkNotNull(configured).surface)
    }
    setContent {
      Box(Modifier.size(900.dp, 600.dp).testTag("root").background(Color.White)) {
        Box(
          Modifier.size(900.dp, 600.dp).onGloballyPositioned { sourceCoordinates = it }.hazeSource(state, key = "selected").drawBehind {
            drawRect(Color.Black)
            features.forEach { drawRect(Color.Red, it.topLeft, it.size) }
          },
        )
        Box(Modifier.fillMaxSize().background(Color.White))
        Box(
          Modifier.offset(100.dp, 70.dp).size(650.dp, 450.dp).graphicsLayer {
            transformOrigin = TransformOrigin(0f, 0f)
            if (transformed) {
              scaleX = .75f
              scaleY = .9f
              rotationZ = 12f
            }
          }.then(OwnerElement(owner)),
        ) {
          Box(
            Modifier.offset(50.dp, 40.dp).size(400.dp, 300.dp).graphicsLayer {
              transformOrigin = TransformOrigin(0f, 0f)
              if (transformed) {
                scaleX = .8f
                scaleY = .65f
                rotationZ = -17f
              }
            }.hazeEffect(first, input, Unit),
          )
          Box(Modifier.offset(80.dp, 60.dp).size(400.dp, 300.dp).hazeEffect(second, input, Unit))
        }
        Box(Modifier.offset(680.dp, 150.dp).size(160.dp, 180.dp).clipToBounds().onGloballyPositioned { standaloneCoordinates = it }.hazeEffect(standalone, input, Unit))
      }
    }
    val actualPixels = onNodeWithTag("root").captureToImage().toPixelMap()
    val source = checkNotNull(sourceCoordinates)
    val ownerCoordinates = checkNotNull(owner.surfaceCoordinates)
    val direct = Matrix().also { ownerCoordinates.transformFrom(source, it) }
    val points = features.take(2).flatMap { listOf(it.topLeft, it.topRight, it.bottomLeft, it.bottomRight, it.center) }
    var maximumError = 0f
    for (factory in listOf(first, second)) {
      val node = factory.surface.node
      val sourceToMember = node.sourceTransformInEffect(node.areas.single())
      val retained = sourceToMember.values.copyOf()
      val entry = checkNotNull(node.surfaceRelocation.inputEntries(ownerCoordinates)).single()
      for (point in points) {
        val expected = direct.map(point)
        val error = (entry.transform.map(point) - expected).getDistance()
        maximumError = maxOf(maximumError, error)
      }
      assertThat(sourceToMember.values.toList(), "entry resolution retains cached source transform").isEqualTo(retained.toList())
      val repeated = checkNotNull(node.surfaceRelocation.inputEntries(ownerCoordinates)).single()
      assertThat(repeated.transform.values.toList(), "consecutive entry resolution retains composed transform").isEqualTo(entry.transform.values.toList())
      assertThat(sourceToMember.values.toList(), "consecutive entry resolution retains source").isEqualTo(retained.toList())
    }
    val standaloneNode = standalone.surface.node
    val area = standaloneNode.areas.single()
    val standaloneOracle = Matrix().also { checkNotNull(standaloneCoordinates).transformFrom(source, it) }
    for (point in points) {
      assertThat((standaloneNode.sourceTransformInEffect(area).map(point) - standaloneOracle.map(point)).getDistance(), "standalone transform").isBetween(0f, .01f)
    }
    assertFeaturePixels(actualPixels, features.last(), "standalone")
    val actualRed = features.take(2).sumOf { redFeatureCount(actualPixels, it) }
    println("ORDER strategy=$strategy transformed=$transformed actualMaxError=$maximumError actualFeaturePixels=$actualRed direct=${direct.values.toList()}")
    if (verifyCoordinates) assertThat(maximumError, "$strategy actual source-to-owner coordinate error").isBetween(0f, .01f)
    features.take(2).forEach { assertFeaturePixels(actualPixels, it, "$strategy actual configured drawInput") }
    runOnIdle {
      configured?.dispose()
      owner.resolveSurfaces = null
    }
  }

  private fun assertFeaturePixels(pixels: PixelMap, feature: Rect, label: String) {
    // Root-space source coordinates are independent of both owner and member transforms. The direct
    // source-to-owner oracle above maps these same corners; drawing through the owner cancels it.
    for (point in listOf(feature.topLeft + Offset(2f, 2f), feature.topRight + Offset(-3f, 2f), feature.bottomLeft + Offset(2f, -3f), feature.bottomRight - Offset(3f, 3f), feature.center)) {
      val pixel = pixels[point.x.toInt(), point.y.toInt()]
      assertThat(pixel.red - pixel.green, "$label interior $point").isGreaterThan(.8f)
    }
    for (point in listOf(feature.center.copy(x = feature.left - 2f), feature.center.copy(x = feature.right + 1f), feature.center.copy(y = feature.top - 2f), feature.center.copy(y = feature.bottom + 1f))) {
      val pixel = pixels[point.x.toInt(), point.y.toInt()]
      assertThat(pixel.red - pixel.green, "$label exterior $point").isLessThan(.1f)
    }
    assertThat(redFeatureCount(pixels, feature), "$label feature area").isBetween((feature.width * feature.height).toInt() - 4, (feature.width * feature.height).toInt() + 4)
  }

  private fun redFeatureCount(pixels: PixelMap, feature: Rect): Int {
    var count = 0
    for (y in feature.top.toInt() - 2 until feature.bottom.toInt() + 2) {
      for (x in feature.left.toInt() - 2 until feature.right.toInt() + 2) {
        if (pixels[x, y].red - pixels[x, y].green > .5f) count++
      }
    }
    return count
  }

  private class SurfaceFactory(val owner: SurfaceOwnerNode, val spill: Boolean = false, val retainedColor: Color? = null, val relocate: Boolean = true) : HazeEffectFactory<Unit> {
    lateinit var surface: HazeEffectSurface
    lateinit var scope: HazeEffectLifecycleScope
    var draws = 0
    var prepares = 0
    var clears = 0
    var updates = 0
    var layouts = 0
    var onPrepare: () -> Unit = {}
    var onUpdate: (HazeEffectLifecycleScope) -> Unit = {}
    var onDraw: () -> Unit = {}
    var layerBounds: Rect? = null
    var preparedLayerSize = Size.Unspecified
    override fun createRenderer(): HazeEffectRenderer<Unit> = object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererRetainedOutput, HazeEffectRendererDrawHooks<Unit> {
      var retained = false
      override fun canDrawRetainedOutput(): Boolean = retained
      override fun clearRetainedOutput() {
        clears++
        retained = false
      }
      override fun attach(scope: HazeEffectLifecycleScope) {
        this@SurfaceFactory.scope = scope
        surface = scope.surface
        if (relocate) surface.relocateTo(owner)
      }
      override fun update(scope: HazeEffectLifecycleScope, style: Unit, sampling: HazeSampling) {
        updates++
        onUpdate(scope)
      }
      override fun HazeEffectRuntimeDrawScope.prepareDraw(style: Unit) {
        prepares++
        onPrepare()
        preparedLayerSize = layerSize
      }
      override fun HazeEffectDrawScope.draw(style: Unit) {
        draws++
        onDraw()
        if (retainedColor != null) {
          retained = true
          drawRect(retainedColor)
        } else if (spill) translate(left = 40f) { this@draw.drawInput() } else drawInput()
      }
      override fun HazeEffectLayoutScope.calculateLayerBounds(style: Unit): Rect {
        layouts++
        return layerBounds ?: if (spill) Rect(0f, 0f, modifierBounds.right + 40f, modifierBounds.bottom) else modifierBounds
      }
    }
  }

  private class DrawableInputRenderer : HazeEffectRenderer<Unit>, HazeEffectRendererRetainedOutput, HazeEffectRendererDrawHooks<Unit> {
    /** One entry per draw: whether it had drawable input. */
    val draws = mutableListOf<Boolean>()
    var prepares = 0
    var disagreements = 0
    var clears = 0
    private var retained = false

    override fun HazeEffectRuntimeDrawScope.prepareDraw(style: Unit) {
      prepares++
    }

    override fun HazeEffectDrawScope.draw(style: Unit) {
      val scope = this as HazeEffectRuntimeDrawScope
      if (scope.hasDrawableInput != (scope.inputSnapshot != null)) disagreements++
      draws += scope.hasDrawableInput
      retained = true
      drawInput()
    }

    override fun canDrawRetainedOutput(): Boolean = retained

    override fun clearRetainedOutput() {
      clears++
      retained = false
    }
  }

  private class SurfaceOwnerNode : Modifier.Node(), HazeEffectSurfaceOwner, DrawModifierNode, LayoutAwareModifierNode {
    override var surfaceCoordinates: LayoutCoordinates? = null
    val surfaces = mutableListOf<HazeEffectSurface>()
    lateinit var children: GraphicsLayer
    var releases = 0
    var beforeRecord: () -> Unit = {}
    var afterRecord: () -> Unit = {}
    var resolveSurfaces: (() -> List<HazeEffectSurface>)? = null
    override fun onAttach() {
      children = requireGraphicsContext().createGraphicsLayer()
    }
    override fun onDetach() {
      surfaces.toList().forEach { it.relocateTo(null) }
      requireGraphicsContext().releaseGraphicsLayer(children)
    }
    override fun onPlaced(coordinates: LayoutCoordinates) {
      surfaceCoordinates = coordinates
    }
    var changes = 0
    var fullChanges = 0
    var placementChanges = 0
    var draws = 0
    fun redraw() = invalidateDraw()
    override fun onSurfaceChanged(surface: HazeEffectSurface) {
      fullChanges++
      changed(surface)
    }
    override fun onSurfacePlacementChanged(surface: HazeEffectSurface) {
      placementChanges++
      changed(surface)
    }
    private fun changed(surface: HazeEffectSurface) {
      changes++
      if (surface !in surfaces) surfaces += surface
      if (isAttached) invalidateDraw()
    }
    override fun onSurfaceReleased(surface: HazeEffectSurface) {
      surfaces -= surface
      releases++
      if (isAttached) invalidateDraw()
    }
    var canComposeNative = true
    var failNextSaveLayer = false
    var nativeCompositionChecks = 0
    var lastCompositionBounds: Rect? = null
    override fun canComposeNativeSurfaces(bounds: Rect): Boolean {
      nativeCompositionChecks++
      lastCompositionBounds = bounds
      return canComposeNative
    }
    override fun ContentDrawScope.draw() {
      draws++
      beforeRecord()
      val canvas = drawContext.canvas
      if (failNextSaveLayer) {
        drawContext.canvas = object : Canvas by canvas {
          override fun saveLayer(bounds: Rect, paint: Paint) {
            failNextSaveLayer = false
            drawContext.canvas = canvas
            error("test isolation layer failure")
          }
        }
      }
      try {
        drawHazeEffectSurfaces(this@SurfaceOwnerNode, { resolveSurfaces?.invoke() ?: surfaces.toList() }, children)
      } finally {
        drawContext.canvas = canvas
      }
      afterRecord()
    }
  }

  private data class EffectElement(val node: HazeEffectNode) : ModifierNodeElement<HazeEffectNode>() {
    override fun create(): HazeEffectNode = node
    override fun update(node: HazeEffectNode) = Unit
    override fun InspectorInfo.inspectableProperties() = Unit
  }

  private data class OwnerElement(val owner: SurfaceOwnerNode) : ModifierNodeElement<SurfaceOwnerNode>() {
    override fun create(): SurfaceOwnerNode = owner
    override fun update(node: SurfaceOwnerNode) = Unit
    override fun InspectorInfo.inspectableProperties() {
      name = "TestSurfaceOwner"
    }
  }
}
