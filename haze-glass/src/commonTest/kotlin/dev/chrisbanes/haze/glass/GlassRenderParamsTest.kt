// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("DEPRECATION")

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntSize
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isCloseTo
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isGreaterThan
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import dev.chrisbanes.haze.HazeProgressive
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlin.test.Test

class GlassRenderParamsTest {
  @Test
  fun fallbackColor_resolvesAutomaticOverrideAndAccessibilitySeparately() {
    val effect = GlassRuntimeEffect()
    fun resolve() = resolveGlassStyle(effect, Size(200f, 200f), Density(1f), LayoutDirection.Ltr)
    effect.style = GlassStyle.regular
    val regular = resolve().fallbackColor
    effect.style = GlassStyle.clear
    val clear = resolve().fallbackColor
    assertThat(regular.alpha).isGreaterThan(clear.alpha)
    effect.systemAppearance = GlassSystemAppearance.Dark
    assertThat(resolve().fallbackColor).isEqualTo(clear)
    effect.style = GlassStyle.regular
    assertThat(resolve().fallbackColor.red).isEqualTo(0f)
    effect.style = GlassStyle { fallbackColor(Color.Transparent) }
    assertThat(resolve().fallbackColor).isEqualTo(Color.Transparent)
    val authored = Color.Red.copy(alpha = 0.4f)
    effect.style = GlassStyle { fallbackColor(authored) }
    assertThat(resolve().fallbackColor).isEqualTo(authored)
    effect.accessibilitySettings = GlassAccessibilitySettings(reduceTransparency = true)
    assertThat(resolve().fallbackBaseColor).isEqualTo(Color.Black)
    assertThat(resolve().fallbackColor).isEqualTo(authored)
  }

  @Test
  fun reducedTransparencyFallbackColor_requiresSpecifiedOpaqueOverride() {
    for (color in listOf(Color.Unspecified, Color.Transparent, Color.Red.copy(alpha = 0.5f))) {
      assertFailure { GlassAccessibilitySettings(reducedTransparencyFallbackColor = color) }
        .isInstanceOf<IllegalArgumentException>()
    }
  }

  @Test
  fun reducedTransparencyFallbackColor_doesNotChangeFullRendererOptics() {
    val effect = GlassRuntimeEffect().apply {
      accessibilitySettings = GlassAccessibilitySettings(reduceTransparency = true)
    }
    fun resolve() = resolveGlassStyle(effect, Size(100f, 100f), Density(1f), LayoutDirection.Ltr)
    val automatic = resolve()
    effect.accessibilitySettings = GlassAccessibilitySettings(true, reducedTransparencyFallbackColor = Color.Green)
    val overridden = resolve()
    assertThat(overridden.copy(fallbackBaseColor = automatic.fallbackBaseColor)).isEqualTo(automatic)
    assertThat(overridden.fallbackBaseColor).isEqualTo(Color.Green)
    val coordinates = GlassCoordinates(Size(100f, 100f), Offset.Zero, Size(100f, 100f), 1f)
    assertThat(buildGlassRenderParams(overridden, coordinates)).isEqualTo(buildGlassRenderParams(automatic, coordinates))
  }

  @Test
  fun edgeWidth_resolvesIndependentlyOfMaterialSizeAndSurfaceHeight() {
    for (size in listOf(Size(240f, 64f), Size(280f, 176f), Size.Zero)) {
      val optics = GlassOptics(refractionProfile = RefractionProfile.Edge(28.dp))
      assertThat(resolveGlassOptics(optics, size, Density(3f)).refractionProfile)
        .isEqualTo(ResolvedRefractionProfile.Edge(84f))
      assertThat(
        resolveGlassOptics(optics.copy(refractionHeightFraction = 0f), size, Density(3f))
          .refractionProfile,
      ).isEqualTo(ResolvedRefractionProfile.Edge(84f))
      assertThat(resolveGlassOptics(GlassOptics(), size, Density(3f)).refractionProfile)
        .isEqualTo(ResolvedRefractionProfile.Surface)
      assertThat(
        resolveGlassOptics(
          optics.copy(refractionProfile = RefractionProfile.Edge(0.dp)),
          size,
          Density(3f),
        ).refractionProfile,
      ).isEqualTo(ResolvedRefractionProfile.Edge(0f))
    }
    assertThat(
      resolveGlassOptics(
        GlassOptics(refractionProfile = RefractionProfile.Edge(Float.MAX_VALUE.dp)),
        Size(200f, 100f),
        Density(3f),
      ).refractionProfile,
    ).isEqualTo(ResolvedRefractionProfile.Edge(16_384f))
  }

