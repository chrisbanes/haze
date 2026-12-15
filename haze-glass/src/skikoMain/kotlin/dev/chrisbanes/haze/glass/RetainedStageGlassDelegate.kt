// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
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
import dev.chrisbanes.haze.createBlurRenderEffect
import dev.chrisbanes.haze.createMutableRuntimeShaderRenderEffect
import dev.chrisbanes.haze.createRuntimeEffect
import dev.chrisbanes.haze.trace
import dev.chrisbanes.haze.translate
import dev.chrisbanes.haze.wrapRuntimeShaderConstruction

internal actual fun createRuntimeShaderGlassDelegate(
  effect: GlassRuntimeEffect,
  runtimeEffectFactory: GlassRuntimeEffectFactory,
): RuntimeShaderGlassDelegate = RetainedStageGlassDelegate(effect, runtimeEffectFactory)

/**
 * Renders Glass where a single fused effect is unavailable: each stage (source, blur, depth mix,
 * optics, refraction detail, rim and the interaction patch) is recorded into its own retained
 * layer, and only the stages an update invalidates record again.
 */
@OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)
internal class RetainedStageGlassDelegate(
  private val effect: GlassRuntimeEffect,
  private val runtimeEffectFactory: GlassRuntimeEffectFactory = PlatformGlassRuntimeEffectFactory,
) : RuntimeShaderGlassDelegate {
  override val runtimeEffectFactoryForTest: GlassRuntimeEffectFactory
    get() = runtimeEffectFactory

  private val resources = GlassRuntimeShaderResources(effect, runtimeEffectFactory)
  internal val layers: GlassLayers get() = resources.layers
  private val mergedFieldScratch: MergedFieldUniformScratch get() = resources.mergedFieldScratch

  private var blurKey: GlassBlurEffectKey? = null
  private var blurEffects: GlassBlurRenderEffects? = null
  internal var blurHorizontalShader: MutableRuntimeShaderRenderEffect? = null
    private set
  internal var blurVerticalShader: MutableRuntimeShaderRenderEffect? = null
    private set
  internal var progressiveBlurHorizontalShader: MutableRuntimeShaderRenderEffect? = null
    private set
  internal var progressiveBlurVerticalShader: MutableRuntimeShaderRenderEffect? = null

  /** Whether the cached blur shaders above clamp their taps to the material (#1775). */
  private var blurShadersClampToMaterial = false
  private var opticalKey: GlassOpticalEffectKey? = null
  internal var opticalShader: MutableRuntimeShaderRenderEffect? = null
    private set
  internal var opticalEffect: PlatformRenderEffect? = null
    private set
  private var refractionDetailKey: GlassRefractionDetailEffectKey? = null
  internal var refractionDetailShader: MutableRuntimeShaderRenderEffect? = null
    private set
  private var refractionDetailEffect: PlatformRenderEffect? = null
  private var refractionDetailCoverageShader: MutableRuntimeShaderRenderEffect? = null
  private var refractionDetailCoverageEffect: PlatformRenderEffect? = null
  internal val rimShader: MutableRuntimeShaderRenderEffect? get() = resources.rimShader
  internal val rimBrushProvider: GlassRimBrushProvider? get() = resources.rimBrushProvider
  internal val interactionOptical = resources.interactionSlot<GlassOpticalEffectKey> {
    GLASS_INTERACTION_OPTICAL_EFFECT[resources.stageShadersCornerShader, resources.stageShadersCoverageOutset]
  }
  internal val interactionDetail = resources.interactionSlot<GlassRefractionDetailEffectKey> {
    GLASS_INTERACTION_REFRACTION_DETAIL_EFFECT[resources.stageShadersCornerShader, resources.stageShadersCoverageOutset]
  }
  internal val interactionDetailCoverage = resources.interactionSlot<GlassRefractionDetailEffectKey> {
    GLASS_INTERACTION_REFRACTION_DETAIL_COVERAGE_EFFECT[resources.stageShadersCornerShader, resources.stageShadersCoverageOutset]
  }
  internal val interactionLighting: InteractionEffectSlot<GlassInteractionLightingKey>
    get() = resources.interactionLighting
  internal var interactionOutputEffect: MutableRuntimeShaderRenderEffect? = null
    private set
  private var interactionOutputInput: PlatformRenderEffect? = null
  private var interactionOutputUniforms: GlassInteractionUniforms? = null
  private var interactionOutputFeatherWidth: Float = Float.NaN
  private var interactionOutputComposeEffect: RenderEffect? = null
  internal val recordedRefractionDetailCoverage = RecordedCoverageLayer()
  internal val recordedInteractionOptical = RecordedInteractionLayer<GlassOpticalEffectKey>()
  internal val recordedInteractionDetail = RecordedInteractionLayer<GlassRefractionDetailEffectKey>()
  internal val recordedInteractionDetailCoverage = RecordedCoverageLayer()
  private var recordedInteractionCompositeLayer: GraphicsLayer? = null
  private var recordedInteractionCompositeOptical: GraphicsLayer? = null
  private var recordedInteractionCompositeDetail: GraphicsLayer? = null
  private var recordedInteractionCompositeCoverage: GraphicsLayer? = null
  private var recordedInteractionCompositeSize: IntSize? = null
  private var recordedInteractionCompositeOpticalRecordCount: Int = -1
  private var recordedInteractionCompositeDetailRecordCount: Int = -1
  private var preparedRender: GlassPreparedRender? = null
  private var preparedParams: GlassRenderParams? = null
  internal val preparedParamsForTest get() = preparedParams
  private var preparedRenderEffects: GlassRenderEffects? = null
  private var preparedInteractionUniforms: GlassInteractionUniforms? = null
  private var preparedInteractionPatch: GlassInteractionPatch? = null
  internal val preparedInteractionPatchForTest get() = preparedInteractionPatch
  private var preparedSourceAvailable: Boolean = false
  private var preparedStageAvailability: GlassStageAvailability? = null
  private var retainedOutputAvailable: Boolean = false
  internal var lastSuccessfulSourceSnapshot: GlassRuntimeSourceSnapshot? = null
    private set
  internal var lastSuccessfulStageInputs: GlassStageInputs? = null
    private set
  internal val sourceRecordCount: Int get() = resources.sourceRecordCount
  internal var blurRecordCount: Int = 0
    private set
  internal var depthRecordCount: Int = 0
    private set
  internal var opticalRecordCount: Int = 0
    private set
  internal var detailRecordCount: Int = 0
    private set
  internal var refractionDetailCoverageRecordCount: Int = 0
    private set
  internal val rimRecordCount: Int get() = resources.rimRecordCount
  internal val interactionLightingRecordCount: Int get() = resources.interactionLightingRecordCount
  internal var interactionOpticalRecordCount: Int = 0
    private set
  internal var interactionDetailRecordCount: Int = 0
    private set
  internal var interactionDetailCoverageRecordCount: Int = 0
    private set
  internal var interactionCompositeRecordCount: Int = 0
    private set
  internal val stageRecordCounts: GlassStageRecordCounts
    get() = GlassStageRecordCounts(
      source = sourceRecordCount,
      blur = blurRecordCount,
      depth = depthRecordCount,
      optical = opticalRecordCount,
      detail = detailRecordCount,
      rim = rimRecordCount,
    )

  override fun DrawScope.prepareDraw(context: HazeEffectRuntimeDrawScope) {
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
      getRenderEffects(currentPreparedRender)
    }
    val interactionPatch = resolveGlassInteractionPatch(
      params = params,
      uniforms = interactionUniforms,
      topology = currentPreparedRender.interactionTopology,
    )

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

      refreshPreparedAvailability(params, currentRenderEffects)

      val blurRequired = shouldBlur(params, currentRenderEffects)
      val depthMixRequired = shouldDepthMix(params, currentRenderEffects)
      val refractionDetailRequired = currentRenderEffects.refractionDetail != null
      val rimRequired = currentRenderEffects.rim != null
      val interactionOpticsRequired = currentPreparedRender.interactionTopology.hasOptics
      val interactionDetailRequired = interactionOpticsRequired && refractionDetailRequired
      val interactionLightingRequired = currentPreparedRender.interactionTopology.hasLighting

      // Drop stages which are no longer part of the graph before allocating their replacements.
      // This keeps topology transitions from temporarily retaining both complete graphs.
      if (blurRequired) {
        val blurEffects = checkNotNull(currentRenderEffects.blur)
        if (blurEffects.native != null) {
          layers.releaseBlurIntermediates(currentGraphicsContext)
        }
      } else {
        layers.releaseBlurred(currentGraphicsContext)
      }
      if (!depthMixRequired) {
        layers.releaseDepthMixed(currentGraphicsContext)
      }
      if (!refractionDetailRequired) {
        layers.releaseRefractionDetail(currentGraphicsContext)
        recordedRefractionDetailCoverage.clear()
      }
      if (!rimRequired) {
        layers.releaseRim(currentGraphicsContext)
        resources.clearRimLayerMetadata()
      }
      releaseObsoleteInteractionLayers(
        opticsRequired = interactionOpticsRequired,
        detailRequired = interactionDetailRequired,
        lightingRequired = interactionLightingRequired,
        graphicsContext = currentGraphicsContext,
      )
      layers.groupAlpha.prepare(
        required = currentPreparedRender.groupCompositeSize != null,
        graphicsContext = currentGraphicsContext,
      )

      layers.ensureSource(currentGraphicsContext)
      if (blurRequired) {
        val blurEffects = checkNotNull(currentRenderEffects.blur)
        if (blurEffects.native == null) {
          layers.ensureBlurHorizontal(currentGraphicsContext)
        }
        layers.ensureBlurred(currentGraphicsContext)
      }
      if (depthMixRequired) {
        layers.ensureDepthMixed(currentGraphicsContext)
      }
      layers.ensureOptical(currentGraphicsContext)
      if (refractionDetailRequired) {
        layers.ensureRefractionDetail(currentGraphicsContext)
        layers.ensureRefractionDetailCoverage(currentGraphicsContext)
        layers.ensureRefractionComposite(currentGraphicsContext)
      }
      if (rimRequired) {
        layers.ensureRim(currentGraphicsContext)
      }
      resources.preparePresentedRim(currentPreparedRender, rimRequired, currentGraphicsContext)
      layers.prepareInteraction(
        optics = interactionOpticsRequired,
        detail = interactionDetailRequired,
        lighting = interactionLightingRequired,
        graphicsContext = currentGraphicsContext,
      )
    }
    prepareInteractionRenderEffects(
      render = currentPreparedRender,
      effects = currentRenderEffects,
      patch = interactionPatch,
      params = params,
    )
    preparedRender = currentPreparedRender
    preparedParams = params
    preparedRenderEffects = currentRenderEffects
    preparedInteractionUniforms = interactionUniforms
    preparedInteractionPatch = interactionPatch
  }

  override val usesRuntimeShader: Boolean get() = true

  override fun DrawScope.prepareBackdrop(
    context: HazeEffectRuntimeDrawScope,
  ): PlatformRenderEffect? {
    // Backdrop composition needs the fused effect, which this platform cannot build.
    releaseRetainedResources()
    return null
  }

  private fun prepareInteractionRenderEffects(
    render: GlassPreparedRender,
    effects: GlassRenderEffects,
    patch: GlassInteractionPatch?,
    params: GlassRenderParams,
  ) {
    if (patch == null) return
    if (render.interactionTopology.hasOptics) {
      val opticalLayer = checkNotNull(layers.interactionOptical)
      updateInteractionOpticalEffect(
        opticalLayer,
        render.opticalKey.copy(coordinates = patch.coordinates),
        patch.uniforms,
        outputTargetsLayer = effects.refractionDetail == null,
      )
      val detail = effects.refractionDetail
      val outputLayer = if (detail != null) {
        val localDetailKey = detail.key.localTo(patch.coordinates)
        updateInteractionDetailEffect(
          checkNotNull(layers.interactionRefractionDetail),
          localDetailKey,
          patch.uniforms,
        )
        updateInteractionDetailCoverageEffect(
          checkNotNull(layers.interactionRefractionDetailCoverage),
          localDetailKey,
          patch.uniforms,
        )
        checkNotNull(layers.interactionRefractionComposite)
      } else {
        opticalLayer
      }
      updateInteractionOutputEffect(
        layer = outputLayer,
        input = if (detail == null) checkNotNull(interactionOptical.platformEffect) else null,
        patch = patch,
        featherWidth = calculateGlassInteractionOutputFeatherWidth(
          radiusPx = patch.uniforms.radiusPx,
          sampleStepPx = params.sampleStepPx,
        ),
      )
    }
    if (render.interactionTopology.hasLighting) {
      resources.updateInteractionLightingEffect(
        layer = checkNotNull(layers.interactionLighting),
        key = resources.interactionLightingKey(params, patch),
        uniforms = patch.uniforms,
      )
    }
  }

  private fun releaseObsoleteInteractionLayers(
    opticsRequired: Boolean,
    detailRequired: Boolean,
    lightingRequired: Boolean,
    graphicsContext: androidx.compose.ui.graphics.GraphicsContext,
  ) {
    if (!opticsRequired) {
      layers.releaseInteractionOptical(graphicsContext)
      clearInteractionOpticalLayerMetadata()
    }
    if (!detailRequired) {
      layers.releaseInteractionRefractionDetail(graphicsContext)
      clearInteractionRefractionLayerMetadata()
    }
    if (!lightingRequired) {
      resources.releaseInteractionLighting(graphicsContext)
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
          blur = render.blurKey?.takeIf { shouldBlur(params, effects) },
          depth = params.depth,
          optical = render.opticalKey,
          opticalInteraction = null,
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
          availability = preparedStageAvailability ?: stageAvailability(params, effects),
        )
        val blurred = requireRetainedStage(
          if (invalidation.blur) {
            trace(GlassTraceSection.Blur) {
              recordBlurredIfNeeded(source, params, effects)
            }
          } else {
            retainedBlurInput(source, params, effects)
          },
          ::clearRetainedOutput,
        ) ?: return
        val depthInput = requireRetainedStage(
          if (invalidation.depth) {
            trace(GlassTraceSection.Depth) {
              recordDepthInput(source, blurred, params.depth)
            }
          } else {
            retainedDepthInput(source, blurred, params.depth)
          },
          ::clearRetainedOutput,
        ) ?: return
        val optical = requireRetainedStage(
          if (invalidation.optical) {
            trace(GlassTraceSection.Optical) {
              recordOptical(
                input = depthInput,
                params = params,
                effects = effects,
              )
            }
          } else {
            layers.optical
          },
          ::clearRetainedOutput,
        ) ?: return
        val refractionDetail = effects.refractionDetail?.let { detail ->
          requireRetainedStage(
            if (invalidation.detail) {
              trace(GlassTraceSection.Detail) {
                recordRefractionDetail(source, params, detail)
              }
            } else {
              layers.refractionDetail?.takeUnless { layer -> layer.isReleased }
            },
            ::clearRetainedOutput,
          ) ?: return
        }
        val refractionDetailCoverage = effects.refractionDetail?.let { detail ->
          requireRetainedStage(
            trace(GlassTraceSection.Detail) {
              recordRefractionDetailCoverage(params, detail)
            },
            ::clearRetainedOutput,
          ) ?: return
        }
        val completedOptical = if (
          refractionDetail != null && refractionDetailCoverage != null
        ) {
          requireRetainedStage(
            if (invalidation.optical || invalidation.detail) {
              trace(GlassTraceSection.Optical) {
                recordRefractionComposite(
                  optical = optical,
                  detail = refractionDetail,
                  coverage = refractionDetailCoverage,
                  params = params,
                )
              }
            } else {
              layers.refractionComposite?.takeUnless { layer -> layer.isReleased }
            },
            ::clearRetainedOutput,
          ) ?: return
        } else {
          optical
        }
        requireRetainedStage(
          if (invalidation.rim) {
            trace(GlassTraceSection.Rim) { with(resources) { recordRimIfNeeded(render, effects) } }
          } else {
            resources.retainedRim(effects)
          },
          ::clearRetainedOutput,
        ) ?: return
        val interactionOpticalLayer = if (
          interactionUniforms.hasOptics && interactionPatch != null
        ) {
          requireRetainedStage(
            trace(GlassTraceSection.InteractionOptical) {
              recordInteractionOptical(
                input = depthInput,
                key = render.opticalKey,
                patch = interactionPatch,
                inputContentChanged = invalidation.depth,
                outputTargetsLayer = effects.refractionDetail == null,
              )
            },
            ::clearRetainedOutput,
          ) ?: return
        } else {
          null
        }
        val interactionRefractionDetail = if (
          interactionUniforms.hasOptics &&
          effects.refractionDetail != null &&
          interactionPatch != null
        ) {
          requireRetainedStage(
            trace(GlassTraceSection.InteractionDetail) {
              recordInteractionRefractionDetail(
                input = source,
                key = effects.refractionDetail.key,
                patch = interactionPatch,
                inputContentChanged = shouldRecordSource,
              )
            },
            ::clearRetainedOutput,
          ) ?: return
        } else {
          null
        }
        val interactionRefractionDetailCoverage = if (
          interactionUniforms.hasOptics &&
          effects.refractionDetail != null &&
          interactionPatch != null
        ) {
          requireRetainedStage(
            trace(GlassTraceSection.InteractionDetail) {
              recordInteractionRefractionDetailCoverage(
                key = effects.refractionDetail.key,
                patch = interactionPatch,
              )
            },
            ::clearRetainedOutput,
          ) ?: return
        } else {
          null
        }
        val completedInteractionOutput = if (
          interactionOpticalLayer != null &&
          interactionRefractionDetail != null &&
          interactionRefractionDetailCoverage != null &&
          interactionPatch != null
        ) {
          requireRetainedStage(
            trace(GlassTraceSection.InteractionDetail) {
              recordInteractionRefractionComposite(
                optical = interactionOpticalLayer,
                detail = interactionRefractionDetail,
                coverage = interactionRefractionDetailCoverage,
                patch = interactionPatch,
              )
            },
            ::clearRetainedOutput,
          ) ?: return
        } else {
          interactionOpticalLayer
        }
        if (completedInteractionOutput != null && interactionPatch != null) {
          updateInteractionOutputEffect(
            layer = completedInteractionOutput,
            input = if (completedInteractionOutput === interactionOpticalLayer) {
              checkNotNull(interactionOptical.platformEffect)
            } else {
              null
            },
            patch = interactionPatch,
            featherWidth = calculateGlassInteractionOutputFeatherWidth(
              radiusPx = interactionPatch.uniforms.radiusPx,
              sampleStepPx = params.sampleStepPx,
            ),
          )
        }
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
        if (render.alpha >= 1f && completedInteractionOutput == null) {
          trace(GlassTraceSection.Compose) {
            drawCompletedOutput(
              optical = completedOptical,
              interactionOutput = completedInteractionOutput,
              interactionPatch = interactionPatch,
              context = context,
              params = params,
            )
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
                drawCompletedOutput(
                  optical = completedOptical,
                  interactionOutput = completedInteractionOutput,
                  interactionPatch = interactionPatch,
                  context = context,
                  params = params,
                )
              }
            }
          }
        }
        if (shouldRecordSource) {
          lastSuccessfulSourceSnapshot = sourceState.snapshot
        }
        lastSuccessfulStageInputs = currentInputs
        retainedOutputAvailable = true
        refreshPreparedAvailability(params, effects)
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
      if (!retainedOutputAvailable) return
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
    val detailRequired = preparedRenderEffects?.refractionDetail != null ||
      preparedRenderEffects == null && lastSuccessfulStageInputs?.detail != null
    val interactionUniforms = preparedInteractionUniforms
    val interactionPatchAvailable = preparedInteractionPatch != null
    val interactionOpticsRequired = interactionPatchAvailable &&
      interactionUniforms?.hasOptics == true
    val interactionDetailRequired = interactionOpticsRequired && detailRequired
    val interactionLightingRequired = interactionPatchAvailable &&
      interactionUniforms?.hasLighting == true
    return retainedOutputAvailable && layers.hasOptical &&
      (
        !(requiresGlassGroupAlpha(preparedRender?.alpha ?: 1f) || interactionOpticsRequired) ||
          layers.groupAlpha.isAvailable
        ) &&
      (
        !detailRequired || layers.hasRefractionDetail &&
          layers.hasRefractionDetailCoverage &&
          layers.hasRefractionComposite
        ) &&
      (!interactionOpticsRequired || layers.hasInteractionOptical) &&
      (
        !interactionDetailRequired || layers.hasInteractionRefractionDetail &&
          layers.hasInteractionRefractionDetailCoverage &&
          layers.hasInteractionRefractionComposite
        ) &&
      (!interactionLightingRequired || layers.hasInteractionLighting)
  }

  override fun releaseObsoleteInteractionOutput(topology: GlassInteractionTopology) {
    val context = resources.graphicsContext ?: return
    val opticsRequired = topology.hasOptics
    val detailRequired = opticsRequired && lastSuccessfulStageInputs?.detail != null
    // A composite recorded with interaction optics still references the outgoing patch.
    if (!opticsRequired && layers.interactionOptical != null) {
      layers.groupAlpha.release(context)
    }
    releaseObsoleteInteractionLayers(
      opticsRequired = opticsRequired,
      detailRequired = detailRequired,
      lightingRequired = topology.hasLighting,
      graphicsContext = context,
    )
    if (!opticsRequired) clearInteractionOpticalEffectCache()
    if (!detailRequired) clearInteractionDetailEffectCache()
    if (!topology.hasLighting) resources.clearInteractionLightingEffectCache()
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
    lastSuccessfulSourceSnapshot = null
    lastSuccessfulStageInputs = null
    recordedRefractionDetailCoverage.clear()
  }

  private fun clearInteractionLayerMetadata() {
    clearStageInteractionMetadata()
    resources.clearInteractionLightingLayerMetadata()
    resources.clearInteractionLightingEffectCache()
  }

  /** Clears the interaction optics and detail state this delegate records, but not lighting. */
  private fun clearStageInteractionMetadata() {
    clearInteractionOpticalLayerMetadata()
    clearInteractionRefractionLayerMetadata()
    clearInteractionOpticalEffectCache()
    clearInteractionDetailEffectCache()
  }

  private fun clearInteractionOpticalEffectCache() {
    interactionOptical.clear()
    // Its shader still holds the previous optical input, which the detail path never replaces.
    clearInteractionOutputEffectCache()
  }

  private fun clearInteractionOutputEffectCache() {
    interactionOutputEffect = null
    interactionOutputInput = null
    interactionOutputUniforms = null
    interactionOutputFeatherWidth = Float.NaN
    interactionOutputComposeEffect = null
  }

  private fun clearInteractionDetailEffectCache() {
    interactionDetail.clear()
    interactionDetailCoverage.clear()
  }

  private fun clearInteractionOpticalLayerMetadata() {
    recordedInteractionOptical.clear()
    interactionOptical.clearLayer()
  }

  private fun clearInteractionRefractionLayerMetadata() {
    recordedInteractionDetail.clear()
    recordedInteractionDetailCoverage.clear()
    recordedInteractionCompositeLayer = null
    recordedInteractionCompositeOptical = null
    recordedInteractionCompositeDetail = null
    recordedInteractionCompositeCoverage = null
    recordedInteractionCompositeSize = null
    recordedInteractionCompositeOpticalRecordCount = -1
    recordedInteractionCompositeDetailRecordCount = -1
    interactionDetail.clearLayer()
    interactionDetailCoverage.clearLayer()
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
    releaseContext: androidx.compose.ui.graphics.GraphicsContext? = resources.graphicsContext,
    releaseShaderHandles: Boolean = true,
  ) {
    resources.release(releaseContext, releaseShaderHandles)
    blurKey = null
    blurEffects = null
    opticalKey = null
    opticalEffect = null
    refractionDetailKey = null
    refractionDetailEffect = null
    refractionDetailCoverageEffect = null
    if (releaseShaderHandles) {
      blurHorizontalShader = null
      blurVerticalShader = null
      progressiveBlurHorizontalShader = null
      progressiveBlurVerticalShader = null
      opticalShader = null
      refractionDetailShader = null
      refractionDetailCoverageShader = null
      interactionOptical.releaseShader()
      interactionDetail.releaseShader()
      interactionDetailCoverage.releaseShader()
      interactionOutputEffect = null
    }
    clearStageInteractionMetadata()
    clearPreparedRender()
    preparedSourceAvailable = false
    clearRetainedMetadata()
  }

  private fun retainedBlurInput(
    source: GraphicsLayer,
    params: GlassRenderParams,
    effects: GlassRenderEffects,
  ): GraphicsLayer? = if (shouldBlur(params, effects)) {
    layers.blurred?.takeUnless { it.isReleased }
  } else {
    source
  }

  private fun retainedDepthInput(
    source: GraphicsLayer,
    blurred: GraphicsLayer,
    depth: Float,
  ): GraphicsLayer? = depthPassThrough(source, blurred, depth)
    ?: layers.depthMixed?.takeUnless { it.isReleased }

  private fun refreshPreparedAvailability(params: GlassRenderParams, effects: GlassRenderEffects) {
    preparedSourceAvailable = layers.hasSource
    preparedStageAvailability = stageAvailability(params = params, effects = effects)
  }

  private fun stageAvailability(
    params: GlassRenderParams,
    effects: GlassRenderEffects,
  ): GlassStageAvailability {
    val blur = effects.blur?.takeIf { shouldBlur(params, effects) }
    return GlassStageAvailability(
      blur = blur == null ||
        layers.hasBlurred && (
          blur.native != null ||
            layers.hasBlurHorizontal
          ),
      depth = !shouldDepthMix(params, effects) ||
        layers.hasDepthMixed,
      optical = layers.hasOptical,
      detail = effects.refractionDetail == null ||
        layers.hasRefractionDetail && layers.hasRefractionDetailCoverage &&
        layers.hasRefractionComposite,
      rim = effects.rim == null || layers.hasRim,
    )
  }

  private fun DrawScope.recordBlurredIfNeeded(
    source: GraphicsLayer,
    params: GlassRenderParams,
    effects: GlassRenderEffects,
  ): GraphicsLayer? {
    val blur = effects.blur
    if (!shouldBlur(params, effects) || blur == null) return source
    val plan = blur.key.plan
    source.alpha = 1f
    source.blendMode = BlendMode.SrcOver
    blur.native?.let { native ->
      return layers.blurred?.takeUnless { it.isReleased }?.also { blurred ->
        blurred.scaleX = 1f
        blurred.scaleY = 1f
        blurred.pivotOffset = Offset.Zero
        blurred.renderEffect = native.asComposeRenderEffect()
        recordGlassLayer(blurred, plan.sampleSize) { drawLayer(source) }
        blurRecordCount++
      }
    }
    val workingSize = plan.sampleSize

    val horizontal = layers.blurHorizontal?.takeUnless { it.isReleased } ?: return null
    horizontal.scaleX = 1f
    horizontal.scaleY = 1f
    horizontal.pivotOffset = Offset.Zero
    horizontal.renderEffect = checkNotNull(blur.horizontal).asComposeRenderEffect()
    recordGlassLayer(horizontal, workingSize) { drawLayer(source) }

    return layers.blurred?.takeUnless { it.isReleased }?.also { blurred ->
      blurred.scaleX = 1f
      blurred.scaleY = 1f
      blurred.pivotOffset = Offset.Zero
      blurred.renderEffect = checkNotNull(blur.vertical).asComposeRenderEffect()
      recordGlassLayer(blurred, workingSize) { drawLayer(horizontal) }
      blurRecordCount++
    }
  }

  private fun DrawScope.recordDepthInput(
    source: GraphicsLayer,
    blurred: GraphicsLayer,
    depth: Float,
  ): GraphicsLayer? {
    depthPassThrough(source, blurred, depth)?.let { return it }
    val layer = layers.depthMixed?.takeUnless { it.isReleased } ?: return null
    val scaledSize = layers.scaledSize ?: return null
    return layer.also {
      it.alpha = 1f
      it.renderEffect = null
      recordDepthMix(
        layer = it,
        size = scaledSize,
        source = source,
        blurred = blurred,
        depth = depth,
      )
      depthRecordCount++
    }
  }

  private fun DrawScope.recordOptical(
    input: GraphicsLayer,
    params: GlassRenderParams,
    effects: GlassRenderEffects,
  ): GraphicsLayer? = layers.optical?.takeUnless { it.isReleased }?.also { layer ->
    input.alpha = 1f
    input.blendMode = BlendMode.SrcOver
    layer.alpha = 1f
    layer.renderEffect = effects.optical.asComposeRenderEffect()
    layer.compositingStrategy = CompositingStrategy.Auto
    recordGlassLayer(layer, params.coordinates.sampleSize.roundToIntSize()) {
      drawLayer(input)
    }
    opticalRecordCount++
  }

  private fun DrawScope.recordRefractionDetail(
    source: GraphicsLayer,
    params: GlassRenderParams,
    detail: GlassRefractionDetailRenderEffect,
  ): GraphicsLayer? = layers.refractionDetail?.takeUnless { it.isReleased }?.also { layer ->
    source.alpha = 1f
    source.blendMode = BlendMode.SrcOver
    layer.alpha = 1f
    layer.blendMode = BlendMode.SrcOver
    layer.renderEffect = detail.effect.asComposeRenderEffect()
    recordGlassLayer(layer, params.coordinates.sampleSize.roundToIntSize()) {
      drawLayer(source)
    }
    detailRecordCount++
  }

  // Takes no source layer: drawing the source into an unsampled coverage layer changes no pixels, so no pixel test would catch it.
  private fun DrawScope.recordRefractionDetailCoverage(
    params: GlassRenderParams,
    detail: GlassRefractionDetailRenderEffect,
  ): GraphicsLayer? = layers.refractionDetailCoverage
    ?.takeUnless { it.isReleased }
    ?.also { layer ->
      val sampleSize = params.coordinates.sampleSize.roundToIntSize()
      if (recordedRefractionDetailCoverage.needsRecord(layer, detail.key, sampleSize)) {
        layer.alpha = 1f
        layer.blendMode = BlendMode.SrcOver
        layer.renderEffect = detail.coverageEffect.asComposeRenderEffect()
        // The coverage shader never samples `content`, so the layer records nothing.
        recordGlassLayer(layer, sampleSize) {}
        recordedRefractionDetailCoverage.update(layer, detail.key, sampleSize)
        refractionDetailCoverageRecordCount++
        detailRecordCount++
      }
    }

  private fun DrawScope.recordRefractionComposite(
    optical: GraphicsLayer,
    detail: GraphicsLayer,
    coverage: GraphicsLayer,
    params: GlassRenderParams,
  ): GraphicsLayer? = layers.refractionComposite
    ?.takeUnless { it.isReleased }
    ?.also { layer ->
      layer.alpha = 1f
      layer.blendMode = BlendMode.SrcOver
      layer.compositingStrategy = CompositingStrategy.Offscreen
      layer.renderEffect = null
      recordGlassLayer(layer, params.coordinates.sampleSize.roundToIntSize()) {
        optical.blendMode = BlendMode.SrcOver
        drawLayer(optical)
        coverage.blendMode = BlendMode.DstOut
        drawLayer(coverage)
        detail.blendMode = BlendMode.Plus
        drawLayer(detail)
      }
      detailRecordCount++
    }

  private fun DrawScope.recordInteractionOptical(
    input: GraphicsLayer,
    key: GlassOpticalEffectKey,
    patch: GlassInteractionPatch,
    inputContentChanged: Boolean,
    outputTargetsLayer: Boolean,
  ): GraphicsLayer? = layers.interactionOptical?.takeUnless { it.isReleased }?.also { layer ->
    val localKey = key.copy(coordinates = patch.coordinates)
    input.alpha = 1f
    input.blendMode = BlendMode.SrcOver
    layer.alpha = 1f
    updateInteractionOpticalEffect(layer, localKey, patch.uniforms, outputTargetsLayer)
    if (
      recordInteractionInput(
        layer = layer,
        input = input,
        key = localKey,
        patch = patch,
        recorded = recordedInteractionOptical,
        inputContentChanged = inputContentChanged,
      )
    ) {
      interactionOpticalRecordCount++
    }
  }

  private fun DrawScope.recordInteractionRefractionDetail(
    input: GraphicsLayer,
    key: GlassRefractionDetailEffectKey,
    patch: GlassInteractionPatch,
    inputContentChanged: Boolean,
  ): GraphicsLayer? = layers.interactionRefractionDetail
    ?.takeUnless { it.isReleased }
    ?.also { layer ->
      input.alpha = 1f
      input.blendMode = BlendMode.SrcOver
      layer.alpha = 1f
      layer.blendMode = BlendMode.SrcOver
      val localKey = key.localTo(patch.coordinates)
      updateInteractionDetailEffect(layer, localKey, patch.uniforms)
      if (
        recordInteractionInput(
          layer = layer,
          input = input,
          key = localKey,
          patch = patch,
          recorded = recordedInteractionDetail,
          inputContentChanged = inputContentChanged,
        )
      ) {
        interactionDetailRecordCount++
      }
    }

  // Takes no input layer: drawing the source into an unsampled coverage layer changes no pixels, so no pixel test would catch it.
  private fun DrawScope.recordInteractionRefractionDetailCoverage(
    key: GlassRefractionDetailEffectKey,
    patch: GlassInteractionPatch,
  ): GraphicsLayer? = layers.interactionRefractionDetailCoverage
    ?.takeUnless { it.isReleased }
    ?.also { layer ->
      val localKey = key.localTo(patch.coordinates)
      updateInteractionDetailCoverageEffect(layer, localKey, patch.uniforms)
      if (recordedInteractionDetailCoverage.needsRecord(layer, localKey, patch.bounds.size)) {
        layer.alpha = 1f
        layer.blendMode = BlendMode.SrcOver
        // The coverage shader never samples `content`, so the layer records nothing.
        recordGlassLayer(layer, patch.bounds.size) {}
        recordedInteractionDetailCoverage.update(layer, localKey, patch.bounds.size)
        interactionDetailCoverageRecordCount++
        interactionDetailRecordCount++
      }
    }

  /** Records [input] into [layer] when it changed since [recorded], and reports whether it did. */
  private fun <K : Any> DrawScope.recordInteractionInput(
    layer: GraphicsLayer,
    input: GraphicsLayer,
    key: K,
    patch: GlassInteractionPatch,
    recorded: RecordedInteractionLayer<K>,
    inputContentChanged: Boolean,
  ): Boolean {
    if (!recorded.needsRecord(layer, input, key, inputContentChanged)) return false
    val origin = patch.bounds.topLeft
    recordGlassLayer(layer, patch.bounds.size) {
      translate(Offset(-origin.x.toFloat(), -origin.y.toFloat())) { drawLayer(input) }
    }
    recorded.update(layer, input, key)
    return true
  }

  private fun DrawScope.recordInteractionRefractionComposite(
    optical: GraphicsLayer,
    detail: GraphicsLayer,
    coverage: GraphicsLayer,
    patch: GlassInteractionPatch,
  ): GraphicsLayer? = layers.interactionRefractionComposite
    ?.takeUnless { it.isReleased }
    ?.also { layer ->
      layer.alpha = 1f
      layer.blendMode = BlendMode.SrcOver
      layer.compositingStrategy = CompositingStrategy.Offscreen
      layer.renderEffect = null
      optical.blendMode = BlendMode.SrcOver
      coverage.blendMode = BlendMode.DstOut
      detail.blendMode = BlendMode.Plus
      if (
        layer !== recordedInteractionCompositeLayer ||
        optical !== recordedInteractionCompositeOptical ||
        detail !== recordedInteractionCompositeDetail ||
        coverage !== recordedInteractionCompositeCoverage ||
        patch.bounds.size != recordedInteractionCompositeSize ||
        interactionOpticalRecordCount != recordedInteractionCompositeOpticalRecordCount ||
        interactionDetailRecordCount != recordedInteractionCompositeDetailRecordCount
      ) {
        recordGlassLayer(layer, patch.bounds.size) {
          drawLayer(optical)
          drawLayer(coverage)
          drawLayer(detail)
        }
        recordedInteractionCompositeLayer = layer
        recordedInteractionCompositeOptical = optical
        recordedInteractionCompositeDetail = detail
        recordedInteractionCompositeCoverage = coverage
        recordedInteractionCompositeSize = patch.bounds.size
        recordedInteractionCompositeOpticalRecordCount = interactionOpticalRecordCount
        recordedInteractionCompositeDetailRecordCount = interactionDetailRecordCount
        interactionCompositeRecordCount++
      }
    }

  private fun updateInteractionOpticalEffect(
    layer: GraphicsLayer,
    key: GlassOpticalEffectKey,
    uniforms: GlassInteractionUniforms,
    outputTargetsLayer: Boolean,
  ) {
    // The output effect replaces this layer's effect, so the optical effect is not attached.
    interactionOptical.bind(layer, key, uniforms, attach = !outputTargetsLayer) {
      setInteractiveOpticalUniforms(key, uniforms, mergedFieldScratch)
    }
  }

  private fun updateInteractionDetailEffect(
    layer: GraphicsLayer,
    key: GlassRefractionDetailEffectKey,
    uniforms: GlassInteractionUniforms,
  ) {
    interactionDetail.bind(layer, key, uniforms) {
      setRefractionDetailStageUniforms(key, uniforms, mergedFieldScratch)
    }
  }

  private fun updateInteractionDetailCoverageEffect(
    layer: GraphicsLayer,
    key: GlassRefractionDetailEffectKey,
    uniforms: GlassInteractionUniforms,
  ) {
    interactionDetailCoverage.bind(layer, key, uniforms) {
      setRefractionDetailStageUniforms(key, uniforms, mergedFieldScratch)
    }
  }

  private fun updateInteractionOutputEffect(
    layer: GraphicsLayer,
    input: PlatformRenderEffect?,
    patch: GlassInteractionPatch,
    featherWidth: Float,
  ) {
    val outputEffect = interactionOutputEffect ?: resources.traceCreateRenderEffect {
      createMutableRuntimeShaderRenderEffect(
        effect = GLASS_INTERACTION_OUTPUT_EFFECT,
        shaderNames = arrayOf(GLASS_CONTENT_SHADER_NAME),
        inputs = arrayOf(input),
      )
    }.also {
      interactionOutputEffect = it
      interactionOutputInput = input
      interactionOutputComposeEffect = null
    }
    // The input changes on every frame of a press-drag, so update the existing shader with it.
    val inputChanged = input != interactionOutputInput
    if (
      inputChanged ||
      patch.uniforms != interactionOutputUniforms ||
      featherWidth != interactionOutputFeatherWidth ||
      interactionOutputComposeEffect == null
    ) {
      val updateUniforms: RuntimeShaderUniformProvider.() -> Unit = {
        setInteractionOutputUniforms(patch.uniforms, featherWidth)
      }
      interactionOutputComposeEffect = if (inputChanged) {
        outputEffect.updateInputs(inputs = arrayOf(input), uniforms = updateUniforms)
      } else {
        outputEffect.updateUniforms(updateUniforms)
      }.asComposeRenderEffect()
      interactionOutputInput = input
      interactionOutputUniforms = patch.uniforms
      interactionOutputFeatherWidth = featherWidth
    }
    layer.renderEffect = checkNotNull(interactionOutputComposeEffect)
  }

  private fun DrawScope.drawCompletedOutput(
    optical: GraphicsLayer,
    interactionOutput: GraphicsLayer?,
    interactionPatch: GlassInteractionPatch?,
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
  ) = with(resources) {
    drawCompletedLayer(optical, context, params, alpha = 1f)
    if (interactionOutput != null && interactionPatch != null) {
      drawCompletedPatch(
        layer = interactionOutput,
        patch = interactionPatch,
        context = context,
        params = params,
        blendMode = BlendMode.SrcAtop,
        alpha = 1f,
      )
    }
  }

  private fun shouldBlur(
    params: GlassRenderParams,
    effects: GlassRenderEffects,
  ): Boolean = params.depth > 0f && params.blurRadiusPx > 0f && effects.blur != null

  private fun shouldDepthMix(
    params: GlassRenderParams,
    effects: GlassRenderEffects,
  ): Boolean = params.depth > 0f && params.depth < 1f && shouldBlur(params, effects)

  private fun getRenderEffects(render: GlassPreparedRender): GlassRenderEffects {
    // updateUniforms and updateInputs each return a new effect that snapshots the uniforms and
    // inputs given so far, on Android (copied from the shared compiled shader) as on Skiko (into
    // the ImageFilter). The previous effect is not updated, so every effect mutated here must be
    // reassigned before its retained layer is recorded; never update uniforms on a path that
    // presents retained output as-is.
    invalidateStageShadersOnVariantChange(render)
    val nextBlurKey = render.blurKey
    if (nextBlurKey != blurKey) {
      blurEffects = nextBlurKey?.let(::updateBlurRenderEffects)
      blurKey = nextBlurKey
    }
    val nextOpticalKey = render.opticalKey
    if (nextOpticalKey != opticalKey || opticalEffect == null) {
      val shader = opticalShader ?: resources.traceCreateRenderEffect {
        createRetainedGlassOpticalRenderEffect(
          merged = nextOpticalKey.mergedField != null,
          cornerShader = resources.stageShadersCornerShader,
          coverageOutset = nextOpticalKey.coordinates.pixelAligned,
        )
      }.also {
        opticalShader = it
      }
      opticalEffect = shader.updateUniforms { setOpticalUniforms(nextOpticalKey, mergedFieldScratch) }
      opticalKey = nextOpticalKey
    }
    val nextRefractionDetailKey = render.refractionDetailKey
    if (
      nextRefractionDetailKey != refractionDetailKey ||
      nextRefractionDetailKey != null &&
      (refractionDetailEffect == null || refractionDetailCoverageEffect == null)
    ) {
      refractionDetailEffect = nextRefractionDetailKey?.let { key ->
        val shader = refractionDetailShader ?: resources.traceCreateRenderEffect {
          createRefractionDetailRenderEffect(
            interactive = false,
            coverageOnly = false,
            merged = key.mergedField != null,
            cornerShader = resources.stageShadersCornerShader,
            coverageOutset = key.coverageOutset,
          )
        }.also {
          refractionDetailShader = it
        }
        shader.updateUniforms { setRefractionDetailUniforms(key, mergedFieldScratch) }
      }
      refractionDetailCoverageEffect = nextRefractionDetailKey?.let { key ->
        val shader = refractionDetailCoverageShader
          ?: resources.traceCreateRenderEffect {
            createRefractionDetailRenderEffect(
              interactive = false,
              coverageOnly = true,
              merged = key.mergedField != null,
              cornerShader = resources.stageShadersCornerShader,
              coverageOutset = key.coverageOutset,
            )
          }.also {
            refractionDetailCoverageShader = it
          }
        shader.updateUniforms { setRefractionDetailUniforms(key, mergedFieldScratch) }
      }
      refractionDetailKey = nextRefractionDetailKey
    }
    resources.updateRimEffect(render.rimKey)
    val currentOpticalEffect = checkNotNull(opticalEffect)
    val currentRefractionDetail = nextRefractionDetailKey?.let { key ->
      GlassRefractionDetailRenderEffect(
        key = key,
        effect = checkNotNull(refractionDetailEffect),
        coverageEffect = checkNotNull(refractionDetailCoverageEffect),
      )
    }
    return GlassRenderEffects(
      blur = blurEffects,
      optical = currentOpticalEffect,
      refractionDetail = currentRefractionDetail,
      rim = resources.rimEffect,
    )
  }

  /**
   * Recreates retained stages when their shader variant changes.
   */
  private fun invalidateStageShadersOnVariantChange(render: GlassPreparedRender) {
    val change = resources.updateStageShaderVariant(render)
    if (change == GlassStageShaderVariantChange.Unchanged) return
    opticalShader = null
    refractionDetailShader = null
    refractionDetailCoverageShader = null
    if (change == GlassStageShaderVariantChange.CornerOrCoverageOutset) {
      interactionOptical.releaseShader()
      interactionDetail.releaseShader()
      interactionDetailCoverage.releaseShader()
    }
  }

  private fun updateBlurRenderEffects(key: GlassBlurEffectKey): GlassBlurRenderEffects? {
    if (key.plan.isIdentity) return null
    if (key.plan.usesNativeWideBlur) {
      return GlassBlurRenderEffects(
        key = key,
        native = wrapRuntimeShaderConstruction {
          checkNotNull(
            createBlurRenderEffect(
              radiusX = key.plan.effectiveRadiusPx,
              radiusY = key.plan.effectiveRadiusPx,
              tileMode = androidx.compose.ui.graphics.TileMode.Clamp,
            ),
          )
        },
        horizontal = null,
        vertical = null,
      )
    }
    val progressive = key.progressive != null
    val clampToMaterial = key.tapBounds != null
    if (clampToMaterial != blurShadersClampToMaterial) {
      blurHorizontalShader = null
      blurVerticalShader = null
      progressiveBlurHorizontalShader = null
      progressiveBlurVerticalShader = null
      blurShadersClampToMaterial = clampToMaterial
    }
    val horizontalShader = if (progressive) {
      progressiveBlurHorizontalShader ?: resources.traceCreateRenderEffect {
        createGlassBlurRenderEffectWithInput(
          horizontal = true,
          progressive = true,
          input = null,
          clampToMaterial = clampToMaterial,
        )
      }.also { progressiveBlurHorizontalShader = it }
    } else {
      blurHorizontalShader ?: resources.traceCreateRenderEffect {
        createGlassBlurRenderEffectWithInput(
          horizontal = true,
          progressive = false,
          input = null,
          clampToMaterial = clampToMaterial,
        )
      }.also { blurHorizontalShader = it }
    }
    val verticalShader = if (progressive) {
      progressiveBlurVerticalShader ?: resources.traceCreateRenderEffect {
        createGlassBlurRenderEffectWithInput(
          horizontal = false,
          progressive = true,
          input = null,
          clampToMaterial = clampToMaterial,
        )
      }.also { progressiveBlurVerticalShader = it }
    } else {
      blurVerticalShader ?: resources.traceCreateRenderEffect {
        createGlassBlurRenderEffectWithInput(
          horizontal = false,
          progressive = false,
          input = null,
          clampToMaterial = clampToMaterial,
        )
      }.also { blurVerticalShader = it }
    }
    val progressiveMask = key.progressive?.toShader(key.maskSize)
    val horizontal = horizontalShader.updateUniforms {
      setGlassBlurUniforms(
        key = key,
        kernel = key.plan.horizontalKernel,
        sampleWidth = key.plan.sampleSize.width.toFloat(),
        sampleHeight = key.plan.sampleSize.height.toFloat(),
        mask = progressiveMask,
      )
    }
    val vertical = verticalShader.updateUniforms {
      setGlassBlurUniforms(
        key = key,
        kernel = key.plan.verticalKernel,
        sampleWidth = key.plan.sampleSize.width.toFloat(),
        sampleHeight = key.plan.sampleSize.height.toFloat(),
        mask = progressiveMask,
      )
    }
    return GlassBlurRenderEffects(
      key = key,
      native = null,
      horizontal = horizontal,
      vertical = vertical,
    )
  }
}

