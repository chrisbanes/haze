// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, dev.chrisbanes.haze.ExperimentalHazeApi::class, dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import assertk.Assert
import assertk.all
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isCloseTo
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isNotEmpty
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import assertk.assertions.prop
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeEffectLifecycleScope
import dev.chrisbanes.haze.HazeEffectRenderer
import dev.chrisbanes.haze.HazeEffectRendererDrawHooks
import dev.chrisbanes.haze.HazeEffectRendererLifecycle
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeSampling
import dev.chrisbanes.haze.HazeSourceSelection
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.test.ContextTest
import kotlin.test.Test
import kotlinx.coroutines.runBlocking

class GlassContainerGroupRenderTest : ContextTest() {
  @Test
  fun groupedPillsFarApart_drawOneFieldMemberOverBounds() = runComposeUiTest {
    val fixture = group()
    assertThat(fixture.owner().renderer.runtimeSurfaces).hasSize(1)
    // Field origin is the members' union inflated by the 40px merge distance.
    assertThat(fixture.field().members).hasSize(1)
    val member = fixture.field().members.single()
    assertThat(member.rect).isCloseTo(Rect(40f, 40f, 440f, 80f))
    assertThat(member.cornerRadii).isEqualTo(CornerRadii(20f, 20f, 20f, 20f))
  }

  @Test
  fun groupUsesFirstMembersShapeAndTint() = runComposeUiTest {
    val fixture = group(firstShape = RoundedCornerShape(12.dp), firstTint = Color.Red, secondTint = Color.Blue)
    val member = fixture.field().members.single()
    assertThat(member.cornerRadii).isEqualTo(CornerRadii(12f, 12f, 12f, 12f))
    assertThat(member.tint).isEqualTo(Color.Red)
  }

  @Test
  fun groupedReconcile_reusesOutputUntilBoundsMaterialOrSpacingChanges() = runComposeUiTest {
    val secondShift = mutableStateOf(0)
    val tint = mutableStateOf(Color.Red)
    val mergeDistance = mutableStateOf(40.dp)
    val fixture = group(
      secondShift = { secondShift.value },
      updatedTint = { tint.value },
      mergeDistance = { mergeDistance.value },
    )
    val owner = fixture.owner()
    val field = fixture.field()
    val model = owner.model
    runOnIdle {
      val output = owner.renderer.reconcile()
      assertThat(owner.renderer.reconcile()).isSameInstanceAs(output)
      assertThat(fixture.field()).isSameInstanceAs(field)
      assertThat(owner.model).isSameInstanceAs(model)
    }

    runOnIdle { secondShift.value = 20 }
    waitForIdle()
    assertThat(fixture.field().members.single().rect.width).isEqualTo(field.members.single().rect.width + 20f)

    runOnIdle { tint.value = Color.Green }
    waitForIdle()
    assertThat(fixture.field().members.single().tint).isEqualTo(Color.Green)

    runOnIdle { mergeDistance.value = 12.dp }
    waitForIdle()
    assertThat(fixture.field().mergeDistancePx).isEqualTo(12f)
    assertThat(fixture.field().members.single().rect.left).isEqualTo(12f)
  }

