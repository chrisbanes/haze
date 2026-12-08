// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.GraphicsLayer

/** Tracks real layer allocations and releases in call order. */
@OptIn(InternalComposeUiApi::class)
class CountingGraphicsContext(private val delegate: GraphicsContext) : GraphicsContext {
  private val layerEvents = mutableListOf<LayerEvent>()
  val events: List<LayerEvent> get() = layerEvents
  val createdLayers: List<GraphicsLayer> get() = events.filterIsInstance<LayerEvent.Create>().map { it.layer }
  val releasedLayers: List<GraphicsLayer> get() = events.filterIsInstance<LayerEvent.Release>().map { it.layer }

  override fun createGraphicsLayer(): GraphicsLayer =
    delegate.createGraphicsLayer().also { layerEvents += LayerEvent.Create(it) }

  override fun releaseGraphicsLayer(layer: GraphicsLayer) {
    delegate.releaseGraphicsLayer(layer)
    layerEvents += LayerEvent.Release(layer)
  }

  fun clearEvents() {
    layerEvents.clear()
  }
}

sealed interface LayerEvent {
  val layer: GraphicsLayer

  data class Create(override val layer: GraphicsLayer) : LayerEvent

  data class Release(override val layer: GraphicsLayer) : LayerEvent
}
