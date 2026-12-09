// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.findNearestAncestor
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isSameInstanceAs
import dev.chrisbanes.haze.test.ContextTest
import dev.chrisbanes.haze.test.createTestWindow
import java.awt.Frame
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class, InternalHazeApi::class, ExperimentalComposeUiApi::class)
class HazeMultiWindowTest : ContextTest() {

  @Test
  fun crossWindowEffect_capturesLocalAwtWindowAndPromotesToScreenStrategy() = runComposeUiTest {
    val hazeState = HazeState()
    val sourceWindow = createTestWindow("SourceWindow")
    val effectWindow = createTestWindow("EffectWindow")
    var capturedEffectNode: HazeEffectNode? = null

    try {
      setContent {
        CompositionLocalProvider(LocalAwtWindow provides sourceWindow) {
          Box(
            Modifier
              .size(100.dp)
              .hazeSource(hazeState),
          )
        }

        CompositionLocalProvider(LocalAwtWindow provides effectWindow) {
          Spacer(
            Modifier
              .size(100.dp)
              .hazeEffect(
                factory = TestEffectFactory,
                input = HazeInput.Sources(hazeState),
                style = Unit,
              )
              .captureEffectNode { capturedEffectNode = it },
          )
        }
      }

      waitForIdle()

      assertThat(hazeState.areas).hasSize(1)
      assertThat(hazeState.areas.single().windowId).isSameInstanceAs(sourceWindow)
      assertThat(capturedEffectNode).isNotNull()
      assertThat(capturedEffectNode?.windowId).isSameInstanceAs(effectWindow)
      assertThat(capturedEffectNode?.resolvedPositionStrategy).isEqualTo(HazePositionStrategy.Screen)
    } finally {
      (sourceWindow as? Frame)?.dispose()
      (effectWindow as? Frame)?.dispose()
    }
  }

  @Test
  fun sourceMovingToAnotherWindow_promotesEffectToScreenStrategy() = runComposeUiTest {
    val hazeState = HazeState()
    val effectWindow = createTestWindow("EffectWindow")
    val otherWindow = createTestWindow("OtherWindow")
    var moved by mutableStateOf(false)
    var capturedEffectNode: HazeEffectNode? = null

    try {
      setContent {
        CompositionLocalProvider(LocalAwtWindow provides if (moved) otherWindow else effectWindow) {
          // The source is re-placed in its new window without leaving the state.
          Box(Modifier.offset { IntOffset(if (moved) 1 else 0, 0) }.size(100.dp).hazeSource(hazeState))
        }
        CompositionLocalProvider(LocalAwtWindow provides effectWindow) {
          Spacer(
            Modifier
              .size(100.dp)
              .hazeEffect(factory = TestEffectFactory, input = HazeInput.Sources(hazeState), style = Unit)
              .captureEffectNode { capturedEffectNode = it },
          )
        }
      }
      waitForIdle()
      val node = checkNotNull(capturedEffectNode)
      assertThat(node.resolvedPositionStrategy).isEqualTo(HazePositionStrategy.Local)

      moved = true
      waitForIdle()

      assertThat(hazeState.areas.single().windowId).isSameInstanceAs(otherWindow)
      assertThat(node.resolvedPositionStrategy).isEqualTo(HazePositionStrategy.Screen)
    } finally {
      (effectWindow as? Frame)?.dispose()
      (otherWindow as? Frame)?.dispose()
    }
  }

  @Test
  fun sameWindowEffect_staysInLocalStrategy() = runComposeUiTest {
    val hazeState = HazeState()
    val window = createTestWindow("SingleWindow")
    var capturedEffectNode: HazeEffectNode? = null

    try {
      setContent {
        CompositionLocalProvider(LocalAwtWindow provides window) {
          Box(
            Modifier
              .size(100.dp)
              .hazeSource(hazeState),
          )

          Spacer(
            Modifier
              .size(100.dp)
              .hazeEffect(
                factory = TestEffectFactory,
                input = HazeInput.Sources(hazeState),
                style = Unit,
              )
              .captureEffectNode { capturedEffectNode = it },
          )
        }
      }

      waitForIdle()

      assertThat(hazeState.areas).hasSize(1)
      assertThat(hazeState.areas.single().windowId).isSameInstanceAs(window)
      assertThat(capturedEffectNode).isNotNull()
      assertThat(capturedEffectNode?.windowId).isSameInstanceAs(window)
      assertThat(capturedEffectNode?.resolvedPositionStrategy).isEqualTo(HazePositionStrategy.Local)
    } finally {
      (window as? Frame)?.dispose()
    }
  }
}

internal object TestEffectFactory : HazeEffectFactory<Unit> {
  override fun createRenderer(): HazeEffectRenderer<Unit> = object : HazeEffectRenderer<Unit> {
    override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
  }
}

internal fun Modifier.captureEffectNode(
  onEffectNode: (HazeEffectNode) -> Unit,
): Modifier = this then CaptureEffectNodeElement(onEffectNode)

private data class CaptureEffectNodeElement(
  val onEffectNode: (HazeEffectNode) -> Unit,
) : ModifierNodeElement<CaptureEffectNode>() {

  override fun create(): CaptureEffectNode = CaptureEffectNode(onEffectNode)

  override fun update(node: CaptureEffectNode) {
    node.onEffectNode = onEffectNode
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "captureEffectNode"
  }
}

private class CaptureEffectNode(
  var onEffectNode: (HazeEffectNode) -> Unit,
) : Modifier.Node() {

  override fun onAttach() {
    (findNearestAncestor(HazeTraversableNodeKeys.Effect) as? HazeEffectNode)?.let(onEffectNode)
  }
}
