// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import assertk.Assert
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isCloseTo
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import dev.chrisbanes.haze.HazeEffectContentTransform
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeSourceMetadata
import dev.chrisbanes.haze.HazeSourceSelection
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.InternalHazeApi
import kotlin.test.Test

class GlassClustersTest {
  private val effect = GlassRuntimeEffect()
  private val material = resolveGlassStyle(effect, Size(100f, 40f), Density(1f), LayoutDirection.Ltr)
  private val key = glassMergeKey(HazeInput.Content, true, 0.5f, effect, material, LayoutDirection.Ltr)

  private val identities = mutableMapOf<Int, GlassMemberNode>()

  private fun identity(index: Int): GlassMemberNode = identities.getOrPut(index) { glassTestMemberNode() }

  private val GlassMemberSnapshot.index: Int
    get() = identities.entries.single { it.value === identity }.key

  private fun member(index: Int, left: Float = index * 110f, top: Float = 0f) = member(index, Rect(left, top, left + 100f, top + 40f))

  private fun member(index: Int, rect: Rect) = GlassMemberSnapshot(identity(index), rect, key, material, translationOnly = true, layoutRect = rect)

  @Test
  fun inflatedForInteractionScale_growsByPivotWorstCase() {
    val rect = Rect(10f, 20f, 110f, 100f)

    assertThat(rect.inflatedForInteractionScale(1.2f, GlassTransformPivot.Center).edges())
      .isCloseTo(listOf(0f, 12f, 120f, 108f))
    assertThat(rect.inflatedForInteractionScale(1.2f, GlassTransformPivot.Pointer).edges())
      .isCloseTo(listOf(-10f, 4f, 130f, 116f))
    assertThat(rect.inflatedForInteractionScale(1f, GlassTransformPivot.Pointer)).isEqualTo(rect)
    assertThat(rect.inflatedForInteractionScale(0.9f, GlassTransformPivot.Center)).isEqualTo(rect)
  }

  @Test
  fun cluster_strictThresholdAndDiagonalGap() {
    for ((gap, count) in listOf(19f to 1, 20f to 1, 21f to 1, 39f to 1, 40f to 2, 41f to 2)) {
      assertThat(clusterGlassMembers(listOf(member(0), member(1, 100f + gap)), 40f).surfaces.size)
        .isEqualTo(count)
    }
    assertThat(clusterGlassMembers(listOf(member(0), member(1, 112f, 52f)), 40f).surfaces.size)
      .isEqualTo(1)
    assertThat(clusterGlassMembers(listOf(member(0), member(1, 128f, 68f)), 40f).surfaces.size)
      .isEqualTo(1)
    assertThat(clusterGlassMembers(listOf(member(0), member(1, 129f, 69f)), 40f).surfaces.size)
      .isEqualTo(2)
    assertThat(clusterGlassMembers(listOf(member(0), member(1, 30f)), 40f).surfaces.size).isEqualTo(1)
    assertThat(clusterGlassMembers(listOf(member(0), member(1, 30f)), 0f).surfaces.size).isEqualTo(2)
  }

  @Test
  fun cluster_nonTranslationTransformKeepsMemberSeparate() {
    val rotated = member(1, 100f).copy(translationOnly = false)
    val result = clusterGlassMembers(listOf(member(0), rotated, member(2, 200f)), 40f)
    assertThat(result.surfaces.map { surface -> surface.members.map { it.index } })
      .containsExactly(listOf(0), listOf(1), listOf(2))
  }

  @Test
  fun cluster_interveningSurfaceSplitsClusterToPreserveOrder() {
    val other = member(1, 0f, 100f).copy(key = key.copy(alpha = 0.4f))
    val result = clusterGlassMembers(listOf(member(0, 0f), other, member(2, 100f)), 40f)
    assertThat(result.surfaces.map { surface -> surface.members.map { it.index } })
      .containsExactly(listOf(0), listOf(1), listOf(2))
    val capped = listOf(member(0), member(1), member(2), other.copy(identity = identity(3)), member(4, 330f), member(5, 440f))
    assertThat(clusterGlassMembers(capped, 40f).surfaces.map { surface -> surface.members.map { it.index } })
      .containsExactly(listOf(0, 1, 2), listOf(3), listOf(4, 5))
    assertThat(clusterGlassMembers(capped, 40f).overflow).isEmpty()
  }

