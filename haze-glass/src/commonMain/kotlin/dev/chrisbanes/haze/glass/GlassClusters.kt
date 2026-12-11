// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection
import dev.chrisbanes.haze.HazeEffectContentTransform
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.Poko
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/** Value key deliberately excludes member geometry, colours and interaction declarations. */
internal data class GlassMergeKey(
  val input: HazeInput,
  /** Members that disabled layer expansion only merge with each other, keeping their bounds. */
  val expandLayerBounds: Boolean,
  val qualityFraction: Float,
  val optics: GlassOptics,
  val resolvedOptics: ResolvedGlassOptics,
  val surfaceProfile: SurfaceProfile,
  val specularIntensity: Float,
  val specularExponent: Float,
  val edgeShadow: Color,
  val edgeSoftnessPx: Float,
  val ambientResponse: Float,
  val chromaticAberrationStrength: Float,
  val chromaticAberrationMode: ChromaticAberrationMode,
  val contrast: Float,
  val whitePoint: Float,
  val chromaMultiplier: Float,
  val contentNormalBlend: Float,
  val fresnelExponent: Float,
  // Light position is per member (GlassMemberSnapshot.lightAlignment), so it never gates merging.
  val layoutDirection: LayoutDirection,
  val alpha: Float,
  val rimHighlight: GlassRimHighlight,
  /** A cluster draws one outline from its first member's material. */
  val edgeOutline: GlassEdgeOutline,
)

internal fun glassMergeKey(
  input: HazeInput,
  expandLayerBounds: Boolean,
  qualityFraction: Float,
  effect: GlassRuntimeEffect,
  material: ResolvedGlassStyle,
  layoutDirection: LayoutDirection,
): GlassMergeKey = GlassMergeKey(
  input, expandLayerBounds, qualityFraction, effect.optics, material.resolvedOptics,
  material.surfaceProfile, material.specularIntensity, material.specularExponent,
  material.edgeShadow, material.edgeSoftnessPx, material.ambientResponse,
  material.chromaticAberrationStrength, material.chromaticAberrationMode,
  material.contrast, material.whitePoint, material.chromaMultiplier,
  material.contentNormalBlend, material.fresnelExponent, layoutDirection, material.alpha,
  material.rimHighlight,
  material.edgeOutline,
)

/**
 * Registration identity survives geometry updates; ordering is the input list's ordering.
 * Merged fields only model translated, axis-aligned rects, so other transforms never merge; neither
 * does a member whose interaction scale is currently non-uniform.
 * [rect] includes the member's interaction transform and drives clustering; [layoutRect] does not,
 * so surface bounds and optics stay put while a member is pressed.
 * A member with a [link] is transitioning with that member and stays connected to it at any gap.
 * A [fading] member's alpha differs from any field it could join, so it never merges.
 * [sourceSelection] is the source areas the member's input resolved to.
 * [sampleLayoutRect] is the unpressed rect content samples through; a ghost keeps its live
 * member's, as its [layoutRect] is its drawn rect.
 * [groupKey] is the member's declared Glass group. Merging uses the corner radii and smoothing of
 * each member's [shape]. A group draws with its first member's shape.
 * [interactionTransform] is the member-local transform [rect] was computed from, null at identity,
 * and [transformPivot] its pivot; a group scales with them (see [glassGroupTransform]).
 */
internal data class GlassMemberSnapshot(
  val identity: GlassContainerParticipant,
  val rect: Rect,
  val key: GlassMergeKey,
  val material: ResolvedGlassStyle,
  val translationOnly: Boolean,
  val layoutRect: Rect,
  val link: GlassContainerParticipant? = null,
  val fading: Boolean = false,
  val sourceSelection: Set<Any> = emptySet(),
  val sampleLayoutRect: Rect = layoutRect,
  val groupKey: Any? = null,
  val shape: CornerBasedShape? = null,
  val interactionTransform: HazeEffectContentTransform? = null,
  val transformPivot: GlassTransformPivot = GlassTransformPivot.Pointer,
  /** The member's own static light, resolved against its drawn rect when it merges. */
  val lightAlignment: Alignment = Alignment.Center,
)

/** Whether two members declare the same Glass group. */
internal fun GlassMemberSnapshot.isGroupedWith(other: GlassMemberSnapshot): Boolean =
  groupKey != null && groupKey == other.groupKey

/**
 * [groups] partitions the cluster into drawn units: a Glass group is one unit, every other member
 * a singleton unit. [members] is the flat, registration-ordered list of them.
 */
@Poko
internal class GlassCluster(val groups: List<List<GlassMemberSnapshot>>) {
  val members: List<GlassMemberSnapshot> = groups.flatten()
}

@Poko
internal class GlassClusterOverflow(val members: List<GlassContainerParticipant>, val excessCount: Int)

@Poko
internal class GlassClusterModel(
  val surfaces: List<GlassCluster>,
  val opticalSize: Size?,
  val overflow: List<GlassClusterOverflow>,
)

