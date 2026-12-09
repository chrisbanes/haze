// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class, InternalHazeApi::class)
class HazeTest {

  @OptIn(ExperimentalHazeApi::class)
  @Test
  fun hazeSource_rejectsNonFiniteZIndexInBothOverloads() {
    val state = HazeState()

    for (zIndex in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
      val source = assertFailure { Modifier.hazeSource(state, zIndex = zIndex) }
      source.isInstanceOf<IllegalArgumentException>()
      source.hasMessage("zIndex must be finite")
      val sharingSource = assertFailure {
        Modifier.hazeSource(state, zIndex = zIndex, inputSharing = HazeInputSharing.Always)
      }
      sharingSource.isInstanceOf<IllegalArgumentException>()
      sharingSource.hasMessage("zIndex must be finite")
    }
  }

  @Test
  fun hazeEffect_modifierHashIncludesFactory() {
    val firstFactory = HashTestFactory(1)
    val secondFactory = HashTestFactory(2)
    val input = HazeInput.Sources(HazeState())
    val first = Modifier.hazeEffect(firstFactory, input, Unit)
    val equal = Modifier.hazeEffect(firstFactory, input, Unit)
    val different = Modifier.hazeEffect(secondFactory, input, Unit)

    assertThat(first).isEqualTo(equal)
    assertThat(first.hashCode()).isEqualTo(equal.hashCode())
    assertThat(first).isNotEqualTo(different)
    assertThat(first.hashCode()).isNotEqualTo(different.hashCode())
  }

  @Test
  fun assertNoLogging() {
    var blockCalled = false

    HazeLogger.d("Foo") {
      blockCalled = true
      "foo"
    }

    assertThat(blockCalled).isFalse()
  }

  @Test
  fun testDescendantModifiers() {
    assertFailure {
      runComposeUiTest {
        setContent {
          val hazeState = remember { HazeState() }
          Box(Modifier.size(30.dp).hazeSource(hazeState)) {
            Spacer(
              Modifier
                .size(30.dp)
                .testHazeEffect(
                  state = hazeState,
                  selection = HazeSourceSelection.All,
                ),
            )
          }
        }
      }
    }
  }
}

private class HashTestFactory(private val hash: Int) : HazeEffectFactory<Unit> {
  override fun hashCode(): Int = hash

  override fun createRenderer() = error("Constructing a modifier should not create a renderer")
}
