// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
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
import dev.chrisbanes.haze.HazeEffectLifecycleScope
import dev.chrisbanes.haze.HazeEffectRuntimeDrawScope
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.MutableRuntimeShaderRenderEffect
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.PlatformRuntimeEffect
import dev.chrisbanes.haze.Poko
import dev.chrisbanes.haze.RuntimeShaderUniformProvider
import dev.chrisbanes.haze.TrimMemoryLevel
import dev.chrisbanes.haze.asComposeRenderEffect
import dev.chrisbanes.haze.createBlendRenderEffect
import dev.chrisbanes.haze.createBlurRenderEffect
import dev.chrisbanes.haze.createMutableRuntimeShaderRenderEffect
import dev.chrisbanes.haze.createOffsetRenderEffect
import dev.chrisbanes.haze.createRuntimeEffect
import dev.chrisbanes.haze.createScaledContentLayer
import dev.chrisbanes.haze.createShaderRenderEffect
import dev.chrisbanes.haze.drawScaledContent
import dev.chrisbanes.haze.trace
import dev.chrisbanes.haze.translate
import dev.chrisbanes.haze.wrapRuntimeShaderConstruction
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlinx.coroutines.launch

internal const val GLASS_CONTENT_SHADER_NAME = "content"

@OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)
internal class RuntimeShaderGlassDelegate(
  private val effect: GlassRuntimeEffect,
  private val runtimeEffectFactory: GlassRuntimeEffectFactory = PlatformGlassRuntimeEffectFactory,
) : GlassRuntimeEffect.Delegate {
  internal val runtimeEffectFactoryForTest: GlassRuntimeEffectFactory
    get() = runtimeEffectFactory

  /** Reused by every merged-field uniform upload; the shaders copy each array as it is set. */
  private val mergedFieldScratch = MergedFieldUniformScratch()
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
    private set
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
  private var rimKey: GlassRimEffectKey? = null
  internal var rimShader: MutableRuntimeShaderRenderEffect? = null
    private set
  internal var rimBrushProvider: GlassRimBrushProvider? = null
    private set
  private var rimBrushProviderInitialized = false
  private var rimBrushProviderMerged = false
  private var rimBrushProviderCornerShader = GlassCornerShader.Circular
  private var mergedBackgroundShaderProvider: GlassMergedBackgroundShaderProvider? = null
  private var mergedBackgroundShaderProviderInitialized = false
  private var mergedBackgroundShaderProviderCornerShader = GlassCornerShader.Circular
  private var stageShadersMerged = false
  private var stageShadersCornerShader = GlassCornerShader.Circular
  private var stageShadersCoverageOutset = false
  internal var rimEffect: PlatformRenderEffect? = null
    private set
  private var fusedEffectKey: GlassFusedEffectKey? = null
  internal var fusedShader: MutableRuntimeShaderRenderEffect? = null
    private set
  internal var fusedInputKey: GlassDepthInputKey? = null
    private set
  private var fusedDepthInputShaders: FusedDepthInputShaders? = null
  private var fusedEffect: PlatformRenderEffect? = null
  internal val interactionOptical = interactionSlot<GlassOpticalEffectKey> {
    GLASS_INTERACTION_OPTICAL_EFFECT[stageShadersCornerShader, stageShadersCoverageOutset]
  }
  internal val interactionDetail = interactionSlot<GlassRefractionDetailEffectKey> {
    GLASS_INTERACTION_REFRACTION_DETAIL_EFFECT[stageShadersCornerShader, stageShadersCoverageOutset]
  }
  internal val interactionDetailCoverage = interactionSlot<GlassRefractionDetailEffectKey> {
    GLASS_INTERACTION_REFRACTION_DETAIL_COVERAGE_EFFECT[stageShadersCornerShader, stageShadersCoverageOutset]
  }
  internal val interactionLighting = interactionSlot<GlassInteractionLightingKey> {
    (if (stageShadersMerged) GLASS_MERGED_INTERACTION_LIGHTING_EFFECT else GLASS_INTERACTION_LIGHTING_EFFECT)[stageShadersCornerShader]
  }
  internal var interactionOutputEffect: MutableRuntimeShaderRenderEffect? = null
    private set
  private var interactionOutputInput: PlatformRenderEffect? = null
  private var interactionOutputUniforms: GlassInteractionUniforms? = null
  private var interactionOutputFeatherWidth: Float = Float.NaN
  private var interactionOutputComposeEffect: RenderEffect? = null
  internal val recordedInteractionOptical = RecordedInteractionLayer<GlassOpticalEffectKey>()
  internal val recordedInteractionDetail = RecordedInteractionLayer<GlassRefractionDetailEffectKey>()
  internal val recordedInteractionDetailCoverage =
    RecordedInteractionLayer<GlassRefractionDetailEffectKey>()
  private var recordedInteractionCompositeLayer: GraphicsLayer? = null
  private var recordedInteractionCompositeOptical: GraphicsLayer? = null
  private var recordedInteractionCompositeDetail: GraphicsLayer? = null
  private var recordedInteractionCompositeCoverage: GraphicsLayer? = null
  private var recordedInteractionCompositeSize: IntSize? = null
  private var recordedInteractionCompositeOpticalRecordCount: Int = -1
  private var recordedInteractionCompositeDetailRecordCount: Int = -1
  private var recordedInteractionLightingLayer: GraphicsLayer? = null
  private var recordedInteractionLightingSize: IntSize? = null
  private var recordedRimLayer: GraphicsLayer? = null
  private var recordedRimKey: GlassRimEffectKey? = null
  private var recordedRimSupportsDirectDrawing = false
  private var retainedRimKey: RetainedRimKey? = null
  private var retainedRimLayer: GraphicsLayer? = null
  private var previousRimKey: RetainedRimKey? = null
  private var presentedRimFollowUpPending = false
  internal val layers = GlassLayers()
  private var graphicsContext: GraphicsContext? = null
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
  private var backdropOutputAvailable: Boolean = false
  internal var lastSuccessfulSourceSnapshot: GlassRuntimeSourceSnapshot? = null
    private set
  internal var lastSuccessfulStageInputs: GlassStageInputs? = null
    private set
  internal var sourceRecordCount: Int = 0
    private set
  private val presentationClip = Path()
  internal var blurRecordCount: Int = 0
    private set
  internal var depthRecordCount: Int = 0
    private set
  internal var opticalRecordCount: Int = 0
    private set

  // What the last fused record drew, for canReuseFusedRecording.
  private var fusedRecordLayerBlurFactor: Float = Float.NaN
  private var fusedRecordCoordinates: GlassCoordinates? = null
  private var fusedRecordBlurred: GraphicsLayer? = null
  internal var detailRecordCount: Int = 0
    private set
  internal var rimRecordCount: Int = 0
    private set
  internal var interactionLightingRecordCount: Int = 0
    private set
  internal var interactionOpticalRecordCount: Int = 0
    private set
  internal var interactionDetailRecordCount: Int = 0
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
      getRenderEffects(currentPreparedRender)
    }
    val interactionPatch = if (
      !supportsFusedGlassRenderEffect || currentPreparedRender.interactionTopology.hasLighting
    ) {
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
      graphicsContext = currentGraphicsContext
      if (layers.scaledSize != scaledSize) {
        clearRimLayerMetadata()
        layers.scaledSize = scaledSize
        clearInteractionLayerMetadata()
        clearRetainedMetadata()
      }

      refreshPreparedAvailability(params, currentRenderEffects)

      val blurRequired = !supportsFusedGlassRenderEffect && shouldBlur(params, currentRenderEffects)
      // A fused layer blur holds its reduced copy in the blurred slot, which the fused path
      // otherwise leaves empty, and draws its sharp share straight from the source.
      val layerBlurRequired = supportsFusedGlassRenderEffect && currentPreparedRender.layerBlurFactor > 0f
      val depthMixRequired =
        !supportsFusedGlassRenderEffect && shouldDepthMix(params, currentRenderEffects)
      val refractionDetailRequired = !supportsFusedGlassRenderEffect &&
        currentRenderEffects.refractionDetail != null
      val rimRequired = currentRenderEffects.rim != null
      val interactionOpticsRequired =
        !supportsFusedGlassRenderEffect && currentPreparedRender.interactionTopology.hasOptics
      val interactionDetailRequired = interactionOpticsRequired && refractionDetailRequired
      val interactionLightingRequired = currentPreparedRender.interactionTopology.hasLighting

      // Drop stages which are no longer part of the graph before allocating their replacements.
      // This keeps topology transitions from temporarily retaining both complete graphs.
      if (blurRequired) {
        val blurEffects = checkNotNull(currentRenderEffects.blur)
        if (blurEffects.native != null) {
          layers.releaseBlurIntermediates(currentGraphicsContext)
        }
      } else if (!layerBlurRequired) {
        layers.releaseBlurred(currentGraphicsContext)
      }
      if (!depthMixRequired) {
        layers.releaseDepthMixed(currentGraphicsContext)
      }
      if (!refractionDetailRequired) {
        layers.releaseRefractionDetail(currentGraphicsContext)
      }
      if (!rimRequired) {
        layers.releaseRim(currentGraphicsContext)
        clearRimLayerMetadata()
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
      if (layerBlurRequired) {
        layers.ensureBlurred(currentGraphicsContext)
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
      val presentedRimSize = currentPreparedRender.plan.layers.firstOrNull { it.kind == GlassRetainedLayerKind.PresentedRim }?.size
      if (rimRequired && presentedRimSize != null) {
        // A recording larger than the new plan would outlive it until the rim settles again.
        val held = layers.presentedRim?.size
        if (held != null && (held.width > presentedRimSize.width || held.height > presentedRimSize.height)) {
          layers.releasePresentedRim(currentGraphicsContext)
          clearPresentedRimMetadata()
        }
        layers.ensurePresentedRim(currentGraphicsContext)
      } else {
        layers.releasePresentedRim(currentGraphicsContext)
        clearPresentedRimMetadata()
      }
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
    val currentPreparedRender = effect.preparedRender
    if (
      !supportsFusedGlassRenderEffect ||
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
      graphicsContext = currentGraphicsContext
      if (layers.scaledSize != scaledSize) {
        layers.scaledSize = scaledSize
        clearRimLayerMetadata()
        clearInteractionLayerMetadata()
      }
      layers.prepareBackdrop(
        rim = currentRenderEffects.rim != null,
        interactionLighting = currentPreparedRender.interactionTopology.hasLighting,
        graphicsContext = currentGraphicsContext,
      )
      if (currentRenderEffects.rim == null) {
        clearRimLayerMetadata()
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

      if (recordRimIfNeeded(currentPreparedRender, currentRenderEffects) == null) return null
      if (currentPreparedRender.interactionTopology.hasLighting) {
        val patch = interactionPatch ?: return null
        recordInteractionLighting(
          key = resolveGlassInteractionLightingKey(
            previous = interactionLighting.key,
            coordinates = patch.coordinates,
            edgeSoftnessPx = params.edgeSoftnessPx,
            cornerRadii = params.cornerRadii,
            mergedField = params.mergedField,
          ),
          patch = patch,
        ) ?: return null
      }
      backdropOutputAvailable = true
      return currentRenderEffects.optical
    } finally {
      if (!backdropOutputAvailable) releaseRetainedResources()
    }
  }

  private fun prepareInteractionRenderEffects(
    render: GlassPreparedRender,
    effects: GlassRenderEffects,
    patch: GlassInteractionPatch?,
    params: GlassRenderParams,
  ) {
    if (patch == null) return
    if (!supportsFusedGlassRenderEffect && render.interactionTopology.hasOptics) {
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
      updateInteractionLightingEffect(
        layer = checkNotNull(layers.interactionLighting),
        key = resolveGlassInteractionLightingKey(
          previous = interactionLighting.key,
          coordinates = patch.coordinates,
          edgeSoftnessPx = params.edgeSoftnessPx,
          cornerRadii = params.cornerRadii,
          mergedField = params.mergedField,
        ),
        uniforms = patch.uniforms,
      )
    }
  }

  private fun releaseObsoleteInteractionLayers(
    opticsRequired: Boolean,
    detailRequired: Boolean,
    lightingRequired: Boolean,
    graphicsContext: GraphicsContext,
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
      layers.releaseInteractionLighting(graphicsContext)
      clearInteractionLightingLayerMetadata()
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
          blur = if (supportsFusedGlassRenderEffect) {
            render.blurKey
          } else {
            render.blurKey?.takeIf { shouldBlur(params, effects) }
          },
          depth = params.depth,
          optical = render.opticalKey,
          opticalInteraction = interactionUniforms.takeIf {
            supportsFusedGlassRenderEffect && render.interactionTopology.hasOptics
          },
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
            trace(GlassTraceSection.Source) { recordSource(context, params) }
          } else {
            retainedSource()
          },
          ::clearRetainedOutput,
        ) ?: return
        val invalidation = calculateRequiredStageInvalidation(
          previous = previousInputs,
          current = currentInputs,
          sourceChanged = shouldRecordSource,
          availability = preparedStageAvailability ?: stageAvailability(params, effects),
        )
        if (supportsFusedGlassRenderEffect) {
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
              trace(GlassTraceSection.Rim) { recordRimIfNeeded(render, effects) }
            } else {
              retainedRim(effects)
            },
            ::clearRetainedOutput,
          ) ?: return
          if (interactionUniforms.hasLighting && interactionPatch != null) {
            requireRetainedStage(
              trace(GlassTraceSection.InteractionLighting) {
                recordInteractionLighting(
                  key = resolveGlassInteractionLightingKey(
                    previous = interactionLighting.key,
                    coordinates = interactionPatch.coordinates,
                    edgeSoftnessPx = params.edgeSoftnessPx,
                    cornerRadii = params.cornerRadii,
                    mergedField = params.mergedField,
                  ),
                  patch = interactionPatch,
                )
              },
              ::clearRetainedOutput,
            ) ?: return
          }
          if (render.alpha >= 1f) {
            trace(GlassTraceSection.Compose) {
              drawCompletedLayer(completedOptical, context, params, alpha = 1f)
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
                  drawCompletedLayer(completedOptical, context, params, alpha = 1f)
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
          return
        }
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
        val refractionDetailCoverage = effects.refractionDetail?.let {
          requireRetainedStage(
            if (invalidation.detail) {
              trace(GlassTraceSection.Detail) {
                recordRefractionDetailCoverage(source, params, it)
              }
            } else {
              layers.refractionDetailCoverage?.takeUnless { layer -> layer.isReleased }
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
            trace(GlassTraceSection.Rim) { recordRimIfNeeded(render, effects) }
          } else {
            retainedRim(effects)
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
              recordInteractionLighting(
                key = resolveGlassInteractionLightingKey(
                  previous = interactionLighting.key,
                  coordinates = interactionPatch.coordinates,
                  edgeSoftnessPx = params.edgeSoftnessPx,
                  cornerRadii = params.cornerRadii,
                  mergedField = params.mergedField,
                ),
                patch = interactionPatch,
              )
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
      if (!retainedOutputAvailable && !backdropOutputAvailable) return
      // Rim and interaction lighting must draw above this node's content. With group alpha, their
      // independent alpha is an approximation of full-group composition and can slightly
      // double-lighten where they overlap the glass.
      preparedInteractionUniforms?.takeIf { it.hasLighting }?.let {
        val patch = preparedInteractionPatch ?: return@let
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
          val effects = preparedRenderEffects ?: return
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

  override fun canDrawRetainedOutput(): Boolean {
    val fusedOutputAvailable = supportsFusedGlassRenderEffect
    val detailRequired = preparedRenderEffects?.refractionDetail != null ||
      preparedRenderEffects == null && lastSuccessfulStageInputs?.detail != null
    val interactionUniforms = preparedInteractionUniforms
    val interactionPatchAvailable = preparedInteractionPatch != null
    val interactionOpticsRequired = !fusedOutputAvailable &&
      interactionPatchAvailable &&
      interactionUniforms?.hasOptics == true
    val interactionDetailRequired = interactionOpticsRequired && detailRequired
    val interactionLightingRequired = interactionPatchAvailable &&
      interactionUniforms?.hasLighting == true
    return retainedOutputAvailable && layers.hasOptical &&
      (
        !(requiresGlassGroupAlpha(preparedRender?.alpha ?: 1f) || interactionOpticsRequired) ||
          layers.groupAlpha.isAvailable
        ) &&
      (fusedOutputAvailable || !detailRequired || layers.hasRefractionComposite) &&
      (!interactionOpticsRequired || layers.hasInteractionOptical) &&
      (
        !interactionDetailRequired || layers.hasInteractionRefractionDetail &&
          layers.hasInteractionRefractionDetailCoverage &&
          layers.hasInteractionRefractionComposite
        ) &&
      (!interactionLightingRequired || layers.hasInteractionLighting)
  }

  override fun releaseObsoleteInteractionOutput(topology: GlassInteractionTopology) {
    val context = graphicsContext ?: return
    val opticsRequired = !supportsFusedGlassRenderEffect && topology.hasOptics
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
    if (!topology.hasLighting) clearInteractionLightingEffectCache()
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
    clearRimLayerMetadata()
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
    clearInteractionOpticalLayerMetadata()
    clearInteractionRefractionLayerMetadata()
    clearInteractionLightingLayerMetadata()
    clearInteractionOpticalEffectCache()
    clearInteractionDetailEffectCache()
    clearInteractionLightingEffectCache()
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

  private fun clearInteractionLightingEffectCache() {
    interactionLighting.clear()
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

  private fun clearInteractionLightingLayerMetadata() {
    recordedInteractionLightingLayer = null
    recordedInteractionLightingSize = null
    interactionLighting.clearLayer()
  }

  private fun clearRimLayerMetadata() {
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

  override fun release() {
    releaseRetainedResources(releaseShaderHandles = true)
  }

  override fun onTrimMemory(context: HazeEffectLifecycleScope, level: TrimMemoryLevel) {
    if (shouldReleaseRetainedGlass(level)) {
      releaseRetainedResources(graphicsContext ?: context.requireGraphicsContext())
      context.invalidateDraw()
    }
  }

  private fun releaseRetainedResources(
    releaseContext: GraphicsContext? = graphicsContext,
    releaseShaderHandles: Boolean = true,
  ) {
    layers.release(releaseContext)
    graphicsContext = null
    blurKey = null
    blurEffects = null
    opticalKey = null
    opticalEffect = null
    refractionDetailKey = null
    refractionDetailEffect = null
    refractionDetailCoverageEffect = null
    rimKey = null
    rimEffect = null
    fusedEffectKey = null
    fusedEffect = null
    if (releaseShaderHandles) {
      blurHorizontalShader = null
      blurVerticalShader = null
      progressiveBlurHorizontalShader = null
      progressiveBlurVerticalShader = null
      opticalShader = null
      refractionDetailShader = null
      refractionDetailCoverageShader = null
      rimShader = null
      rimBrushProvider = null
      rimBrushProviderInitialized = false
      mergedBackgroundShaderProvider = null
      mergedBackgroundShaderProviderInitialized = false
      fusedShader = null
      fusedInputKey = null
      fusedDepthInputShaders = null
      interactionOptical.releaseShader()
      interactionDetail.releaseShader()
      interactionDetailCoverage.releaseShader()
      interactionLighting.releaseShader()
      interactionOutputEffect = null
    }
    clearInteractionLayerMetadata()
    clearPreparedRender()
    preparedSourceAvailable = false
    clearRimLayerMetadata()
    clearRetainedMetadata()
  }

  private fun retainedSource(): GraphicsLayer? = layers.source
    ?.takeUnless { it.isReleased }
    ?.takeIf { retainedOutputAvailable }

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

  private fun retainedRim(effects: GlassRenderEffects): Unit? = when {
    effects.rim == null -> Unit
    layers.hasRim -> Unit
    else -> null
  }

  private fun refreshPreparedAvailability(params: GlassRenderParams, effects: GlassRenderEffects) {
    preparedSourceAvailable = layers.hasSource
    preparedStageAvailability = if (supportsFusedGlassRenderEffect) {
      GlassStageAvailability(
        blur = true,
        depth = true,
        optical = layers.hasOptical,
        detail = true,
        rim = effects.rim == null || layers.hasRim,
      )
    } else {
      stageAvailability(params = params, effects = effects)
    }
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

  private fun DrawScope.recordSource(
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
  ): GraphicsLayer? {
    if (!context.hasDrawableInput) return retainedSource()
    if (params.coordinates.pixelAligned) return recordPixelAlignedSource(context, params)

    return createScaledContentLayer(
      context = context,
      scaleFactor = params.coordinates.scaleFactor,
      layerSize = context.layerSize,
      existingLayer = layers.source,
      backgroundColor = params.sourceBackgroundColor,
      // Produced inside the recorded block, so a replay sets this delegate's uniforms again.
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

  private fun mergedBackgroundShader(materialOrigin: Offset, field: GlassMergedField): Shader? {
    val cornerShader = field.cornerShader
    if (!mergedBackgroundShaderProviderInitialized || mergedBackgroundShaderProviderCornerShader != cornerShader) {
      mergedBackgroundShaderProvider = createGlassMergedBackgroundShaderProvider(cornerShader)
      mergedBackgroundShaderProviderInitialized = true
      mergedBackgroundShaderProviderCornerShader = cornerShader
    }
    return mergedBackgroundShaderProvider?.invoke(materialOrigin, field)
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

  private fun DrawScope.recordRefractionDetailCoverage(
    source: GraphicsLayer,
    params: GlassRenderParams,
    detail: GlassRefractionDetailRenderEffect,
  ): GraphicsLayer? = layers.refractionDetailCoverage
    ?.takeUnless { it.isReleased }
    ?.also { layer ->
      source.alpha = 1f
      source.blendMode = BlendMode.SrcOver
      layer.alpha = 1f
      layer.blendMode = BlendMode.SrcOver
      layer.renderEffect = detail.coverageEffect.asComposeRenderEffect()
      recordGlassLayer(layer, params.coordinates.sampleSize.roundToIntSize()) {
        drawLayer(source)
      }
      detailRecordCount++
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

  private fun DrawScope.recordRimIfNeeded(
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

  private fun DrawScope.recordInteractionRefractionDetailCoverage(
    input: GraphicsLayer,
    key: GlassRefractionDetailEffectKey,
    patch: GlassInteractionPatch,
    inputContentChanged: Boolean,
  ): GraphicsLayer? = layers.interactionRefractionDetailCoverage
    ?.takeUnless { it.isReleased }
    ?.also { layer ->
      input.alpha = 1f
      input.blendMode = BlendMode.SrcOver
      layer.alpha = 1f
      layer.blendMode = BlendMode.SrcOver
      val localKey = key.localTo(patch.coordinates)
      updateInteractionDetailCoverageEffect(layer, localKey, patch.uniforms)
      if (
        recordInteractionInput(
          layer = layer,
          input = input,
          key = localKey,
          patch = patch,
          recorded = recordedInteractionDetailCoverage,
          inputContentChanged = inputContentChanged,
        )
      ) {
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

  private fun DrawScope.recordInteractionLighting(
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

  private fun updateInteractionLightingEffect(
    layer: GraphicsLayer,
    key: GlassInteractionLightingKey,
    uniforms: GlassInteractionUniforms,
  ) {
    interactionLighting.bind(layer, key, uniforms) {
      setInteractionLightingUniforms(key, uniforms, mergedFieldScratch)
    }
  }

  private fun updateInteractionOutputEffect(
    layer: GraphicsLayer,
    input: PlatformRenderEffect?,
    patch: GlassInteractionPatch,
    featherWidth: Float,
  ) {
    val outputEffect = interactionOutputEffect ?: traceCreateRenderEffect {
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

  /**
   * Draws a completed stage. The material ends at the node; the rim layer also draws the edge
   * outline, in the draw outset beyond it, so it passes that as [clipOutsetPx].
   */
  private fun DrawScope.drawCompletedLayer(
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

  private fun DrawScope.drawCompletedOutput(
    optical: GraphicsLayer,
    interactionOutput: GraphicsLayer?,
    interactionPatch: GlassInteractionPatch?,
    context: HazeEffectRuntimeDrawScope,
    params: GlassRenderParams,
  ) {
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

  private fun DrawScope.drawCompletedPatch(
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
    if (supportsFusedGlassRenderEffect) {
      return getFusedRenderEffects(render)
    }
    invalidateStageShadersOnVariantChange(render)
    val nextBlurKey = render.blurKey
    if (nextBlurKey != blurKey) {
      blurEffects = nextBlurKey?.let(::updateBlurRenderEffects)
      blurKey = nextBlurKey
    }
    val nextOpticalKey = render.opticalKey
    if (nextOpticalKey != opticalKey || opticalEffect == null) {
      val shader = opticalShader ?: traceCreateRenderEffect {
        createRetainedGlassOpticalRenderEffect(
          merged = nextOpticalKey.mergedField != null,
          cornerShader = stageShadersCornerShader,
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
        val shader = refractionDetailShader ?: traceCreateRenderEffect {
          createRefractionDetailRenderEffect(
            interactive = false,
            coverageOnly = false,
            merged = key.mergedField != null,
            cornerShader = stageShadersCornerShader,
            coverageOutset = key.coverageOutset,
          )
        }.also {
          refractionDetailShader = it
        }
        shader.updateUniforms { setRefractionDetailUniforms(key, mergedFieldScratch) }
      }
      refractionDetailCoverageEffect = nextRefractionDetailKey?.let { key ->
        val shader = refractionDetailCoverageShader
          ?: traceCreateRenderEffect {
            createRefractionDetailRenderEffect(
              interactive = false,
              coverageOnly = true,
              merged = key.mergedField != null,
              cornerShader = stageShadersCornerShader,
              coverageOutset = key.coverageOutset,
            )
          }.also {
            refractionDetailCoverageShader = it
          }
        shader.updateUniforms { setRefractionDetailUniforms(key, mergedFieldScratch) }
      }
      refractionDetailKey = nextRefractionDetailKey
    }
    updateRimEffect(render.rimKey)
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
      rim = rimEffect,
    )
  }

  /**
   * Recreates retained stages when their shader variant changes.
   */
  private fun invalidateStageShadersOnVariantChange(render: GlassPreparedRender) {
    val merged = render.params.mergedField != null
    val cornerShader = render.cornerShader
    val coverageOutset = render.params.coordinates.pixelAligned
    if (
      merged == stageShadersMerged && cornerShader == stageShadersCornerShader &&
      coverageOutset == stageShadersCoverageOutset
    ) {
      return
    }
    opticalShader = null
    refractionDetailShader = null
    refractionDetailCoverageShader = null
    // Rim and lighting programs have no coverage-outset variant.
    if (merged != stageShadersMerged || cornerShader != stageShadersCornerShader) {
      rimShader = null
      interactionLighting.releaseShader()
      clearInteractionLightingEffectCache()
    }
    if (cornerShader != stageShadersCornerShader || coverageOutset != stageShadersCoverageOutset) {
      interactionOptical.releaseShader()
      interactionDetail.releaseShader()
      interactionDetailCoverage.releaseShader()
    }
    stageShadersMerged = merged
    stageShadersCornerShader = cornerShader
    stageShadersCoverageOutset = coverageOutset
  }

  private fun getFusedRenderEffects(
    render: GlassPreparedRender,
    backdrop: Boolean = false,
  ): GlassRenderEffects {
    invalidateStageShadersOnVariantChange(render)
    updateRimEffect(render.rimKey)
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
        val nextInputKey = key.depthInputKey(interactionOptics = render.interactionTopology.hasOptics, cornerShader = stageShadersCornerShader)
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
            mergedBackgroundShader(key.optical.coordinates.materialOrigin, field)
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
          fusedShader = traceCreateRenderEffect {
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
        val detailShader = existingDetailShader ?: traceCreateRenderEffect {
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
      rim = rimEffect,
    )
  }

  private fun updateRimEffect(nextRimKey: GlassRimEffectKey?) {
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
            tileMode = androidx.compose.ui.graphics.TileMode.Clamp,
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
        horizontal = traceCreateRenderEffect {
          createGlassBlurRenderEffectWithInput(
            horizontal = true,
            progressive = progressive,
            input = null,
            clampToMaterial = clampToMaterial,
          )
        },
        vertical = traceCreateRenderEffect {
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
      progressiveBlurHorizontalShader ?: traceCreateRenderEffect {
        createGlassBlurRenderEffectWithInput(
          horizontal = true,
          progressive = true,
          input = null,
          clampToMaterial = clampToMaterial,
        )
      }.also { progressiveBlurHorizontalShader = it }
    } else {
      blurHorizontalShader ?: traceCreateRenderEffect {
        createGlassBlurRenderEffectWithInput(
          horizontal = true,
          progressive = false,
          input = null,
          clampToMaterial = clampToMaterial,
        )
      }.also { blurHorizontalShader = it }
    }
    val verticalShader = if (progressive) {
      progressiveBlurVerticalShader ?: traceCreateRenderEffect {
        createGlassBlurRenderEffectWithInput(
          horizontal = false,
          progressive = true,
          input = null,
          clampToMaterial = clampToMaterial,
        )
      }.also { progressiveBlurVerticalShader = it }
    } else {
      blurVerticalShader ?: traceCreateRenderEffect {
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

  private fun <K : Any> interactionSlot(effect: () -> PlatformRuntimeEffect) =
    InteractionEffectSlot<K> {
      traceCreateRenderEffect {
        createMutableRuntimeShaderRenderEffect(
          effect = effect(),
          shaderNames = arrayOf(GLASS_CONTENT_SHADER_NAME),
          inputs = arrayOf(null),
        )
      }
    }

  private fun traceCreateRenderEffect(
    block: () -> MutableRuntimeShaderRenderEffect,
  ): MutableRuntimeShaderRenderEffect =
    trace(GlassTraceSection.CreateRenderEffect) {
      runtimeEffectFactory.create(block)
    }
}

internal fun interface GlassRuntimeEffectFactory {
  fun create(
    block: () -> MutableRuntimeShaderRenderEffect,
  ): MutableRuntimeShaderRenderEffect
}

internal object PlatformGlassRuntimeEffectFactory : GlassRuntimeEffectFactory {
  override fun create(
    block: () -> MutableRuntimeShaderRenderEffect,
  ): MutableRuntimeShaderRenderEffect = block()
}

internal data class GlassStageRecordCounts(
  val source: Int,
  val blur: Int,
  val depth: Int,
  val optical: Int,
  val detail: Int,
  val rim: Int,
)

@OptIn(InternalHazeApi::class)
internal data class GlassRenderEffects(
  val blur: GlassBlurRenderEffects?,
  val optical: PlatformRenderEffect,
  val refractionDetail: GlassRefractionDetailRenderEffect?,
  val rim: PlatformRenderEffect?,
)

@Poko
internal class GlassFusedEffectKey(
  val blur: GlassBlurEffectKey?,
  val depth: Float,
  val optical: GlassOpticalEffectKey,
  val detail: GlassRefractionDetailEffectKey?,
  val interaction: GlassInteractionUniforms?,
  val backdropBackground: Color?,
  val backdropMergedBackground: GlassMergedField?,
)

/**
 * Whether a [GlassFusedEffectKey] built from these components would equal this one, without
 * building it. Every component of the key is compared, and floats as the generated `equals` does,
 * so `NaN` equals itself and `-0f` differs from `0f`.
 */
internal fun GlassFusedEffectKey.matches(
  blur: GlassBlurEffectKey?,
  depth: Float,
  optical: GlassOpticalEffectKey,
  detail: GlassRefractionDetailEffectKey?,
  interaction: GlassInteractionUniforms?,
  backdropBackground: Color?,
  backdropMergedBackground: GlassMergedField?,
): Boolean = this.blur == blur &&
  this.depth.compareTo(depth) == 0 &&
  this.optical == optical &&
  this.detail == detail &&
  this.interaction == interaction &&
  this.backdropBackground == backdropBackground &&
  this.backdropMergedBackground == backdropMergedBackground

@Poko
internal class GlassDepthInputKey(
  val blur: GlassBlurEffectKey?,
  val depth: Float,
  val interactionOptics: Boolean = false,
  val sharpDetail: Boolean = false,
  val backdropBackground: Color? = null,
  val backdropMergedBackground: GlassMergedField? = null,
  /** The merged backdrop background samples the field relative to this origin. */
  val backdropMergedOrigin: Offset? = null,
  val merged: Boolean = false,
  val cornerShader: GlassCornerShader = GlassCornerShader.Circular,
  val coverageOutset: Boolean = false,
  /** Continuous corners drawn by [GlassShaders.buildFusedWithCircularOptics]. */
  val circularOptics: Boolean = false,
)

internal fun GlassFusedEffectKey.depthInputKey(
  interactionOptics: Boolean,
  cornerShader: GlassCornerShader = glassCornerShader(optical.cornerRadii, optical.coordinates.materialSize, optical.mergedField),
) = GlassDepthInputKey(
  blur = blur,
  depth = depth,
  interactionOptics = interactionOptics,
  sharpDetail = detail != null,
  backdropBackground = backdropBackground,
  backdropMergedBackground = backdropMergedBackground,
  backdropMergedOrigin = backdropMergedBackground?.let { optical.coordinates.materialOrigin },
  merged = optical.mergedField != null,
  cornerShader = cornerShader,
  coverageOutset = optical.coordinates.pixelAligned,
  circularOptics = optical.circularCornerOptics && cornerShader.isContinuous,
)

private class FusedDepthInputShaders(
  val progressive: Boolean,
  val clampToMaterial: Boolean,
  val horizontal: MutableRuntimeShaderRenderEffect,
  val vertical: MutableRuntimeShaderRenderEffect,
)

@OptIn(InternalHazeApi::class)
internal data class GlassRefractionDetailRenderEffect(
  val key: GlassRefractionDetailEffectKey,
  val effect: PlatformRenderEffect,
  val coverageEffect: PlatformRenderEffect,
)

@OptIn(InternalHazeApi::class)
internal data class GlassBlurRenderEffects(
  val key: GlassBlurEffectKey,
  val native: PlatformRenderEffect?,
  val horizontal: PlatformRenderEffect?,
  val vertical: PlatformRenderEffect?,
)

internal expect fun createGlassDepthInputRenderEffect(
  sharp: PlatformRenderEffect?,
  blur: PlatformRenderEffect?,
  depth: Float,
): PlatformRenderEffect?

internal fun createFusedGlassRenderEffect(
  input: PlatformRenderEffect? = null,
  interactionOptics: Boolean = false,
  sharpDetail: Boolean = true,
  merged: Boolean = false,
  cornerShader: GlassCornerShader = GlassCornerShader.Circular,
  coverageOutset: Boolean = false,
  circularOptics: Boolean = false,
): MutableRuntimeShaderRenderEffect = createMutableRuntimeShaderRenderEffect(
  effect = fusedGlassRuntimeEffect(interactionOptics, sharpDetail, merged)[cornerShader, coverageOutset, circularOptics],
  shaderNames = arrayOf(GLASS_CONTENT_SHADER_NAME),
  inputs = arrayOf(input),
)

private fun fusedGlassRuntimeEffect(
  interactionOptics: Boolean,
  sharpDetail: Boolean,
  merged: Boolean,
) = when {
  // Interaction optics are not merged, so a merged field always uses the non-interactive variants.
  merged && sharpDetail -> GLASS_MERGED_FUSED_EFFECT
  merged -> GLASS_MERGED_NO_DETAIL_FUSED_EFFECT
  interactionOptics && sharpDetail -> GLASS_INTERACTION_OPTICS_FUSED_EFFECT
  interactionOptics -> GLASS_INTERACTION_OPTICS_NO_DETAIL_FUSED_EFFECT
  sharpDetail -> GLASS_FUSED_EFFECT
  else -> GLASS_NO_DETAIL_FUSED_EFFECT
}

internal fun createGlassBlurRenderEffectWithInput(
  horizontal: Boolean,
  progressive: Boolean,
  input: PlatformRenderEffect?,
  clampToMaterial: Boolean = false,
): MutableRuntimeShaderRenderEffect = createMutableRuntimeShaderRenderEffect(
  effect = (if (progressive) GLASS_PROGRESSIVE_BLUR_EFFECT else GLASS_BLUR_EFFECT)[horizontal, clampToMaterial],
  shaderNames = arrayOf(GLASS_CONTENT_SHADER_NAME),
  inputs = arrayOf(input),
)

internal expect val supportsFusedGlassRenderEffect: Boolean

/** Whether an offscreen [GraphicsLayer] keeps its pixels between frames until it is re-recorded. */
internal expect val retainsOffscreenGlassLayers: Boolean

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

private fun createRefractionDetailRenderEffect(
  interactive: Boolean,
  coverageOnly: Boolean,
  merged: Boolean = false,
  cornerShader: GlassCornerShader = GlassCornerShader.Circular,
  coverageOutset: Boolean = false,
  input: PlatformRenderEffect? = null,
  circularOptics: Boolean = false,
): MutableRuntimeShaderRenderEffect =
  createMutableRuntimeShaderRenderEffect(
    effect = when {
      // Interaction stages are not merged, so a merged field uses the non-interactive variants.
      merged && coverageOnly -> GLASS_MERGED_REFRACTION_DETAIL_COVERAGE_EFFECT
      merged -> GLASS_MERGED_REFRACTION_DETAIL_EFFECT
      interactive && coverageOnly -> GLASS_INTERACTION_REFRACTION_DETAIL_COVERAGE_EFFECT
      interactive -> GLASS_INTERACTION_REFRACTION_DETAIL_EFFECT
      coverageOnly -> GLASS_REFRACTION_DETAIL_COVERAGE_EFFECT
      else -> GLASS_REFRACTION_DETAIL_EFFECT
    }[cornerShader, coverageOutset, circularOptics],
    shaderNames = arrayOf(GLASS_CONTENT_SHADER_NAME),
    inputs = arrayOf(input),
  )

internal fun createRetainedGlassRimRenderEffect(
  merged: Boolean = false,
  cornerShader: GlassCornerShader = GlassCornerShader.Circular,
): MutableRuntimeShaderRenderEffect =
  createMutableRuntimeShaderRenderEffect(
    effect = (if (merged) GLASS_MERGED_RIM_EFFECT else GLASS_RIM_EFFECT)[cornerShader],
    shaderNames = arrayOf(GLASS_CONTENT_SHADER_NAME),
    inputs = arrayOf(null),
  )

internal fun RuntimeShaderUniformProvider.setGlassBlurUniforms(
  key: GlassBlurEffectKey,
  kernel: SemanticBlurKernel,
  sampleWidth: Float,
  sampleHeight: Float,
  mask: Shader? = null,
) {
  setFloatUniform("sampleSize", sampleWidth, sampleHeight)
  setFloatUniform("sourceIsOpaque", if (key.sourceIsOpaque) 1f else 0f)
  val tapBounds = key.tapBounds
  if (tapBounds != null) {
    // A progressive key's mask origin is this material origin too.
    setFloatUniform("materialOrigin", tapBounds.left, tapBounds.top)
    setFloatUniform("materialSize", tapBounds.width, tapBounds.height)
  } else {
    setFloatUniform(
      "materialOrigin",
      key.maskOrigin.x,
      key.maskOrigin.y,
    )
  }
  if (key.progressive != null) {
    setFloatUniform("maskCoordinateScale", key.maskCoordinateScale)
  }
  setFloatUniform("centerWeight", kernel.centerWeight)
  repeat(SemanticBlurKernel.MAX_TAP_PAIRS) { index ->
    val tap = kernel.taps.getOrNull(index)
    setFloatUniform("offset$index", tap?.offsetPx ?: 0f)
    setFloatUniform("weight$index", tap?.weight ?: 0f)
  }
  mask?.let { setChildShader("mask", it) }
}

/**
 * A shader family compiled lazily per variant: circular or continuous corners, and with or without
 * the edge coverage outset (#1775), which only surfaces covering their node-bound edges compile.
 * Fused programs also have continuous corners with circular optics (#1766), from [circularOpticsSource].
 */
private class GlassProgram(
  private val circularOpticsSource: ((overlapping: Boolean, coverageOutset: Boolean) -> String)? = null,
  private val source: (corners: GlassCornerShader, coverageOutset: Boolean) -> String,
) {
  private val circular by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(source(GlassCornerShader.Circular, false)) }
  private val circularOutset by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(source(GlassCornerShader.Circular, true)) }
  private val continuous by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(source(GlassCornerShader.Continuous, false)) }
  private val continuousOutset by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(source(GlassCornerShader.Continuous, true)) }
  private val overlapping by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(source(GlassCornerShader.Overlapping, false)) }
  private val overlappingOutset by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(source(GlassCornerShader.Overlapping, true)) }
  private val circularOptics by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(checkNotNull(circularOpticsSource)(false, false)) }
  private val circularOpticsOutset by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(checkNotNull(circularOpticsSource)(false, true)) }
  private val overlappingCircularOptics by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(checkNotNull(circularOpticsSource)(true, false)) }
  private val overlappingCircularOpticsOutset by lazy(LazyThreadSafetyMode.NONE) { createRuntimeEffect(checkNotNull(circularOpticsSource)(true, true)) }

  operator fun get(
    corners: GlassCornerShader,
    coverageOutset: Boolean = false,
    circularOptics: Boolean = false,
  ): PlatformRuntimeEffect = when (corners) {
    GlassCornerShader.Circular -> if (coverageOutset) circularOutset else circular
    GlassCornerShader.Continuous -> when {
      circularOptics -> if (coverageOutset) circularOpticsOutset else this.circularOptics
      coverageOutset -> continuousOutset
      else -> continuous
    }
    GlassCornerShader.Overlapping -> when {
      circularOptics -> if (coverageOutset) overlappingCircularOpticsOutset else overlappingCircularOptics
      coverageOutset -> overlappingOutset
      else -> overlapping
    }
  }
}

private fun fusedProgram(interactionOptics: Boolean = false, sharpDetail: Boolean = true, merged: Boolean = false) =
  GlassProgram({ overlapping, outset -> GlassShaders.buildFusedWithCircularOptics(interactionOptics, sharpDetail, merged, outset, overlapping) }) { corners, outset ->
    GlassShaders.buildFused(interactionOptics, sharpDetail, merged, corners.isContinuous, outset, corners.isOverlapping)
  }

/** A blur pass's variants, each compiled on first use; only pixel-aligned surfaces clamp taps to their material. */
private class GlassBlurProgram(private val progressive: Boolean) {
  private val effects = arrayOfNulls<PlatformRuntimeEffect>(4)

  operator fun get(horizontal: Boolean, clampToMaterial: Boolean): PlatformRuntimeEffect {
    val index = (if (horizontal) 1 else 0) + (if (clampToMaterial) 2 else 0)
    return effects[index] ?: createRuntimeEffect(
      GlassShaders.buildBlur(horizontal = horizontal, progressive = progressive, clampToMaterial = clampToMaterial),
    ).also { effects[index] = it }
  }
}

private val GLASS_BLUR_EFFECT = GlassBlurProgram(progressive = false)
private val GLASS_PROGRESSIVE_BLUR_EFFECT = GlassBlurProgram(progressive = true)

/** The circular radii [GlassShaders.buildFusedWithCircularOptics] and its detail program use for optics. */
internal fun RuntimeShaderUniformProvider.setCircularOpticsUniforms(
  radii: CornerRadii,
  field: GlassMergedField?,
  scratch: MergedFieldUniformScratch = MergedFieldUniformScratch(),
) {
  setFloatUniform("circularCornerRadii", radii.topLeft, radii.topRight, radii.bottomRight, radii.bottomLeft)
  field ?: return
  val member = scratch.floats(MergedFieldUniformScratch.CIRCULAR_RADII, MAX_GLASS_MERGED_MEMBERS * 4)
  field.members.forEachIndexed { index, it ->
    val offset = index * 4
    member[offset] = it.cornerRadii.topLeft
    member[offset + 1] = it.cornerRadii.topRight
    member[offset + 2] = it.cornerRadii.bottomRight
    member[offset + 3] = it.cornerRadii.bottomLeft
  }
  setFloatUniform("memberCircularRadii", member)
}

private val GLASS_FUSED_EFFECT = fusedProgram()
private val GLASS_INTERACTION_OPTICS_FUSED_EFFECT = fusedProgram(interactionOptics = true)
private val GLASS_NO_DETAIL_FUSED_EFFECT = fusedProgram(sharpDetail = false)
private val GLASS_INTERACTION_OPTICS_NO_DETAIL_FUSED_EFFECT = fusedProgram(interactionOptics = true, sharpDetail = false)
private val GLASS_OPTICAL_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildOptical(continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_INTERACTION_OPTICAL_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildOptical(interactive = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_REFRACTION_DETAIL_EFFECT = GlassProgram({ overlapping, outset -> GlassShaders.buildRefractionDetailWithCircularOptics(coverageOutset = outset, overlapping = overlapping) }) { corners, outset ->
  GlassShaders.buildRefractionDetail(continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping)
}
private val GLASS_REFRACTION_DETAIL_COVERAGE_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildRefractionDetail(coverageOnly = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_INTERACTION_REFRACTION_DETAIL_EFFECT = GlassProgram({ overlapping, outset -> GlassShaders.buildRefractionDetailWithCircularOptics(interactive = true, coverageOutset = outset, overlapping = overlapping) }) { corners, outset ->
  GlassShaders.buildRefractionDetail(interactive = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping)
}
private val GLASS_INTERACTION_REFRACTION_DETAIL_COVERAGE_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildRefractionDetail(interactive = true, coverageOnly = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_INTERACTION_LIGHTING_EFFECT = GlassProgram { corners, _ -> GlassShaders.buildInteractionLighting(continuous = corners.isContinuous, overlapping = corners.isOverlapping) }
private val GLASS_INTERACTION_OUTPUT_EFFECT by lazy(LazyThreadSafetyMode.NONE) {
  createRuntimeEffect(GlassShaders.buildInteractionOutputComposite())
}
private val GLASS_RIM_EFFECT = GlassProgram { corners, _ -> GlassShaders.buildRim(continuous = corners.isContinuous, overlapping = corners.isOverlapping) }
private val GLASS_MERGED_FUSED_EFFECT = fusedProgram(merged = true)
private val GLASS_MERGED_NO_DETAIL_FUSED_EFFECT = fusedProgram(sharpDetail = false, merged = true)
private val GLASS_MERGED_OPTICAL_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildOptical(merged = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_MERGED_REFRACTION_DETAIL_EFFECT = GlassProgram({ overlapping, outset -> GlassShaders.buildRefractionDetailWithCircularOptics(merged = true, coverageOutset = outset, overlapping = overlapping) }) { corners, outset ->
  GlassShaders.buildRefractionDetail(merged = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping)
}
private val GLASS_MERGED_REFRACTION_DETAIL_COVERAGE_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildRefractionDetail(coverageOnly = true, merged = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_MERGED_RIM_EFFECT = GlassProgram { corners, _ -> GlassShaders.buildRim(merged = true, continuous = corners.isContinuous, overlapping = corners.isOverlapping) }
private val GLASS_MERGED_INTERACTION_LIGHTING_EFFECT = GlassProgram { corners, _ -> GlassShaders.buildInteractionLighting(merged = true, continuous = corners.isContinuous, overlapping = corners.isOverlapping) }

internal fun RuntimeShaderUniformProvider.setOpticalUniforms(
  key: GlassOpticalEffectKey,
  scratch: MergedFieldUniformScratch = MergedFieldUniformScratch(),
) {
  setCommonUniforms(
    key.coordinates,
    key.sampleStepPx,
    key.edgeSoftnessPx,
    key.cornerRadii,
    continuousCorners(key.cornerRadii, key.mergedField),
  )
  setCaptureBoundsUniform(key.coordinates.captureBounds)
  setFloatUniform("refractionStrength", key.refractionStrength)
  setFloatUniform("refractionFoldStrength", key.refractionFoldStrength)
  setFloatUniform("ambientResponse", key.ambientResponse)
  setFloatUniform("refractionHeight", key.refractionHeightPx)
  setFloatUniform("edgeRefractionWidth", key.edgeRefractionWidthPx)
  setFloatUniform("chromaticAberrationStrength", key.chromaticAberrationStrength)
  setFloatUniform("surfaceProfile", key.surfaceProfile)
  setFloatUniform("chromaticAberrationMode", key.chromaticAberrationMode)
  setFloatUniform("contrast", key.contrast)
  setFloatUniform("whitePoint", key.whitePoint)
  setFloatUniform("chromaMultiplier", key.chromaMultiplier)
  setFloatUniform("refractionScale", key.refractionScalePx)
  setFloatUniform("contentNormalBlend", key.contentNormalBlend)
  setFloatUniform("fresnelExponent", key.fresnelExponent)
  setColorUniform("tintColor", key.tint)
  key.mergedField?.let { setMergedFieldUniforms(it, includeTint = true, includeOptics = true, scratch = scratch) }
}

internal fun RuntimeShaderUniformProvider.setInteractiveOpticalUniforms(
  key: GlassOpticalEffectKey,
  interaction: GlassInteractionUniforms,
  scratch: MergedFieldUniformScratch,
) {
  setOpticalUniforms(key, scratch)
  setInteractionOpticalUniforms(interaction)
}

internal fun RuntimeShaderUniformProvider.setFusedUniforms(
  optical: GlassOpticalEffectKey,
  detail: GlassRefractionDetailEffectKey?,
  interaction: GlassInteractionUniforms?,
  circularOptics: Boolean,
  scratch: MergedFieldUniformScratch,
) {
  setOpticalUniforms(optical, scratch)
  // Both keys come from the same render params; the optical stage already supplied the shared fields.
  detail?.let { setRefractionDetailOnlyUniforms(it) }
  if (interaction != null) {
    setInteractionOpticalUniforms(interaction)
    setFloatUniform("interactionOpticalActive", if (interaction.hasOptics) 1f else 0f)
  }
  if (circularOptics) setCircularOpticsUniforms(optical.cornerRadii, optical.mergedField, scratch)
}

internal fun RuntimeShaderUniformProvider.setRefractionDetailUniforms(
  key: GlassRefractionDetailEffectKey,
  scratch: MergedFieldUniformScratch = MergedFieldUniformScratch(),
) {
  setCommonUniforms(
    key.sampleSize,
    key.materialOrigin,
    key.materialSize,
    key.sampleStepPx,
    key.edgeSoftnessPx,
    key.cornerRadii,
    continuousCorners(key.cornerRadii, key.mergedField),
  )
  setCaptureBoundsUniform(key.captureBounds)
  setFloatUniform("refractionStrength", key.refractionStrength)
  setFloatUniform("refractionFoldStrength", key.refractionFoldStrength)
  setFloatUniform("refractionHeight", key.refractionHeightPx)
  setFloatUniform("edgeRefractionWidth", key.edgeRefractionWidthPx)
  setFloatUniform("refractionScale", key.refractionScalePx)
  setFloatUniform("surfaceProfile", key.surfaceProfile)
  setRefractionDetailOnlyUniforms(key)
  key.mergedField?.let { setMergedFieldUniforms(it, includeOptics = true, scratch = scratch) }
}

private fun RuntimeShaderUniformProvider.setRefractionDetailOnlyUniforms(key: GlassRefractionDetailEffectKey) {
  setFloatUniform("detailWidth", key.detailWidthPx)
  setFloatUniform("detailIntensity", key.detailIntensity)
  setFloatUniform("detailVisibility", key.detailVisibility)
}

internal fun RuntimeShaderUniformProvider.setRefractionDetailStageUniforms(
  key: GlassRefractionDetailEffectKey,
  interaction: GlassInteractionUniforms?,
  scratch: MergedFieldUniformScratch,
  circularOptics: Boolean = false,
) {
  setRefractionDetailUniforms(key, scratch)
  if (interaction != null) setInteractionDetailUniforms(interaction)
  if (circularOptics) setCircularOpticsUniforms(key.cornerRadii, key.mergedField, scratch)
}

internal fun RuntimeShaderUniformProvider.setRimUniforms(
  key: GlassRimEffectKey,
  scratch: MergedFieldUniformScratch = MergedFieldUniformScratch(),
  rasterized: Boolean = false,
) {
  setCommonUniforms(
    key.coordinates,
    key.sampleStepPx,
    key.edgeSoftnessPx,
    key.cornerRadii,
    continuousCorners(key.cornerRadii, key.mergedField),
  )
  setFloatUniform("specularIntensity", key.specularIntensity)
  setColorUniform("edgeShadow", key.edgeShadow)
  setFloatUniform("specularExponent", key.specularExponent)
  val mergedField = key.mergedField
  if (mergedField != null) {
    // Each member lights its own part of the field.
    val positions = scratch.floats(MergedFieldUniformScratch.STATIC_LIGHT_POSITIONS, MAX_GLASS_MERGED_MEMBERS * 2)
    mergedField.members.forEachIndexed { index, member ->
      positions[index * 2] = member.staticLightPosition.x
      positions[index * 2 + 1] = member.staticLightPosition.y
    }
    setFloatUniform("memberStaticLightPositions", positions)
  } else {
    setFloatUniform("lightPosition", key.lightPosition.x, key.lightPosition.y)
  }
  setFloatUniform("rimHighlightIntensity", key.rimHighlight.intensity)
  setFloatUniform("rimHighlightWidth", key.rimHighlight.widthPx)
  setFloatUniform("rimHighlightSides", key.rimHighlight.sides)
  setColorUniform("edgeOutline", key.edgeOutline.color)
  setFloatUniform("edgeOutlineWidth", key.edgeOutline.widthPx)
  setFloatUniform("edgeOutlineTopAndBottomStrength", key.edgeOutline.topAndBottomStrength)
  setFloatUniform("coversNodeBoundEdges", if (key.coordinates.pixelAligned) 1f else 0f)
  if (mergedField != null) {
    setMergedFieldUniforms(mergedField, scratch = scratch)
  } else {
    val physicalPixelWidth = key.sampleStepPx * 0.5f
    // A RenderEffect can rasterize before presentation scales it up.
    val outlinePixelWidth = if (rasterized) physicalPixelWidth.coerceAtLeast(1f) else physicalPixelWidth
    setFloatUniform("outlinePixelWidth", outlinePixelWidth)
  }
}

private fun RuntimeShaderUniformProvider.setInteractionOpticalUniforms(
  uniforms: GlassInteractionUniforms,
) {
  setInteractionPositionUniforms(uniforms)
  setFloatUniform("interactionRefractionMultiplier", uniforms.refractionMultiplier)
  setFloatUniform("interactionWhitePointDelta", uniforms.whitePointDelta)
}

private fun RuntimeShaderUniformProvider.setInteractionDetailUniforms(
  uniforms: GlassInteractionUniforms,
) {
  setInteractionPositionUniforms(uniforms)
  setFloatUniform("interactionRefractionMultiplier", uniforms.refractionMultiplier)
}

internal fun RuntimeShaderUniformProvider.setInteractionLightingUniforms(
  key: GlassInteractionLightingKey,
  uniforms: GlassInteractionUniforms,
  scratch: MergedFieldUniformScratch = MergedFieldUniformScratch(),
) {
  setFloatUniform("materialOrigin", key.coordinates.materialOrigin.x, key.coordinates.materialOrigin.y)
  setFloatUniform("materialSize", key.coordinates.materialSize.width, key.coordinates.materialSize.height)
  setFloatUniform("edgeSoftness", key.edgeSoftnessPx)
  setCornerUniforms(key.cornerRadii, continuousCorners(key.cornerRadii, key.mergedField))
  val field = key.mergedField
  if (field != null) {
    setMergedFieldUniforms(field, includeLighting = true, scratch = scratch)
  } else {
    setInteractionPositionUniforms(uniforms)
    setFloatUniform("interactionLightingIntensity", uniforms.lightingIntensity)
  }
}

internal fun RuntimeShaderUniformProvider.setInteractionOutputUniforms(
  uniforms: GlassInteractionUniforms,
  featherWidth: Float,
) {
  setInteractionPositionUniforms(uniforms)
  setFloatUniform("featherWidth", featherWidth)
}

private fun RuntimeShaderUniformProvider.setInteractionPositionUniforms(
  uniforms: GlassInteractionUniforms,
) {
  setFloatUniform("interactionPosition", uniforms.position.x, uniforms.position.y)
  setFloatUniform("interactionRadius", uniforms.radiusPx)
}

private fun RuntimeShaderUniformProvider.setCommonUniforms(
  coordinates: GlassCoordinates,
  sampleStepPx: Float,
  edgeSoftnessPx: Float,
  cornerRadii: CornerRadii,
  continuous: Boolean,
) {
  setCommonUniforms(
    coordinates.sampleSize,
    coordinates.materialOrigin,
    coordinates.materialSize,
    sampleStepPx,
    edgeSoftnessPx,
    cornerRadii,
    continuous,
  )
}

private fun RuntimeShaderUniformProvider.setCommonUniforms(
  sampleSize: Size,
  materialOrigin: Offset,
  materialSize: Size,
  sampleStepPx: Float,
  edgeSoftnessPx: Float,
  cornerRadii: CornerRadii,
  continuous: Boolean,
) {
  setFloatUniform("sampleSize", sampleSize.width, sampleSize.height)
  setFloatUniform("materialOrigin", materialOrigin.x, materialOrigin.y)
  setFloatUniform("materialSize", materialSize.width, materialSize.height)
  setFloatUniform("sampleStep", sampleStepPx)
  setFloatUniform("edgeSoftness", edgeSoftnessPx)
  setCornerUniforms(cornerRadii, continuous)
}

/**
 * Only the optical and refraction-detail programs that cover node-bound edges declare
 * `captureBounds`; the rim never does, and Android rejects undeclared uniforms.
 */
private fun RuntimeShaderUniformProvider.setCaptureBoundsUniform(bounds: Rect?) {
  bounds?.let { setFloatUniform("captureBounds", it.left, it.top, it.right, it.bottom) }
}

/**
 * Uploads `cornerRadii`: radii for the circular variant, exactly as before continuous corners,
 * and corner extents for the continuous one. Only the continuous variant declares
 * `cornerExponents`, and Android rejects undeclared uniforms.
 */
private fun RuntimeShaderUniformProvider.setCornerUniforms(radii: CornerRadii, continuous: Boolean) {
  val uploaded = if (continuous) radii.extents() else radii
  setFloatUniform("cornerRadii", uploaded.topLeft, uploaded.topRight, uploaded.bottomRight, uploaded.bottomLeft)
  if (!continuous) return
  setFloatUniform(
    "cornerExponents",
    continuousCornerExponent(radii.topLeftSmoothing),
    continuousCornerExponent(radii.topRightSmoothing),
    continuousCornerExponent(radii.bottomRightSmoothing),
    continuousCornerExponent(radii.bottomLeftSmoothing),
  )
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

internal inline fun <T : Any> requireRetainedStage(
  value: T?,
  onUnavailable: () -> Unit,
): T? {
  if (value == null) {
    onUnavailable()
  }
  return value
}

internal inline fun requireDrawableMaterialSize(
  size: Size,
  onUnavailable: () -> Unit,
): Size? {
  if (!size.isDrawable()) {
    onUnavailable()
    return null
  }
  return size
}

/**
 * The scale factor at which this render blurs a reduced copy of its source, drawn by
 * [recordLayerBlurDepthInput], or 0 to chain the platform blur and depth mix into the fused effect.
 *
 * Only a wide blur that the platform would itself downsample takes it: the platform blur halves its
 * input until the blur is small, blurs, re-expands it and then mixes it with the sharp source, a pass
 * each. Drawing a reduced copy, and the re-expansion and mix in the optical layer's own content pass,
 * saves those passes.
 */
internal fun GlassPreparedRender.resolveLayerBlurFactor(): Float =
  params.resolveLayerBlurFactor(blurKey?.plan, refractionDetailActive = refractionDetailKey != null)

/** [GlassPreparedRender.resolveLayerBlurFactor] before the render is prepared, for its layer plan. */
internal fun GlassRenderParams.resolveLayerBlurFactor(
  blurPlan: SemanticBlurPlan?,
  refractionDetailActive: Boolean,
): Float {
  val plan = blurPlan ?: return 0f
  val targetSigma = layerBlurSigmaPx
  if (targetSigma <= 0f || refractionDetailActive || depth <= 0.0001f) return 0f
  if (plan.isIdentity || !plan.usesNativeWideBlur || progressive != null) return 0f
  // Margin cells repeat the capture's edges inside the sample; keep the platform chain there.
  if (!coordinates.capturesWholeSample()) return 0f
  val factor = plan.sigmaPx / targetSigma
  return if (factor > 1f) factor else 0f
}

/** The size of the reduced copy a [GlassPreparedRender.layerBlurFactor] render blurs. */
internal fun IntSize.reducedForLayerBlur(factor: Float): IntSize = IntSize(
  ceil(width / factor).toInt().coerceAtLeast(1),
  ceil(height / factor).toInt().coerceAtLeast(1),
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
