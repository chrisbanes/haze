// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.roundToIntSize
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeEffectLifecycleScope
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.MutableRuntimeShaderRenderEffect
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.RuntimeShaderUniformProvider
import dev.chrisbanes.haze.TrimMemoryLevel
import dev.chrisbanes.haze.asComposeRenderEffect
import dev.chrisbanes.haze.createBlendRenderEffect
import dev.chrisbanes.haze.createBlurRenderEffect
import dev.chrisbanes.haze.createOffsetRenderEffect
import dev.chrisbanes.haze.createShaderRenderEffect
import dev.chrisbanes.haze.trace
import dev.chrisbanes.haze.wrapRuntimeShaderConstruction

internal actual fun createRuntimeShaderGlassDelegate(
  effect: GlassRuntimeEffect,
  runtimeEffectFactory: GlassRuntimeEffectFactory,
): RuntimeShaderGlassDelegate = FusedGlassDelegate(effect, runtimeEffectFactory)

/**
 * Renders Glass on Android API 33+ through one fused effect: blur, depth mix, optics, refraction
 * detail and interaction optics run in a single RenderEffect on the optical layer, or on the
 * window backdrop. Only the source, the rim and interaction lighting record retained layers.
 */
@OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)
internal class FusedGlassDelegate(
  private val effect: GlassRuntimeEffect,
  private val runtimeEffectFactory: GlassRuntimeEffectFactory = PlatformGlassRuntimeEffectFactory,
) : RuntimeShaderGlassDelegate {
  override val runtimeEffectFactoryForTest: GlassRuntimeEffectFactory
    get() = runtimeEffectFactory

  private val resources = GlassRuntimeShaderResources(effect, runtimeEffectFactory)
  internal val layers: GlassLayers get() = resources.layers
  private val mergedFieldScratch: MergedFieldUniformScratch get() = resources.mergedFieldScratch

  internal var refractionDetailShader: MutableRuntimeShaderRenderEffect? = null
    private set
  internal val rimShader: MutableRuntimeShaderRenderEffect? get() = resources.rimShader
  internal val rimBrushProvider: GlassRimBrushProvider? get() = resources.rimBrushProvider
  internal val rimEffect: PlatformRenderEffect? get() = resources.rimEffect
  private var fusedEffectKey: GlassFusedEffectKey? = null
  internal var fusedShader: MutableRuntimeShaderRenderEffect? = null
    private set
  internal var fusedInputKey: GlassDepthInputKey? = null
    private set
  private var fusedDepthInputShaders: FusedDepthInputShaders? = null
  private var fusedEffect: PlatformRenderEffect? = null
  internal val interactionLighting: InteractionEffectSlot<GlassInteractionLightingKey>
    get() = resources.interactionLighting
  private var preparedRender: GlassPreparedRender? = null
  private var preparedParams: GlassRenderParams? = null
  private var preparedRenderEffects: GlassRenderEffects? = null
  private var preparedInteractionUniforms: GlassInteractionUniforms? = null
  private var preparedInteractionPatch: GlassInteractionPatch? = null
  private var preparedSourceAvailable: Boolean = false
  private var preparedStageAvailability: GlassStageAvailability? = null
  private var retainedOutputAvailable: Boolean = false
  private var backdropOutputAvailable: Boolean = false
  internal var lastSuccessfulSourceSnapshot: GlassRuntimeSourceSnapshot? = null
    private set
  internal var lastSuccessfulStageInputs: GlassStageInputs? = null
    private set
  internal val sourceRecordCount: Int get() = resources.sourceRecordCount
  internal var opticalRecordCount: Int = 0
    private set

  // What the last fused record drew, for canReuseFusedRecording.
  private var fusedRecordLayerBlurFactor: Float = Float.NaN
  private var fusedRecordCoordinates: GlassCoordinates? = null
  private var fusedRecordBlurred: GraphicsLayer? = null
  internal val rimRecordCount: Int get() = resources.rimRecordCount

  /** The fused effect replaces the blur, depth and detail stages, so they never record here. */
  internal val stageRecordCounts: GlassStageRecordCounts
    get() = GlassStageRecordCounts(
      source = sourceRecordCount,
      blur = 0,
      depth = 0,
      optical = opticalRecordCount,
      detail = 0,
      rim = rimRecordCount,
    )

  override fun DrawScope.prepareDraw(context: HazeEffectRuntimeDrawScope) {
    backdropOutputAvailable = false
    val currentPreparedRender = effect.preparedRender
    if (
      effect.preparedRenderBudget !is GlassRenderBudgetDecision.Runtime ||
      currentPreparedRender == null
    ) {
      releaseRetainedResources()
      return
    }
    val params = currentPreparedRender.params
    val interactionUniforms = currentPreparedRender.interactionUniforms
    val currentRenderEffects = trace(GlassTraceSection.PrepareEffects) {
      getFusedRenderEffects(currentPreparedRender)
    }
    val interactionPatch = if (currentPreparedRender.interactionTopology.hasLighting) {
      resolveGlassInteractionPatch(
        params = params,
        uniforms = interactionUniforms,
        topology = currentPreparedRender.interactionTopology,
      )
    } else {
      null
    }

    trace(GlassTraceSection.PrepareLayers) {
      val scaledSize = params.coordinates.sampleSize.roundToIntSize()
      val currentGraphicsContext = context.requireGraphicsContext()
      resources.graphicsContext = currentGraphicsContext
      if (layers.scaledSize != scaledSize) {
        resources.clearRimLayerMetadata()
        layers.scaledSize = scaledSize
        clearInteractionLayerMetadata()
        clearRetainedMetadata()
      }

      refreshPreparedAvailability(currentRenderEffects)

      // A fused layer blur holds its reduced copy in the blurred slot, which the fused path
      // otherwise leaves empty, and draws its sharp share straight from the source.
      val layerBlurRequired = currentPreparedRender.layerBlurFactor > 0f
      val rimRequired = currentRenderEffects.rim != null
      val interactionLightingRequired = currentPreparedRender.interactionTopology.hasLighting

      // Drop stages which are no longer part of the graph before allocating their replacements.
      // This keeps topology transitions from temporarily retaining both complete graphs. The fused
      // effect replaces the blur, depth-mix and refraction-detail stages.
      if (!layerBlurRequired) {
        layers.releaseBlurred(currentGraphicsContext)
      }
      layers.releaseDepthMixed(currentGraphicsContext)
      layers.releaseRefractionDetail(currentGraphicsContext)
      if (!rimRequired) {
        layers.releaseRim(currentGraphicsContext)
        resources.clearRimLayerMetadata()
      }
      // Interaction optics run in the fused effect, so only lighting has a layer to release.
      if (!interactionLightingRequired) {
        resources.releaseInteractionLighting(currentGraphicsContext)
      }
      layers.groupAlpha.prepare(
        required = currentPreparedRender.groupCompositeSize != null,
        graphicsContext = currentGraphicsContext,
      )

      layers.ensureSource(currentGraphicsContext)
      if (layerBlurRequired) {
        layers.ensureBlurred(currentGraphicsContext)
      }
      layers.ensureOptical(currentGraphicsContext)
      if (rimRequired) {
        layers.ensureRim(currentGraphicsContext)
      }
      preparePresentedRim(currentPreparedRender, rimRequired, currentGraphicsContext)
      layers.prepareInteraction(
        optics = false,
        detail = false,
        lighting = interactionLightingRequired,
        graphicsContext = currentGraphicsContext,
      )
    }
    prepareInteractionRenderEffects(
      render = currentPreparedRender,
      patch = interactionPatch,
      params = params,
    )
    preparedRender = currentPreparedRender
    preparedParams = params
    preparedRenderEffects = currentRenderEffects
    preparedInteractionUniforms = interactionUniforms
    preparedInteractionPatch = interactionPatch
  }

  override fun updatePresentedRim() {
    val render = preparedRender ?: return
    val context = resources.graphicsContext ?: return
    preparePresentedRim(render, preparedRenderEffects?.rim != null, context)
  }

  private fun preparePresentedRim(render: GlassPreparedRender, rimRequired: Boolean, context: GraphicsContext) {
    resources.preparePresentedRim(render, rimRequired && !effect.presentedRimDropped, context)
  }

  override val usesRuntimeShader: Boolean get() = true

  override fun DrawScope.prepareBackdrop(
    context: HazeEffectRuntimeDrawScope,
  ): PlatformRenderEffect? {
    val currentPreparedRender = effect.preparedRender
    if (
      effect.preparedRenderBudget !is GlassRenderBudgetDecision.Runtime ||
      currentPreparedRender == null
    ) {
      releaseRetainedResources()
      return null
    }
    clearRetainedMetadata()
    try {
      val params = currentPreparedRender.params
      val interactionUniforms = currentPreparedRender.interactionUniforms
      val currentRenderEffects = trace(GlassTraceSection.PrepareEffects) {
        getFusedRenderEffects(currentPreparedRender, backdrop = true)
      }
      val interactionPatch = if (currentPreparedRender.interactionTopology.hasLighting) {
        resolveGlassInteractionPatch(
          params = params,
          uniforms = interactionUniforms,
          topology = currentPreparedRender.interactionTopology,
        )
      } else {
        null
      }

      val currentGraphicsContext = context.requireGraphicsContext()
      val scaledSize = params.coordinates.sampleSize.roundToIntSize()
      resources.graphicsContext = currentGraphicsContext
      if (layers.scaledSize != scaledSize) {
        layers.scaledSize = scaledSize
        resources.clearRimLayerMetadata()
        clearInteractionLayerMetadata()
      }
      layers.prepareBackdrop(
        rim = currentRenderEffects.rim != null,
        interactionLighting = currentPreparedRender.interactionTopology.hasLighting,
        graphicsContext = currentGraphicsContext,
      )
      if (currentRenderEffects.rim == null) {
        resources.clearRimLayerMetadata()
      }
      prepareInteractionRenderEffects(
        render = currentPreparedRender,
        patch = interactionPatch,
        params = params,
      )
      preparedRender = currentPreparedRender
      preparedParams = params
      preparedRenderEffects = currentRenderEffects
      preparedInteractionUniforms = interactionUniforms
      preparedInteractionPatch = interactionPatch

      if (with(resources) { recordRimIfNeeded(currentPreparedRender, currentRenderEffects) } == null) return null
      if (currentPreparedRender.interactionTopology.hasLighting) {
        val patch = interactionPatch ?: return null
        with(resources) {
          recordInteractionLighting(
            key = interactionLightingKey(params, patch),
            patch = patch,
          )
        } ?: return null
      }
      backdropOutputAvailable = true
      return currentRenderEffects.optical
    } finally {
      if (!backdropOutputAvailable) releaseRetainedResources()
    }
  }

  /** Interaction optics are uniforms of the fused effect, so only lighting has an effect to update. */
  private fun prepareInteractionRenderEffects(
    render: GlassPreparedRender,
    patch: GlassInteractionPatch?,
    params: GlassRenderParams,
  ) {
    if (patch == null) return
    if (render.interactionTopology.hasLighting) {
      resources.updateInteractionLightingEffect(
        layer = checkNotNull(layers.interactionLighting),
        key = resources.interactionLightingKey(params, patch),
        uniforms = patch.uniforms,
      )
    }
  }

  override fun DrawScope.draw(context: HazeEffectRuntimeDrawScope): Unit =
    trace(GlassTraceSection.RuntimeDraw) {
      val render = preparedRender ?: return
      val params = preparedParams ?: return
      val effects = preparedRenderEffects ?: return
      val interactionUniforms = preparedInteractionUniforms ?: return
      val interactionPatch = preparedInteractionPatch
      if (render.alpha <= 0f) {
        retainedOutputAvailable = false
        return
      }
      requireDrawableMaterialSize(params.coordinates.materialSize, ::clearRetainedOutput) ?: return
      var completed = false
      try {
        val previousInputs = lastSuccessfulStageInputs
        val currentInputs = resolveGlassStageInputs(
          previous = previousInputs,
          blur = render.blurKey,
          depth = params.depth,
          optical = render.opticalKey,
          opticalInteraction = interactionUniforms.takeIf { render.interactionTopology.hasOptics },
          detail = render.refractionDetailKey,
          rim = render.rimKey,
        )
        val sourceState = context.resolveGlassRuntimeSourceState(
          captureScale = params.coordinates.scaleFactor,
          backgroundColor = params.sourceBackgroundColor,
          previousSnapshot = lastSuccessfulSourceSnapshot,
          mergedBackground = params.mergedBackground,
          alignedCoordinates = params.coordinates.takeIf { it.pixelAligned },
        )
        if (
          !sourceState.hasDrawableSource && (
            lastSuccessfulSourceSnapshot?.backgroundColor != params.sourceBackgroundColor ||
              lastSuccessfulSourceSnapshot?.mergedBackground != params.mergedBackground
            )
        ) {
          clearRetainedOutput()
          return
        }
        val shouldRecordSource = sourceState.hasDrawableSource && (
          sourceState.snapshot == null ||
            sourceState.snapshot != lastSuccessfulSourceSnapshot ||
            !preparedSourceAvailable ||
            !retainedOutputAvailable
          )
        val source = requireRetainedStage(
          if (shouldRecordSource) {
            trace(GlassTraceSection.Source) {
              with(resources) { recordSource(context, params, retainedOutputAvailable) }
            }
          } else {
            resources.retainedSource(retainedOutputAvailable)
          },
          ::clearRetainedOutput,
        ) ?: return
        val invalidation = calculateRequiredStageInvalidation(
          previous = previousInputs,
          current = currentInputs,
          sourceChanged = shouldRecordSource,
          availability = preparedStageAvailability ?: stageAvailability(effects),
        )
        val baseInputsChanged = previousInputs == null || !previousInputs.hasSameBaseAs(currentInputs)
        val reuseRecording = !shouldRecordSource && retainedOutputAvailable && previousInputs != null && (
          !baseInputsChanged ||
            canReuseFusedRecording(previousInputs, currentInputs, render.layerBlurFactor, params.coordinates)
          )
        val completedOptical = requireRetainedStage(
          if (reuseRecording) {
            layers.optical?.takeUnless { it.isReleased }?.also { optical ->
              if (baseInputsChanged) optical.renderEffect = effects.optical.asComposeRenderEffect()
            }
          } else {
            trace(GlassTraceSection.Optical) {
              recordFusedOutput(
                source = source,
                params = params,
                renderEffect = effects.optical,
                layerBlurFactor = render.layerBlurFactor,
              )
            }
          },
          ::clearRetainedOutput,
        ) ?: return
        requireRetainedStage(
          if (invalidation.rim) {
            trace(GlassTraceSection.Rim) { with(resources) { recordRimIfNeeded(render, effects) } }
          } else {
            resources.retainedRim(effects)
          },
          ::clearRetainedOutput,
        ) ?: return
        if (interactionUniforms.hasLighting && interactionPatch != null) {
          requireRetainedStage(
            trace(GlassTraceSection.InteractionLighting) {
              with(resources) {
                recordInteractionLighting(
                  key = interactionLightingKey(params, interactionPatch),
                  patch = interactionPatch,
                )
              }
            },
            ::clearRetainedOutput,
          ) ?: return
        }
        if (render.alpha >= 1f) {
          trace(GlassTraceSection.Compose) {
            with(resources) { drawCompletedLayer(completedOptical, context, params, alpha = 1f) }
          }
        } else {
          val groupAlpha = requireRetainedStage(
            layers.groupAlpha.layer?.takeUnless { it.isReleased },
            ::clearRetainedOutput,
          ) ?: return
          val groupCompositeSize = requireRetainedStage(
            render.groupCompositeSize,
            ::clearRetainedOutput,
          ) ?: return
          trace(GlassTraceSection.GroupAlpha) {
            recordAndDrawGlassGroupAlpha(
              layer = groupAlpha,
              alpha = render.alpha,
              size = groupCompositeSize,
              outsetPx = effect.nodeClipOutsetPx(),
            ) {
              trace(GlassTraceSection.Compose) {
                with(resources) { drawCompletedLayer(completedOptical, context, params, alpha = 1f) }
              }
            }
          }
        }
        if (shouldRecordSource) {
          lastSuccessfulSourceSnapshot = sourceState.snapshot
        }
        lastSuccessfulStageInputs = currentInputs
        retainedOutputAvailable = true
        refreshPreparedAvailability(effects)
        completed = true
      } finally {
        if (!completed) {
          clearRetainedOutput()
        }
      }
    }

  override fun DrawScope.drawForeground(context: HazeEffectRuntimeDrawScope): Unit =
    trace(GlassTraceSection.Compose) {
      val render = preparedRender ?: return
      val params = preparedParams ?: return
      requireDrawableMaterialSize(params.coordinates.materialSize, ::clearRetainedOutput) ?: return
      if (!retainedOutputAvailable && !backdropOutputAvailable) return
      with(resources) {
        drawForegroundLayers(
          context = context,
          render = render,
          params = params,
          effects = preparedRenderEffects,
          interactionUniforms = preparedInteractionUniforms,
          interactionPatch = preparedInteractionPatch,
        )
      }
    }

  override fun canDrawRetainedOutput(): Boolean {
    val interactionLightingRequired = preparedInteractionPatch != null &&
      preparedInteractionUniforms?.hasLighting == true
    return retainedOutputAvailable && layers.hasOptical &&
      (!requiresGlassGroupAlpha(preparedRender?.alpha ?: 1f) || layers.groupAlpha.isAvailable) &&
      (!interactionLightingRequired || layers.hasInteractionLighting)
  }

  override fun releaseObsoleteInteractionOutput(topology: GlassInteractionTopology) {
    val context = resources.graphicsContext ?: return
    // Interaction optics run in the fused effect, so only lighting has a layer to release.
    if (!topology.hasLighting) {
      resources.releaseInteractionLighting(context)
      resources.clearInteractionLightingEffectCache()
    }
    clearPreparedRender()
  }

  private fun clearPreparedRender() {
    preparedRender = null
    preparedParams = null
    preparedRenderEffects = null
    preparedInteractionUniforms = null
    preparedInteractionPatch = null
    preparedStageAvailability = null
  }

  override fun invalidateRetainedOutput() {
    clearRetainedMetadata()
    resources.clearRimLayerMetadata()
    clearInteractionLayerMetadata()
    clearPreparedRender()
    preparedSourceAvailable = false
  }

  override fun clearRetainedOutput() {
    releaseRetainedResources(releaseShaderHandles = false)
  }

  private fun clearRetainedMetadata() {
    retainedOutputAvailable = false
    backdropOutputAvailable = false
    lastSuccessfulSourceSnapshot = null
    lastSuccessfulStageInputs = null
    fusedRecordCoordinates = null
    fusedRecordBlurred = null
  }

  private fun clearInteractionLayerMetadata() {
    resources.clearInteractionLightingLayerMetadata()
    resources.clearInteractionLightingEffectCache()
  }

  override fun release() {
    releaseRetainedResources(releaseShaderHandles = true)
  }

  override fun onTrimMemory(context: HazeEffectLifecycleScope, level: TrimMemoryLevel) {
    if (shouldReleaseRetainedGlass(level)) {
      releaseRetainedResources(resources.graphicsContext ?: context.requireGraphicsContext())
      context.invalidateDraw()
    }
  }

  private fun releaseRetainedResources(
    releaseContext: GraphicsContext? = resources.graphicsContext,
    releaseShaderHandles: Boolean = true,
  ) {
    resources.release(releaseContext, releaseShaderHandles)
    fusedEffectKey = null
    fusedEffect = null
    if (releaseShaderHandles) {
      refractionDetailShader = null
      fusedShader = null
      fusedInputKey = null
      fusedDepthInputShaders = null
    }
    clearPreparedRender()
    preparedSourceAvailable = false
    clearRetainedMetadata()
  }

  private fun refreshPreparedAvailability(effects: GlassRenderEffects) {
    preparedSourceAvailable = layers.hasSource
    preparedStageAvailability = stageAvailability(effects)
  }

  /** The fused effect has no blur, depth or detail stage, so only the optical and rim layers can be missing. */
  private fun stageAvailability(effects: GlassRenderEffects): GlassStageAvailability = GlassStageAvailability(
    blur = true,
    depth = true,
    optical = layers.hasOptical,
    detail = true,
    rim = effects.rim == null || layers.hasRim,
  )

  private fun DrawScope.recordFusedOutput(
    source: GraphicsLayer,
    params: GlassRenderParams,
    renderEffect: PlatformRenderEffect,
    layerBlurFactor: Float,
  ): GraphicsLayer? {
    val layer = layers.optical?.takeUnless { it.isReleased } ?: return null
    source.alpha = 1f
    source.blendMode = BlendMode.SrcOver
    layer.alpha = 1f
    layer.blendMode = BlendMode.SrcOver
    layer.compositingStrategy = CompositingStrategy.Auto
    layer.renderEffect = renderEffect.asComposeRenderEffect()
    var blurred: GraphicsLayer? = null
    if (layerBlurFactor > 0f) {
      blurred = layers.blurred?.takeUnless { it.isReleased } ?: return null
      recordLayerBlurDepthInput(
        layer = layer,
        source = source,
        blurred = blurred,
        params = params,
        factor = layerBlurFactor,
      )
    } else {
      recordGlassLayer(layer, params.coordinates.sampleSize.roundToIntSize()) {
        drawLayer(source)
      }
    }
    opticalRecordCount++
    fusedRecordLayerBlurFactor = layerBlurFactor
    fusedRecordCoordinates = params.coordinates
    fusedRecordBlurred = blurred
    return layer
  }

  /**
   * Whether a change of [current] from [previous] alters only the fused effect, so the last fused
   * record stays valid and the optical layer needs only its new effect. HWUI then applies that
   * effect to the retained layers without re-rendering them, which a re-record would force (#1918).
   *
   * The record draws the source, the depth and, through [layerBlurFactor], the reduced blurred copy
   * at [coordinates], so each of those must match what it last drew.
   */
  private fun canReuseFusedRecording(
    previous: GlassStageInputs,
    current: GlassStageInputs,
    layerBlurFactor: Float,
    coordinates: GlassCoordinates,
  ): Boolean = previous.blur == current.blur &&
    previous.depth.compareTo(current.depth) == 0 &&
    previous.detail == current.detail &&
    fusedRecordLayerBlurFactor.compareTo(layerBlurFactor) == 0 &&
    fusedRecordCoordinates == coordinates &&
    (layerBlurFactor <= 0f || fusedRecordBlurred.let { it != null && it === layers.blurred && !it.isReleased })

  private fun getFusedRenderEffects(
    render: GlassPreparedRender,
    backdrop: Boolean = false,
  ): GlassRenderEffects {
    // updateUniforms and updateInputs each return a new effect that snapshots the uniforms and
    // inputs given so far, copied from the shared compiled shader. The previous effect is not
    // updated, so every effect mutated here must be reassigned before its retained layer is
    // recorded; never update uniforms on a path that presents retained output as-is.
    if (resources.updateStageShaderVariant(render) != GlassStageShaderVariantChange.Unchanged) {
      refractionDetailShader = null
    }
    resources.updateRimEffect(render.rimKey)
    val backdropBackground = render.params.sourceBackgroundColor.takeIf {
      backdrop && it.alpha > 0f
    }
    val backdropMergedBackground = render.params.mergedBackground.takeIf { backdrop }
    val interaction = render.interactionUniforms.takeIf { render.interactionTopology.hasOptics }
    // A layer blur draws the blur and depth mix as the optical layer's content: the effect has neither.
    val layerBlur = !backdrop && render.layerBlurFactor > 0f
    val blurKey = render.blurKey.takeUnless { layerBlur }
    val depth = if (layerBlur) 0f else render.params.depth
    val currentFusedKey = fusedEffectKey
    // Compare the components first, so an unchanged frame does not build a key to throw away.
    val fusedKeyChanged = currentFusedKey == null || fusedEffect == null || !currentFusedKey.matches(
      blur = blurKey,
      depth = depth,
      optical = render.opticalKey,
      detail = render.refractionDetailKey,
      interaction = interaction,
      backdropBackground = backdropBackground,
      backdropMergedBackground = backdropMergedBackground,
    )
    if (fusedKeyChanged) {
      val nextFusedEffectKey = GlassFusedEffectKey(
        blur = blurKey,
        depth = depth,
        optical = render.opticalKey,
        detail = render.refractionDetailKey,
        interaction = interaction,
        backdropBackground = backdropBackground,
        backdropMergedBackground = backdropMergedBackground,
      )
      fusedEffect = nextFusedEffectKey.let { key ->
        val nextInputKey = key.depthInputKey(interactionOptics = render.interactionTopology.hasOptics, cornerShader = resources.stageShadersCornerShader)
        val previousInputKey = fusedInputKey
        val inputChanged = previousInputKey != nextInputKey
        val topologyChanged = previousInputKey == null ||
          previousInputKey.interactionOptics != nextInputKey.interactionOptics ||
          previousInputKey.sharpDetail != nextInputKey.sharpDetail ||
          previousInputKey.merged != nextInputKey.merged ||
          previousInputKey.cornerShader != nextInputKey.cornerShader ||
          previousInputKey.coverageOutset != nextInputKey.coverageOutset ||
          previousInputKey.circularOptics != nextInputKey.circularOptics
        // The sharp, background-composited window pixels. The optical chain consumes it through the
        // depth input and the detail shader directly, so both see the same pixels.
        val backdropInput = if (inputChanged) {
          val sampleSize = key.optical.coordinates.sampleSize
          val backdropBackgroundShader = key.backdropMergedBackground?.let { field ->
            resources.mergedBackgroundShader(key.optical.coordinates.materialOrigin, field)
          } ?: key.backdropBackground?.let { color ->
            (Brush.linearGradient(listOf(color, color)) as ShaderBrush).createShader(sampleSize)
          }
          backdropBackgroundShader?.let(::createGlassBackdropInputRenderEffect)
        } else {
          null
        }
        val nextInput = if (inputChanged) {
          updateFusedDepthInputRenderEffect(
            blur = key.blur,
            depth = key.depth,
            sampleSize = key.optical.coordinates.sampleSize,
            input = backdropInput,
          )
        } else {
          null
        }
        val recreatedShader = fusedShader == null || topologyChanged
        if (recreatedShader) {
          fusedShader = resources.traceCreateRenderEffect {
            createFusedGlassRenderEffect(
              input = nextInput,
              interactionOptics = nextInputKey.interactionOptics,
              sharpDetail = nextInputKey.sharpDetail,
              merged = nextInputKey.merged,
              cornerShader = nextInputKey.cornerShader,
              coverageOutset = nextInputKey.coverageOutset,
              circularOptics = nextInputKey.circularOptics,
            )
          }
          refractionDetailShader = null
        }
        val shader = checkNotNull(fusedShader)
        val updateUniforms: RuntimeShaderUniformProvider.() -> Unit = {
          setFusedUniforms(key.optical, key.detail, key.interaction, nextInputKey.circularOptics, mergedFieldScratch)
        }
        val optical = if (inputChanged && !recreatedShader) {
          shader.updateInputs(
            inputs = arrayOf(nextInput),
            uniforms = updateUniforms,
          )
        } else {
          shader.updateUniforms(updateUniforms)
        }
        fusedInputKey = nextInputKey
        val detailKey = key.detail ?: return@let optical
        // A new detail shader needs `backdropInput` here: it is only created when the fused shader
        // is recreated, the merge or sharp-detail topology changes, or retained shaders were
        // released, and each of those either clears `fusedInputKey` or changes one of its topology
        // fields, so `inputChanged` is true.
        val existingDetailShader = refractionDetailShader
        val detailShader = existingDetailShader ?: resources.traceCreateRenderEffect {
          createRefractionDetailRenderEffect(
            interactive = nextInputKey.interactionOptics,
            coverageOnly = false,
            merged = nextInputKey.merged,
            cornerShader = nextInputKey.cornerShader,
            coverageOutset = nextInputKey.coverageOutset,
            input = backdropInput,
            circularOptics = nextInputKey.circularOptics,
          )
        }.also {
          refractionDetailShader = it
        }
        val updateDetailUniforms: RuntimeShaderUniformProvider.() -> Unit = {
          setRefractionDetailStageUniforms(detailKey, key.interaction, mergedFieldScratch, nextInputKey.circularOptics)
        }
        val detail = if (existingDetailShader != null && inputChanged) {
          detailShader.updateInputs(inputs = arrayOf(backdropInput), uniforms = updateDetailUniforms)
        } else {
          detailShader.updateUniforms(updateDetailUniforms)
        }
        wrapRuntimeShaderConstruction {
          createBlendRenderEffect(
            blendMode = BlendMode.Plus,
            background = optical,
            foreground = detail,
          )
        }
      }
      fusedEffectKey = nextFusedEffectKey
    }
    val currentFusedEffect = checkNotNull(fusedEffect)
    return GlassRenderEffects(
      blur = null,
      optical = currentFusedEffect,
      refractionDetail = null,
      rim = resources.rimEffect,
    )
  }

  private fun updateFusedDepthInputRenderEffect(
    blur: GlassBlurEffectKey?,
    depth: Float,
    sampleSize: Size,
    input: PlatformRenderEffect?,
  ): PlatformRenderEffect? {
    if (depth <= 0.0001f) return input
    val plan = blur?.plan?.takeUnless { it.isIdentity } ?: return input
    if (plan.usesNativeWideBlur) {
      return createGlassDepthInputRenderEffect(
        sharp = input,
        blur = wrapRuntimeShaderConstruction {
          createBlurRenderEffect(
            radiusX = plan.effectiveRadiusPx,
            radiusY = plan.effectiveRadiusPx,
            tileMode = TileMode.Clamp,
            input = input,
          )
        },
        depth = depth,
      )
    }
    val progressive = blur.progressive != null
    val clampToMaterial = blur.tapBounds != null
    val shaders = fusedDepthInputShaders
      ?.takeIf { it.progressive == progressive && it.clampToMaterial == clampToMaterial }
      ?: FusedDepthInputShaders(
        progressive = progressive,
        clampToMaterial = clampToMaterial,
        horizontal = resources.traceCreateRenderEffect {
          createGlassBlurRenderEffectWithInput(
            horizontal = true,
            progressive = progressive,
            input = null,
            clampToMaterial = clampToMaterial,
          )
        },
        vertical = resources.traceCreateRenderEffect {
          createGlassBlurRenderEffectWithInput(
            horizontal = false,
            progressive = progressive,
            input = null,
            clampToMaterial = clampToMaterial,
          )
        },
      ).also { fusedDepthInputShaders = it }
    val progressiveMask = blur.progressive?.toShader(blur.maskSize)
    val horizontal = shaders.horizontal.updateInputs(inputs = arrayOf(input)) {
      setGlassBlurUniforms(blur, plan.horizontalKernel, sampleSize.width, sampleSize.height, progressiveMask)
    }
    val vertical = shaders.vertical.updateInputs(inputs = arrayOf(horizontal)) {
      setGlassBlurUniforms(blur, plan.verticalKernel, sampleSize.width, sampleSize.height, progressiveMask)
    }
    return createGlassDepthInputRenderEffect(
      sharp = input,
      blur = vertical,
      depth = depth,
    )
  }

  private fun createGlassBackdropInputRenderEffect(backgroundShader: Shader): PlatformRenderEffect {
    val background = createShaderRenderEffect(
      backgroundShader,
    )
    return createBlendRenderEffect(
      blendMode = BlendMode.SrcOver,
      background = background,
      foreground = createOffsetRenderEffect(0f, 0f),
    )
  }
}