internal fun Rect.isValidGlassMember(): Boolean =
  left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
    width > 0f && height > 0f

/** [sizes] are members' untransformed layout sizes, so rotation or scale never changes the optical size. */
internal fun glassOpticalSize(sizes: List<Size>): Size? = sizes
  .filter { it.width.isFinite() && it.height.isFinite() && it.minDimension > 0f }
  .maxOfOrNull { it.minDimension }
  ?.let { Size(it, it) }

/** Bounding box of a non-empty collection of rects. */
internal fun Iterable<Rect>.union(): Rect = reduce { a, b ->
  Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))
}

/** The member a Glass group scales with, and that member's transform in the group's frame. */
internal class GlassGroupTransform(val member: GlassMemberSnapshot, val transform: HazeEffectContentTransform)

/**
 * A Glass group scales with the member whose transform deviates most from identity, so a member
 * still settling after a release never hides a newer press. It scales about that member's pivot,
 * mapped into the frame of the group's layout union.
 */
internal fun List<GlassMemberSnapshot>.glassGroupTransform(): GlassGroupTransform? {
  val (member, transform) = mapNotNull { member -> member.interactionTransform?.let { member to it } }
    .maxByOrNull { (_, transform) -> maxOf(abs(1f - transform.scaleX), abs(1f - transform.scaleY)) }
    ?: return null
  val union = map { it.layoutRect }.union()
  val pivot = if (member.transformPivot == GlassTransformPivot.Center) {
    Offset(union.width / 2f, union.height / 2f)
  } else {
    member.layoutRect.topLeft - union.topLeft + transform.pivot
  }
  return GlassGroupTransform(member, HazeEffectContentTransform(transform.scaleX, transform.scaleY, pivot))
}

/** The rect a Glass group draws over: its layout union, scaled by [glassGroupTransform]. */
internal fun List<GlassMemberSnapshot>.glassGroupRect(): Rect {
  val union = map { it.layoutRect }.union()
  return glassGroupTransform()?.let { union.transformedBy(it.transform) } ?: union
}

/** Euclidean distance between closest rectangle points, including diagonal gaps. */
internal fun glassMemberGap(a: Rect, b: Rect): Float = hypot(
  maxOf(a.left - b.right, b.left - a.right, 0f),
  maxOf(a.top - b.bottom, b.top - a.bottom, 0f),
)

/**
 * Partitions [members], in order, into units. A unit grows while the next member has the unit's
 * non-null group key and merge key and is neither fading nor rotated or scaled; any other member
 * ends the unit, so a non-consecutive group splits into runs (ADR-0013: merging never reorders).
 */
internal fun formGlassGroupUnits(members: List<GlassMemberSnapshot>): List<List<GlassMemberSnapshot>> {
  val units = mutableListOf<MutableList<GlassMemberSnapshot>>()
  for (member in members) {
    val unit = units.lastOrNull()
    val first = unit?.first()
    if (
      first != null && member.isGroupedWith(first) && first.canCluster() && member.canCluster() && member.key == first.key
    ) {
      unit += member
    } else {
      units += mutableListOf(member)
    }
  }
  return units
}

/**
 * The union of the layout rects of the unit each member of [ordered] belongs to, by identity, formed
 * as [clusterGlassMembers] forms units. Members it leaves out have no entry. Members in [excluded]
 * still take their place in the order, but their rects are left out of the bounds: they are not
 * visible yet, so they do not stretch their unit.
 */
internal fun glassUnitLayoutBounds(ordered: List<GlassMemberSnapshot>, excluded: Set<GlassContainerParticipant> = emptySet()): Map<GlassContainerParticipant, Rect> =
  formGlassGroupUnits(ordered.filter { it.rect.isValidGlassMember() }).flatMap { unit ->
    val bounds = unit.filter { it.identity !in excluded }.map { it.layoutRect }.takeIf { it.isNotEmpty() }?.union()
    unit.mapNotNull { member -> bounds?.let { member.identity to it } }
  }.toMap()

private fun GlassMemberSnapshot.canCluster() = translationOnly && !fading

