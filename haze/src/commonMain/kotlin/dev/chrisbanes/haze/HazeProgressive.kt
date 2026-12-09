// Copyright 2024, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.util.lerp
import kotlin.jvm.JvmInline

/**
 * Parameters for applying a progressive visual effect.
 *
 * Future minor releases may add subtypes. Keep an `else` branch when you match exhaustively with `when`.
 */
@Immutable
public sealed interface HazeProgressive {

  /**
   * A linear gradient effect.
   *
   * You may wish to use the convenience builder functions provided in [horizontalGradient] and
   * [verticalGradient] for more common use cases.
   *
   * @param easing - The easing function to use when applying the effect. Defaults to a
   * [EaseIn] easing effect.
   * @param start - Starting position of the gradient. Defaults to [androidx.compose.ui.geometry.Offset.Zero] which
   * represents the top-left of the drawing area.
   * @param startIntensity - The intensity of the haze effect at the start, in the range `0f`..`1f`.
   * @param end - Ending position of the gradient. Defaults to
   * [androidx.compose.ui.geometry.Offset.Infinite] which represents the bottom-right of the drawing area.
   * @param endIntensity - The intensity of the haze effect at the end, in the range `0f`..`1f`
   * @throws IllegalArgumentException if [start] or [end] contains NaN or negative infinity.
   */
  public data class LinearGradient(
    public val easing: Easing = EaseIn,
    public val start: Offset = Offset.Zero,
    public val startIntensity: Float = 0f,
    public val end: Offset = Offset.Infinite,
    public val endIntensity: Float = 1f,
  ) : HazeProgressive {
    init {
      require(start.hasValidGradientCoordinates()) { "start must contain only finite or positive-infinite coordinates" }
      require(end.hasValidGradientCoordinates()) { "end must contain only finite or positive-infinite coordinates" }
      requireIntensity("startIntensity", startIntensity)
      requireIntensity("endIntensity", endIntensity)
    }
  }

  /**
   * A radial gradient effect.
   *
   * Platform support:
   * - Skia backed platforms (iOS, Desktop, etc): ✅
   * - Android SDK Level 33+: ✅
   * - Android SDK Level 31-32: Falls back to a mask
   * - Android SDK Level < 31: Falls back to a scrim
   *
   * @param easing - The easing function to use when applying the effect. Defaults to a
   * [EaseIn] easing effect.
   * @param center Center position of the radial gradient circle. If this is set to
   * [Offset.Unspecified] then the center of the drawing area is used as the center for
   * the radial gradient. [Float.POSITIVE_INFINITY] can be used for either [Offset.x] or
   * [Offset.y] to indicate the far right or far bottom of the drawing area respectively.
   * @param centerIntensity - The intensity of the haze effect at the [center], in the range `0f`..`1f`.
   * @param radius Positive radius for the radial gradient. Defaults to positive infinity to indicate
   * the largest radius that can fit within the bounds of the drawing area.
   * @param radiusIntensity - The intensity of the haze effect at the [radius], in the range `0f`..`1f`
   * @throws IllegalArgumentException if a specified [center] contains NaN or negative infinity,
   * or if [radius] is zero, negative, or NaN.
   */
  public class RadialGradient(
    public val easing: Easing = EaseIn,
    public val center: Offset = Offset.Unspecified,
    public val centerIntensity: Float = 1f,
    public val radius: Float = Float.POSITIVE_INFINITY,
    public val radiusIntensity: Float = 0f,
  ) : HazeProgressive {
    init {
      require(center == Offset.Unspecified || center.hasValidGradientCoordinates()) {
        "center must be unspecified or contain only finite or positive-infinite coordinates"
      }
      require(radius > 0f) { "radius must be positive" }
      requireIntensity("centerIntensity", centerIntensity)
      requireIntensity("radiusIntensity", radiusIntensity)
    }

    /** Compares this gradient's parameters for value equality. */
    override fun equals(other: Any?): Boolean {
      if (this === other) return true
      if (other !is RadialGradient) return false

      return easing == other.easing &&
        center == other.center &&
        centerIntensity.compareTo(other.centerIntensity) == 0 &&
        radius.compareTo(other.radius) == 0 &&
        radiusIntensity.compareTo(other.radiusIntensity) == 0
    }

    /** Returns a hash code derived from this gradient's parameters. */
    override fun hashCode(): Int {
      var result = easing.hashCode()
      result = 31 * result + center.hashCode()
      result = 31 * result + centerIntensity.hashCode()
      result = 31 * result + radius.hashCode()
      result = 31 * result + radiusIntensity.hashCode()
      return result
    }

    /** Returns a string representation of this gradient's parameters. */
    override fun toString(): String =
      "RadialGradient(easing=$easing, center=$center, centerIntensity=$centerIntensity, " +
        "radius=$radius, radiusIntensity=$radiusIntensity)"
  }