  @Test
  fun clusterGlassMembers_interveningSurface_capsEachRunAtFour() {
    val x = member(1, 0f, 100f).copy(identity = identity(-1), key = key.copy(alpha = 0.4f))
    val result = clusterGlassMembers(listOf(member(0), x) + (1..5).map { member(it) }, 40f)
    assertThat(result.surfaces.map { surface -> surface.members.map { it.index } })
      .containsExactly(listOf(0), listOf(-1), listOf(1, 2, 3, 4), listOf(5))
    assertThat(result.overflow.single().excessCount).isEqualTo(1)

    // Two over-long runs in one component sum their excess.
    val twoRuns = clusterGlassMembers((0..4).map { member(it) } + x + (5..9).map { member(it) }, 40f)
    assertThat(twoRuns.surfaces.map { surface -> surface.members.map { it.index } })
      .containsExactly(listOf(0, 1, 2, 3), listOf(4), listOf(-1), listOf(5, 6, 7, 8), listOf(9))
    assertThat(twoRuns.overflow.single().excessCount).isEqualTo(2)
  }

  @Test
  fun cluster_linkedOrNearMembersMergeOnlyWithEqualKeys() {
    val first = member(0, 0f)
    // 300 px away, well beyond the 40 px merge distance: only the link can merge it.
    val linked = member(1, 400f).copy(link = first.identity)
    assertThat(clusterGlassMembers(listOf(first, linked), 40f).surfaces.map { it.members.size })
      .containsExactly(2)

    val differentKey = linked.copy(key = key.copy(alpha = 0.4f))
    assertThat(clusterGlassMembers(listOf(first, differentKey), 40f).surfaces.map { it.members.size })
      .containsExactly(1, 1)

    // 10 px apart, within merge distance: proximity alone does not override a different key.
    val near = member(2, 110f).copy(key = key.copy(alpha = 0.4f))
    assertThat(clusterGlassMembers(listOf(first, near), 40f).surfaces.map { it.members.size })
      .containsExactly(1, 1)
  }

  @Test
  fun cluster_membersSharingRefinedSelectionMerge() {
    val state = HazeState()
    val shared: (HazeSourceMetadata) -> Boolean = { it.key != "x" }
    // Same body as `shared`, but a different instance: predicates compare by identity.
    val separate: (HazeSourceMetadata) -> Boolean = { it.key != "x" }

    fun keyFor(selection: HazeSourceSelection) = glassMergeKey(
      HazeInput.Sources(state, selection),
      true,
      0.5f,
      effect,
      material,
      LayoutDirection.Ltr,
    )

    val a = member(0).copy(key = keyFor(HazeSourceSelection.Behind.where(shared)))
    val b = member(1).copy(key = keyFor(HazeSourceSelection.Behind.where(shared)))
    assertThat(clusterGlassMembers(listOf(a, b), 40f).surfaces.map { it.members.size })
      .containsExactly(2)

    val c = member(1).copy(key = keyFor(HazeSourceSelection.Behind.where(separate)))
    assertThat(clusterGlassMembers(listOf(a, c), 40f).surfaces.map { it.members.size })
      .containsExactly(1, 1)
  }

  @Test
  fun cluster_chainUsesConnectedComponents() {
    val result = clusterGlassMembers(List(3) { member(it) }, 40f)
    assertThat(result.surfaces.single().members.map { it.index }).containsExactly(0, 1, 2)
  }