/** [opticalSize] defaults to every member's layout rect; a container passes its live members' only. */
internal fun clusterGlassMembers(
  members: List<GlassMemberSnapshot>,
  mergeDistancePx: Float,
  opticalSize: Size? = glassOpticalSize(members.filter { it.rect.isValidGlassMember() }.map { it.layoutRect.size }),
): GlassClusterModel {
  requireFiniteNonNegative("mergeDistancePx", mergeDistancePx)
  val valid = members.filter { it.rect.isValidGlassMember() }
  // Clustering works on units: gaps use a unit's bounds, a member's link counts for its whole unit,
  // and the cap and the consecutive-run split count units.
  val units = formGlassGroupUnits(valid)
  // A group draws scaled about its pressed member's pivot, so a grown group reaches past its
  // members' own rects; a shrunk one stays inside them, keeping their union.
  val unitRects = units.map { unit ->
    if (unit.size == 1) unit.single().rect else (unit.map { it.rect } + unit.glassGroupRect()).union()
  }
  val remaining = units.indices.toMutableList()
  val surfaces = mutableListOf<GlassCluster>()
  val overflow = mutableListOf<GlassClusterOverflow>()
  while (remaining.isNotEmpty()) {
    val component = mutableListOf(remaining.removeAt(0))
    var cursor = 0
    while (cursor < component.size) {
      val unitIndex = component[cursor++]
      val unit = units[unitIndex]
      val member = unit.first()
      val iterator = remaining.iterator()
      while (iterator.hasNext()) {
        val index = iterator.next()
        val candidateUnit = units[index]
        val candidate = candidateUnit.first()
        // The gap or link test is cheap and rejects most pairs; the key comparison is a deep equals.
        if (
          member.canCluster() && candidate.canCluster() &&
          (
            // Start the field before its bridge closes, so facing edges stretch continuously.
            glassMemberGap(unitRects[unitIndex], unitRects[index]) < mergeDistancePx ||
              unit.any { a -> candidateUnit.any { b -> a.link === b.identity || b.link === a.identity } }
            ) &&
          member.key == candidate.key
        ) {
          component += index
          iterator.remove()
        }
      }
    }
    val sorted = component.sorted()
    // A merged surface draws at one z-position, so only consecutive registrations may share one;
    // an intervening surface splits the component into runs first, then each run, one drawn
    // surface, is capped (ADR-0013: merging never reorders members).
    // ponytail: a run linked only through units outside it still shares one field (no false bridge,
    // but no dome); split runs by direct edges if that ever shows.
    var excess = 0
    var start = 0
    for (end in 1..sorted.size) {
      if (end < sorted.size && sorted[end] == sorted[end - 1] + 1) continue
      val run = sorted.subList(start, end)
      surfaces += run.take(MAX_GLASS_MERGED_MEMBERS).toCluster(units)
      run.drop(MAX_GLASS_MERGED_MEMBERS).forEach { surfaces += listOf(it).toCluster(units) }
      excess += maxOf(0, run.size - MAX_GLASS_MERGED_MEMBERS)
      start = end
    }
    if (excess > 0) {
      overflow += GlassClusterOverflow(sorted.flatMap { units[it] }.map { it.identity }, excess)
    }
  }
  // An intervening singleton must retain registration order relative to disjoint components.
  return GlassClusterModel(
    surfaces.sortedBy { surface -> valid.indexOf(surface.members.first()) },
    opticalSize,
    overflow,
  )
}

private fun List<Int>.toCluster(units: List<List<GlassMemberSnapshot>>) =
  GlassCluster(map { units[it] })

/**
 * This model, clustered from [previous], re-placed at [members], or null unless [members] are
 * [previous] in the same order translated by one offset with every other field equal. Clustering
 * reads only relative geometry, so a scrolling container keeps its partition without clustering
 * again; [opticalSize] is passed through as [clusterGlassMembers] would.
 *
 * Only whole-pixel offsets and rects qualify: their sums and gaps are exact, while a fractional
 * translation can round a gap across the merge distance and change a fresh clustering's result.
 */
internal fun GlassClusterModel.translatedTo(
  previous: List<GlassMemberSnapshot>,
  members: List<GlassMemberSnapshot>,
  opticalSize: Size?,
): GlassClusterModel? {
  if (members.size != previous.size || members.isEmpty()) return null
  val offset = members.first().rect.topLeft - previous.first().rect.topLeft
  if (!offset.x.isExactPixel() || !offset.y.isExactPixel()) return null
  val placed = HashMap<GlassContainerParticipant, GlassMemberSnapshot>(members.size)
  for (i in members.indices) {
    val member = members[i]
    val before = previous[i]
    val expected = before.copy(
      rect = before.rect.translate(offset),
      layoutRect = before.layoutRect.translate(offset),
      sampleLayoutRect = before.sampleLayoutRect.translate(offset),
    )
    if (member != expected || !before.rect.isExactPixels() || !member.rect.isExactPixels()) return null
    placed[member.identity] = member
  }
  return GlassClusterModel(
    surfaces.map { cluster -> GlassCluster(cluster.groups.map { unit -> unit.map { placed.getValue(it.identity) } }) },
    opticalSize,
    overflow,
  )
}

/** Whole numbers below 2^23 in magnitude, whose sums and differences floats represent exactly. */
internal fun Float.isExactPixel(): Boolean = this == floor(this) && abs(this) < EXACT_PIXEL_LIMIT

internal fun Rect.isExactPixels(): Boolean = left.isExactPixel() && top.isExactPixel() && right.isExactPixel() && bottom.isExactPixel()

private const val EXACT_PIXEL_LIMIT = (1 shl 23).toFloat()
