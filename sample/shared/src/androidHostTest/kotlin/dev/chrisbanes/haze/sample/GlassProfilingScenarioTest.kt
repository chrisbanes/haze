// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.sample

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isBetween
import assertk.assertions.isCloseTo
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.OpticalSizeValue
import kotlin.math.abs
import kotlin.test.Test

class GlassProfilingScenarioTest {
  @Test
  fun calibrationMatrix_exposesEachNamedModeForStableAndSourceChangingWorkloads() {
    val matrixIds = setOf(
      "stable_quality",
      "stable_balanced",
      "stable_performance",
      "source_update_quality",
      "source_update_balanced",
      "source_update_performance",
    )
    val matrix = GlassProfilingScenario.entries.filter { it.id in matrixIds }

    assertThat(matrix.map(GlassProfilingScenario::id)).isEqualTo(
      listOf(
        "stable_quality",
        "stable_balanced",
        "stable_performance",
        "source_update_quality",
        "source_update_balanced",
        "source_update_performance",
      ),
    )
    assertThat(matrix.take(3).map(GlassProfilingScenario::performanceMode)).isEqualTo(
      listOf(
        HazePerformanceMode.Quality,
        HazePerformanceMode.Balanced,
        HazePerformanceMode.Performance,
      ),
    )
    assertThat(matrix.drop(3).map(GlassProfilingScenario::performanceMode)).isEqualTo(
      listOf(
        HazePerformanceMode.Quality,
        HazePerformanceMode.Balanced,
        HazePerformanceMode.Performance,
      ),
    )
  }

  @Test
  fun fixedQualitySweep_exposesSixInputLevelsForStableAndSourceChangingWorkloads() {
    val sweep = listOf(
      GlassProfilingScenario.StableFixed0,
      GlassProfilingScenario.StableFixed25,
      GlassProfilingScenario.StableFixed33,
      GlassProfilingScenario.StableFixed50,
      GlassProfilingScenario.StableFixed75,
      GlassProfilingScenario.StableFixed100,
      GlassProfilingScenario.SourceUpdateFixed0,
      GlassProfilingScenario.SourceUpdateFixed25,
      GlassProfilingScenario.SourceUpdateFixed33,
      GlassProfilingScenario.SourceUpdateFixed50,
      GlassProfilingScenario.SourceUpdateFixed75,
      GlassProfilingScenario.SourceUpdateFixed100,
    )

    assertThat(sweep.map(GlassProfilingScenario::id)).isEqualTo(
      listOf(
        "stable_fixed_0",
        "stable_fixed_25",
        "stable_fixed_33",
        "stable_fixed_50",
        "stable_fixed_75",
        "stable_fixed_100",
        "source_update_fixed_0",
        "source_update_fixed_25",
        "source_update_fixed_33",
        "source_update_fixed_50",
        "source_update_fixed_75",
        "source_update_fixed_100",
      ),
    )
    assertThat(sweep.map(GlassProfilingScenario::performanceMode)).isEqualTo(
      listOf(
        HazePerformanceMode.Fixed(0f),
        HazePerformanceMode.Fixed(0.25f),
        HazePerformanceMode.Fixed(1f / 3f),
        HazePerformanceMode.Fixed(0.5f),
        HazePerformanceMode.Fixed(0.75f),
        HazePerformanceMode.Fixed(1f),
        HazePerformanceMode.Fixed(0f),
        HazePerformanceMode.Fixed(0.25f),
        HazePerformanceMode.Fixed(1f / 3f),
        HazePerformanceMode.Fixed(0.5f),
        HazePerformanceMode.Fixed(0.75f),
        HazePerformanceMode.Fixed(1f),
      ),
    )
    assertThat(sweep.take(6).map(GlassProfilingScenario::steadyDraw)).isEqualTo(
      List(6) { true },
    )
    assertThat(sweep.drop(6).map(GlassProfilingScenario::steadyDraw)).isEqualTo(
      List(6) { false },
    )
    assertThat(sweep.map(GlassProfilingScenario::effectCount)).isEqualTo(List(12) { 1 })
    assertThat(sweep.map(GlassProfilingScenario::glassEnabled)).isEqualTo(List(12) { true })
    assertThat(sweep.map(GlassProfilingScenario::rimEnabled)).isEqualTo(List(12) { true })
    assertThat(sweep.map(GlassProfilingScenario::fullChroma)).isEqualTo(List(12) { false })
    assertThat(sweep.map(GlassProfilingScenario::usesBackdrop)).isEqualTo(List(12) { false })
    assertThat(sweep.map(GlassProfilingScenario::opticsOverride)).isEqualTo(
      List<GlassOptics?>(12) { null },
    )
  }

