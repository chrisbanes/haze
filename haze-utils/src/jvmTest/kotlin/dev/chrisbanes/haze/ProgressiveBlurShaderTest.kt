// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import assertk.assertThat
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.test.Test
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Surface

class ProgressiveBlurShaderTest {
  @Test
  fun defaultShader_guardsOnlyOnWindowsJvm() {
    val windows = System.getProperty("os.name").startsWith("Windows")
    assertThat(avoidProgressiveBlurLoopBreak).isEqualTo(windows)
    assertThat(makeProgressiveBlurSksl(vertical = false))
      .isEqualTo(makeProgressiveBlurSksl(vertical = false, avoidLoopBreak = windows))
  }

  @Test
  fun guardedAndEarlyExitLoops_renderIdenticalPixels() {
    RuntimeEffect.makeForShader("half4 main(float2 p) { return half4(fract(p.x / 8.0), fract(p.y / 8.0), 0.5, 1.0); }").use { contentEffect ->
      RuntimeEffect.makeForShader("half4 main(float2 p) { return half4(clamp(p.y / 24.0, 0.0, 1.0)); }").use { maskEffect ->
        RuntimeShaderBuilder(contentEffect).makeShader().use { content ->
          RuntimeShaderBuilder(maskEffect).makeShader().use { mask ->
            for (vertical in listOf(false, true)) {
              for (radius in listOf(0f, 1f, 24f, 25f, 149f, 150f, 151f)) {
                fun render(guarded: Boolean): List<Byte> {
                  RuntimeEffect.makeForShader(makeProgressiveBlurSksl(vertical, guarded)).use { effect ->
                    val builder = RuntimeShaderBuilder(effect)
                    builder.uniform("blurRadius", radius)
                    builder.uniform("crop", 2.25f, 3.25f, 29.75f, 20.75f)
                    builder.uniform("maskOrigin", 0f, 0f)
                    builder.uniform("edgeRepeat", 1f)
                    builder.child("content", content)
                    builder.child("mask", mask)
                    builder.makeShader().use { shader ->
                      Surface.makeRasterN32Premul(32, 24).use { surface ->
                        Paint().use { paint ->
                          paint.shader = shader
                          surface.canvas.drawRect(Rect.makeWH(32f, 24f), paint)
                        }
                        surface.makeImageSnapshot().use { image ->
                          image.encodeToData()!!.use { data -> return data.bytes.toList() }
                        }
                      }
                    }
                  }
                }
                assertThat(render(true), "vertical=$vertical radius=$radius").isEqualTo(render(false))
              }
            }
          }
        }
      }
    }
  }

  @Test
  fun incrementalGaussian_matchesClosedFormWeights() {
    val maxRadius = 150
    // Radii cover: r=0, sigma=1.0 floor (0.5->clamped 1, 1.0, 2.0), small/medium/large odd & even,
    // max odd tail (149), maxRadius (150, sigma=75), and truncated large radius (300, sigma=150).
    // Measured worst-case 32-bit Float relative error across these inputs is ~3.44e-4 (at r=149,
    // sigma=74.5, x=149 where float rounding of `a` compounds over x^2/2 steps); assert < 5e-4.
    val maxAllowedRelError = 5e-4
    val radii = listOf(0f, 1f, 2f, 3f, 5f, 24f, 25f, 75f, 149f, 150f, 300f)
    var maxRelError = 0.0

    for (radius in radii) {
      val r = floor(radius + 0.5f).toInt()
      val sigma = max(radius / 2f, 1f)
      val sigmaDouble = sigma.toDouble()

      val a = exp(-0.5f / (sigma * sigma))
      val a2 = a * a
      var g = a
      var q = a2 * a

      fun verifyWeight(x: Int, actual: Float) {
        val expected = exp(-(x.toDouble() * x.toDouble()) / (2.0 * sigmaDouble * sigmaDouble))
        val relError = abs(actual.toDouble() - expected) / expected
        if (relError > maxRelError) {
          maxRelError = relError
        }
        assertThat(relError, "radius=$radius sigma=$sigma x=$x").isLessThan(maxAllowedRelError)
      }

      var i = 1
      while (i < maxRadius) {
        if (i < r) {
          val weightL = g
          g *= q
          q *= a2
          val weightH = g
          g *= q
          q *= a2
          verifyWeight(i, weightL)
          verifyWeight(i + 1, weightH)
        }
        i += 2
      }

      if (r < maxRadius && r % 2 == 1) {
        verifyWeight(r, g)
      }
    }

    assertThat(maxRelError, "max relative error").isLessThan(maxAllowedRelError)
  }

  @Test
  fun generatedSksl_hasNoExpInsideLoopBody() {
    for (vertical in listOf(false, true)) {
      for (avoidLoopBreak in listOf(false, true)) {
        val sksl = makeProgressiveBlurSksl(vertical = vertical, avoidLoopBreak = avoidLoopBreak)
        val loopStart = sksl.indexOf("for (half i")
        val tailComment = sksl.indexOf("// Check if radius is odd")
        assertThat(loopStart, "loopStart vertical=$vertical avoidLoopBreak=$avoidLoopBreak").isLessThan(tailComment)
        val loopBody = sksl.substring(loopStart, tailComment)
        assertThat(loopBody, "loopBody vertical=$vertical avoidLoopBreak=$avoidLoopBreak")
          .doesNotContain("exp(")
      }
    }
  }

