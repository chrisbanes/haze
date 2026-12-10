// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("DEPRECATION")

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.InternalHazeApi
import dev.chrisbanes.haze.Poko

/**
 * A [ProvidableCompositionLocal] which provides inherited Glass appearance.
 *
 * A Glass node starts with the Regular response for its current system appearance, then applies
 * this Style and its explicit [GlassStyle] in that order. Each node uses a fresh accumulator, so a
 * Style may be shared safely by concurrent nodes. Styles compare by identity, so provide a
 * remembered or hoisted Style.
 */
public val LocalGlassStyle: ProvidableCompositionLocal<GlassStyle> =
  compositionLocalOf { GlassStyle }

/**
 * An opaque sequence of Glass appearance writes.
 *
 * The block passed to [GlassStyle] runs each time a node resolves its style, into a fresh
 * node-owned accumulator. It may run on any frame and must not have side effects. Combine Styles
 * with [then]. Writes run in order and the last write to a property wins. The companion object is
 * the empty Style and performs no writes.
 *
 * A block may read snapshot state, such as an animated value. Each consuming node observes those
 * reads; when the state changes the node resolves the Style again and redraws on the next frame
 * without recomposition. Styles created with [GlassStyle] compare by identity, so `remember` or
 * hoist a Style: constructing a new one in each composition replaces it on every node. Styles
 * joined with [then] compare by their parts. The built-in Regular and Clear
 * responses are resolved for the attached node during resolution,
 * so a system appearance change does not require a replacement Style.
 *
 * A Style contains no renderer or mutable runtime state. [GlassStyleScope.hovered],
 * [GlassStyleScope.focused], [GlassStyleScope.pressed],
 * [GlassStyleScope.interactionLightRadiusFraction], and
 * [GlassStyleScope.interactionPositionAnimationSpec] declare reusable interaction presentation;
 * each `hazeGlass` node replays it into a fresh node-owned snapshot and owns its signals,
 * geometry, animations, pointer observation, and renderer resources.
 *
 * The same Style sequence is replayed into whichever private renderer Haze selects. Full
 * renderers consume every supported authored channel. Limited renderers preserve supported
 * channels, approximate supported lighting, and omit unsupported base and interaction optics.
 * Selection is automatic; callers do not need a capability check or a second fallback Style.
 *
 * Future minor releases may add subtypes. Keep an `else` branch when you match exhaustively with `when`.
 */
@Immutable
public sealed interface GlassStyle {
  /** Returns a Style which replays [other] after this Style. */
  public infix fun then(other: GlassStyle): GlassStyle = combineGlassStyles(this, other)

  /** Returns a Style which runs [block] after this Style. */
  public fun then(block: GlassStyleScope.() -> Unit): GlassStyle = then(GlassStyle(block))