/** The layer, effect key and size a coverage stage last recorded, so source-only updates reuse it. */
internal class RecordedCoverageLayer {
  var layer: GraphicsLayer? = null
    private set
  var key: GlassRefractionDetailEffectKey? = null
    private set
  var size: IntSize? = null
    private set

  fun needsRecord(
    layer: GraphicsLayer,
    key: GlassRefractionDetailEffectKey,
    size: IntSize,
  ): Boolean = layer !== this.layer ||
    layer.isReleased ||
    key != this.key ||
    size != this.size

  fun update(
    layer: GraphicsLayer,
    key: GlassRefractionDetailEffectKey,
    size: IntSize,
  ) {
    this.layer = layer
    this.key = key
    this.size = size
  }

  fun clear() {
    layer = null
    key = null
    size = null
  }
}

private fun GlassRefractionDetailEffectKey.localTo(
  coordinates: GlassCoordinates,
): GlassRefractionDetailEffectKey = copy(
  sampleSize = coordinates.sampleSize,
  materialOrigin = coordinates.materialOrigin,
  materialSize = coordinates.materialSize,
  captureBounds = coordinates.captureBounds,
)

private fun depthPassThrough(
  source: GraphicsLayer,
  blurred: GraphicsLayer,
  depth: Float,
): GraphicsLayer? = when {
  depth <= 0f || blurred === source -> source
  depth >= 1f -> blurred
  else -> null
}

internal fun createRetainedGlassOpticalRenderEffect(
  merged: Boolean = false,
  cornerShader: GlassCornerShader = GlassCornerShader.Circular,
  coverageOutset: Boolean = false,
): MutableRuntimeShaderRenderEffect =
  createMutableRuntimeShaderRenderEffect(
    effect = (if (merged) GLASS_MERGED_OPTICAL_EFFECT else GLASS_OPTICAL_EFFECT)[cornerShader, coverageOutset],
    shaderNames = arrayOf(GLASS_CONTENT_SHADER_NAME),
    inputs = arrayOf(null),
  )

private val GLASS_OPTICAL_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildOptical(continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_INTERACTION_OPTICAL_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildOptical(interactive = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_INTERACTION_OUTPUT_EFFECT by lazy(LazyThreadSafetyMode.NONE) {
  createRuntimeEffect(GlassShaders.buildInteractionOutputComposite())
}
private val GLASS_MERGED_OPTICAL_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildOptical(merged = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
