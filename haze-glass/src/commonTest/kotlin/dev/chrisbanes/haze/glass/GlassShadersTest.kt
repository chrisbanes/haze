// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import dev.chrisbanes.haze.RuntimeShaderUniformProvider
import kotlin.test.Test

class GlassShadersTest {

  @Test
  fun mergedShaders_guardPressTransformDenominators() {
    val fused = GlassShaders.buildFused(merged = true)
    val optical = GlassShaders.buildOptical(merged = true)

    for (shader in listOf(fused, optical)) {
      assertThat(shader).contains("max(memberLayoutRects[i].zw, vec2(1e-12))")
      assertThat(shader).contains("max(rect.zw / size, vec2(1e-12))")
    }
    assertThat(fused).contains("layoutRect.zw / max(rect.zw, vec2(1e-12))")
  }

  @Test
  fun fresnel_clampsDotBeforePow() {
    // A normal's z component can exceed 1 by float error, which would make pow's base negative.
    for (source in listOf(GlassShaders.buildFused(), GlassShaders.buildOptical())) {
      assertThat(source).contains("1.0 - clamp(dot(normal, vec3(0.0, 0.0, 1.0)), 0.0, 1.0)")
      assertThat(source).doesNotContain("max(dot(normal, vec3(0.0, 0.0, 1.0)), 0.0)")
    }
  }

  @Test
  fun materialClamp_neverInvertsBounds() {
    assertThat(GlassShaders.buildBlur(horizontal = true, clampToMaterial = true)).contains(
      "max(max(vec2(0.5), materialOrigin + vec2(0.5)), " +
        "min(sampleSize - vec2(0.5), materialOrigin + materialSize - vec2(0.5)))",
    )
  }

  @Test
  fun coverageOutsetVariant_addsOnlyCaptureBoundsAndOnlyOutsetProgramsExtendCoverage() {
    // The outset is a constant, so outset programs declare the uniforms the original ones do, plus
    // the captured layer's bounds, and other surfaces compile the original source unchanged (#1775).
    fun uniforms(source: String) = source.lines().filter { "uniform " in it && "captureBounds" !in it }
    for (variant in listOf(
      { outset: Boolean -> GlassShaders.buildFused(coverageOutset = outset) },
      { outset: Boolean -> GlassShaders.buildOptical(coverageOutset = outset) },
      { outset: Boolean -> GlassShaders.buildRefractionDetail(coverageOutset = outset) },
    )) {
      assertThat(uniforms(variant(true))).isEqualTo(uniforms(variant(false)))
      assertThat(variant(false)).doesNotContain(" - 2.0, sampleStep * 0.5)")
      assertThat(variant(false)).doesNotContain("mix(shapeCoverage(")
      assertThat(variant(true)).contains(" - 2.0, sampleStep * 0.5)")
      // The outset fades out where the silhouette leaves the material rectangle (#1785).
      assertThat(variant(true)).contains(" - sdRectangle(localCoord, materialSize)) / max(sampleStep * 0.25, 0.0001)")
      // Refraction reads the captured layer, never the margin an outset sample adds around it.
      assertThat(variant(false)).doesNotContain("captureBounds")
      assertThat(variant(true)).contains("uniform vec4 captureBounds;")
      assertThat(variant(true)).contains("clamp(coord, captureBounds.xy + vec2(0.5), ")
    }
    // The SkSL literal is hard-coded so every platform compiles the same source; it must match.
    assertThat(GLASS_EDGE_COVERAGE_OUTSET_SKSL.toFloat()).isEqualTo(EDGE_COVERAGE_OUTSET)
  }

  @Test
  fun mergedShaders_reuseMemberDistancesForCoverageAndWeights() {
    val shaders = mapOf(
      "fused" to GlassShaders.buildFused(merged = true),
      "fused-no-detail" to GlassShaders.buildFused(sharpDetail = false, merged = true),
      "optical" to GlassShaders.buildOptical(merged = true),
    )

    shaders.forEach { (name, shader) ->
      val main = shader.substringAfter("vec4 main(vec2 coord) {")
      assertThat(main.occurrences("memberDistances("), "$name memberDistances").isEqualTo(1)
      assertThat(main.occurrences("memberWeightsFromDistances("), "$name memberWeights").isEqualTo(1)
      assertThat(main, name).contains("shapeSdFromDistances(memberDistancesAtCoord)")
      assertThat(main, name).contains("vec4 w = memberWeightsFromDistances(memberDistancesAtCoord);")
      assertThat(main, name).doesNotContain("memberWeights(localCoord)")
      assertThat(main, name).doesNotContain("shapeSd(localCoord)")
    }
  }

  @Test
  fun mergedDetailShaders_evaluateMemberWeightsOncePerMain() {
    val shaders = mapOf(
      "detail" to GlassShaders.buildRefractionDetail(merged = true),
      "detail-coverage" to GlassShaders.buildRefractionDetail(coverageOnly = true, merged = true),
    )

    shaders.forEach { (name, shader) ->
      // One definition and one call, which `main` passes down to the helpers.
      assertThat(shader.occurrences("memberWeights("), "$name memberWeights").isEqualTo(2)
      assertThat(shader, name).contains("vec4 w = memberWeights(localCoord);")
    }
  }

  @Test
  fun mergedShaders_computeTheEdgeGradientOnlyForStandaloneProfiles() {
    listOf(
      GlassShaders.buildFused(merged = true),
      GlassShaders.buildOptical(merged = true),
      GlassShaders.buildRefractionDetail(merged = true),
    ).forEach { shader ->
      assertThat(shader).doesNotContain("vec2 gradient = edgeRefractionGradient(")
      assertThat(shader).contains("gradient = sharedShapeGradient(localCoord, fieldGradient);")
      assertThat(shader).contains("} else {\n          gradient = edgeRefractionGradient(localCoord, size, radii);")
    }
    assertThat(GlassShaders.buildOptical()).contains("vec2 gradient = edgeRefractionGradient(localCoord, size, radii);")
  }

  private fun String.occurrences(needle: String): Int = windowed(needle.length).count { it == needle }

  @Test
  fun fusedShader_preservesZeroExponentFresnelResponse() {
    val shader = GlassShaders.buildFused()

    assertThat(shader).contains("if (fresnelExponent == 0.0)")
    assertThat(shader).contains("ambient = 1.0 + clampedAmbientResponse;")
  }

