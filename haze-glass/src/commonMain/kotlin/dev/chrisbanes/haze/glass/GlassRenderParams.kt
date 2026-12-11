// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.geometry.lerp as lerpOffset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp as lerpDp
import androidx.compose.ui.unit.roundToIntSize
import androidx.compose.ui.util.lerp
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.Poko
import dev.chrisbanes.haze.scaledContentScale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

private const val MAX_REFRACTION_DISPLACEMENT_PX = 16_384f

/**
 * Working-space placement of a Glass surface. [scaleFactor] scales optics. A [pixelAligned] surface
 * places its material on whole working pixels, capturing and presenting with the per-axis
 * [captureScale], and extends its coverage [EDGE_COVERAGE_OUTSET] working pixels past the
 * material; others use [scaleFactor] on both axes. [captureBounds] is the part of a pixel-aligned
 * sample the captured layer covers; the sample may add a margin around it.
 */
internal data class GlassCoordinates(
  val sampleSize: Size,
  val materialOrigin: Offset,
  val materialSize: Size,
  val scaleFactor: Float,
  val captureScale: ScaleFactor = ScaleFactor(scaleFactor, scaleFactor),
  val pixelAligned: Boolean = false,
  val captureBounds: Rect? = null,
)

internal fun Size.isDrawable(): Boolean =
  width.isFinite() && height.isFinite() && width > 0f && height > 0f

internal fun Offset.clampTo(size: Size): Offset = Offset(
  x = x.coerceIn(0f, size.width),
  y = y.coerceIn(0f, size.height),
)

internal fun GlassCoordinates.withRoundedSampleSize(): GlassCoordinates {
  val rounded = sampleSize.roundToIntSize()
  return copy(sampleSize = Size(rounded.width.toFloat(), rounded.height.toFloat()))
}

@OptIn(InternalHazeApi::class)
internal fun resolveGlassCoordinates(
  layerSize: Size,
  layerOffset: Offset,
  materialSize: Size,
  scaleFactor: Float,
  alignToPixels: Boolean = false,
): GlassCoordinates {
  val scaledMaterial = (materialSize * scaleFactor).roundToIntSize()
  if (
    !alignToPixels || scaledMaterial.width <= 0 || scaledMaterial.height <= 0 ||
    !layerSize.isDrawable() || !layerOffset.isFinite
  ) {
    return GlassCoordinates(
      sampleSize = layerSize * scaleFactor,
      materialOrigin = layerOffset * scaleFactor,
      materialSize = materialSize * scaleFactor,
      scaleFactor = scaleFactor,
    )
  }
  // Whole working pixels at both material edges keep its outermost pixels fully covered (#1775).
  val captureScale = scaledContentScale(materialSize, scaleFactor)
  // Coverage extends this far past the material. The captured layer already holds content there
  // where its sample padding reaches that far; elsewhere, typically at a window edge or without
  // expanded bounds, the sample gains a margin on that side for the capture to fill.
  val outset = EDGE_COVERAGE_OUTSET
  val beforeX = layerOffset.x * captureScale.scaleX
  val beforeY = layerOffset.y * captureScale.scaleY
  val afterX = (layerSize.width - layerOffset.x) * captureScale.scaleX - scaledMaterial.width
  val afterY = (layerSize.height - layerOffset.y) * captureScale.scaleY - scaledMaterial.height
  // A side with a margin rounds outwards, only growing the sample. A side without one rounds
  // inwards, under a pixel short of its padding, so the captured layer covers the sample edge:
  // a sub-pixel sliver there would need a margin cell, which replays the whole source to fill it.
  val originX = roundSampleEdge(beforeX, beforeX < outset, outset)
  val originY = roundSampleEdge(beforeY, beforeY < outset, outset)
  // The sample ends with the captured layer, plus any margin; a material clipped by the layer may
  // extend past it.
  val sampleSize = Size(
    roundSampleEdge(originX + scaledMaterial.width + afterX, afterX < outset, outset),
    roundSampleEdge(originY + scaledMaterial.height + afterY, afterY < outset, outset),
  )
  return GlassCoordinates(
    sampleSize = sampleSize,
    materialOrigin = Offset(originX, originY),
    materialSize = Size(scaledMaterial.width.toFloat(), scaledMaterial.height.toFloat()),
    scaleFactor = scaleFactor,
    captureScale = captureScale,
    pixelAligned = true,
    // A side rounded inwards leaves the layer past the sample, which does not hold that part.
    captureBounds = Rect(
      Offset(originX - beforeX, originY - beforeY),
      Size(layerSize.width * captureScale.scaleX, layerSize.height * captureScale.scaleY),
    ).intersect(Rect(Offset.Zero, sampleSize)),
  )
}

/** Rounds a sample edge [position] outwards past an added [outset] margin, or else inwards. */
private fun roundSampleEdge(position: Float, margin: Boolean, outset: Float): Float =
  if (margin) ceil(position - PIXEL_EPSILON) + outset else floor(position + PIXEL_EPSILON)

/** Whether the captured layer covers the whole sample, so no margin repeats its edges. */
internal fun GlassCoordinates.capturesWholeSample(): Boolean {
  if (!pixelAligned) return true
  val cells = captureCellBounds()
  return cells.left <= 0f && cells.top <= 0f && cells.right >= sampleSize.width && cells.bottom >= sampleSize.height
}

/** Where [layerOffset] lands in working space for a pixel-aligned capture. */
internal fun GlassCoordinates.captureShift(layerOffset: Offset): Offset = Offset(
  materialOrigin.x - layerOffset.x * captureScale.scaleX,
  materialOrigin.y - layerOffset.y * captureScale.scaleY,
)

/** Whole source-padding cells avoid antialiased seams when repeating the capture's edge bands. */
internal fun GlassCoordinates.captureCellBounds(): Rect {
  val bounds = checkNotNull(captureBounds)
  val whole = Rect(
    ceil(bounds.left - PIXEL_EPSILON),
    ceil(bounds.top - PIXEL_EPSILON),
    floor(bounds.right + PIXEL_EPSILON),
    floor(bounds.bottom + PIXEL_EPSILON),
  )
  // Without a complete captured pixel to repeat, preserve its fractional coverage.
  return if (whole.width >= 1f && whole.height >= 1f) whole else bounds
}

/** The node-space offset that presents a pixel-aligned capture with its material origin at the node origin. */
internal fun GlassCoordinates.presentationOffset(): Offset = Offset(
  -materialOrigin.x / captureScale.scaleX,
  -materialOrigin.y / captureScale.scaleY,
)

// Absorbs float error so an exact whole-pixel position does not round up by a pixel.
private const val PIXEL_EPSILON = 0.001f

// Working pixels of coverage past a surface's node-bound edges: upscaling filters across one of them.
internal const val EDGE_COVERAGE_OUTSET = 2f