  @Test
  fun groupedReconcile_rechecksMemberLightingWithoutReclustering() = runComposeUiTest {
    var suppressMemberRedraw = false
    val fixture = group(firstRenderer = { effect ->
      object :
        HazeEffectRenderer<GlassNodeConfiguration> by effect,
        HazeEffectRendererDrawHooks<GlassNodeConfiguration> by effect,
        HazeEffectRendererLifecycle<GlassNodeConfiguration> by effect {
        private lateinit var lifecycleScope: HazeEffectLifecycleScope

        override fun attach(scope: HazeEffectLifecycleScope) {
          lifecycleScope = object : HazeEffectLifecycleScope by scope {
            override fun invalidateDraw() {
              if (!suppressMemberRedraw) scope.invalidateDraw()
            }
          }
          effect.attach(lifecycleScope)
        }

        override fun update(scope: HazeEffectLifecycleScope, style: GlassNodeConfiguration, sampling: HazeSampling) {
          effect.update(lifecycleScope, style, sampling)
        }
      }
    })
    val owner = fixture.owner()
    runOnIdle {
      // Let the cached draw observe the hover state without a surface change scheduling reclustering.
      suppressMemberRedraw = true
      owner.invalidateDraw()
    }
    waitForIdle()
    val model = owner.model
    assertThat(fixture.field().members.single().lightIntensity).isEqualTo(0f)

    runBlocking { fixture.firstSource.emit(HoverInteraction.Enter()) }
    waitForIdle()

    assertThat(owner.model === model, "same cluster model after hover").isTrue()
    assertThat(fixture.field().members.single().lightIntensity, "group light intensity after hover").isEqualTo(0.5f)
  }

  @Test
  fun groupedReconcile_rechecksMemberSurfaceWithoutReclustering() = runComposeUiTest {
    val fixture = group()
    val owner = fixture.owner()
    val binding = checkNotNull(fixture.first.memberBindingForTest)
    runOnIdle {
      val model = owner.model
      val output = owner.renderer.reconcile().single()
      val surface = checkNotNull(binding.surface)
      try {
        // Change the live binding while retaining the same cluster model.
        binding.surface = null
        assertThat(owner.renderer.reconcile(), "group output while a member has no surface").isEmpty()
        assertThat(owner.model).isSameInstanceAs(model)
      } finally {
        binding.surface = surface
      }
      assertThat(owner.renderer.reconcile().single()).isSameInstanceAs(output)
    }
  }

  @Test
  fun groupCornerReadOnlyAtGroupSize_updatesWithoutModelChange() = runComposeUiTest {
    val radius = mutableStateOf(12f)
    val corner = object : CornerSize {
      override fun toPx(shapeSize: Size, density: Density): Float =
        if (shapeSize.width > 100f) radius.value else 8f
    }
    val fixture = group(firstShape = RoundedCornerShape(corner))
    assertThat(fixture.field().members.single().cornerRadii).isEqualTo(CornerRadii(12f, 12f, 12f, 12f))
    // Force an idle draw to verify it keeps observing the group-only corner read.
    runOnIdle { fixture.owner().invalidateDraw() }
    waitForIdle()

    val model = fixture.owner().model
    radius.value = 16f
    waitForIdle()

    assertThat(fixture.owner().model).isSameInstanceAs(model)
    assertThat(fixture.field().members.single().cornerRadii).isEqualTo(CornerRadii(16f, 16f, 16f, 16f))
  }

  @Test
  fun translatedFieldWithFractionalMargin_keepsFreshCaptureSize() = runComposeUiTest {
    val shift = mutableStateOf(0)
    val margin = 16.50001f
    val state = HazeState()
    val effects = List(2) { GlassRuntimeEffect() }
    val factories = effects.map { runtime -> HazeEffectFactory { runtime } }
    val style = containerTestStyle(Color.Red)
    setContent {
      Box(Modifier.size(600.dp, 300.dp)) {
        Box(Modifier.size(600.dp, 300.dp).hazeSource(state).background(Color.White))
        Box(Modifier.offset(200.dp, 40.dp).size(300.dp, 200.dp).hazeGlassContainer(margin.dp)) {
          repeat(2) { index ->
            Box(
              Modifier.offset { IntOffset(shift.value, index * 50) }.size(100.dp, 40.dp)
                .hazeGlass(factories[index], HazeInput.Sources(state), style, HazePerformanceMode.Quality, true, null),
            )
          }
        }
      }
    }
    waitForIdle()
    val owner = checkNotNull(effects.first().memberBindingForTest?.node?.container)
    repeat(19) {
      runOnIdle { shift.value -= 6 }
      waitForIdle()
    }

    val runtime = owner.renderer.runtimeSurfaces.single()
    val expected = Rect(-114f, 0f, -14f, 90f).inflate(margin)
    assertThat(runtime.surfaceOrigin).isEqualTo(expected.topLeft)
    assertThat(checkNotNull(runtime.attachedContextForTest).modifierSize).isEqualTo(expected.size)
  }