  @Test
  fun fusedShaders_reserveSharpSourceDetailCoverageWithoutSamplingDetail() {
    val interactive = GlassShaders.buildFused(interactionOptics = true)
    val baseline = GlassShaders.buildFused()

    listOf(interactive, baseline).forEach { shader ->
      assertThat(shader).contains("uniform float detailWidth;")
      assertThat(shader).contains("opticalColor *= 1.0 - detailAlpha;")
      assertThat(shader).doesNotContain(
        "mix(opticalColor, sampleDepth(refractCoord), detailAlpha)",
      )
    }
    assertThat(interactive).contains(
      "abs(refractionScale * refractionStrength) * max(1.0, localizedRefractionMultiplier)",
    )
    assertThat(baseline).doesNotContain("max(1.0, localizedRefractionMultiplier)")
  }

  @Test
  fun fusedShaderWithoutSharpDetail_omitsCoverageMath() {
    val shader = GlassShaders.buildFused(sharpDetail = false)

    assertThat(shader).doesNotContain("uniform float detailWidth;")
    assertThat(shader).doesNotContain("detailAlpha")
  }

  @Test
  fun blurShaders_shareSeparablePremultipliedClampContract() {
    val kernel = SemanticBlurKernel.create(38.5f)
    val horizontal = GlassShaders.buildBlur(horizontal = true)
    val vertical = GlassShaders.buildBlur(horizontal = false)

    listOf(horizontal, vertical).forEach { shader ->
      assertThat(shader).contains("uniform shader content;")
      assertThat(shader).contains("uniform float2 sampleSize;")
      assertThat(shader).contains("clamp(coord, vec2(0.5), sampleSize - vec2(0.5))")
      assertThat(shader).contains("vec4 result = content.eval(clampSample(coord))")
      assertThat(shader).contains("return result.a > 0.0 ? result : vec4(0.0);")
      assertThat(shader).doesNotContain("unpremultiply")
    }
    assertThat(horizontal).contains("vec2(")
    assertThat(horizontal).contains(", 0.0)")
    assertThat(vertical).contains("vec2(0.0, ")
  }

  @Test
  fun blurShader_hasConservativeUniformAndEvaluationCounts() {
    val shader = GlassShaders.buildBlur(horizontal = true)
    val scalarUniforms = shader.lineSequence().count { it.trim().startsWith("uniform float ") }
    val evaluations = "content.eval".toRegex().findAll(shader).count()
    assertThat(scalarUniforms).isLessThanOrEqualTo(43)
    assertThat(evaluations).isLessThanOrEqualTo(41)
    assertThat(shader.length).isLessThanOrEqualTo(10_000)
    assertThat(
      2 * (1 + 2 * SemanticBlurKernel.MAX_TAP_PAIRS),
    ).isLessThanOrEqualTo(82)
  }

  @Test
  fun progressiveBlurShaders_scaleTheSameKernelWithTheMask() {
    val shader = GlassShaders.buildBlur(horizontal = true, progressive = true)

    assertThat(shader).contains("uniform shader mask;")
    assertThat(shader).contains("uniform float maskCoordinateScale;")
    assertThat(shader).contains(
      "mask.eval(max(coord - materialOrigin, vec2(0.0)) * maskCoordinateScale).a",
    )
    assertThat(shader).contains("if (blurScale <= 0.0001)")
    assertThat(shader).contains("offset0 * blurScale")
  }

  @Test
  fun opticalShader_hasOneInputAndMaterialCoordinates() {
    val shader = GlassShaders.buildOptical()

    assertThat(shader).contains("uniform shader content;")
    assertThat(shader).contains("uniform float2 sampleSize;")
    assertThat(shader).contains("uniform float2 materialOrigin;")
    assertThat(shader).contains("uniform float2 materialSize;")
    assertThat(shader).doesNotContain("uniform float depth;")
  }

  @Test
  fun opticalShader_hasNoFlatInteriorBranch() {
    assertThat(GlassShaders.buildOptical())
      .doesNotContain("if (distToEdge >= refractionZone)")
  }

  @Test
  fun opticalShader_antialiasesBoundaryAndClearsTransparentRgb() {
    val shader = GlassShaders.buildOptical()
    val main = shader.substringAfter("vec4 main(vec2 coord)")

    assertThat(shader).contains("float coverage = shapeCoverage(sd, sampleStep * 0.5);")
    assertThat(shader)
      .contains("return composedColor.a > 0.0 ? composedColor * coverage : vec4(0.0);")
    assertThat(main.substringBefore("content.eval("))
      .contains("if (coverage <= 0.0) return vec4(0.0);")
  }

  @Test
  fun opticalShader_avoidsSkiaReservedOutputName() {
    assertThat(GlassShaders.buildOptical()).doesNotContain("vec4 output")
  }

  @Test
  fun opticalShaders_softEdgeInterpolatePremultipliedReplacement() {
    listOf(
      GlassShaders.buildOptical(),
      GlassShaders.buildOptical(interactive = true),
    ).forEach { shader ->
      assertThat(shader).contains(
        "vec4 composedColor = mix(baseSample, processedColor, shapeMask);",
      )
      assertThat(shader).doesNotContain(
        "coveredColor + baseSample * (1.0 - coveredColor.a)",
      )
    }
  }

  @Test
  fun opticalShaders_sampleBaseContentOnlyAcrossTheSoftEdge() {
    val main = GlassShaders.buildOptical().substringAfter("vec4 main(vec2 coord)")
    val processedColor = main.indexOf("vec4 processedColor =")
    val interiorReturn = main.indexOf("if (shapeMask >= 1.0)")
    val baseSample = main.indexOf("vec4 baseSample =")

    assertThat(processedColor).isLessThan(interiorReturn)
    assertThat(interiorReturn).isLessThan(baseSample)
  }