internal fun calculateGlassSamplePaddingPx(
  blurRadiusPx: Float,
  refractionScale: Float,
  refractionStrength: Float,
  chromaticAberrationStrength: Float,
  edgeSoftnessPx: Float,
  foregroundOutsetPx: Float,
): Float {
  val safeBlurRadius = blurRadiusPx.finiteOrZero()
  val safeRefractionScale = refractionScale.finiteOrZero()
  val safeRefractionStrength = refractionStrength.finiteOrZero()
  val safeChromaticAberration = chromaticAberrationStrength.finiteOrZero()
  val safeEdgeSoftness = edgeSoftnessPx.finiteOrZero()
  val safeForegroundOutset = foregroundOutsetPx.finiteOrZero()
  val displacement = (
    safeRefractionScale * safeRefractionStrength *
      (1f + 0.5f * safeChromaticAberration)
    ).finiteOrZero()
  return (safeBlurRadius + displacement + maxOf(safeEdgeSoftness, safeForegroundOutset))
    .finiteOrZero()
    .coerceAtLeast(0f)
}

private fun Float.finiteOrZero(): Float = if (isFinite()) this else 0f

private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

internal fun effectiveSemanticBlurRadiusPx(radiusPx: Float): Float =
  radiusPx.finiteOrZero().coerceIn(0f, SemanticBlurKernel.MAX_SUPPORTED_RADIUS_PX)

internal fun calculateRefractionDetailWidthPx(
  refractionHeightPx: Float,
  edgeSoftnessPx: Float,
  sampleStepPx: Float,
): Float = minOf(
  refractionHeightPx,
  maxOf(edgeSoftnessPx * 2f, sampleStepPx * 20f),
).coerceAtLeast(0f)

internal fun calculateRefractionDetailVisibility(
  refractionStrength: Float,
  refractionScalePx: Float,
  sampleStepPx: Float,
): Float {
  val displacementFraction = (
    abs(refractionScalePx * refractionStrength) / maxOf(sampleStepPx, 1f)
    ).coerceIn(0f, 1f)
  return displacementFraction * displacementFraction * displacementFraction *
    (displacementFraction * (displacementFraction * 6f - 15f) + 10f)
}

internal sealed interface ResolvedRefractionProfile {
  data object Surface : ResolvedRefractionProfile

  /** A zero width disables edge refraction. */
  @OptIn(InternalHazeApi::class)
  @Poko
  class Edge(val widthPx: Float) : ResolvedRefractionProfile
}

internal data class ResolvedGlassOptics(
  val refractionStrength: Float,
  val refractionFoldStrength: Float,
  val refractionHeightPx: Float,
  val refractionScalePx: Float,
  val depth: Float,
  val blurRadiusPx: Float,
  val progressive: HazeProgressive?,
  val refractionDetailIntensity: Float,
  val refractionProfile: ResolvedRefractionProfile = ResolvedRefractionProfile.Surface,
)

internal fun resolveGlassOptics(
  optics: GlassOptics,
  materialSizePx: Size,
  density: Density,
): ResolvedGlassOptics {
  val shortestSide = materialSizePx.shortestSideDpOrNull(density)
  val authoredBlurRadius = resolveSizeValue(optics.blurRadius, shortestSide, ::lerpDpValue)
  val resolvedBlurRadiusPx = effectiveSemanticBlurRadiusPx(with(density) { authoredBlurRadius.toPx() })
    .coerceAtMost(
      if (optics.progressive == null) {
        SemanticBlurKernel.MAX_SUPPORTED_RADIUS_PX
      } else {
        SemanticBlurKernel.MAX_PROGRESSIVE_RADIUS_PX
      },
    )
  val refractionScalePx = with(density) { optics.refractionDisplacement.toPx() }
  val validShortestSidePx = materialSizePx.minDimension.takeIf { it.isFinite() && it > 0f } ?: 0f
  return ResolvedGlassOptics(
    refractionStrength = optics.refractionStrength,
    refractionFoldStrength = optics.refractionFoldStrength,
    refractionHeightPx = (validShortestSidePx * optics.refractionHeightFraction)
      .coerceIn(0f, validShortestSidePx),
    refractionScalePx = refractionScalePx
      .coerceIn(0f, MAX_REFRACTION_DISPLACEMENT_PX)
      .finiteOrZero(),
    depth = resolveSizeValue(optics.depth, shortestSide, ::lerp),
    blurRadiusPx = resolvedBlurRadiusPx,
    progressive = optics.progressive,
    refractionDetailIntensity = optics.refractionDetailIntensity,
    refractionProfile = when (val profile = optics.refractionProfile) {
      RefractionProfile.Surface -> ResolvedRefractionProfile.Surface
      is RefractionProfile.Edge -> ResolvedRefractionProfile.Edge(
        with(density) { profile.width.toPx() }
          .coerceIn(0f, MAX_REFRACTION_DISPLACEMENT_PX)
          .finiteOrZero(),
      )
    },
  )
}

private fun <T> resolveSizeValue(
  value: OpticalSizeValue<T>,
  shortestSide: Dp?,
  lerp: (T, T, Float) -> T,
): T = when (value) {
  is OpticalSizeValue.Fixed -> value.value
  is OpticalSizeValue.Responsive -> {
    val points = value.points
    val dimension = shortestSide?.value?.takeIf { it.isFinite() && it > 0f }
    if (dimension == null || dimension <= points.first().shortestDimension.value) {
      points.first().value
    } else if (dimension >= points.last().shortestDimension.value) {
      points.last().value
    } else {
      val upperIndex = points.indexOfFirst { it.shortestDimension.value >= dimension }
      val lower = points[upperIndex - 1]
      val upper = points[upperIndex]
      val fraction = smoothstepFeature(
        dimension,
        lower.shortestDimension.value,
        upper.shortestDimension.value,
      )
      lerp(lower.value, upper.value, fraction)
    }
  }
}

private fun smoothstepFeature(value: Float, minimum: Float, maximum: Float): Float {
  val normalized = ((value - minimum) / (maximum - minimum)).coerceIn(0f, 1f)
  return normalized * normalized * (3f - 2f * normalized)
}

private fun lerpDpValue(start: Dp, stop: Dp, fraction: Float): Dp =
  lerpDp(start, stop, fraction)

private fun Size.shortestSideDpOrNull(density: Density): Dp? {
  val densityValue = density.density
  if (!densityValue.isFinite() || densityValue <= 0f || !isDrawable()) return null
  return (minDimension / densityValue).dp
}

internal data class GlassRenderParams(
  val coordinates: GlassCoordinates,
  val refractionStrength: Float,
  val refractionFoldStrength: Float,
  val specularIntensity: Float,
  val edgeShadow: Color,
  val depth: Float,
  val ambientResponse: Float,
  val backgroundColor: Color,
  val tint: Color,
  val edgeSoftnessPx: Float,
  val blurRadiusPx: Float,
  val blurSigmaPx: Float,
  val progressive: HazeProgressive?,
  val refractionHeightPx: Float,
  val chromaticAberrationStrength: Float,
  val surfaceProfile: SurfaceProfile,
  val chromaticAberrationMode: ChromaticAberrationMode,
  val contrast: Float,
  val whitePoint: Float,
  val chromaMultiplier: Float,
  val refractionScalePx: Float,
  val contentNormalBlend: Float,
  val specularExponent: Float,
  val fresnelExponent: Float,
  val cornerRadii: CornerRadii,
  /** Light position resolved from authored Alignment into material-local pixels. */
  val lightPosition: Offset,
  val sampleStepPx: Float,
  val refractionDetailIntensity: Float = GLASS_REFRACTION_DETAIL_INTENSITY,
  val refractionProfile: ResolvedRefractionProfile = ResolvedRefractionProfile.Surface,
  /** Merged members in material-local working pixels, which replace the single rounded rect. */
  val mergedField: GlassMergedField? = null,
  val rimHighlight: GlassRimHighlight = GlassRimHighlight.None,
  val edgeOutline: GlassEdgeOutline = GlassEdgeOutline.None,
  /** See [HazePerformanceMode.usesCircularCornerOptics]. */
  val circularCornerOptics: Boolean = false,
  /** See [HazePerformanceMode.resolveGlassLayerBlurSigma]. */
  val layerBlurSigmaPx: Float = 0f,
)

