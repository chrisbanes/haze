// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.sample

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.OpticalSizeValue

internal const val GLASS_PROFILING_DURATION_MILLIS: Int = 3_000
internal const val GLASS_PROFILING_SETTLING_FRAMES: Int = 8

private val ProfilingProgressiveOptics = GlassOptics(
  progressive = HazeProgressive.verticalGradient(
    startIntensity = 0f,
    endIntensity = 1f,
  ),
)
private val ProfilingNoRefractionOptics = GlassOptics(refractionStrength = 0f)
private val ProfilingNoBlurOptics = GlassOptics(depth = OpticalSizeValue.Fixed(0f), blurRadius = OpticalSizeValue.Fixed(0.dp))

internal enum class GlassProfilingScenario(
  val id: String,
  val glassEnabled: Boolean = true,
  val effectCount: Int = 1,
  val attachesDuringMeasurement: Boolean = false,
  val prewarmsBeforeMeasurement: Boolean = false,
  val steadyDraw: Boolean = false,
  val rimEnabled: Boolean = true,
  val performanceMode: HazePerformanceMode = HazePerformanceMode.Default,
  val opticsOverride: GlassOptics? = null,
  val fullChroma: Boolean = false,
  val usesBackdrop: Boolean = false,
  val resizesLayoutBounds: Boolean = false,
  val memberGap: Dp = 0.dp,
  val containerMergeDistance: Dp? = null,
  val scrollsSource: Boolean = false,
  val scrollsLazyContainer: Boolean = false,
  val groupKey: String? = null,
  val pressesMergedMember: Boolean = false,
  val joinsAndLeaves: Boolean = false,
  val continuousCorners: Boolean = false,
) {
  EffectAttach(
    id = "effect_attach",
    attachesDuringMeasurement = true,
  ),
  EffectAttach3(
    id = "effect_attach_3",
    effectCount = 3,
    attachesDuringMeasurement = true,
  ),
  EffectAttach9(
    id = "effect_attach_9",
    effectCount = 9,
    attachesDuringMeasurement = true,
  ),
  EffectReattach(
    id = "effect_reattach",
    attachesDuringMeasurement = true,
    prewarmsBeforeMeasurement = true,
  ),
  StableQuality(
    id = "stable_quality",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Quality,
  ),
  BackdropStableQuality(
    id = "backdrop_stable_quality",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Quality,
    usesBackdrop = true,
  ),
  StableBalanced(
    id = "stable_balanced",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Balanced,
  ),
  StablePerformance(
    id = "stable_performance",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Performance,
  ),
  StableFixed0(
    id = "stable_fixed_0",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Fixed(0f),
  ),
  StableFixed25(
    id = "stable_fixed_25",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Fixed(0.25f),
  ),
  StableFixed33(
    id = "stable_fixed_33",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Fixed(1f / 3f),
  ),
  StableFixed50(
    id = "stable_fixed_50",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Fixed(0.5f),
  ),
  StableFixed75(
    id = "stable_fixed_75",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Fixed(0.75f),
  ),
  StableFixed100(
    id = "stable_fixed_100",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Fixed(1f),
  ),
  SteadyFull3(
    id = "steady_full_3",
    effectCount = 3,
    steadyDraw = true,
  ),
  SteadyFull9(
    id = "steady_full_9",
    effectCount = 9,
    steadyDraw = true,
  ),
  SteadyProgressive(
    id = "steady_progressive",
    steadyDraw = true,
    opticsOverride = ProfilingProgressiveOptics,
  ),
  SteadyProgressive9(
    id = "steady_progressive_9",
    effectCount = 9,
    steadyDraw = true,
    opticsOverride = ProfilingProgressiveOptics,
  ),
  SteadyFullChroma(
    id = "steady_full_chroma",
    steadyDraw = true,
    fullChroma = true,
  ),
  SteadyFullChroma9(
    id = "steady_full_chroma_9",
    effectCount = 9,
    steadyDraw = true,
    fullChroma = true,
  ),
  SteadyNoRim(
    id = "steady_no_rim",
    steadyDraw = true,
    rimEnabled = false,
  ),
  SteadyNoRim9(
    id = "steady_no_rim_9",
    effectCount = 9,
    steadyDraw = true,
    rimEnabled = false,
  ),
  SteadyNoRefraction(
    id = "steady_no_refraction",
    steadyDraw = true,
    opticsOverride = ProfilingNoRefractionOptics,
  ),
  SteadyNoRefraction9(
    id = "steady_no_refraction_9",
    effectCount = 9,
    steadyDraw = true,
    opticsOverride = ProfilingNoRefractionOptics,
  ),
  SteadyNoBlur(
    id = "steady_no_blur",
    steadyDraw = true,
    opticsOverride = ProfilingNoBlurOptics,
  ),
  SteadyNoBlur9(
    id = "steady_no_blur_9",
    effectCount = 9,
    steadyDraw = true,
    opticsOverride = ProfilingNoBlurOptics,
  ),
  SteadyDepth50(
    id = "steady_depth_50",
    steadyDraw = true,
    opticsOverride = GlassOptics(depth = OpticalSizeValue.Fixed(0.5f)),
  ),
  SteadyPerformanceNine(
    id = "steady_performance_9",
    effectCount = 9,
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Performance,
  ),
  SteadyNoGlass(
    id = "steady_no_glass",
    glassEnabled = false,
    steadyDraw = true,
  ),
  RetainedReuse("retained_reuse"),
  InteractionUpdate("interaction_update"),
  InteractionUpdate9("interaction_update_9", effectCount = 9),
  OpticalUpdate("optical_update"),
  DepthUpdate("depth_update", opticsOverride = GlassOptics()),
  BlurUpdate("blur_update", opticsOverride = GlassOptics()),
  SourceUpdateQuality(
    id = "source_update_quality",
    performanceMode = HazePerformanceMode.Quality,
  ),
  BackdropSourceUpdateQuality(
    id = "backdrop_source_update_quality",
    performanceMode = HazePerformanceMode.Quality,
    usesBackdrop = true,
  ),
  SourceUpdateBalanced(
    id = "source_update_balanced",
    performanceMode = HazePerformanceMode.Balanced,
  ),
  SourceUpdatePerformance(
    id = "source_update_performance",
    performanceMode = HazePerformanceMode.Performance,
  ),
  SourceUpdateFixed0(
    id = "source_update_fixed_0",
    performanceMode = HazePerformanceMode.Fixed(0f),
  ),
  SourceUpdateFixed25(
    id = "source_update_fixed_25",
    performanceMode = HazePerformanceMode.Fixed(0.25f),
  ),
  SourceUpdateFixed33(
    id = "source_update_fixed_33",
    performanceMode = HazePerformanceMode.Fixed(1f / 3f),
  ),
  SourceUpdateFixed50(
    id = "source_update_fixed_50",
    performanceMode = HazePerformanceMode.Fixed(0.5f),
  ),
  SourceUpdateFixed75(
    id = "source_update_fixed_75",
    performanceMode = HazePerformanceMode.Fixed(0.75f),
  ),
  SourceUpdateFixed100(
    id = "source_update_fixed_100",
    performanceMode = HazePerformanceMode.Fixed(1f),
  ),
  SourceUpdate9("source_update_9", effectCount = 9),
  BackdropSourceUpdate9(
    id = "backdrop_source_update_9",
    effectCount = 9,
    usesBackdrop = true,
  ),
  SourceUpdateNoGlass("source_update_no_glass", glassEnabled = false),

  // The container pair shares its geometry: members join one cluster when their gap is below the
  // 32 dp merge distance, and the 12 dp gap is below half of it, so the container scenario draws
  // one two-member Glass cluster with a standalone weight of 0.
  SourceUpdateIndependent2(
    id = "source_update_independent_2",
    effectCount = 2,
    memberGap = 12.dp,
  ),
  SourceUpdateContainer2(
    id = "source_update_container_2",
    effectCount = 2,
    memberGap = 12.dp,
    containerMergeDistance = 32.dp,
  ),
  ResizeQuality(
    id = "resize_quality",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Quality,
    resizesLayoutBounds = true,
  ),
  ResizeQuality9(
    id = "resize_quality_9",
    effectCount = 9,
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Quality,
    resizesLayoutBounds = true,
  ),
  ShapeUpdateBalanced(
    id = "shape_update_balanced",
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Balanced,
    resizesLayoutBounds = true,
  ),
  ShapeUpdateBalanced9(
    id = "shape_update_balanced_9",
    effectCount = 9,
    steadyDraw = true,
    performanceMode = HazePerformanceMode.Balanced,
    resizesLayoutBounds = true,
  ),
  SourceScrollBalanced(
    id = "source_scroll_balanced",
    performanceMode = HazePerformanceMode.Balanced,
    scrollsSource = true,
  ),
  SourceScrollBalanced9(
    id = "source_scroll_balanced_9",
    effectCount = 9,
    performanceMode = HazePerformanceMode.Balanced,
    scrollsSource = true,
  ),

  // The 12 dp gap is below the 16 dp merge distance, so adjacent members join clusters (at most
  // four per connected component). That makes this the reclustering cost while the grid scrolls;
  // LazyIndependentScroll is its like-for-like pair without a container.
  LazyContainerScroll(
    id = "lazy_container_scroll",
    performanceMode = HazePerformanceMode.Balanced,
    memberGap = 12.dp,
    containerMergeDistance = 16.dp,
    scrollsLazyContainer = true,
  ),

  // The remaining container scenarios use the changing source of SourceUpdateContainer2, except
  // where noted, so each differs from that control in one variable.

  // A 24 dp resting gap is between half and the full 32 dp merge distance, so the members still
  // join one cluster but each keeps a standalone weight above 0.
  ContainerGap2(
    id = "container_gap_2",
    effectCount = 2,
    memberGap = 24.dp,
    containerMergeDistance = 32.dp,
  ),

  // Four fixed-size slots in one container; members join and leave on a fixed schedule.
  ContainerJoinLeave(
    id = "container_join_leave",
    effectCount = 4,
    memberGap = 12.dp,
    containerMergeDistance = 32.dp,
    joinsAndLeaves = true,
  ),

  // Three members share one groupKey 48 dp apart, beyond the 32 dp merge distance.
  ContainerGroup3(
    id = "container_group_3",
    effectCount = 3,
    memberGap = 48.dp,
    containerMergeDistance = 32.dp,
    groupKey = "profiling-group",
  ),

  // The first member is pressed and released three times; the second has no interaction source.
  ContainerPress2(
    id = "container_press_2",
    effectCount = 2,
    memberGap = 12.dp,
    containerMergeDistance = 32.dp,
    pressesMergedMember = true,
  ),

  // LazyContainerScroll geometry with independent Glass members instead of a container.
  LazyIndependentScroll(
    id = "lazy_independent_scroll",
    performanceMode = HazePerformanceMode.Balanced,
    memberGap = 12.dp,
    scrollsLazyContainer = true,
  ),

  // Cold initialization of the two-member container, measured like EffectAttach.
  EffectAttachContainer2(
    id = "effect_attach_container_2",
    effectCount = 2,
    memberGap = 12.dp,
    containerMergeDistance = 32.dp,
    attachesDuringMeasurement = true,
  ),

  // Shader-cost rows (#1766). Each continuous row differs from its circular control only in
  // ContinuousRoundedCornerShape(16.dp), and the four-member rows use the container_2 gap and merge
  // distance in a 2x2 grid.
  SourceUpdateBalancedContinuous(
    id = "source_update_balanced_continuous",
    performanceMode = HazePerformanceMode.Balanced,
    continuousCorners = true,
  ),
  SourceUpdateContainer2Continuous(
    id = "source_update_container_2_continuous",
    effectCount = 2,
    memberGap = 12.dp,
    containerMergeDistance = 32.dp,
    continuousCorners = true,
  ),
  SourceUpdateContainer4(
    id = "source_update_container_4",
    effectCount = 4,
    memberGap = 12.dp,
    containerMergeDistance = 32.dp,
  ),
  SourceUpdateContainer4Continuous(
    id = "source_update_container_4_continuous",
    effectCount = 4,
    memberGap = 12.dp,
    containerMergeDistance = 32.dp,
    continuousCorners = true,
  ),

  // Performance mode, where continuous corners use circular optics (#1766).
  SourceUpdateContainer4ContinuousPerformance(
    id = "source_update_container_4_continuous_performance",
    performanceMode = HazePerformanceMode.Performance,
    effectCount = 4,
    memberGap = 12.dp,
    containerMergeDistance = 32.dp,
    continuousCorners = true,
  ),

  // Six fixed-size members in a 3x2 grid (120x84 dp each) with 48 dp gaps, beyond the 32 dp merge
  // distance, so no clusters or Glass groups form and the container draws six separate surfaces.
  SourceUpdateIndependent6(
    id = "source_update_independent_6",
    effectCount = 6,
    memberGap = 48.dp,
  ),
  SourceUpdateContainerSeparate6(
    id = "source_update_container_separate_6",
    effectCount = 6,
    memberGap = 48.dp,
    containerMergeDistance = 32.dp,
  ),
}