  @Test
  fun glassShaders_useColorManagedSrgbIntrinsicsForChromaGrading() {
    listOf(
      GlassShaders.buildFused(),
      GlassShaders.buildOptical(),
    ).forEach { shader ->
      val grading = shader.substringAfter("vec3 applyColorGrading")

      assertThat(grading).contains("toLinearSrgb(color)")
      assertThat(grading).contains("fromLinearSrgb(")
      assertThat(grading).contains("bool sourceIsInSrgbGamut")
      assertThat(grading).contains("chromaScale = 1.0;")
      assertThat(grading).contains("chromaScale = max(1.0, chromaScale);")
      assertThat(grading.indexOf("toLinearSrgb(color)"))
        .isLessThan(grading.indexOf("fromLinearSrgb("))
      assertThat(grading.indexOf("fromLinearSrgb("))
        .isLessThan(grading.indexOf("if (appliedWhitePoint != 0.0)"))
      assertThat(grading.indexOf("if (appliedWhitePoint != 0.0)"))
        .isLessThan(grading.indexOf("if (contrast != 0.0)"))
      assertThat(shader).doesNotContain("srgbToLinear")
      assertThat(shader).doesNotContain("linearToSrgb")
    }
  }

  @Test
  fun opticalShader_usesMaterialCoordinatesForGeometryAndSampleCoordinatesForContent() {
    val shader = GlassShaders.buildOptical()

    assertThat(shader).contains("vec2 materialCoord(vec2 coord) { return coord - materialOrigin; }")
    assertThat(shader).contains("vec2 localCoord = materialCoord(coord);")
    assertThat(shader).contains("vec2 centeredCoord = localCoord - halfSize;")
    assertThat(shader).contains("content.eval(clampSample(")
    assertThat(shader).doesNotContain("content.eval(materialCoord(")
    shader.lineSequence()
      .filter { "content.eval(" in it }
      .forEach { line -> assertThat(line).contains("content.eval(clampSample(") }
  }

  @Test
  fun opticalShader_usesConfiguredSampleStepForDerivativeAndNormalSamples() {
    val shader = GlassShaders.buildOptical()

    assertThat(shader).contains("uniform float sampleStep;")
    assertThat(shader).contains("localCoord - vec2(sampleStep, 0.0)")
    assertThat(shader).contains("localCoord + vec2(0.0, sampleStep)")
    assertThat(shader).contains("computeContentNormal(refractCoord, refractedCenterSample)")
    assertThat(shader).contains("sampleDepth(coord + vec2(sampleStep, 0.0))")
    assertThat(shader).contains("sampleDepth(coord + vec2(0.0, sampleStep))")
    assertThat(shader).contains("* (0.5 / max(sampleStep, 0.0001))")
    assertThat(shader).doesNotContain("float sampleStep = 2.0;")
  }

  @Test
  fun refractionShaders_reuseTheSignedDistanceForSurfaceHeight() {
    val opticalMain = GlassShaders.buildOptical().substringAfter("vec4 main(vec2 coord)")
    val detailMain = GlassShaders.buildRefractionDetail().substringAfter("vec4 main(vec2 coord)")

    assertThat(opticalMain)
      .contains("opticalDistanceFromSignedDistance(localCoord, sd, fieldWeight)")
    assertThat(opticalMain)
      .contains("surfaceHeightNormFromOpticalDistance(opticalDistance)")
    assertThat(detailMain)
      .contains("opticalDistanceFromSignedDistance(localCoord, outputSd, fieldWeight)")
    assertThat(detailMain)
      .contains("surfaceHeightNormFromOpticalDistance(opticalDistance)")
    assertThat(opticalMain).doesNotContain("surfaceHeightNorm(localCoord)")
    assertThat(detailMain).doesNotContain("surfaceHeightNorm(localCoord)")
  }

  @Test
  fun opticalShader_skipsInactiveLightingAndContentNormalWork() {
    val main = GlassShaders.buildOptical().substringAfter("vec4 main(vec2 coord)")

    assertThat(main).contains("if (ambientResponse > 0.0) {")
    assertThat(main).contains("if (contentNormalBlend > 0.0) {")
    assertThat(main).contains("vec3 normal = shapeNormal;")
    assertThat(main).contains(
      "normal = normalize(mix(shapeNormal, contentNormal, contentNormalBlend));",
    )
    assertThat(main).contains("float ambient = 1.0;")
    assertThat(main).contains(
      "ambient = mix(1.0, 1.0 + fresnel, clampedAmbientResponse);",
    )
  }

  @Test
  fun fusedShader_skipsInactiveLightingAndContentNormalWork() {
    val main = GlassShaders.buildFused().substringAfter("vec4 main(vec2 coord)")

    assertThat(main).contains("if (ambientResponse > 0.0) {")
    assertThat(main).contains("if (contentNormalBlend > 0.0) {")
    assertThat(main).contains("vec3 normal = shapeNormal;")
    assertThat(main).contains(
      "normal = normalize(mix(shapeNormal, contentNormal, contentNormalBlend));",
    )
    assertThat(main).contains("float ambient = 1.0;")
    assertThat(main).contains(
      "ambient = mix(1.0, 1.0 + fresnel, clampedAmbientResponse);",
    )
  }

  @Test
  fun opticalShader_unpremultipliesSamplesAndRepremultipliesWithRefractedCenterAlpha() {
    val shader = GlassShaders.buildOptical()

    assertThat(shader).contains("vec3 unpremultiply(vec4 color)")
    assertThat(shader).contains("vec4 premultiply(vec3 color, float alpha)")
    assertThat(shader).contains("unpremultiply(sampleDepth(")
    assertThat(shader).contains("vec4 baseSample = content.eval(clampSample(coord));")
    assertThat(shader).contains(
      "vec4 refractedCenterSample = sampleDepth(refractCoord);",
    )
    assertThat(shader).contains(
      "sampleChroma(refractCoord, chromaOffset, refractedCenterSample)",
    )
    assertThat(shader).contains(
      "premultiply(finalStraightColor, refractedCenterSample.a)",
    )
    assertThat(shader).doesNotContain("premultiply(finalStraightColor, baseSample.a)")
  }

  @Test
  fun opticalShader_simpleAndFullChromaReuseTheRefractedCenterSampleAtZeroOffset() {
    val shader = GlassShaders.buildOptical()
    val simpleChroma = shader.substringAfter("vec3 sampleChromaSimple")
      .substringBefore("vec3 sampleChromaFull")
    val fullChroma = shader.substringAfter("vec3 sampleChromaFull")
      .substringBefore("vec3 sampleChroma(")

    assertThat(simpleChroma).contains("if (length(chromaOffset) < 0.0001)")
    assertThat(simpleChroma).contains("return unpremultiply(centerSample);")
    assertThat(fullChroma).contains("if (length(chromaOffset) < 0.0001)")
    assertThat(fullChroma).contains("return unpremultiply(centerSample);")
  }

