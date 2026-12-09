// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.blur

import androidx.collection.LruCache
import androidx.compose.runtime.Stable
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import dev.chrisbanes.haze.HazeEffectBackdrop
import dev.chrisbanes.haze.HazeEffectDrawScope
import dev.chrisbanes.haze.HazeEffectLayoutScope
import dev.chrisbanes.haze.HazeEffectLifecycleScope
import dev.chrisbanes.haze.HazeEffectRenderer
import dev.chrisbanes.haze.HazeEffectRendererBackdrop
import dev.chrisbanes.haze.HazeEffectRendererDrawHooks
import dev.chrisbanes.haze.HazeEffectRendererLifecycle
import dev.chrisbanes.haze.HazeEffectRendererRetainedOutput
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.HazeLogger
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeSampling
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.LocalHazePerformanceMode
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.TrimMemoryLevel
import dev.chrisbanes.haze.asBrush

/** Node-owned Blur renderer configured by [BlurConfiguration]. */
@Stable
internal class BlurVisualEffect(
  private val progressiveBrushFactory: (HazeProgressive) -> Brush = { it.asBrush() },
  internal val renderEffectSlotFactory: () -> BlurRenderEffectSlot = ::BlurRenderEffectSlot,
) :
  HazeEffectRenderer<BlurConfiguration>,
  HazeEffectRendererBackdrop<BlurConfiguration>,
  HazeEffectRendererLifecycle<BlurConfiguration>,
  HazeEffectRendererDrawHooks<BlurConfiguration>,
  HazeEffectRendererRetainedOutput {

  private var isAttached: Boolean = false
  private var lifecycleScope: HazeEffectLifecycleScope? = null
  internal var needsDelegateSelection: Boolean = true
    private set

  // Android can draw a software frame between hardware frames without releasing the primary delegate.
  internal var usesSoftwareDrawDelegate: Boolean = false
  internal var hasSelectedHardwareCanvas: Boolean = false
  internal var renderScriptInitializationFailed: Boolean = false
  private var needsLayerBoundsInvalidation: Boolean = false
  internal val renderEffectCache =
    LruCache<RenderEffectCacheKey, PlatformRenderEffect>(maxSize = 50)

  /** Bumped when [renderEffectCache] is cleared, so a [BlurRenderEffectSlot] cannot outlive a clear. */
  internal var renderEffectGeneration: Int = 0

  internal val backdropSlot: BlurRenderEffectSlot = renderEffectSlotFactory()

  private var progressiveBrushMemo: Brush? = null

  /** Whether the resolved style changed since the last draw. */
  internal var styleChanged: Boolean = false
    private set

  private var resolvedStyle: ResolvedHazeBlurStyle =
    resolveHazeBlurStyle(HazeBlurStyle, HazeBlurStyle)

  private var primaryDelegate: Delegate = ScrimBlurVisualEffectDelegate(this)
  private var softwareDrawDelegate: Delegate? = null

  internal val selectedDelegate: Delegate?
    get() = if (usesSoftwareDrawDelegate) softwareDrawDelegate else primaryDelegate

  internal var delegate: Delegate
    get() = checkNotNull(selectedDelegate)
    set(value) {
      val previous = selectedDelegate
      if (value != previous) {
        HazeLogger.d(TAG) { "delegate changed. Current $previous. New: $value" }
        if (isAttached) {
          value.attach()
          previous?.detach()
        }
        if (usesSoftwareDrawDelegate) {
          softwareDrawDelegate = value
        } else {
          primaryDelegate = value
        }
      }
    }

  override fun attach(scope: HazeEffectLifecycleScope) {
    if (!isAttached) {
      isAttached = true
      lifecycleScope = scope
      primaryDelegate.attach()
      softwareDrawDelegate?.attach()
    }
  }

  override fun detach() {
    if (isAttached) {
      primaryDelegate.detach()
      clearSoftwareDrawDelegate()
      hasSelectedHardwareCanvas = false
      renderScriptInitializationFailed = false
      isAttached = false
      needsDelegateSelection = true
      clearRenderEffectCache()
      lifecycleScope = null
    }
  }

  override fun update(
    scope: HazeEffectLifecycleScope,
    style: BlurConfiguration,
    sampling: HazeSampling,
  ) {
    this.style = style.style
    val resolvedPerformanceMode = style.performanceMode ?: scope.currentValueOf(LocalHazePerformanceMode)
    if (performanceMode != resolvedPerformanceMode) {
      performanceMode = resolvedPerformanceMode
      scope.invalidateDraw()
    }
    compositionLocalStyle = scope.currentValueOf(LocalHazeBlurStyle)
    resolveStyle()
    if (styleChanged) {
      needsDelegateSelection = true
      if (needsLayerBoundsInvalidation) {
        needsLayerBoundsInvalidation = false
        scope.invalidateLayerBounds()
      } else {
        scope.invalidateDraw()
      }
    }
  }

  override fun HazeEffectRuntimeDrawScope.prepareDraw(style: BlurConfiguration) {
    with(this as DrawScope) {
      selectDelegateForDraw(this@prepareDraw)
    }
  }

  override fun HazeEffectRuntimeDrawScope.backdropEffect(
    style: BlurConfiguration,
  ): HazeEffectBackdrop? {
    return try {
      with(this as DrawScope) { selectDelegateForDraw(this@backdropEffect) }
      if (!delegate.supportsBackdropRenderEffect) return null

      HazeEffectBackdrop(
        platformEffect = getOrCreateRenderEffect(
          context = this,
          inputScale = BLUR_FULL_RESOLUTION_SCALE,
          backgroundColor = backgroundColor,
          progressive = progressive,
          slot = backdropSlot,
        ),
        alpha = alpha,
      )
    } finally {
      styleChanged = false
    }
  }

  override fun shouldPrepareDraw(style: BlurConfiguration): Boolean {
    if (alpha != 0f) return true
    styleChanged = false
    return false
  }

  override fun HazeEffectDrawScope.draw(style: BlurConfiguration) {
    val runtimeScope = this as HazeEffectRuntimeDrawScope
    try {
      with(runtimeScope as DrawScope) {
        selectDelegateForDraw(runtimeScope)
        with(delegate) { draw(runtimeScope) }
      }
    } finally {
      styleChanged = false
    }
  }

  override fun shouldDrawContentBehind(): Boolean {
    return delegate.drawsContentBehind
  }

  override fun onTrimMemory(level: TrimMemoryLevel) {
    if (level == TrimMemoryLevel.COMPLETE) clearPlatformBlurCaches()
    lifecycleScope?.let {
      primaryDelegate.onTrimMemory(it, level)
      softwareDrawDelegate?.onTrimMemory(it, level)
    }
    clearRenderEffectCache()
  }

  // Retained-output queries can run before the next draw's canvas is known. Once we have
  // used hardware, software output cannot stand in for the primary delegate's output.
  private val retainedOutputDelegate: Delegate
    get() = if (hasSelectedHardwareCanvas) primaryDelegate else softwareDrawDelegate ?: primaryDelegate

  override fun canDrawRetainedOutput(): Boolean = retainedOutputDelegate.canDrawRetainedOutput()

  override fun shouldDrawRetainedOutput(): Boolean = retainedOutputDelegate.shouldDrawRetainedOutput()

  override fun clearRetainedOutput() {
    primaryDelegate.clearRetainedOutput()
    softwareDrawDelegate?.clearRetainedOutput()
  }

  override fun invalidateRetainedOutput() {
    primaryDelegate.invalidateRetainedOutput()
    softwareDrawDelegate?.invalidateRetainedOutput()
  }

  override fun shouldClipToNodeBounds(): Boolean = blurredEdgeTreatment.isBounded()

  override fun dispose() {
    detach()
  }

  private fun DrawScope.selectDelegateForDraw(context: HazeEffectRuntimeDrawScope) {
    if (!blurEnabled) clearSoftwareDrawDelegate()
    delegate = updateDelegate(context, this)
    needsDelegateSelection = false
  }

  private fun clearSoftwareDrawDelegate() {
    if (isAttached) softwareDrawDelegate?.detach()
    softwareDrawDelegate = null
    usesSoftwareDrawDelegate = false
  }

  internal val blurEnabled: Boolean get() = resolvedStyle.blurEnabled
  internal val blurRadius: Dp get() = resolvedStyle.blurRadius
  internal val noiseFactor: Float get() = resolvedStyle.noiseFactor
  internal val mask: Brush? get() = resolvedStyle.mask
  internal val backgroundColor: Color get() = resolvedStyle.backgroundColor
  internal val colorEffects: List<HazeColorEffect> get() = resolvedStyle.colorEffects
  internal val fallbackTint: HazeColorEffect? get() = resolvedStyle.fallbackColorEffect
  internal val alpha: Float get() = resolvedStyle.alpha
  internal val progressive: HazeProgressive? get() = resolvedStyle.progressive
  internal val blurredEdgeTreatment: BlurredEdgeTreatment
    get() = resolvedStyle.blurredEdgeTreatment

  /** The brush for [progressive], built once per progressive configuration. */
  internal val progressiveBrush: Brush?
    get() {
      val progressive = progressive ?: return null
      return progressiveBrushMemo ?: progressiveBrushFactory(progressive).also {
        progressiveBrushMemo = it
      }
    }

  internal fun resolveInputScaleFactor(): Float = constrainInputScaleForBrushes(performanceMode.resolveBlurInputScale())

  private var compositionLocalStyle: HazeBlurStyle = HazeBlurStyle

  private var style: HazeBlurStyle = HazeBlurStyle

  internal var performanceMode: HazePerformanceMode = HazePerformanceMode.Default
    private set(value) {
      if (field != value) {
        HazeLogger.d(TAG) { "performanceMode changed. Current: $field. New: $value" }
        field = value
      }
    }

  private fun resolveStyle() {
    val previous = resolvedStyle
    val next = resolveHazeBlurStyle(compositionLocalStyle, style)
    if (previous != next) {
      resolvedStyle = next
      onResolvedStyleChanged(previous, next)
    }
  }

  override fun shouldPreferClipToInputBounds(): Boolean {
    return backgroundColor.prefersClipToAreaBounds()
  }

  override fun HazeEffectLayoutScope.calculateLayerBounds(style: BlurConfiguration): Rect {
    val blurRadiusPx = blurRadius.toPx()
    return if (blurRadiusPx >= 1f) modifierBounds.inflate(blurRadiusPx) else modifierBounds
  }

  private fun onResolvedStyleChanged(
    old: ResolvedHazeBlurStyle,
    new: ResolvedHazeBlurStyle,
  ) {
    styleChanged = true
    if (old.progressive != new.progressive) {
      progressiveBrushMemo = null
    }
    if (
      old.blurRadius != new.blurRadius ||
      old.backgroundColor.prefersClipToAreaBounds() !=
      new.backgroundColor.prefersClipToAreaBounds() ||
      old.blurredEdgeTreatment.isBounded() != new.blurredEdgeTreatment.isBounded()
    ) {
      needsLayerBoundsInvalidation = true
    }
  }

  internal interface Delegate {
    fun attach() = Unit
    fun DrawScope.draw(context: HazeEffectRuntimeDrawScope)
    fun detach() = Unit
    fun onTrimMemory(context: HazeEffectLifecycleScope, level: TrimMemoryLevel) = Unit

    /** Whether this delegate draws the content behind the blur itself, rather than the node. */
    val drawsContentBehind: Boolean get() = false

    /** Whether the backdrop path can use this delegate's RenderEffect. */
    val supportsBackdropRenderEffect: Boolean get() = false

    fun canDrawRetainedOutput(): Boolean = false
    fun shouldDrawRetainedOutput(): Boolean = canDrawRetainedOutput()
    fun clearRetainedOutput() = Unit

    /** See [dev.chrisbanes.haze.HazeEffectRendererRetainedOutput.invalidateRetainedOutput]. */
    fun invalidateRetainedOutput() = clearRetainedOutput()
  }

  internal companion object {
    const val TAG = "BlurVisualEffect"
  }
}

private fun Color.prefersClipToAreaBounds(): Boolean {
  return isSpecified && alpha > 0f && alpha < 0.9f
}

private fun BlurredEdgeTreatment.isBounded(): Boolean = shape != null

/** Tracks whether an asynchronously generated Blur output is still valid for presentation. */
internal class BlurRetainedOutputState {
  var generation: Int = 0
    private set
  var isAvailable: Boolean = false
    private set
  var isPending: Boolean = false
    private set

  fun beginOutputUpdate(): Int {
    isPending = true
    return generation
  }

  fun completeOutputUpdate(generationAtStart: Int): Boolean {
    if (generation != generationAtStart) return false
    isPending = false
    isAvailable = true
    return true
  }

  fun finishOutputUpdate(generationAtStart: Int) {
    if (generation == generationAtStart) {
      isPending = false
    }
  }

  fun clear() {
    generation++
    isAvailable = false
    isPending = false
  }
}

internal expect fun BlurVisualEffect.updateDelegate(
  context: HazeEffectRuntimeDrawScope,
  drawScope: DrawScope,
): BlurVisualEffect.Delegate

internal expect fun clearPlatformBlurCaches()
