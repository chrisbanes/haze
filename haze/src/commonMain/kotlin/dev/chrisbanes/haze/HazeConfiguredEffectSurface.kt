// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.requireDensity
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Independently owned, configured surface; member input selection/capture stays in core. */
@InternalHazeApi
public class HazeConfiguredEffectSurface<Style> internal constructor(
  anchor: HazeEffectSurface,
  factory: HazeEffectFactory<Style>,
  style: Style,
  bounds: Rect,
  members: List<HazeEffectSurface>,
  drawsMembersOnDecline: Boolean,
) {
  private val renderer = ConfiguredSurface(anchor, factory.createRenderer(), style, bounds, members, drawsMembersOnDecline) { surface.changed() }

  internal val nativeRendererIdentityForTest: Any? get() = renderer.nativeRenderer
  internal fun localsChangedForTest(): Boolean = renderer.localsChangedForTest()

  /** Opaque handle submitted to the same owner draw boundary as ordinary surfaces. */
  public val surface: HazeEffectSurface = HazeEffectSurface(anchor.node, renderer).also {
    it.relocateTo(anchor.owner)
  }

  /** Replaces immutable configuration and geometry without recreating renderer resources. */
  public fun update(style: Style, bounds: Rect, members: List<HazeEffectSurface>) {
    if (renderer.update(style, bounds, members)) surface.changed()
  }

  /** Releases this surface's renderer and native resources once on split, merge or detach. */
  public fun dispose() {
    surface.relocateTo(null)
    renderer.dispose()
  }
}

internal interface HazeConfiguredSurfaceDraw {
  val bounds: Rect
  val hasBackdropInput: Boolean
  fun footprint(scope: DrawScope, owner: HazeEffectSurfaceOwner?): HazeSurfaceFootprint?
  fun draw(scope: DrawScope, owner: HazeEffectSurfaceOwner?)
  fun usePortableInput(failed: Boolean, temporary: Boolean)
  fun useNativeInput()
  fun completeDraw()
  fun onTrimMemory(level: TrimMemoryLevel)
  fun onAnchorDetach()
}

internal class HazeSurfaceInputEntry(val area: HazeArea, val layer: GraphicsLayer, val transform: Matrix)

private class SurfaceInputVersion(
  private val area: HazeArea,
  private val layer: GraphicsLayer,
  private val version: Long,
  transform: Matrix,
  private val size: Size,
) {
  private val transform: FloatArray = transform.values.copyOf()

  fun matches(entry: HazeSurfaceInputEntry): Boolean =
    area === entry.area &&
      layer === entry.layer &&
      version == entry.area.contentVersion &&
      transform.contentEquals(entry.transform.values) &&
      size == entry.area.size

  override fun equals(other: Any?): Boolean =
    other is SurfaceInputVersion &&
      area === other.area &&
      layer === other.layer &&
      version == other.version &&
      transform.contentEquals(other.transform) &&
      size == other.size

  override fun hashCode(): Int {
    var result = area.hashCode()
    result = 31 * result + layer.hashCode()
    result = 31 * result + version.hashCode()
    result = 31 * result + transform.contentHashCode()
    return 31 * result + size.hashCode()
  }

  override fun toString(): String = "SurfaceInputVersion(area=$area, layer=$layer, version=$version, size=$size)"
}

@Poko
private class SurfaceInputSnapshot(
  val entries: List<SurfaceInputVersion>,
  // A member's cross-window pre-draw pulse is the only signal when the source's contentVersion is unchanged.
  val captureGenerations: List<Long>,
) : HazeEffectInputSnapshot {
  /** Whether [resolved] and the members' capture generations would build an equal snapshot. */
  fun matches(resolved: List<HazeSurfaceInputEntry>, members: List<HazeEffectSurface>): Boolean {
    if (entries.size != resolved.size || captureGenerations.size != members.size) return false
    for (i in resolved.indices) {
      if (!entries[i].matches(resolved[i])) return false
    }
    for (i in members.indices) {
      if (captureGenerations[i] != members[i].node.inputCaptureGeneration) return false
    }
    return true
  }
}