  @Test
  fun scenarioIds_areStableAndUnique() {
    assertThat(GlassProfilingScenario.entries.map(GlassProfilingScenario::id)).isEqualTo(
      listOf(
        "effect_attach",
        "effect_attach_3",
        "effect_attach_9",
        "effect_reattach",
        "stable_quality",
        "backdrop_stable_quality",
        "stable_balanced",
        "stable_performance",
        "stable_fixed_0",
        "stable_fixed_25",
        "stable_fixed_33",
        "stable_fixed_50",
        "stable_fixed_75",
        "stable_fixed_100",
        "steady_full_3",
        "steady_full_9",
        "steady_progressive",
        "steady_progressive_9",
        "steady_full_chroma",
        "steady_full_chroma_9",
        "steady_no_rim",
        "steady_no_rim_9",
        "steady_no_refraction",
        "steady_no_refraction_9",
        "steady_no_blur",
        "steady_no_blur_9",
        "steady_depth_50",
        "steady_performance_9",
        "steady_no_glass",
        "retained_reuse",
        "interaction_update",
        "interaction_update_9",
        "optical_update",
        "depth_update",
        "blur_update",
        "source_update_quality",
        "backdrop_source_update_quality",
        "source_update_balanced",
        "source_update_performance",
        "source_update_fixed_0",
        "source_update_fixed_25",
        "source_update_fixed_33",
        "source_update_fixed_50",
        "source_update_fixed_75",
        "source_update_fixed_100",
        "source_update_9",
        "backdrop_source_update_9",
        "source_update_no_glass",
        "source_update_independent_2",
        "source_update_container_2",
        "resize_quality",
        "resize_quality_9",
        "shape_update_balanced",
        "shape_update_balanced_9",
        "source_scroll_balanced",
        "source_scroll_balanced_9",
        "lazy_container_scroll",
        "container_gap_2",
        "container_join_leave",
        "container_group_3",
        "container_press_2",
        "lazy_independent_scroll",
        "effect_attach_container_2",
        "source_update_balanced_continuous",
        "source_update_container_2_continuous",
        "source_update_container_4",
        "source_update_container_4_continuous",
        "source_update_container_4_continuous_performance",
        "source_update_independent_6",
        "source_update_container_separate_6",
      ),
    )
    assertThat(
      GlassProfilingScenario.entries.map(GlassProfilingScenario::id).toSet().size,
    ).isEqualTo(GlassProfilingScenario.entries.size)
  }

  @Test
  fun backdropPairs_matchSourceWorkloadsExceptForInputBackend() {
    listOf(
      GlassProfilingScenario.StableQuality to
        GlassProfilingScenario.BackdropStableQuality,
      GlassProfilingScenario.SourceUpdateQuality to
        GlassProfilingScenario.BackdropSourceUpdateQuality,
      GlassProfilingScenario.SourceUpdate9 to
        GlassProfilingScenario.BackdropSourceUpdate9,
    ).forEach { (source, backdrop) ->
      assertThat(source.usesBackdrop, name = source.id).isFalse()
      assertThat(backdrop.usesBackdrop, name = backdrop.id).isTrue()
      assertThat(backdrop.performanceMode, name = backdrop.id).isEqualTo(source.performanceMode)
      assertThat(backdrop.effectCount, name = backdrop.id).isEqualTo(source.effectCount)
      assertThat(
        changedFields(
          glassProfilingFrame(source, 0.25f),
          glassProfilingFrame(source, 0.75f),
        ),
        name = source.id,
      ).isEqualTo(
        changedFields(
          glassProfilingFrame(backdrop, 0.25f),
          glassProfilingFrame(backdrop, 0.75f),
        ),
      )
    }
  }

  @Test
  fun noGlassControl_isTheOnlyDisabledScenario() {
    GlassProfilingScenario.entries.forEach { scenario ->
      assertThat(
        !scenario.glassEnabled,
        name = scenario.id,
      ).isEqualTo(
        scenario == GlassProfilingScenario.SourceUpdateNoGlass ||
          scenario == GlassProfilingScenario.SteadyNoGlass,
      )
    }
  }

  @Test
  fun frames_changeOnlyTheInputNamedByTheScenario() {
    GlassProfilingScenario.entries.forEach { scenario ->
      val expectedChanges = when (scenario) {
        GlassProfilingScenario.RetainedReuse -> setOf("markerOffset")
        GlassProfilingScenario.OpticalUpdate -> setOf("lightPosition")
        GlassProfilingScenario.DepthUpdate -> setOf("depth")
        GlassProfilingScenario.BlurUpdate -> setOf("blurRadius")
        GlassProfilingScenario.ShapeUpdateBalanced,
        GlassProfilingScenario.ShapeUpdateBalanced9,
        -> setOf("cornerRadius")
        GlassProfilingScenario.SourceUpdateQuality,
        GlassProfilingScenario.BackdropSourceUpdateQuality,
        GlassProfilingScenario.SourceUpdateBalanced,
        GlassProfilingScenario.SourceUpdatePerformance,
        GlassProfilingScenario.SourceUpdateFixed0,
        GlassProfilingScenario.SourceUpdateFixed25,
        GlassProfilingScenario.SourceUpdateFixed33,
        GlassProfilingScenario.SourceUpdateFixed50,
        GlassProfilingScenario.SourceUpdateFixed75,
        GlassProfilingScenario.SourceUpdateFixed100,
        GlassProfilingScenario.SourceUpdate9,
        GlassProfilingScenario.BackdropSourceUpdate9,
        GlassProfilingScenario.SourceUpdateNoGlass,
        GlassProfilingScenario.SourceUpdateIndependent2,
        GlassProfilingScenario.SourceUpdateContainer2,
        GlassProfilingScenario.ContainerGap2,
        GlassProfilingScenario.ContainerJoinLeave,
        GlassProfilingScenario.ContainerGroup3,
        GlassProfilingScenario.ContainerPress2,
        GlassProfilingScenario.SourceUpdateBalancedContinuous,
        GlassProfilingScenario.SourceUpdateContainer2Continuous,
        GlassProfilingScenario.SourceUpdateContainer4,
        GlassProfilingScenario.SourceUpdateContainer4Continuous,
        GlassProfilingScenario.SourceUpdateContainer4ContinuousPerformance,
        GlassProfilingScenario.SourceUpdateIndependent6,
        GlassProfilingScenario.SourceUpdateContainerSeparate6,
        -> setOf("sourceOffset")
        else -> emptySet()
      }
      // 0.25 and 0.75 share a resize phase, so sample points whose phase differs.
      val early = glassProfilingFrame(scenario, 0.1f)
      val late = glassProfilingFrame(scenario, 0.2f)
      assertThat(changedFields(early, late), name = scenario.id).isEqualTo(expectedChanges)
    }
  }