/** Rows of the profiling effect grid: one row up to three effects, 2x2 for four, else three. */
internal fun glassProfilingGridRowCount(effectCount: Int): Int = when {
  effectCount <= 3 -> 1
  effectCount == 4 -> 2
  else -> 3
}

private val ProfilingJoinLeaveMemberCounts = intArrayOf(2, 3, 4, 3, 2, 3)

/** Members shown by [GlassProfilingScenario.ContainerJoinLeave]: one change every half second. */
internal fun glassProfilingJoinLeaveMemberCount(progress: Float): Int {
  require(progress.isFinite() && progress in 0f..1f)
  val step = (progress * ProfilingJoinLeaveMemberCounts.size).toInt()
  return ProfilingJoinLeaveMemberCounts[step.coerceAtMost(ProfilingJoinLeaveMemberCounts.lastIndex)]
}

/** Whether [GlassProfilingScenario.ContainerPress2] holds the first member pressed. */
internal fun glassProfilingPressed(progress: Float): Boolean {
  require(progress.isFinite() && progress in 0f..1f)
  return progress >= 0.10f && progress < 0.25f ||
    progress >= 0.40f && progress < 0.55f ||
    progress >= 0.70f && progress < 0.85f
}

// A fixed box that shows about nine rows of five members each, so 40-45 members are visible.
internal val ProfilingLazyContainerSize = DpSize(360.dp, 560.dp)
internal val ProfilingLazyMemberHeight = 56.dp
internal val ProfilingLazyScrollDistance = 1_200.dp
internal const val PROFILING_LAZY_COLUMN_COUNT: Int = 5
internal const val PROFILING_LAZY_ITEM_COUNT: Int = 1_000