  @Test
  fun accessibilitySettings_diffuseBlurAndStrengthenMaterialSeparation() {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        optics(GlassOptics(blurRadius = OpticalSizeValue.Fixed(30.dp), depth = OpticalSizeValue.Fixed(0f)))
        specularIntensity(0f)
        edgeShadow(androidx.compose.ui.graphics.Color.Transparent)
        edgeSoftness(0.dp)
        contrast(0f)
      }
      accessibilitySettings = GlassAccessibilitySettings(
        reduceTransparency = true,
        increaseContrast = true,
        showBorders = true,
      )
    }

    val resolved = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(100f, 100f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )

    assertThat(resolved.resolvedOptics.blurRadiusPx).isEqualTo(45f)
    assertThat(resolved.resolvedOptics.depth).isEqualTo(1f)
    assertThat(resolved.contrast).isEqualTo(0.16f)
    assertThat(resolved.specularIntensity).isEqualTo(0.58f)
    assertThat(resolved.edgeSoftnessPx).isEqualTo(1f)
    assertThat(resolved.edgeShadow.alpha).isCloseTo(0.32f, 0.002f)
  }

  @Test
  fun resolveGlassStyle_drawOutset_resolvesPx() {
    fun resolve(style: GlassStyle) = resolveGlassStyle(
      effect = GlassRuntimeEffect().apply { this.style = style },
      materialSizePx = Size(100f, 100f),
      density = Density(2f),
      layoutDirection = LayoutDirection.Ltr,
    )

    assertThat(resolve(GlassStyle { drawOutset(4.dp) }).drawOutsetPx).isEqualTo(8f)
    // The built-in 0.7.dp outline sets the extent unless it is disabled.
    assertThat(resolve(GlassStyle).drawOutsetPx).isEqualTo(1.4f)
    assertThat(resolve(GlassStyle { noBuiltInEdges() }).drawOutsetPx).isEqualTo(0f)
  }

  @Test
  fun resolveGlassStyle_edgeOutline_resolvesPxAndExtent() {
    fun resolve(style: GlassStyle) = resolveGlassStyle(
      effect = GlassRuntimeEffect().apply { this.style = style },
      materialSizePx = Size(100f, 100f),
      density = Density(2f),
      layoutDirection = LayoutDirection.Ltr,
    )

    val outlined = resolve(GlassStyle { edgeOutline(Color.Black, 3.dp) })
    assertThat(outlined.edgeOutline.widthPx).isEqualTo(6f)
    assertThat(outlined.drawOutsetPx).isEqualTo(6f)
    assertThat(
      resolve(
        GlassStyle {
          edgeOutline(Color.Black, 3.dp)
          drawOutset(10.dp)
        },
      ).drawOutsetPx,
    ).isEqualTo(20f)
    listOf(Color.Transparent to 3.dp, Color.Black to 0.dp).forEach { (color, width) ->
      val hidden = resolve(GlassStyle { edgeOutline(color, width) })
      assertThat(hidden.drawOutsetPx, "$color $width").isEqualTo(0f)
      assertThat(hidden.edgeOutline, "$color $width").isEqualTo(GlassEdgeOutline.None)
    }
  }

  @Test
  fun resolveGlassStyle_invisibleRimHighlight_resolvesToNone() {
    fun resolve(style: GlassStyle) = resolveGlassStyle(
      effect = GlassRuntimeEffect().apply { this.style = style },
      materialSizePx = Size(100f, 100f),
      density = Density(2f),
      layoutDirection = LayoutDirection.Ltr,
    )

    assertThat(resolve(GlassStyle { rimHighlight(0.8f, 3.dp, 0.5f) }).rimHighlight)
      .isEqualTo(GlassRimHighlight(0.8f, 6f, 0.5f))
    listOf(0f to 1.dp, 0.8f to 0.dp).forEach { (intensity, width) ->
      val hidden = resolve(GlassStyle { rimHighlight(intensity, width, 0.5f) })
      assertThat(hidden.rimHighlight, "$intensity $width").isEqualTo(GlassRimHighlight.None)
    }
  }

  @Test
  fun buildGlassRenderParams_edgeOutline_scalesWidthAndKeepsRimForOutlineOnly() {
    val style = resolveGlassStyle(
      effect = GlassRuntimeEffect().apply {
        style = GlassStyle {
          specularIntensity(0f)
          edgeShadow(Color.Transparent)
          edgeOutline(Color.Black, 3.dp)
        }
      },
      materialSizePx = Size(100f, 100f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )
    val params = buildGlassRenderParams(
      style,
      GlassCoordinates(
        sampleSize = Size(50f, 50f),
        materialOrigin = Offset.Zero,
        materialSize = Size(50f, 50f),
        scaleFactor = 0.5f,
      ),
    )

    assertThat(params.edgeOutline).isEqualTo(GlassEdgeOutline(Color.Black, 1.5f))
    assertThat(hasGlassRim(params.specularIntensity, params.edgeShadow, params.rimHighlight, params.edgeOutline)).isTrue()
    assertThat(hasGlassRim(0f, Color.Transparent, GlassRimHighlight.None, GlassEdgeOutline.None)).isFalse()
  }

  @Test
  fun buildGlassRenderParams_edgeOutlineTopAndBottomStrength_reachesRimKey() {
    fun params(strength: Float) = buildGlassRenderParams(
      resolveGlassStyle(
        effect = GlassRuntimeEffect().apply { style = GlassStyle { edgeOutline(Color.Black, 3.dp, strength) } },
        materialSizePx = Size(100f, 100f),
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
      ),
      GlassCoordinates(
        sampleSize = Size(50f, 50f),
        materialOrigin = Offset.Zero,
        materialSize = Size(50f, 50f),
        scaleFactor = 0.5f,
      ),
    )

    val weighted = params(0.25f)
    assertThat(weighted.edgeOutline).isEqualTo(GlassEdgeOutline(Color.Black, 1.5f, 0.25f))
    assertThat(weighted.rimEffectKey()).isNotEqualTo(params(1f).rimEffectKey())
    // An invisible outline is None whatever its strength.
    val hidden = resolveGlassStyle(
      effect = GlassRuntimeEffect().apply { style = GlassStyle { edgeOutline(Color.Transparent, 3.dp, 0f) } },
      materialSizePx = Size(100f, 100f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )
    assertThat(hidden.edgeOutline).isEqualTo(GlassEdgeOutline.None)
  }

  @Test
  fun reduceTransparency_raisesShallowBlurToMinimum() {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle { optics(GlassOptics(blurRadius = OpticalSizeValue.Fixed(1.dp))) }
      accessibilitySettings = GlassAccessibilitySettings(reduceTransparency = true)
    }

    val resolved = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(100f, 100f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )

    assertThat(resolved.resolvedOptics.blurRadiusPx).isEqualTo(20f)
  }

  @Test
  fun reduceTransparency_removesProgressiveMask() {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        optics(GlassOptics(progressive = HazeProgressive.verticalGradient()))
      }
      accessibilitySettings = GlassAccessibilitySettings(reduceTransparency = true)
    }

    val resolved = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(100f, 100f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )

    assertThat(resolved.resolvedOptics.progressive).isNull()
  }

  @Test
  fun showBorders_enforcesVisibleEdgeForAuthoredHardEdgeStyle() {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        edgeShadow(androidx.compose.ui.graphics.Color.Transparent)
        edgeSoftness(0.dp)
        specularIntensity(0f)
      }
      accessibilitySettings = GlassAccessibilitySettings(showBorders = true)
    }

    val resolved = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(100f, 100f),
      density = Density(2f),
      layoutDirection = LayoutDirection.Ltr,
    )

    assertThat(resolved.edgeSoftnessPx).isEqualTo(2f)
    assertThat(resolved.specularIntensity).isEqualTo(0.58f)
    assertThat(resolved.edgeShadow.alpha).isCloseTo(0.32f, 0.002f)
  }

  @Test
  fun lightAlignment_defaultCenterPreservesFractionalPixelsForOddSize() {
    val materialSize = Size(101f, 81f)
    val effect = GlassRuntimeEffect()

    LayoutDirection.entries.forEach { layoutDirection ->
      val resolved = resolveGlassStyle(
        effect = effect,
        materialSizePx = materialSize,
        density = Density(1f),
        layoutDirection = layoutDirection,
      )

      assertThat(resolved.lightPosition, name = layoutDirection.name)
        .isEqualTo(Offset(50.5f, 40.5f))
    }
  }

  @Test
  fun lightAlignment_fractionalBiasPreservesSubpixelPositionAndLayoutDirection() {
    val materialSize = Size(101f, 81f)
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        lightPosition(BiasAlignment(horizontalBias = 0.25f, verticalBias = -0.5f))
      }
    }
    val expectedPositions = mapOf(
      LayoutDirection.Ltr to Offset(63.125f, 20.25f),
      LayoutDirection.Rtl to Offset(37.875f, 20.25f),
    )

    expectedPositions.forEach { (layoutDirection, expected) ->
      val resolved = resolveGlassStyle(
        effect = effect,
        materialSizePx = materialSize,
        density = Density(1f),
        layoutDirection = layoutDirection,
      )

      assertThat(resolved.lightPosition, name = layoutDirection.name).isEqualTo(expected)
    }
  }

  @Test
  fun lightAlignment_fractionalAbsoluteBiasPreservesSubpixelPosition() {
    val materialSize = Size(101f, 81f)
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle {
        lightPosition(BiasAbsoluteAlignment(horizontalBias = 0.25f, verticalBias = -0.5f))
      }
    }

    LayoutDirection.entries.forEach { layoutDirection ->
      val resolved = resolveGlassStyle(
        effect = effect,
        materialSizePx = materialSize,
        density = Density(1f),
        layoutDirection = layoutDirection,
      )

      assertThat(resolved.lightPosition, name = layoutDirection.name)
        .isEqualTo(Offset(63.125f, 20.25f))
    }
  }

  @Test
  fun lightAlignment_arbitraryAlignmentUsesComposeAlignmentContract() {
    val alignment = object : Alignment {
      override fun align(
        size: IntSize,
        space: IntSize,
        layoutDirection: LayoutDirection,
      ): IntOffset = IntOffset(space.width - 7, space.height - 9)
    }
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle { lightPosition(alignment) }
    }

    val resolved = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(101f, 81f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Rtl,
    )

    assertThat(resolved.lightPosition).isEqualTo(Offset(94f, 72f))
  }

  @Test
  fun lightAlignment_resolvesForEachSizeAndLayoutDirectionAndScalesOnce() {
    val alignments = listOf(
      LightAlignmentCase(Alignment.Center, 0.5f, 0.5f, 0.5f),
      LightAlignmentCase(Alignment.TopStart, 0f, 1f, 0f),
      LightAlignmentCase(Alignment.TopEnd, 1f, 0f, 0f),
      LightAlignmentCase(Alignment.BottomStart, 0f, 1f, 1f),
      LightAlignmentCase(Alignment.BottomEnd, 1f, 0f, 1f),
      LightAlignmentCase(Alignment.CenterStart, 0f, 1f, 0.5f),
      LightAlignmentCase(Alignment.CenterEnd, 1f, 0f, 0.5f),
    )
    val sizes = listOf(Size(100f, 80f), Size(240f, 120f))

    sizes.forEach { size ->
      LayoutDirection.entries.forEach { layoutDirection ->
        alignments.forEach { case ->
          val effect = GlassRuntimeEffect().apply {
            style = GlassStyle { lightPosition(case.alignment) }
          }
          val resolved = resolveGlassStyle(
            effect = effect,
            materialSizePx = size,
            density = Density(1f),
            layoutDirection = layoutDirection,
          )
          val expected = Offset(
            x = size.width * case.xFraction(layoutDirection),
            y = size.height * case.yFraction,
          )
          val rendered = buildGlassRenderParams(
            style = resolved,
            coordinates = GlassCoordinates(
              sampleSize = size * 0.5f,
              materialOrigin = Offset.Zero,
              materialSize = size * 0.5f,
              scaleFactor = 0.5f,
            ),
          )

          assertThat(
            resolved.lightPosition,
            name = "$size/$layoutDirection/${case.alignment}",
          ).isEqualTo(expected)
          assertThat(
            rendered.lightPosition,
            name = "$size/$layoutDirection/${case.alignment}/scaled",
          ).isEqualTo(expected * 0.5f)
        }
      }
    }
  }

  @Test
  fun interactionTopology_usesConfiguredWorstCaseInsteadOfAnimatedValues() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        hovered { lightingIntensity(0.4f) }
        pressed {
          refractionMultiplier(1.2f)
          whitePointDelta(0.1f)
        }
      }
    }

    effect.updateStyleInteractionSlots()
    assertThat(effect.interactionSlots.resolveInteractionTopology()).isEqualTo(
      GlassInteractionTopology(
        hasOptics = true,
        hasLighting = true,
        maxRefractionMultiplier = 1.2f,
      ),
    )
  }

  @Test
  fun interactionTopology_ignoresIdentityOnlyDeclarations() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        hovered {
          lightingIntensity(0f)
          refractionMultiplier(1f)
          whitePointDelta(0f)
        }
      }
    }

    effect.updateStyleInteractionSlots()
    assertThat(effect.interactionSlots.resolveInteractionTopology()).isEqualTo(
      GlassInteractionTopology(false, false, 1f),
    )
  }

  @Test
  fun interactionPatch_tracksPositionAndIncludesOpticalPadding() {
    val params = testRenderParams(
      coordinates = GlassCoordinates(
        sampleSize = Size(1000f, 600f),
        materialOrigin = Offset.Zero,
        materialSize = Size(1000f, 600f),
        scaleFactor = 1f,
      ),
      refractionStrength = 0.5f,
      refractionScalePx = 20f,
    )
    val topology = GlassInteractionTopology(true, true, 1.2f)
    val patch = checkNotNull(
      resolveGlassInteractionPatch(
        params = params,
        uniforms = GlassInteractionUniforms(Offset(500f, 300f), 60f, 1f, 1.1f, 0.04f),
        topology = topology,
      ),
    )

    assertThat(patch.bounds.width).isLessThan(1000)
    assertThat(patch.bounds.height).isLessThan(600)
    assertThat(patch.bounds.left).isLessThan(500 - 60)
    assertThat(patch.bounds.right).isGreaterThan(500 + 60)
    assertThat(patch.coordinates.sampleSize).isEqualTo(
      Size(patch.bounds.width.toFloat(), patch.bounds.height.toFloat()),
    )
  }

  @Test
  fun interactionPatch_movesCaptureBoundsIntoPatchSpace() {
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(1000f, 600f),
      layerOffset = Offset.Zero,
      materialSize = Size(1000f, 600f),
      scaleFactor = 1f,
      alignToPixels = true,
    )
    val patch = checkNotNull(
      resolveGlassInteractionPatch(
        params = testRenderParams(coordinates = coordinates, refractionStrength = 0.5f, refractionScalePx = 20f),
        // Near the right edge, so the captured layer ends inside the patch.
        uniforms = GlassInteractionUniforms(Offset(960f, 300f), 60f, 1f, 1.1f, 0.04f),
        topology = GlassInteractionTopology(true, true, 1.2f),
      ),
    )

    val capture = checkNotNull(coordinates.captureBounds)
    assertThat(patch.coordinates.captureBounds).isEqualTo(
      Rect(
        left = 0f,
        top = 0f,
        right = capture.right - patch.bounds.left,
        bottom = patch.bounds.height.toFloat(),
      ),
    )
  }

  @Test
  fun interactionPatch_clipsAtSampleEdge() {
    val params = testRenderParams(
      coordinates = GlassCoordinates(Size(200f, 100f), Offset.Zero, Size(200f, 100f), 1f),
      refractionStrength = 0.5f,
      refractionScalePx = 20f,
    )
    val topology = GlassInteractionTopology(true, true, 1.2f)
    val expectedSize = calculateGlassInteractionPatchSize(
      params = params,
      radiusFraction = 30f / params.coordinates.materialSize.minDimension,
      topology = topology,
    )
    val patch = checkNotNull(
      resolveGlassInteractionPatch(
        params,
        GlassInteractionUniforms(Offset(0f, 0f), 30f, 1f, 1.2f, 0.04f),
        topology,
      ),
    )

    assertThat(patch.bounds.left).isEqualTo(0)
    assertThat(patch.bounds.top).isEqualTo(0)
    assertThat(patch.bounds.size).isEqualTo(expectedSize)
    assertThat(patch.uniforms.position).isEqualTo(Offset.Zero)
  }

  @Test
  fun interactionPatchSize_isSmallerThanLargeSample() {
    val params = testRenderParams(
      coordinates = GlassCoordinates(Size(2000f, 1200f), Offset.Zero, Size(2000f, 1200f), 1f),
      refractionStrength = 0.5f,
      refractionScalePx = 20f,
    )

    val size = calculateGlassInteractionPatchSize(
      params,
      radiusFraction = 0.1f,
      topology = GlassInteractionTopology(true, true, 1.2f),
    )

    assertThat(size.width).isLessThan(2000)
    assertThat(size.height).isLessThan(1200)
  }

  @Test
  fun interactionOutputFeather_scalesWithRadiusAndKeepsSampleStepMinimum() {
    assertThat(
      calculateGlassInteractionOutputFeatherWidth(radiusPx = 200f, sampleStepPx = 1f),
      name = "radius-scaled feather",
    ).isEqualTo(50f)
    assertThat(
      calculateGlassInteractionOutputFeatherWidth(radiusPx = 2f, sampleStepPx = 1f),
      name = "sample-step minimum",
    ).isEqualTo(1f)
  }

  @Test
  fun interactionPatch_isIndependentOfPrecomputedBlur() {
    val coordinates = GlassCoordinates(
      Size(1000f, 600f),
      Offset.Zero,
      Size(1000f, 600f),
      1f,
    )
    val topology = GlassInteractionTopology(true, true, 1.2f)
    val uniforms = GlassInteractionUniforms(Offset(500f, 300f), 60f, 1f, 1.1f, 0.04f)
    val sharp = checkNotNull(
      resolveGlassInteractionPatch(
        testRenderParams(coordinates = coordinates),
        uniforms,
        topology,
      ),
    )
    val blurred = checkNotNull(
      resolveGlassInteractionPatch(
        testRenderParams(
          coordinates = coordinates,
          depth = 1f,
          blurRadiusPx = 38.5f,
        ),
        uniforms,
        topology,
      ),
    )

    assertThat(blurred.compositeBounds).isEqualTo(sharp.compositeBounds)
    assertThat(blurred.bounds).isEqualTo(sharp.bounds)
  }

  @Test
  fun interactionPatchSize_coversFractionallyPositionedRuntimePatch() {
    val params = testRenderParams(
      coordinates = GlassCoordinates(Size(1000f, 600f), Offset.Zero, Size(1000f, 600f), 1f),
      refractionStrength = 0.5f,
      refractionScalePx = 20f,
    )
    val topology = GlassInteractionTopology(true, true, 1.2f)
    val reserved = calculateGlassInteractionPatchSize(params, radiusFraction = 0.1f, topology)
    val runtime = checkNotNull(
      resolveGlassInteractionPatch(
        params,
        GlassInteractionUniforms(Offset(500.25f, 300.75f), 60f, 1f, 1.2f, 0.04f),
        topology,
      ),
    )

    assertThat(reserved.width).isGreaterThanOrEqualTo(runtime.bounds.width)
    assertThat(reserved.height).isGreaterThanOrEqualTo(runtime.bounds.height)
    assertPatchContainsCompositeBounds(runtime)

    val lightingParams = testRenderParams(
      coordinates = GlassCoordinates(Size(200f, 200f), Offset.Zero, Size(100f, 100f), 1f),
    )
    val lightingOnly = GlassInteractionTopology(false, true, 1f)
    listOf(
      Offset(10.4f, 10.4f),
      Offset(100.6f, 50.5f),
      Offset(195.6f, 195.3f),
    ).forEach { position ->
      val patch = checkNotNull(
        resolveGlassInteractionPatch(
          lightingParams,
          GlassInteractionUniforms(position, 5f, 1f, 1f, 0f),
          lightingOnly,
        ),
      )
      assertPatchContainsCompositeBounds(patch)
    }
  }

  private fun assertPatchContainsCompositeBounds(patch: GlassInteractionPatch) {
    assertThat(patch.compositeBounds.left).isGreaterThanOrEqualTo(patch.bounds.left)
    assertThat(patch.compositeBounds.top).isGreaterThanOrEqualTo(patch.bounds.top)
    assertThat(patch.compositeBounds.right).isLessThanOrEqualTo(patch.bounds.right)
    assertThat(patch.compositeBounds.bottom).isLessThanOrEqualTo(patch.bounds.bottom)
  }

  @Test
  fun interactionPatch_clampsOvershootingRefractionToConfiguredTopology() {
    val topology = GlassInteractionTopology(true, false, 1.1f)
    val patch = checkNotNull(
      resolveGlassInteractionPatch(
        testRenderParams(),
        GlassInteractionUniforms(Offset(50f, 40f), 20f, 1f, 1.5f, 0f),
        topology,
      ),
    )

    assertThat(patch.uniforms.refractionMultiplier).isEqualTo(1.1f)
  }

  @Test
  fun interactionPatch_localizesLightingUniformsForNonOriginPatch() {
    val position = Offset(500f, 300f)
    val patch = checkNotNull(
      resolveGlassInteractionPatch(
        testRenderParams(
          coordinates = GlassCoordinates(Size(1000f, 600f), Offset.Zero, Size(1000f, 600f), 1f),
        ),
        GlassInteractionUniforms(position, 60f, 1f, 1f, 0f),
        GlassInteractionTopology(false, true, 1f),
      ),
    )

    assertThat(patch.uniforms.position).isEqualTo(
      position - Offset(patch.bounds.left.toFloat(), patch.bounds.top.toFloat()),
    )
  }

  @Test
  fun resolvedStyle_propagatesValidBoundariesEquallyAcrossPrecedenceLevels() {
    val inheritedStyle = GlassStyle {
      specularIntensity(1f)
      ambientResponse(0f)
      specularExponent(Float.MAX_VALUE)
      fresnelExponent(0f)
      alpha(1f)
      contrast(1f)
      whitePoint(-1f)
      chromaMultiplier(2f)
      edgeSoftness(Float.MAX_VALUE.dp)
      contentNormalBlend(1f)
      chromaticAberrationStrength(0f)
    }
    val effects = listOf(
      GlassRuntimeEffect().apply { style = inheritedStyle },
      GlassRuntimeEffect().apply { compositionLocalStyle = inheritedStyle },
    )
    val size = Size(100f, 80f)
    val density = Density(1f)
    val resolved = effects.map {
      resolveGlassStyle(it, size, density, LayoutDirection.Ltr)
    }

    assertThat(resolved[1]).isEqualTo(resolved[0])
    assertThat(resolved[0].specularIntensity).isEqualTo(1f)
    assertThat(resolved[0].ambientResponse).isEqualTo(0f)
    assertThat(resolved[0].specularExponent).isEqualTo(Float.MAX_VALUE)
    assertThat(resolved[0].fresnelExponent).isEqualTo(0f)
    assertThat(resolved[0].alpha).isEqualTo(1f)
    assertThat(resolved[0].contrast).isEqualTo(1f)
    assertThat(resolved[0].whitePoint).isEqualTo(-1f)
    assertThat(resolved[0].chromaMultiplier).isEqualTo(2f)
    assertThat(resolved[0].edgeSoftnessPx).isEqualTo(Float.MAX_VALUE)
    assertThat(resolved[0].contentNormalBlend).isEqualTo(1f)
    assertThat(resolved[0].chromaticAberrationStrength).isEqualTo(0f)

    val rect = Rect(0f, 0f, size.width, size.height)
    val bounds = effects.map { it.calculateLayerBounds(rect, density) }
    assertThat(bounds[1]).isEqualTo(bounds[0])
  }

  @Test
  fun resolvedStyle_densityOverflowUsesSafeDefaultEdgeSoftness() {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle { edgeSoftness(Float.MAX_VALUE.dp) }
    }
    val density = Density(2f)

    val resolved = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(100f, 80f),
      density = density,
      layoutDirection = LayoutDirection.Ltr,
    )

    assertThat(resolved.edgeSoftnessPx)
      .isEqualTo(with(density) { GlassDefaults.edgeSoftness.toPx() })
  }

  @Test
  fun builtInStyles_respectAccessibilityPrecedence() {
    for (appearance in GlassSystemAppearance.entries) {
      for (builtIn in listOf(GlassStyle.regular, GlassStyle.clear)) {
        val effect = GlassRuntimeEffect().apply {
          systemAppearance = appearance
          style = builtIn.then { alpha(0.7f) }
          accessibilitySettings = GlassAccessibilitySettings(
            reduceTransparency = true,
            increaseContrast = true,
            showBorders = true,
          )
        }
        fun resolve() = resolveGlassStyle(effect, Size(280f, 176f), Density(1f), LayoutDirection.Ltr)
        val resolved = resolve()
        assertThat(resolved.fallbackBaseColor)
          .isEqualTo(if (appearance == GlassSystemAppearance.Dark) Color.Black else Color.White)
        assertThat(resolved.alpha).isEqualTo(0.7f)
        assertThat(resolved.resolvedOptics.depth).isEqualTo(1f)
        assertThat(resolved.resolvedOptics.blurRadiusPx).isGreaterThanOrEqualTo(20f)
        assertThat(resolved.contrast).isGreaterThanOrEqualTo(0.16f)
        assertThat(resolved.specularIntensity).isGreaterThanOrEqualTo(0.58f)
        effect.accessibilitySettings = GlassAccessibilitySettings(
          reduceTransparency = true,
          reducedTransparencyFallbackColor = Color.Blue,
        )
        assertThat(resolve().fallbackBaseColor).isEqualTo(Color.Blue)
      }
    }
  }

  @Test
  fun resolvedStyle_nonFiniteCornerRadiiUseSafeDefaultRadii() {
    val defaultRadii = GlassDefaults.continuousShape.toCornerRadiiPx(
      layerSize = Size(100f, 80f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )

    listOf(Float.NaN, Float.POSITIVE_INFINITY).forEach { invalidRadius ->
      val resolved = resolveGlassStyle(
        effect = effectWithShape(RoundedCornerShape(fixedPxCorner(invalidRadius))),
        materialSizePx = Size(100f, 80f),
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
      )

      assertThat(resolved.cornerRadii).isEqualTo(defaultRadii)
    }
  }

  @Test
  fun resolvedStyle_negativeCornerRadiiAreClampedToZero() {
    val allNegative = effectWithShape(RoundedCornerShape(fixedPxCorner(-1f)))
    val mixed = effectWithShape(
      RoundedCornerShape(
        topStart = fixedPxCorner(-4f),
        topEnd = fixedPxCorner(12f),
        bottomEnd = fixedPxCorner(12f),
        bottomStart = fixedPxCorner(12f),
      ),
    )

    assertThat(
      resolveGlassStyle(allNegative, Size(100f, 80f), Density(1f), LayoutDirection.Ltr).cornerRadii,
    ).isEqualTo(CornerRadii.zero)
    assertThat(
      resolveGlassStyle(mixed, Size(100f, 80f), Density(1f), LayoutDirection.Ltr).cornerRadii,
    ).isEqualTo(CornerRadii(topLeft = 0f, topRight = 12f, bottomRight = 12f, bottomLeft = 12f))
    // Finite negative corners are drawn square; non-finite ones fall back to the rounded default.
    val size = Size(100f, 80f)
    assertThat(RoundedCornerShape(fixedPxCorner(-1f)).resolveCornerRadiiPx(size, Density(1f), LayoutDirection.Ltr).isZero())
      .isTrue()
    assertThat(
      RoundedCornerShape(fixedPxCorner(Float.NEGATIVE_INFINITY)).resolveCornerRadiiPx(size, Density(1f), LayoutDirection.Ltr).isZero(),
    ).isFalse()
  }

  private fun fixedPxCorner(px: Float): CornerSize = object : CornerSize {
    override fun toPx(shapeSize: Size, density: Density): Float = px
  }

  private fun effectWithShape(shape: RoundedCornerShape): GlassRuntimeEffect =
    GlassRuntimeEffect().apply { style = style.then { shape(shape) } }

  @Test
  fun resolvedStyle_propagatesCornerSizeConversionFailures() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        shape(
          RoundedCornerShape(
            object : CornerSize {
              override fun toPx(shapeSize: Size, density: Density): Float {
                throw IllegalArgumentException("custom corner conversion failed")
              }
            },
          ),
        )
      }
    }

    assertFailure {
      resolveGlassStyle(
        effect = effect,
        materialSizePx = Size(100f, 80f),
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
      )
    }.isInstanceOf<IllegalArgumentException>()
      .hasMessage("custom corner conversion failed")
  }

  @Test
  fun mergedField_resolvesOpticsFromOpticalSizeAndScalesWithInput() {
    val field = mergedField(
      mergedMember(10f, 20f, 100f, 40f, radius = 20f),
      mergedMember(130f, 20f, 100f, 40f, radius = 20f),
      opticalSize = Size(100f, 40f),
    )
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle { optics(GlassOptics(refractionHeightFraction = 0.5f)) }
      mergedField = field
    }
    val materialSize = Size(260f, 120f)
    val style = resolveGlassStyle(effect, materialSize, Density(1f), LayoutDirection.Ltr)
    val memberSized = resolveGlassStyle(
      GlassRuntimeEffect().apply { this.style = effect.style },
      Size(100f, 40f),
      Density(1f),
      LayoutDirection.Ltr,
    )
    val layerSized = resolveGlassStyle(
      GlassRuntimeEffect().apply { this.style = effect.style },
      materialSize,
      Density(1f),
      LayoutDirection.Ltr,
    )
    assertThat(style.resolvedOptics).isEqualTo(memberSized.resolvedOptics)
    assertThat(style.resolvedOptics.refractionHeightPx).isLessThan(layerSized.resolvedOptics.refractionHeightPx)

    val params = buildGlassRenderParams(
      style,
      GlassCoordinates(materialSize * 0.5f, Offset.Zero, materialSize * 0.5f, 0.5f),
    )
    assertThat(params.mergedField).isEqualTo(field.scaled(0.5f))
  }

  @Test
  fun mergedField_preparedRenderDropsInteractionLayers() {
    val field = mergedField(mergedMember(0f, 0f, 100f, 80f))
    val coordinates = GlassCoordinates(Size(100f, 80f), Offset.Zero, Size(100f, 80f), 1f)
    val params = testRenderParams(depth = 0.5f, blurRadiusPx = 12f).copy(
      coordinates = coordinates,
      mergedField = field,
    )
    val interaction = GlassInteractionUniforms(Offset(50f, 40f), 30f, 1f, 1.5f, 0.2f)
    val prepared = buildGlassPreparedRender(
      params = params,
      interactionUniforms = interaction,
      alpha = 1f,
      outputSize = IntSize(100, 80),
    )
    assertThat(prepared.interactionTopology.hasAnyLayer).isFalse()
    assertThat(prepared.interactionPatchSize).isEqualTo(IntSize.Zero)
  }

  @Test
  fun preparedRender_carriesValidatedAlphaForRuntimeDrawing() {
    val effect = GlassRuntimeEffect().apply {
      style = GlassStyle { alpha(1f) }
    }
    val style = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(100f, 80f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )
    val coordinates = GlassCoordinates(
      sampleSize = Size(100f, 80f),
      materialOrigin = Offset.Zero,
      materialSize = Size(100f, 80f),
      scaleFactor = 1f,
    )

    val prepared = buildGlassPreparedRender(
      params = buildGlassRenderParams(style, coordinates),
      interactionUniforms = resolveGlassInteraction(
        state = GlassInteractionRenderState(Offset.Zero),
        radiusFraction = 0f,
      ).uniforms(coordinates),
      alpha = style.alpha,
      outputSize = coordinates.materialSize.roundToIntSize(),
    )

    assertThat(prepared.alpha).isEqualTo(1f)
  }

  @Test
  fun retainedPlan_depthZeroOmitsBlurAndDepthLayers() {
    val plan = buildGlassLayerPlan(
      sampleSize = IntSize(100, 100),
      blurRadiusPx = 0f,
      depth = 0f,
      allowNativeWideBlur = true,
      refractionDetailActive = false,
      rimActive = true,
      interactionPatchSize = IntSize.Zero,
      interactionOpticsActive = false,
      interactionLightingActive = false,
    )

    // Fused and multi-pass plans agree when there is no blur, detail or interaction.
    assertThat(plan.layers.map { it.kind }).isEqualTo(
      listOf(GlassRetainedLayerKind.Source, GlassRetainedLayerKind.Optical, GlassRetainedLayerKind.Rim),
    )
  }

  @Test
  fun retainedPlan_partialDepthCountsBlurAndDepthLayers() {
    val layerBlurSize = IntSize(50, 50)
    val plan = buildGlassLayerPlan(
      sampleSize = IntSize(100, 100),
      blurRadiusPx = 12f,
      depth = 0.5f,
      allowNativeWideBlur = true,
      refractionDetailActive = false,
      rimActive = true,
      interactionPatchSize = IntSize.Zero,
      interactionOpticsActive = false,
      interactionLightingActive = false,
      layerBlurSize = layerBlurSize,
    )

    if (supportsFusedGlassRenderEffect) {
      // The fused effect mixes depth itself and retains only the reduced layer blur.
      assertThat(plan.layers).isEqualTo(
        listOf(
          GlassRetainedLayer(GlassRetainedLayerKind.Source, IntSize(100, 100)),
          GlassRetainedLayer(GlassRetainedLayerKind.Blurred, layerBlurSize),
          GlassRetainedLayer(GlassRetainedLayerKind.Optical, IntSize(100, 100)),
          GlassRetainedLayer(GlassRetainedLayerKind.Rim, IntSize(100, 100)),
        ),
      )
    } else {
      assertThat(plan.layers.map { it.kind }).isEqualTo(
        listOf(
          GlassRetainedLayerKind.Source,
          GlassRetainedLayerKind.Blurred,
          GlassRetainedLayerKind.DepthMixed,
          GlassRetainedLayerKind.Optical,
          GlassRetainedLayerKind.Rim,
        ),
      )
    }
  }

  @Test
  fun retainedPlan_interactionCountsCompositeGraph() {
    val plan = buildGlassLayerPlan(
      sampleSize = IntSize(100, 100),
      blurRadiusPx = 0f,
      depth = 0f,
      allowNativeWideBlur = true,
      refractionDetailActive = true,
      rimActive = true,
      interactionPatchSize = IntSize(48, 48),
      interactionOpticsActive = true,
      interactionLightingActive = true,
    )

    if (supportsFusedGlassRenderEffect) {
      // The fused effect renders detail and interaction optics in its own pass.
      assertThat(plan.layers.map { it.kind }).containsExactly(
        GlassRetainedLayerKind.Source,
        GlassRetainedLayerKind.Optical,
        GlassRetainedLayerKind.Rim,
        GlassRetainedLayerKind.InteractionLighting,
      )
    } else {
      assertThat(plan.layers.map { it.kind }).containsExactly(
        GlassRetainedLayerKind.Source,
        GlassRetainedLayerKind.Optical,
        GlassRetainedLayerKind.RefractionDetail,
        GlassRetainedLayerKind.RefractionDetailCoverage,
        GlassRetainedLayerKind.RefractionComposite,
        GlassRetainedLayerKind.Rim,
        GlassRetainedLayerKind.InteractionOptical,
        GlassRetainedLayerKind.InteractionDetail,
        GlassRetainedLayerKind.InteractionDetailCoverage,
        GlassRetainedLayerKind.InteractionComposite,
        GlassRetainedLayerKind.InteractionLighting,
      )
    }
  }

  @Test
  fun retainedPlan_usesFullSampleSizeForNativeWideBlur() {
    val plan = buildGlassLayerPlan(
      sampleSize = IntSize(1_000, 500),
      blurRadiusPx = 100f,
      depth = 1f,
      allowNativeWideBlur = true,
      refractionDetailActive = false,
      rimActive = true,
      interactionPatchSize = IntSize.Zero,
      interactionOpticsActive = false,
      interactionLightingActive = false,
    )
    // Without a reduced layer blur, the fused effect chains the platform blur and retains none.
    assertThat(
      plan.layers.filter { it.kind.name.startsWith("Blur") },
    ).isEqualTo(
      if (supportsFusedGlassRenderEffect) {
        emptyList()
      } else {
        listOf(GlassRetainedLayer(GlassRetainedLayerKind.Blurred, IntSize(1_000, 500)))
      },
    )
  }

  @Test
  fun samplePadding_nonFiniteInputsReturnsFiniteNonNegativeValue() {
    val padding = calculateGlassSamplePaddingPx(
      blurRadiusPx = Float.NaN,
      refractionScale = Float.POSITIVE_INFINITY,
      refractionStrength = Float.NEGATIVE_INFINITY,
      chromaticAberrationStrength = Float.NaN,
      edgeSoftnessPx = Float.POSITIVE_INFINITY,
      foregroundOutsetPx = Float.NaN,
    )

    assertThat(padding.isFinite()).isTrue()
    assertThat(padding >= 0f).isTrue()
  }

  @Test
  fun uniforms_invalidPositionUsesMaterialCenterInExpandedSampleCoordinates() {
    val coordinates = GlassCoordinates(
      sampleSize = Size(300f, 220f),
      materialOrigin = Offset(40f, 60f),
      materialSize = Size(200f, 100f),
      scaleFactor = 2f,
    )
    val uniforms = resolveGlassInteraction(
      state = GlassInteractionRenderState(position = Offset.Unspecified),
      radiusFraction = 0f,
    ).uniforms(coordinates)

    assertThat(uniforms.position).isEqualTo(Offset(140f, 110f))
  }

  @Test
  fun fallbackInteractionLighting_preservesRadiusAndCanonicalizesAnimatedState() {
    val uniforms = resolveFallbackGlassInteraction(
      state = GlassInteractionRenderState(
        position = Offset(Float.NaN, Float.POSITIVE_INFINITY),
        lightingIntensity = 1.5f,
        refractionMultiplier = Float.POSITIVE_INFINITY,
        whitePointDelta = Float.NaN,
      ),
      radiusFraction = 2f,
      size = Size(100f, 80f),
    )

    assertThat(uniforms.position).isEqualTo(Offset(50f, 40f))
    assertThat(uniforms.radiusPx).isEqualTo(160f)
    assertThat(uniforms.lightingIntensity).isEqualTo(1f)
    assertThat(uniforms.refractionMultiplier).isEqualTo(1f)
    assertThat(uniforms.whitePointDelta).isEqualTo(0f)
  }

  @Test
  fun fixedSizeValues_resolveSemanticValuesAcrossDensities() {
    val progressive = dev.chrisbanes.haze.HazeProgressive.verticalGradient(
      startIntensity = 0f,
      endIntensity = 1f,
    )
    val optics = GlassOptics(
      refractionStrength = 0.4f,
      refractionHeightFraction = 0.25f,
      refractionDisplacement = 15.dp,
      depth = OpticalSizeValue.Fixed(0.6f),
      blurRadius = OpticalSizeValue.Fixed(10.dp),
      progressive = progressive,
      refractionFoldStrength = 0.4f,
    )
    val cases = listOf(
      Pair(Size(80f, 240f), Density(1f)),
      Pair(Size(1_200f, 600f), Density(3f)),
    )

    cases.forEach { (size, density) ->
      val resolved = resolveGlassOptics(optics, size, density)

      assertThat(resolved.refractionStrength).isEqualTo(optics.refractionStrength)
      assertThat(resolved.refractionFoldStrength).isEqualTo(optics.refractionFoldStrength)
      assertThat(resolved.refractionHeightPx / size.minDimension)
        .isEqualTo(optics.refractionHeightFraction)
      assertThat(resolved.refractionScalePx)
        .isEqualTo(with(density) { optics.refractionDisplacement.toPx() })
      assertThat(resolved.depth)
        .isEqualTo((optics.depth as OpticalSizeValue.Fixed).value)
      assertThat(resolved.blurRadiusPx / density.density)
        .isEqualTo((optics.blurRadius as OpticalSizeValue.Fixed).value.value)
      assertThat(resolved.progressive).isEqualTo(progressive)
      assertThat(resolved.refractionDetailIntensity).isGreaterThan(0f)
    }
  }

  @Test
  fun builtInStyles_resolveDistinctDiffusionAcrossSizes() {
    fun resolve(optics: GlassOptics, shortestSide: Dp): ResolvedGlassOptics =
      resolveGlassOptics(
        optics = optics,
        materialSizePx = Size(280f, shortestSide.value),
        density = Density(1f),
      )

    val clearSmall = resolve(GlassOptics.clear, 64.dp)
    val clearMedium = resolve(GlassOptics.clear, 176.dp)
    val clearLarge = resolve(GlassOptics.clear, 220.dp)
    assertThat(clearSmall.depth).isEqualTo(1f)
    assertThat(clearSmall.blurRadiusPx).isEqualTo(1.25f)
    assertThat(clearMedium.depth).isEqualTo(1f)
    assertThat(clearMedium.blurRadiusPx).isEqualTo(1.25f)
    assertThat(clearLarge.depth).isEqualTo(1f)
    assertThat(clearLarge.blurRadiusPx).isEqualTo(1.25f)

    val regularSmall = resolve(GlassOptics.regular, 64.dp)
    val regularMedium = resolve(GlassOptics.regular, 176.dp)
    val regularLarge = resolve(GlassOptics.regular, 220.dp)
    assertThat(regularSmall.depth).isEqualTo(0.65f)
    assertThat(regularSmall.blurRadiusPx).isCloseTo(20f, 0.000001f)
    assertThat(regularMedium.depth).isEqualTo(1f)
    assertThat(regularMedium.blurRadiusPx).isCloseTo(24f, 0.000001f)
    assertThat(regularLarge.depth).isEqualTo(1f)
    assertThat(regularLarge.blurRadiusPx).isCloseTo(25f, 0.000001f)
  }

  @Test
  fun builtInStyles_areDensityAndRotationInvariant() {
    listOf(GlassOptics.regular, GlassOptics.clear).forEach { optics ->
      val first = resolveGlassOptics(
        optics = optics,
        materialSizePx = Size(280f, 176f),
        density = Density(1f),
      )
      val second = resolveGlassOptics(
        optics = optics,
        materialSizePx = Size(352f, 560f),
        density = Density(2f),
      )

      assertThat(second.depth).isEqualTo(first.depth)
      assertThat(second.blurRadiusPx / 2f).isCloseTo(first.blurRadiusPx, 0.000001f)
    }
  }

  @Test
  fun responsiveOptics_clampAndSmoothstepEachValueIndependently() {
    val optics = GlassOptics(
      depth = OpticalSizeValue.Responsive(
        OpticalSizePoint(64.dp, 0f),
        OpticalSizePoint(176.dp, 1f),
      ),
      blurRadius = OpticalSizeValue.Responsive(
        OpticalSizePoint(100.dp, 2.dp),
        OpticalSizePoint(200.dp, 12.dp),
      ),
    )
    fun resolve(side: Dp) = resolveGlassOptics(optics, Size(side.value, side.value), Density(1f))

    assertThat(resolve(32.dp).depth).isEqualTo(0f)
    assertThat(resolve(64.dp).depth).isEqualTo(0f)
    assertThat(resolve(92.dp).depth).isEqualTo(0.15625f)
    assertThat(resolve(120.dp).depth).isEqualTo(0.5f)
    assertThat(resolve(176.dp).depth).isEqualTo(1f)
    assertThat(resolve(240.dp).depth).isEqualTo(1f)
    assertThat(resolve(50.dp).blurRadiusPx).isEqualTo(2f)
    assertThat(resolve(150.dp).blurRadiusPx).isEqualTo(7f)
    assertThat(resolve(250.dp).blurRadiusPx).isEqualTo(12f)
  }

  @Test
  fun responsiveOptics_invalidGeometryUsesFirstPoints() {
    val optics = GlassOptics(
      depth = OpticalSizeValue.Responsive(
        OpticalSizePoint(64.dp, 0.2f),
        OpticalSizePoint(176.dp, 0.8f),
      ),
      blurRadius = OpticalSizeValue.Responsive(
        OpticalSizePoint(64.dp, 4.dp),
        OpticalSizePoint(176.dp, 12.dp),
      ),
    )
    val invalidSizes = listOf(
      Size.Zero,
      Size(-1f, 100f),
      Size(100f, -1f),
      Size(100f, 0f),
      Size(Float.NaN, 100f),
      Size(Float.POSITIVE_INFINITY, 100f),
    )
    invalidSizes.forEach { size ->
      val resolved = resolveGlassOptics(optics, size, Density(1f))
      assertThat(resolved.depth).isEqualTo(0.2f)
      assertThat(resolved.blurRadiusPx).isEqualTo(4f)
    }
    listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY).forEach { densityValue ->
      val invalidDensity = resolveGlassOptics(
        optics,
        Size(200f, 100f),
        Density(densityValue),
      )
      assertThat(invalidDensity.depth).isEqualTo(0.2f)
      // The first authored point is 4.dp, which resolves to zero physical pixels
      // when density is invalid.
      assertThat(invalidDensity.blurRadiusPx).isEqualTo(0f)
    }
  }

  @Test
  fun builtInStyles_preserveAuthoredOpticalValues() {
    val regular = GlassOptics.regular
    assertThat(regular.refractionStrength).isEqualTo(0.7f)
    assertThat(regular.refractionDisplacement).isEqualTo(48.dp)
    assertThat(regular.refractionProfile).isEqualTo(RefractionProfile.Edge(20.dp))
    assertThat(regular.refractionHeightFraction).isEqualTo(0.15f)
    assertThat(regular.refractionFoldStrength).isEqualTo(0f)
    assertThat(regular.refractionDetailIntensity).isEqualTo(0f)

    val clear = GlassOptics.clear
    assertThat(clear.refractionStrength).isEqualTo(0.85f)
    assertThat(clear.refractionDisplacement).isEqualTo(56.dp)
    assertThat(clear.refractionHeightFraction).isEqualTo(0.35f)
    assertThat(clear.refractionProfile).isEqualTo(RefractionProfile.Edge(28.dp))
    assertThat(clear.refractionFoldStrength).isEqualTo(0f)
    assertThat(clear.refractionDetailIntensity).isEqualTo(0.76f)
  }

  @Test
  fun equalCallerOptics_resolveLikeBuiltInClear() {
    val callerCopy = GlassOptics.clear.copy()
    val materialSize = Size(320f, 220f)
    val density = Density(1f)
    val builtIn = resolveGlassOptics(
      GlassOptics.clear,
      materialSize,
      density,
    )
    val caller = resolveGlassOptics(callerCopy, materialSize, density)

    assertThat(callerCopy).isEqualTo(GlassOptics.clear)
    assertThat(caller.depth).isEqualTo(1f)
    assertThat(caller.blurRadiusPx).isEqualTo(1.25f)
    assertThat(builtIn.depth).isEqualTo(1f)
    assertThat(builtIn.blurRadiusPx).isEqualTo(1.25f)
  }

  @Test
  fun fixedBlurRadius_preservesDensityScalingUntilTheSafetyCap() {
    val cases = listOf(
      Triple(20.dp, Density(1f), 20f),
      Triple(14.dp, Density(2.75f), 38.5f),
      Triple(20.dp, Density(2f), 40f),
      Triple(24.dp, Density(3f), 72f),
      Triple(100.dp, Density(4f), 256f),
    )

    cases.forEach { (radius, density, expectedRadiusPx) ->
      val resolved = resolveGlassOptics(
        optics = GlassOptics(blurRadius = OpticalSizeValue.Fixed(radius)),
        materialSizePx = Size(200f, 100f),
        density = density,
      )

      assertThat(resolved.blurRadiusPx).isEqualTo(expectedRadiusPx)
    }
  }

  @Test
  fun fixedLayerPadding_usesLiteralValues() {
    val fixed = GlassOptics(
      blurRadius = OpticalSizeValue.Fixed(32.dp),
      refractionDisplacement = 15.dp,
    )
    val effect = GlassRuntimeEffect().apply {
      style = style.then { optics(fixed) }
    }
    val rect = Rect(0f, 0f, 200f, 100f)

    // A surface covering its node-bound edges pads by whole pixels.
    assertThat(effect.calculateLayerBounds(rect, Density(1f))).isEqualTo(
      rect.inflate(ceil(32f + 15f * fixed.refractionStrength + 1f)),
    )
  }

  @Test
  fun coordinates_keepMaterialSeparateFromSampleBounds_atFullScale() {
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(140f, 100f),
      layerOffset = Offset(20f, 10f),
      materialSize = Size(100f, 80f),
      scaleFactor = 1f,
    )

    assertThat(coordinates.sampleSize).isEqualTo(Size(140f, 100f))
    assertThat(coordinates.materialOrigin).isEqualTo(Offset(20f, 10f))
    assertThat(coordinates.materialSize).isEqualTo(Size(100f, 80f))
  }

  @Test
  fun coordinates_keepMaterialSeparateFromSampleBounds_atReducedScale() {
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(140f, 100f),
      layerOffset = Offset(20f, 10f),
      materialSize = Size(100f, 80f),
      scaleFactor = 0.75f,
    )

    assertThat(coordinates.sampleSize).isEqualTo(Size(105f, 75f))
    assertThat(coordinates.materialOrigin).isEqualTo(Offset(15f, 7.5f))
    assertThat(coordinates.materialSize).isEqualTo(Size(75f, 60f))
  }

  @Test
  fun buildGlassRenderParams_clampsAreNoOpsForValidatedOptics() {
    val materialSize = Size(100f, 80f)
    listOf(
      GlassOptics(),
      GlassOptics(
        refractionStrength = 1f,
        refractionHeightFraction = 1f,
        refractionDisplacement = 40.dp,
        refractionDetailIntensity = 1f,
        depth = OpticalSizeValue.Fixed(1f),
        blurRadius = OpticalSizeValue.Fixed(24.dp),
      ),
      GlassOptics(refractionProfile = RefractionProfile.Edge(12.dp)),
      GlassOptics(
        refractionStrength = 0f,
        refractionDisplacement = 0.dp,
        depth = OpticalSizeValue.Fixed(0f),
        blurRadius = OpticalSizeValue.Fixed(0.dp),
      ),
    ).forEach { optics ->
      val effect = GlassRuntimeEffect().apply {
        style = style.then { optics(optics) }
      }
      val style = resolveGlassStyle(
        effect = effect,
        materialSizePx = materialSize,
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
      )
      val resolved = style.resolvedOptics

      listOf(1f, 0.5f).forEach { scaleFactor ->
        val params = buildGlassRenderParams(
          style = style,
          coordinates = GlassCoordinates(materialSize, Offset.Zero, materialSize, scaleFactor),
        )

        assertThat(params.refractionStrength).isEqualTo(resolved.refractionStrength)
        assertThat(params.refractionScalePx).isEqualTo(resolved.refractionScalePx * scaleFactor)
        assertThat(params.refractionHeightPx).isEqualTo(resolved.refractionHeightPx * scaleFactor)
        assertThat(params.refractionProfile).isEqualTo(
          when (val profile = resolved.refractionProfile) {
            ResolvedRefractionProfile.Surface -> ResolvedRefractionProfile.Surface
            is ResolvedRefractionProfile.Edge -> ResolvedRefractionProfile.Edge(profile.widthPx * scaleFactor)
          },
        )
        assertThat(params.blurRadiusPx).isEqualTo(resolved.blurRadiusPx * scaleFactor)
        assertThat(params.depth).isEqualTo(resolved.depth)
        assertThat(params.sampleStepPx).isEqualTo(2f * scaleFactor)
      }
    }
  }

  @Test
  fun renderParams_deriveBlurSigmaFromScaledRadius() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then { optics(GlassOptics(blurRadius = OpticalSizeValue.Fixed(20.dp))) }
    }
    val style = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(100f, 80f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )

    listOf(1f, 0.75f, 0.25f).forEach { scaleFactor ->
      val params = buildGlassRenderParams(
        style = style,
        coordinates = resolveGlassCoordinates(
          layerSize = Size(100f, 80f),
          layerOffset = Offset.Zero,
          materialSize = Size(100f, 80f),
          scaleFactor = scaleFactor,
        ),
      )

      assertThat(params.blurRadiusPx).isEqualTo(20f * scaleFactor)
      assertThat(params.blurSigmaPx).isEqualTo(
        SemanticBlurKernel.radiusToSigma(params.blurRadiusPx),
      )
    }
  }

  @Test
  fun renderParams_scaleResolvedOpticalDistancesExactlyOnce() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        optics(
          GlassOptics(
            refractionHeightFraction = 0.25f,
            refractionDisplacement = 12.dp,
            refractionProfile = RefractionProfile.Edge(28.dp),
            blurRadius = OpticalSizeValue.Fixed(10.dp),
            refractionFoldStrength = 0.4f,
          ),
        )
      }
    }
    val style = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(200f, 100f),
      density = Density(2f),
      layoutDirection = LayoutDirection.Ltr,
    )

    val params = buildGlassRenderParams(
      style = style,
      coordinates = resolveGlassCoordinates(
        layerSize = Size(200f, 100f),
        layerOffset = Offset.Zero,
        materialSize = Size(200f, 100f),
        scaleFactor = 0.5f,
      ),
    )

    assertThat(params.refractionScalePx).isEqualTo(12f)
    assertThat(params.refractionHeightPx).isEqualTo(12.5f)
    assertThat(params.refractionProfile).isEqualTo(ResolvedRefractionProfile.Edge(28f))
    assertThat(params.opticalEffectKey().refractionProfile).isEqualTo(ResolvedRefractionProfile.Edge(28f))
    assertThat(params.refractionDetailEffectKey().refractionProfile).isEqualTo(ResolvedRefractionProfile.Edge(28f))
    assertThat(params.refractionFoldStrength).isEqualTo(0.4f)
    assertThat(params.blurRadiusPx).isEqualTo(10f)
    assertThat(params.opticalEffectKey().refractionScalePx).isEqualTo(12f)
    assertThat(params.opticalEffectKey().refractionHeightPx).isEqualTo(12.5f)
    assertThat(params.opticalEffectKey().refractionFoldStrength).isEqualTo(0.4f)
    assertThat(params.refractionDetailEffectKey().refractionFoldStrength).isEqualTo(0.4f)
  }

  @Test
  fun renderParams_applyInputScaleAfterInternalOpticalClamping() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then { optics(GlassOptics(refractionDisplacement = Float.MAX_VALUE.dp)) }
    }
    val style = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(200f, 100f),
      density = Density(2f),
      layoutDirection = LayoutDirection.Ltr,
    )

    val params = buildGlassRenderParams(
      style = style,
      coordinates = resolveGlassCoordinates(
        layerSize = Size(200f, 100f),
        layerOffset = Offset.Zero,
        materialSize = Size(200f, 100f),
        scaleFactor = 0.5f,
      ),
    )

    assertThat(style.resolvedOptics.refractionScalePx).isEqualTo(16_384f)
    assertThat(params.refractionScalePx).isEqualTo(8_192f)
  }

  @Test
  fun renderParams_zeroBlurHasZeroRadiusAndSigma() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then { optics(GlassOptics(blurRadius = OpticalSizeValue.Fixed(0.dp))) }
    }
    val style = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(100f, 80f),
      density = Density(1f),
      layoutDirection = LayoutDirection.Ltr,
    )

    val params = buildGlassRenderParams(
      style = style,
      coordinates = resolveGlassCoordinates(
        layerSize = Size(100f, 80f),
        layerOffset = Offset.Zero,
        materialSize = Size(100f, 80f),
        scaleFactor = 0.25f,
      ),
    )

    assertThat(params.blurRadiusPx).isEqualTo(0f)
    assertThat(params.blurSigmaPx).isEqualTo(0f)
  }

  @Test
  fun roundedSampleSize_matchesRetainedLayerDimensions() {
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(140.8f, 100.8f),
      layerOffset = Offset.Zero,
      materialSize = Size(100f, 80f),
      scaleFactor = 0.75f,
    ).withRoundedSampleSize()

    assertThat(coordinates.sampleSize).isEqualTo(Size(106f, 76f))
  }

  @Test
  fun blurEffectKey_roundsUnroundedSampleSizeLikeRetainedLayers() {
    val params = testRenderParams(
      coordinates = GlassCoordinates(
        sampleSize = Size(140.8f, 100.8f),
        materialOrigin = Offset.Zero,
        materialSize = Size(100f, 80f),
        scaleFactor = 0.75f,
      ),
      blurRadiusPx = 12f,
    )

    assertThat(params.blurEffectKey().plan.sampleSize).isEqualTo(
      params.coordinates.sampleSize.roundToIntSize(),
    )
  }

  @Test
  fun samplePadding_addsSerialStageSupport() {
    assertThat(
      calculateGlassSamplePaddingPx(
        blurRadiusPx = 8f,
        refractionScale = 12f,
        refractionStrength = 0.5f,
        chromaticAberrationStrength = 0.4f,
        edgeSoftnessPx = 4f,
        foregroundOutsetPx = 0f,
      ),
    ).isEqualTo(19.2f)
  }

  @Test
  fun samplePadding_isIdenticalAtAndAboveSemanticRadiusCap() {
    fun padding(radius: Float) = calculateGlassSamplePaddingPx(
      blurRadiusPx = effectiveSemanticBlurRadiusPx(radius),
      refractionScale = 12f,
      refractionStrength = 0.5f,
      chromaticAberrationStrength = 0.4f,
      edgeSoftnessPx = 4f,
      foregroundOutsetPx = 0f,
    )

    val sourceBounds = Rect(20f, 30f, 120f, 230f)
    val cappedBounds = sourceBounds.inflate(padding(SemanticBlurKernel.MAX_SUPPORTED_RADIUS_PX))
    val overCapBounds = sourceBounds.inflate(
      padding(SemanticBlurKernel.MAX_SUPPORTED_RADIUS_PX + 100f),
    )

    assertThat(overCapBounds).isEqualTo(cappedBounds)
  }

  @Test
  fun refractionDetailWidth_isBoundedByProfileReach() {
    assertThat(
      calculateRefractionDetailWidthPx(
        refractionHeightPx = 20f,
        edgeSoftnessPx = 3f,
        sampleStepPx = 2f,
      ),
    ).isEqualTo(20f)
    assertThat(
      calculateRefractionDetailWidthPx(
        refractionHeightPx = 5f,
        edgeSoftnessPx = 3f,
        sampleStepPx = 2f,
      ),
    ).isEqualTo(5f)
    assertThat(
      calculateRefractionDetailWidthPx(
        refractionHeightPx = 100f,
        edgeSoftnessPx = 12f,
        sampleStepPx = 2f,
      ),
    ).isEqualTo(40f)
  }

  @Test
  fun defaultCircleProfile_sourceDetailSupportMapsToNarrowerInBoundsOutputBand() {
    val regularBaseline = GlassOptics()
    val detailWidthPx = calculateRefractionDetailWidthPx(
      refractionHeightPx = 100f,
      edgeSoftnessPx = 3f,
      sampleStepPx = 2f,
    )
    val outputDistancePx = 30f
    val profileX = 1f - outputDistancePx / 100f
    val heightNorm = 1f - sqrt(1f - profileX * profileX)
    val sourceDistancePx = outputDistancePx +
      heightNorm * regularBaseline.refractionStrength * regularBaseline.refractionDisplacement.value

    assertThat(detailWidthPx).isEqualTo(40f)
    assertThat(sourceDistancePx).isGreaterThan(outputDistancePx)
    assertThat(sourceDistancePx).isGreaterThan(detailWidthPx * .5f)
    assertThat(sourceDistancePx).isLessThan(detailWidthPx)
    assertThat(outputDistancePx).isLessThan(
      detailWidthPx +
        regularBaseline.refractionStrength * regularBaseline.refractionDisplacement.value,
    )
  }

  @Test
  fun refractionDetailEdgeWeight_isProfileIndependentAndPeaksInsideItsWidth() {
    val edgeSoftnessPx = 3f
    val detailWidthPx = calculateRefractionDetailWidthPx(
      refractionHeightPx = 20f,
      edgeSoftnessPx = edgeSoftnessPx,
      sampleStepPx = 2f,
    )
    val distances = (0..16).map { detailWidthPx * it / 16f }
    val weights = distances.map { distance ->
      refractionDetailEdgeWeight(distance, edgeSoftnessPx, detailWidthPx)
    }
    val peakDistance = distances[weights.indices.maxBy { weights[it] }]

    assertThat(weights.max()).isGreaterThan(0f)
    assertThat(peakDistance).isGreaterThan(0f)
    assertThat(peakDistance).isLessThan(detailWidthPx)
    assertThat(refractionDetailEdgeWeight(detailWidthPx, edgeSoftnessPx, detailWidthPx))
      .isEqualTo(0f)
    assertThat(refractionDetailEdgeWeight(detailWidthPx + 1f, edgeSoftnessPx, detailWidthPx))
      .isEqualTo(0f)
  }

  @Test
  fun coversNodeBoundEdges_whateverTheShapeOrOutline() {
    fun effect(block: GlassStyleScope.() -> Unit) = GlassRuntimeEffect().apply {
      style = style.then {
        shape(RoundedCornerShape(0.dp))
        noBuiltInEdges()
        block()
      }
    }

    assertThat(effect {}.coversNodeBoundEdges(), "square").isTrue()
    assertThat(effect { edgeSoftness(4.dp) }.coversNodeBoundEdges(), "softened square").isTrue()
    assertThat(effect { edgeOutline(Color.Transparent, 4.dp) }.coversNodeBoundEdges(), "invisible outline").isTrue()
    assertThat(effect { shape(RoundedCornerShape(1.dp)) }.coversNodeBoundEdges(), "rounded").isTrue()
    assertThat(effect { shape(ContinuousRoundedCornerShape(16.dp)) }.coversNodeBoundEdges(), "continuous").isTrue()
    assertThat(effect { edgeOutline(Color.Green, 4.dp) }.coversNodeBoundEdges(), "outlined").isTrue()
    assertThat(effect { drawOutset(1.dp) }.coversNodeBoundEdges(), "draw outset").isTrue()
  }

  @Test
  fun calculateLayerBounds_padsWholePixelsWhileCoveringNodeBoundEdges() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        shape(RoundedCornerShape(0.dp))
        // Layer-bound tests measure sample padding, not the built-in outline extent.
        noBuiltInEdges()
      }
    }
    val rect = Rect(0f, 0f, 440f, 220f)
    val density = Density(1f)
    val raw = expectedLayerPadding(effect, rect, density)
    assertThat(raw).isNotEqualTo(ceil(raw))

    assertThat(-effect.calculateLayerBounds(rect, density).left, "square").isEqualTo(ceil(raw))
    effect.style = effect.style.then { shape(RoundedCornerShape(8.dp)) }
    assertThat(-effect.calculateLayerBounds(rect, density).left, "rounded")
      .isEqualTo(ceil(expectedLayerPadding(effect, rect, density)))
    effect.nodeBoundEdgeCoverageDisabledForTest = true
    assertThat(-effect.calculateLayerBounds(rect, density).left, "not covering")
      .isEqualTo(expectedLayerPadding(effect, rect, density))
  }

  @Test
  fun coordinates_pixelAlignedCaptureAndPresentationInvertEachOther() {
    val layerOffset = Offset(12.3f, 7.6f)
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(424.6f, 95.2f),
      layerOffset = layerOffset,
      materialSize = Size(400f, 80f),
      scaleFactor = 0.79f,
      alignToPixels = true,
    )
    val scale = coordinates.captureScale

    assertThat(coordinates.pixelAligned).isTrue()
    // Capture maps the node origin, at layerOffset in the layer, onto the material origin...
    val shift = coordinates.captureShift(layerOffset)
    assertThat(shift.x + layerOffset.x * scale.scaleX).isCloseTo(coordinates.materialOrigin.x, 0.0001f)
    assertThat(shift.y + layerOffset.y * scale.scaleY).isCloseTo(coordinates.materialOrigin.y, 0.0001f)
    // ...so the captured layer starts at the shift and spans the scaled layer, within the sample...
    val layer = Rect(shift, Size(424.6f * scale.scaleX, 95.2f * scale.scaleY))
    val capture = checkNotNull(coordinates.captureBounds)
    val expected = layer.intersect(Rect(Offset.Zero, coordinates.sampleSize))
    assertThat(capture.left).isCloseTo(expected.left, 0.0001f)
    assertThat(capture.top).isCloseTo(expected.top, 0.0001f)
    assertThat(capture.right).isCloseTo(expected.right, 0.001f)
    assertThat(capture.bottom).isCloseTo(expected.bottom, 0.001f)
    // ...and presentation maps the material origin and far edge back onto the node's edges.
    val presentation = coordinates.presentationOffset()
    assertThat(presentation.x + coordinates.materialOrigin.x / scale.scaleX).isCloseTo(0f, 0.0001f)
    assertThat(presentation.y + coordinates.materialOrigin.y / scale.scaleY).isCloseTo(0f, 0.0001f)
    val farX = presentation.x + (coordinates.materialOrigin.x + coordinates.materialSize.width) / scale.scaleX
    val farY = presentation.y + (coordinates.materialOrigin.y + coordinates.materialSize.height) / scale.scaleY
    assertThat(farX).isCloseTo(400f, 0.001f)
    assertThat(farY).isCloseTo(80f, 0.001f)
  }

  @Test
  fun coordinates_matchUniformScaleWhenNotPixelAligned() {
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(424.6f, 95.2f),
      layerOffset = Offset(12.3f, 7.6f),
      materialSize = Size(400f, 80f),
      scaleFactor = 0.79f,
    )

    assertThat(coordinates).isEqualTo(
      GlassCoordinates(Size(424.6f, 95.2f) * 0.79f, Offset(12.3f, 7.6f) * 0.79f, Size(400f, 80f) * 0.79f, 0.79f),
    )
    assertThat(coordinates.pixelAligned).isFalse()
  }

  @Test
  fun coordinates_captureCellsUseWholeInteriorWithoutChangingRefractionBounds() {
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(202f, 102f),
      layerOffset = Offset(1f, 1f),
      materialSize = Size(200f, 100f),
      scaleFactor = 0.5f,
      alignToPixels = true,
    )
    assertThat(coordinates.captureCellBounds()).isEqualTo(Rect(3f, 3f, 103f, 53f))
    assertThat(coordinates.captureBounds).isEqualTo(Rect(2.5f, 2.5f, 103.5f, 53.5f))
  }

  @Test
  fun coordinates_fractionalPaddingCapturesOneCellCoveringTheSample() {
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(260.6f, 140.6f),
      layerOffset = Offset(30.3f, 20.3f),
      materialSize = Size(200f, 100f),
      scaleFactor = 1f,
      alignToPixels = true,
    )
    // Rounding inwards leaves no sub-pixel sliver for a margin cell to fill by replaying the source.
    assertThat(coordinates.materialOrigin).isEqualTo(Offset(30f, 20f))
    assertThat(coordinates.sampleSize).isEqualTo(Size(260f, 140f))
    // The captured layer reaches past every sample edge, so the layer cell is the only cell.
    assertThat(coordinates.capturesWholeSample()).isTrue()
  }

  @Test
  fun coordinates_subpixelCaptureKeepsFractionalCoverage() {
    for (layerSize in listOf(Size(1f, 40f), Size(40f, 1f))) {
      val coordinates = resolveGlassCoordinates(
        layerSize = layerSize,
        layerOffset = Offset.Zero,
        materialSize = Size(400f, 80f),
        scaleFactor = 0.5f,
        alignToPixels = true,
      )
      assertThat(coordinates.captureCellBounds()).isSameInstanceAs(coordinates.captureBounds)
    }
  }

  @Test
  fun coordinates_captureCellsAbsorbWholePixelRoundingError() {
    val coordinates = resolveGlassCoordinates(
      layerSize = Size(202f, 102f),
      layerOffset = Offset(1f, 1f),
      materialSize = Size(200f, 100f),
      scaleFactor = 0.5f,
      alignToPixels = true,
    ).copy(captureBounds = Rect(3.00001f, 3.00001f, 102.99999f, 52.99999f))
    assertThat(coordinates.captureCellBounds()).isEqualTo(Rect(3f, 3f, 103f, 53f))
  }

  @Test
  fun calculateLayerBounds_largeSurfaceUsesResponsiveBlur() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        edgeSoftness(0.dp)
        noBuiltInEdges()
        shape(RoundedCornerShape(0.dp))
      }
    }
    val rect = Rect(0f, 0f, 440f, 220f)
    val density = Density(1f)
    val padding = -effect.calculateLayerBounds(rect, density).left
    val resolved = resolveGlassOptics(
      optics = effect.optics,
      materialSizePx = rect.size,
      density = density,
    )

    assertThat(resolved.blurRadiusPx).isGreaterThan(14f)
    // A square, unoutlined surface pads in whole pixels so its material sits on whole layer pixels (#1775).
    assertThat(padding).isEqualTo(ceil(expectedLayerPadding(effect, rect, density)))
  }

  @Test
  fun calculateLayerBounds_zeroRefractionUsesEffectiveSemanticBlurRadiusExactly() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        optics(
          GlassOptics(
            blurRadius = OpticalSizeValue.Fixed(32.dp),
            refractionStrength = 0f,
            refractionDisplacement = 0.dp,
          ),
        )
        edgeSoftness(0.dp)
        noBuiltInEdges()
        shape(RoundedCornerShape(0.dp))
      }
    }
    val rect = Rect(10f, 20f, 210f, 100f)
    val density = Density(1f)
    val effectiveBlurRadius = effectiveSemanticBlurRadiusPx(32f)

    assertThat(expectedLayerPadding(effect, rect, density)).isEqualTo(effectiveBlurRadius)
    assertThat(effect.calculateLayerBounds(rect, density)).isEqualTo(rect.inflate(effectiveBlurRadius))
  }

  @Test
  fun calculateLayerBounds_shortSurfaceUsesResponsiveBlur() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        edgeSoftness(0.dp)
        noBuiltInEdges()
        shape(RoundedCornerShape(40.dp))
      }
    }
    val rect = Rect(0f, 0f, 240f, 80f)
    val density = Density(1f)
    val expectedPadding = expectedLayerPadding(effect, rect, density)
    val resolved = resolveGlassOptics(
      optics = effect.optics,
      materialSizePx = rect.size,
      density = density,
    )

    assertThat(resolved.blurRadiusPx).isGreaterThan(20f)
    assertThat(resolved.blurRadiusPx).isLessThan(24f)
    assertThat(-effect.calculateLayerBounds(rect, density).left).isEqualTo(ceil(expectedPadding))
  }

  @Test
  fun calculateLayerBounds_cornerPermutationDoesNotChangePadding() {
    val firstShape = RoundedCornerShape(
      topStart = 24.dp,
      topEnd = 32.dp,
      bottomEnd = 40.dp,
      bottomStart = 48.dp,
    )
    val secondShape = RoundedCornerShape(
      topStart = 48.dp,
      topEnd = 40.dp,
      bottomEnd = 32.dp,
      bottomStart = 24.dp,
    )
    val firstEffect = GlassRuntimeEffect().apply {
      style = style.then {
        edgeSoftness(0.dp)
        noBuiltInEdges()
        shape(firstShape)
      }
    }
    val secondEffect = GlassRuntimeEffect().apply {
      style = style.then {
        edgeSoftness(0.dp)
        noBuiltInEdges()
        shape(secondShape)
      }
    }
    val rect = Rect(0f, 0f, 240f, 100f)
    val density = Density(1f)

    val firstBounds = firstEffect.calculateLayerBounds(rect, density)
    val secondBounds = secondEffect.calculateLayerBounds(rect, density)

    assertThat(firstBounds).isEqualTo(secondBounds)
    assertThat(firstBounds).isEqualTo(rect.inflate(ceil(expectedLayerPadding(firstEffect, rect, density))))
  }

  @Test
  fun calculateLayerBounds_invalidGeometryProducesFiniteInflatedBounds() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then {
        optics(
          GlassOptics(
            blurRadius = OpticalSizeValue.Fixed(32.dp),
            refractionStrength = 1f,
            refractionDisplacement = 0.dp,
          ),
        )
        edgeSoftness(0.dp)
        noBuiltInEdges()
        shape(RoundedCornerShape(0.dp))
      }
    }
    val density = Density(1f)
    val effectiveBlurRadius = effectiveSemanticBlurRadiusPx(32f)
    val invalidRects = listOf(
      Rect(10f, 20f, 10f, 100f),
      Rect(10f, 20f, 210f, 20f),
      Rect.Zero,
    )

    invalidRects.forEach { rect ->
      val bounds = effect.calculateLayerBounds(rect, density)

      assertThat(bounds.left.isFinite()).isTrue()
      assertThat(bounds.top.isFinite()).isTrue()
      assertThat(bounds.right.isFinite()).isTrue()
      assertThat(bounds.bottom.isFinite()).isTrue()
      assertThat(bounds).isEqualTo(rect.inflate(effectiveBlurRadius))
    }
  }

  private fun expectedLayerPadding(
    effect: GlassRuntimeEffect,
    rect: Rect,
    density: Density,
  ): Float {
    val resolved = resolveGlassOptics(
      optics = effect.optics,
      materialSizePx = rect.size,
      density = density,
    )
    return calculateGlassSamplePaddingPx(
      blurRadiusPx = resolved.blurRadiusPx,
      refractionScale = resolved.refractionScalePx,
      refractionStrength = resolved.refractionStrength,
      chromaticAberrationStrength = effect.chromaticAberrationStrength,
      edgeSoftnessPx = with(density) { effect.edgeSoftness.toPx() },
      foregroundOutsetPx = 0f,
    )
  }

  @Test
  fun hasGlassRim_isFalseWithoutSpecularOrShadow() {
    assertThat(hasGlassRim(0f, Color.Transparent, GlassRimHighlight.None, GlassEdgeOutline.None)).isFalse()
    assertThat(hasGlassRim(0f, Color.Black.copy(alpha = 0f), GlassRimHighlight.None, GlassEdgeOutline.None)).isFalse()
  }

  @Test
  fun hasGlassRim_isTrueForSpecularOnly() {
    assertThat(hasGlassRim(0.5f, Color.Transparent, GlassRimHighlight.None, GlassEdgeOutline.None)).isTrue()
  }

  @Test
  fun hasGlassRim_isTrueForShadowOnly() {
    assertThat(hasGlassRim(0f, Color.Black.copy(alpha = 0.14f), GlassRimHighlight.None, GlassEdgeOutline.None)).isTrue()
  }

  @Test
  fun hasGlassRim_isTrueForRimHighlightOnly() {
    assertThat(hasGlassRim(0f, Color.Transparent, GlassRimHighlight(0.8f, 3f, 0f), GlassEdgeOutline.None)).isTrue()
    assertThat(hasGlassRim(0f, Color.Transparent, GlassRimHighlight(0.8f, 0f, 1f), GlassEdgeOutline.None)).isFalse()
    assertThat(hasGlassRim(0f, Color.Transparent, GlassRimHighlight(0f, 3f, 1f), GlassEdgeOutline.None)).isFalse()
  }

  @Test
  fun buildGlassRenderParams_scalesRimHighlightWidthWithInput() {
    val effect = GlassRuntimeEffect().apply {
      style = style.then { rimHighlight(0.8f, 3.dp, 0.25f) }
    }
    val style = resolveGlassStyle(
      effect = effect,
      materialSizePx = Size(200f, 100f),
      density = Density(2f),
      layoutDirection = LayoutDirection.Ltr,
    )

    val params = buildGlassRenderParams(
      style = style,
      coordinates = resolveGlassCoordinates(
        layerSize = Size(200f, 100f),
        layerOffset = Offset.Zero,
        materialSize = Size(200f, 100f),
        scaleFactor = 0.5f,
      ),
    )

    assertThat(style.rimHighlight).isEqualTo(GlassRimHighlight(0.8f, 6f, 0.25f))
    assertThat(params.rimHighlight).isEqualTo(GlassRimHighlight(0.8f, 3f, 0.25f))
    assertThat(params.rimEffectKey().rimHighlight).isEqualTo(GlassRimHighlight(0.8f, 3f, 0.25f))
  }

  private fun testRenderParams(
    coordinates: GlassCoordinates = GlassCoordinates(
      sampleSize = Size(100f, 100f),
      materialOrigin = Offset.Zero,
      materialSize = Size(100f, 100f),
      scaleFactor = 1f,
    ),
    refractionStrength: Float = 0f,
    depth: Float = 0f,
    blurRadiusPx: Float = 0f,
    refractionScalePx: Float = 0f,
  ) = GlassRenderParams(
    coordinates = coordinates,
    refractionStrength = refractionStrength,
    refractionFoldStrength = 0f,
    specularIntensity = 1f,
    edgeShadow = GlassDefaults.edgeShadow,
    depth = depth,
    ambientResponse = 1f,
    backgroundColor = GlassDefaults.backgroundColor,
    tint = GlassDefaults.tint,
    edgeSoftnessPx = 1f,
    blurRadiusPx = blurRadiusPx,
    blurSigmaPx = SemanticBlurKernel.radiusToSigma(blurRadiusPx),
    progressive = null,
    refractionHeightPx = 25f,
    chromaticAberrationStrength = 0f,
    surfaceProfile = SurfaceProfile.Circle,
    chromaticAberrationMode = ChromaticAberrationMode.Simple,
    contrast = 1f,
    whitePoint = 1f,
    chromaMultiplier = 1f,
    refractionScalePx = refractionScalePx,
    contentNormalBlend = 0f,
    specularExponent = 1f,
    fresnelExponent = 1f,
    cornerRadii = CornerRadii.zero,
    lightPosition = Offset.Zero,
    sampleStepPx = 1f,
  )

  private fun refractionDetailEdgeWeight(
    distToEdgePx: Float,
    edgeSoftnessPx: Float,
    detailWidthPx: Float,
  ): Float {
    fun smootherstep(value: Float): Float {
      val t = value.coerceIn(0f, 1f)
      return t * t * t * (t * (t * 6f - 15f) + 10f)
    }
    val shapeMask = smootherstep(distToEdgePx / edgeSoftnessPx)
    val innerEnvelope = smootherstep(
      (distToEdgePx - detailWidthPx * 0.5f) / (detailWidthPx * 0.25f),
    )
    val outerEnvelope = 1f - smootherstep(distToEdgePx / detailWidthPx)
    return shapeMask * innerEnvelope * outerEnvelope
  }
}

private class LightAlignmentCase(
  val alignment: Alignment,
  val ltrXFraction: Float,
  val rtlXFraction: Float,
  val yFraction: Float,
) {
  fun xFraction(layoutDirection: LayoutDirection): Float = when (layoutDirection) {
    LayoutDirection.Ltr -> ltrXFraction
    LayoutDirection.Rtl -> rtlXFraction
  }
}