  @Test
  fun styles_rebuildOnlyForOpticalDepthAndBlurScenarios() {
    GlassProfilingScenario.entries.forEach { scenario ->
      assertThat(profilingStyleUsesFrame(scenario), name = scenario.id).isEqualTo(
        scenario == GlassProfilingScenario.OpticalUpdate ||
          scenario == GlassProfilingScenario.DepthUpdate ||
          scenario == GlassProfilingScenario.BlurUpdate,
      )
    }
  }

  @Test
  fun fullScenarios_useDefaultGlassStyleWithoutOpticsOverrides() {
    listOf(
      GlassProfilingScenario.StableQuality,
      GlassProfilingScenario.StableBalanced,
      GlassProfilingScenario.StablePerformance,
      GlassProfilingScenario.SteadyFull3,
      GlassProfilingScenario.SteadyFull9,
    ).forEach { scenario ->
      assertThat(scenario.opticsOverride, name = scenario.id).isNull()
    }
  }

  @Test
  fun ablationScenarios_useExplicitFixedOptics() {
    assertThat(GlassProfilingScenario.SteadyNoRefraction.opticsOverride).isEqualTo(
      GlassOptics(refractionStrength = 0f),
    )
    assertThat(GlassProfilingScenario.SteadyNoBlur.opticsOverride).isEqualTo(
      GlassOptics(depth = OpticalSizeValue.Fixed(0f), blurRadius = OpticalSizeValue.Fixed(0.dp)),
    )
    assertThat(GlassProfilingScenario.SteadyDepth50.opticsOverride).isEqualTo(
      GlassOptics(depth = OpticalSizeValue.Fixed(0.5f)),
    )
  }

  @Test
  fun featureScenarios_startFromDefaultStyleAndOverrideOnlyTheirFeature() {
    listOf(
      GlassProfilingScenario.SteadyProgressive,
      GlassProfilingScenario.SteadyProgressive9,
    ).forEach { scenario ->
      assertThat(scenario.opticsOverride, name = scenario.id).isEqualTo(
        scenario.opticsOverride,
      )
    }
    listOf(
      GlassProfilingScenario.SteadyFullChroma,
      GlassProfilingScenario.SteadyFullChroma9,
    ).forEach { scenario ->
      assertThat(scenario.fullChroma, name = scenario.id).isTrue()
    }
  }

  @Test
  fun sourceProgress_isReadOnlyForSourceScenarios() {
    GlassProfilingScenario.entries.forEach { scenario ->
      var readCount = 0
      val resolved = glassProfilingSourceProgress(scenario) {
        readCount++
        0.75f
      }
      val updatesSource = scenario == GlassProfilingScenario.SourceUpdateQuality ||
        scenario == GlassProfilingScenario.BackdropSourceUpdateQuality ||
        scenario == GlassProfilingScenario.SourceUpdateBalanced ||
        scenario == GlassProfilingScenario.SourceUpdatePerformance ||
        scenario == GlassProfilingScenario.SourceUpdateFixed0 ||
        scenario == GlassProfilingScenario.SourceUpdateFixed25 ||
        scenario == GlassProfilingScenario.SourceUpdateFixed33 ||
        scenario == GlassProfilingScenario.SourceUpdateFixed50 ||
        scenario == GlassProfilingScenario.SourceUpdateFixed75 ||
        scenario == GlassProfilingScenario.SourceUpdateFixed100 ||
        scenario == GlassProfilingScenario.SourceUpdate9 ||
        scenario == GlassProfilingScenario.BackdropSourceUpdate9 ||
        scenario == GlassProfilingScenario.SourceUpdateNoGlass ||
        scenario == GlassProfilingScenario.SourceUpdateIndependent2 ||
        scenario == GlassProfilingScenario.SourceUpdateContainer2 ||
        scenario == GlassProfilingScenario.ContainerGap2 ||
        scenario == GlassProfilingScenario.ContainerJoinLeave ||
        scenario == GlassProfilingScenario.ContainerGroup3 ||
        scenario == GlassProfilingScenario.ContainerPress2 ||
        scenario == GlassProfilingScenario.SourceUpdateBalancedContinuous ||
        scenario == GlassProfilingScenario.SourceUpdateContainer2Continuous ||
        scenario == GlassProfilingScenario.SourceUpdateContainer4 ||
        scenario == GlassProfilingScenario.SourceUpdateContainer4Continuous ||
        scenario == GlassProfilingScenario.SourceUpdateContainer4ContinuousPerformance ||
        scenario == GlassProfilingScenario.SourceUpdateIndependent6 ||
        scenario == GlassProfilingScenario.SourceUpdateContainerSeparate6

      assertThat(readCount, name = scenario.id).isEqualTo(if (updatesSource) 1 else 0)
      assertThat(resolved, name = scenario.id).isEqualTo(if (updatesSource) 0.75f else 0f)
    }
  }

  @Test
  fun sourceScrollScenarios_keepSourceContentStaticWithBalancedOneOrNineEffects() {
    listOf(
      GlassProfilingScenario.SourceScrollBalanced to 1,
      GlassProfilingScenario.SourceScrollBalanced9 to 9,
    ).forEach { (scenario, effectCount) ->
      assertThat(scenario.scrollsSource, name = scenario.id).isTrue()
      assertThat(scenario.effectCount, name = scenario.id).isEqualTo(effectCount)
      assertThat(scenario.performanceMode, name = scenario.id).isEqualTo(HazePerformanceMode.Balanced)
      for (progress in listOf(0f, 0.5f, 1f)) {
        assertThat(glassProfilingFrame(scenario, progress), name = scenario.id).isEqualTo(GlassProfilingFrame())
      }
    }
    GlassProfilingScenario.entries.forEach { scenario ->
      assertThat(scenario.scrollsSource, name = scenario.id).isEqualTo(
        scenario == GlassProfilingScenario.SourceScrollBalanced ||
          scenario == GlassProfilingScenario.SourceScrollBalanced9,
      )
    }
  }

