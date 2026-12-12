// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.blur

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import dev.chrisbanes.haze.test.seededCases
import kotlin.random.Random
import kotlin.test.Test

class BlurStylePropertyTest {
  @Test
  fun hazeBlurStyle_compositionHasIdentityAndAssociativityWithLastWriteWins() {
    seededCases({ List(3) { StyleInput(nextInt(100), nextInt(0, 17) / 16f, color(), nextBoolean()) } }) { (a, b, c) ->
      val first = HazeBlurStyle {
        blurRadius(a.radius.dp)
        alpha(a.alpha)
        blurEnabled(a.enabled)
      }
      val second = HazeBlurStyle {
        blurRadius(b.radius.dp)
        backgroundColor(b.color)
      }
      val third = HazeBlurStyle {
        alpha(c.alpha)
        if (c.enabled) blurRadius(c.radius.dp)
      }
      assertThat(HazeBlurStyle.then(first)).isEqualTo(first)
      assertThat(first.then(HazeBlurStyle)).isEqualTo(first)
      val left = first.then(second).then(third)
      val right = first.then(second.then(third))
      assertThat(left).isEqualTo(right)
      val resolved = resolveHazeBlurStyle(HazeBlurStyle, left)
      assertThat(resolved).isEqualTo(resolveHazeBlurStyle(HazeBlurStyle, right))
      assertThat(resolved.blurRadius).isEqualTo((if (c.enabled) c.radius else b.radius).dp)
      assertThat(resolved.alpha).isEqualTo(c.alpha)
      assertThat(resolved.blurEnabled).isEqualTo(a.enabled)
      assertThat(resolved.backgroundColor).isEqualTo(b.color)
    }
  }

  @Test
  fun hazeBlurStyle_resolvedColorEffectsSurviveCallerListEdits() {
    seededCases({ List(nextInt(1, 9)) { color() } to color() }) { (colors, replacement) ->
      val expected = colors.map { HazeColorEffect.tint(it) }
      val callerList = expected.toMutableList()
      val style = HazeBlurStyle { colorEffects(callerList) }
      val before = resolveHazeBlurStyle(HazeBlurStyle, style)
      callerList.clear()
      callerList.add(HazeColorEffect.tint(replacement))
      val after = resolveHazeBlurStyle(HazeBlurStyle, style)
      assertThat(before.colorEffects).isEqualTo(expected)
      assertThat(after.colorEffects).isEqualTo(callerList)
    }
  }

  private fun Random.color(): Color = Color(nextInt(256), nextInt(256), nextInt(256))

  private data class StyleInput(val radius: Int, val alpha: Float, val color: Color, val enabled: Boolean)
}