  @Test
  fun opticalShader_retainsContinuousOpticalControls() {
    val shader = GlassShaders.buildOptical()

    assertThat(shader).contains("uniform float refractionStrength;")
    assertThat(shader).contains("uniform float refractionFoldStrength;")
    assertThat(shader).contains("uniform float refractionHeight;")
    assertThat(shader).contains("uniform float chromaticAberrationStrength;")
    assertThat(shader).contains("uniform float surfaceProfile;")
    assertThat(shader).contains("uniform float contrast;")
    assertThat(shader).contains("uniform float whitePoint;")
    assertThat(shader).contains("uniform float chromaMultiplier;")
  }

  @Test
  fun opticalShader_appliesRefractionStrengthOnlyToDisplacement() {
    val shader = GlassShaders.buildOptical()

    assertThat(shader).contains(
      "effectiveHeightNorm * effectiveRefractionStrength * refractionScale;",
    )
    assertThat(shader).contains("vec2 refractCoord = clampSample(coord + displacement);")
    assertThat(shader).contains("vec3 opticalColor = refractedStraightColor;")
    assertThat(shader).doesNotContain(
      "mix(baseStraightColor, refractedStraightColor, refractionStrength)",
    )
  }

  @Test
  fun interactiveRefractionShaders_clampLocalizedEffectiveStrengthBeforeDisplacement() {
    val expectedClamp = "clamp(refractionStrength * refractionMultiplier, 0.0, 1.0)"

    listOf(
      GlassShaders.buildOptical(interactive = true),
      GlassShaders.buildRefractionDetail(interactive = true),
    ).forEach { shader ->
      assertThat(shader).contains(expectedClamp)
      assertThat(shader).contains(
        "effectiveHeightNorm * effectiveRefractionStrength * refractionScale;",
      )
    }
  }

  @Test
  fun refractionShaders_foldTheOneSidedSampleMapWithinTheDisplacementEnvelope() {
    listOf(
      GlassShaders.buildFused(),
      GlassShaders.buildOptical(),
      GlassShaders.buildRefractionDetail(),
    ).forEach { shader ->
      assertThat(shader).contains("uniform float refractionFoldStrength;")
      assertThat(shader).contains(
        "if (refractionFoldStrength <= 0.0) return heightNorm;",
      )
      assertThat(shader).contains(
        "edgeRefractionWidth >= 0.0 ? edgeRefractionWidth : height, sampleStep",
      )
      assertThat(shader).contains("float foldT = clamp(opticalDistance / foldWidth, 0.0, 1.0);")
      assertThat(shader).contains(
        "float foldRise = smootherstep(clamp(foldT / 0.2, 0.0, 1.0));",
      )
      assertThat(shader).contains(
        "float foldFall = 1.0 - smootherstep(clamp((foldT - 0.25) / 0.35, 0.0, 1.0));",
      )
      assertThat(shader).contains("return foldRise * foldFall;")
      assertThat(shader).contains(
        "float foldWeight = clamp(refractionFoldStrength * foldEnvelope, 0.0, 1.0);",
      )
      assertThat(shader).contains(
        "float foldDirection = edgeRefractionWidth < 0.0 && surfaceProfile == 2 ? -1.0 : 1.0;",
      )
      assertThat(shader).contains(
        "float foldTarget = foldDirection * abs(heightNorm) * 0.02;",
      )
      assertThat(shader).contains(
        "return mix(heightNorm, foldTarget, foldWeight);",
      )
      assertThat(shader).contains(
        "return -displacementGradient * displacementMagnitude;",
      )
    }
  }

  @Test
  fun refractionShaders_blendContinuousRoundedCornerNormals() {
    listOf(
      GlassShaders.buildOptical(),
      GlassShaders.buildOptical(interactive = true),
      GlassShaders.buildRefractionDetail(),
      GlassShaders.buildRefractionDetail(interactive = true),
    ).forEach { shader ->
      assertThat(shader).contains("vec4 edgeDistance = vec4(")
      assertThat(shader).contains("vec4 reversedSmootherstep(vec4 t)")
      assertThat(shader).contains(
        "return vec4(1.0) - t * t * t * (t * (t * 6.0 - 15.0) + 10.0);",
      )
      assertThat(shader).contains("vec4 weights = reversedSmootherstep(")
      assertThat(shader).doesNotContain("exp((edgeDistance")
      assertThat(shader).contains(
        "vec2 gradSdRectangle(vec2 localCoord, vec2 size, float blendWidth)",
      )
      assertThat(shader).contains("vec2 boundary = gradSdRoundedRect(p, size, radii, max(height, 1.0));")
      assertThat(shader).contains("vec2 boundary = gradSdRoundedRect(")
      assertThat(shader).contains("vec2 gradSdRoundedRect(")
      assertThat(shader).contains(
        "vec2 rectangleGradient = gradSdRectangle(localCoord, size, blendWidth);",
      )
      assertThat(shader).contains("vec2 topLeftDelta = min(")
      assertThat(shader).contains("vec2 topRightDelta = vec2(")
      assertThat(shader).contains("vec2 bottomRightDelta = max(")
      assertThat(shader).contains("vec2 bottomLeftDelta = vec2(")
      assertThat(shader).contains("vec4 cornerWeights = vec4(")
      assertThat(shader).doesNotContain("float xSide = step(")
      assertThat(shader).contains(
        "return mix(rectangleGradient, cornerGradient, cornerWeight);",
      )
      assertThat(shader).doesNotContain("vec2 blendSdfGradients(")
      assertThat(shader).doesNotContain("clamp(min(size.x, size.y) * 0.01, 1.0, 4.0)")
      assertThat(shader).doesNotContain("float cornerSd")
      assertThat(shader).contains("float centerFade = smootherstep(")
      assertThat(shader).doesNotContain("edgeDistance.x > edgeDistance.y")
      assertThat(shader).doesNotContain("vec2 centerFallbackDir")
    }
  }

