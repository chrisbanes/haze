// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.skiaPaint
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isNotEqualTo
import dev.chrisbanes.haze.createRuntimeShaderRenderEffect
import kotlin.test.Test
import org.jetbrains.skia.RuntimeEffect

/**
 * Renders the complete optical shader with and without each shortcut that claims to change no
 * pixel, and requires identical output. Each case also renders a variant that marks where the
 * shortcut fires, so a shortcut that never fires cannot pass.
 */
class GlassShaderShortcutExactnessTest {

  @Test
  fun flatInteriorLightingSkip_circular_matchesFullSampling() =
    assertFlatInteriorSkipIsExact(RoundedCornerShape(RADIUS.dp), merged = false)

  @Test
  fun flatInteriorLightingSkip_mergedCircular_matchesFullSampling() =
    assertFlatInteriorSkipIsExact(RoundedCornerShape(RADIUS.dp), merged = true)

  private fun assertFlatInteriorSkipIsExact(shape: RoundedCornerShape, merged: Boolean) {
    val scene = scene(shape, merged)
    val source = scene.source()
    // A bound no fragment reaches, so the four height samples always run.
    val neverSkips = source.replace(FLAT_BOUND, "1e9")
    assertThat(neverSkips, "the skip's bound is in the source").isNotEqualTo(source)
    // A large gradient where the skip fires, so those fragments light differently.
    val marksSkips = source.replace(SKIP_RETURN) { it.groupValues[1] + "vec2(1000.0)" }
    assertThat(marksSkips, "the skip's return is in the source").isNotEqualTo(source)

    val expected = scene.render(neverSkips)
    assertThat(differingPixels(scene.render(source), expected), "pixels changed by the skip").isEqualTo(0)
    assertThat(differingPixels(scene.render(marksSkips), expected), "fragments the skip covers")
      .isGreaterThan(MIN_COVERED_PIXELS)
  }

  @Test
  fun farMemberSkip_mergedCircular_matchesFullField() =
    assertFarMemberSkipIsExact(RoundedCornerShape(RADIUS.dp))

  private fun assertFarMemberSkipIsExact(shape: RoundedCornerShape) {
    val scene = scene(shape, merged = true)
    val source = scene.source()
    // A threshold no member reaches, so every member joins the smooth minimum.
    val neverSkips = source.replace(FAR_MEMBER_THRESHOLD, ">= 1e9) continue;")
    assertThat(neverSkips, "the far-member test is in the source").isNotEqualTo(source)
    // Pushes the field far outside where the skip fires, so those fragments lose their coverage.
    val marksSkips = source.replace(FAR_MEMBER_THRESHOLD, FAR_MEMBER_THRESHOLD.replace("continue;", "{ d += 1000.0; continue; }"))
    assertThat(marksSkips, "the far-member skip is in the source").isNotEqualTo(source)

    val expected = scene.render(neverSkips)
    assertThat(differingPixels(scene.render(source), expected), "pixels changed by the skip").isEqualTo(0)
    assertThat(differingPixels(scene.render(marksSkips), expected), "fragments the skip covers")
      .isGreaterThan(MIN_COVERED_PIXELS)
  }

  @Test
  fun sharedFieldGradient_mergedCircular_matchesRecomputation() =
    assertSharedFieldGradientIsExact()

  // Surface refraction reads the gradient through its optical branch, and Squircle lighting through
  // opticalSurfaceGradient.
  @Test
  fun sharedFieldGradient_mergedCircularSurfaceProfiles_matchesRecomputation() = assertSharedFieldGradientIsExact {
    optics { copy(refractionProfile = RefractionProfile.Surface) }
    surfaceProfile(SurfaceProfile.Squircle)
  }