internal data class GlassBlurEffectKey(
  val plan: SemanticBlurPlan,
  val progressive: HazeProgressive?,
  val maskOrigin: Offset,
  val maskSize: Size,
  val maskCoordinateScale: Float,
  val sourceIsOpaque: Boolean = false,
  /** A pixel-aligned surface's material, which its taps clamp to (#1775); null otherwise. */
  val tapBounds: Rect? = null,
  /** See [HazePerformanceMode.resolveGlassLayerBlurSigma]. */
  val layerBlurSigmaPx: Float = 0f,
)

internal fun GlassRenderParams.blurEffectKey(): GlassBlurEffectKey {
  val sampleSize = coordinates.sampleSize.roundToIntSize()
  val plan = SemanticBlurPlan.createForSigma(
    sampleWidth = sampleSize.width.coerceAtLeast(1),
    sampleHeight = sampleSize.height.coerceAtLeast(1),
    effectiveRadiusPx = blurRadiusPx,
    sigmaPx = blurSigmaPx,
    allowNativeWideBlur = progressive == null,
  )
  return GlassBlurEffectKey(
    plan = plan,
    progressive = progressive,
    maskOrigin = if (progressive != null) coordinates.materialOrigin else Offset.Zero,
    maskSize = if (progressive != null) coordinates.materialSize / coordinates.scaleFactor else Size.Zero,
    maskCoordinateScale = if (progressive != null) 1f / coordinates.scaleFactor else 1f,
    sourceIsOpaque = isSourceOpaque,
    tapBounds = if (coordinates.pixelAligned) Rect(coordinates.materialOrigin, coordinates.materialSize) else null,
    layerBlurSigmaPx = layerBlurSigmaPx,
  )
}

private val GlassRenderParams.isSourceOpaque: Boolean
  get() = mergedField?.isBackgroundOpaque ?: (backgroundColor.alpha == 1f)

/** The solid colour under the source. A merged field fills it with [mergedBackground] instead. */
internal val GlassRenderParams.sourceBackgroundColor: Color
  get() = if (mergedField != null) Color.Transparent else backgroundColor

/** The merged field whose member background colours fill the source, when any is visible. */
internal val GlassRenderParams.mergedBackground: GlassMergedField?
  get() = mergedField?.withoutInteractions?.takeIf { it.hasBackground }

internal data class GlassOpticalEffectKey(
  val coordinates: GlassCoordinates,
  val refractionStrength: Float,
  val refractionFoldStrength: Float,
  val ambientResponse: Float,
  val tint: Color,
  val edgeSoftnessPx: Float,
  val refractionHeightPx: Float,
  val chromaticAberrationStrength: Float,
  val surfaceProfile: SurfaceProfile,
  val chromaticAberrationMode: ChromaticAberrationMode,
  val contrast: Float,
  val whitePoint: Float,
  val chromaMultiplier: Float,
  val refractionScalePx: Float,
  val contentNormalBlend: Float,
  val fresnelExponent: Float,
  val cornerRadii: CornerRadii,
  val sampleStepPx: Float,
  val refractionProfile: ResolvedRefractionProfile = ResolvedRefractionProfile.Surface,
  val mergedField: GlassMergedField? = null,
  /** See [HazePerformanceMode.usesCircularCornerOptics]. */
  val circularCornerOptics: Boolean = false,
)

internal fun GlassRenderParams.opticalEffectKey() = GlassOpticalEffectKey(
  coordinates = coordinates,
  refractionStrength = refractionStrength,
  refractionFoldStrength = refractionFoldStrength,
  ambientResponse = ambientResponse,
  tint = tint,
  edgeSoftnessPx = edgeSoftnessPx,
  refractionHeightPx = refractionHeightPx,
  chromaticAberrationStrength = chromaticAberrationStrength,
  surfaceProfile = surfaceProfile,
  chromaticAberrationMode = chromaticAberrationMode,
  contrast = contrast,
  whitePoint = whitePoint,
  chromaMultiplier = chromaMultiplier,
  refractionScalePx = refractionScalePx,
  contentNormalBlend = contentNormalBlend,
  fresnelExponent = fresnelExponent,
  cornerRadii = cornerRadii,
  sampleStepPx = sampleStepPx,
  refractionProfile = refractionProfile,
  mergedField = mergedField?.withoutLights,
  circularCornerOptics = circularCornerOptics,
)

internal data class GlassRefractionDetailEffectKey(
  val sampleSize: Size,
  val materialOrigin: Offset,
  val materialSize: Size,
  val sampleStepPx: Float,
  val refractionStrength: Float,
  val refractionFoldStrength: Float,
  val refractionHeightPx: Float,
  val refractionScalePx: Float,
  val surfaceProfile: SurfaceProfile,
  val edgeSoftnessPx: Float,
  val cornerRadii: CornerRadii,
  val detailWidthPx: Float,
  val detailIntensity: Float,
  val detailVisibility: Float,
  val refractionProfile: ResolvedRefractionProfile = ResolvedRefractionProfile.Surface,
  val mergedField: GlassMergedField? = null,
  val coverageOutset: Boolean = false,
  val captureBounds: Rect? = null,
)

internal fun GlassRenderParams.refractionDetailEffectKey(
  detailIntensity: Float = GLASS_REFRACTION_DETAIL_INTENSITY,
) = GlassRefractionDetailEffectKey(
  sampleSize = coordinates.sampleSize,
  materialOrigin = coordinates.materialOrigin,
  materialSize = coordinates.materialSize,
  coverageOutset = coordinates.pixelAligned,
  captureBounds = coordinates.captureBounds,
  sampleStepPx = sampleStepPx,
  refractionStrength = refractionStrength,
  refractionFoldStrength = refractionFoldStrength,
  refractionHeightPx = refractionHeightPx,
  refractionScalePx = refractionScalePx,
  surfaceProfile = surfaceProfile,
  edgeSoftnessPx = edgeSoftnessPx,
  cornerRadii = cornerRadii,
  refractionProfile = refractionProfile,
  detailWidthPx = calculateRefractionDetailWidthPx(
    refractionHeightPx = refractionWidthPx,
    edgeSoftnessPx = edgeSoftnessPx,
    sampleStepPx = sampleStepPx,
  ),
  detailIntensity = detailIntensity,
  detailVisibility = calculateRefractionDetailVisibility(
    refractionStrength = refractionStrength,
    refractionScalePx = refractionScalePx,
    sampleStepPx = sampleStepPx,
  ),
  mergedField = mergedField?.withoutLights,
)