  /** The empty Glass Style, which performs no writes. */
  public companion object : GlassStyle {

    internal val regularLight: GlassStyle = GlassStyle {
      optics(GlassOptics.regular)
      specularIntensity(GlassDefaults.specularIntensity)
      edgeShadow(GlassDefaults.edgeShadow)
      ambientResponse(GlassDefaults.ambientResponse)
      edgeSoftness(GlassDefaults.edgeSoftness)
      chromaticAberrationStrength(GlassDefaults.chromaticAberrationStrength)
      surfaceProfile(GlassDefaults.surfaceProfile)
      chromaticAberrationMode(GlassDefaults.chromaticAberrationMode)
      contrast(GlassDefaults.contrast)
      whitePoint(GlassDefaults.whitePoint)
      chromaMultiplier(GlassDefaults.chromaMultiplier)
      contentNormalBlend(GlassDefaults.contentNormalBlend)
      specularExponent(GlassDefaults.specularExponent)
      fresnelExponent(GlassDefaults.fresnelExponent)
      edgeOutline(Color.Black.copy(alpha = 0.58f), 0.7.dp, topAndBottomStrength = 0.42f)
      rimHighlight(0.7f, 1.dp, 0f)
    }

    internal val regularDark: GlassStyle = regularLight.then {
      specularIntensity(0.38f)
      edgeShadow(Color.Black.copy(alpha = 0.32f))
      ambientResponse(0.08f)
      contrast(-0.31f)
      whitePoint(-0.23f)
      chromaMultiplier(1.25f)
      edgeOutline(Color.Black.copy(alpha = 0.6f), 0.7.dp, topAndBottomStrength = 0.1f)
      rimHighlight(0.25f, 1.dp, 0f)
    }

    /**
     * The default built-in Glass style.
     *
     * Its blur and depth adapt to each material's shortest dimension. It draws a thin dark
     * [edge outline][GlassStyleScope.edgeOutline], strongest on the left and right, and a top and bottom
     * [rim highlight][GlassStyleScope.rimHighlight]. It writes the complete material response while
     * preserving separately composed shape, background colour, tint, alpha, light position, and
     * interaction presentation. Write `edgeOutline(Color.Transparent, 0.dp)` and
     * `rimHighlight(0f, 0.dp, 0f)` after it to remove the edges.
     *
     * Every Style evaluation starts from this style, so custom styles inherit its edges too.
     */
    public val regular: GlassStyle = BuiltInGlassStyle.Regular

    internal val clearLight: GlassStyle = GlassStyle {
      optics(GlassOptics.clear)
      specularIntensity(0.55f)
      edgeShadow(Color.Black.copy(alpha = 0.1f))
      ambientResponse(0.08f)
      edgeSoftness(1.dp)
      chromaticAberrationStrength(0.04f)
      surfaceProfile(SurfaceProfile.Circle)
      chromaticAberrationMode(ChromaticAberrationMode.Simple)
      contrast(0.08f)
      whitePoint(0.17f)
      chromaMultiplier(1.05f)
      contentNormalBlend(0.1f)
      specularExponent(16f)
      fresnelExponent(2.5f)
      edgeOutline(Color.Black.copy(alpha = 0.58f), 0.7.dp, topAndBottomStrength = 0f)
      rimHighlight(1f, 1.dp, 0f)
    }

    /**
     * A built-in Glass style that prioritizes visibility of content behind the material.
     *
     * Its shallow blur stays constant across material sizes while its authored refraction and
     * distinct edge and lighting response remain recognizable when a renderer simplifies advanced
     * optical effects. It draws a thin dark edge outline on its left and right only and a stronger top
     * and bottom rim highlight. Its ordinary material response is the same in light and dark appearance;
     * reduced transparency may use an appearance-dependent opaque fallback. It writes the complete
     * material response while preserving separately composed
     * shape, background colour, tint, alpha, light position, and interaction presentation.
     */
    public val clear: GlassStyle = BuiltInGlassStyle.Clear
  }
}

/**
 * Creates a [GlassStyle] which runs [block] whenever a node resolves its style.
 *
 * [block] does not run during this call. It may run on any frame, so it must not have side
 * effects. It may read snapshot state: each consuming node observes those reads and applies a
 * change on the next frame without recomposition. Styles compare by identity, so `remember` or
 * hoist a Style rather than constructing one in each composition. Invalid values throw
 * [IllegalArgumentException] when [block] runs.
 */
public fun GlassStyle(block: GlassStyleScope.() -> Unit): GlassStyle = EvaluatedGlassStyle(block)

@Immutable
private class EvaluatedGlassStyle(
  private val block: GlassStyleScope.() -> Unit,
) : GlassStyle {
  fun replay(values: GlassStyleValues) {
    GlassStyleScope(values).block()
  }
}

@Immutable
private enum class BuiltInGlassStyle : GlassStyle {
  Regular,
  Clear,
  ;

  fun replay(values: GlassStyleValues, appearance: GlassSystemAppearance) {
    val selected = when (this) {
      Regular -> if (appearance == GlassSystemAppearance.Dark) GlassStyle.regularDark else GlassStyle.regularLight
      Clear -> GlassStyle.clearLight
    }
    values.isClear = this == Clear
    selected.replay(values, appearance)
  }
}

