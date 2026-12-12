// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.chrisbanes.haze.HazeConfiguredEffectSurface
import dev.chrisbanes.haze.HazeEffectFactory
import dev.chrisbanes.haze.HazeEffectSurface
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.Poko
import dev.chrisbanes.haze.trace
import kotlin.math.ceil

/** Evaluated values, never a Style block that could read the owner's context. */
@Poko
internal class GlassSurfaceSnapshot(
  val key: GlassMergeKey,
  val material: ResolvedGlassStyle,
  val field: GlassMergedField,
  val opticalSize: Size,
  val maxRefractionMultiplier: Float = 1f,
  val lightAlignment: Alignment = Alignment.Center,
)

/** Retains one independent renderer per capped cluster; singleton shaders stay local. */
internal class GlassContainerRenderer(private val owner: GlassContainerNode) {
  private class Slot(
    val handle: HazeConfiguredEffectSurface<GlassNodeConfiguration>,
    val runtime: GlassRuntimeEffect,
    val drawsMembersOnDecline: Boolean,
    var configuration: GlassNodeConfiguration,
    var bounds: Rect,
    var inputs: List<HazeEffectSurface>,
  )
  private val slots = mutableMapOf<List<GlassContainerParticipant>, Slot>()
  private var drawn = emptyList<Pair<Rect, GlassRuntimeEffect>>()
  private var reconciledModel: GlassClusterModel? = null
  private var reconciledGroupChecks = emptyList<() -> Boolean>()
  private var cachedOutput = emptyList<HazeEffectSurface>()
  internal val runtimeSurfaces: List<GlassRuntimeEffect> get() = slots.values.map { it.runtime }
  internal val surfaceCount: Int get() = drawn.size
  internal val drawsMembersOnDeclineForTest: List<Boolean> get() = slots.values.map { it.drawsMembersOnDecline }

