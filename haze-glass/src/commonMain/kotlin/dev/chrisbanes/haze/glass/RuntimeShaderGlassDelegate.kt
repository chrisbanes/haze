// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.IntSize
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.MutableRuntimeShaderRenderEffect
import dev.chrisbanes.haze.PlatformRenderEffect
import dev.chrisbanes.haze.PlatformRuntimeEffect
import dev.chrisbanes.haze.Poko
import dev.chrisbanes.haze.RuntimeShaderUniformProvider
import dev.chrisbanes.haze.createMutableRuntimeShaderRenderEffect
import dev.chrisbanes.haze.createRuntimeEffect
import kotlin.math.ceil

internal const val GLASS_CONTENT_SHADER_NAME = "content"

/**
 * A Glass delegate that renders through runtime shaders. Each platform supplies one through
 * [createRuntimeShaderGlassDelegate]: a fused effect on Android, retained stages on Skiko.
 */
internal interface RuntimeShaderGlassDelegate : GlassRuntimeEffect.Delegate {
  val runtimeEffectFactoryForTest: GlassRuntimeEffectFactory
}

internal expect fun createRuntimeShaderGlassDelegate(
  effect: GlassRuntimeEffect,
  runtimeEffectFactory: GlassRuntimeEffectFactory,
): RuntimeShaderGlassDelegate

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

internal fun createRefractionDetailRenderEffect(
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
internal class GlassProgram(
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
internal val GLASS_INTERACTION_OPTICAL_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildOptical(interactive = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
private val GLASS_REFRACTION_DETAIL_EFFECT = GlassProgram({ overlapping, outset -> GlassShaders.buildRefractionDetailWithCircularOptics(coverageOutset = outset, overlapping = overlapping) }) { corners, outset ->
  GlassShaders.buildRefractionDetail(continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping)
}
private val GLASS_REFRACTION_DETAIL_COVERAGE_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildRefractionDetail(coverageOnly = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
internal val GLASS_INTERACTION_REFRACTION_DETAIL_EFFECT = GlassProgram({ overlapping, outset -> GlassShaders.buildRefractionDetailWithCircularOptics(interactive = true, coverageOutset = outset, overlapping = overlapping) }) { corners, outset ->
  GlassShaders.buildRefractionDetail(interactive = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping)
}
internal val GLASS_INTERACTION_REFRACTION_DETAIL_COVERAGE_EFFECT = GlassProgram { corners, outset -> GlassShaders.buildRefractionDetail(interactive = true, coverageOnly = true, continuous = corners.isContinuous, coverageOutset = outset, overlapping = corners.isOverlapping) }
internal val GLASS_INTERACTION_LIGHTING_EFFECT = GlassProgram { corners, _ -> GlassShaders.buildInteractionLighting(continuous = corners.isContinuous, overlapping = corners.isOverlapping) }
internal val GLASS_INTERACTION_OUTPUT_EFFECT by lazy(LazyThreadSafetyMode.NONE) {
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
internal val GLASS_MERGED_INTERACTION_LIGHTING_EFFECT = GlassProgram { corners, _ -> GlassShaders.buildInteractionLighting(merged = true, continuous = corners.isContinuous, overlapping = corners.isOverlapping) }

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
