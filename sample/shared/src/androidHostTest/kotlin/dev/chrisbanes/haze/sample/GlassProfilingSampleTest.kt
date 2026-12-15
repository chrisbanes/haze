// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.sample

import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsAtLeast
import assertk.assertions.isBetween
import assertk.assertions.isCloseTo
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isTrue
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeFeatureFlags
import dev.chrisbanes.haze.test.ContextTest
import kotlin.math.hypot
import kotlin.test.Test
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class, ExperimentalHazeApi::class)
@Config(qualifiers = "w393dp-h698dp-440dpi")
class GlassProfilingSampleTest : ContextTest() {
  @Test
  fun androidSamples_registersTheProfilingDestination() {
    assertThat(Samples.map { it.title }).contains("Glass — Profiling")
  }

  @Test
  fun noGlassScenario_exposesReadyStartAndCompleteProtocol() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_source_update_no_glass")
      .performScrollTo()
      .performClick()
    onNodeWithTag("glass_profiling_selected_source_update_no_glass").assertIsDisplayed()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_start").performClick()
    onNodeWithTag("glass_profiling_phase_complete").assertIsDisplayed()
  }

  @Test
  fun backdropSourceUpdate9_exposesNineIndependentGlassEffects() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_backdrop_source_update_9")
      .performScrollTo()
      .performClick()
    onNodeWithTag("glass_profiling_selected_backdrop_source_update_9").assertIsDisplayed()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    repeat(9) { index ->
      onNodeWithTag("glass_profiling_surface_$index").assertIsDisplayed()
    }
  }

  @Test
  fun sourceUpdateContainer2_wrapsTwoMembersInAContainer() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_source_update_container_2")
      .performScrollTo()
      .performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface_0").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface_1").assertIsDisplayed()
    onNodeWithTag("glass_profiling_container").assertExists()
  }

  @Test
  fun lazyContainerScroll_shows30To50ContainerMembers() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_lazy_container_scroll")
      .performScrollTo()
      .performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_container").assertExists()
    val memberCount = onAllNodes(
      SemanticsMatcher("tag starts with glass_profiling_lazy_member_") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)
          ?.startsWith("glass_profiling_lazy_member_") == true
      },
    ).fetchSemanticsNodes().size
    assertThat(memberCount).isBetween(30, 50)

    onNodeWithTag("glass_profiling_start").performClick()
    onNodeWithTag("glass_profiling_phase_complete").assertIsDisplayed()
  }

  @Test
  fun sourceUpdateIndependent2_hasNoContainer() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_source_update_independent_2")
      .performScrollTo()
      .performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface_0").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface_1").assertIsDisplayed()
    onAllNodesWithTag("glass_profiling_container").assertCountEquals(0)
  }

  @Test
  fun sourceUpdateContainerSeparate6_placesSixMembersBeyondMergeDistanceInsideSource() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_source_update_container_separate_6")
      .performScrollTo()
      .performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_container").assertExists()

    val sourceBounds = onNodeWithTag("glass_profiling_source").getBoundsInRoot()
    val memberBounds = List(6) { index ->
      onNodeWithTag("glass_profiling_surface_$index").assertIsDisplayed().getBoundsInRoot()
    }
    memberBounds.forEachIndexed { index, bounds ->
      assertThat((bounds.right - bounds.left).value, name = "member $index width").isCloseTo(120f, 0.5f)
      assertThat((bounds.bottom - bounds.top).value, name = "member $index height").isCloseTo(84f, 0.5f)
      // Every member sits well inside the full-screen source on all four sides, so pixel-aligned
      // capture covers the whole sample with no edge margin.
      assertThat((bounds.left - sourceBounds.left).value, name = "member $index left margin").isGreaterThan(16f)
      assertThat((bounds.top - sourceBounds.top).value, name = "member $index top margin").isGreaterThan(16f)
      assertThat((sourceBounds.right - bounds.right).value, name = "member $index right margin").isGreaterThan(16f)
      assertThat((sourceBounds.bottom - bounds.bottom).value, name = "member $index bottom margin").isGreaterThan(16f)
    }

    val mergeDistanceDp = checkNotNull(GlassProfilingScenario.SourceUpdateContainerSeparate6.containerMergeDistance).value
    for (i in memberBounds.indices) {
      for (j in i + 1 until memberBounds.size) {
        val a = memberBounds[i]
        val b = memberBounds[j]
        val dx = maxOf((a.left - b.right).value, (b.left - a.right).value, 0f)
        val dy = maxOf((a.top - b.bottom).value, (b.top - a.bottom).value, 0f)
        val gap = hypot(dx, dy)
        assertThat(gap, name = "gap between $i and $j").isGreaterThan(mergeDistanceDp)
        assertThat(gap, name = "gap between $i and $j").isGreaterThan(47.5f)
      }
    }
  }

  @Test
  fun sourceUpdateIndependent6_placesSixMembersWithoutAContainer() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_source_update_independent_6")
      .performScrollTo()
      .performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onAllNodesWithTag("glass_profiling_container").assertCountEquals(0)
    repeat(6) { index ->
      val bounds = onNodeWithTag("glass_profiling_surface_$index").assertIsDisplayed().getBoundsInRoot()
      assertThat((bounds.right - bounds.left).value, name = "member $index width").isCloseTo(120f, 0.5f)
      assertThat((bounds.bottom - bounds.top).value, name = "member $index height").isCloseTo(84f, 0.5f)
    }
  }

  @Test
  fun containerGap2_wrapsTwoMembersWithTheRestingGap() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_container_gap_2").performScrollTo().performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_container").assertExists()
    val first = onNodeWithTag("glass_profiling_surface_0").assertIsDisplayed().getBoundsInRoot()
    val second = onNodeWithTag("glass_profiling_surface_1").assertIsDisplayed().getBoundsInRoot()
    assertThat((second.left - first.right).value).isCloseTo(24f, 0.5f)
  }

  @Test
  fun containerJoinLeave_attachesAndDetachesMembersOnSchedule() = runComposeUiTest {
    mainClock.autoAdvance = false
    val state = GlassProfilingState().apply { select(GlassProfilingScenario.ContainerJoinLeave) }
    setContent {
      GlassProfilingSampleContent(
        state = state,
        onBack = {},
      )
    }

    repeat(GLASS_PROFILING_SETTLING_FRAMES + 1) {
      mainClock.advanceTimeByFrame()
    }
    waitForIdle()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_container").assertExists()
    onNodeWithTag("glass_profiling_start").performClick()

    val observedCounts = mutableSetOf<Int>()
    repeat(11) {
      mainClock.advanceTimeBy(250L)
      val expected = glassProfilingJoinLeaveMemberCount(state.progress)
      observedCounts += expected
      assertThat(surfaceMemberCount(), name = "members at ${state.progress}").isEqualTo(expected)
    }
    assertThat(observedCounts).containsAtLeast(2, 3, 4)

    mainClock.advanceTimeBy(500L)
    onNodeWithTag("glass_profiling_phase_complete").assertIsDisplayed()
  }

  @Test
  fun containerGroup3_wrapsThreeMembersInOneContainer() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_container_group_3").performScrollTo().performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_container").assertExists()
    repeat(3) { index ->
      onNodeWithTag("glass_profiling_surface_$index").assertIsDisplayed()
    }
  }

  @Test
  fun containerPress2_completesThePressProtocol() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_container_press_2").performScrollTo().performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_container").assertExists()
    onNodeWithTag("glass_profiling_surface_0").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface_1").assertIsDisplayed()

    onNodeWithTag("glass_profiling_start").performClick()
    onNodeWithTag("glass_profiling_phase_complete").assertIsDisplayed()
  }

  @Test
  fun lazyIndependentScroll_showsIndependentMembersWithoutAContainer() = runComposeUiTest {
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_lazy_independent_scroll")
      .performScrollTo()
      .performClick()
    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_lazy_member_0").assertExists()
    onAllNodesWithTag("glass_profiling_container").assertCountEquals(0)
    onNodeWithTag("glass_profiling_lazy_grid").assertExists()
    val memberCount = onAllNodes(
      SemanticsMatcher("tag starts with glass_profiling_lazy_member_") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)
          ?.startsWith("glass_profiling_lazy_member_") == true
      },
    ).fetchSemanticsNodes().size
    assertThat(memberCount).isBetween(30, 50)

    onNodeWithTag("glass_profiling_start").performClick()
    onNodeWithTag("glass_profiling_phase_complete").assertIsDisplayed()
    // The grid scrolled, so the first member left the lazy composition.
    onNodeWithTag("glass_profiling_lazy_member_0").assertDoesNotExist()
  }

  @Test
  fun effectAttachContainer2_attachesTheContainerAtMeasurementStart() = runComposeUiTest {
    mainClock.autoAdvance = false
    val state = GlassProfilingState().apply { select(GlassProfilingScenario.EffectAttachContainer2) }
    setContent {
      GlassProfilingSampleContent(
        state = state,
        onBack = {},
      )
    }

    repeat(GLASS_PROFILING_SETTLING_FRAMES + 2) {
      mainClock.advanceTimeByFrame()
    }
    waitForIdle()

    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_container").assertDoesNotExist()
    onNodeWithTag("glass_profiling_start").performClick()
    mainClock.advanceTimeByFrame()
    onNodeWithTag("glass_profiling_container").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface_0").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface_1").assertIsDisplayed()
  }

  @Test
  fun resizingScenarios_changeGridBoundsWithoutMovingSourceOrReplacingEffects() {
    listOf(
      GlassProfilingScenario.ResizeQuality to 1,
      GlassProfilingScenario.ResizeQuality9 to 9,
      GlassProfilingScenario.ShapeUpdateBalanced to 1,
      GlassProfilingScenario.ShapeUpdateBalanced9 to 9,
    ).forEach { (scenario, effectCount) ->
      runComposeUiTest {
        mainClock.autoAdvance = false
        val state = GlassProfilingState().apply { select(scenario) }
        setContent {
          GlassProfilingSampleContent(
            state = state,
            onBack = {},
          )
        }

        repeat(GLASS_PROFILING_SETTLING_FRAMES + 1) {
          mainClock.advanceTimeByFrame()
        }
        waitForIdle()
        onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
        val effectNodeIds = List(effectCount) { index ->
          onNodeWithTag("glass_profiling_surface_$index").fetchSemanticsNode().id
        }
        onNodeWithTag("glass_profiling_start").performClick()

        val sourceBounds = onNodeWithTag("glass_profiling_source").fetchSemanticsNode().boundsInRoot
        val observedWidths = mutableListOf<androidx.compose.ui.unit.Dp>()
        repeat(6) {
          mainClock.advanceTimeBy(500L)
          val expectedSize = glassProfilingResizeSize(state.progress)
          observedWidths += expectedSize.width
          onNodeWithTag("glass_profiling_surface")
            .assertWidthIsEqualTo(expectedSize.width)
            .assertHeightIsEqualTo(expectedSize.height)
          assertThat(
            onNodeWithTag("glass_profiling_source").fetchSemanticsNode().boundsInRoot,
          ).isEqualTo(sourceBounds)
          val currentEffectNodeIds = List(effectCount) { index ->
            onNodeWithTag("glass_profiling_surface_$index").fetchSemanticsNode().id
          }
          assertThat(currentEffectNodeIds).isEqualTo(effectNodeIds)
        }
        assertThat(observedWidths.any { it >= 275.dp }).isTrue()
        assertThat(observedWidths.any { it <= 201.dp }).isTrue()

        mainClock.advanceTimeBy(500L)
        onNodeWithTag("glass_profiling_phase_complete").assertIsDisplayed()
        val expectedFinalSize = glassProfilingResizeSize(1f)
        onNodeWithTag("glass_profiling_surface")
          .assertWidthIsEqualTo(expectedFinalSize.width)
          .assertHeightIsEqualTo(expectedFinalSize.height)
        assertThat(
          List(effectCount) { index ->
            onNodeWithTag("glass_profiling_surface_$index").fetchSemanticsNode().id
          },
        ).isEqualTo(effectNodeIds)
      }
    }
  }

  @Test
  fun effectAttach_settlesWithoutGlassBeforeExposingStart() = runComposeUiTest {
    mainClock.autoAdvance = false
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_effect_attach").performClick()
    mainClock.advanceTimeByFrame()
    onNodeWithTag("glass_profiling_phase_settling").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface").assertDoesNotExist()
    onNodeWithTag("glass_profiling_start").assertDoesNotExist()

    repeat(GLASS_PROFILING_SETTLING_FRAMES + 1) {
      mainClock.advanceTimeByFrame()
    }
    waitForIdle()

    onNodeWithTag("glass_profiling_phase_ready").assertIsDisplayed()
    onNodeWithTag("glass_profiling_surface").assertDoesNotExist()
    onNodeWithTag("glass_profiling_start").performClick()
    mainClock.advanceTimeByFrame()
    onNodeWithTag("glass_profiling_surface").assertIsDisplayed()
  }

  @Test
  fun effectAttach9_attachesNineIndependentGlassEffects() = runComposeUiTest {
    mainClock.autoAdvance = false
    setContent {
      GlassProfilingSampleContent(
        state = remember { GlassProfilingState() },
        onBack = {},
      )
    }

    onNodeWithTag("glass_profiling_select_effect_attach_9").performClick()
    repeat(GLASS_PROFILING_SETTLING_FRAMES + 2) {
      mainClock.advanceTimeByFrame()
    }
    waitForIdle()

    onNodeWithTag("glass_profiling_surface").assertDoesNotExist()
    onNodeWithTag("glass_profiling_start").performClick()
    mainClock.advanceTimeByFrame()
    onNodeWithTag("glass_profiling_surface").assertIsDisplayed()
    repeat(9) { index ->
      onNodeWithTag("glass_profiling_surface_$index").assertIsDisplayed()
    }
  }

  @Test
  fun sourceProfilingScenario_disablesPlatformBackdropEligibility() {
    val previous = HazeFeatureFlags.isPlatformBackdropEnabled
    try {
      runComposeUiTest {
        val sourceState = GlassProfilingState().apply {
          select(GlassProfilingScenario.SourceUpdateQuality)
        }
        setContent {
          GlassProfilingSampleContent(
            state = sourceState,
            onBack = {},
          )
        }
        assertThat(HazeFeatureFlags.isPlatformBackdropEnabled).isFalse()
      }
      assertThat(HazeFeatureFlags.isPlatformBackdropEnabled).isEqualTo(previous)
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previous
    }
  }

  @Test
  fun backdropProfilingScenario_enablesPlatformBackdropEligibility() {
    val previous = HazeFeatureFlags.isPlatformBackdropEnabled
    try {
      runComposeUiTest {
        val state = GlassProfilingState().apply {
          select(GlassProfilingScenario.BackdropSourceUpdateQuality)
        }
        setContent {
          GlassProfilingSampleContent(
            state = state,
            onBack = {},
          )
        }
        assertThat(HazeFeatureFlags.isPlatformBackdropEnabled).isTrue()
      }
      assertThat(HazeFeatureFlags.isPlatformBackdropEnabled).isEqualTo(previous)
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previous
    }
  }
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.surfaceMemberCount(): Int = onAllNodes(
  SemanticsMatcher("tag starts with glass_profiling_surface_") { node ->
    node.config.getOrNull(SemanticsProperties.TestTag)
      ?.startsWith("glass_profiling_surface_") == true
  },
).fetchSemanticsNodes().size