  @Test
  fun refractionShaders_useTwoDimensionalFieldWhenElongatedProfilesOverlap() {
    listOf(
      GlassShaders.buildOptical(),
      GlassShaders.buildRefractionDetail(),
    ).forEach { shader ->
      assertThat(shader).contains("float opticalFieldWeight(vec2 size, float height)")
      assertThat(shader).contains("float opticalFieldWeight()")
      assertThat(shader).contains("height / (shortestSide * 0.5) - 0.75")
      assertThat(shader).contains("squared.x + squared.y - squared.x * squared.y")
      assertThat(shader).contains("return mix(edge, domeDistance(p, size, height), weight);")
      assertThat(shader).contains("if (weight <= 0.0) return edge;")
      assertThat(shader).contains("vec2 rectOpticalGradient(")
      assertThat(shader).contains("if (weight >= 1.0) return dome;")
      assertThat(shader).contains("if (fieldWeight < 1.0) {")
      assertThat(shader).contains(
        "displacementGradient = mix(normalizedGradient, opticalGradient, fieldWeight);",
      )
      val main = shader.substringAfter("vec4 main(vec2 coord)")
      assertThat(main).contains("float fieldWeight = opticalFieldWeight();")
      assertThat(Regex("opticalFieldWeight\\(\\)").findAll(main).count()).isEqualTo(1)
    }
  }

  @Test
  fun refractionShaders_useOneContinuousSquircleProfile() {
    listOf(
      GlassShaders.buildOptical(),
      GlassShaders.buildRefractionDetail(),
    ).forEach { shader ->
      assertThat(shader).contains("float squircleMap(float t)")
      assertThat(shader).contains("return 1.0 - smootherstep(t * sqrt(t));")
      assertThat(shader).doesNotContain("terminalT")
      assertThat(shader).contains("return squircleMap(t);")
    }
  }

  @Test
  fun opticalShaders_useASeparateSquircleLightingGradient() {
    val fused = GlassShaders.buildFused()
    val optical = GlassShaders.buildOptical()

    listOf(fused, optical).forEach { shader ->
      assertThat(shader)
        .contains("vec2 surfaceLightingGradient(vec2 p, float sd, float weight)")
      assertThat(shader).contains("float lightingSlope = 2.0 * (1.0 - smootherstep(t));")
      assertThat(shader).contains("return surfaceGradient(localCoord, fieldWeight);")
    }
    assertThat(fused).contains("surfaceLightingGradient(localCoord, outputSd, fieldWeight)")
    assertThat(optical).contains("surfaceLightingGradient(localCoord, sd, fieldWeight)")
  }

  @Test
  fun interactionShader_usesLocalizedDynamicUniforms() {
    val optical = GlassShaders.buildOptical(interactive = true)
    val detail = GlassShaders.buildRefractionDetail(interactive = true)
    val lighting = GlassShaders.buildInteractionLighting()

    listOf(optical, detail, lighting).forEach { shader ->
      assertThat(shader).contains("uniform float2 interactionPosition;")
      assertThat(shader).contains("uniform float interactionRadius;")
      assertThat(shader).contains("interactionFalloff")
    }
    assertThat(optical).contains("uniform float interactionRefractionMultiplier;")
    assertThat(optical).contains("uniform float interactionWhitePointDelta;")
    assertThat(optical).contains("localizedRefractionMultiplier")
    assertThat(optical).contains("localizedWhitePoint")
    assertThat(optical)
      .contains("heightNorm,\n        edgeRefractionWidth >= 0.0 ? distToEdge : opticalDistance,\n        localizedRefractionMultiplier")
    assertThat(detail).contains("uniform float interactionRefractionMultiplier;")
    assertThat(detail)
      .contains("heightNorm,\n        edgeRefractionWidth >= 0.0 ? outputDistToEdge : opticalDistance,\n        localizedRefractionMultiplier")
    assertThat(detail).contains(
      "abs(refractionScale * refractionStrength) * max(1.0, localizedRefractionMultiplier),",
    )
    assertThat(lighting).contains("uniform float interactionLightingIntensity;")
  }

  @Test
  fun defaultOpticalAndDetailShaders_remainInteractionFree() {
    assertThat(GlassShaders.buildOptical()).doesNotContain("interactionFalloff")
    assertThat(GlassShaders.buildRefractionDetail()).doesNotContain("interactionFalloff")
  }

  @Test
  fun refractionDetailCoverageShader_omitsUnreachableSourceSampling() {
    val shader = GlassShaders.buildRefractionDetail(coverageOnly = true)

    assertThat(shader).contains("return vec4(vec3(detailAlpha), detailAlpha);")
    assertThat(shader).doesNotContain("vec4 sampleDepth")
    assertThat(shader).doesNotContain("clampSample")
    assertThat(shader).doesNotContain("refractCoord")
    assertThat(shader).doesNotContain("content.eval")
  }

  @Test
  fun refractionDetailShader_isSharpPremultipliedShapeMaskedEdgeDetail() {
    val shader = GlassShaders.buildRefractionDetail()

    assertThat(shader).contains("uniform shader content;")
    assertThat(shader).contains("uniform float detailWidth;")
    assertThat(shader).contains("uniform float detailIntensity;")
    assertThat(shader).contains("uniform float detailVisibility;")
    assertThat(shader).contains("uniform float sampleStep;")
    assertThat(shader).contains("clamp(coord, vec2(0.5), sampleSize - vec2(0.5))")
    assertThat(shader).contains(
      "effectiveHeightNorm * effectiveRefractionStrength * refractionScale;",
    )
    assertThat(shader).contains("vec2 refractCoord = clampSample(coord + displacement);")
    assertThat(shader).contains("vec4 sharpSample = content.eval(refractCoord);")
    assertThat(shader)
      .contains("opticalDistanceFromSignedDistance(localCoord, outputSd, fieldWeight)")
    assertThat(shader).contains("surfaceHeightNormFromOpticalDistance(opticalDistance)")
    assertThat(shader).contains("float refractionMultiplier")
    assertThat(shader).contains("heightNorm,\n        edgeRefractionWidth >= 0.0 ? outputDistToEdge : opticalDistance,\n        1.0")
    assertThat(shader).contains("if (surfaceProfile == 1)")
    assertThat(shader).contains("else if (surfaceProfile == 2)")
    assertThat(shader).contains("else if (surfaceProfile == 3)")
    assertThat(shader).contains("float detailRamp = max(detailWidth * 0.25, 0.0001);")
    assertThat(shader).contains("float innerEnvelope = smootherstep(")
    assertThat(shader).contains("float outerEnvelope = 1.0 - smootherstep(")
    assertThat(shader).contains(
      "clamp(sourceDistToEdge / max(detailWidth, 0.0001), 0.0, 1.0)",
    )
    assertThat(shader).doesNotContain("float envelopeWidth")
    assertThat(shader).contains(
      "float detailAlpha = sourceShapeMask * innerEnvelope * outerEnvelope * detailIntensity * detailVisibility;",
    )
    assertThat(shader).doesNotContain("detailIntensity * refractionStrength")
    assertThat(shader).doesNotContain("mix(baseStraightColor, refractedStraightColor, refractionStrength)")
    val transparentRejection = "if (detailAlpha <= 0.0) return vec4(0.0);"
    assertThat(shader).contains(transparentRejection)
    assertThat(shader.indexOf(transparentRejection))
      .isLessThan(shader.indexOf("vec4 sharpSample = content.eval(refractCoord);"))
    assertThat(shader).contains("vec4 detailColor = sharpSample * (detailAlpha * coverage);")
    assertThat(shader).contains("if (coverage <= 0.0) return vec4(0.0);")
    assertThat(shader).contains("return detailColor.a > 0.0 ? detailColor : vec4(0.0);")
    assertThat(Regex("content\\.eval").findAll(shader).count()).isEqualTo(1)
    assertThat(shader).doesNotContain("chromaticAberration")
    assertThat(shader).doesNotContain("tintColor")
    assertThat(shader).doesNotContain("blur")
  }