internal fun GlassRenderParams.activeRefractionDetailEffectKey(
  detailIntensity: Float = GLASS_REFRACTION_DETAIL_INTENSITY,
): GlassRefractionDetailEffectKey? = refractionDetailEffectKey(detailIntensity).takeIf { key ->
  key.refractionStrength > 0f && key.refractionScalePx > 0f &&
    key.detailWidthPx > 0f && key.detailIntensity * key.detailVisibility > 1f / 255f
}

private val GlassRenderParams.refractionWidthPx: Float
  get() = when (val profile = refractionProfile) {
    ResolvedRefractionProfile.Surface -> refractionHeightPx
    is ResolvedRefractionProfile.Edge -> profile.widthPx
  }

private const val GLASS_REFRACTION_DETAIL_INTENSITY = 0.76f

internal data class GlassRimEffectKey(
  val coordinates: GlassCoordinates,
  val specularIntensity: Float,
  val edgeShadow: Color,
  val specularExponent: Float,
  val edgeSoftnessPx: Float,
  val cornerRadii: CornerRadii,
  val lightPosition: Offset,
  val sampleStepPx: Float,
  val mergedField: GlassMergedField? = null,
  val rimHighlight: GlassRimHighlight = GlassRimHighlight.None,
  val edgeOutline: GlassEdgeOutline = GlassEdgeOutline.None,
)

/** The `rimHighlight` band; [widthPx] is in the same pixel space as its owner's other sizes. */
internal data class GlassRimHighlight(
  val intensity: Float,
  val widthPx: Float,
  val sides: Float,
) {
  val isVisible: Boolean get() = intensity > 0f && widthPx > 0f

  fun scaled(factor: Float): GlassRimHighlight = copy(widthPx = widthPx * factor)

  companion object {
    val None: GlassRimHighlight = GlassRimHighlight(intensity = 0f, widthPx = 0f, sides = 0f)
  }
}

/** The `edgeOutline` line; [widthPx] is in the same pixel space as its owner's other sizes. */
internal data class GlassEdgeOutline(
  val color: Color,
  val widthPx: Float,
  val topAndBottomStrength: Float = 1f,
) {
  val isVisible: Boolean get() = color.alpha > 0f && widthPx > 0f

  fun scaled(factor: Float): GlassEdgeOutline = copy(widthPx = widthPx * factor)

  companion object {
    val None: GlassEdgeOutline = GlassEdgeOutline(color = Color.Transparent, widthPx = 0f)
  }
}

internal fun hasGlassRim(
  specularIntensity: Float,
  edgeShadow: Color,
  rimHighlight: GlassRimHighlight,
  edgeOutline: GlassEdgeOutline,
): Boolean = specularIntensity > 0f || edgeShadow.alpha > 0f || rimHighlight.isVisible || edgeOutline.isVisible

internal fun GlassRenderParams.rimEffectKey() = GlassRimEffectKey(
  coordinates = coordinates,
  specularIntensity = specularIntensity,
  edgeShadow = edgeShadow,
  specularExponent = specularExponent,
  edgeSoftnessPx = edgeSoftnessPx,
  cornerRadii = cornerRadii,
  lightPosition = lightPosition,
  sampleStepPx = sampleStepPx,
  mergedField = mergedField?.withoutInteractions,
  rimHighlight = rimHighlight,
  edgeOutline = edgeOutline,
)

internal data class GlassInteractionLightingKey(
  val coordinates: GlassCoordinates,
  val edgeSoftnessPx: Float,
  val cornerRadii: CornerRadii,
  /** Carries each member's light, replacing the single light in the uniforms. */
  val mergedField: GlassMergedField? = null,
)

internal data class GlassInteractionUniforms(
  val position: Offset,
  val radiusPx: Float,
  val lightingIntensity: Float,
  val refractionMultiplier: Float,
  val whitePointDelta: Float,
) {
  val hasLighting: Boolean get() = lightingIntensity > 0f && radiusPx > 0f
  val hasOptics: Boolean get() =
    radiusPx > 0f && (refractionMultiplier != 1f || whitePointDelta != 0f)
}

internal data class ResolvedGlassInteraction(
  val position: Offset,
  val radiusFraction: Float,
  val lightingIntensity: Float,
  val refractionMultiplier: Float,
  val whitePointDelta: Float,
) {
  val hasLighting: Boolean get() = lightingIntensity > 0f && radiusFraction > 0f
  val hasOptics: Boolean get() =
    radiusFraction > 0f && (refractionMultiplier != 1f || whitePointDelta != 0f)

  fun uniforms(coordinates: GlassCoordinates): GlassInteractionUniforms {
    val materialCenter = coordinates.materialOrigin + coordinates.materialSize.center
    val scaledPosition = position * coordinates.scaleFactor + coordinates.materialOrigin
    return GlassInteractionUniforms(
      position = scaledPosition.takeIf { it.isFinite } ?: materialCenter,
      radiusPx = (coordinates.materialSize.minDimension * radiusFraction).finiteOrZero()
        .coerceAtLeast(0f),
      lightingIntensity = lightingIntensity,
      refractionMultiplier = refractionMultiplier,
      whitePointDelta = whitePointDelta,
    )
  }
}

internal fun resolveGlassInteraction(
  state: GlassInteractionRenderState,
  radiusFraction: Float,
): ResolvedGlassInteraction = ResolvedGlassInteraction(
  position = state.position,
  radiusFraction = radiusFraction,
  lightingIntensity = state.lightingIntensity.finiteOr(0f).coerceIn(0f, 1f),
  refractionMultiplier = state.refractionMultiplier.finiteOr(1f).coerceIn(0f, 2f),
  whitePointDelta = state.whitePointDelta.finiteOr(0f).coerceIn(-1f, 1f),
)

internal data class ResolvedGlassStyle(
  val resolvedOptics: ResolvedGlassOptics,
  val specularIntensity: Float,
  val edgeShadow: Color,
  val ambientResponse: Float,
  val backgroundColor: Color,
  val tint: Color,
  val edgeSoftnessPx: Float,
  val lightPosition: Offset,
  val chromaticAberrationStrength: Float,
  val surfaceProfile: SurfaceProfile,
  val chromaticAberrationMode: ChromaticAberrationMode,
  val alpha: Float,
  val contrast: Float,
  val whitePoint: Float,
  val chromaMultiplier: Float,
  val contentNormalBlend: Float,
  val specularExponent: Float,
  val fresnelExponent: Float,
  val cornerRadii: CornerRadii,
  val mergedField: GlassMergedField? = null,
  val fallbackBaseColor: Color? = null,
  val fallbackColor: Color = Color.Transparent,
  val drawOutsetPx: Float = 0f,
  val rimHighlight: GlassRimHighlight = GlassRimHighlight.None,
  val edgeOutline: GlassEdgeOutline = GlassEdgeOutline.None,
)

