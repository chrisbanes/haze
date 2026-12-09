// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isGreaterThan
import assertk.assertions.isLessThan
import assertk.assertions.isLessThanOrEqualTo
import dev.chrisbanes.haze.glass.ChromaticAberrationMode
import dev.chrisbanes.haze.glass.ContinuousRoundedCornerShape
import dev.chrisbanes.haze.glass.GlassAccessibilitySettings
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.LocalGlassAccessibilitySettings
import dev.chrisbanes.haze.glass.OpticalSizeValue
import dev.chrisbanes.haze.glass.SurfaceProfile
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.test.ScreenshotTest
import dev.chrisbanes.haze.test.ScreenshotTheme
import dev.chrisbanes.haze.test.runScreenshotTest
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test

class GlassScreenshotTest : ScreenshotTest() {

  @BeforeTest
  fun before() {
    HazeLogger.enabled = true
  }

  @Test
  fun creditCard_noTint() = runScreenshotTest {
    val style = GlassStyle { tint(Color.Transparent) }

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style)
      }
    }
    captureRoot()
  }

  @Test
  fun creditCard_continuousCorners() = runScreenshotTest {
    val shape = ContinuousRoundedCornerShape(28.dp)
    val style = GlassStyle {
      tint(DefaultTint)
      shape(shape)
    }

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style, shape = shape)
      }
    }
    captureRoot()
  }

  @Test
  fun creditCard_multiple() = runScreenshotTest {
    val style = GlassStyle {
      tint(DefaultTint)
      optics(GlassOptics(refractionStrength = 0.45f))
    }
    var middleStyle by mutableStateOf(style)

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(
          style = style,
          styles = listOf(style, middleStyle, style),
          numberCards = 3,
        )
      }
    }
    // Stacked runtime shaders amplify Skia's platform-specific pixel variance.
    captureRoot(unmatchedPixelThreshold = 0.016f)
    val stacked = captureRootPixels().snapshot()

    middleStyle = style.then { alpha(0f) }
    waitForIdle()
    val middleRemoved = captureRootPixels().snapshot()

    // The middle card overlaps the back card in this strip immediately above the front card.
    val frontTop = stacked.frontCardTop()
    val overlap = IntRect(stacked.width / 3, frontTop - 32, stacked.width * 2 / 3, frontTop - 8)
    assertThat(stacked.crop(overlap).meanAbsoluteDifference(middleRemoved.crop(overlap)), "Middle card overlap")
      .isGreaterThan(1f / 255f)
  }

  @Test
  fun creditCard_style() = runScreenshotTest {
    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = VibrantStyle)
      }
    }
    captureRoot()
  }

  @Test
  fun creditCard_alpha() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        alpha(0.85f)
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style)
      }
    }

    captureRoot()
    val initialPixels = captureRootPixels().snapshot()

    style = style.then { alpha(0.45f) }
    waitForIdle()
    captureRoot("45")

    style = style.then { alpha(0.15f) }
    waitForIdle()
    val lowAlphaPixels = captureRootPixels().snapshot()
    captureRoot("15")

    assertThat(
      initialPixels.changedPixelRatio(lowAlphaPixels),
      "changing alpha affected pixel ratio",
    ).isGreaterThan(0.01f)
  }

  @Test
  fun creditCard_edgeSoftness() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        edgeSoftness(0.dp)
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style)
      }
    }

    captureRoot("sharp")
    val sharp = captureRootPixels().snapshot()

    style = style.then { edgeSoftness(18.dp) }
    waitForIdle()
    // Linux Skia needs this allowance for soft edges (https://github.com/chrisbanes/haze/pull/1149).
    captureRoot("soft", unmatchedPixelThreshold = 0.01f)
    val soft = captureRootPixels().snapshot()
    val top = soft.frontCardTop()
    val edge = IntRect(soft.width / 3, top, soft.width * 2 / 3, top + 16)
    assertThat(soft.crop(edge).meanAbsoluteDifference(sharp.crop(edge)), "Softened top edge")
      .isGreaterThan(0.02f)
  }

  private fun PixelSnapshot.frontCardTop(): Int {
    val cardHeight = width * GLASS_CREDIT_CARD_WIDTH_FRACTION / GLASS_CREDIT_CARD_ASPECT_RATIO
    return ((height - cardHeight) / 2).toInt()
  }

  @Test
  fun creditCard_darkEdge() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        specularIntensity(0f)
        edgeShadow(Color.Black.copy(alpha = 0.28f))
        edgeSoftness(12.dp)
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style)
      }
    }

    captureRoot("enabled")

    style = style.then { edgeShadow(Color.Transparent) }
    waitForIdle()
    captureRoot("disabled")
  }

  @Test
  fun creditCard_rimHighlight() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        specularIntensity(0f)
        edgeShadow(Color.Transparent)
        rimHighlight(0.9f, 3.dp, 0f)
      },
    )
    var density = 1f

    setContent {
      density = LocalDensity.current.density
      ScreenshotTheme {
        CreditCardGlassSample(style = style)
      }
    }

    val sides0 = captureRootPixels()
    captureRoot("sides0")
    assertThat(sides0.cardEdgeLuminance(top = true, density) - sides0.cardEdgeLuminance(top = false, density))
      .isGreaterThan(0.08f)

    style = style.then { rimHighlight(0.9f, 3.dp, 1f) }
    waitForIdle()
    val sides1 = captureRootPixels()
    captureRoot("sides1")
    assertThat(abs(sides1.cardEdgeLuminance(top = true, density) - sides1.cardEdgeLuminance(top = false, density)))
      .isLessThan(0.05f)
  }

  /** Luminance 1dp inside the top-centre or left-centre edge of [CreditCardGlassSample]'s card. */
  private fun PixelMap.cardEdgeLuminance(top: Boolean, density: Float): Float {
    val cardWidth = width * 0.7f
    val cardHeight = cardWidth * 9f / 16f
    val left = (width - cardWidth) / 2f
    val cardTop = (height - cardHeight) / 2f
    val inset = 1.5f * density
    val x = if (top) width / 2f else left + inset
    val y = if (top) cardTop + inset else height / 2f
    return this[x.toInt(), y.toInt()].luminance()
  }

  @Test
  fun creditCard_edgeOutline() = runScreenshotTest {
    var density = 1f
    setContent {
      density = LocalDensity.current.density
      ScreenshotTheme {
        // Unclipped, so the outline can draw outside the card's Glass shape.
        CreditCardGlassSample(
          style = GlassStyle {
            tint(DefaultTint)
            edgeOutline(Color.Black, 2.dp)
          },
          clip = false,
        )
      }
    }

    val pixels = captureRootPixels()
    captureRoot()
    // The card is centred, 70% of the root's width, at 16:9.
    val cardLeft = (pixels.width - pixels.width * 0.7f) / 2f
    val y = pixels.height / 2
    fun luminanceOutside(dp: Float) = pixels[(cardLeft - dp * density).toInt(), y].luminance()
    assertThat(luminanceOutside(1f)).isLessThan(luminanceOutside(6f) - 0.1f)
  }

  @Test
  fun creditCard_accessibilitySettings() = runScreenshotTest {
    var settings by mutableStateOf(GlassAccessibilitySettings())
    val style = GlassStyle {
      tint(DefaultTint)
      edgeShadow(Color.Transparent)
      edgeSoftness(0.dp)
      specularIntensity(0f)
    }

    setContent {
      ScreenshotTheme {
        CompositionLocalProvider(LocalGlassAccessibilitySettings provides settings) {
          CreditCardGlassSample(style = style)
        }
      }
    }

    captureRoot("default")

    settings = GlassAccessibilitySettings(reduceTransparency = true)
    waitForIdle()
    captureRoot("reduce_transparency")

    settings = GlassAccessibilitySettings(increaseContrast = true)
    waitForIdle()
    captureRoot("increase_contrast")

    settings = GlassAccessibilitySettings(showBorders = true)
    waitForIdle()
    captureRoot("show_borders")
  }

  @Test
  fun creditCard_refraction_depth() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        optics(GlassOptics(refractionStrength = 0.25f, depth = OpticalSizeValue.Fixed(0.15f)))
        specularIntensity(0.35f)
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style)
      }
    }

    captureRoot("low")

    style = style.then {
      optics(GlassOptics(refractionStrength = 0.6f, depth = OpticalSizeValue.Fixed(0.5f)))
      specularIntensity(0.7f)
    }
    waitForIdle()
    captureRoot("high")
  }

  @Test
  fun creditCard_blurRadius() = runScreenshotTest {
    val shape = RoundedCornerShape(28.dp)
    val style = GlassStyle {
      tint(Color.White.copy(alpha = 0.08f))
      optics(GlassOptics(refractionStrength = 0f, depth = OpticalSizeValue.Fixed(1f), blurRadius = OpticalSizeValue.Fixed(32.dp)))
      specularIntensity(0f)
      ambientResponse(0f)
      edgeSoftness(0.dp)
      this.shape(shape)
    }

    setContent {
      ScreenshotTheme {
        GlassBlurRadiusSample(
          style = style,
          shape = shape,
        )
      }
    }

    captureRoot()
  }

  @Test
  fun creditCard_blurRadiusCapIsStableWhenSourceRadiusMatchesAcrossDensities() = runScreenshotTest {
    // Android <33 uses the fallback delegate, which intentionally has no semantic blur.
    if (!isRuntimeShaderRenderEffectSupported()) return@runScreenshotTest

    val shape = RoundedCornerShape(0.dp)
    var style by mutableStateOf(
      GlassStyle {
        // Hold physical blur constant across densities without density-dependent edge bands.
        edgeOutline(Color.Transparent, 0.dp)
        rimHighlight(0f, 0.dp, 0f)
        tint(Color.White.copy(alpha = 0.08f))
        optics(
          GlassOptics(
            refractionStrength = 0f,
            depth = OpticalSizeValue.Fixed(1f),
            blurRadius = OpticalSizeValue.Fixed(0.dp),
          ),
        )
        specularIntensity(0f)
        ambientResponse(0f)
        edgeSoftness(0.dp)
        this.shape(shape)
      },
    )
    var density by mutableStateOf(Density(1f))

    setContent {
      CompositionLocalProvider(LocalDensity provides density) {
        ScreenshotTheme {
          GlassBlurRadiusSample(
            style = style,
            shape = shape,
            cardWidth = (520f / density.density).dp,
            cardHeight = (320f / density.density).dp,
            patternScale = 1f / density.density,
          )
        }
      }
    }

    val zeroBlurPixels = captureRootPixels().snapshot()

    style = style.then {
      optics(GlassOptics(refractionStrength = 0f, depth = OpticalSizeValue.Fixed(1f), blurRadius = OpticalSizeValue.Fixed(300.dp)))
    }
    waitForIdle()
    val densityOnePixels = captureSettledRootPixels().snapshot()

    assertThat(
      zeroBlurPixels.changedPixelRatio(densityOnePixels),
      "capped blur changed pixel ratio",
    ).isGreaterThan(0.01f)

    density = Density(3f)
    style = style.then {
      optics(GlassOptics(refractionStrength = 0f, depth = OpticalSizeValue.Fixed(1f), blurRadius = OpticalSizeValue.Fixed(100.dp)))
    }
    waitForIdle()
    val densityThreePixels = captureSettledRootPixels().snapshot()

    // Allow a narrow rasterization margin while staying well below the blur change above.
    assertThat(
      densityOnePixels.changedPixelRatio(densityThreePixels),
      "same above-cap source blur changed pixel ratio across densities",
    ).isLessThanOrEqualTo(0.0015f)
  }

  @Test
  fun creditCard_fallbackTintAndEdge() = runScreenshotTest {
    val shape = RoundedCornerShape(28.dp)
    val style = GlassStyle {
      tint(Color.White.copy(alpha = 0.18f))
      edgeSoftness(12.dp)
      specularIntensity(0.4f)
      ambientResponse(0.5f)
      this.shape(shape)
    }

    setContent {
      ScreenshotTheme {
        GlassBlurRadiusSample(
          style = style,
          shape = shape,
          clipShape = false,
        )
      }
    }

    captureRoot()
  }

  @Test
  fun creditCard_blurRadiusWithRefraction() = runScreenshotTest {
    val shape = RoundedCornerShape(28.dp)
    var style by mutableStateOf(
      GlassStyle {
        tint(Color.White.copy(alpha = 0.08f))
        optics(GlassOptics(refractionStrength = 0.85f, depth = OpticalSizeValue.Fixed(0.9f), blurRadius = OpticalSizeValue.Fixed(0.dp)))
        specularIntensity(0f)
        ambientResponse(0f)
        edgeSoftness(0.dp)
        this.shape(shape)
      },
    )

    setContent {
      ScreenshotTheme {
        GlassBlurRadiusSample(
          style = style,
          shape = shape,
        )
      }
    }

    captureRoot("zero")

    style = style.then {
      optics(GlassOptics(refractionStrength = 0.85f, depth = OpticalSizeValue.Fixed(0.9f), blurRadius = OpticalSizeValue.Fixed(32.dp)))
    }
    waitForIdle()
    captureRoot("strong")
  }

  @Test
  fun creditCard_lightPosition() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        lightPosition(Alignment.Center)
        specularIntensity(0.55f)
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style)
      }
    }

    captureRoot("center")

    style = style.then { lightPosition(exactLightAlignment(-120, -80)) }
    waitForIdle()
    captureRoot("topLeft")

    style = style.then { lightPosition(exactLightAlignment(140, 120)) }
    waitForIdle()
    captureRoot("bottomRight")
  }

  @Test
  fun creditCard_movedCaptureMatchesFreshReconstruction() = runScreenshotTest {
    // Android <33 uses the fallback delegate, which intentionally has no semantic refraction.
    if (!isRuntimeShaderRenderEffectSupported()) return@runScreenshotTest

    val shape = RoundedCornerShape(0.dp)
    var effectOffset by mutableStateOf(IntOffset.Zero)
    var effectGeneration by mutableIntStateOf(0)

    setContent {
      ScreenshotTheme {
        key(effectGeneration) {
          val style = remember {
            GlassStyle {
              tint(Color.Transparent)
              optics(
                GlassOptics(
                  refractionStrength = 0.6f,
                  depth = OpticalSizeValue.Fixed(0.5f),
                  blurRadius = OpticalSizeValue.Fixed(0.dp),
                ),
              )
              specularIntensity(0f)
              ambientResponse(0f)
              edgeSoftness(0.dp)
              this.shape(shape)
            }
          }
          GlassBlurRadiusSample(
            style = style,
            shape = shape,
            effectOffset = effectOffset,
            cardWidth = 320.dp,
            cardHeight = 240.dp,
          )
        }
      }
    }

    val initialPixels = captureRootPixels().snapshot()
    effectOffset = IntOffset(140, 80)
    waitForIdle()
    val movedPixels = captureRootPixels().snapshot()

    effectGeneration++
    waitForIdle()
    val reconstructedPixels = captureRootPixels().snapshot()

    assertThat(
      initialPixels.changedPixelRatio(movedPixels),
      "moving the effect changed captured pixels",
    ).isGreaterThan(0.01f)
    assertThat(
      movedPixels.meanAbsoluteDifference(reconstructedPixels),
      "moved retained capture matches fresh reconstruction",
    ).isLessThanOrEqualTo(0.001f)
  }

  @Test
  fun creditCard_conditional_enabled() = runScreenshotTest {
    val style = GlassStyle { tint(DefaultTint) }
    var enabled by mutableStateOf(true)

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style, enabled = enabled)
      }
    }

    captureRoot("enabled")

    enabled = false
    waitForIdle()
    captureRoot("disabled")

    enabled = true
    waitForIdle()
    captureRoot("re_enabled")
  }

  @Test
  fun creditCard_shape_refractionHeight() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        optics(GlassOptics(refractionHeightFraction = 0.32f, depth = OpticalSizeValue.Fixed(0.45f)))
        specularIntensity(0.6f)
        shape(RoundedCornerShape(24.dp))
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style, shape = RoundedCornerShape(24.dp))
      }
    }

    captureRoot("rounded")

    style = style.then {
      optics(GlassOptics(refractionHeightFraction = 0.18f, depth = OpticalSizeValue.Fixed(0.45f)))
    }
    waitForIdle()
    captureRoot("shallow")
  }

  @Test
  fun creditCard_chromaticAberration() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        optics(GlassOptics(refractionStrength = 0.8f, depth = OpticalSizeValue.Fixed(0.4f)))
        chromaticAberrationStrength(0.0f)
        edgeSoftness(14.dp)
        shape(RoundedCornerShape(20.dp))
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style, shape = RoundedCornerShape(20.dp))
      }
    }

    captureRoot("off")

    style = style.then { chromaticAberrationStrength(0.24f) }
    waitForIdle()
    captureRoot("on")
  }

  @Test
  fun creditCard_surfaceProfile() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        optics(GlassOptics(refractionHeightFraction = 0.28f, depth = OpticalSizeValue.Fixed(0.4f)))
        specularIntensity(0.5f)
        shape(RoundedCornerShape(24.dp))
        surfaceProfile(SurfaceProfile.Squircle)
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style, shape = RoundedCornerShape(24.dp))
      }
    }

    captureRoot("squircle")

    style = style.then { surfaceProfile(SurfaceProfile.Concave) }
    waitForIdle()
    captureRoot("concave")

    style = style.then { surfaceProfile(SurfaceProfile.Lip) }
    waitForIdle()
    captureRoot("lip")
  }

  @Test
  fun creditCard_chromaticAberrationMode() = runScreenshotTest {
    var style by mutableStateOf(
      GlassStyle {
        tint(DefaultTint)
        optics(GlassOptics(refractionStrength = 0.8f, depth = OpticalSizeValue.Fixed(0.45f)))
        chromaticAberrationStrength(0.3f)
        edgeSoftness(14.dp)
        shape(RoundedCornerShape(20.dp))
        chromaticAberrationMode(ChromaticAberrationMode.Simple)
      },
    )

    setContent {
      ScreenshotTheme {
        CreditCardGlassSample(style = style, shape = RoundedCornerShape(20.dp))
      }
    }

    captureRoot("simple")

    style = style.then { chromaticAberrationMode(ChromaticAberrationMode.Full) }
    waitForIdle()
    captureRoot("full")
  }

  companion object {
    val DefaultTint = Color.White.copy(alpha = 0.1f)

    val VibrantStyle = GlassStyle {
      tint(Color(0xFF3F8CFF).copy(alpha = 0.35f))
      optics(
        GlassOptics(
          refractionStrength = 0.55f,
          depth = OpticalSizeValue.Fixed(0.4f),
        ),
      )
      specularIntensity(0.75f)
      ambientResponse(0.8f)
      lightPosition(exactLightAlignment(64, -48))
      edgeSoftness(14.dp)
    }
  }
}