  @Test
  fun pressingOneGroupMember_scalesWholeGroupAndLightsIt() = runComposeUiTest {
    val fixture = group(pivot = GlassTransformPivot.Center)
    assertThat(fixture.field().members.single().lightIntensity).isEqualTo(0f)
    val press = fixture.press(fixture.secondSource)
    val member = fixture.field().members.single()
    // The 400x40 group scales by 0.9 about its centre, owner (240, 80).
    assertThat(member.rect).isCloseTo(Rect(60f, 42f, 420f, 78f))
    assertThat(member.lightIntensity).isGreaterThan(0f)
    fixture.release(fixture.secondSource, press)
    assertThat(fixture.field().members.single().rect).isCloseTo(Rect(40f, 40f, 440f, 80f))
    assertThat(fixture.field().members.single().lightIntensity).isEqualTo(0f)
  }

  @Test
  fun pressingGroupMemberWithPointerPivot_keepsPressedPointFixedInGroup() = runComposeUiTest {
    val fixture = group(pivot = GlassTransformPivot.Pointer)
    // Member-local (50, 20) of the second member is owner (390, 80) and field (390, 60).
    fixture.press(fixture.secondSource, Offset(50f, 20f))
    val member = fixture.field().members.single()
    assertThat(member.rect).isCloseTo(Rect(75f, 42f, 435f, 78f))
    assertThat(member.lightPosition.x).isCloseTo(390f, 0.01f)
    assertThat(member.lightPosition.y).isCloseTo(60f, 0.01f)
  }

  @Test
  fun pressingSecondGroupMemberWhileFirstIsHovered_scalesGroupFromPressedMember() = runComposeUiTest {
    val fixture = group(pivot = GlassTransformPivot.Center)
    runBlocking { fixture.firstSource.emit(HoverInteraction.Enter()) }
    waitForIdle()
    // The first member's hover light is residual state: it neither transforms nor owns the press.
    assertThat(fixture.field().members.single().rect).isCloseTo(Rect(40f, 40f, 440f, 80f))
    fixture.press(fixture.secondSource)
    val member = fixture.field().members.single()
    assertThat(member.rect).isCloseTo(Rect(60f, 42f, 420f, 78f))
    assertThat(member.lightIntensity).isEqualTo(1f)
  }

  @Test
  fun stackedCapsuleGroup_resolvesCornerRadiiAtGroupSize() = runComposeUiTest {
    val fixture = group(stacked = true)
    // Two 100x40 capsules stack into a 100x140 group: a capsule there has 50px radii, not 20px.
    val member = fixture.field().members.single()
    assertThat(member.rect).isCloseTo(Rect(40f, 40f, 140f, 180f))
    assertThat(member.cornerRadii).isEqualTo(CornerRadii(50f, 50f, 50f, 50f))
  }

  @Test
  fun groupBoundsSetContainerOpticalSize() = runComposeUiTest {
    val small = opticalGroup(grouped = true)
    // Two 100x40 members 60px apart stack into a 100x140 group, so its bounds set the optical size.
    assertThat(small.opticalSizeOverride).isEqualTo(Size(100f, 100f))
  }

  @Test
  fun rotatedGroupMember_doesNotEnlargeContainerOpticalSize() = runComposeUiTest {
    // A rotated member leaves the drawn group, so its transformed bounds must not size optics.
    val small = opticalGroup(grouped = true, rotateSecond = 30f)
    assertThat(small.opticalSizeOverride).isEqualTo(Size(40f, 40f))
  }