  fun reconcile(): List<HazeEffectSurface> = trace(GlassTraceSection.ContainerReconcile) {
    val model = owner.model
    if (model === reconciledModel && reconciledGroupChecks.all { it() }) return@trace cachedOutput
    if (reconciledGroupChecks.isEmpty() && reconciledModel != null && reconciledModel === owner.placementPreviousModel &&
      owner.mergeDistancePx.isExactPixel() && slots.values.all {
        it.bounds.isExactPixels() && it.bounds.translate(owner.placementOffset).isExactPixels()
      }
    ) {
      val offset = owner.placementOffset
      slots.values.forEach { slot ->
        slot.bounds = slot.bounds.translate(offset)
        slot.handle.update(slot.configuration, slot.bounds, slot.inputs)
        slot.runtime.surfaceOrigin = slot.bounds.topLeft
      }
      drawn = drawn.map { (bounds, runtime) -> bounds.translate(offset) to runtime }
      reconciledModel = model
      return@trace cachedOutput
    }
    val mergeDistance = owner.mergeDistancePx
    // The model covers membership, geometry and material. Group-sized shape and light reads,
    // and live member interaction and bindings, can change without a new model.
    val groupChecks = if (model.surfaces.any { cluster -> cluster.groups.any { it.size > 1 } }) {
      mutableListOf<() -> Boolean>({ owner.mergeDistancePx == mergeDistance })
    } else {
      null
    }
    val validKeys = model.surfaces.filterNot { it.drawsOwnSurface() }.map { it.slotKey() }.toSet()
    slots.keys.filter { it !in validKeys }.forEach { slots.remove(it)?.handle?.dispose() }
    val output = mutableListOf<HazeEffectSurface>()
    val runtimes = mutableListOf<Pair<Rect, GlassRuntimeEffect>>()
    for (cluster in model.surfaces) {
      val members = cluster.members
      val nodes = cluster.drawingNodes()
      groupChecks?.let { checks -> nodes.forEach { checks += it.drawInputsCheck() } }
      val inputs = nodes.mapNotNull { it.binding.surface }
      if (inputs.size != nodes.size) continue
      if (cluster.drawsOwnSurface()) {
        output += inputs.single()
        nodes.single().binding.runtime?.let { runtimes += members.single().layoutRect to it }
        continue
      }
      // Each member reserves its largest authored scale and draw outset at rest, keeping the surface
      // stable through a press; a spring overshoot past that briefly grows the bounds instead of
      // clipping the member or its outline. A Glass group draws as one member over its own bounds,
      // which a press can grow past its members'.
      val draws = cluster.groups.map { unit ->
        if (unit.size > 1) GlassGroupDraw(unit, owner::requireDensity) else GlassMemberDraw(unit.single())
      }
      groupChecks?.let { checks -> draws.forEach { checks += it.geometryCheck() } }
      val bounds = (
        members.map { it.restDrawRect() } + draws.map { it.drawRectWithOutset() } + cluster.groupRestDrawRects()
        ).union().inflate(mergeDistance)
      val opticalSize = model.opticalSize ?: continue
      val field = GlassMergedField(draws.map { it.toMergedMember(bounds.topLeft) }.withExactCorners(), mergeDistance, opticalSize)
      val maxRefractionMultiplier = maxOf(
        members.maxOfOrNull { member ->
          (member.identity as? GlassMemberNode)?.binding?.maxRefractionMultiplier ?: 1f
        } ?: 1f,
        field.members.maxOf { it.refractionMultiplier },
      )
      val first = members.first()
      val configuration = GlassNodeConfiguration(
        style = GlassStyle,
        performanceMode = HazePerformanceMode.Fixed(first.key.qualityFraction),
        interactionSource = null,
        surfaceSnapshot = GlassSurfaceSnapshot(
          first.key,
          first.material,
          field,
          opticalSize,
          maxRefractionMultiplier,
          first.lightAlignment,
        ),
      )
      val slot = slots.getOrPut(cluster.slotKey()) {
        val runtime = GlassRuntimeEffect().also {
          it.runtimeEffectFactory = checkNotNull(nodes.first().binding.runtime).runtimeEffectFactory
          it.surfaceOwner = owner
        }
        // A lone fading ghost borrows its anchor's surface, which the anchor's own cluster already outputs.
        val drawsMembersOnDecline = members.any { it.identity is GlassMemberNode }
        val handle = inputs.first().createConfiguredSurface(
          HazeEffectFactory { runtime },
          configuration,
          bounds,
          inputs,
          drawsMembersOnDecline,
        )
        Slot(handle, runtime, drawsMembersOnDecline, configuration, bounds, inputs)
      }
      slot.handle.update(configuration, bounds, inputs)
      slot.configuration = configuration
      slot.bounds = bounds
      slot.inputs = inputs
      // The cluster draws in the surface translated by its origin, which moves with its members.
      slot.runtime.surfaceOrigin = bounds.topLeft
      output += slot.handle.surface
      runtimes += bounds to slot.runtime
    }
    drawn = runtimes
    cachedOutput = output
    reconciledGroupChecks = groupChecks.orEmpty()
    reconciledModel = model
    output
  }

  /**
   * Checks the native buffer and intersecting surfaces against the budget. Drops their presented
   * rims before isolation if the required layers fit only without those caches.
   */
  fun canComposeNativeSurfaces(bounds: Rect): Boolean {
    val size = IntSize(ceil(bounds.width).toInt(), ceil(bounds.height).toInt())
    if (!size.fitsGlassLayerBudget()) return false
    var required = size.width.toLong() * size.height
    var optional = 0L
    val rimOwners = mutableListOf<GlassRuntimeEffect>()
    for ((material, runtime) in drawn) {
      val coordinates = runtime.preparedRender?.params?.coordinates ?: continue
      val capture = Rect(material.topLeft - coordinates.materialOrigin / coordinates.scaleFactor, coordinates.sampleSize / coordinates.scaleFactor)
      if (!capture.overlaps(bounds)) continue
      val plan = (runtime.preparedRenderBudget as? GlassRenderBudgetDecision.Runtime)?.plan ?: continue
      val pixels = plan.retainedPixelCountOrNull() ?: continue
      val rim = plan.presentedRimSize
      val rimPixels = if (rim != null) rim.width.toLong() * rim.height else 0L
      required += pixels - rimPixels
      if (required > MAX_GLASS_RETAINED_PIXELS) return false
      if (rim != null) {
        optional += rimPixels
        rimOwners += runtime
      }
    }
    // Only release caches once we know their space is enough to keep the component native.
    if (required + optional > MAX_GLASS_RETAINED_PIXELS) {
      for (runtime in rimOwners) runtime.dropPresentedRim()
    }
    return true
  }

