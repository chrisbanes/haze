// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("DEPRECATION")

package dev.chrisbanes.haze

import android.content.ComponentCallbacks2
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isLessThanOrEqualTo
import dev.chrisbanes.haze.test.seededCases
import kotlin.test.Test

class TrimMemoryLevelPropertyTest {
  @Test
  fun toTrimMemoryLevel_preservesSeverityOrderWithinEachAndroidSignalFamily() {
    seededCases({
      val running = nextBoolean()
      val start = if (running) 0 else ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
      val end = if (running) ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN else 100
      Triple(nextInt(start, end), nextInt(start, end), nextInt(23, 37))
    }) { (first, second, sdk) ->
      val low = minOf(first, second)
      val high = maxOf(first, second)
      assertThat(low.toTrimMemoryLevel(sdk).severity).isLessThanOrEqualTo(high.toTrimMemoryLevel(sdk).severity)
      val background = ComponentCallbacks2.TRIM_MEMORY_BACKGROUND.toTrimMemoryLevel(sdk)
      assertThat(background).isEqualTo(if (sdk >= 34) TrimMemoryLevel.MODERATE else TrimMemoryLevel.BACKGROUND)
    }
  }
}