  private fun assertSharedFieldGradientIsExact(style: GlassStyleScope.() -> Unit = {}) {
    val scene = scene(RoundedCornerShape(RADIUS.dp), merged = true, style)
    val source = scene.source()
    // Recomputes the gradient on every read, as before refraction and lighting shared it.
    val neverShares = source.replace(SHARED_GRADIENT_TEST, "if (true)")
    assertThat(neverShares, "the shared gradient's cache test is in the source").isNotEqualTo(source)
    // A large gradient on every cache hit, so the fragments that reuse it light differently.
    val marksShares = source.replace(SHARED_GRADIENT_RETURN, "return fieldGradient.z > 1.5 ? vec2(1000.0) : fieldGradient.xy;")
      .replace(SHARED_GRADIENT_TEST, "fieldGradient.z += 1.0; if (fieldGradient.z == 1.0)")
      .replace("fieldGradient = vec3(shapeGradient(localCoord), 1.0);", "fieldGradient.xy = shapeGradient(localCoord);")
    assertThat(marksShares, "the shared gradient's return is in the source").isNotEqualTo(source)

    val expected = scene.render(neverShares)
    assertThat(differingPixels(scene.render(source), expected), "pixels changed by sharing").isEqualTo(0)
    assertThat(differingPixels(scene.render(marksShares), expected), "fragments that reuse the gradient")
      .isGreaterThan(MIN_COVERED_PIXELS)
  }

  private class Scene(
    val key: GlassOpticalEffectKey,
    val field: GlassMergedField?,
    val continuous: Boolean,
  ) {
    fun source() = GlassShaders.buildOptical(merged = field != null, continuous = continuous)

    fun render(source: String): IntArray {
      val filter = createRuntimeShaderRenderEffect(RuntimeEffect.makeForShader(source), arrayOf("content"), arrayOf(null)) {
        setOpticalUniforms(key)
        field?.let { setMergedFieldUniforms(it, includeTint = true, includeOptics = true) }
      }
      val width = SCENE_SIZE.width.toInt()
      val height = SCENE_SIZE.height.toInt()
      val image = ImageBitmap(width, height)
      with(Canvas(image)) {
        val bounds = Rect(Offset.Zero, SCENE_SIZE)
        saveLayer(bounds, Paint().apply { skiaPaint.imageFilter = filter })
        // Stripes give refraction and lighting something to move.
        for (x in 0 until width step 16) {
          drawRect(
            Rect(x.toFloat(), 0f, x + 16f, SCENE_SIZE.height),
            Paint().apply { color = if (x % 32 == 0) Color(0xFF2F6FDE) else Color(0xFFE8C547) },
          )
        }
        restore()
      }
      return IntArray(width * height).also { image.toPixelMap().buffer.copyInto(it) }
    }
  }

  private fun scene(shape: RoundedCornerShape, merged: Boolean, style: GlassStyleScope.() -> Unit = {}): Scene {
    val effect = GlassRuntimeEffect().apply {
      this.style = GlassStyle {
        shape(shape)
        style()
      }
    }
    val density = Density(1f)
    val resolved = resolveGlassStyle(effect, SCENE_SIZE, density, LayoutDirection.Ltr)
    val key = buildGlassRenderParams(resolved, GlassCoordinates(SCENE_SIZE, Offset.Zero, SCENE_SIZE, 1f))
      .opticalEffectKey()
    if (!merged) return Scene(key, field = null, continuous = key.cornerRadii.isContinuous)

    // A 2x2 cluster, as in the source_update_container_4 benchmark rows.
    val memberSize = Size((SCENE_SIZE.width - GAP) / 2f, (SCENE_SIZE.height - GAP) / 2f)
    val radii = shape.resolveCornerRadiiPx(memberSize, density, LayoutDirection.Ltr)
    val field = GlassMergedField(
      members = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).map { (column, row) ->
        val origin = Offset(column * (memberSize.width + GAP), row * (memberSize.height + GAP))
        GlassMergedMember(Rect(origin, memberSize), radii, Color.Transparent, Color.Transparent)
      },
      mergeDistancePx = 32f,
      opticalSize = memberSize,
    )
    return Scene(key, field, field.isContinuous)
  }

  private fun differingPixels(actual: IntArray, expected: IntArray): Int =
    actual.indices.count { actual[it] != expected[it] }

  private companion object {
    const val RADIUS = 40f
    const val GAP = 12f
    const val FLAT_BOUND = "sampleStep + 1.0"
    const val MIN_COVERED_PIXELS = 1000
    const val FAR_MEMBER_THRESHOLD = ">= max(memberSmoothing[i], 0.0)) continue;"
    const val SHARED_GRADIENT_TEST = "if (fieldGradient.z == 0.0)"
    const val SHARED_GRADIENT_RETURN = "return fieldGradient.xy;"
    val SCENE_SIZE = Size(480f, 320f)
    val SKIP_RETURN = Regex("""(sampleStep \+ 1\.0\) return )vec2\(0\.0\)""")
  }
}