  @Test
  fun cluster_eachMaterialKeyFieldSeparatesMembers() {
    val alternatives = listOf(
      key.copy(input = HazeInput.Sources(HazeState())),
      key.copy(expandLayerBounds = false),
      key.copy(qualityFraction = 1f),
      key.copy(optics = key.optics.copy(depth = OpticalSizeValue.Fixed(0.3f))),
      key.copy(resolvedOptics = key.resolvedOptics.copy(depth = 0.3f)),
      key.copy(surfaceProfile = SurfaceProfile.Concave),
      key.copy(specularIntensity = 0.123f),
      key.copy(specularExponent = 3f),
      key.copy(edgeShadow = Color.Red),
      key.copy(edgeSoftnessPx = 12f),
      key.copy(ambientResponse = 0.123f),
      key.copy(chromaticAberrationStrength = 0.123f),
      key.copy(chromaticAberrationMode = ChromaticAberrationMode.Full),
      key.copy(contrast = 0.123f),
      key.copy(whitePoint = 0.123f),
      key.copy(chromaMultiplier = 0.123f),
      key.copy(contentNormalBlend = 0.123f),
      key.copy(fresnelExponent = key.fresnelExponent + 1f),
      key.copy(layoutDirection = LayoutDirection.Rtl),
      key.copy(alpha = 0.4f),
      key.copy(edgeOutline = GlassEdgeOutline(Color.Black, 2f)),
      key.copy(edgeOutline = key.edgeOutline.copy(topAndBottomStrength = 0.25f)),
    )
    alternatives.forEachIndexed { index, alternative ->
      assertThat(
        clusterGlassMembers(listOf(member(0), member(1).copy(key = alternative)), 40f).surfaces.size,
        "key field $index",
      ).isEqualTo(2)
    }
  }

  @Test
  fun cluster_coloursRadiiAndResolvedLightPositionDoNotSeparate() {
    val changed = material.copy(
      tint = Color.Red,
      backgroundColor = Color.Blue,
      cornerRadii = CornerRadii(4f, 5f, 6f, 7f),
      lightPosition = androidx.compose.ui.geometry.Offset(200f, 300f),
    )
    val otherKey = glassMergeKey(HazeInput.Content, true, 0.5f, effect, changed, LayoutDirection.Ltr)
    assertThat(
      clusterGlassMembers(listOf(member(0), member(1).copy(key = otherKey, material = changed)), 40f)
        .surfaces.size,
    ).isEqualTo(1)
    val clear = GlassRuntimeEffect().apply { style = GlassStyle.clear }
    val clearMaterial = resolveGlassStyle(clear, Size(100f, 40f), Density(1f), LayoutDirection.Ltr)
    val clearKey = glassMergeKey(HazeInput.Content, true, 0.5f, clear, clearMaterial, LayoutDirection.Ltr)
    assertThat(clusterGlassMembers(listOf(member(0), member(1).copy(key = clearKey)), 40f).surfaces.size)
      .isEqualTo(2)
  }

  @Test
  fun mergeKey_ignoresLightAlignment() {
    val lit = GlassRuntimeEffect().apply { style = GlassStyle { lightPosition(Alignment.BottomEnd) } }
    val litMaterial = resolveGlassStyle(lit, Size(100f, 40f), Density(1f), LayoutDirection.Ltr)
    val litKey = glassMergeKey(HazeInput.Content, true, 0.5f, lit, litMaterial, LayoutDirection.Ltr)

    // Each member keeps its own static light inside a merged field, so alignment never splits a cluster.
    assertThat(litKey).isEqualTo(key)
    assertThat(
      clusterGlassMembers(listOf(member(0), member(1).copy(key = litKey, material = litMaterial)), 40f)
        .surfaces.size,
    ).isEqualTo(1)
  }

  @Test
  fun mergeKey_differsByRimHighlight() {
    val highlighted = material.copy(rimHighlight = GlassRimHighlight(0.8f, 3f, 0f))
    val highlightedKey =
      glassMergeKey(HazeInput.Content, true, 0.5f, effect, highlighted, LayoutDirection.Ltr)

    assertThat(highlightedKey).isNotEqualTo(key)
    assertThat(
      clusterGlassMembers(
        listOf(member(0), member(1).copy(key = highlightedKey, material = highlighted)),
        40f,
      ).surfaces.size,
    ).isEqualTo(2)
  }

  @Test
  fun mergeKey_invisibleRimHighlight_mergesWithNoRim() {
    val invisibleRimEffect = GlassRuntimeEffect().apply { style = GlassStyle { rimHighlight(0f, 1.dp, 0.5f) } }
    val invisibleRim = resolveGlassStyle(invisibleRimEffect, Size(100f, 40f), Density(1f), LayoutDirection.Ltr)
    val invisibleRimKey =
      glassMergeKey(HazeInput.Content, true, 0.5f, invisibleRimEffect, invisibleRim, LayoutDirection.Ltr)
    // The default style draws a rim highlight, so compare with the same material without one.
    val noRim = material.copy(rimHighlight = GlassRimHighlight.None)
    val noRimKey = glassMergeKey(HazeInput.Content, true, 0.5f, effect, noRim, LayoutDirection.Ltr)

    assertThat(invisibleRimKey).isEqualTo(noRimKey)
    assertThat(
      clusterGlassMembers(
        listOf(
          member(0).copy(key = noRimKey, material = noRim),
          member(1).copy(key = invisibleRimKey, material = invisibleRim),
        ),
        40f,
      ).surfaces.size,
    ).isEqualTo(1)
  }

