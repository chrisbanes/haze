// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.UnplacedAwareModifierNode
import androidx.compose.ui.node.findNearestAncestor
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeEffectSurface
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.Poko

internal sealed interface GlassContainerParticipant

/**
 * Connects the adjacent traversal and effect nodes without giving Glass a core node handle.
 * Equal by [input] and [expandLayerBounds] only: a re-created modifier hands over the live connection instead of reconnecting.
 */
@Poko
internal class GlassMemberBinding(val input: HazeInput, val expandLayerBounds: Boolean) {
  var node: GlassMemberNode? = null
  var runtime: GlassRuntimeEffect? = null
  var surface: HazeEffectSurface? = null
  var material: ResolvedGlassStyle? = null
  var key: GlassMergeKey? = null
  private var publishedShape: CornerBasedShape? = null
  private var publishedAlpha = Float.NaN
  var maxRefractionMultiplier: Float = 1f
    private set

  fun publish(
    runtime: GlassRuntimeEffect,
    surface: HazeEffectSurface,
    material: ResolvedGlassStyle,
    key: GlassMergeKey,
    maxRefractionMultiplier: Float,
  ) {
    this.runtime = runtime
    this.surface = surface
    if (
      this.material != material || this.key != key ||
      this.maxRefractionMultiplier != maxRefractionMultiplier ||
      publishedShape != runtime.shape || publishedAlpha != runtime.styleAlpha
    ) {
      this.material = material
      this.key = key
      this.maxRefractionMultiplier = maxRefractionMultiplier
      publishedShape = runtime.shape
      publishedAlpha = runtime.styleAlpha
      node?.changed()
    }
    node?.connect()
  }

  fun adopt(previous: GlassMemberBinding) {
    node = previous.node
    runtime = runtime ?: previous.runtime
    surface = surface ?: previous.surface
    material = material ?: previous.material
    key = key ?: previous.key
    maxRefractionMultiplier = previous.maxRefractionMultiplier
    publishedShape = previous.publishedShape
    publishedAlpha = previous.publishedAlpha
    previous.node = null
    previous.runtime = null
    previous.surface = null
    previous.material = null
    previous.key = null
    previous.maxRefractionMultiplier = 1f
    previous.publishedShape = null
    previous.publishedAlpha = Float.NaN
  }

  fun release(runtime: GlassRuntimeEffect) {
    if (this.runtime !== runtime) return
    surface?.relocateTo(null)
    this.runtime = null
    surface = null
    material = null
    key = null
    maxRefractionMultiplier = 1f
    publishedShape = null
    publishedAlpha = Float.NaN
    node?.changed()
  }
}

/** Updates whenever the effect configuration does, so both nodes always hold the same binding. */
@Poko
internal class GlassMemberElement(
  val binding: GlassMemberBinding,
  val configuration: GlassNodeConfiguration,
  val factory: HazeEffectFactory<GlassNodeConfiguration>,
) : ModifierNodeElement<GlassMemberNode>() {
  override fun create() = GlassMemberNode(binding, configuration.memberTransition, configuration.groupKey)
  override fun update(node: GlassMemberNode) {
    node.transition = configuration.memberTransition
    if (node.groupKey != configuration.groupKey) {
      node.groupKey = configuration.groupKey
      node.changed()
    }
    node.update(binding)
  }
  override fun InspectorInfo.inspectableProperties() {
    name = "hazeGlassMember"
  }
}

internal object GlassMemberTraversalKey

/**
 * [transition] is read by the container when this member's glass appears and when it leaves;
 * [groupKey] when it clusters.
 */
internal class GlassMemberNode(
  var binding: GlassMemberBinding,
  var transition: GlassMemberTransition,
  var groupKey: Any? = null,
) : Modifier.Node(), LayoutAwareModifierNode, UnplacedAwareModifierNode, TraversableNode, GlassContainerParticipant {
  override val traverseKey: Any get() = GlassMemberTraversalKey

  var container: GlassContainerNode? = null
    private set

  /** Whether the parent has stopped placing this attached member, for example a lazy item that scrolled out. */
  var isUnplaced: Boolean = false
    private set

  override fun onAttach() {
    binding.node = this
    connect()
  }

  override fun onPlaced(coordinates: LayoutCoordinates) {
    val wasUnplaced = isUnplaced
    isUnplaced = false
    connect()
    if (wasUnplaced) changed()
  }

  override fun onUnplaced() {
    if (!isAttached || isUnplaced) return
    isUnplaced = true
    changed()
  }

  fun connect() {
    if (!isAttached) return
    val nearest = findNearestAncestor(GlassContainerTraversalKey) as? GlassContainerNode
    if (container !== nearest) {
      val moving = container != null
      container?.remove(this, leaving = false)
      container = nearest
      nearest?.add(this, appearing = !moving)
    }
    binding.surface?.relocateTo(nearest)
  }

  fun changed() {
    container?.memberChanged()
  }

  /** Rotation, scale or skew relative to [owner] cannot be represented by a merged field rect. */
  fun hasTranslationOnlyTransform(owner: LayoutCoordinates): Boolean {
    val matrix = Matrix()
    owner.transformFrom(requireLayoutCoordinates(), matrix)
    return matrix.isTranslationOnlyTransform()
  }

  fun update(binding: GlassMemberBinding) {
    if (this.binding === binding) return
    if (this.binding == binding) {
      binding.adopt(this.binding)
      this.binding = binding
      return
    }
    this.binding.surface?.relocateTo(null)
    this.binding.runtime?.opticalSizeOverride = null
    this.binding.runtime?.transitionAlpha = 1f
    this.binding.node = null
    this.binding = binding
    if (isAttached) {
      binding.node = this
      connect()
    }
  }

  override fun onDetach() {
    container?.remove(this)
    // After remove, so it still sees an unplaced member; a reactivated node with an unchanged layout is not placed again.
    isUnplaced = false
    container = null
    binding.surface?.relocateTo(null)
    binding.runtime?.opticalSizeOverride = null
    binding.runtime?.transitionAlpha = 1f
    binding.node = null
  }
}

/** Whether this matrix only translates. Entries compare numerically, so a signed zero matches identity's zero. */
internal fun Matrix.isTranslationOnlyTransform(): Boolean {
  for (i in values.indices) {
    if (i == Matrix.TranslateX || i == Matrix.TranslateY || i == Matrix.TranslateZ) continue
    // The diagonal (indices 0, 5, 10 and 15) is 1 in an identity matrix, every other entry 0.
    if (values[i] != if (i % 5 == 0) 1f else 0f) return false
  }
  return true
}