  @Test
  fun scaledGroupMember_doesNotEnlargeContainerOpticalSize() = runComposeUiTest {
    val small = opticalGroup(grouped = true, scaleSecond = 2f)
    assertThat(small.opticalSizeOverride).isEqualTo(Size(40f, 40f))
  }

  @Test
  fun opticalSizes_groupMemberWithDifferentAlpha_doesNotInflateOpticalSize() = runComposeUiTest {
    // The half-transparent member draws on its own, so it cannot widen the group's optical size.
    val small = opticalGroup(grouped = true, secondAlpha = 0.5f)
    assertThat(small.opticalSizeOverride).isEqualTo(Size(40f, 40f))
  }

  @Test
  fun opticalSizes_groupMemberWithDifferentContrast_doesNotInflateOpticalSize() = runComposeUiTest {
    // Any differing merge-key value draws the member on its own, not only alpha or optics.
    val small = opticalGroup(grouped = true, secondContrast = 0.5f)
    assertThat(small.opticalSizeOverride).isEqualTo(Size(40f, 40f))
  }

  @Test
  fun materialChangeFollowedByPlacement_rebuildsGroupOptics() = runComposeUiTest {
    val alpha = mutableStateOf(1f)
    val shift = mutableStateOf(0)
    val fixture = group(stacked = true, firstAlpha = { alpha.value }, shift = { shift.value })
    val owner = fixture.owner()
    val before = owner.placementReusePasses
    runOnIdle { shift.value = 10 }
    waitForIdle()
    assertThat(owner.placementReusePasses).isGreaterThan(before)
    assertThat(fixture.first.opticalSizeOverride).isEqualTo(Size(100f, 100f))
    val placements = owner.placementReusePasses
    runOnIdle {
      alpha.value = 0.5f
      shift.value = 20
    }
    waitForIdle()
    assertThat(owner.placementReusePasses).isEqualTo(placements)
    assertThat(fixture.first.opticalSizeOverride).isEqualTo(Size(40f, 40f))
    runOnIdle {
      alpha.value = 1f
      shift.value = 30
    }
    waitForIdle()
    assertThat(fixture.first.opticalSizeOverride).isEqualTo(Size(100f, 100f))
  }

  @Test
  fun sourceSelectionChangeFollowedByPlacement_rebuildsCachedSnapshots() = runComposeUiTest {
    assertSourceSelectionChange(grouped = true)
  }

  @Test
  fun ungroupedSourceSelectionChangeFollowedByPlacement_rebuildsCachedField() = runComposeUiTest {
    assertSourceSelectionChange(grouped = false)
  }

  private fun ComposeUiTest.assertSourceSelectionChange(grouped: Boolean) {
    val picked = mutableStateOf("a")
    val shift = mutableStateOf(0)
    val state = HazeState()
    val effects = List(2) { GlassRuntimeEffect() }
    val factories = effects.map { runtime -> HazeEffectFactory { runtime } }
    val input = HazeInput.Sources(state, HazeSourceSelection.All.where { it.key == picked.value })
    setContent {
      Box(Modifier.size(300.dp).testTag("source_selection_fixture")) {
        Box(Modifier.size(300.dp).hazeSource(state, key = "a").background(Color.Red))
        Box(Modifier.size(300.dp).hazeSource(state, key = "b").background(Color.Blue))
        Box(Modifier.size(300.dp).hazeGlassContainer(16.dp)) {
          repeat(2) { index ->
            Box(
              Modifier.offset { IntOffset((40 + shift.value).dp.roundToPx(), (40 + index * if (grouped) 80 else 50).dp.roundToPx()) }
                .size(100.dp, 40.dp).hazeGlass(
                  factories[index],
                  input,
                  containerTestStyle(Color.Transparent),
                  HazePerformanceMode.Quality,
                  true,
                  null,
                  groupKey = "group".takeIf { grouped },
                ),
            )
          }
        }
      }
    }
    waitForIdle()
    val owner = checkNotNull(effects.first().memberBindingForTest?.node?.container)
    val previous = checkNotNull(effects.first().memberBindingForTest?.surface).inputSelection()
    assertThat(previous).isNotEmpty()
    val before = owner.placementReusePasses
    runOnIdle { shift.value = 10 }
    waitForIdle()
    assertThat(owner.placementReusePasses).isGreaterThan(before)
    val placements = owner.placementReusePasses
    val field = checkNotNull(owner.renderer.runtimeSurfaces.single().mergedField)
    assertThat(field.members).hasSize(if (grouped) 1 else 2)
    assertThat(onNodeWithTag("source_selection_fixture").captureToImage().toPixelMap()[100, 60]).isEqualTo(Color.Red)
    runOnIdle {
      picked.value = "b"
      shift.value = 20
    }
    waitForIdle()
    val current = checkNotNull(effects.first().memberBindingForTest?.surface).inputSelection()
    assertThat(current).isNotEmpty()
    assertThat(current).isNotEqualTo(previous)
    assertThat(owner.placementReusePasses).isEqualTo(placements)
    assertThat(onNodeWithTag("source_selection_fixture").captureToImage().toPixelMap()[100, 60]).isEqualTo(Color.Blue)
    owner.model.surfaces.flatMap { it.members }.forEach { assertThat(it.sourceSelection).isEqualTo(current) }
  }