  @Test
  fun containerComparison_sharesGeometryAndDiffersOnlyInContainer() {
    val independent = GlassProfilingScenario.SourceUpdateIndependent2
    val container = GlassProfilingScenario.SourceUpdateContainer2

    listOf(independent, container).forEach { scenario ->
      assertThat(scenario.effectCount, name = scenario.id).isEqualTo(2)
      assertThat(scenario.memberGap, name = scenario.id).isEqualTo(12.dp)
      assertThat(scenario.performanceMode, name = scenario.id).isEqualTo(HazePerformanceMode.Default)
      assertThat(scenario.usesBackdrop, name = scenario.id).isFalse()
      assertThat(scenario.steadyDraw, name = scenario.id).isFalse()
    }
    assertThat(independent.containerMergeDistance).isNull()
    assertThat(container.containerMergeDistance).isEqualTo(32.dp)
    // The members join one cluster below the merge distance. This gap is also below half of it, so
    // the shader's standalone weight stays 0.
    assertThat(container.memberGap).isLessThan(checkNotNull(container.containerMergeDistance) / 2)

    val independentOffset = glassProfilingFrame(independent, 0.75f).sourceOffset
    assertThat(glassProfilingFrame(container, 0.75f).sourceOffset).isEqualTo(independentOffset)
    assertThat(independentOffset).isNotEqualTo(0f)
  }

  @Test
  fun containerScenarios_restWithGapBetweenHalfAndFullMergeDistance() {
    val control = GlassProfilingScenario.SourceUpdateContainer2
    val scenario = GlassProfilingScenario.ContainerGap2
    val mergeDistance = checkNotNull(scenario.containerMergeDistance)

    assertThat(scenario.memberGap).isGreaterThan(mergeDistance / 2)
    assertThat(scenario.memberGap).isLessThan(mergeDistance)
    assertThat(scenario.effectCount).isEqualTo(control.effectCount)
    assertThat(scenario.performanceMode).isEqualTo(control.performanceMode)
    assertThat(scenario.containerMergeDistance).isEqualTo(control.containerMergeDistance)
    assertThat(scenario.usesBackdrop).isEqualTo(control.usesBackdrop)
    assertThat(glassProfilingFrame(scenario, 0.75f).sourceOffset)
      .isEqualTo(glassProfilingFrame(control, 0.75f).sourceOffset)
  }

  @Test
  fun groupScenario_sharesOneGroupKey() {
    val scenario = GlassProfilingScenario.ContainerGroup3

    assertThat(scenario.groupKey).isNotNull()
    assertThat(scenario.effectCount).isEqualTo(3)
    assertThat(scenario.memberGap).isGreaterThanOrEqualTo(checkNotNull(scenario.containerMergeDistance))
    (GlassProfilingScenario.entries - scenario).forEach {
      assertThat(it.groupKey, name = it.id).isNull()
    }
  }

  @Test
  fun joinLeaveScenario_changesMembershipOneMemberPerHalfSecond() {
    val scenario = GlassProfilingScenario.ContainerJoinLeave
    assertThat(scenario.joinsAndLeaves).isTrue()
    assertThat(scenario.effectCount).isEqualTo(4)

    val progress = listOf(0f, 0.1f, 0.2f, 0.34f, 0.5f, 0.67f, 0.84f, 1f)
    assertThat(progress.map(::glassProfilingJoinLeaveMemberCount))
      .isEqualTo(listOf(2, 2, 3, 4, 3, 2, 3, 3))

    val counts = (0..100).map { glassProfilingJoinLeaveMemberCount(it / 100f) }
    counts.forEach { assertThat(it).isBetween(2, scenario.effectCount) }
    counts.zipWithNext().forEach { (a, b) -> assertThat(abs(a - b)).isLessThanOrEqualTo(1) }
    GlassProfilingScenario.entries.filter { it != scenario }.forEach {
      assertThat(it.joinsAndLeaves, name = it.id).isFalse()
    }
  }

  @Test
  fun pressScenario_pressesFirstMemberInThreeCycles() {
    val control = GlassProfilingScenario.SourceUpdateContainer2
    val scenario = GlassProfilingScenario.ContainerPress2

    assertThat(scenario.pressesMergedMember).isTrue()
    GlassProfilingScenario.entries.filter { it != scenario }.forEach {
      assertThat(it.pressesMergedMember, name = it.id).isFalse()
    }
    assertThat(scenario.effectCount).isEqualTo(control.effectCount)
    assertThat(scenario.memberGap).isEqualTo(control.memberGap)
    assertThat(scenario.containerMergeDistance).isEqualTo(control.containerMergeDistance)
    assertThat(scenario.performanceMode).isEqualTo(control.performanceMode)

    val pressed = (0..1_000).map { glassProfilingPressed(it / 1_000f) }
    assertThat(pressed.first()).isFalse()
    assertThat(pressed.last()).isFalse()
    val edges = pressed.zipWithNext()
    assertThat(edges.count { (a, b) -> !a && b }).isEqualTo(3)
    assertThat(edges.count { (a, b) -> a && !b }).isEqualTo(3)
    assertThat(glassProfilingPressed(0.10f)).isTrue()
    assertThat(glassProfilingPressed(0.25f)).isFalse()
    assertThat(glassProfilingPressed(0.40f)).isTrue()
    assertThat(glassProfilingPressed(0.55f)).isFalse()
    assertThat(glassProfilingPressed(0.70f)).isTrue()
    assertThat(glassProfilingPressed(0.85f)).isFalse()
  }