  @Test
  fun refractionDetailShader_conservativelyRejectsBeforeDisplacementAndSampling() {
    val shader = GlassShaders.buildRefractionDetail()
    val main = shader.substringAfter("vec4 main(vec2 coord)")
    val conservativeRejection =
      "if (outputDistToEdge > detailWidth + maxPossibleDisplacement) return vec4(0.0);"

    assertThat(shader).contains("float sampleDiagonal = length(sampleSize);")
    assertThat(shader).contains("abs(refractionScale * refractionStrength)")
    assertThat(shader).contains("float maxPossibleDisplacement = min(")
    assertThat(shader).contains(conservativeRejection)
    assertThat(main.indexOf(conservativeRejection))
      .isLessThan(
        main.indexOf(
          "float opticalDistance =",
        ),
      )
    assertThat(main.indexOf(conservativeRejection))
      .isLessThan(main.indexOf("vec4 sharpSample = content.eval(refractCoord);"))
  }

  @Test
  fun refractionDetailShader_usesRefractedSourceCoordinatesForPreciseEnvelope() {
    val shader = GlassShaders.buildRefractionDetail()
    val preciseRejection = "if (detailAlpha <= 0.0) return vec4(0.0);"

    assertThat(shader).contains("vec2 refractedLocalCoord = localCoord + displacement;")
    assertThat(shader).contains(
      "float refractedSd = sdRoundedRect(refractedLocalCoord, materialSize, cornerRadii);",
    )
    assertThat(shader).contains("float sourceDistToEdge = max(-refractedSd, 0.0);")
    assertThat(shader.indexOf("float sourceDistToEdge = max(-refractedSd, 0.0);"))
      .isLessThan(shader.indexOf(preciseRejection))
    assertThat(shader.indexOf(preciseRejection))
      .isLessThan(shader.indexOf("vec4 sharpSample = content.eval(refractCoord);"))
  }

  @Test
  fun opticalAndDetailUniforms_preserveProfileAndAberrationValues() {
    val size = Size(320f, 240f)
    val style = resolveGlassStyle(GlassRuntimeEffect(), size, Density(1f), LayoutDirection.Ltr)
    val params = buildGlassRenderParams(style, GlassCoordinates(size, Offset.Zero, size, 1f))
    val surfaceProfiles = SurfaceProfile.entries.zip(listOf(0f, 1f, 2f, 3f))
    val aberrationModes = ChromaticAberrationMode.entries.zip(listOf(0f, 1f))
    val refractionProfiles = listOf(
      ResolvedRefractionProfile.Surface to -1f,
      ResolvedRefractionProfile.Edge(24f) to 24f,
      ResolvedRefractionProfile.Edge(0f) to 0f,
    )

    for ((surfaceProfile, expectedSurface) in surfaceProfiles) {
      for ((aberrationMode, expectedAberration) in aberrationModes) {
        for ((refractionProfile, expectedWidth) in refractionProfiles) {
          val configured = params.copy(
            surfaceProfile = surfaceProfile,
            chromaticAberrationMode = aberrationMode,
            refractionProfile = refractionProfile,
          )
          val optical = RecordingUniformProvider().apply { setOpticalUniforms(configured.opticalEffectKey()) }
          val detail = RecordingUniformProvider().apply { setRefractionDetailUniforms(configured.refractionDetailEffectKey()) }

          assertThat(optical.values["chromaticAberrationMode"]).isEqualTo(listOf(expectedAberration))
          for (uniforms in listOf(optical, detail)) {
            assertThat(uniforms.values["surfaceProfile"]).isEqualTo(listOf(expectedSurface))
            assertThat(uniforms.values["edgeRefractionWidth"]).isEqualTo(listOf(expectedWidth))
          }
        }
      }
    }
  }

  @Test
  fun refractionDetailUniforms_bindOnlyTheShaderContract() {
    val uniforms = RecordingUniformProvider()
    uniforms.setRefractionDetailUniforms(
      key = GlassRefractionDetailEffectKey(
        sampleSize = Size(640f, 480f),
        materialOrigin = Offset(8f, 4f),
        materialSize = Size(320f, 240f),
        sampleStepPx = 2f,
        refractionStrength = 0.5f,
        refractionFoldStrength = 0f,
        refractionHeightPx = 20f,
        refractionScalePx = 18f,
        surfaceProfile = SurfaceProfile.Concave,
        edgeSoftnessPx = 4f,
        cornerRadii = CornerRadii(1f, 2f, 3f, 4f),
        detailWidthPx = 8f,
        detailIntensity = 0.08f,
        detailVisibility = 0.5f,
      ),
    )

    assertThat(uniforms.values).isEqualTo(
      mapOf(
        "sampleSize" to listOf(640f, 480f),
        "materialOrigin" to listOf(8f, 4f),
        "materialSize" to listOf(320f, 240f),
        "sampleStep" to listOf(2f),
        "edgeSoftness" to listOf(4f),
        "cornerRadii" to listOf(1f, 2f, 3f, 4f),
        "refractionStrength" to listOf(0.5f),
        "refractionFoldStrength" to listOf(0f),
        "refractionHeight" to listOf(20f),
        "edgeRefractionWidth" to listOf(-1f),
        "refractionScale" to listOf(18f),
        "surfaceProfile" to listOf(2f),
        "detailWidth" to listOf(8f),
        "detailIntensity" to listOf(0.08f),
        "detailVisibility" to listOf(0.5f),
      ),
    )
  }