internal val ProfilingSurfaceSize = DpSize(280.dp, 180.dp)

// Fits six 120x84 dp members in a 3x2 grid with 48 dp horizontal and vertical gaps.
internal val ProfilingSeparatedSixSurfaceSize = DpSize(288.dp, 348.dp)
private val ProfilingResizeStartSize = DpSize(196.dp, 126.dp)

// Pill (half of the 126 dp start height) at the small size, rounded panel at the large size.
private val ProfilingShapeStartRadius = 63.dp
private val ProfilingShapeEndRadius = 24.dp

// Triangular 0 -> 1 -> 0 phase over three cycles, shared so size and radius cannot drift apart.
private fun glassProfilingResizeCyclePhase(progress: Float): Float {
  require(progress.isFinite() && progress in 0f..1f)
  val cycleProgress = (progress * 6f) % 2f
  return if (cycleProgress <= 1f) cycleProgress else 2f - cycleProgress
}

internal fun glassProfilingResizeSize(progress: Float): DpSize {
  val sizeProgress = glassProfilingResizeCyclePhase(progress)
  return DpSize(
    width = lerp(ProfilingResizeStartSize.width.value, ProfilingSurfaceSize.width.value, sizeProgress).dp,
    height = lerp(ProfilingResizeStartSize.height.value, ProfilingSurfaceSize.height.value, sizeProgress).dp,
  )
}