@Immutable
private class CombinedGlassStyle(
  val styles: List<GlassStyle>,
) : GlassStyle {
  override fun equals(other: Any?): Boolean =
    this === other || (other is CombinedGlassStyle && styles == other.styles)

  override fun hashCode(): Int = styles.hashCode()

  fun replay(values: GlassStyleValues, appearance: GlassSystemAppearance) {
    for (style in styles) {
      style.replay(values, appearance)
    }
  }
}

private fun combineGlassStyles(
  first: GlassStyle,
  second: GlassStyle,
): GlassStyle {
  if (first === GlassStyle) return second
  if (second === GlassStyle) return first

  val firstStyles = if (first is CombinedGlassStyle) first.styles else listOf(first)
  val secondStyles = if (second is CombinedGlassStyle) second.styles else listOf(second)
  return CombinedGlassStyle(firstStyles + secondStyles)
}

/** Marks the nested receiver scopes used while building a [GlassStyle]. */
@DslMarker
public annotation class GlassStyleDsl

/**
 * Receiver for Glass appearance property writes.
 *
 * Property functions validate values when the Style's block runs. Invalid direct Glass numbers
 * throw [IllegalArgumentException], except that [alpha] is clamped into `0f..1f` and negative
 * [shape] corner radii are treated as zero, so animation overshoot never throws. Calling a
 * function again writes a later value which takes precedence.
 *
 * [shape] accepts [RoundedCornerShape] and [ContinuousRoundedCornerShape]. Glass derives its
 * surface geometry from corner radii and smoothing, so `PolygonShape` and `MorphPolygonShape`
 * cannot be used as Glass shapes. Use `Modifier.clip` on child content for a polygon clip.
 */