  @Test
  fun refractionDetailUniforms_continuousCornersBindExtentsAndExponents() {
    val uniforms = RecordingUniformProvider()
    uniforms.setRefractionDetailUniforms(
      key = GlassRefractionDetailEffectKey(
        sampleSize = Size(640f, 480f),
        materialOrigin = Offset(8f, 4f),
        materialSize = Size(320f, 240f),
        sampleStepPx = 2f,
        refractionStrength = 0.5f,
        refractionFoldStrength = 0f,
        refractionHeightPx = 20f,
        refractionScalePx = 18f,
        surfaceProfile = SurfaceProfile.Concave,
        edgeSoftnessPx = 4f,
        cornerRadii = CornerRadii(10f, 10f, 10f, 10f, 1f, 1f, 0f, 0f),
        detailWidthPx = 8f,
        detailIntensity = 0.08f,
        detailVisibility = 0.5f,
      ),
    )

    val extent = continuousCornerExtent(10f, 1f)
    val exponent = continuousCornerExponent(1f)
    assertThat(exponent).isGreaterThan(2f)
    assertThat(uniforms.values["cornerRadii"]).isEqualTo(listOf(extent, extent, 10f, 10f))
    assertThat(uniforms.values["cornerExponents"]).isEqualTo(listOf(exponent, exponent, 2f, 2f))
  }

  @Test
  fun continuousSources_declareExponentsAndEvaluateOneCorner() {
    val single = listOf(
      GlassShaders.buildFused(continuous = true),
      GlassShaders.buildFused(interactionOptics = true, sharpDetail = false, continuous = true),
      GlassShaders.buildOptical(continuous = true),
      GlassShaders.buildOptical(interactive = true, continuous = true),
      GlassShaders.buildRefractionDetail(continuous = true),
      GlassShaders.buildRefractionDetail(interactive = true, coverageOnly = true, continuous = true),
      GlassShaders.buildRim(continuous = true),
      GlassShaders.buildInteractionLighting(continuous = true),
    )
    val merged = listOf(
      GlassShaders.buildFused(merged = true, continuous = true),
      GlassShaders.buildFused(sharpDetail = false, merged = true, continuous = true),
      GlassShaders.buildOptical(merged = true, continuous = true),
      GlassShaders.buildRefractionDetail(merged = true, continuous = true),
      GlassShaders.buildRefractionDetail(coverageOnly = true, merged = true, continuous = true),
      GlassShaders.buildRim(merged = true, continuous = true),
      GlassShaders.buildInteractionLighting(merged = true, continuous = true),
      GlassShaders.buildMergedBackground(continuous = true),
    )
    (single + merged).forEach { shader ->
      assertThat(shader).contains("float sdRoundedRect(vec2 localCoord, vec2 size, vec4 radii, vec4 exponents)")
      val sdf = shader.substringAfter("float sdRoundedRect(").substringBefore("\n    }\n")
      assertThat(Regex("roundedCornerSd\\(").findAll(sdf).count()).isEqualTo(1)
      if ("uniform vec4 cornerRadii;" in shader) assertThat(shader).contains("uniform vec4 cornerExponents;")
    }
    merged.forEach { shader -> assertThat(shader).contains("uniform float4 memberCornerExponents[4];") }
  }

  @Test
  fun circularSources_haveNoExponents() {
    listOf(
      GlassShaders.buildFused(),
      GlassShaders.buildFused(merged = true),
      GlassShaders.buildOptical(interactive = true),
      GlassShaders.buildOptical(merged = true),
      GlassShaders.buildRefractionDetail(),
      GlassShaders.buildRefractionDetail(merged = true),
      GlassShaders.buildRim(),
      GlassShaders.buildRim(merged = true),
      GlassShaders.buildInteractionLighting(),
      GlassShaders.buildInteractionLighting(merged = true),
      GlassShaders.buildMergedBackground(),
    ).forEach { shader ->
      assertThat(shader).doesNotContain("Exponents")
      assertThat(shader).doesNotContain("roundedCornerSd")
    }
  }

  @Test
  fun rimShader_isSourceIndependent() {
    val shader = GlassShaders.buildRim()

    assertThat(shader).contains("uniform shader content;")
    assertThat(shader).doesNotContain("content.eval")
    assertThat(shader).contains("uniform float2 materialOrigin;")
    assertThat(shader).contains("specularIntensity")
    assertThat(shader).contains("uniform vec4 edgeShadow;")
  }

  private fun rimVariants() = listOf(false, true).flatMap { merged ->
    listOf(false, true).map { continuous -> GlassShaders.buildRim(merged = merged, continuous = continuous) }
  }

  @Test
  fun rimSources_declareRimHighlightUniforms() {
    rimVariants().forEach { shader ->
      assertThat(shader).contains("uniform float rimHighlightIntensity;")
      assertThat(shader).contains("uniform float rimHighlightWidth;")
      assertThat(shader).contains("uniform float rimHighlightSides;")
      assertThat(shader).contains("uniform float edgeOutlineTopAndBottomStrength;")
    }
  }

  @Test
  fun rimSource_evaluatesSdfGradientOnce() {
    rimVariants().forEach { shader ->
      val main = shader.substringAfter("vec4 main(vec2 coord)")
      assertThat("sdfGradient\\(".toRegex().findAll(main).count()).isEqualTo(1)
    }
  }

  @Test
  fun rimShader_usesMaterialCoordinatesAndConfiguredSampleStep() {
    val shader = GlassShaders.buildRim()

    assertThat(shader).contains("uniform float sampleStep;")
    assertThat(shader).contains("vec2 materialCoord(vec2 coord) { return coord - materialOrigin; }")
    assertThat(shader).contains("vec2 localCoord = materialCoord(coord);")
    assertThat(shader).contains("localCoord - vec2(sampleStep, 0.0)")
    assertThat(shader).contains("localCoord + vec2(0.0, sampleStep)")
    assertThat(shader).doesNotContain("float sampleStep = 2.0;")
  }