private class ConfiguredSurface<Style>(
  private val anchor: HazeEffectSurface,
  private val renderer: HazeEffectRenderer<Style>,
  private var style: Style,
  override var bounds: Rect,
  private var members: List<HazeEffectSurface>,
  // False when the members' own surfaces are already drawn by the owner, as a borrowed anchor's is.
  private val drawsMembersOnDecline: Boolean,
  private val notifyChanged: () -> Unit,
) : HazeConfiguredSurfaceDraw {
  private val backend = HazeBackdropBackendState().also { it.attach(anchor.node.surfaceRelocation.nativeEligible()) }
  var nativeRenderer: HazeBackdropRenderer? = null
    private set
  private var preparedBackdrop: HazeEffectBackdrop? = null

  // Whether the last native preparation produced a capture. A temporarily rejected cluster then
  // reports its footprint without re-preparing the native backdrop (which releases the layers the
  // portable draw needs).
  private var hasNativeCapture = false
  private var nativePrepared = false
  private var recovered = false
  private var disposed = false
  private var observer: SnapshotStateObserver? = null
  private var observerGeneration = 0
  private var observationToken: Any? = null
  private var configurationPending = true
  private val onObservedChange: (Any) -> Unit = { token ->
    if (!disposed && anchor.node.isAttached && token === observationToken && !configurationPending) {
      configurationPending = true
      retained?.invalidateRetainedOutput()
      preparedBackdrop = null
      notifyChanged()
    }
  }
  private var entries = emptyList<HazeSurfaceInputEntry>()
  private var snapshot: SurfaceInputSnapshot? = null
  private var layerBounds = Rect.Zero
  private var layerSize = Size.Zero
  private var layerOffset = Offset.Zero
  private var fallbackMembers = false
  private var mixedSelection = false
  private var renderedSource = false
  private var input: HazeInput = checkNotNull(anchor.node.explicitInput)
  override val hasBackdropInput: Boolean
    get() = input is HazeInput.Backdrop || members.any { it.hasBackdropInput }
  private val trackedScope = anchor.node.surfaceLifecycleScope()
  private val context = object : HazeEffectLifecycleScope by trackedScope {
    // The delegate would hand out the anchor member's own surface, not this configured one.
    override val surface: HazeEffectSurface
      get() = error("A configured surface's renderer cannot relocate a surface of its own")
    override val modifierSize: Size get() = bounds.size
  }
  private val lifecycle get() = HazeEffectRendererBinding.lifecycleCapability(renderer)
  private val hooks get() = HazeEffectRendererBinding.drawHooksCapability(renderer)
  private val retained get() = renderer as? HazeEffectRendererRetainedOutput

  init {
    anchor.node.registerConfiguredSurface(this)
    try {
      lifecycle?.attach(context)
      updateLifecycle()
    } catch (failure: Throwable) {
      stopObservation()
      anchor.node.unregisterConfiguredSurface(this)
      runCatching { lifecycle?.detach() }.exceptionOrNull()?.let(failure::addSuppressed)
      runCatching { renderer.dispose() }.exceptionOrNull()?.let(failure::addSuppressed)
      runCatching { nativeRenderer?.release() }.exceptionOrNull()?.let(failure::addSuppressed)
      throw failure
    }
  }

  fun update(style: Style, bounds: Rect, members: List<HazeEffectSurface>): Boolean {
    check(!disposed)
    if (!anchor.node.isAttached) {
      this.style = style
      this.bounds = bounds
      this.members = members
      configurationPending = true
      return false
    }
    val nextInput = checkNotNull(anchor.node.explicitInput)
    if (input != nextInput) {
      retained?.clearRetainedOutput()
      renderedSource = false
      entries = emptyList()
      snapshot = null
      nativeRenderer?.release()
      nativeRenderer = null
      preparedBackdrop = null
      hasNativeCapture = false
      recovered = false
      input = nextInput
      backend.attach(anchor.node.surfaceRelocation.nativeEligible())
    } else if (this.style == style && this.bounds.size == bounds.size && this.members == members && !configurationPending && !trackedScope.localsChanged()) {
      if (this.bounds == bounds) return false
      // Moved without resizing: the renderer configures nothing by position, so only its output is stale.
      retained?.invalidateRetainedOutput()
      this.bounds = bounds
      return true
    }
    if (this.bounds != bounds) retained?.invalidateRetainedOutput()
    this.style = style
    this.bounds = bounds
    this.members = members
    updateLifecycle()
    return true
  }

  private fun updateLifecycle() {
    val lifecycle = lifecycle ?: run {
      configurationPending = false
      return
    }
    if (!anchor.node.isAttached) {
      configurationPending = true
      return
    }
    if (configurationPending) {
      retained?.invalidateRetainedOutput()
      preparedBackdrop = null
    }
    val observer = observer ?: run {
      val generation = ++observerGeneration
      val scope = anchor.node.coroutineScope
      SnapshotStateObserver { command ->
        scope.launch {
          yield()
          if (!disposed && anchor.node.isAttached && observerGeneration == generation) command()
        }
      }.also {
        it.start()
        this.observer = it
      }
    }
    val next = Any()
    try {
      Snapshot.withoutReadObservation {
        observer.observeReads(next, onObservedChange) {
          trackedScope.recordUpdate { lifecycle.update(context, style, HazeSampling.FullResolution) }
        }
      }
      val previous = observationToken
      observationToken = next
      configurationPending = false
      if (previous != null) observer.clear(previous)
    } catch (failure: Throwable) {
      observer.clear(next)
      configurationPending = true
      throw failure
    }
  }

  private fun refreshLocals() {
    if (configurationPending || trackedScope.localsChanged()) updateLifecycle()
  }

  fun localsChangedForTest(): Boolean = trackedScope.localsChanged()

  private fun stopObservation() {
    observerGeneration++
    observationToken = null
    observer?.clear()
    observer?.stop()
    observer = null
    configurationPending = true
  }

  override fun onAnchorDetach() {
    stopObservation()
    trackedScope.clearLocals()
  }

  private fun resolveEntries(owner: LayoutCoordinates?) {
    // Core members already enforce selection, demand, window boundaries and source ordering.
    // Equal Content inputs still represent distinct areas; Sources shared by members are deduped.
    // Members without drawable geometry have no selection to compare, so they cannot split the cluster.
    val selections = members.mapNotNull { it.node.surfaceRelocation.inputEntries(owner) }
    // Equal Sources can still resolve differently (Behind ancestors); never draw one member's exclusions.
    mixedSelection = input !is HazeInput.Content && selections.map { it.mapTo(mutableSetOf()) { entry -> entry.area } }.distinct().size > 1
    entries = selections.flatten().distinctBy { it.area }.sortedBy { it.area.zIndex }
    // Unchanged inputs keep the same snapshot, so the renderer's change check is an identity hit.
    val previous = snapshot
    snapshot = when {
      entries.isEmpty() -> null
      previous != null && previous.matches(entries, members) -> previous
      else -> SurfaceInputSnapshot(
        entries = entries.map { SurfaceInputVersion(it.area, it.layer, it.area.contentVersion, it.transform, it.area.size) },
        captureGenerations = members.map { it.node.inputCaptureGeneration },
      )
    }
  }

  private fun runtimeScope(drawScope: DrawScope) = object : HazeEffectRuntimeDrawScope, DrawScope by drawScope {
    override val modifierSize: Size get() = bounds.size
    override val modifierBounds: Rect get() = Rect(layerOffset, modifierSize)
    override val sampling: HazeSampling get() = HazeSampling.FullResolution
    override val layerSize: Size get() = this@ConfiguredSurface.layerSize
    override val layerOffset: Offset get() = this@ConfiguredSurface.layerOffset
    override val hasDrawableInput: Boolean get() = entries.isNotEmpty() || (input is HazeInput.Backdrop && !backend.usesFallback)
    override val inputSnapshot: HazeEffectInputSnapshot? get() = snapshot
    override val coroutineScope get() = context.coroutineScope
    override fun requirePlatformContext() = context.requirePlatformContext()
    override fun requireGraphicsContext() = context.requireGraphicsContext()
    override fun requireDensity() = context.requireDensity()
    override fun invalidateDraw() = context.invalidateDraw()
    override fun <T> currentValueOf(local: CompositionLocal<T>): T = context.currentValueOf(local)
    override fun drawInput() {
      with(this) { drawScope.drawInput() }
    }
    override fun DrawScope.drawInput() {
      translate(this@ConfiguredSurface.layerOffset.x - bounds.left, this@ConfiguredSurface.layerOffset.y - bounds.top) {
        entries.forEach { entry -> withTransform({ transform(entry.transform) }) { drawLayer(entry.layer) } }
      }
    }
  }

  private fun sourceInput(): HazeInput.Sources? = when (val input = input) {
    is HazeInput.Sources -> input
    is HazeInput.Backdrop -> input.fallback.takeIf { backend.usesFallback }
    HazeInput.Content -> null
  }

  private fun shouldPreparePortableDraw(): Boolean {
    val sourceInput = input as? HazeInput.Sources ?: return true
    return entries.isNotEmpty() || sourceInput.retention.keepsLastFrame()
  }

  private inline fun <T> inSurface(scope: DrawScope, block: DrawScope.() -> T): T {
    var result: T? = null
    scope.translate(bounds.left, bounds.top) {
      val old = drawContext.size
      drawContext.size = bounds.size
      try {
        result = block()
      } finally {
        drawContext.size = old
      }
    }
    @Suppress("UNCHECKED_CAST")
    return result as T
  }

  override fun footprint(scope: DrawScope, owner: HazeEffectSurfaceOwner?): HazeSurfaceFootprint? {
    if (disposed || !anchor.node.isAttached || owner?.surfaceCoordinates?.isAttached != true) return null
    refreshLocals()
    if (!bounds.size.isSpecified || bounds.size.minDimension <= 0f) return null
    if (hooks?.shouldPrepareDraw(style) == false) return null
    val layoutScope = object : HazeEffectLayoutScope, androidx.compose.ui.unit.Density by context.requireDensity() {
      override val modifierBounds: Rect get() = Rect(Offset.Zero, bounds.size)
      override fun <T> currentValueOf(local: CompositionLocal<T>): T = context.currentValueOf(local)
    }
    // Like each member's own node, never expand beyond the configured bounds unless every member allows it.
    layerBounds = if (members.all { it.node.expandLayerBounds }) {
      with(renderer) { layoutScope.calculateLayerBounds(style) }
    } else {
      layoutScope.modifierBounds
    }
    layerSize = layerBounds.size
    layerOffset = Offset.Zero - layerBounds.topLeft
    if (layerSize.minDimension <= 0f || !layerSize.width.isFinite() || !layerSize.height.isFinite()) return null
    nativePrepared = false
    var native = input is HazeInput.Backdrop && (!backend.usesFallback || backend.canRecoverSurfaceBudget)
    if (native) {
      try {
        nativeRenderer = nativeRenderer ?: createHazeBackdropRenderer()
        if (nativeRenderer?.isSupported(scope.drawContext.canvas) != true || renderer !is HazeEffectRendererBackdrop<*>) {
          usePortableInput(false, temporary = false)
          native = false
        }
      } catch (exception: Exception) {
        HazeLogger.d("HazeEffectSurface", exception) { "Configured native support failed" }
        usePortableInput(true, temporary = false)
        native = false
      }
    } else if (input is HazeInput.Backdrop && backend.usesFallback) {
      members.forEach { it.usePortableInput(backend.selection == HazeBackdropBackendSelection.FallbackFailed, temporary = backend.canRecoverSurfaceBudget) }
    }
    trace("HazeSurfaces.resolveEntries") { resolveEntries(owner.surfaceCoordinates) }
    // A temporarily rejected cluster keeps drawing its portable fallback until the owner restores native.
    val awaitingNative = native && backend.canRecoverSurfaceBudget && hasNativeCapture
    var awaitingTransform: HazeEffectContentTransform? = null
    if (!mixedSelection) {
      inSurface(scope) {
        val runtime = runtimeScope(this)
        // Measure the capture with the material's current transform, which may have changed since.
        if (awaitingNative) {
          awaitingTransform = with(HazeEffectRendererBinding.requireBackdropCapability(renderer)) { runtime.backdropMaterialTransform(style) }
        }
        preparedBackdrop = if (native && !awaitingNative) {
          nativePrepared = true
          try {
            with(HazeEffectRendererBinding.requireBackdropCapability(renderer)) { runtime.backdropEffect(style) }
              .also { hasNativeCapture = it != null }
          } catch (exception: Exception) {
            HazeLogger.d("HazeEffectSurface", exception) { "Configured native preparation failed" }
            usePortableInput(true, temporary = false)
            native = false
            null
          }
        } else {
          if (shouldPreparePortableDraw()) {
            hooks?.let { with(it) { runtime.prepareDraw(style) } }
          }
          null
        }
      }
    }
    // Members draw individually through their own input policy when the cluster cannot be drawn:
    // mixed selections or a declined native effect.
    fallbackMembers = mixedSelection || (native && !awaitingNative && preparedBackdrop == null)
    if (fallbackMembers) {
      // A declined cluster whose members the owner already outputs has nothing more to draw.
      if (!mixedSelection && !drawsMembersOnDecline) return null
      val footprints = members.mapNotNull { it.footprint(scope) }
      if (footprints.isEmpty()) return null
      return HazeSurfaceFootprint(
        footprints.map { it.output }.reduce(::unionSurfaceBounds),
        footprints.mapNotNull { it.nativeCapture }.takeIf { it.isNotEmpty() }?.reduce(::unionSurfaceBounds),
        footprints.size > 1 && footprints.any { it.nativeCapture != null },
      )
    }
    val local = Rect(floor(layerBounds.left), floor(layerBounds.top), ceil(layerBounds.right), ceil(layerBounds.bottom))
    val output = local.translate(bounds.topLeft)
    val captureTransform = if (awaitingNative) awaitingTransform else preparedBackdrop?.materialTransform
    val capture = if (native && captureTransform != null) {
      val material = local.scaledByContentTransform(captureTransform).translate(bounds.topLeft)
      val matrix = owner.surfaceCoordinates!!.transformToRoot()
      val root = matrix.map(material)
      matrix.invert()
      matrix.map(Rect(floor(root.left), floor(root.top), ceil(root.right), ceil(root.bottom)))
    } else {
      null
    }
    return HazeSurfaceFootprint(if (capture != null) unionSurfaceBounds(output, capture) else output, capture)
  }

  override fun draw(scope: DrawScope, owner: HazeEffectSurfaceOwner?) {
    val restoredNative = recovered
    recovered = false
    if (disposed || !anchor.node.isAttached) return
    refreshLocals()
    if (fallbackMembers) {
      if (mixedSelection || drawsMembersOnDecline) members.forEach { it.draw(scope) }
      return
    }
    val sourceInput = sourceInput()
    if (input is HazeInput.Backdrop && backend.usesFallback && sourceInput == null) return
    val drawable = entries.isNotEmpty()
    if (sourceInput != null && !drawable) {
      if (!sourceInput.retention.keepsLastFrame()) {
        retained?.clearRetainedOutput()
        renderedSource = false
        return
      }
      if (!renderedSource || retained?.shouldDrawRetainedOutput() == false) return
    }
    if (hooks?.shouldPrepareDraw(style) == false) return
    var declinedOnRestore = false
    inSurface(scope) {
      val runtime = runtimeScope(this)
      // The frame that restores native skipped its backdrop preparation while it waited.
      val backdrop = preparedBackdrop ?: if (restoredNative) recoverBackdrop(runtime) else null
      declinedOnRestore = restoredNative && backdrop == null && !backend.usesFallback
      if (input is HazeInput.Backdrop && !backend.usesFallback && backdrop != null) {
        var drawn = false
        try {
          val transform = backdrop.materialTransform
          scale(transform.scaleX, transform.scaleY, transform.pivot) {
            drawn = nativeRenderer?.let { it.configure(layerBounds, null, backdrop.getPlatformEffect(), backdrop.alpha) && it.draw(drawContext.canvas) } == true
          }
        } catch (exception: Exception) {
          HazeLogger.d("HazeEffectSurface", exception) { "Configured native draw failed" }
        }
        if (drawn) {
          backend.resolve(true)
          hooks?.let { with(it) { runtime.drawForeground(style) } }
        } else {
          usePortableInput(true, temporary = false)
        }
      } else if (input !is HazeInput.Backdrop || backend.usesFallback) {
        // The native preparation above released the layers this draw reads.
        if (nativePrepared) hooks?.let { with(it) { runtime.prepareDraw(style) } }
        with(renderer) { runtime.draw(style) }
        hooks?.let { with(it) { runtime.drawForeground(style) } }
        if (drawable && sourceInput != null) renderedSource = true
      }
    }
    // A now-declined effect draws member surfaces, as footprint selects for a declined first preparation.
    if (declinedOnRestore && drawsMembersOnDecline) {
      members.forEach {
        it.footprint(scope)
        it.draw(scope)
      }
    }
    preparedBackdrop = null
  }

  private fun recoverBackdrop(runtime: HazeEffectRuntimeDrawScope): HazeEffectBackdrop? = try {
    nativePrepared = true
    with(HazeEffectRendererBinding.requireBackdropCapability(renderer)) { runtime.backdropEffect(style) }
      .also { hasNativeCapture = it != null }
  } catch (exception: Exception) {
    HazeLogger.d("HazeEffectSurface", exception) { "Configured native preparation failed" }
    usePortableInput(true, temporary = false)
    null
  }

  override fun usePortableInput(failed: Boolean, temporary: Boolean) {
    if (input !is HazeInput.Backdrop) return
    val allowRecovery = temporary && !failed && (backend.canRecoverSurfaceBudget || !backend.usesFallback)
    if (failed) backend.fail() else backend.resolve(false)
    if (allowRecovery) {
      backend.allowSurfaceBudgetRecovery()
    } else {
      backend.discardSurfaceBudgetRecovery()
    }
    val recoverable = backend.canRecoverSurfaceBudget
    // A recoverable fallback keeps the renderer for the native frame that follows.
    if (!recoverable) {
      nativeRenderer?.release()
      nativeRenderer = null
      hasNativeCapture = false
    }
    members.forEach { it.usePortableInput(failed, temporary = recoverable) }
    preparedBackdrop = null
  }

  override fun useNativeInput() {
    if (!backend.canRecoverSurfaceBudget) return
    backend.discardSurfaceBudgetRecovery()
    recovered = true
    members.forEach { it.useNativeInput() }
    backend.attach(anchor.node.surfaceRelocation.nativeEligible())
  }

  fun dispose() {
    if (disposed) return
    disposed = true
    stopObservation()
    anchor.node.unregisterConfiguredSurface(this)
    var failure: Throwable? = null
    fun cleanup(block: () -> Unit) {
      runCatching(block).exceptionOrNull()?.let { error ->
        if (failure == null) failure = error else failure.addSuppressed(error)
      }
    }
    cleanup { lifecycle?.detach() }
    trackedScope.clearLocals()
    cleanup { renderer.dispose() }
    cleanup { nativeRenderer?.release() }
    nativeRenderer = null
    entries = emptyList()
    snapshot = null
    failure?.let { throw it }
  }
  override fun completeDraw() {
    members.forEach { it.node.surfaceRelocation.completeDraw() }
  }
  override fun onTrimMemory(level: TrimMemoryLevel) {
    renderer.onTrimMemory(level)
  }
}

internal fun unionSurfaceBounds(a: Rect, b: Rect): Rect = Rect(
  minOf(a.left, b.left),
  minOf(a.top, b.top),
  maxOf(a.right, b.right),
  maxOf(a.bottom, b.bottom),
)

/** Scales about [transform]'s pivot in this rect's space, unlike haze-glass's top-left-relative `transformedBy`. */
internal fun Rect.scaledByContentTransform(transform: HazeEffectContentTransform): Rect = Rect(
  transform.pivot.x + (left - transform.pivot.x) * transform.scaleX,
  transform.pivot.y + (top - transform.pivot.y) * transform.scaleY,
  transform.pivot.x + (right - transform.pivot.x) * transform.scaleX,
  transform.pivot.y + (bottom - transform.pivot.y) * transform.scaleY,
)