  @Test
  fun cluster_firstFourAndSingletonOverflowPreserveRegistrationOrder() {
    for (count in 5..6) {
      val members = List(count) { member(it) }
      val result = clusterGlassMembers(members, 40f)
      assertThat(result.surfaces.map { it.members.size }).isEqualTo(listOf(4) + List(count - 4) { 1 })
      assertThat(result.surfaces.first().members.map { it.index }).containsExactly(0, 1, 2, 3)
      assertThat(result.overflow.single().excessCount).isEqualTo(count - 4)
      val moved = members.map { it.copy(rect = it.rect.translate(10f, 10f)) }
      assertThat(clusterGlassMembers(moved, 40f).surfaces.first().members.map { it.index })
        .containsExactly(0, 1, 2, 3)
      val reattached = members.drop(1) + members.first()
      assertThat(clusterGlassMembers(reattached, 40f).surfaces.first().members.map { it.index })
        .containsExactly(1, 2, 3, 4)
    }
  }

  @Test
  fun cluster_mixedKeysShareOpticalSizeAndInvalidMembersAreDeferred() {
    val card = member(0, Rect(0f, 0f, 300f, 180f))
    val pill = member(1, Rect(310f, 0f, 450f, 64f)).copy(key = key.copy(alpha = 0.5f))
    assertThat(clusterGlassMembers(listOf(card, pill), 40f).opticalSize).isEqualTo(Size(180f, 180f))
    assertThat(clusterGlassMembers(listOf(pill), 40f).opticalSize).isEqualTo(Size(64f, 64f))
    val invalid = listOf(Rect.Zero, Rect(Float.NaN, 0f, 10f, 10f), Rect(10f, 0f, 0f, 10f))
      .map { member(0, it) }
    val result = clusterGlassMembers(invalid, 40f)
    assertThat(result.surfaces).isEmpty()
    assertThat(result.opticalSize).isNull()
    assertThat(clusterGlassMembers(emptyList(), 40f).opticalSize).isNull()
  }

  @Test
  fun translatedTo_uniformTranslationMatchesClustering() {
    // Over the cap, with a group, an invalid member and an intervening key.
    val members = List(6) { member(it) } + grouped(6, 700f) + grouped(7, 900f) +
      member(8, Rect.Zero) + member(9, 1000f).copy(key = key.copy(alpha = 0.4f))
    val model = clusterGlassMembers(members, 40f)
    val moved = members.map {
      it.copy(rect = it.rect.translate(-3f, 57f), layoutRect = it.layoutRect.translate(-3f, 57f), sampleLayoutRect = it.sampleLayoutRect.translate(-3f, 57f))
    }
    val opticalSize = Size(12f, 12f)

    assertThat(model.translatedTo(members, moved, opticalSize)).isEqualTo(clusterGlassMembers(moved, 40f, opticalSize))
  }

  @Test
  fun translatedTo_otherChangesNeedClustering() {
    val members = List(3) { member(it) }
    val model = clusterGlassMembers(members, 40f)
    fun GlassMemberSnapshot.moved(dx: Float) =
      copy(rect = rect.translate(dx, 0f), layoutRect = layoutRect.translate(dx, 0f), sampleLayoutRect = sampleLayoutRect.translate(dx, 0f))
    fun moved(dx: Float) = members.map { it.moved(dx) }

    // The control: a uniform move alone reuses the partition, so each case below fails on its change.
    assertThat(model.translatedTo(members, moved(10f), null)).isNotNull()
    // One member moved further than the others, so gaps changed.
    assertThat(model.translatedTo(members, moved(10f).mapIndexed { i, it -> if (i == 2) it.moved(1f) else it }, null)).isNull()
    // The interaction rect moved without the layout rect.
    assertThat(model.translatedTo(members, members.map { it.copy(rect = it.rect.translate(5f, 0f)) }, null)).isNull()
    assertThat(model.translatedTo(members, moved(10f).reversed(), null)).isNull()
    assertThat(model.translatedTo(members, moved(10f).drop(1), null)).isNull()
    assertThat(model.translatedTo(members, moved(10f).map { it.copy(identity = glassTestMemberNode()) }, null)).isNull()
    assertThat(model.translatedTo(members, moved(10f).mapIndexed { i, it -> if (i == 1) it.copy(fading = true) else it }, null)).isNull()
    assertThat(model.translatedTo(emptyList(), emptyList(), null)).isNull()
  }