  fun release() {
    slots.values.forEach { it.handle.dispose() }
    slots.clear()
    drawn = emptyList()
    reconciledModel = null
    reconciledGroupChecks = emptyList()
    cachedOutput = emptyList()
  }
  fun releaseMember(member: GlassMemberNode) {
    reconciledModel = null
    reconciledGroupChecks = emptyList()
    slots.keys.filter { member in it }.forEach { slots.remove(it)?.handle?.dispose() }
  }
}

/**
 * The rect this member can draw over without moving the surface: [base], by default its sample
 * layout rect, grown by its largest interaction scale, which a ghost no longer has, and by its draw
 * outset.
 */
private fun GlassMemberSnapshot.restDrawRect(base: Rect = sampleLayoutRect): Rect {
  val runtime = (identity as? GlassMemberNode)?.binding?.runtime
  val grown = runtime?.let { base.inflatedForInteractionScale(it.maxInteractionScale, it.interactionTransformPivot) }
  return (grown ?: base).inflate(material.drawOutsetPx)
}

/**
 * A pressed group member scales the whole group, so each member that can grow reserves the group's
 * sample union grown by its scale. A center pivot grows about the group's centre; a pointer pivot by
 * the full growth, which covers a pointer anywhere in the group.
 */
private fun GlassCluster.groupRestDrawRects(): List<Rect> = groups.filter { it.size > 1 }.flatMap { unit ->
  val union = unit.map { it.sampleLayoutRect }.union()
  unit.filter { ((it.identity as? GlassMemberNode)?.binding?.runtime?.maxInteractionScale ?: 1f) > 1f }
    .map { it.restDrawRect(union) }
}

/** A lone live member draws through its own surface unless it is transitioning with another. */
private fun GlassCluster.drawsOwnSurface(): Boolean =
  members.size == 1 && members.single().identity is GlassMemberNode && members.single().link == null

/** Live members whose inputs draw the cluster; a lone fading ghost draws through its borrowed anchor. */
private fun GlassCluster.drawingNodes(): List<GlassMemberNode> =
  members.mapNotNull { it.identity as? GlassMemberNode }.ifEmpty {
    listOf(
      when (val identity = members.first().identity) {
        is GlassMemberNode -> identity
        is GlassMemberGhost -> identity.anchor
      },
    )
  }

/** A borrowed anchor is part of the key, so its departure disposes the slot. */
private fun GlassCluster.slotKey(): List<GlassContainerParticipant> = (members.map { it.identity } + drawingNodes()).distinct()

private fun GlassMemberNode.drawInputsCheck(): () -> Boolean {
  val surface = binding.surface
  val runtime = binding.runtime
  val state = runtime?.currentInteractionState
  val lightRadius = runtime?.interactionLightRadiusFraction
  val maxScale = runtime?.maxInteractionScale
  val pivot = runtime?.interactionTransformPivot
  val maxRefraction = binding.maxRefractionMultiplier
  return {
    binding.surface === surface && binding.runtime === runtime &&
      runtime?.currentInteractionState == state && runtime?.interactionLightRadiusFraction == lightRadius &&
      runtime?.maxInteractionScale == maxScale && runtime?.interactionTransformPivot == pivot &&
      binding.maxRefractionMultiplier == maxRefraction
  }
}

