// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.node.TraversableNode
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

internal interface HazeSourceSelectionHost : HazeBackdropHost {
  val usesBackdropFallback: Boolean
  fun clearRetainedOutput()
  fun traverseSourceAncestors(block: (TraversableNode) -> Boolean)
  fun onSourceSelectionRefreshed(inputsChanged: Boolean)
  fun onObservedSourceSelectionChanged()
  fun onBackdropFallbackSourcesChanged()
}

internal class HazeSourceSelectionController(private val host: HazeSourceSelectionHost) : HazeBackdropSources {
  var state: HazeState? = null
    private set

  var areas: List<HazeArea> = emptyList()
    set(value) {
      if (value != field) {
        HazeLogger.d(TAG) { "backgroundAreas changed. Current $field. New: $value" }
        field = value
        host.onSourceSelectionRefreshed(inputsChanged = true)
        if (!captureDemandDeferred) syncCaptureDemand()
      }
    }

  var retainOutputWhenSourceUnavailable = true
    private set
  var lastSeenStateAreas: List<HazeArea> = emptyList()
    private set
  private var lastSeenSelectionVersions = IntArray(0)

  private val sourceDemandKey = Any()
  private var sourceDemandState: HazeState? = null
  private val captureConsumer = Any()
  private var captureDemandAreas: List<HazeArea> = emptyList()
  var captureDemandDeferred: Boolean = false
    private set

  private var sourceSelectionSnapshotObserver: SnapshotStateObserver? = null
  private var sourceSelectionObserverGeneration: Int = 0
  private val sourceSelectionObservationScope = Any()
  private val onObservedSourceSelectionChanged: (Any) -> Unit = {
    host.onObservedSourceSelectionChanged()
  }

  private fun getOrCreateSourceSelectionSnapshotObserver(): SnapshotStateObserver {
    sourceSelectionSnapshotObserver?.let { return it }
    val observerGeneration = ++sourceSelectionObserverGeneration
    // Snapshots can apply on any thread, even after detach, so bind to this attachment's scope (#1837).
    val attachedScope = host.coroutineScope
    return SnapshotStateObserver { command ->
      attachedScope.launch {
        if (host.isAttached && sourceSelectionObserverGeneration == observerGeneration) {
          command()
        }
      }
    }.also {
      sourceSelectionSnapshotObserver = it
      it.start()
    }
  }

  fun stopSourceSelectionSnapshotObserver() {
    sourceSelectionObserverGeneration++
    sourceSelectionSnapshotObserver?.stop()
    sourceSelectionSnapshotObserver = null
  }

  fun resolvedSourcesInput(): HazeInput.Sources? = resolvedSourcesInput(host.usesBackdropFallback)

  override fun resolvedSourcesInput(useBackdropFallback: Boolean): HazeInput.Sources? = when (val input = host.explicitInput) {
    is HazeInput.Sources -> input
    is HazeInput.Backdrop -> if (useBackdropFallback) {
      input.fallback
    } else {
      null
    }
    HazeInput.Content,
    null,
    -> null
  }

  fun refreshResolvedSourcesInput(previous: HazeInput.Sources?) {
    val current = resolvedSourcesInput()
    if (previous == null || current == null || previous.state !== current.state) {
      host.clearRetainedOutput()
    }
    sourceSelectionSnapshotObserver?.clear(sourceSelectionObservationScope)
    if (current?.selection?.hasRefinements() != true) {
      stopSourceSelectionSnapshotObserver()
    }
    retainOutputWhenSourceUnavailable = current?.retention?.keepsLastFrame() ?: true
    val newState = current?.state
    val stateChanged = newState != state
    if (stateChanged) {
      HazeLogger.d(TAG) { "state changed. Current: $state. New: $newState" }
      host.clearRetainedOutput()
      state = newState
    }
    host.onSourceSelectionRefreshed(inputsChanged = stateChanged)
    if (stateChanged) reconcileSourceDemand()
    if (!captureDemandDeferred) syncCaptureDemand()
  }

  override fun refreshBackdropFallbackSources(previousSources: HazeInput.Sources?) {
    refreshResolvedSourcesInput(previousSources)
    if (resolvedSourcesInput() != null) host.onBackdropFallbackSourcesChanged()
  }

  fun updateStateAreas(stateAreas: List<HazeArea>): Boolean {
    if (stateAreasMatchLastSeen(stateAreas)) return false
    // The state list is mutable. Keep the previous membership and selection versions separately.
    lastSeenStateAreas = stateAreas.toList()
    if (lastSeenSelectionVersions.size < stateAreas.size) {
      lastSeenSelectionVersions = IntArray(stateAreas.size)
    }
    for (i in stateAreas.indices) {
      lastSeenSelectionVersions[i] = stateAreas[i].selectionVersion
    }
    return true
  }