internal fun resolveGlassStyle(
  effect: GlassRuntimeEffect,
  materialSizePx: Size,
  density: Density,
  layoutDirection: LayoutDirection,
): ResolvedGlassStyle {
  val defaultEdgeSoftnessPx = with(density) { GlassDefaults.edgeSoftness.toPx() }
    .finiteOrZero()
    .coerceAtLeast(0f)
  val cornerRadii = effect.shape.resolveCornerRadiiPx(materialSizePx, density, layoutDirection)
  val alignedLightPosition = effect.lightPosition.resolveLightPosition(
    materialSizePx = materialSizePx,
    layoutDirection = layoutDirection,
  )
  // A merged field uses the supplied optical size.
  val optics = resolveGlassOptics(
    effect.optics,
    effect.opticalSizeOverride ?: effect.mergedField?.opticalSize ?: materialSizePx,
    density,
  )
  val automaticAlpha = (optics.depth * (optics.blurRadiusPx / with(density) { 25.dp.toPx() }).coerceIn(0f, 1f))
    .coerceIn(0f, 1f)
  val automaticColor = if (effect.isClear || effect.systemAppearance == GlassSystemAppearance.Light) Color.White else Color.Black
  return ResolvedGlassStyle(
    resolvedOptics = optics,
    specularIntensity = effect.specularIntensity,
    edgeShadow = effect.edgeShadow,
    ambientResponse = effect.ambientResponse,
    backgroundColor = effect.backgroundColor,
    tint = effect.tint,
    edgeSoftnessPx = with(density) { effect.edgeSoftness.toPx() }
      .finiteOr(defaultEdgeSoftnessPx)
      .coerceAtLeast(0f),
    lightPosition = alignedLightPosition,
    chromaticAberrationStrength = effect.chromaticAberrationStrength,
    surfaceProfile = effect.surfaceProfile,
    chromaticAberrationMode = effect.chromaticAberrationMode,
    alpha = effect.alpha,
    contrast = effect.contrast,
    whitePoint = effect.whitePoint,
    chromaMultiplier = effect.chromaMultiplier,
    contentNormalBlend = effect.contentNormalBlend,
    specularExponent = effect.specularExponent,
    fresnelExponent = effect.fresnelExponent,
    cornerRadii = cornerRadii,
    mergedField = effect.mergedField,
    fallbackBaseColor = if (effect.accessibilitySettings.reduceTransparency) {
      effect.accessibilitySettings.reducedTransparencyFallbackColor
        ?: if (effect.systemAppearance == GlassSystemAppearance.Dark) Color.Black else Color.White
    } else {
      null
    },
    fallbackColor = if (effect.fallbackColor.isSpecified) effect.fallbackColor else automaticColor.copy(alpha = automaticAlpha),
    drawOutsetPx = with(density) { effect.drawExtent.toPx() }.finiteOrZero().coerceAtLeast(0f),
    // An invisible outline or rim highlight is None, so it neither separates members nor rebuilds the rim.
    edgeOutline = GlassEdgeOutline(
      color = effect.edgeOutlineColor,
      widthPx = with(density) { effect.edgeOutlineWidth.toPx() }.finiteOrZero().coerceAtLeast(0f),
      topAndBottomStrength = effect.edgeOutlineTopAndBottomStrength,
    ).takeIf { it.isVisible } ?: GlassEdgeOutline.None,
    rimHighlight = GlassRimHighlight(
      intensity = effect.rimHighlightIntensity,
      widthPx = with(density) { effect.rimHighlightWidth.toPx() }.finiteOrZero().coerceAtLeast(0f),
      sides = effect.rimHighlightSides,
    ).takeIf { it.isVisible } ?: GlassRimHighlight.None,
  ).withAccessibility(
    settings = effect.accessibilitySettings,
    minimumBorderSoftnessPx = defaultEdgeSoftnessPx,
    minimumReducedTransparencyBlurPx = with(density) { ReducedTransparencyMinimumBlurRadius.toPx() },
  )
}

private val ReducedTransparencyMinimumBlurRadius = 20.dp

private fun ResolvedGlassStyle.withAccessibility(
  settings: GlassAccessibilitySettings,
  minimumBorderSoftnessPx: Float,
  minimumReducedTransparencyBlurPx: Float,
): ResolvedGlassStyle {
  if (
    !settings.reduceTransparency &&
    !settings.increaseContrast &&
    !settings.showBorders
  ) {
    return this
  }
  val optics = if (settings.reduceTransparency) {
    // A stronger, fully diffused blur makes content behind the material less legible. A
    // progressive mask would leave low-intensity regions sharp, so blur applies everywhere.
    resolvedOptics.copy(
      depth = 1f,
      progressive = null,
      blurRadiusPx = maxOf(resolvedOptics.blurRadiusPx * 1.5f, minimumReducedTransparencyBlurPx)
        .coerceAtMost(SemanticBlurKernel.MAX_SUPPORTED_RADIUS_PX),
    )
  } else {
    resolvedOptics
  }
  val strengthenEdge = settings.increaseContrast || settings.showBorders
  return copy(
    resolvedOptics = optics,
    contrast = if (settings.increaseContrast) maxOf(contrast, 0.16f) else contrast,
    specularIntensity = if (strengthenEdge) maxOf(specularIntensity, 0.58f) else specularIntensity,
    edgeSoftnessPx = if (strengthenEdge) {
      maxOf(edgeSoftnessPx, minimumBorderSoftnessPx)
    } else {
      edgeSoftnessPx
    },
    edgeShadow = edgeShadow.copy(
      alpha = if (strengthenEdge) maxOf(edgeShadow.alpha, 0.32f) else edgeShadow.alpha,
    ),
  )
}

internal fun Alignment.resolveLightPosition(
  materialSizePx: Size,
  layoutDirection: LayoutDirection,
): Offset = when (this) {
  is BiasAlignment -> resolveBiasPosition(
    center = materialSizePx.center,
    horizontalBias = if (layoutDirection == LayoutDirection.Ltr) {
      horizontalBias
    } else {
      -horizontalBias
    },
    verticalBias = verticalBias,
  )
  is BiasAbsoluteAlignment -> resolveBiasPosition(
    center = materialSizePx.center,
    horizontalBias = horizontalBias,
    verticalBias = verticalBias,
  )
  is GlassLightLerp -> lerpOffset(
    from.resolveLightPosition(materialSizePx, layoutDirection),
    to.resolveLightPosition(materialSizePx, layoutDirection),
    fraction,
  )
  else -> align(
    size = IntSize.Zero,
    space = materialSizePx.roundToIntSize(),
    layoutDirection = layoutDirection,
  ).let { Offset(it.x.toFloat(), it.y.toFloat()) }
}

private fun resolveBiasPosition(
  center: Offset,
  horizontalBias: Float,
  verticalBias: Float,
): Offset = Offset(
  x = center.x * (1f + horizontalBias),
  y = center.y * (1f + verticalBias),
)