  @Test
  fun lazyIndependentScroll_pairsLazyContainerScrollWithoutAContainer() {
    val control = GlassProfilingScenario.LazyContainerScroll
    val scenario = GlassProfilingScenario.LazyIndependentScroll

    assertThat(scenario.scrollsLazyContainer).isTrue()
    assertThat(scenario.containerMergeDistance).isNull()
    assertThat(scenario.memberGap).isEqualTo(control.memberGap)
    assertThat(scenario.performanceMode).isEqualTo(control.performanceMode)
  }

  @Test
  fun effectAttachContainer2_attachesTheSameContainerPairAsContainer2() {
    val control = GlassProfilingScenario.SourceUpdateContainer2
    val scenario = GlassProfilingScenario.EffectAttachContainer2

    assertThat(scenario.attachesDuringMeasurement).isTrue()
    assertThat(scenario.prewarmsBeforeMeasurement).isFalse()
    assertThat(scenario.effectCount).isEqualTo(control.effectCount)
    assertThat(scenario.memberGap).isEqualTo(control.memberGap)
    assertThat(scenario.containerMergeDistance).isEqualTo(control.containerMergeDistance)
  }

  @Test
  fun existingScenarios_keepTheirGeometryWithoutAContainer() {
    val containerPair = setOf(
      GlassProfilingScenario.SourceUpdateIndependent2,
      GlassProfilingScenario.SourceUpdateContainer2,
      GlassProfilingScenario.LazyContainerScroll,
      GlassProfilingScenario.ContainerGap2,
      GlassProfilingScenario.ContainerJoinLeave,
      GlassProfilingScenario.ContainerGroup3,
      GlassProfilingScenario.ContainerPress2,
      GlassProfilingScenario.LazyIndependentScroll,
      GlassProfilingScenario.EffectAttachContainer2,
      GlassProfilingScenario.SourceUpdateContainer2Continuous,
      GlassProfilingScenario.SourceUpdateContainer4,
      GlassProfilingScenario.SourceUpdateContainer4Continuous,
      GlassProfilingScenario.SourceUpdateContainer4ContinuousPerformance,
      GlassProfilingScenario.SourceUpdateIndependent6,
      GlassProfilingScenario.SourceUpdateContainerSeparate6,
    )
    (GlassProfilingScenario.entries - containerPair).forEach { scenario ->
      assertThat(scenario.memberGap, name = scenario.id).isEqualTo(0.dp)
      assertThat(scenario.containerMergeDistance, name = scenario.id).isNull()
    }
  }

  @Test
  fun continuousScenarios_differFromCircularControlOnlyInCornerStyle() {
    listOf(
      GlassProfilingScenario.SourceUpdateBalanced to GlassProfilingScenario.SourceUpdateBalancedContinuous,
      GlassProfilingScenario.SourceUpdateContainer2 to GlassProfilingScenario.SourceUpdateContainer2Continuous,
      GlassProfilingScenario.SourceUpdateContainer4 to GlassProfilingScenario.SourceUpdateContainer4Continuous,
    ).forEach { (circular, continuous) ->
      assertThat(circular.continuousCorners, name = circular.id).isFalse()
      assertThat(continuous.continuousCorners, name = continuous.id).isTrue()
      assertThat(scenarioParameters(continuous), name = continuous.id)
        .isEqualTo(scenarioParameters(circular))
      assertThat(glassProfilingFrame(continuous, 0.75f), name = continuous.id)
        .isEqualTo(glassProfilingFrame(circular, 0.75f))
    }
    assertThat(GlassProfilingScenario.entries.filter { it.continuousCorners }).isEqualTo(
      listOf(
        GlassProfilingScenario.SourceUpdateBalancedContinuous,
        GlassProfilingScenario.SourceUpdateContainer2Continuous,
        GlassProfilingScenario.SourceUpdateContainer4Continuous,
        GlassProfilingScenario.SourceUpdateContainer4ContinuousPerformance,
      ),
    )
  }

  @Test
  fun continuousPerformanceScenario_changesOnlyModeFromBalanced() {
    val balanced = GlassProfilingScenario.SourceUpdateContainer4Continuous
    val performance = GlassProfilingScenario.SourceUpdateContainer4ContinuousPerformance
    assertThat(performance.performanceMode).isEqualTo(HazePerformanceMode.Performance)
    assertThat(performance.continuousCorners).isTrue()
    assertThat(
      scenarioParameters(performance).map {
        if (it == HazePerformanceMode.Performance) HazePerformanceMode.Balanced else it
      },
    ).isEqualTo(scenarioParameters(balanced))
    assertThat(glassProfilingFrame(performance, 0.75f)).isEqualTo(glassProfilingFrame(balanced, 0.75f))
  }

  @Test
  fun containerFourScenarios_useTwoByTwoGridWithContainer2Spacing() {
    val control = GlassProfilingScenario.SourceUpdateContainer2
    val scenario = GlassProfilingScenario.SourceUpdateContainer4

    assertThat(scenario.effectCount).isEqualTo(4)
    assertThat(scenario.memberGap).isEqualTo(control.memberGap)
    assertThat(scenario.containerMergeDistance).isEqualTo(control.containerMergeDistance)
    assertThat(scenario.performanceMode).isEqualTo(control.performanceMode)
    assertThat(glassProfilingGridRowCount(scenario.effectCount)).isEqualTo(2)
    // Existing one-, two-, three- and nine-effect geometries are unchanged.
    assertThat(listOf(1, 2, 3, 9).map(::glassProfilingGridRowCount)).isEqualTo(listOf(1, 1, 1, 3))
  }