  @Test
  fun incrementalGaussianShader_matchesClosedFormPixels() {
    fun closedFormProgressiveBlurSksl(vertical: Boolean): String = """
      uniform shader content;
      uniform float blurRadius;
      uniform vec4 crop;
      uniform float2 maskOrigin;
      uniform float edgeRepeat;
      uniform shader mask;

      const half maxRadius = 150.0;

      float gaussian(float x, float sigma) {
        return exp(-(x * x) / (2.0 * sigma * sigma));
      }

      vec2 clampToCrop(vec2 coord) {
        vec2 midpoint = (crop.xy + crop.zw) / 2.0;
        vec2 lower = min(crop.xy + vec2(0.5), midpoint);
        vec2 upper = max(crop.zw - vec2(0.5), midpoint);
        return clamp(coord, lower, upper);
      }

      vec4 sampleContent(vec2 coord, bool repeatsEdge) {
        return content.eval(repeatsEdge ? clampToCrop(coord) : coord);
      }

      vec4 blur(vec2 coord, float radius) {
        half r = floor(radius + 0.5);
        float sigma = max(radius / 2.0, 1.0);
        float weightSum = 1.0;
        bool repeatsEdge = all(greaterThanEqual(coord, crop.xy - vec2(edgeRepeat))) &&
          all(lessThanEqual(coord, crop.zw + vec2(edgeRepeat)));
        vec4 result = sampleContent(coord, repeatsEdge);

        for (half i = 1.0; i < maxRadius; i += 2.0) {
          if (i < r) {
            float weightL = gaussian(i, sigma);
            float weightH = gaussian(i + 1.0, sigma);
            float weight = weightL + weightH;
            vec2 offset = ${if (vertical) "vec2(0.0, i + weightH / weight)" else "vec2(i + weightH / weight, 0.0)"};

            vec2 newCoord = coord - offset;
            if (newCoord.x >= crop[0] && newCoord.y >= crop[1]) {
              result += weight * sampleContent(newCoord, repeatsEdge);
              weightSum += weight;
            }

            newCoord = coord + offset;
            if (newCoord.x <= crop[2] && newCoord.y <= crop[3]) {
              result += weight * sampleContent(newCoord, repeatsEdge);
              weightSum += weight;
            }
          } else { break; }
        }

        if (r < maxRadius && mod(r, 2.0) == 1.0) {
          float weight = gaussian(r, sigma);
          vec2 offset = ${if (vertical) "vec2(0.0, r)" else "vec2(r, 0.0)"};

          vec2 newCoord = coord - offset;
          if (newCoord.x >= crop[0] && newCoord.y >= crop[1]) {
            result += weight * sampleContent(newCoord, repeatsEdge);
            weightSum += weight;
          }

          newCoord = coord + offset;
          if (newCoord.x <= crop[2] && newCoord.y <= crop[3]) {
            result += weight * sampleContent(newCoord, repeatsEdge);
            weightSum += weight;
          }
        }

        return result / weightSum;
      }

      vec4 main(vec2 coord) {
        vec2 maskCoord = max(coord - maskOrigin, vec2(0.0, 0.0));
        float intensity = mask.eval(maskCoord).a;
        return blur(coord, mix(0.0, blurRadius, intensity));
      }
    """

    val width = 32
    val height = 24
    val imageInfo = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)

    RuntimeEffect.makeForShader("half4 main(float2 p) { return half4(fract(p.x / 8.0), fract(p.y / 8.0), 0.5, 1.0); }").use { contentEffect ->
      RuntimeEffect.makeForShader("half4 main(float2 p) { return half4(clamp(p.y / 24.0, 0.0, 1.0)); }").use { maskEffect ->
        RuntimeShaderBuilder(contentEffect).makeShader().use { content ->
          RuntimeShaderBuilder(maskEffect).makeShader().use { mask ->
            for (vertical in listOf(false, true)) {
              for (radius in listOf(0f, 1f, 2f, 3f, 24f, 25f, 149f, 150f, 151f)) {
                fun renderPixels(sksl: String): ByteArray {
                  RuntimeEffect.makeForShader(sksl).use { effect ->
                    val builder = RuntimeShaderBuilder(effect)
                    builder.uniform("blurRadius", radius)
                    builder.uniform("crop", 2.25f, 3.25f, 29.75f, 20.75f)
                    builder.uniform("maskOrigin", 0f, 0f)
                    builder.uniform("edgeRepeat", 1f)
                    builder.child("content", content)
                    builder.child("mask", mask)
                    builder.makeShader().use { shader ->
                      Surface.makeRaster(imageInfo).use { surface ->
                        Paint().use { paint ->
                          paint.shader = shader
                          surface.canvas.drawRect(Rect.makeWH(width.toFloat(), height.toFloat()), paint)
                        }
                        Bitmap().use { bitmap ->
                          bitmap.allocPixels(imageInfo)
                          surface.readPixels(bitmap, 0, 0)
                          return bitmap.readPixels(imageInfo, width * 4, 0, 0)!!
                        }
                      }
                    }
                  }
                }

                val actual = renderPixels(makeProgressiveBlurSksl(vertical = vertical, avoidLoopBreak = false))
                val expected = renderPixels(closedFormProgressiveBlurSksl(vertical = vertical))
                var maxChannelDiff = 0
                for (index in actual.indices) {
                  val diff = abs((actual[index].toInt() and 0xFF) - (expected[index].toInt() and 0xFF))
                  if (diff > maxChannelDiff) {
                    maxChannelDiff = diff
                  }
                }
                assertThat(maxChannelDiff, "vertical=$vertical radius=$radius").isLessThanOrEqualTo(1)
              }
            }
          }
        }
      }
    }
  }
}