@Composable
internal fun GlassBlurRadiusSample(
  style: GlassStyle,
  shape: RoundedCornerShape,
  clipShape: Boolean = true,
  cardWidth: Dp = 520.dp,
  cardHeight: Dp = 320.dp,
  effectOffset: IntOffset = IntOffset.Zero,
  patternScale: Float = 1f,
) {
  val hazeState = remember { HazeState() }

  Box(Modifier.fillMaxSize()) {
    Canvas(
      modifier = Modifier
        .fillMaxSize()
        .hazeSource(state = hazeState, zIndex = 0f),
    ) {
      drawRect(Color(0xFF101820))

      val stripeWidth = 18.dp.toPx() * patternScale
      var x = 0f
      var stripeIndex = 0
      while (x < size.width) {
        drawRect(
          color = StripeColors[stripeIndex % StripeColors.size],
          topLeft = Offset(x, 0f),
          size = Size(stripeWidth, size.height),
        )
        x += stripeWidth
        stripeIndex++
      }

      val lineSpacing = 34.dp.toPx() * patternScale
      val strokeWidth = 5.dp.toPx() * patternScale
      var y = 0f
      while (y < size.height) {
        drawLine(
          color = GridLineColor,
          start = Offset(0f, y),
          end = Offset(size.width, y),
          strokeWidth = strokeWidth,
        )
        y += lineSpacing
      }
    }

    Box(
      modifier = Modifier
        .align(Alignment.Center)
        .offset { effectOffset }
        .size(width = cardWidth, height = cardHeight)
        .then(if (clipShape) Modifier.clip(shape) else Modifier)
        .hazeGlass(
          input = HazeInput.Sources(hazeState),
          style = style,
        ),
    )
  }
}

private val StripeColors = listOf(
  Color(0xFF061A40),
  Color(0xFFFFD166),
  Color(0xFF118AB2),
  Color(0xFFEF476F),
  Color(0xFF06D6A0),
  Color(0xFFFFFFFF),
)

private val GridLineColor = Color(0xFF111111).copy(alpha = 0.65f)