  @Test
  fun separatedSixContainerComparison_keepsSixMembersUnmergedAndLayerBlurEligible() {
    val control = GlassProfilingScenario.SourceUpdateContainer2
    val independent = GlassProfilingScenario.SourceUpdateIndependent6
    val container = GlassProfilingScenario.SourceUpdateContainerSeparate6

    listOf(independent, container).forEach { scenario ->
      assertThat(scenario.effectCount, name = scenario.id).isEqualTo(6)
      assertThat(scenario.memberGap, name = scenario.id).isEqualTo(48.dp)
      assertThat(scenario.performanceMode, name = scenario.id).isEqualTo(control.performanceMode)
      assertThat(scenario.performanceMode, name = scenario.id).isEqualTo(HazePerformanceMode.Balanced)
      assertThat(scenario.usesBackdrop, name = scenario.id).isFalse()
      assertThat(scenario.steadyDraw, name = scenario.id).isFalse()
      assertThat(scenario.opticsOverride, name = scenario.id).isNull()
      assertThat(scenario.groupKey, name = scenario.id).isNull()
      assertThat(scenario.joinsAndLeaves, name = scenario.id).isFalse()
      assertThat(scenario.pressesMergedMember, name = scenario.id).isFalse()
      assertThat(scenario.scrollsLazyContainer, name = scenario.id).isFalse()
      assertThat(scenario.resizesLayoutBounds, name = scenario.id).isFalse()
      assertThat(scenario.continuousCorners, name = scenario.id).isFalse()
      assertThat(
        glassProfilingFrame(scenario, 0.75f).sourceOffset,
        name = scenario.id,
      ).isEqualTo(glassProfilingFrame(control, 0.75f).sourceOffset)
    }

    assertThat(independent.containerMergeDistance).isNull()
    val mergeDistance = checkNotNull(container.containerMergeDistance)
    assertThat(mergeDistance).isEqualTo(control.containerMergeDistance)
    // Every horizontal, vertical and diagonal gap in the 3x2 grid is at least memberGap, strictly
    // beyond mergeDistance, and groupKey is null so no clusters or Glass groups form.
    assertThat(container.memberGap).isGreaterThan(mergeDistance)

    val rowCount = glassProfilingGridRowCount(container.effectCount)
    val columnCount = container.effectCount / rowCount
    assertThat(rowCount).isEqualTo(3)
    assertThat(columnCount).isEqualTo(2)

    val gridSize = glassProfilingScenarioSize(container) {
      error("Fixed-size scenarios do not read animation progress")
    }
    assertThat(gridSize).isEqualTo(ProfilingSeparatedSixSurfaceSize)
    assertThat(glassProfilingScenarioSize(independent) { error("Fixed-size") }).isEqualTo(gridSize)

    val memberWidth = (gridSize.width - container.memberGap * (columnCount - 1)) / columnCount
    val memberHeight = (gridSize.height - container.memberGap * (rowCount - 1)) / rowCount
    assertThat(memberWidth).isEqualTo(120.dp)
    assertThat(memberHeight).isEqualTo(84.dp)

    // Assert the style- and mode-side resolveLayerBlurFactor gates against haze-glass's own
    // internal helpers (the whole-sample capture margin is asserted in GlassProfilingSampleTest).
    val targetLayerBlurSigmaPx = resolveGlassLayerBlurSigma(container.performanceMode)
    assertThat(targetLayerBlurSigmaPx).isGreaterThan(0f)

    val resolvedOptics = resolvedOptics(container)
    assertThat(resolvedOptics).isEqualTo(resolvedOptics(independent))
    assertThat(resolvedOptics.progressive).isNull()
    assertThat(resolvedOptics.refractionDetailIntensity).isEqualTo(0f)

    val minDepth = when (val depth = resolvedOptics.depth) {
      is OpticalSizeValue.Fixed -> depth.value
      is OpticalSizeValue.Responsive -> depth.points.minOf { it.value }
    }
    assertThat(minDepth).isGreaterThan(0.0001f)

    val minBlurRadiusDp = when (val radius = resolvedOptics.blurRadius) {
      is OpticalSizeValue.Fixed -> radius.value
      is OpticalSizeValue.Responsive -> radius.points.minOf { it.value }
    }
    // Even at 1x density, the library's input scale keeps the blur above its native wide-blur
    // threshold and produces a blur sigma above targetLayerBlurSigmaPx (factor > 1).
    val inputScale = resolveGlassInputScale(container.performanceMode)
    val minScaledBlurRadiusPx = minBlurRadiusDp.value * inputScale
    assertThat(minScaledBlurRadiusPx).isGreaterThan(nativeWideBlurRadiusThresholdPx())
    val minBlurSigmaPx = semanticBlurRadiusToSigma(minScaledBlurRadiusPx)
    assertThat(minBlurSigmaPx / targetLayerBlurSigmaPx).isGreaterThan(1f)
  }

  @Test
  fun resizeQualityScenarios_keepSourceStationaryAndUseQualityWithOneOrNineEffects() {
    listOf(
      GlassProfilingScenario.ResizeQuality to 1,
      GlassProfilingScenario.ResizeQuality9 to 9,
    ).forEach { (scenario, effectCount) ->
      assertThat(scenario.effectCount).isEqualTo(effectCount)
      assertThat(scenario.performanceMode).isEqualTo(HazePerformanceMode.Quality)
      assertThat(scenario.usesBackdrop).isFalse()
      assertThat(scenario.id).isEqualTo(
        if (effectCount == 1) "resize_quality" else "resize_quality_9",
      )
      assertThat(glassProfilingSourceProgress(scenario) { 0.75f }).isEqualTo(0f)
      assertThat(glassProfilingFrame(scenario, 0f).sourceOffset).isEqualTo(0f)
      assertThat(glassProfilingFrame(scenario, 1f).sourceOffset).isEqualTo(0f)
    }
  }