  fun resetSeenAreas() {
    lastSeenStateAreas = emptyList()
  }

  // Reads every area's version, even after a mismatch, so the configuration pass observes all of them.
  fun stateAreasMatchLastSeen(stateAreas: List<HazeArea>): Boolean {
    var matches = stateAreas.size == lastSeenStateAreas.size
    for (i in stateAreas.indices) {
      val area = stateAreas[i]
      val version = area.selectionVersion
      if (matches && (area !== lastSeenStateAreas[i] || version != lastSeenSelectionVersions[i])) {
        matches = false
      }
    }
    return matches
  }

  fun selectAreas(state: HazeState, stateAreas: List<HazeArea>): List<HazeArea> {
    val selection = checkNotNull(resolvedSourcesInput()).selection
    // Behind: the nearest same-state ancestor sets the z threshold, and every same-state
    // ancestor is excluded because it records this effect.
    var nearestAncestorZIndex: Float? = null
    val ancestorAreas = mutableListOf<HazeArea>()
    if (selection.baseSelection() == HazeSourceSelection.Behind) {
      host.traverseSourceAncestors { node ->
        val sourceNode = node as? HazeSourceNode
        if (sourceNode?.state === state) {
          if (nearestAncestorZIndex == null) nearestAncestorZIndex = sourceNode.zIndex
          ancestorAreas += sourceNode.area
        }
        true
      }
    }

    HazeLogger.d(TAG) { "Background Areas observing: $stateAreas" }
    val relatedSources = stateAreas.mapNotNull { area ->
      val metadata = HazeSourceMetadata(key = area.key, zIndex = area.zIndex)
      val relationshipMatches = when (selection.baseSelection()) {
        HazeSourceSelection.All -> true
        HazeSourceSelection.Behind -> {
          area !in ancestorAreas &&
            (nearestAncestorZIndex == null || metadata.zIndex < nearestAncestorZIndex)
        }
        else -> error("Unexpected base HazeSourceSelection")
      }
      if (relationshipMatches) area to metadata else null
    }
    val selectedSources = if (selection.hasRefinements()) {
      Snapshot.withoutReadObservation {
        lateinit var result: List<Pair<HazeArea, HazeSourceMetadata>>
        getOrCreateSourceSelectionSnapshotObserver().observeReads(
          sourceSelectionObservationScope,
          onObservedSourceSelectionChanged,
        ) {
          result = relatedSources.filter { (_, metadata) ->
            selection.matches(metadata)
          }
        }
        result
      }
    } else {
      relatedSources
    }
    return selectedSources
      .sortedBy { (_, metadata) -> metadata.zIndex }
      .map { (area) ->
        HazeLogger.d(TAG) { "Background Area: $area. Included=true" }
        area
      }
  }

  fun reconcileSourceDemand() {
    if (captureDemandDeferred) return
    val demandState = resolvedSourcesInput()?.state
    if (!host.isAttached) return
    if (sourceDemandState !== demandState) {
      sourceDemandState?.removeSourceDemand(sourceDemandKey)
      demandState?.addSourceDemand(sourceDemandKey)
      sourceDemandState = demandState
    }
  }

  fun unregisterSourceDemand() {
    sourceDemandState?.removeSourceDemand(sourceDemandKey)
    sourceDemandState = null
  }

  fun syncCaptureDemand() {
    val desiredAreas = desiredCaptureDemandAreas()
    if (captureDemandAreas === desiredAreas) return
    for (area in captureDemandAreas) {
      if (area !in desiredAreas) area.removeCaptureConsumer(captureConsumer)
    }
    for (area in desiredAreas) {
      if (area !in captureDemandAreas) area.addCaptureConsumer(captureConsumer)
    }
    captureDemandAreas = desiredAreas
  }

  private fun desiredCaptureDemandAreas(): List<HazeArea> =
    if (resolvedSourcesInput() != null) areas else emptyList()

  inline fun withDeferredCaptureDemand(block: () -> Unit) {
    if (captureDemandDeferred) {
      block()
      return
    }
    // Keep input and geometry current for this frame while deferring the snapshot writes.
    captureDemandDeferred = true
    try {
      block()
    } finally {
      captureDemandDeferred = false
    }
    if (!host.isAttached) return
    val demandState = resolvedSourcesInput()?.state
    if (sourceDemandState === demandState && captureDemandAreas === desiredCaptureDemandAreas()) return
    host.coroutineScope.launch {
      yield()
      if (!host.isAttached) return@launch
      // An input change can leave demand registered for the previous source.
      reconcileSourceDemand()
      syncCaptureDemand()
    }
  }
}

private const val TAG = "HazeEffect"