@GlassStyleDsl
public class GlassStyleScope internal constructor(
  private val values: GlassStyleValues,
) {
  /**
   * Declares the response evaluated by each node while it is hovered.
   *
   * The last declaration for this state wins. Pointer observation is installed only when hover or
   * press has a declaration, and observes without consuming application input.
   */
  public fun hovered(response: GlassInteractionScope.() -> Unit) {
    values.hoveredInteraction = buildGlassInteractionResponse(response)
  }

  /** Declares the response evaluated by each node while it is focused. */
  public fun focused(response: GlassInteractionScope.() -> Unit) {
    values.focusedInteraction = buildGlassInteractionResponse(response)
  }

  /**
   * Declares the response evaluated by each node while it is pressed.
   *
   * A raw touch or pointer press ends when the pointer is released, when a child consumes its
   * movement (as scroll containers do), or when the pointer moves beyond the node's bounds plus the
   * platform touch slop. A cancelled press does not resume if the pointer returns.
   *
   * A `PressInteraction` or `DragInteraction` from the `interactionSource` keeps the node pressed
   * until its release, cancel or stop. While a drag is active the light follows the latest pointer
   * position, and sits at the node centre if it has received no pointer events.
   * A gesture detector that emits no `DragInteraction` can emit `PressInteraction.Press` and
   * `Release` or `Cancel` on the shared `interactionSource` itself to stay pressed through a drag.
   */
  public fun pressed(response: GlassInteractionScope.() -> Unit) {
    values.pressedInteraction = buildGlassInteractionResponse(response)
  }

  /**
   * Sets the interaction-light radius as a fraction of the material's shortest side.
   *
   * The value must be finite and in the inclusive range `0f..2f`.
   */
  public fun interactionLightRadiusFraction(radiusFraction: Float) {
    val validated = requireFiniteInRange(
      "interactionLightRadiusFraction",
      radiusFraction,
      0f..2f,
      DOUBLE_INTERVAL_DOMAIN,
    )
    values.interactionLightRadiusFraction = validated
  }

  /**
   * Sets the animation used for focus and [InteractionSource]-derived positions.
   *
   * Direct mouse, stylus, and touch input tracks immediately.
   *
   * This presentation is replayed into fresh animation state owned by each consuming node.
   */
  public fun interactionPositionAnimationSpec(animationSpec: FiniteAnimationSpec<Offset>) {
    values.interactionPositionAnimationSpec = animationSpec
  }

  /**
   * Sets the rounded boundary used for refraction and masking.
   *
   * Without an authored shape, Glass uses [GlassDefaults.continuousShape]. Built-in styles never
   * write a shape, so an authored shape is kept whether it is written before or after them.
   */
  public fun shape(shape: RoundedCornerShape) {
    values.shape = shape
  }

  /**
   * Sets the rounded boundary used for refraction and masking, with continuous (iOS-style) corners.
   *
   * Masking, refraction, lighting, and the rim all follow the shape's
   * [smoothing][ContinuousRoundedCornerShape.smoothing]. Pass the same shape to `Modifier.clip` or
   * `Modifier.border` to match the Glass silhouette.
   */
  public fun shape(shape: ContinuousRoundedCornerShape) {
    values.shape = shape
  }

  /**
   * Sets the optical model used to refract and blur captured content.
   *
   * Replaces the whole model. To change part of the built-in model, copy it, for example
   * `optics(GlassOptics.regular.copy(blurRadius = OpticalSizeValue.Fixed(30.dp)))`.
   */
  public fun optics(optics: GlassOptics) {
    values.optics = optics
  }

  /**
   * Transforms the optics established by defaults and earlier Style writes.
   *
   * Every Style evaluation starts from [GlassStyle.regular], so the receiver is
   * [GlassOptics.regular] as modified by [LocalGlassStyle] and earlier writes in this Style.
   *
   * For example, `GlassStyle.clear.then { optics { copy(blurRadius = OpticalSizeValue.Fixed(4.dp)) } }`
   * changes Clear's blur without replacing its other optical values. Later optics writes or
   * built-in styles can replace the result.
   *
   * [transform] runs on each Style evaluation, not when the Style is constructed. Snapshot state
   * reads are observed by each consuming node. Keep it free of side effects. Invalid values are
   * rejected by [GlassOptics] construction, including [GlassOptics.copy].
   */
  public fun optics(transform: GlassOptics.() -> GlassOptics) {
    values.optics = values.optics.transform()
  }

  /** Sets finite specular-highlight intensity in the inclusive range `0f..1f`. */
  public fun specularIntensity(intensity: Float) {
    val validated = requireFiniteInRange("specularIntensity", intensity, 0f..1f, UNIT_INTERVAL_DOMAIN)
    values.specularIntensity = validated
  }

  /**
   * Sets the shape-following edge shadow rendered with the specular rim.
   *
   * The color alpha controls its strength. [Color.Transparent] disables the dark edge; its width
   * follows [edgeSoftness], keeping material geometry in one place.
   */
  public fun edgeShadow(color: Color) {
    require(color.isSpecified) { "edgeShadow must be specified" }
    values.edgeShadow = color
  }

  /**
   * Sets a thin, fixed-intensity light band drawn just inside the shape's edge, above content.
   *
   * The band is brightest on the top and bottom edges. [sides] scales the left and right edges
   * relative to the top and bottom: `0f` lights only the top and bottom, `1f` lights every edge
   * equally. Its distribution is independent of [lightPosition] and of the specular highlight.
   * The band follows merged container shapes. Limited renderers approximate it.
   *
   * [GlassStyle.regular] uses an intensity of `0.7f` (`0.25f` in dark appearance) and
   * [GlassStyle.clear] `1f`, each `1.dp` wide with `0f` sides; every Style evaluation starts from
   * Regular. An [intensity] of `0f` draws no band.
   *
   * @param intensity finite band opacity in the inclusive range `0f..1f`.
   * @param width specified, finite, non-negative band width measured inward from the edge.
   * @param sides finite left and right edge strength in the inclusive range `0f..1f`.
   */
  public fun rimHighlight(intensity: Float, width: Dp, sides: Float) {
    val validatedIntensity =
      requireFiniteInRange("rimHighlight.intensity", intensity, 0f..1f, UNIT_INTERVAL_DOMAIN)
    val validatedWidth = requireSpecifiedFiniteNonNegative("rimHighlight.width", width)
    val validatedSides = requireFiniteInRange("rimHighlight.sides", sides, 0f..1f, UNIT_INTERVAL_DOMAIN)
    values.rimHighlightIntensity = validatedIntensity
    values.rimHighlightWidth = validatedWidth
    values.rimHighlightSides = validatedSides
  }

  /**
   * Sets a hard line of [width] drawn just outside the shape's boundary, composited with [color]'s
   * alpha over whatever lies behind the Glass.
   *
   * The line follows a container's merged shape, and limited renderers draw an equivalent stroke.
   * It is drawn whether or not the effect expands its layer bounds. [GlassStyle.regular] and
   * [GlassStyle.clear] draw black `0.7.dp` wide, strongest on the left and right; every Style
   * evaluation starts from Regular. [Color.Transparent] or a `0.dp` [width] draws nothing.
   *
   * [topAndBottomStrength] scales the top and bottom edges relative to the left and right, which
   * keep full strength, blending through corners by the shape's edge direction: `1f` draws the
   * same line on every edge, `0f` draws only the left and right. Its distribution is independent of
   * [lightPosition] and of the content behind the Glass. Limited renderers draw a uniform outline
   * at the mean of the side and top and bottom strengths.
   *
   * @param color the specified line color; its alpha controls the line's strength.
   * @param width specified, finite, non-negative line width measured outward from the boundary.
   * @param topAndBottomStrength finite top and bottom edge strength in the inclusive range `0f..1f`.
   */
  public fun edgeOutline(color: Color, width: Dp, topAndBottomStrength: Float = 1f) {
    require(color.isSpecified) { "edgeOutline.color must be specified" }
    val validatedWidth = requireSpecifiedFiniteNonNegative("edgeOutline.width", width)
    val validatedTopAndBottomStrength = requireFiniteInRange(
      "edgeOutline.topAndBottomStrength",
      topAndBottomStrength,
      0f..1f,
      UNIT_INTERVAL_DOMAIN,
    )
    values.edgeOutlineColor = color
    values.edgeOutlineWidth = validatedWidth
    values.edgeOutlineTopAndBottomStrength = validatedTopAndBottomStrength
  }

  /** Sets finite ambient-light response in the inclusive range `0f..1f`. */
  public fun ambientResponse(response: Float) {
    val validated = requireFiniteInRange("ambientResponse", response, 0f..1f, UNIT_INTERVAL_DOMAIN)
    values.ambientResponse = validated
  }

  /** Sets any specified color, including transparent, composited behind the captured input. */
  public fun backgroundColor(color: Color) {
    require(color.isSpecified) { "backgroundColor must be specified" }
    values.backgroundColor = color
  }

  /**
   * Sets the scrim used when fallback rendering cannot blur. [Color.Unspecified] selects the
   * automatic colour, [Color.Transparent] disables the scrim, and any other colour replaces it.
   * Reduced-transparency accessibility settings take precedence over this colour.
   */
  public fun fallbackColor(color: Color) {
    values.fallbackColor = color
  }

  /** Sets any specified tint, including transparent, applied to refracted content. */
  public fun tint(color: Color) {
    require(color.isSpecified) { "tint must be specified" }
    values.tint = color
  }

  /**
   * Sets a specified, finite, non-negative softening distance around the material boundary.
   * There is no authored upper limit.
   */
  public fun edgeSoftness(softness: Dp) {
    val validated = requireSpecifiedFiniteNonNegative("edgeSoftness", softness)
    values.edgeSoftness = validated
  }

  /**
   * Sets a specified, finite, non-negative floor on the distance Glass draws beyond its shape on
   * every side. [edgeOutline] adds its own extent; the larger of the two applies.
   */
  internal fun drawOutset(outset: Dp) {
    val validated = requireSpecifiedFiniteNonNegative("drawOutset", outset)
    values.drawOutset = validated
  }

  /**
   * Aligns the virtual light within each material's measured bounds.
   *
   * The default is [Alignment.Center]. Logical start and end alignments use the node's current
   * layout direction, and a shared Style is resolved independently for each consuming node's size.
   * [BiasAlignment] and [BiasAbsoluteAlignment] require finite horizontal and vertical biases;
   * finite values outside `-1f..1f` intentionally place the light beyond the material. Other
   * [Alignment] implementations retain their own contract and are not evaluated when the Style's
   * block runs.
   */
  public fun lightPosition(alignment: Alignment) {
    when (alignment) {
      is BiasAlignment -> validateLightPositionBiases(
        horizontalBias = alignment.horizontalBias,
        verticalBias = alignment.verticalBias,
      )
      is BiasAbsoluteAlignment -> validateLightPositionBiases(
        horizontalBias = alignment.horizontalBias,
        verticalBias = alignment.verticalBias,
      )
      else -> Unit
    }
    values.lightPosition = alignment
  }

  /** Sets finite chromatic dispersion strength in the inclusive range `0f..1f`. */
  public fun chromaticAberrationStrength(strength: Float) {
    val validated = requireFiniteInRange(
      "chromaticAberrationStrength",
      strength,
      0f..1f,
      UNIT_INTERVAL_DOMAIN,
    )
    values.chromaticAberrationStrength = validated
  }

  /**
   * Sets the surface cross-section used for lighting and [RefractionProfile.Surface] refraction.
   * [RefractionProfile.Edge] authors its sampling response independently.
   */
  public fun surfaceProfile(profile: SurfaceProfile) {
    values.surfaceProfile = profile
  }

  /** Sets the quality mode used to render chromatic aberration. */
  public fun chromaticAberrationMode(mode: ChromaticAberrationMode) {
    values.chromaticAberrationMode = mode
  }

  /**
   * Sets finite overall material opacity. Values outside `0f..1f`, such as animation overshoot,
   * are clamped into that range.
   */
  public fun alpha(alpha: Float) {
    values.alpha = requireFinite("alpha", alpha).coerceIn(0f, 1f)
  }

  /** Sets finite contrast adjustment in the inclusive range `-1f..1f`. */
  public fun contrast(contrast: Float) {
    val validated = requireFiniteInRange("contrast", contrast, -1f..1f, SIGNED_UNIT_INTERVAL_DOMAIN)
    values.contrast = validated
  }

  /** Sets finite white-point adjustment in the inclusive range `-1f..1f`. */
  public fun whitePoint(whitePoint: Float) {
    val validated = requireFiniteInRange(
      "whitePoint",
      whitePoint,
      -1f..1f,
      SIGNED_UNIT_INTERVAL_DOMAIN,
    )
    values.whitePoint = validated
  }

  /**
   * Sets the finite chroma multiplier in the inclusive range `0f..2f`.
   *
   * Values above `1f` request a chroma boost, bounded to preserve colours already within sRGB gamut.
   */
  public fun chromaMultiplier(multiplier: Float) {
    val validated = requireFiniteInRange("chromaMultiplier", multiplier, 0f..2f, DOUBLE_INTERVAL_DOMAIN)
    values.chromaMultiplier = validated
  }

  /** Sets the finite blend between generated and captured normals in inclusive `0f..1f`. */
  public fun contentNormalBlend(blend: Float) {
    val validated = requireFiniteInRange("contentNormalBlend", blend, 0f..1f, UNIT_INTERVAL_DOMAIN)
    values.contentNormalBlend = validated
  }

  /**
   * Sets a finite, non-negative exponent controlling specular highlight concentration.
   * There is no authored upper limit.
   */
  public fun specularExponent(exponent: Float) {
    val validated = requireFiniteNonNegative("specularExponent", exponent)
    values.specularExponent = validated
  }

  /**
   * Sets a finite, non-negative exponent controlling Fresnel response falloff.
   * There is no authored upper limit.
   */
  public fun fresnelExponent(exponent: Float) {
    val validated = requireFiniteNonNegative("fresnelExponent", exponent)
    values.fresnelExponent = validated
  }
}

