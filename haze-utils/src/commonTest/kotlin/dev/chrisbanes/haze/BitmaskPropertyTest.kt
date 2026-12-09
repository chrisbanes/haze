// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test

@OptIn(InternalHazeApi::class)
class BitmaskPropertyTest {
  @Test
  fun bitmask_matchesSetAlgebraAcrossAll32Bits() {
    seededCases({
      val a = nextInt()
      val flags = nextInt()
      val b = if (nextBoolean()) a and flags else flags
      Triple(a, b, nextInt())
    }) { (a, b, c) ->
      val set = a.bits()
      val flags = b.bits()
      val mask = Bitmask(a)
      assertThat(mask + b).isEqualTo((set union flags).toMask())
      assertThat(mask - b).isEqualTo((set subtract flags).toMask())
      assertThat(b in mask).isEqualTo(set.containsAll(flags))
      assertThat(mask.any(b)).isEqualTo((set intersect flags).isNotEmpty())
      assertThat((mask + b) + c).isEqualTo((mask + c) + b)
      assertThat((mask - b) - c).isEqualTo(mask - (b or c))
      assertThat(mask + 0).isEqualTo(mask)
      assertThat((mask - a).isEmpty()).isTrue()
      assertThat(0 in mask).isTrue()
    }
  }

  private fun Int.bits(): Set<Int> = (0..31).filterTo(mutableSetOf()) { this and (1 shl it) != 0 }

  private fun Set<Int>.toMask(): Bitmask = Bitmask(fold(0) { value, bit -> value or (1 shl bit) })
}