  @Test
  fun translatedGroup_changedSourceSelectionRejectsPlacementReuse() = runComposeUiTest {
    val model = group().owner().model
    val previous = model.surfaces.single().members
    assertThat(previous.first().sourceSelection).isNotEmpty()
    val offset = Offset(8f, 0f)
    val moved = previous.map { member ->
      member.copy(
        rect = member.rect.translate(offset),
        layoutRect = member.layoutRect.translate(offset),
        sampleLayoutRect = member.sampleLayoutRect.translate(offset),
      )
    }
    assertThat(model.translatedTo(previous, moved, model.opticalSize)).isNotNull()
    val changedSelection = listOf(moved.first().copy(sourceSelection = emptySet())) + moved.drop(1)
    assertThat(model.translatedTo(previous, changedSelection, model.opticalSize)).isNull()
  }

  @Test
  fun groupKeyToggled_joinsAndSplitsGroup() = runComposeUiTest {
    val key = mutableStateOf<Any?>(null)
    val fixture = group(stacked = true, secondKey = { key.value })
    fun assertSplit() {
      val surfaces = fixture.owner().model.surfaces
      assertThat(surfaces).hasSize(2)
      assertThat(surfaces.map { it.members.single().rect }).isEqualTo(
        listOf(Rect(40f, 60f, 140f, 100f), Rect(40f, 160f, 140f, 200f)),
      )
      assertThat(fixture.first.opticalSizeOverride).isEqualTo(Size(40f, 40f))
    }
    assertSplit()

    runOnIdle { key.value = "group" }
    waitForIdle()
    assertThat(fixture.field().members).hasSize(1)
    assertThat(fixture.field().members.single().rect).isCloseTo(Rect(40f, 40f, 140f, 180f))
    assertThat(fixture.first.opticalSizeOverride).isEqualTo(Size(100f, 100f))

    runOnIdle { key.value = null }
    waitForIdle()
    assertSplit()
  }

  @Test
  fun overlappingMembers_reorderedWithoutMoving_drawInTheNewLayoutOrder() = runComposeUiTest {
    assertReorderedMembersDrawInNewOrder(nested = false)
  }

  @Test
  fun overlappingMembersInWrapper_reorderedWithoutMoving_drawInTheNewLayoutOrder() = runComposeUiTest {
    assertReorderedMembersDrawInNewOrder(nested = true)
  }