  @Test
  fun translatedTo_fractionalTranslationNeedsClustering() {
    fun GlassMemberSnapshot.moved(dx: Float) =
      copy(rect = rect.translate(dx, 0f), layoutRect = layoutRect.translate(dx, 0f), sampleLayoutRect = sampleLayoutRect.translate(dx, 0f))
    // A gap of exactly the merge distance stays separate; moved by -0.1 it rounds to about 39.999992.
    val members = listOf(member(0, Rect(0f, 0f, 100f, 100f)), member(1, Rect(140f, 0f, 240f, 100f)))
    val moved = members.map { it.moved(-0.1f) }
    assertThat(clusterGlassMembers(members, 40f).surfaces.size).isEqualTo(2)
    assertThat(clusterGlassMembers(moved, 40f).surfaces.size).isEqualTo(1)

    assertThat(clusterGlassMembers(members, 40f).translatedTo(members, moved, null)).isNull()
    // Fractional rects stay ineligible even when moved by whole pixels.
    assertThat(clusterGlassMembers(moved, 40f).translatedTo(moved, moved.map { it.moved(1f) }, null)).isNull()
  }

  private fun grouped(index: Int, left: Float, groupKey: Any? = "group") = member(index, left).copy(groupKey = groupKey)

  private fun GlassClusterModel.units() = surfaces.map { surface -> surface.groups.map { unit -> unit.map { it.index } } }

  @Test
  fun cluster_ungroupedMembersFormSingletonUnits() {
    val result = clusterGlassMembers(List(3) { member(it) }, 40f)
    assertThat(result.units()).containsExactly(listOf(listOf(0), listOf(1), listOf(2)))
  }

  @Test
  fun cluster_groupedMembersBeyondMergeDistanceFormOneUnit() {
    // 200 px apart, well beyond the 40 px merge distance: only the shared group key joins them.
    val result = clusterGlassMembers(listOf(grouped(0, 0f), grouped(1, 300f)), 40f)
    assertThat(result.units()).containsExactly(listOf(listOf(0, 1)))
    assertThat(result.surfaces.single().members.map { it.index }).containsExactly(0, 1)
  }

  @Test
  fun cluster_groupMemberWithDifferentKeyIsLeftOut() {
    val other = grouped(1, 110f).copy(key = key.copy(alpha = 0.4f))
    val result = clusterGlassMembers(listOf(grouped(0, 0f), other, grouped(2, 220f)), 40f)
    assertThat(result.units()).containsExactly(listOf(listOf(0)), listOf(listOf(1)), listOf(listOf(2)))
  }

  @Test
  fun cluster_nonConsecutiveGroupMembersSplitIntoRuns() {
    val far = member(1, 600f)
    val result = clusterGlassMembers(listOf(grouped(0, 0f), far, grouped(2, 300f)), 40f)
    assertThat(result.units()).containsExactly(listOf(listOf(0)), listOf(listOf(1)), listOf(listOf(2)))
  }

  @Test
  fun cluster_groupBridgesWithNeighbourByUnitBounds() {
    // The neighbour sits under the gap between the members: 20 px from the group's bounds, but
    // about 54 px from either member alone.
    val neighbour = member(2, 150f, 60f)
    assertThat(clusterGlassMembers(listOf(member(0, 0f), member(1, 300f), neighbour), 40f).surfaces.size)
      .isEqualTo(3)
    assertThat(clusterGlassMembers(listOf(grouped(0, 0f), grouped(1, 300f), neighbour), 40f).units())
      .containsExactly(listOf(listOf(0, 1), listOf(2)))
  }