  /**
   * A progressive effect which is derived by using the provided [Brush] as an alpha mask.
   *
   * This allows custom effects driven from a brush. It could be using a bitmap shader, via
   * a [androidx.compose.ui.graphics.ShaderBrush] or something more complex. The RGB values from the brush's pixels will
   * be ignored, only the alpha values are used.
   *
   * @property brush Brush whose alpha channel controls the effect intensity.
   */
  @JvmInline
  public value class Brush(public val brush: androidx.compose.ui.graphics.Brush) : HazeProgressive

  /** Convenience factories for common progressive effects. */
  public companion object {
    /**
     * A vertical gradient effect.
     *
     * @param easing - The easing function to use when applying the effect. Defaults to a
     * [EaseIn] easing effect.
     * @param startY - Starting x position of the horizontal gradient. Defaults to 0 which
     * represents the top of the drawing area.
     * @param startIntensity - The intensity of the haze effect at the start, in the range `0f`..`1f`.
     * @param endY - Ending x position of the horizontal gradient. Defaults to
     * [Float.POSITIVE_INFINITY] which represents the bottom of the drawing area.
     * @param endIntensity - The intensity of the haze effect at the end, in the range `0f`..`1f`.
     */
    public fun verticalGradient(
      easing: Easing = EaseIn,
      startY: Float = 0f,
      startIntensity: Float = 0f,
      endY: Float = Float.POSITIVE_INFINITY,
      endIntensity: Float = 1f,
    ): LinearGradient = LinearGradient(
      easing = easing,
      start = Offset(0f, startY),
      startIntensity = startIntensity,
      end = Offset(0f, endY),
      endIntensity = endIntensity,
    )

    /**
     * A horizontal gradient effect.
     *
     * @param easing - The easing function to use when applying the effect. Defaults to a
     * [EaseIn] easing effect.
     * @param startX - Starting x position of the horizontal gradient. Defaults to 0 which
     * represents the left of the drawing area
     * @param startIntensity - The intensity of the haze effect at the start, in the range `0f`..`1f`
     * @param endX - Ending x position of the horizontal gradient. Defaults to
     * [Float.POSITIVE_INFINITY] which represents the right of the drawing area.
     * @param endIntensity - The intensity of the haze effect at the end, in the range `0f`..`1f`.
     */
    public fun horizontalGradient(
      easing: Easing = EaseIn,
      startX: Float = 0f,
      startIntensity: Float = 0f,
      endX: Float = Float.POSITIVE_INFINITY,
      endIntensity: Float = 1f,
    ): LinearGradient = LinearGradient(
      easing = easing,
      start = Offset(startX, 0f),
      startIntensity = startIntensity,
      end = Offset(endX, 0f),
      endIntensity = endIntensity,
    )

    /**
     * Helper function for building a [HazeProgressive.Brush] with a [androidx.compose.ui.graphics.Shader]. The block is
     * provided with the size of the content, allowing you to setup the shader as required.
     */
    public inline fun forShader(
      crossinline block: (Size) -> Shader,
    ): Brush = Brush(
      object : ShaderBrush() {
        override fun createShader(size: Size): Shader = block(size)
      },
    )
  }
}

/** Converts this progressive effect into an alpha-mask [Brush] with [numStops] samples. */
@InternalHazeApi
public fun HazeProgressive.asBrush(numStops: Int = 20): Brush = when (this) {
  is HazeProgressive.LinearGradient -> asBrush(numStops)
  is HazeProgressive.RadialGradient -> asBrush(numStops)
  is HazeProgressive.Brush -> brush
}

private fun HazeProgressive.LinearGradient.asBrush(numStops: Int = 20): Brush {
  requireValidNumStops(numStops)
  return Brush.linearGradient(
    colors = List(numStops) { i ->
      val x = i * 1f / (numStops - 1)
      Color.Magenta.copy(alpha = lerp(startIntensity, endIntensity, easing.transform(x)))
    },
    start = start,
    end = end,
  )
}

private fun HazeProgressive.RadialGradient.asBrush(numStops: Int = 20): Brush {
  requireValidNumStops(numStops)
  return Brush.radialGradient(
    colors = List(numStops) { i ->
      val x = i * 1f / (numStops - 1)
      Color.Magenta.copy(alpha = lerp(centerIntensity, radiusIntensity, easing.transform(x)))
    },
    center = center,
    radius = radius,
  )
}

private fun Offset.hasValidGradientCoordinates(): Boolean =
  this != Offset.Unspecified && x > Float.NEGATIVE_INFINITY && y > Float.NEGATIVE_INFINITY

private fun requireIntensity(property: String, value: Float) {
  require(value.isFinite() && value in 0f..1f) {
    "$property must be finite and in 0f..1f"
  }
}

private fun requireValidNumStops(numStops: Int) {
  require(numStops >= 2) { "numStops must be at least 2" }
}