  /**
   * Two members fill the same rect, so reordering them moves no bounds. The factories and style are
   * built once, so a reorder recomposes nothing that compares by identity.
   */
  private fun ComposeUiTest.assertReorderedMembersDrawInNewOrder(nested: Boolean) {
    val effects = List(2) { GlassRuntimeEffect() }
    val factories = effects.map { effect -> HazeEffectFactory { effect } }
    val style = containerTestStyle(Color.Red)
    val order = mutableStateOf(listOf(0, 1))
    val state = HazeState()
    setContent {
      val members: @Composable () -> Unit = {
        order.value.forEach { index ->
          key(index) {
            Box(
              Modifier.offset(40.dp, 40.dp).size(100.dp, 40.dp).hazeGlass(
                factories[index],
                HazeInput.Sources(state),
                style,
                HazePerformanceMode.Quality,
                true,
                null,
              ),
            )
          }
        }
      }
      Box(Modifier.size(300.dp, 200.dp).background(Color.White)) {
        Box(Modifier.size(300.dp, 200.dp).hazeSource(state).background(Color.White))
        Box(Modifier.size(300.dp, 200.dp).hazeGlassContainer(10.dp)) {
          // The wrapper variant puts the reorder in a plain parent below the container.
          if (nested) Box(Modifier.size(300.dp, 200.dp)) { members() } else members()
        }
      }
    }
    waitForIdle()
    val nodes = effects.map { checkNotNull(it.memberBindingForTest?.node) }
    val container = checkNotNull(nodes.first().container)
    fun drawOrder() = container.model.surfaces.flatMap { it.members }.map { it.identity }
    assertThat(drawOrder()).isEqualTo(nodes)

    runOnIdle { order.value = listOf(1, 0) }
    waitForIdle()
    assertThat(drawOrder()).isEqualTo(nodes.reversed())
  }

  @Test
  fun ungroupedMembers_setContainerOpticalSizeFromEachMember() = runComposeUiTest {
    val small = opticalGroup(grouped = false)
    assertThat(small.opticalSizeOverride).isEqualTo(Size(40f, 40f))
  }

  private class GroupFixture(
    val test: ComposeUiTest,
    val first: GlassRuntimeEffect,
    val firstSource: MutableInteractionSource,
    val secondSource: MutableInteractionSource,
  ) {
    fun owner() = checkNotNull(first.memberBindingForTest?.node?.container)
    fun field() = checkNotNull(owner().renderer.runtimeSurfaces.single().mergedField)

    fun press(source: MutableInteractionSource, position: Offset = Offset(50f, 20f)): PressInteraction.Press {
      val press = PressInteraction.Press(position)
      runBlocking { source.emit(press) }
      test.waitForIdle()
      return press
    }

    fun release(source: MutableInteractionSource, press: PressInteraction.Press) {
      runBlocking { source.emit(PressInteraction.Release(press)) }
      test.waitForIdle()
    }
  }

  /** Two stacked 100x40 members and a separate 30x30 member; returns the small member's runtime. */
  private fun ComposeUiTest.opticalGroup(grouped: Boolean, rotateSecond: Float = 0f, scaleSecond: Float = 1f, secondAlpha: Float = 1f, secondContrast: Float = 0f): GlassRuntimeEffect {
    val effects = List(3) { GlassRuntimeEffect() }
    val state = HazeState()
    setContent {
      Box(Modifier.size(520.dp, 300.dp).background(Color.White)) {
        Box(Modifier.size(520.dp, 300.dp).hazeSource(state).background(Color.White))
        Box(Modifier.size(520.dp, 300.dp).hazeGlassContainer(10.dp)) {
          listOf(DpOffset(40.dp, 20.dp) to DpSize(100.dp, 40.dp), DpOffset(40.dp, 120.dp) to DpSize(100.dp, 40.dp), DpOffset(300.dp, 20.dp) to DpSize(30.dp, 30.dp))
            .forEachIndexed { index, (offset, size) ->
              Box(
                Modifier.offset(offset.x, offset.y).size(size).graphicsLayer {
                  if (index == 1) {
                    rotationZ = rotateSecond
                    scaleX = scaleSecond
                    scaleY = scaleSecond
                  }
                }.hazeGlass(
                  HazeEffectFactory { effects[index] },
                  HazeInput.Sources(state),
                  containerTestStyle(Color.Red, alpha = if (index == 1) secondAlpha else 1f, contrast = if (index == 1) secondContrast else 0f),
                  HazePerformanceMode.Quality,
                  true,
                  null,
                  groupKey = "group".takeIf { grouped && index < 2 },
                ),
              )
            }
        }
      }
    }
    waitForIdle()
    return effects[2]
  }