  @Test
  fun cluster_groupCountsAsOneTowardCap() {
    // A 3-member group plus 3 near members is 4 units: one cluster, no overflow.
    val group = List(3) { grouped(it, it * 110f) }
    val near = List(3) { member(3 + it, 330f + it * 110f) }
    val fits = clusterGlassMembers(group + near, 40f)
    assertThat(fits.units()).containsExactly(listOf(listOf(0, 1, 2), listOf(3), listOf(4), listOf(5)))
    assertThat(fits.overflow).isEmpty()

    // A fifth unit overflows and stays a singleton cluster.
    val overflowing = clusterGlassMembers(group + near + member(6, 660f), 40f)
    assertThat(overflowing.units())
      .containsExactly(listOf(listOf(0, 1, 2), listOf(3), listOf(4), listOf(5)), listOf(listOf(6)))
    assertThat(overflowing.overflow.single().excessCount).isEqualTo(1)
  }

  @Test
  fun cluster_fadingOrNonTranslationMemberLeavesGroup() {
    for (excluded in listOf(grouped(1, 110f).copy(fading = true), grouped(1, 110f).copy(translationOnly = false))) {
      val result = clusterGlassMembers(listOf(grouped(0, 0f), excluded, grouped(2, 220f)), 40f)
      assertThat(result.surfaces.flatMap { it.groups }.map { unit -> unit.map { it.index } })
        .containsExactly(listOf(0), listOf(1), listOf(2))
    }
  }

  @Test
  fun clusterGlassMembers_grownPressedRect_joinsNeighbourBeyondRestGap() {
    val layout = Rect(0f, 0f, 100f, 40f)
    // A 1.2x press about the centre; the rest gap to the neighbour is 42.
    val pressed = member(0, layout).copy(rect = Rect(-10f, -4f, 110f, 44f))
    val neighbour = member(1, Rect(142f, 0f, 242f, 40f))

    val grown = clusterGlassMembers(listOf(pressed, neighbour), 40f)
    assertThat(grown.surfaces.single().members.map { it.index }).containsExactly(0, 1)
    assertThat(clusterGlassMembers(listOf(member(0, layout), neighbour), 40f).surfaces.size).isEqualTo(2)
  }

  @OptIn(InternalHazeApi::class)
  @Test
  fun clusterGlassMembers_pressedGroupGrowth_measuresDrawnGroupRect() {
    val first = grouped(0, 0f)
    // The second member pressed to 1.2 about its centre; the group draws scaled about its own centre.
    val pressed = grouped(1, 300f).copy(
      rect = Rect(290f, -4f, 410f, 44f),
      interactionTransform = HazeEffectContentTransform(1.2f, 1.2f, Offset(50f, 20f)),
      transformPivot = GlassTransformPivot.Center,
    )
    val neighbour = member(2, 450f)

    assertThat(listOf(first, pressed).glassGroupRect().edges()).isCloseTo(listOf(-40f, -4f, 440f, 44f))
    // The drawn group ends at 440, a gap of 10.
    assertThat(clusterGlassMembers(listOf(first, pressed, neighbour), 40f).surfaces.single().members.map { it.index })
      .containsExactly(0, 1, 2)
    // Ungrouped, the pressed member's own rect ends at 410, a gap of 40.
    val ungrouped = listOf(first.copy(groupKey = null), pressed.copy(groupKey = null), neighbour)
    assertThat(clusterGlassMembers(ungrouped, 40f).surfaces.size).isEqualTo(3)
    // A shrunk group draws inside its members' rects, so their union (ending at 395) still measures it.
    val shrunk = pressed.copy(
      rect = Rect(305f, 2f, 395f, 38f),
      interactionTransform = HazeEffectContentTransform(0.9f, 0.9f, Offset(50f, 20f)),
    )
    assertThat(clusterGlassMembers(listOf(first, shrunk, member(2, 434f)), 40f).surfaces.size).isEqualTo(1)
  }
}

private fun Rect.edges() = listOf(left, top, right, bottom)

private fun Assert<List<Float>>.isCloseTo(expected: List<Float>) = given { actual ->
  assertThat(actual.size).isEqualTo(expected.size)
  actual.zip(expected).forEach { (a, e) -> assertThat(a).isCloseTo(e, 0.001f) }
}