/** One drawn unit of a cluster's field: a lone member, or a Glass group. */
private interface GlassFieldDraw {
  /** The unit's drawn rect, press transform included. */
  val rect: Rect
  val material: ResolvedGlassStyle
  val staticLightPosition: Offset
  fun resolveStaticLightPosition(): Offset
  fun geometryCheck(): () -> Boolean {
    return { resolveStaticLightPosition() == staticLightPosition }
  }

  fun drawRectWithOutset(): Rect = rect.inflate(material.drawOutsetPx)
  fun toMergedMember(origin: Offset): GlassMergedMember
}

/** Maps member-local values through the member's draw-time interaction scale, as it draws alone. */
private class GlassMemberDraw(private val member: GlassMemberSnapshot) : GlassFieldDraw {
  override val rect get() = member.rect
  override val material get() = member.material

  override val staticLightPosition = resolveStaticLightPosition()

  override fun resolveStaticLightPosition(): Offset = member.lightAlignment.resolveLightPosition(rect.size, member.key.layoutDirection)

  override fun toMergedMember(origin: Offset): GlassMergedMember = with(member) {
    val scaleX = rect.width / layoutRect.width
    val scaleY = rect.height / layoutRect.height
    // Ghosts carry no interaction.
    val runtime = (identity as? GlassMemberNode)?.binding?.runtime
    val interaction = runtime?.let { resolveGlassInteraction(it.currentInteractionState, it.interactionLightRadiusFraction) }
    val topLeft = rect.topLeft - origin
    glassMergedMember(
      origin = origin,
      rect = rect,
      sampleLayoutRect = sampleLayoutRect,
      material = material,
      cornerRadii = material.cornerRadii * minOf(scaleX, scaleY),
      interaction = interaction,
      lightPosition = interaction?.position?.takeIf { it.x.isFinite() && it.y.isFinite() }?.let { topLeft + Offset(it.x * scaleX, it.y * scaleY) },
      lightSize = rect.minDimension,
      staticLight = staticLightPosition,
    )
  }
}

/** [lightPosition] is already in the field's frame; the optical response only applies when [interaction] has one. */
private fun glassMergedMember(
  origin: Offset,
  rect: Rect,
  sampleLayoutRect: Rect,
  material: ResolvedGlassStyle,
  cornerRadii: CornerRadii,
  interaction: ResolvedGlassInteraction?,
  lightPosition: Offset?,
  lightSize: Float,
  staticLight: Offset,
): GlassMergedMember {
  val staticLightPosition = rect.topLeft - origin + staticLight
  val fieldRect = Rect(rect.topLeft - origin, rect.size).withPositiveSize()
  val refractionMultiplier = interaction?.refractionMultiplier ?: 1f
  val whitePointDelta = interaction?.whitePointDelta ?: 0f
  val hasOpticalResponse = refractionMultiplier != 1f || whitePointDelta != 0f
  val position = lightPosition ?: fieldRect.center
  val radius = (lightSize * (interaction?.radiusFraction ?: 0f)).takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
  return GlassMergedMember(
    rect = fieldRect,
    layoutRect = sampleLayoutRect.translate(-origin),
    cornerRadii = cornerRadii,
    tint = material.tint,
    backgroundColor = material.backgroundColor,
    fallbackBaseColor = material.fallbackBaseColor,
    fallbackColor = material.fallbackColor,
    lightPosition = position,
    lightRadius = radius,
    lightIntensity = interaction?.lightingIntensity ?: 0f,
    opticalPosition = if (hasOpticalResponse) position else Offset.Zero,
    opticalRadius = if (hasOpticalResponse) radius else 0f,
    refractionMultiplier = refractionMultiplier,
    whitePointDelta = whitePointDelta,
    staticLightPosition = staticLightPosition.takeIf { it.x.isFinite() && it.y.isFinite() } ?: fieldRect.center,
  )
}

/**
 * A Glass group drawn as one member. It takes the first member's shape and appearance, and scales
 * as [glassGroupTransform] selects, the same transform clustering measures the group with. Its light
 * and optics come from the scaling member too, else from the first member that has any.
 */