private fun validateLightPositionBiases(horizontalBias: Float, verticalBias: Float) {
  requireFinite("lightPosition.horizontalBias", horizontalBias)
  requireFinite("lightPosition.verticalBias", verticalBias)
}

@Poko
internal class GlassStyleValues(
  var shape: CornerBasedShape = GlassDefaults.continuousShape,
  var optics: GlassOptics = GlassOptics.regular,
  var specularIntensity: Float = GlassDefaults.specularIntensity,
  var edgeShadow: Color = GlassDefaults.edgeShadow,
  var ambientResponse: Float = GlassDefaults.ambientResponse,
  var backgroundColor: Color = GlassDefaults.backgroundColor,
  var tint: Color = GlassDefaults.tint,
  var fallbackColor: Color = Color.Unspecified,
  var isClear: Boolean = false,
  var edgeSoftness: Dp = GlassDefaults.edgeSoftness,
  var lightPosition: Alignment = Alignment.Center,
  var chromaticAberrationStrength: Float = GlassDefaults.chromaticAberrationStrength,
  var surfaceProfile: SurfaceProfile = GlassDefaults.surfaceProfile,
  var chromaticAberrationMode: ChromaticAberrationMode = GlassDefaults.chromaticAberrationMode,
  var alpha: Float = GlassDefaults.alpha,
  var contrast: Float = GlassDefaults.contrast,
  var whitePoint: Float = GlassDefaults.whitePoint,
  var chromaMultiplier: Float = GlassDefaults.chromaMultiplier,
  var contentNormalBlend: Float = GlassDefaults.contentNormalBlend,
  var specularExponent: Float = GlassDefaults.specularExponent,
  var fresnelExponent: Float = GlassDefaults.fresnelExponent,
  var hoveredInteraction: GlassInteractionResponse? = null,
  var focusedInteraction: GlassInteractionResponse? = null,
  var pressedInteraction: GlassInteractionResponse? = null,
  var interactionLightRadiusFraction: Float = GlassDefaults.interactionLightRadiusFraction,
  var interactionPositionAnimationSpec: FiniteAnimationSpec<Offset> =
    GlassDefaults.interactionPositionAnimationSpec,
  var drawOutset: Dp = 0.dp,
  var rimHighlightIntensity: Float = 0f,
  var rimHighlightWidth: Dp = 0.dp,
  var rimHighlightSides: Float = 0f,
  var edgeOutlineColor: Color = Color.Transparent,
  var edgeOutlineWidth: Dp = 0.dp,
  var edgeOutlineTopAndBottomStrength: Float = 1f,
)

/** How far Glass draws beyond its shape: the [GlassStyleValues.drawOutset] floor or a visible outline. */
internal val GlassStyleValues.drawExtent: Dp
  get() = maxOf(drawOutset, if (edgeOutlineColor.alpha > 0f) edgeOutlineWidth else 0.dp)

internal fun resolveGlassStyleValues(
  localStyle: GlassStyle,
  explicitStyle: GlassStyle,
  appearance: GlassSystemAppearance = GlassSystemAppearance.Light,
): GlassStyleValues = GlassStyleValues().also { values ->
  GlassStyle.regular.replay(values, appearance)
  localStyle.replay(values, appearance)
  explicitStyle.replay(values, appearance)
}

internal enum class GlassSystemAppearance { Light, Dark }

private fun GlassStyle.replay(values: GlassStyleValues, appearance: GlassSystemAppearance) {
  when (this) {
    GlassStyle -> Unit
    is EvaluatedGlassStyle -> replay(values)
    is BuiltInGlassStyle -> replay(values, appearance)
    is CombinedGlassStyle -> replay(values, appearance)
  }
}