internal fun buildGlassRenderParams(
  style: ResolvedGlassStyle,
  coordinates: GlassCoordinates,
  circularCornerOptics: Boolean = false,
  layerBlurSigmaPx: Float = 0f,
): GlassRenderParams {
  val scaleFactor = coordinates.scaleFactor
  val resolvedOptics = style.resolvedOptics
  val blurRadiusPx = resolvedOptics.blurRadiusPx.finiteOr(0f).coerceAtLeast(0f) * scaleFactor
  return GlassRenderParams(
    coordinates = coordinates,
    refractionStrength = resolvedOptics.refractionStrength.finiteOr(0f).coerceIn(0f, 1f),
    refractionFoldStrength = resolvedOptics.refractionFoldStrength.finiteOr(0f).coerceIn(0f, 1f),
    specularIntensity = style.specularIntensity,
    edgeShadow = style.edgeShadow,
    depth = resolvedOptics.depth.finiteOr(0f).coerceIn(0f, 1f),
    ambientResponse = style.ambientResponse,
    backgroundColor = style.backgroundColor,
    tint = style.tint,
    edgeSoftnessPx = style.edgeSoftnessPx * scaleFactor,
    blurRadiusPx = blurRadiusPx,
    blurSigmaPx = SemanticBlurKernel.radiusToSigma(blurRadiusPx),
    progressive = resolvedOptics.progressive,
    refractionHeightPx = resolvedOptics.refractionHeightPx.finiteOr(0f).coerceAtLeast(0f) * scaleFactor,
    chromaticAberrationStrength = style.chromaticAberrationStrength,
    surfaceProfile = style.surfaceProfile,
    chromaticAberrationMode = style.chromaticAberrationMode,
    contrast = style.contrast,
    whitePoint = style.whitePoint,
    chromaMultiplier = style.chromaMultiplier,
    refractionScalePx = resolvedOptics.refractionScalePx.finiteOr(0f).coerceAtLeast(0f) * scaleFactor,
    contentNormalBlend = style.contentNormalBlend,
    specularExponent = style.specularExponent,
    fresnelExponent = style.fresnelExponent,
    cornerRadii = style.cornerRadii * scaleFactor,
    mergedField = style.mergedField?.withoutFallbackBase?.scaled(scaleFactor),
    lightPosition = style.lightPosition * scaleFactor,
    sampleStepPx = 2f * scaleFactor,
    refractionDetailIntensity = resolvedOptics.refractionDetailIntensity,
    refractionProfile = when (val profile = resolvedOptics.refractionProfile) {
      ResolvedRefractionProfile.Surface -> ResolvedRefractionProfile.Surface
      is ResolvedRefractionProfile.Edge -> ResolvedRefractionProfile.Edge(profile.widthPx * scaleFactor)
    },
    rimHighlight = style.rimHighlight.scaled(scaleFactor),
    edgeOutline = style.edgeOutline.scaled(scaleFactor),
    circularCornerOptics = circularCornerOptics,
    layerBlurSigmaPx = layerBlurSigmaPx,
  )
}

/** Shared by candidate budgeting and preparation, including fused and merged lighting policy. */
internal fun resolveGlassInteractionPatchSize(
  params: GlassRenderParams,
  radiusFraction: Float,
  topology: GlassInteractionTopology,
): IntSize = if (supportsFusedGlassRenderEffect && !topology.hasLighting) {
  IntSize.Zero
} else {
  calculateGlassInteractionPatchSize(
    params,
    radiusFraction = if (topology === MergedLightingTopology) params.coordinates.mergedLightingRadiusFraction() else radiusFraction,
    topology = topology,
  )
}

/**
 * The node-space pixels a merged rim's retained presentation can cover, or null where the rim is
 * not retained: the sample bounds at presentation scale, rounded out a pixel either side.
 */
internal fun GlassRenderParams.presentedRimSize(): IntSize? {
  if (!retainsOffscreenGlassLayers || mergedField == null) return null
  val coordinates = coordinates
  val scaleX = 1f / min(coordinates.captureScale.scaleX, coordinates.scaleFactor)
  val scaleY = 1f / min(coordinates.captureScale.scaleY, coordinates.scaleFactor)
  return IntSize(
    ceil(coordinates.sampleSize.width * scaleX).toInt() + 2,
    ceil(coordinates.sampleSize.height * scaleY).toInt() + 2,
  )
}

internal fun buildGlassLayerPlan(
  sampleSize: IntSize,
  groupCompositeSize: IntSize? = null,
  blurRadiusPx: Float,
  depth: Float,
  allowNativeWideBlur: Boolean,
  refractionDetailActive: Boolean,
  rimActive: Boolean,
  interactionPatchSize: IntSize = sampleSize,
  interactionOpticsActive: Boolean,
  interactionLightingActive: Boolean,
  layerBlurSize: IntSize? = null,
  presentedRimSize: IntSize? = null,
): GlassRetainedLayerPlan {
  val interactionLayersActive =
    interactionPatchSize.width > 0 && interactionPatchSize.height > 0
  if (supportsFusedGlassRenderEffect) {
    val plan = buildGlassFusedLayerPlan(
      sampleSize = sampleSize,
      layerBlurSize = layerBlurSize,
      rimActive = rimActive,
      interactionPatchSize = interactionPatchSize,
      interactionLightingActive = interactionLayersActive && interactionLightingActive,
      groupCompositeSize = groupCompositeSize,
    )
    if (!rimActive || presentedRimSize == null) return plan
    // The presented rim is an optional cache: plan it only where the surface still fits with it.
    val withPresentedRim = GlassRetainedLayerPlan(
      plan.layers + GlassRetainedLayer(GlassRetainedLayerKind.PresentedRim, presentedRimSize),
      plan.allowsEmpty,
    )
    return if (withPresentedRim.fitsGlassRenderBudget()) withPresentedRim else plan
  }
  val blurActive = depth > 0f && blurRadiusPx > 0f
  val nativeBlurActive = blurActive && allowNativeWideBlur &&
    effectiveSemanticBlurRadiusPx(blurRadiusPx) > SemanticBlurPlan.NATIVE_BLUR_RADIUS_THRESHOLD_PX
  return buildGlassRetainedLayerPlan(
    sampleSize = sampleSize,
    blurActive = blurActive,
    nativeBlurActive = nativeBlurActive,
    depthMixActive = blurActive && depth < 1f,
    refractionDetailActive = refractionDetailActive,
    rimActive = rimActive,
    interactionPatchSize = interactionPatchSize,
    interactionOpticsActive = interactionLayersActive && interactionOpticsActive,
    interactionLightingActive = interactionLayersActive && interactionLightingActive,
    groupCompositeSize = groupCompositeSize,
  )
}

internal fun buildGlassBackdropLayerPlan(
  sampleSize: IntSize,
  rimActive: Boolean,
  interactionPatchSize: IntSize,
  interactionLightingActive: Boolean,
): GlassRetainedLayerPlan = GlassRetainedLayerPlan(
  layers = buildList {
    if (rimActive) add(GlassRetainedLayer(GlassRetainedLayerKind.Rim, sampleSize))
    if (
      interactionLightingActive &&
      interactionPatchSize.width > 0 &&
      interactionPatchSize.height > 0
    ) {
      add(GlassRetainedLayer(GlassRetainedLayerKind.InteractionLighting, interactionPatchSize))
    }
  },
  allowsEmpty = true,
)