private class GlassGroupDraw(private val unit: List<GlassMemberSnapshot>, private val density: () -> Density) : GlassFieldDraw {
  /** A live member's interaction. */
  private class Response(val member: GlassMemberSnapshot, val interaction: ResolvedGlassInteraction) {
    val hasLight = interaction.lightingIntensity != 0f || interaction.refractionMultiplier != 1f || interaction.whitePointDelta != 0f
  }

  private val layoutRect = unit.map { it.layoutRect }.union()
  private val sampleLayoutRect = unit.map { it.sampleLayoutRect }.union()
  private val responses = unit.mapNotNull { member ->
    val runtime = (member.identity as? GlassMemberNode)?.binding?.runtime ?: return@mapNotNull null
    Response(member, resolveGlassInteraction(runtime.currentInteractionState, runtime.interactionLightRadiusFraction))
  }
  private val scaling = unit.glassGroupTransform()?.let { grouped -> responses.firstOrNull { it.member.identity === grouped.member.identity } }
  private val lighting = scaling?.takeIf { it.hasLight } ?: responses.firstOrNull { it.hasLight }

  override val rect = unit.glassGroupRect()
  override val material get() = unit.first().material
  override val staticLightPosition = resolveStaticLightPosition()
  private val cornerRadii = resolveCornerRadii()

  // ADR-0013: the first member supplies the group's light, resolved at the group's size.
  override fun resolveStaticLightPosition(): Offset = unit.first().let { it.lightAlignment.resolveLightPosition(rect.size, it.key.layoutDirection) }

  override fun geometryCheck(): () -> Boolean {
    val lightCheck = super.geometryCheck()
    return { lightCheck() && resolveCornerRadii() == cornerRadii }
  }

  /**
   * The density [member] lays out at, which its own `dp` shape is measured in. A ghost uses its
   * anchor's. A node that detached since the last pass has none, so the container's stands in.
   */
  private fun densityOf(member: GlassMemberSnapshot): Density {
    val node = when (val identity = member.identity) {
      is GlassMemberNode -> identity
      is GlassMemberGhost -> identity.anchor
    }
    return node.takeIf { it.isAttached }?.requireDensity() ?: density()
  }

  private fun resolveCornerRadii(): CornerRadii {
    val first = unit.first()
    val radii = first.shape.resolveCornerRadiiPx(layoutRect.size, densityOf(first), first.key.layoutDirection)
    // A retracting first member's ghost stays first, so its corners follow the retract towards the
    // shape of the member that remains, as its tint already does.
    val ghost = first.identity as? GlassMemberGhost
    val remaining = ghost?.let { unit.firstOrNull { member -> member.identity !is GlassMemberGhost } }
    return if (ghost != null && remaining != null) {
      lerp(
        from = remaining.shape.resolveCornerRadiiPx(layoutRect.size, densityOf(remaining), remaining.key.layoutDirection),
        to = radii,
        fraction = ghost.progress.value.coerceIn(0f, 1f),
      ).fitSmoothingTo(layoutRect.size)
    } else {
      radii
    }
  }

  override fun toMergedMember(origin: Offset): GlassMergedMember {
    val scaleX = rect.width / layoutRect.width
    val scaleY = rect.height / layoutRect.height
    val topLeft = rect.topLeft - origin
    // The lit member's position maps into the group frame, then through the group's scale.
    val position = lighting?.interaction?.position?.takeIf { it.x.isFinite() && it.y.isFinite() }?.let {
      val offset = checkNotNull(lighting).member.layoutRect.topLeft - layoutRect.topLeft
      topLeft + Offset((offset.x + it.x) * scaleX, (offset.y + it.y) * scaleY)
    }
    return glassMergedMember(
      origin = origin,
      rect = rect,
      sampleLayoutRect = sampleLayoutRect,
      material = material,
      cornerRadii = cornerRadii * minOf(scaleX, scaleY),
      interaction = lighting?.interaction,
      lightPosition = position,
      lightSize = lighting?.member?.rect?.minDimension ?: 0f,
      staticLight = staticLightPosition,
    )
  }
}