  @Test
  fun shapeUpdateScenarios_startFromRegularBalancedAndChangeOnlyShapeAndSize() {
    listOf(
      GlassProfilingScenario.ShapeUpdateBalanced to 1,
      GlassProfilingScenario.ShapeUpdateBalanced9 to 9,
    ).forEach { (scenario, effectCount) ->
      assertThat(scenario.id).isEqualTo(
        if (effectCount == 1) "shape_update_balanced" else "shape_update_balanced_9",
      )
      assertThat(scenario.effectCount).isEqualTo(effectCount)
      assertThat(scenario.performanceMode).isEqualTo(HazePerformanceMode.Balanced)
      assertThat(scenario.opticsOverride).isNull()
      assertThat(scenario.fullChroma).isFalse()
      assertThat(scenario.rimEnabled).isTrue()
      assertThat(scenario.usesBackdrop).isFalse()
      assertThat(scenario.resizesLayoutBounds).isTrue()
      assertThat(glassProfilingSourceProgress(scenario) { 0.75f }).isEqualTo(0f)
      listOf(0f, 1f / 6f, 0.5f, 1f).forEach { progress ->
        assertThat(glassProfilingScenarioSize(scenario) { progress })
          .isEqualTo(glassProfilingResizeSize(progress))
      }
    }
  }

  @Test
  fun shapeCornerRadius_followsResizeCyclesFromPillToPanel() {
    val progressPoints = listOf(0f, 1f / 6f, 1f / 3f, 0.5f, 2f / 3f, 5f / 6f, 1f)
    listOf(
      1 to listOf(63f, 24f, 63f, 24f, 63f, 24f, 63f),
      9 to listOf(21f, 8f, 21f, 8f, 21f, 8f, 21f),
    ).forEach { (effectCount, expectedDp) ->
      progressPoints.zip(expectedDp).forEach { (progress, expected) ->
        assertThat(
          glassProfilingShapeCornerRadius(progress, effectCount).value,
          name = "radius at $progress for $effectCount effects",
        ).isCloseTo(expected, 0.01f)
      }
    }
  }

  @Test
  fun resizeSize_runsThreeLinearCyclesBetweenExactBounds() {
    val expectedSizes = listOf(
      0f to (196.dp to 126.dp),
      1f / 6f to (280.dp to 180.dp),
      1f / 3f to (196.dp to 126.dp),
      0.5f to (280.dp to 180.dp),
      2f / 3f to (196.dp to 126.dp),
      5f / 6f to (280.dp to 180.dp),
      1f to (196.dp to 126.dp),
    )

    expectedSizes.forEach { (progress, expected) ->
      val size = glassProfilingResizeSize(progress)
      assertThat(size.width, name = "width at $progress").isEqualTo(expected.first)
      assertThat(size.height, name = "height at $progress").isEqualTo(expected.second)
    }
    listOf(0f, 0.5f, 1f).forEach { progress ->
      assertThat(
        glassProfilingScenarioSize(GlassProfilingScenario.StableQuality) { progress },
      ).isEqualTo(DpSize(280.dp, 180.dp))
    }
    assertThat(
      glassProfilingScenarioSize(GlassProfilingScenario.ResizeQuality) { 0f },
    ).isEqualTo(DpSize(196.dp, 126.dp))
    assertThat(
      glassProfilingScenarioSize(GlassProfilingScenario.ResizeQuality) { 1f },
    ).isEqualTo(DpSize(196.dp, 126.dp))
  }

  @Test
  fun fixedScenarioSize_doesNotReadAnimatedProgress() {
    var progressReads = 0

    val size = glassProfilingScenarioSize(GlassProfilingScenario.StableQuality) {
      progressReads++
      error("Fixed-size scenarios do not use animation progress")
    }

    assertThat(size).isEqualTo(DpSize(280.dp, 180.dp))
    assertThat(progressReads).isEqualTo(0)

    val resizeSize = glassProfilingScenarioSize(GlassProfilingScenario.ResizeQuality) {
      progressReads++
      0.5f
    }
    assertThat(resizeSize).isEqualTo(DpSize(280.dp, 180.dp))
    assertThat(progressReads).isEqualTo(1)
  }

  @Test
  fun state_enforcesSelectingSettlingReadyRunningCompleteOrder() {
    val state = GlassProfilingState()
    assertThat(state.phase).isEqualTo(GlassProfilingPhase.Selecting)
    assertThat(state.start()).isFalse()

    state.select(GlassProfilingScenario.SourceUpdateBalanced)
    assertThat(state.phase).isEqualTo(GlassProfilingPhase.Settling)
    assertThat(state.start()).isFalse()

    state.markReady()
    assertThat(state.phase).isEqualTo(GlassProfilingPhase.Ready)
    assertThat(state.start()).isTrue()
    assertThat(state.phase).isEqualTo(GlassProfilingPhase.Running)

    state.updateProgress(0.4f)
    assertThat(state.progress).isEqualTo(0.4f)
    state.complete()
    assertThat(state.phase).isEqualTo(GlassProfilingPhase.Complete)
    assertThat(state.progress).isEqualTo(1f)
    assertThat(state.start()).isFalse()
  }