private fun buildGlassRetainedLayerPlan(
  sampleSize: IntSize,
  blurActive: Boolean,
  nativeBlurActive: Boolean,
  depthMixActive: Boolean,
  refractionDetailActive: Boolean,
  rimActive: Boolean,
  interactionPatchSize: IntSize,
  interactionOpticsActive: Boolean,
  interactionLightingActive: Boolean,
  groupCompositeSize: IntSize?,
): GlassRetainedLayerPlan = GlassRetainedLayerPlan(
  buildList {
    add(GlassRetainedLayer(GlassRetainedLayerKind.Source, sampleSize))
    if (blurActive) {
      if (!nativeBlurActive) {
        add(GlassRetainedLayer(GlassRetainedLayerKind.BlurHorizontal, sampleSize))
      }
      add(
        GlassRetainedLayer(
          GlassRetainedLayerKind.Blurred,
          sampleSize,
        ),
      )
      if (depthMixActive) {
        add(GlassRetainedLayer(GlassRetainedLayerKind.DepthMixed, sampleSize))
      }
    }
    add(GlassRetainedLayer(GlassRetainedLayerKind.Optical, sampleSize))
    if (refractionDetailActive) {
      add(GlassRetainedLayer(GlassRetainedLayerKind.RefractionDetail, sampleSize))
      add(GlassRetainedLayer(GlassRetainedLayerKind.RefractionDetailCoverage, sampleSize))
      add(GlassRetainedLayer(GlassRetainedLayerKind.RefractionComposite, sampleSize))
    }
    if (rimActive) add(GlassRetainedLayer(GlassRetainedLayerKind.Rim, sampleSize))
    if (interactionOpticsActive) {
      add(GlassRetainedLayer(GlassRetainedLayerKind.InteractionOptical, interactionPatchSize))
      if (refractionDetailActive) {
        add(GlassRetainedLayer(GlassRetainedLayerKind.InteractionDetail, interactionPatchSize))
        add(
          GlassRetainedLayer(
            GlassRetainedLayerKind.InteractionDetailCoverage,
            interactionPatchSize,
          ),
        )
        add(GlassRetainedLayer(GlassRetainedLayerKind.InteractionComposite, interactionPatchSize))
      }
    }
    if (interactionLightingActive) {
      add(GlassRetainedLayer(GlassRetainedLayerKind.InteractionLighting, interactionPatchSize))
    }
    if (groupCompositeSize != null) {
      add(GlassRetainedLayer(GlassRetainedLayerKind.GroupComposite, groupCompositeSize))
    }
  },
)

private fun buildGlassFusedLayerPlan(
  sampleSize: IntSize,
  layerBlurSize: IntSize?,
  rimActive: Boolean,
  interactionPatchSize: IntSize = IntSize.Zero,
  interactionLightingActive: Boolean = false,
  groupCompositeSize: IntSize?,
): GlassRetainedLayerPlan = GlassRetainedLayerPlan(
  buildList {
    add(GlassRetainedLayer(GlassRetainedLayerKind.Source, sampleSize))
    // The reduced copy's blur renders offscreen; its sharp share draws the source directly.
    if (layerBlurSize != null) add(GlassRetainedLayer(GlassRetainedLayerKind.Blurred, layerBlurSize))
    add(GlassRetainedLayer(GlassRetainedLayerKind.Optical, sampleSize))
    if (rimActive) add(GlassRetainedLayer(GlassRetainedLayerKind.Rim, sampleSize))
    if (interactionLightingActive) {
      add(GlassRetainedLayer(GlassRetainedLayerKind.InteractionLighting, interactionPatchSize))
    }
    if (groupCompositeSize != null) {
      add(GlassRetainedLayer(GlassRetainedLayerKind.GroupComposite, groupCompositeSize))
    }
  },
)

internal data class GlassPreparedRender(
  val params: GlassRenderParams,
  val interactionUniforms: GlassInteractionUniforms,
  val interactionTopology: GlassInteractionTopology,
  val interactionPatchSize: IntSize,
  val plan: GlassRetainedLayerPlan,
  val alpha: Float,
  val groupCompositeSize: IntSize?,
  val blurKey: GlassBlurEffectKey?,
  val opticalKey: GlassOpticalEffectKey,
  val refractionDetailKey: GlassRefractionDetailEffectKey?,
  val rimKey: GlassRimEffectKey?,
) {
  val cornerShader: GlassCornerShader = glassCornerShader(params.cornerRadii, params.coordinates.materialSize, params.mergedField)

  /** See [resolveLayerBlurFactor]; Sources only, as a backdrop input is not the layer's content. */
  val layerBlurFactor: Float = resolveLayerBlurFactor()
}

/** The reduced layer a fused layer blur retains, or null when the render chains the platform blur. */
internal fun GlassRenderParams.layerBlurSize(blurPlan: SemanticBlurPlan?, refractionDetailActive: Boolean): IntSize? {
  if (!supportsFusedGlassRenderEffect) return null
  val factor = resolveLayerBlurFactor(blurPlan, refractionDetailActive)
  return if (factor > 0f) coordinates.sampleSize.roundToIntSize().reducedForLayerBlur(factor) else null
}

internal fun resolveGlassGroupCompositeSize(
  outputSize: IntSize,
  alpha: Float,
  interactionLayersActive: Boolean,
  interactionTopology: GlassInteractionTopology,
): IntSize? = outputSize.takeIf {
  requiresGlassGroupAlpha(alpha) ||
    !supportsFusedGlassRenderEffect &&
    interactionLayersActive &&
    interactionTopology.hasOptics
}

internal fun buildGlassPreparedRender(
  params: GlassRenderParams,
  interactionUniforms: GlassInteractionUniforms,
  interactionTopology: GlassInteractionTopology = GlassInteractionTopology(
    hasOptics = interactionUniforms.hasOptics,
    hasLighting = interactionUniforms.hasLighting,
    maxRefractionMultiplier = interactionUniforms.refractionMultiplier,
  ),
  interactionRadiusFraction: Float =
    interactionUniforms.radiusPx / params.coordinates.materialSize.minDimension,
  alpha: Float,
  outputSize: IntSize,
  previous: GlassPreparedRender? = null,
): GlassPreparedRender {
  val topology = params.mergedField?.interactionTopology ?: interactionTopology
  // Merged lights live in the field; these uniforms only size a patch covering the whole layer.
  val uniforms = if (topology === MergedLightingTopology) {
    params.coordinates.mergedLightingUniforms()
  } else {
    interactionUniforms
  }
  val interactionPatchSize = resolveGlassInteractionPatchSize(params, interactionRadiusFraction, topology)
  val interactionLayersActive = interactionPatchSize.width > 0 && interactionPatchSize.height > 0
  val groupCompositeSize = resolveGlassGroupCompositeSize(
    outputSize = outputSize,
    alpha = alpha,
    interactionLayersActive = interactionLayersActive,
    interactionTopology = topology,
  )
  val blurKey = if (params.depth > 0f && params.blurRadiusPx > 0f) {
    if (previous != null && previous.params.hasSameBlurEffectInputs(params)) {
      previous.blurKey ?: params.blurEffectKey()
    } else {
      params.blurEffectKey()
    }
  } else {
    null
  }
  val opticalKey = if (previous != null && previous.params.hasSameOpticalEffectInputs(params)) {
    previous.opticalKey
  } else {
    params.opticalEffectKey()
  }
  val refractionDetailKey = if (
    previous != null && previous.params.hasSameRefractionDetailEffectInputs(params)
  ) {
    previous.refractionDetailKey
  } else {
    params.activeRefractionDetailEffectKey(params.refractionDetailIntensity)
  }
  val rimKey = if (previous != null && previous.params.hasSameRimEffectInputs(params)) {
    previous.rimKey
  } else {
    params.rimEffectKey().takeIf { hasGlassRim(params.specularIntensity, params.edgeShadow, params.rimHighlight, params.edgeOutline) }
  }
  val layerBlurSize = params.layerBlurSize(blurKey?.plan, refractionDetailActive = refractionDetailKey != null)
  val plan = if (
    previous != null && previous.hasSameRetainedLayerPlanInputs(
      params = params,
      interactionTopology = topology,
      interactionPatchSize = interactionPatchSize,
      blurKey = blurKey,
      refractionDetailKey = refractionDetailKey,
      rimKey = rimKey,
      groupCompositeSize = groupCompositeSize,
      layerBlurSize = layerBlurSize,
    )
  ) {
    previous.plan
  } else {
    buildGlassLayerPlan(
      sampleSize = params.coordinates.sampleSize.roundToIntSize(),
      groupCompositeSize = groupCompositeSize,
      blurRadiusPx = params.blurRadiusPx,
      depth = params.depth,
      allowNativeWideBlur = params.progressive == null,
      refractionDetailActive = refractionDetailKey != null,
      rimActive = rimKey != null,
      interactionPatchSize = interactionPatchSize,
      interactionOpticsActive = topology.hasOptics,
      interactionLightingActive = topology.hasLighting,
      layerBlurSize = layerBlurSize,
      presentedRimSize = params.presentedRimSize(),
    )
  }

  return GlassPreparedRender(
    params = params,
    interactionUniforms = uniforms,
    interactionTopology = topology,
    interactionPatchSize = interactionPatchSize,
    plan = plan,
    alpha = alpha,
    groupCompositeSize = groupCompositeSize,
    blurKey = blurKey,
    opticalKey = opticalKey,
    refractionDetailKey = refractionDetailKey,
    rimKey = rimKey,
  )
}

