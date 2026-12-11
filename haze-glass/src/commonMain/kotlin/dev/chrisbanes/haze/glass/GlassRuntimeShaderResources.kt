// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.roundToIntSize
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.MutableRuntimeShaderRenderEffect
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.PlatformRuntimeEffect
import dev.chrisbanes.haze.Poko
import dev.chrisbanes.haze.asComposeRenderEffect
import dev.chrisbanes.haze.createMutableRuntimeShaderRenderEffect
import dev.chrisbanes.haze.createScaledContentLayer
import dev.chrisbanes.haze.drawScaledContent
import dev.chrisbanes.haze.trace
import dev.chrisbanes.haze.translate
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlinx.coroutines.launch

/**
 * What every runtime-shader Glass delegate runs, whichever way it builds the optical output: the
 * retained layers, source capture, the rim and its presented copy, interaction lighting, and the
 * presentation of completed layers. Each delegate owns one and keeps its own frame state.
 */
@OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)
internal class GlassRuntimeShaderResources(
  private val effect: GlassRuntimeEffect,
  private val runtimeEffectFactory: GlassRuntimeEffectFactory,
) {
  /** Reused by every merged-field uniform upload; the shaders copy each array as it is set. */
  val mergedFieldScratch = MergedFieldUniformScratch()
  val layers = GlassLayers()
  var graphicsContext: GraphicsContext? = null

  var stageShadersMerged = false
    private set
  var stageShadersCornerShader = GlassCornerShader.Circular
    private set
  var stageShadersCoverageOutset = false
    private set

  private var rimKey: GlassRimEffectKey? = null
  var rimShader: MutableRuntimeShaderRenderEffect? = null
    private set
  var rimEffect: PlatformRenderEffect? = null
    private set
  var rimBrushProvider: GlassRimBrushProvider? = null
    private set
  private var rimBrushProviderInitialized = false
  private var rimBrushProviderMerged = false
  private var rimBrushProviderCornerShader = GlassCornerShader.Circular
  private var recordedRimLayer: GraphicsLayer? = null
  private var recordedRimKey: GlassRimEffectKey? = null
  private var recordedRimSupportsDirectDrawing = false
  private var retainedRimKey: RetainedRimKey? = null
  private var retainedRimLayer: GraphicsLayer? = null
  private var previousRimKey: RetainedRimKey? = null
  private var presentedRimFollowUpPending = false

  private var mergedBackgroundShaderProvider: GlassMergedBackgroundShaderProvider? = null
  private var mergedBackgroundShaderProviderInitialized = false
  private var mergedBackgroundShaderProviderCornerShader = GlassCornerShader.Circular

  val interactionLighting = interactionSlot<GlassInteractionLightingKey> {
    (if (stageShadersMerged) GLASS_MERGED_INTERACTION_LIGHTING_EFFECT else GLASS_INTERACTION_LIGHTING_EFFECT)[stageShadersCornerShader]
  }
  private var recordedInteractionLightingLayer: GraphicsLayer? = null
  private var recordedInteractionLightingSize: IntSize? = null

  private val presentationClip = Path()

  var sourceRecordCount: Int = 0
    private set
  var rimRecordCount: Int = 0
    private set
  var interactionLightingRecordCount: Int = 0
    private set

  /**
   * Records [render]'s shader variant, dropping the rim and lighting programs a merge or corner
   * change makes stale. The caller drops its own stage programs for the change it returns.
   */
  fun updateStageShaderVariant(render: GlassPreparedRender): GlassStageShaderVariantChange {
    val merged = render.params.mergedField != null
    val cornerShader = render.cornerShader
    val coverageOutset = render.params.coordinates.pixelAligned
    if (
      merged == stageShadersMerged && cornerShader == stageShadersCornerShader &&
      coverageOutset == stageShadersCoverageOutset
    ) {
      return GlassStageShaderVariantChange.Unchanged
    }
    // Rim and lighting programs have no coverage-outset variant.
    if (merged != stageShadersMerged || cornerShader != stageShadersCornerShader) {
      rimShader = null
      interactionLighting.releaseShader()
      clearInteractionLightingEffectCache()
    }
    val change = if (cornerShader != stageShadersCornerShader || coverageOutset != stageShadersCoverageOutset) {
      GlassStageShaderVariantChange.CornerOrCoverageOutset
    } else {
      GlassStageShaderVariantChange.MergedOnly
    }
    stageShadersMerged = merged
    stageShadersCornerShader = cornerShader
    stageShadersCoverageOutset = coverageOutset
    return change
  }

  fun updateRimEffect(nextRimKey: GlassRimEffectKey?) {
    if (nextRimKey != rimKey) {
      // buildGlassPreparedRender only creates a rim key while the rim is visible.
      rimEffect = nextRimKey?.let { key ->
        val shader = rimShader ?: traceCreateRenderEffect {
          createRetainedGlassRimRenderEffect(
            merged = key.mergedField != null,
            cornerShader = stageShadersCornerShader,
          )
        }.also { rimShader = it }
        shader.updateUniforms { setRimUniforms(key, mergedFieldScratch, rasterized = true) }
      }
      rimKey = nextRimKey
    }
  }

  /** Holds the presented rim [render] plans, releasing a recording larger than that plan. */
  fun preparePresentedRim(
    render: GlassPreparedRender,
    rimRequired: Boolean,
    graphicsContext: GraphicsContext,
  ) {
    val presentedRimSize = render.plan.layers.firstOrNull { it.kind == GlassRetainedLayerKind.PresentedRim }?.size
    if (rimRequired && presentedRimSize != null) {
      // A recording larger than the new plan would outlive it until the rim settles again.
      val held = layers.presentedRim?.size
      if (held != null && (held.width > presentedRimSize.width || held.height > presentedRimSize.height)) {
        layers.releasePresentedRim(graphicsContext)
        clearPresentedRimMetadata()
      }
      layers.ensurePresentedRim(graphicsContext)
    } else {
      layers.releasePresentedRim(graphicsContext)
      clearPresentedRimMetadata()
    }
  }

  fun releaseInteractionLighting(graphicsContext: GraphicsContext) {
    layers.releaseInteractionLighting(graphicsContext)
    clearInteractionLightingLayerMetadata()
  }

  /**
   * Draws the rim and interaction lighting, which must draw above the node's content. With group
   * alpha, their independent alpha is an approximation of full-group composition and can slightly
   * double-lighten where they overlap the glass.
   */
  fun DrawScope.drawForegroundLayers(
    context: HazeEffectRuntimeDrawScope,
    render: GlassPreparedRender,
    params: GlassRenderParams,
    effects: GlassRenderEffects?,
    interactionUniforms: GlassInteractionUniforms?,
    interactionPatch: GlassInteractionPatch?,
  ) {
    interactionUniforms?.takeIf { it.hasLighting }?.let {
      val patch = interactionPatch ?: return@let
      layers.interactionLighting?.takeUnless { layer -> layer.isReleased }?.let { layer ->
        drawCompletedPatch(
          layer = layer,
          patch = patch,
          context = context,
          params = params,
          blendMode = BlendMode.SrcOver,
          alpha = render.alpha,
        )
      }
    }
    layers.rim?.takeUnless { it.isReleased }?.let { rim ->
      if (supportsGlassRimBrush() != recordedRimSupportsDirectDrawing) {
        effects ?: return
        recordRimIfNeeded(render, effects) ?: return
      }
      // Whole pixels, so the trim does not thin the outline's own anti-aliased edge.
      val clipOutsetPx = ceil(effect.nodeClipOutsetPx())
      // A RenderEffect rim is already rasterized offscreen, so only a direct draw is retained.
      val presented = layers.presentedRim?.takeUnless { it.isReleased || rim.renderEffect != null }
      val plannedSize = render.plan.layers.firstOrNull { it.kind == GlassRetainedLayerKind.PresentedRim }?.size
      if (presented != null && plannedSize != null) {
        drawRetainedRim(presented, rim, context, params, plannedSize, alpha = render.alpha, clipOutsetPx = clipOutsetPx)
      } else {
        drawCompletedLayer(rim, context, params, alpha = render.alpha, clipOutsetPx = clipOutsetPx)
      }
    }
  }

  /**
   * Draws a merged [rim] through [layer], which HWUI keeps between frames. A merged rim's direct
   * draw evaluates the field over its whole bounds, which replayed every frame costs about a tenth
   * of a container's GPU power. [layer] records exactly what [drawCompletedLayer] would draw, in
   * this node's space and at its resolution, so it composites without resampling and only
   * rasterizes again when the rim or its placement changes.
   */
  private fun DrawScope.drawRetainedRim(
    layer: GraphicsLayer,
    rim: GraphicsLayer,
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
    plannedSize: IntSize,
    alpha: Float,
    clipOutsetPx: Float,
  ) {
    val clip = effect.shouldClipToNodeBounds()
    val key = RetainedRimKey(rimRecordCount, size, params.coordinates, context.layerOffset, effect.nodeClipOutsetPx(), clip)
    // Whole node pixels covering what the rim can draw: its presented bounds, trimmed as drawn.
    val bounds = retainedRimBounds(params, context, clip)
    // Only within the pixels the budget planned for it, so the optional cache never exceeds it.
    val fits = bounds.width in 1..plannedSize.width && bounds.height in 1..plannedSize.height
    // While the rim or its placement changes every frame, as when scrolling, recording it again
    // each frame would add work, so it draws directly until a frame repeats the previous one. The
    // follow-up frame covers a change that is the last one.
    val settled = key == previousRimKey
    previousRimKey = key
    val recorded = key == retainedRimKey && layer === retainedRimLayer
    if (!fits || (!recorded && !settled)) {
      drawCompletedLayer(rim, context, params, alpha = alpha, clipOutsetPx = clipOutsetPx)
      // An invalidation during this draw would be cleared when its recording ends, so ask after it.
      // The follow-up repeats this placement unless something else moves it again.
      if (fits && !presentedRimFollowUpPending) {
        presentedRimFollowUpPending = true
        context.coroutineScope.launch {
          presentedRimFollowUpPending = false
          context.invalidateDraw()
        }
      }
      return
    }
    if (!recorded) {
      trace(GlassTraceSection.PresentedRim) {
        layer.compositingStrategy = CompositingStrategy.Offscreen
        val nodeSize = size
        recordGlassLayer(layer, IntSize(bounds.width, bounds.height)) {
          // Restores the node's origin and size, which the presentation transform and clips read.
          inset(
            left = -bounds.left.toFloat(),
            top = -bounds.top.toFloat(),
            right = bounds.right - nodeSize.width,
            bottom = bounds.bottom - nodeSize.height,
          ) {
            drawCompletedLayer(rim, context, params, alpha = 1f, clipOutsetPx = clipOutsetPx)
          }
        }
        retainedRimKey = key
        retainedRimLayer = layer
      }
    }
    layer.clip = clip
    layer.alpha = alpha
    translate(Offset(bounds.left.toFloat(), bounds.top.toFloat())) { drawLayer(layer) }
  }

  /** The node-space pixels [drawPresented] maps the rim's sample bounds onto, clipped as drawn. */
  private fun DrawScope.retainedRimBounds(
    params: GlassRenderParams,
    context: HazeEffectRuntimeDrawScope,
    clip: Boolean,
  ): IntRect {
    val coordinates = params.coordinates
    val sample = coordinates.sampleSize
    var presented = if (coordinates.pixelAligned) {
      Rect(
        coordinates.presentationOffset(),
        Size(sample.width / coordinates.captureScale.scaleX, sample.height / coordinates.captureScale.scaleY),
      )
    } else {
      val scale = max(size.width / coordinates.materialSize.width, size.height / coordinates.materialSize.height)
      Rect(-context.layerOffset, sample * scale)
    }
    if (clip) {
      val outset = effect.nodeClipOutsetPx()
      presented = presented.intersect(Rect(-outset, -outset, size.width + outset, size.height + outset))
    }
    return IntRect(
      floor(presented.left).toInt(),
      floor(presented.top).toInt(),
      ceil(presented.right).toInt(),
      ceil(presented.bottom).toInt(),
    )
  }

  fun clearInteractionLightingEffectCache() {
    interactionLighting.clear()
  }

  fun clearInteractionLightingLayerMetadata() {
    recordedInteractionLightingLayer = null
    recordedInteractionLightingSize = null
    interactionLighting.clearLayer()
  }

  fun clearRimLayerMetadata() {
    recordedRimLayer = null
    recordedRimKey = null
    recordedRimSupportsDirectDrawing = false
    clearPresentedRimMetadata()
  }

  private fun clearPresentedRimMetadata() {
    retainedRimKey = null
    retainedRimLayer = null
    previousRimKey = null
    presentedRimFollowUpPending = false
  }

  /**
   * Releases the layers through [releaseContext], and the rim and lighting state recorded into
   * them. [releaseShaderHandles] also drops the shared programs.
   */
  fun release(releaseContext: GraphicsContext?, releaseShaderHandles: Boolean) {
    layers.release(releaseContext)
    graphicsContext = null
    rimKey = null
    rimEffect = null
    if (releaseShaderHandles) {
      rimShader = null
      rimBrushProvider = null
      rimBrushProviderInitialized = false
      mergedBackgroundShaderProvider = null
      mergedBackgroundShaderProviderInitialized = false
      interactionLighting.releaseShader()
    }
    clearInteractionLightingLayerMetadata()
    clearInteractionLightingEffectCache()
    clearRimLayerMetadata()
  }

  /** The source recorded by the last completed draw, while that output is still retained. */
  fun retainedSource(retainedOutputAvailable: Boolean): GraphicsLayer? = layers.source
    ?.takeUnless { it.isReleased }
    ?.takeIf { retainedOutputAvailable }

  fun retainedRim(effects: GlassRenderEffects): Unit? = when {
    effects.rim == null -> Unit
    layers.hasRim -> Unit
    else -> null
  }

  fun DrawScope.recordSource(
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
    retainedOutputAvailable: Boolean,
  ): GraphicsLayer? {
    if (!context.hasDrawableInput) return retainedSource(retainedOutputAvailable)
    if (params.coordinates.pixelAligned) return recordPixelAlignedSource(context, params)

    return createScaledContentLayer(
      context = context,
      scaleFactor = params.coordinates.scaleFactor,
      layerSize = context.layerSize,
      existingLayer = layers.source,
      backgroundColor = params.sourceBackgroundColor,
      // Produced inside the recorded block, so a replay sets this renderer's uniforms again.
      backgroundShader = params.mergedBackground?.let { field ->
        val materialOrigin = params.coordinates.materialOrigin
        { mergedBackgroundShader(materialOrigin, field) }
      },
    )?.also {
      layers.adoptSource(it, context.requireGraphicsContext())
      sourceRecordCount++
    }
  }

  /**
   * Captures the source so the material lands on whole working pixels, scaling each axis by
   * [GlassCoordinates.captureScale] after its sub-pixel origin shift. [drawPresented] reverses it.
   */
  private fun DrawScope.recordPixelAlignedSource(
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
  ): GraphicsLayer? {
    val coordinates = params.coordinates
    val sampleSize = coordinates.sampleSize.roundToIntSize()
    if (sampleSize.width <= 0 || sampleSize.height <= 0) return null
    val existing = layers.source?.takeUnless { it.isReleased }
    val created = existing == null
    val layer = existing ?: context.requireGraphicsContext().createGraphicsLayer()
    // Only single surfaces are pixel-aligned, so there is never a merged background to draw.
    val backgroundColor = params.sourceBackgroundColor
    val shift = coordinates.captureShift(context.layerOffset)
    val captureScale = coordinates.captureScale
    try {
      layer.record(size = sampleSize) {
        if (backgroundColor.alpha > 0f) drawRect(backgroundColor)
        fun drawInputAt(offset: Offset) = translate(offset) {
          scale(scaleX = captureScale.scaleX, scaleY = captureScale.scaleY, pivot = Offset.Zero) {
            with(context) { this@record.drawInput() }
          }
        }
        // The coverage outset may reach beyond the captured layer. Each axis splits into the margin
        // before the layer, the layer and the margin after it. The layer cell draws the source once,
        // clipped so a translucent source is never composited twice; each margin cell copies the band
        // just inside its edge, so blur and refraction there read content rather than transparency.
        val cells = coordinates.captureCellBounds()
        val left = cells.left
        val top = cells.top
        val right = cells.right
        val bottom = cells.bottom
        val width = sampleSize.width.toFloat()
        val height = sampleSize.height.toFloat()

        // Cell i of an axis spans bound(i) to bound(i + 1): margin, layer, margin.
        fun bound(i: Int, start: Float, end: Float, extent: Float) = when (i) {
          0 -> 0f
          1 -> start
          2 -> end
          else -> extent
        }

        // How far a cell moves the source so the band just inside the layer edge fills it.
        fun copyShift(i: Int, start: Float, end: Float, extent: Float) = when (i) {
          0 -> -start
          1 -> 0f
          else -> extent - end
        }

        // Margin cells only exist where a margin was added; sub-pixel slivers at the far edge of the
        // sample padding are out of the coverage outset's reach, so they are left as they are.
        fun isCell(i: Int, from: Float, to: Float) = to > from && (i == 1 || to - from >= 1f)
        for (column in 0..2) {
          val x0 = bound(column, left, right, width)
          val x1 = bound(column + 1, left, right, width)
          if (!isCell(column, x0, x1)) continue
          val dx = copyShift(column, left, right, width)
          for (row in 0..2) {
            val y0 = bound(row, top, bottom, height)
            val y1 = bound(row + 1, top, bottom, height)
            if (!isCell(row, y0, y1)) continue
            val dy = copyShift(row, top, bottom, height)
            clipRect(x0, y0, x1, y1) { drawInputAt(Offset(shift.x + dx, shift.y + dy)) }
          }
        }
      }
    } catch (t: Throwable) {
      // A layer created here is never returned or adopted, so it is released here. A reused layer
      // stays with its owner.
      if (created) context.requireGraphicsContext().releaseGraphicsLayer(layer)
      throw t
    }
    layer.setRectOutline(size = Size(sampleSize.width.toFloat(), sampleSize.height.toFloat()))
    layers.adoptSource(layer, context.requireGraphicsContext())
    sourceRecordCount++
    return layer
  }

  /**
   * Presents working space in node coordinates, reversing how [recordSource] captured it. A
   * pixel-aligned surface is trimmed to its node, grown by [clipOutsetPx].
   */
  private inline fun DrawScope.drawPresented(
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
    clipOutsetPx: Float = 0f,
    crossinline block: DrawScope.() -> Unit,
  ) {
    val coordinates = params.coordinates
    if (coordinates.pixelAligned) {
      // Coverage extends past the material so filtering at its edge reads Glass; the node trims it.
      // A path clip is antialiased on every platform, unlike Android's rectangle clip, so a node
      // off the pixel grid is trimmed as a caller's clip would trim it.
      presentationClip.rewind()
      presentationClip.addRect(Rect(-clipOutsetPx, -clipOutsetPx, size.width + clipOutsetPx, size.height + clipOutsetPx))
      clipPath(presentationClip) {
        drawScaledContent(
          offset = coordinates.presentationOffset(),
          captureScale = coordinates.captureScale,
          clip = false,
        ) { block() }
      }
    } else {
      drawScaledContent(
        offset = -context.layerOffset,
        scaledSize = coordinates.materialSize,
        clip = false,
      ) { block() }
    }
  }

  fun mergedBackgroundShader(materialOrigin: Offset, field: GlassMergedField): Shader? {
    val cornerShader = field.cornerShader
    if (!mergedBackgroundShaderProviderInitialized || mergedBackgroundShaderProviderCornerShader != cornerShader) {
      mergedBackgroundShaderProvider = createGlassMergedBackgroundShaderProvider(cornerShader)
      mergedBackgroundShaderProviderInitialized = true
      mergedBackgroundShaderProviderCornerShader = cornerShader
    }
    return mergedBackgroundShaderProvider?.invoke(materialOrigin, field)
  }

  fun DrawScope.recordRimIfNeeded(
    render: GlassPreparedRender,
    effects: GlassRenderEffects,
  ): Unit? {
    val params = render.params
    val rimEffect = effects.rim ?: return Unit
    val layer = layers.rim?.takeUnless { it.isReleased } ?: return null
    // The prepared render already holds this key whenever the rim is visible.
    val key = render.rimKey ?: params.rimEffectKey()
    // Recording canvases may support shaders even when the destination canvas does not.
    val supportsDirectDrawing = supportsGlassRimBrush()
    layer.alpha = 1f
    if (
      layer !== recordedRimLayer ||
      key != recordedRimKey ||
      supportsDirectDrawing != recordedRimSupportsDirectDrawing
    ) {
      val merged = key.mergedField != null
      val cornerShader = stageShadersCornerShader
      if (
        !rimBrushProviderInitialized ||
        rimBrushProviderMerged != merged ||
        rimBrushProviderCornerShader != cornerShader
      ) {
        rimBrushProvider = createGlassRimBrushProvider(merged, cornerShader)
        rimBrushProviderInitialized = true
        rimBrushProviderMerged = merged
        rimBrushProviderCornerShader = cornerShader
      }
      // Capture the provider: a replay must not read a field that release has since cleared.
      val drawnDirectly = recordGlassRimLayer(
        layer,
        params.coordinates.sampleSize.roundToIntSize(),
        rimBrushProvider,
        key,
        supportsDirectDrawing,
      )
      // The rim is procedural: supported canvases can draw it without an offscreen effect.
      // Keep the original RenderEffect path for canvases that cannot draw a RuntimeShader.
      layer.renderEffect = rimEffect.takeUnless { drawnDirectly }?.asComposeRenderEffect()
      // A RenderEffect rim is never presented through the retained copy, so free its pixels.
      if (!drawnDirectly) {
        layers.releasePresentedRim(graphicsContext)
        clearPresentedRimMetadata()
      }
      recordedRimLayer = layer
      recordedRimKey = key
      recordedRimSupportsDirectDrawing = supportsDirectDrawing
      rimRecordCount++
    }
    return Unit
  }

  fun interactionLightingKey(
    params: GlassRenderParams,
    patch: GlassInteractionPatch,
  ): GlassInteractionLightingKey = resolveGlassInteractionLightingKey(
    previous = interactionLighting.key,
    coordinates = patch.coordinates,
    edgeSoftnessPx = params.edgeSoftnessPx,
    cornerRadii = params.cornerRadii,
    mergedField = params.mergedField,
  )

  fun DrawScope.recordInteractionLighting(
    key: GlassInteractionLightingKey,
    patch: GlassInteractionPatch,
  ): GraphicsLayer? = layers.interactionLighting?.takeUnless { it.isReleased }?.also { layer ->
    layer.alpha = 1f
    layer.blendMode = BlendMode.SrcOver
    updateInteractionLightingEffect(layer, key, patch.uniforms)
    if (
      layer !== recordedInteractionLightingLayer ||
      patch.bounds.size != recordedInteractionLightingSize
    ) {
      recordGlassLayer(layer, patch.bounds.size) {
        drawRect(Color.Black)
      }
      interactionLightingRecordCount++
      recordedInteractionLightingLayer = layer
      recordedInteractionLightingSize = patch.bounds.size
    }
  }

  fun updateInteractionLightingEffect(
    layer: GraphicsLayer,
    key: GlassInteractionLightingKey,
    uniforms: GlassInteractionUniforms,
  ) {
    interactionLighting.bind(layer, key, uniforms) {
      setInteractionLightingUniforms(key, uniforms, mergedFieldScratch)
    }
  }

  /**
   * Draws a completed stage. The material ends at the node; the rim layer also draws the edge
   * outline, in the draw outset beyond it, so it passes that as [clipOutsetPx].
   */
  fun DrawScope.drawCompletedLayer(
    layer: GraphicsLayer,
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
    alpha: Float,
    clipOutsetPx: Float = 0f,
  ) {
    layer.clip = effect.shouldClipToNodeBounds()
    layer.alpha = alpha
    clipToNodeBounds {
      drawPresented(context, params, clipOutsetPx) {
        drawLayer(layer)
      }
      glassOutsetDrawForTest?.invoke(this)
    }
  }

  /** Clips [block] to the node bounds, inflated by the effect's draw outset, when Glass clips. */
  private inline fun DrawScope.clipToNodeBounds(block: DrawScope.() -> Unit) {
    if (!effect.shouldClipToNodeBounds()) return block()
    val outset = effect.nodeClipOutsetPx()
    clipRect(-outset, -outset, size.width + outset, size.height + outset) { block() }
  }

  fun DrawScope.drawCompletedPatch(
    layer: GraphicsLayer,
    patch: GlassInteractionPatch,
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
    blendMode: BlendMode,
    alpha: Float,
  ) {
    layer.clip = false
    layer.alpha = alpha
    layer.blendMode = blendMode
    clipToNodeBounds {
      drawPresented(context, params) {
        val compositeBounds = patch.compositeBounds.translate(
          translateX = -patch.bounds.left,
          translateY = -patch.bounds.top,
        )
        translate(Offset(patch.bounds.left.toFloat(), patch.bounds.top.toFloat())) {
          clipRect(
            left = compositeBounds.left.toFloat(),
            top = compositeBounds.top.toFloat(),
            right = compositeBounds.right.toFloat(),
            bottom = compositeBounds.bottom.toFloat(),
          ) {
            drawLayer(layer)
          }
        }
      }
    }
  }

  fun <K : Any> interactionSlot(effect: () -> PlatformRuntimeEffect) =
    InteractionEffectSlot<K> {
      traceCreateRenderEffect {
        createMutableRuntimeShaderRenderEffect(
          effect = effect(),
          shaderNames = arrayOf(GLASS_CONTENT_SHADER_NAME),
          inputs = arrayOf(null),
        )
      }
    }

  fun traceCreateRenderEffect(
    block: () -> MutableRuntimeShaderRenderEffect,
  ): MutableRuntimeShaderRenderEffect =
    trace(GlassTraceSection.CreateRenderEffect) {
      runtimeEffectFactory.create(block)
    }
}

/** How [GlassRuntimeShaderResources.updateStageShaderVariant] changed the stage shader variant. */
internal enum class GlassStageShaderVariantChange {
  Unchanged,

  /** Only the merged variant changed; corner and coverage-outset programs stay valid. */
  MergedOnly,

  /** The corner or coverage-outset variant changed, and the merged one may have too. */
  CornerOrCoverageOutset,
}

/** What a retained rim recording depends on besides the rim's own recording. */
@Poko
private class RetainedRimKey(
  val rimRecordCount: Int,
  val size: Size,
  val coordinates: GlassCoordinates,
  val layerOffset: Offset,
  val clipOutsetPx: Float,
  val clip: Boolean,
)