  /** Two 100x40 members, 200px apart or (stacked) 60px apart vertically, sharing a group key. */
  private fun ComposeUiTest.group(
    firstShape: RoundedCornerShape = RoundedCornerShape(percent = 50),
    firstTint: Color = Color.Red,
    secondTint: Color = Color.Blue,
    pivot: GlassTransformPivot = GlassTransformPivot.Center,
    stacked: Boolean = false,
    secondKey: () -> Any? = { "group" },
    firstAlpha: () -> Float = { 1f },
    shift: () -> Int = { 0 },
    secondShift: () -> Int = { 0 },
    updatedTint: () -> Color = { firstTint },
    mergeDistance: () -> Dp = { 40.dp },
    firstRenderer: (GlassRuntimeEffect) -> HazeEffectRenderer<GlassNodeConfiguration> = { it },
  ): GroupFixture {
    val first = GlassRuntimeEffect()
    val second = GlassRuntimeEffect()
    val firstSource = MutableInteractionSource()
    val secondSource = MutableInteractionSource()
    val firstFactory = HazeEffectFactory { firstRenderer(first) }
    val state = HazeState()
    val pressed = GlassStyle {
      hovered { lightingIntensity(0.5f) }
      pressed {
        scale(0.9f)
        lightingIntensity(1f)
      }
    }
    setContent {
      Box(Modifier.size(520.dp, 300.dp).background(Color.White)) {
        Box(Modifier.size(520.dp, 300.dp).hazeSource(state).background(Color.White))
        Box(Modifier.size(520.dp, 300.dp).hazeGlassContainer(mergeDistance())) {
          Box(
            Modifier.offset { IntOffset((40 + shift()).dp.roundToPx(), 60.dp.roundToPx()) }.size(100.dp, 40.dp).hazeGlass(
              firstFactory, HazeInput.Sources(state),
              containerTestStyle(updatedTint(), alpha = firstAlpha()).then(GlassStyle { shape(firstShape) }).then(pressed),
              HazePerformanceMode.Quality, true, firstSource, GlassTransformTarget.MaterialOnly, pivot,
              GlassReducedMotionPolicy.Full, groupKey = "group",
            ),
          )
          Box(
            Modifier.offset {
              IntOffset(((if (stacked) 40 else 340) + shift() + secondShift()).dp.roundToPx(), (if (stacked) 160 else 60).dp.roundToPx())
            }.size(100.dp, 40.dp).hazeGlass(
              HazeEffectFactory { second }, HazeInput.Sources(state),
              containerTestStyle(secondTint).then(GlassStyle { shape(RoundedCornerShape(percent = 50)) }).then(pressed),
              HazePerformanceMode.Quality, true, secondSource, GlassTransformTarget.MaterialOnly, pivot,
              GlassReducedMotionPolicy.Full, groupKey = secondKey(),
            ),
          )
        }
      }
    }
    waitForIdle()
    return GroupFixture(this, first, firstSource, secondSource)
  }
}

private fun Assert<Rect>.isCloseTo(expected: Rect) = all {
  prop(Rect::left).isCloseTo(expected.left, 0.01f)
  prop(Rect::top).isCloseTo(expected.top, 0.01f)
  prop(Rect::right).isCloseTo(expected.right, 0.01f)
  prop(Rect::bottom).isCloseTo(expected.bottom, 0.01f)
}