internal val MergedInteractionTopology = GlassInteractionTopology(
  hasOptics = false,
  hasLighting = false,
  maxRefractionMultiplier = 1f,
)

internal val MergedLightingTopology = MergedInteractionTopology.copy(hasLighting = true)

/** Interaction optics are not merged, so a merged field draws only its members' lighting. */
internal val GlassMergedField.interactionTopology: GlassInteractionTopology
  get() = if (hasInteractionLighting) MergedLightingTopology else MergedInteractionTopology

/**
 * A radius spanning the sample makes one lighting patch, and its composite, cover the whole layer.
 * The non-zero intensity is what enables the delegate's lighting stage; the field holds the lights.
 */
internal fun GlassCoordinates.mergedLightingUniforms(): GlassInteractionUniforms = GlassInteractionUniforms(
  position = materialOrigin + materialSize.center,
  radiusPx = sampleSize.maxDimension,
  lightingIntensity = 1f,
  refractionMultiplier = 1f,
  whitePointDelta = 0f,
)

internal fun GlassCoordinates.mergedLightingRadiusFraction(): Float = sampleSize.maxDimension / materialSize.minDimension

private fun GlassRenderParams.hasSameBlurEffectInputs(other: GlassRenderParams): Boolean =
  coordinates == other.coordinates &&
    blurRadiusPx == other.blurRadiusPx &&
    blurSigmaPx == other.blurSigmaPx &&
    isSourceOpaque == other.isSourceOpaque &&
    progressive == other.progressive &&
    layerBlurSigmaPx == other.layerBlurSigmaPx

private fun GlassRenderParams.hasSameOpticalEffectInputs(other: GlassRenderParams): Boolean =
  coordinates == other.coordinates &&
    refractionStrength == other.refractionStrength &&
    refractionFoldStrength == other.refractionFoldStrength &&
    ambientResponse == other.ambientResponse &&
    tint == other.tint &&
    edgeSoftnessPx == other.edgeSoftnessPx &&
    refractionHeightPx == other.refractionHeightPx &&
    refractionProfile == other.refractionProfile &&
    chromaticAberrationStrength == other.chromaticAberrationStrength &&
    surfaceProfile == other.surfaceProfile &&
    chromaticAberrationMode == other.chromaticAberrationMode &&
    contrast == other.contrast &&
    whitePoint == other.whitePoint &&
    chromaMultiplier == other.chromaMultiplier &&
    refractionScalePx == other.refractionScalePx &&
    contentNormalBlend == other.contentNormalBlend &&
    fresnelExponent == other.fresnelExponent &&
    cornerRadii == other.cornerRadii &&
    mergedField?.withoutLights == other.mergedField?.withoutLights &&
    sampleStepPx == other.sampleStepPx &&
    circularCornerOptics == other.circularCornerOptics

private fun GlassRenderParams.hasSameRefractionDetailEffectInputs(
  other: GlassRenderParams,
): Boolean =
  coordinates == other.coordinates &&
    sampleStepPx == other.sampleStepPx &&
    refractionStrength == other.refractionStrength &&
    refractionFoldStrength == other.refractionFoldStrength &&
    refractionHeightPx == other.refractionHeightPx &&
    refractionProfile == other.refractionProfile &&
    refractionScalePx == other.refractionScalePx &&
    surfaceProfile == other.surfaceProfile &&
    edgeSoftnessPx == other.edgeSoftnessPx &&
    cornerRadii == other.cornerRadii &&
    mergedField?.withoutLights == other.mergedField?.withoutLights &&
    refractionDetailIntensity == other.refractionDetailIntensity

private fun GlassRenderParams.hasSameRimEffectInputs(other: GlassRenderParams): Boolean =
  coordinates == other.coordinates &&
    specularIntensity == other.specularIntensity &&
    edgeShadow == other.edgeShadow &&
    specularExponent == other.specularExponent &&
    edgeSoftnessPx == other.edgeSoftnessPx &&
    cornerRadii == other.cornerRadii &&
    mergedField?.withoutInteractions == other.mergedField?.withoutInteractions &&
    lightPosition == other.lightPosition &&
    sampleStepPx == other.sampleStepPx &&
    rimHighlight == other.rimHighlight &&
    edgeOutline == other.edgeOutline

private fun GlassPreparedRender.hasSameRetainedLayerPlanInputs(
  params: GlassRenderParams,
  interactionTopology: GlassInteractionTopology,
  interactionPatchSize: IntSize,
  blurKey: GlassBlurEffectKey?,
  refractionDetailKey: GlassRefractionDetailEffectKey?,
  rimKey: GlassRimEffectKey?,
  groupCompositeSize: IntSize?,
  layerBlurSize: IntSize?,
): Boolean =
  this.params.coordinates.sampleSize == params.coordinates.sampleSize &&
    this.params.presentedRimSize() == params.presentedRimSize() &&
    this.params.layerBlurSize(this.blurKey?.plan, this.refractionDetailKey != null) == layerBlurSize &&
    this.blurKey?.plan?.usesNativeWideBlur == blurKey?.plan?.usesNativeWideBlur &&
    (this.blurKey != null && this.params.depth < 1f) ==
    (blurKey != null && params.depth < 1f) &&
    (this.refractionDetailKey != null) == (refractionDetailKey != null) &&
    (this.rimKey != null) == (rimKey != null) &&
    this.interactionTopology == interactionTopology &&
    this.interactionPatchSize == interactionPatchSize &&
    this.groupCompositeSize == groupCompositeSize
