// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.findNearestAncestor
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import dev.chrisbanes.haze.test.ContextTest
import dev.chrisbanes.haze.test.createTestWindow
import kotlin.test.Test
import kotlinx.coroutines.Job

@OptIn(ExperimentalTestApi::class, InternalHazeApi::class, ExperimentalComposeUiApi::class)
class HazeSourceSnapshotApplyReentryTest : ContextTest() {

  @Test
  fun enableSnapshotApplyObserver_reentrantEnableRegistersOnlyOnceAndDisposesOnDetach() = runComposeUiTest {
    val sourceWindow = createTestWindow("SourceWindow")
    val effectWindow = createTestWindow("EffectWindow")
    val present = mutableStateOf(true)
    val state = HazeState()
    val unrelated = mutableIntStateOf(0)
    var capturedSource: HazeSourceNode? = null

    try {
      setContent {
        CompositionLocalProvider(LocalAwtWindow provides sourceWindow) {
          if (present.value) {
            Box(
              Modifier
                .size(100.dp)
                .hazeSource(state)
                .then(ReentryCaptureSourceNodeElement { capturedSource = it }),
            )
          }
        }
      }
      waitForIdle()

      val source = checkNotNull(capturedSource)
      assertThat(hazeSourceApplyObserverCount()).isEqualTo(0)

      var reentered = false
      val reentryTrigger = Snapshot.registerApplyObserver { _, _ ->
        if (!reentered) {
          reentered = true
          source.onObservedReadsChanged()
        }
      }
      try {
        // Adding a cross-window pre-draw listener creates a pending global snapshot write so that
        // Snapshot.registerApplyObserver's advanceGlobalSnapshot() synchronously notifies
        // reentryTrigger and re-enters onObservedReadsChanged() during registration.
        source.area.preDrawListeners += OnPreDrawListener(effectWindowId = { effectWindow }) { _ -> }
        source.onObservedReadsChanged()
      } finally {
        reentryTrigger.dispose()
      }

      assertThat(reentered).isTrue()
      assertThat(hazeSourceApplyObserverCount(), "registered observers while attached").isEqualTo(1)

      waitForIdle()
      val job = checkNotNull(source.coroutineScope.coroutineContext[Job])
      assertThat(job.children.count(), "queued launches at idle").isEqualTo(0)
      Snapshot.withMutableSnapshot { unrelated.intValue++ }
      assertThat(job.children.count(), "launches for a single apply").isEqualTo(1)
      waitForIdle()

      present.value = false
      waitForIdle()

      assertThat(hazeSourceApplyObserverCount(), "registered observers after detach").isEqualTo(0)
    } finally {
      sourceWindow.dispose()
      effectWindow.dispose()
    }
  }

  @Test
  fun enableSnapshotApplyObserver_reentrantDisableLeavesNoObserver() = runComposeUiTest {
    val sourceWindow = createTestWindow("SourceWindow")
    val effectWindow = createTestWindow("EffectWindow")
    val present = mutableStateOf(true)
    val state = HazeState()
    var capturedSource: HazeSourceNode? = null

    try {
      setContent {
        CompositionLocalProvider(LocalAwtWindow provides sourceWindow) {
          if (present.value) {
            Box(
              Modifier
                .size(100.dp)
                .hazeSource(state)
                .then(ReentryCaptureSourceNodeElement { capturedSource = it }),
            )
          }
        }
      }
      waitForIdle()

      val source = checkNotNull(capturedSource)
      val listener = OnPreDrawListener(effectWindowId = { effectWindow }) { _ -> }

      var reentered = false
      val reentryTrigger = Snapshot.registerApplyObserver { _, _ ->
        if (!reentered) {
          reentered = true
          source.area.preDrawListeners -= listener
          source.onObservedReadsChanged()
        }
      }
      try {
        source.area.preDrawListeners += listener
        source.onObservedReadsChanged()
      } finally {
        reentryTrigger.dispose()
      }

      assertThat(reentered).isTrue()
      assertThat(hazeSourceApplyObserverCount(), "registered observers after re-entrant disable")
        .isEqualTo(0)

      // Subsequent re-enabling still works and cleans up on detach.
      source.area.preDrawListeners += listener
      source.onObservedReadsChanged()
      assertThat(hazeSourceApplyObserverCount(), "registered observers after re-enable")
        .isEqualTo(1)

      present.value = false
      waitForIdle()
      assertThat(hazeSourceApplyObserverCount(), "registered observers after detach").isEqualTo(0)
    } finally {
      sourceWindow.dispose()
      effectWindow.dispose()
    }
  }
}

private fun hazeSourceApplyObserverCount(): Int {
  val snapshotKt = Class.forName("androidx.compose.runtime.snapshots.SnapshotKt")
  val field = snapshotKt.getDeclaredField("applyObservers").apply { isAccessible = true }
  val observers = field.get(null) as Iterable<*>
  val prefix = HazeSourceNode::class.java.name
  return observers.count { it != null && it.javaClass.name.startsWith(prefix) }
}

private data class ReentryCaptureSourceNodeElement(
  val onSourceNode: (HazeSourceNode) -> Unit,
) : ModifierNodeElement<ReentryCaptureSourceNode>() {
  override fun create(): ReentryCaptureSourceNode = ReentryCaptureSourceNode(onSourceNode)

  override fun update(node: ReentryCaptureSourceNode) {
    node.onSourceNode = onSourceNode
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "reentryCaptureSourceNode"
  }
}

private class ReentryCaptureSourceNode(
  var onSourceNode: (HazeSourceNode) -> Unit,
) : Modifier.Node() {
  override fun onAttach() {
    (findNearestAncestor(HazeTraversableNodeKeys.Source) as? HazeSourceNode)?.let(onSourceNode)
  }
}
