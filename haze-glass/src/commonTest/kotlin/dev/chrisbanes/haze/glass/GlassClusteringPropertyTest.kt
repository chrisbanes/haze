// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeEffectContentTransform
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.test.seededCases
import kotlin.test.Test

class GlassClusteringPropertyTest {
  private val effect = GlassRuntimeEffect()
  private val material = resolveGlassStyle(effect, Size(40f, 40f), Density(1f), LayoutDirection.Ltr)
  private val key = glassMergeKey(HazeInput.Content, true, 0.5f, effect, material, LayoutDirection.Ltr)

  @Test
  fun clusterGlassMembers_preservesRegistrationOrderAndCapsDrawnUnits() {
    seededCases({
      val scenario = nextInt(3)
      val members = List(nextInt(6, 14)) { index ->
        val origin = Offset(nextInt(-40, 41).toFloat(), nextInt(-40, 41).toFloat())
        val size = Size(nextInt(0, 31).toFloat(), nextInt(0, 31).toFloat())
        member(Rect(origin, size)).copy(
          key = if (scenario == 2 && nextBoolean()) key.copy(alpha = 0.75f) else key,
          fading = scenario == 2 && nextInt(5) == 0,
          groupKey = when (scenario) {
            0 -> null
            1 -> index / 3 % 2
            else -> nextInt(3).takeUnless { it == 0 }
          },
        )
      }
      val linked = members.mapIndexed { index, member ->
        if (scenario == 0 && index > 0) {
          member.copy(link = members[index - 1].identity)
        } else if (scenario == 2 && nextBoolean()) {
          member.copy(link = members.random(this).identity)
        } else {
          member
        }
      }
      val shift = Offset(nextInt(-80, 81).toFloat(), nextInt(-80, 81).toFloat())
      Triple(linked, nextInt(0, 31).toFloat(), shift)
    }) { (members, distance, shift) ->
      val model = clusterGlassMembers(members, distance)
      val valid = members.filter { it.rect.width > 0f && it.rect.height > 0f }
      assertThat(model.surfaces.flatMap { it.members }).isEqualTo(valid)
      assertThat(model.surfaces.all { it.groups.size in 1..4 }).isTrue()
      for (surface in model.surfaces) {
        assertThat(surface.members.map { it.key }.distinct()).isEqualTo(listOf(surface.members.first().key))
        if (surface.members.any { it.fading }) assertThat(surface.members.size).isEqualTo(1)
      }
      val translated = members.map { snapshot ->
        snapshot.copy(
          rect = snapshot.rect.translate(shift),
          layoutRect = snapshot.layoutRect.translate(shift),
          sampleLayoutRect = snapshot.sampleLayoutRect.translate(shift),
        )
      }
      val fresh = clusterGlassMembers(translated, distance)
      assertThat(fresh.surfaces.identities()).isEqualTo(model.surfaces.identities())
      assertThat(fresh.overflow).isEqualTo(model.overflow)
      assertThat(model.translatedTo(members, translated, fresh.opticalSize)).isEqualTo(fresh)
      val linkedChain = members.zipWithNext().all { (a, b) -> b.link === a.identity }
      if (valid.size > 4 && valid == members && linkedChain && members.all { it.key == key && it.groupKey == null && !it.fading }) {
        assertThat(model.overflow.single().excessCount).isEqualTo(valid.size - 4)
      }
    }
  }

  @Test
  fun clusterGlassMembers_diagonalThresholdAndEquivalentKeysAreSymmetric() {
    seededCases({ Triple(nextInt(1, 16), nextInt(-1, 2), nextBoolean()) }) { (scale, delta, equivalent) ->
      // A 3-4-5 triangle puts the pair exactly on either side of the strict threshold.
      val first = member(Rect(-5f, -5f, 0f, 0f))
      val second = member(Rect(3f * scale, 4f * scale, 3f * scale + 5f, 4f * scale + 5f)).copy(
        key = if (equivalent) key.copy() else key.copy(alpha = 0.75f),
      )
      val distance = 5f * scale + delta
      val expected = if (delta > 0 && equivalent) 1 else 2
      assertThat(clusterGlassMembers(listOf(first, second), distance).surfaces.size).isEqualTo(expected)
      assertThat(clusterGlassMembers(listOf(second, first), distance).surfaces.size).isEqualTo(expected)
    }
  }

  @Test
  fun glassGroupRect_scalesAboutThePressedMembersPivotAndTranslatesWithTheGroup() {
    seededCases({ Triple(nextInt(1, 32), nextInt(2, 13) / 4f, nextInt(-40, 41).toFloat()) }) { (gap, scale, shift) ->
      val first = member(Rect(0f, 0f, 8f, 8f))
      val second = member(Rect(gap + 8f, 2f, gap + 16f, 10f)).copy(
        interactionTransform = HazeEffectContentTransform(scale, scale, Offset.Zero),
      )
      val pivot = second.layoutRect.topLeft
      val bounds = listOf(first, second).glassGroupRect()
      assertThat(bounds).isEqualTo(
        Rect(pivot.x * (1f - scale), pivot.y * (1f - scale), pivot.x + 8f * scale, pivot.y + 8f * scale),
      )
      val offset = Offset(shift, -shift)
      val translated = listOf(first, second).map { it.copy(layoutRect = it.layoutRect.translate(offset)) }
      assertThat(translated.glassGroupRect()).isEqualTo(bounds.translate(offset))
    }
  }

  private fun member(rect: Rect) = GlassMemberSnapshot(glassTestMemberNode(), rect, key, material, true, rect)

  private fun List<GlassCluster>.identities() = map { cluster -> cluster.groups.map { unit -> unit.map { it.identity } } }
}
