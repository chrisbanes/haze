// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import kotlin.jvm.JvmInline

@JvmInline
internal value class GlassDirtyMask(private val value: Long = 0L) {
  operator fun plus(flag: Long): GlassDirtyMask = GlassDirtyMask(value or flag)

  operator fun minus(flag: Long): GlassDirtyMask = GlassDirtyMask(value and flag.inv())

  operator fun contains(flag: Long): Boolean = (flag and value) == flag

  fun any(flag: Long): Boolean = (flag and value) != 0L

  fun isEmpty(): Boolean = value == 0L
}

@Suppress("ConstPropertyName", "ktlint:standard:property-naming")
internal object GlassDirtyFields {
  const val Optics: Long = 0b1L
  const val SpecularIntensity: Long = Optics shl 1
  const val AmbientResponse: Long = SpecularIntensity shl 1
  const val BackgroundColor: Long = AmbientResponse shl 1
  const val Tint: Long = BackgroundColor shl 1
  const val EdgeSoftness: Long = Tint shl 1
  const val EdgeShadow: Long = EdgeSoftness shl 1
  const val LightPosition: Long = EdgeShadow shl 1
  const val ChromaticAberration: Long = LightPosition shl 1
  const val Shape: Long = ChromaticAberration shl 1
  const val SurfaceProfile: Long = Shape shl 1
  const val ChromaticAberrationMode: Long = SurfaceProfile shl 1
  const val Alpha: Long = ChromaticAberrationMode shl 1
  const val Contrast: Long = Alpha shl 1
  const val WhitePoint: Long = Contrast shl 1
  const val ChromaMultiplier: Long = WhitePoint shl 1
  const val ContentNormalBlend: Long = ChromaMultiplier shl 1
  const val SpecularExponent: Long = ContentNormalBlend shl 1
  const val FresnelExponent: Long = SpecularExponent shl 1
  const val Style: Long = FresnelExponent shl 1
  const val InteractionLayerBounds: Long = Style shl 1
  const val Interaction: Long = InteractionLayerBounds shl 1
  const val RuntimeEffectFactory: Long = Interaction shl 1
  const val PerformanceMode: Long = RuntimeEffectFactory shl 1
  const val Accessibility: Long = PerformanceMode shl 1
  const val MergedField: Long = Accessibility shl 1
  const val OpticalSize: Long = MergedField shl 1
  const val DrawOutset: Long = OpticalSize shl 1
  const val RimHighlight: Long = DrawOutset shl 1
  const val EdgeOutline: Long = RimHighlight shl 1

  const val InvalidateFlags: Long =
    Optics or
      SpecularIntensity or
      AmbientResponse or
      BackgroundColor or
      Tint or
      EdgeSoftness or
      EdgeShadow or
      LightPosition or
      ChromaticAberration or
      Shape or
      SurfaceProfile or
      ChromaticAberrationMode or
      Alpha or
      Contrast or
      WhitePoint or
      ChromaMultiplier or
      ContentNormalBlend or
      SpecularExponent or
      FresnelExponent or
      Style or
      Interaction or
      RuntimeEffectFactory or
      PerformanceMode or
      Accessibility or
      MergedField or OpticalSize or DrawOutset or RimHighlight or EdgeOutline

  const val LayerBoundsFlags: Long =
    Optics or ChromaticAberration or EdgeSoftness or Shape or InteractionLayerBounds or Accessibility or
      MergedField or OpticalSize or DrawOutset

  const val All: Long = InvalidateFlags or LayerBoundsFlags

  const val DelegateSelectionFlags: Long = RuntimeEffectFactory

  const val StyleResolutionFlags: Long = InvalidateFlags and Interaction.inv()
  const val ClipDecisionFlags: Long = Shape or EdgeSoftness or Accessibility
}