private class FusedDepthInputShaders(
  val progressive: Boolean,
  val clampToMaterial: Boolean,
  val horizontal: MutableRuntimeShaderRenderEffect,
  val vertical: MutableRuntimeShaderRenderEffect,
)

/**
 * Records the depth input of a [GlassPreparedRender.layerBlurFactor] render as [layer]'s content: the
 * sharp source at `1 - depth`, plus a copy of it reduced by [factor], blurred at the target sigma,
 * scaled back up and added at `depth`. That sum is the platform depth mix, translucent sources too.
 */
private fun DrawScope.recordLayerBlurDepthInput(
  layer: GraphicsLayer,
  source: GraphicsLayer,
  blurred: GraphicsLayer,
  params: GlassRenderParams,
  factor: Float,
) {
  val sampleSize = params.coordinates.sampleSize.roundToIntSize()
  val reduced = sampleSize.reducedForLayerBlur(factor)
  val radius = SemanticBlurKernel.sigmaToRadius(params.layerBlurSigmaPx)
  val effect = BlurEffect(radius, radius, TileMode.Clamp)
  // An equal effect leaves the layer's platform effect in place.
  if (blurred.renderEffect != effect) blurred.renderEffect = effect
  blurred.alpha = params.depth
  blurred.blendMode = BlendMode.Plus
  // Per-axis scales fill the whole rounded-up reduced layer, so its clamped edges repeat content.
  val scaleX = reduced.width / sampleSize.width.toFloat()
  val scaleY = reduced.height / sampleSize.height.toFloat()
  recordGlassLayer(blurred, reduced) {
    scale(scaleX, scaleY, pivot = Offset.Zero) { drawLayer(source) }
  }
  recordGlassLayer(layer, sampleSize) {
    if (params.depth < 0.9999f) {
      drawLayer(source)
      // The fused effect renders this layer into its own empty target, so this scales just the
      // source, without the offscreen pass or per-draw alpha a translucent source layer would need.
      drawRect(Color.Black.copy(alpha = 1f - params.depth), blendMode = BlendMode.DstIn)
    }
    scale(1f / scaleX, 1f / scaleY, pivot = Offset.Zero) { drawLayer(blurred) }
  }
}
