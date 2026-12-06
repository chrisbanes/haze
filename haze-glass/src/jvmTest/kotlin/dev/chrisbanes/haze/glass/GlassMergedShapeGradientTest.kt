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
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isNotEqualTo
import dev.chrisbanes.haze.createRuntimeShaderRenderEffect
import kotlin.test.Test
import org.jetbrains.skia.RuntimeEffect

/**
 * A circular merged field takes its gradient from each member's exact rounded-rectangle gradient,
 * folded with the smooth minimum's shares. Across the band inside the edge, where refraction and
 * lighting read it, that must match a fine central difference of the field itself.
 */
class GlassMergedShapeGradientTest {

  @Test
  fun shapeGradient_mergedCircular_matchesFieldDerivative() {
    assertGradientMatchesField(RoundedCornerShape(RADIUS.dp), members = 2)
    assertGradientMatchesField(RoundedCornerShape(RADIUS.dp), members = 4)
  }

  @Test
  fun shapeGradient_mergedLeafCorners_matchesFieldDerivative() {
    // Opposite corners whose boxes overlap, so two corner arcs compete for some pixels.
    val leaf = RoundedCornerShape(topStart = LEAF_RADIUS.dp, topEnd = 0.dp, bottomEnd = LEAF_RADIUS.dp, bottomStart = 0.dp)
    assertGradientMatchesField(leaf, members = 2)
  }

  private fun assertGradientMatchesField(memberShape: RoundedCornerShape, members: Int) {
    val source = GlassShaders.buildOptical(merged = true, continuous = false)
    val probe = source.replace("vec4 main(vec2 coord)", "vec4 opticalMain(vec2 coord)") + PROBE_MAIN
    assertThat(probe, "the program's main is in the source").isNotEqualTo(source + PROBE_MAIN)

    val pixels = render(probe, memberShape, members)
    val band = pixels.count { (it ushr 8) and 0xFF > 0 }
    val mismatched = pixels.count { (it ushr 8) and 0xFF > 0 && (it ushr 16) and 0xFF > 0 }
    assertThat(band, "band pixels with $members members").isGreaterThan(MIN_BAND_PIXELS)
    assertThat(mismatched, "pixels whose gradient differs with $members members").isLessThan(band / 200)
  }

  private fun render(source: String, memberShape: RoundedCornerShape, members: Int): IntArray {
    val effect = GlassRuntimeEffect().apply { style = GlassStyle { shape(RoundedCornerShape(RADIUS.dp)) } }
    val density = Density(1f)
    val resolved = resolveGlassStyle(effect, SCENE_SIZE, density, LayoutDirection.Ltr)
    val key = buildGlassRenderParams(resolved, GlassCoordinates(SCENE_SIZE, Offset.Zero, SCENE_SIZE, 1f))
      .opticalEffectKey()
    val rows = if (members == 4) 2 else 1
    val memberSize = Size((SCENE_SIZE.width - GAP) / 2f, (SCENE_SIZE.height - GAP * (rows - 1)) / rows)
    val radii = memberShape.resolveCornerRadiiPx(memberSize, density, LayoutDirection.Ltr)
    val field = GlassMergedField(
      members = (0 until members).map { index ->
        val origin = Offset((index % 2) * (memberSize.width + GAP), (index / 2) * (memberSize.height + GAP))
        GlassMergedMember(Rect(origin, memberSize), radii, Color.Transparent, Color.Transparent)
      },
      mergeDistancePx = 32f,
      opticalSize = memberSize,
    )
    val filter = createRuntimeShaderRenderEffect(RuntimeEffect.makeForShader(source), arrayOf("content"), arrayOf(null)) {
      setOpticalUniforms(key)
      setMergedFieldUniforms(field, includeTint = true, includeOptics = true)
    }
    val width = SCENE_SIZE.width.toInt()
    val height = SCENE_SIZE.height.toInt()
    val image = ImageBitmap(width, height)
    with(Canvas(image)) {
      saveLayer(Rect(Offset.Zero, SCENE_SIZE), Paint().apply { skiaPaint.imageFilter = filter })
      drawRect(Rect(Offset.Zero, SCENE_SIZE), Paint().apply { color = Color.White })
      restore()
    }
    return IntArray(width * height).also { image.toPixelMap().buffer.copyInto(it) }
  }

  private companion object {
    const val RADIUS = 40f
    const val GAP = 12f

    // On a 234 x 320 px member, the top-start and bottom-end corner boxes overlap.
    const val LEAF_RADIUS = 200f
    const val MIN_BAND_PIXELS = 10_000
    val SCENE_SIZE = Size(480f, 320f)

    // Green marks the band within 30 px inside the edge, short of the corners' medial axes; red
    // marks a band pixel whose exact gradient strays from a 0.05 px central difference.
    val PROBE_MAIN = """
    vec4 main(vec2 coord) {
      vec2 localCoord = materialCoord(coord);
      float sd = shapeSd(localCoord);
      if (sd > -1.0 || sd < -30.0) return vec4(0.0, 0.0, 0.0, 1.0);
      float h = 0.05;
      vec2 numeric = vec2(
        shapeSd(localCoord + vec2(h, 0.0)) - shapeSd(localCoord - vec2(h, 0.0)),
        shapeSd(localCoord + vec2(0.0, h)) - shapeSd(localCoord - vec2(0.0, h))
      ) / (2.0 * h);
      float error = length(shapeGradient(localCoord) - numeric);
      return vec4(error > 0.05 ? 1.0 : 0.0, 1.0, 0.0, 1.0);
    }
    """
  }
}