/** Corner radius of one effect cell, moving in phase with [glassProfilingResizeSize]. */
internal fun glassProfilingShapeCornerRadius(progress: Float, effectCount: Int): Dp {
  val rowCount = if (effectCount <= 3) 1 else 3
  return lerp(
    ProfilingShapeStartRadius.value,
    ProfilingShapeEndRadius.value,
    glassProfilingResizeCyclePhase(progress),
  ).dp / rowCount
}

internal fun glassProfilingScenarioSize(
  scenario: GlassProfilingScenario,
  progress: () -> Float,
): DpSize = when {
  scenario.resizesLayoutBounds -> glassProfilingResizeSize(progress())
  scenario.effectCount == 6 -> ProfilingSeparatedSixSurfaceSize
  else -> ProfilingSurfaceSize
}

internal enum class GlassProfilingPhase(val id: String) {
  Selecting("selecting"),
  Settling("settling"),
  Ready("ready"),
  Running("running"),
  Complete("complete"),
}

@Immutable
internal data class GlassProfilingFrame(
  val sourceOffset: Float = 0f,
  val markerOffset: Float = 0f,
  val lightPosition: Offset = Offset(0.25f, 0.25f),
  val depth: Float = 1f,
  val blurRadius: Dp = 14.dp,
  val cornerRadius: Dp? = null,
)