  @Test
  fun state_rejectsInvalidProgressAndSelectionDuringRun() {
    val state = GlassProfilingState()
    state.select(GlassProfilingScenario.BlurUpdate)
    state.markReady()
    assertThat(state.start()).isTrue()

    assertFailure { state.updateProgress(Float.NaN) }.isInstanceOf<IllegalArgumentException>()
    assertFailure { state.updateProgress(1.1f) }.isInstanceOf<IllegalArgumentException>()
    assertFailure {
      state.select(GlassProfilingScenario.DepthUpdate)
    }.isInstanceOf<IllegalStateException>()
  }

  @Test
  fun effectAttachScenarios_areDetachedUntilMeasurementStarts() {
    GlassProfilingScenario.entries
      .filter { it.attachesDuringMeasurement && !it.prewarmsBeforeMeasurement }
      .forEach { scenario ->
        GlassProfilingPhase.entries.forEach { phase ->
          assertThat(
            shouldAttachProfilingGlass(scenario, phase),
            name = "${scenario.id}/${phase.id}",
          ).isEqualTo(
            phase == GlassProfilingPhase.Running || phase == GlassProfilingPhase.Complete,
          )
        }
      }

    assertThat(
      GlassProfilingScenario.entries
        .filter { it.attachesDuringMeasurement && !it.prewarmsBeforeMeasurement }
        .map(GlassProfilingScenario::effectCount),
    ).isEqualTo(listOf(1, 3, 9, 2))

    GlassProfilingScenario.entries
      .filter { it.glassEnabled && !it.attachesDuringMeasurement }
      .forEach { scenario ->
        GlassProfilingPhase.entries.forEach { phase ->
          assertThat(
            shouldAttachProfilingGlass(scenario, phase),
            name = "${scenario.id}/${phase.id}",
          ).isTrue()
        }
      }
  }

  @Test
  fun effectReattach_isPrewarmedDetachedAndReattachedAcrossMeasurementBoundary() {
    val scenario = GlassProfilingScenario.EffectReattach

    assertThat(shouldAttachProfilingGlass(scenario, GlassProfilingPhase.Selecting)).isFalse()
    assertThat(shouldAttachProfilingGlass(scenario, GlassProfilingPhase.Settling)).isTrue()
    assertThat(shouldAttachProfilingGlass(scenario, GlassProfilingPhase.Ready)).isFalse()
    assertThat(shouldAttachProfilingGlass(scenario, GlassProfilingPhase.Running)).isTrue()
    assertThat(shouldAttachProfilingGlass(scenario, GlassProfilingPhase.Complete)).isTrue()
  }
}

private fun changedFields(
  first: GlassProfilingFrame,
  second: GlassProfilingFrame,
): Set<String> = buildSet {
  if (first.sourceOffset != second.sourceOffset) add("sourceOffset")
  if (first.markerOffset != second.markerOffset) add("markerOffset")
  if (first.lightPosition != second.lightPosition) add("lightPosition")
  if (first.depth != second.depth) add("depth")
  if (first.blurRadius != second.blurRadius) add("blurRadius")
  if (first.cornerRadius != second.cornerRadius) add("cornerRadius")
}

// Every constructor parameter except continuousCorners; add new GlassProfilingScenario parameters here.
private fun scenarioParameters(scenario: GlassProfilingScenario): List<Any?> = with(scenario) {
  listOf(
    glassEnabled, effectCount, attachesDuringMeasurement, prewarmsBeforeMeasurement, steadyDraw,
    rimEnabled, performanceMode, opticsOverride, fullChroma, usesBackdrop, resizesLayoutBounds,
    memberGap, containerMergeDistance, scrollsSource, scrollsLazyContainer, groupKey,
    pressesMergedMember, joinsAndLeaves,
  )
}

// These haze-glass helpers are internal; reflect on them (as in GlassProfilingStyleTest) so library
// policy or threshold changes fail this test instead of drifting behind mirrored constants.
private fun resolvedOptics(scenario: GlassProfilingScenario): GlassOptics {
  val style = profilingGlassStyle(scenario, glassProfilingFrame(scenario, 0.75f), Color.White) { null }
  val appearance = Class.forName("dev.chrisbanes.haze.glass.GlassSystemAppearance").getField("Light").get(null)
  val resolve = Class.forName("dev.chrisbanes.haze.glass.GlassStyleKt")
    .methods.single { it.name == "resolveGlassStyleValues" }
  val values = resolve.invoke(null, GlassStyle, style, appearance)
  return values.javaClass.getMethod("getOptics").invoke(values) as GlassOptics
}

private fun resolveGlassLayerBlurSigma(mode: HazePerformanceMode): Float = Class
  .forName("dev.chrisbanes.haze.glass.GlassPerformanceModePoliciesKt")
  .methods.single { it.name == "resolveGlassLayerBlurSigma" }
  .invoke(null, mode) as Float

private fun resolveGlassInputScale(mode: HazePerformanceMode): Float = Class
  .forName("dev.chrisbanes.haze.glass.GlassPerformanceModePoliciesKt")
  .methods.single { it.name == "resolveGlassInputScale" }
  .invoke(null, mode) as Float

private fun semanticBlurRadiusToSigma(radiusPx: Float): Float {
  val companion = Class.forName("dev.chrisbanes.haze.glass.SemanticBlurKernel")
    .getField("Companion").get(null)
  return companion.javaClass.methods.single { it.name == "radiusToSigma" }
    .invoke(companion, radiusPx) as Float
}

private fun nativeWideBlurRadiusThresholdPx(): Float = Class
  .forName("dev.chrisbanes.haze.glass.SemanticBlurPlan")
  .getField("NATIVE_BLUR_RADIUS_THRESHOLD_PX")
  .getFloat(null)
