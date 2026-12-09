// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import kotlin.random.Random

internal fun <T> seededCases(
  generate: Random.() -> T,
  seed: Int = 2028,
  verify: (T) -> Unit,
) {
  val random = Random(seed)
  repeat(128) { index ->
    val input = random.generate()
    try {
      verify(input)
    } catch (failure: Throwable) {
      throw AssertionError("seed=$seed, case=$index, input=$input", failure)
    }
  }
}