  @Test
  fun lightingShaders_zeroExponentsUseFullResponseWithoutPowZeroToZero() {
    val optical = GlassShaders.buildOptical()
    val rim = GlassShaders.buildRim()

    assertThat(optical).contains("if (fresnelExponent == 0.0) {")
    assertThat(optical).contains("ambient = 1.0 + clampedAmbientResponse;")
    assertThat(rim).contains("specularExponent == 0.0 ? 1.0 : pow(")
  }

  @Test
  fun shaders_shareComposeNormalizedRoundedRectSdfContract() {
    val shaders = listOf(
      GlassShaders.buildOptical(),
      GlassShaders.buildOptical(interactive = true),
      GlassShaders.buildRefractionDetail(),
      GlassShaders.buildRefractionDetail(interactive = true),
      GlassShaders.buildRim(),
      GlassShaders.buildInteractionLighting(),
    )
    val sdfSignature = "float sdRoundedRect(vec2 localCoord, vec2 size, vec4 radii)"

    shaders.forEach { shader ->
      assertThat(shader).contains(sdfSignature)
      assertThat(shader).contains("localCoord.x < radii.x && localCoord.y < radii.x")
      assertThat(shader).contains("localCoord.x > size.x - radii.y && localCoord.y < radii.y")
      assertThat(shader).contains("localCoord.x > size.x - radii.z && localCoord.y > size.y - radii.z")
      assertThat(shader).contains("localCoord.x < radii.w && localCoord.y > size.y - radii.w")
      assertThat(shader).doesNotContain("float radiusAt(")
      assertThat(shader).doesNotContain(
        "float sdRoundedRect(vec2 coord, vec2 halfSize, float radius)",
      )
    }
  }

  @Test
  fun opticalAndDetailShaders_useRoundedSurfaceAndContinuousRoundedNormals() {
    listOf(
      GlassShaders.buildOptical(),
      GlassShaders.buildOptical(interactive = true),
      GlassShaders.buildRefractionDetail(),
      GlassShaders.buildRefractionDetail(interactive = true),
    ).forEach { shader ->
      val rectHeight = shader.substringAfter("float rectSurfaceHeight(")
        .substringBefore("float surfaceHeight(")
      assertThat(rectHeight.indexOf("if (weight >= 1.0) return"))
        .isLessThan(rectHeight.indexOf("float sd = sdRoundedRect(p, size, radii);"))
      assertThat(shader).contains("float sd = sdRoundedRect(p, size, radii);")
      assertThat(shader).contains("vec2 boundary = gradSdRoundedRect(")
      assertThat(shader).contains("vec2 gradSdRoundedRect(")
      assertThat(shader).doesNotContain("min(smoothRadius, min(halfSize.x, halfSize.y))")
    }
  }

  @Test
  fun rimShader_omitsUnusedRefractionGradientHelpers() {
    val shader = GlassShaders.buildRim()

    assertThat(shader).contains("vec2 sdfGradient(vec2 localCoord)")
    assertThat(shader).doesNotContain("vec4 reversedSmootherstep(vec4 t)")
    assertThat(shader).doesNotContain("vec2 gradSdRectangle(")
    assertThat(shader).doesNotContain("vec2 gradSdRoundedRect(")
  }

  @Test
  fun colorUniforms_declareColorManagedTintAndEdgeShadow() {
    assertThat(GlassShaders.buildFused()).contains("layout(color) uniform vec4 tintColor;")
    assertThat(GlassShaders.buildOptical()).contains("layout(color) uniform vec4 tintColor;")
    assertThat(GlassShaders.buildRim()).contains("layout(color) uniform vec4 edgeShadow;")
  }

  @Test
  fun mergedSources_declareMemberArraysAndUseSdfForMergedResponse() {
    listOf(
      GlassShaders.buildFused(merged = true),
      GlassShaders.buildFused(sharpDetail = false, merged = true),
      GlassShaders.buildOptical(merged = true),
      GlassShaders.buildRefractionDetail(merged = true),
      GlassShaders.buildRefractionDetail(coverageOnly = true, merged = true),
      GlassShaders.buildRim(merged = true),
    ).forEach { shader ->
      assertThat(shader).contains("uniform float4 memberRects[4];")
      assertThat(shader).contains("uniform float4 memberRadii[4];")
      assertThat(shader).doesNotContain("= opticalFieldWeight()")
    }
    assertThat(GlassShaders.buildOptical(merged = true)).contains("layout(color) uniform vec4 memberTint3;")
    assertThat(GlassShaders.buildMergedBackground()).contains("layout(color) uniform vec4 memberBackground3;")
  }

  @Test
  fun singleSurfaceSources_haveNoMemberIdentifiers() {
    listOf(
      GlassShaders.buildFused(),
      GlassShaders.buildFused(sharpDetail = false),
      GlassShaders.buildFused(interactionOptics = true),
      GlassShaders.buildFused(interactionOptics = true, sharpDetail = false),
      GlassShaders.buildOptical(),
      GlassShaders.buildOptical(interactive = true),
      GlassShaders.buildRefractionDetail(),
      GlassShaders.buildRefractionDetail(coverageOnly = true),
      GlassShaders.buildRefractionDetail(interactive = true),
      GlassShaders.buildRefractionDetail(interactive = true, coverageOnly = true),
      GlassShaders.buildRim(),
    ).forEach { shader -> assertThat(shader).doesNotContain("member") }
  }

  private class RecordingUniformProvider : RuntimeShaderUniformProvider {
    val values = mutableMapOf<String, List<Float>>()

    override fun setFloatUniform(name: String, value: Float) {
      values[name] = listOf(value)
    }

    override fun setColorUniform(name: String, color: Color) {
      values[name] = listOf(color.red, color.green, color.blue, color.alpha)
    }

    override fun setFloatUniform(name: String, value1: Float, value2: Float) {
      values[name] = listOf(value1, value2)
    }

    override fun setFloatUniform(
      name: String,
      value1: Float,
      value2: Float,
      value3: Float,
      value4: Float,
    ) {
      values[name] = listOf(value1, value2, value3, value4)
    }

    override fun setFloatUniform(name: String, values: FloatArray) {
      this.values[name] = values.toList()
    }

    override fun setIntUniform(name: String, value: Int) = error("Unexpected int uniform: $name")

    override fun setChildShader(name: String, shader: Shader) = error("Unexpected child: $name")
  }
}