internal fun glassProfilingFrame(
  scenario: GlassProfilingScenario,
  progress: Float,
): GlassProfilingFrame {
  require(progress.isFinite() && progress in 0f..1f)
  val base = GlassProfilingFrame()
  return when (scenario) {
    GlassProfilingScenario.EffectAttach,
    GlassProfilingScenario.EffectAttach3,
    GlassProfilingScenario.EffectAttach9,
    GlassProfilingScenario.EffectReattach,
    GlassProfilingScenario.StableQuality,
    GlassProfilingScenario.ResizeQuality,
    GlassProfilingScenario.ResizeQuality9,
    GlassProfilingScenario.BackdropStableQuality,
    GlassProfilingScenario.StableBalanced,
    GlassProfilingScenario.StablePerformance,
    GlassProfilingScenario.StableFixed0,
    GlassProfilingScenario.StableFixed25,
    GlassProfilingScenario.StableFixed33,
    GlassProfilingScenario.StableFixed50,
    GlassProfilingScenario.StableFixed75,
    GlassProfilingScenario.StableFixed100,
    GlassProfilingScenario.SteadyFull3,
    GlassProfilingScenario.SteadyFull9,
    GlassProfilingScenario.SteadyProgressive,
    GlassProfilingScenario.SteadyProgressive9,
    GlassProfilingScenario.SteadyFullChroma,
    GlassProfilingScenario.SteadyFullChroma9,
    GlassProfilingScenario.SteadyNoRim,
    GlassProfilingScenario.SteadyNoRim9,
    GlassProfilingScenario.SteadyNoRefraction,
    GlassProfilingScenario.SteadyNoRefraction9,
    GlassProfilingScenario.SteadyNoBlur,
    GlassProfilingScenario.SteadyNoBlur9,
    GlassProfilingScenario.SteadyDepth50,
    GlassProfilingScenario.SteadyPerformanceNine,
    GlassProfilingScenario.SteadyNoGlass,
    GlassProfilingScenario.InteractionUpdate,
    GlassProfilingScenario.InteractionUpdate9,
    GlassProfilingScenario.SourceScrollBalanced,
    GlassProfilingScenario.SourceScrollBalanced9,
    GlassProfilingScenario.LazyContainerScroll,
    GlassProfilingScenario.LazyIndependentScroll,
    GlassProfilingScenario.EffectAttachContainer2,
    -> base
    GlassProfilingScenario.RetainedReuse -> base.copy(
      markerOffset = lerp(-0.4f, 0.4f, progress),
    )
    GlassProfilingScenario.OpticalUpdate -> base.copy(
      lightPosition = Offset(lerp(0.2f, 0.8f, progress), 0.2f),
    )
    GlassProfilingScenario.DepthUpdate -> base.copy(
      depth = lerp(0.15f, 0.85f, progress),
    )
    GlassProfilingScenario.BlurUpdate -> base.copy(
      blurRadius = lerp(4f, 28f, progress).dp,
    )
    GlassProfilingScenario.ShapeUpdateBalanced,
    GlassProfilingScenario.ShapeUpdateBalanced9,
    -> base.copy(
      cornerRadius = glassProfilingShapeCornerRadius(progress, scenario.effectCount),
    )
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
    -> base.copy(sourceOffset = lerp(-0.08f, 0.08f, progress))
  }
}

internal inline fun glassProfilingSourceProgress(
  scenario: GlassProfilingScenario,
  progress: () -> Float,
): Float = when (scenario) {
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
  -> progress()
  else -> 0f
}

internal fun shouldAttachProfilingGlass(
  scenario: GlassProfilingScenario,
  phase: GlassProfilingPhase,
): Boolean = when {
  !scenario.attachesDuringMeasurement -> true
  scenario.prewarmsBeforeMeasurement ->
    phase == GlassProfilingPhase.Settling ||
      phase == GlassProfilingPhase.Running ||
      phase == GlassProfilingPhase.Complete
  else -> phase == GlassProfilingPhase.Running || phase == GlassProfilingPhase.Complete
}

@Stable
internal class GlassProfilingState {
  var scenario: GlassProfilingScenario? by mutableStateOf(null)
    private set
  var phase: GlassProfilingPhase by mutableStateOf(GlassProfilingPhase.Selecting)
    private set
  var progress: Float by mutableFloatStateOf(0f)
    private set

  fun select(value: GlassProfilingScenario) {
    check(phase != GlassProfilingPhase.Running)
    scenario = value
    progress = 0f
    phase = GlassProfilingPhase.Settling
  }

  fun markReady() {
    check(phase == GlassProfilingPhase.Settling)
    phase = GlassProfilingPhase.Ready
  }

  fun start(): Boolean {
    if (phase != GlassProfilingPhase.Ready) return false
    progress = 0f
    phase = GlassProfilingPhase.Running
    return true
  }

  fun updateProgress(value: Float) {
    check(phase == GlassProfilingPhase.Running)
    require(value.isFinite() && value in 0f..1f)
    progress = value
  }

  fun complete() {
    check(phase == GlassProfilingPhase.Running)
    progress = 1f
    phase = GlassProfilingPhase.Complete
  }
}
