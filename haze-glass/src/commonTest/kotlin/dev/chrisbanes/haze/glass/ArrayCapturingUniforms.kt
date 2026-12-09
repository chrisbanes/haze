// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import dev.chrisbanes.haze.RuntimeShaderUniformProvider

/** Records upload names and types, retaining array values by reference in [arrays]. */
internal class ArrayCapturingUniforms : RuntimeShaderUniformProvider {
  val arrays = mutableMapOf<String, FloatArray>()
  val uploads = mutableMapOf<String, MutableSet<String>>()
  val uploadCounts = mutableMapOf<String, Int>()

  private fun record(name: String, type: String) {
    uploads.getOrPut(name) { mutableSetOf() }.add(type)
    uploadCounts[name] = uploadCounts.getOrElse(name) { 0 } + 1
  }

  override fun setColorUniform(name: String, color: Color) = record(name, "color")

  override fun setFloatUniform(name: String, value: Float) = record(name, "float[1]")

  override fun setFloatUniform(name: String, value1: Float, value2: Float) = record(name, "float[2]")

  override fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float, value4: Float) = record(name, "float[4]")

  override fun setFloatUniform(name: String, values: FloatArray) {
    arrays[name] = values
    record(name, "float[${values.size}]")
  }

  override fun setIntUniform(name: String, value: Int) = record(name, "int[1]")

  override fun setChildShader(name: String, shader: Shader) = record(name, "shader")
}

/**
 * Asserts that [upload] sends the same merged-field arrays through [uniforms] for a four-member field
 * and then a two-member one.
 */
internal fun assertReusesMergedFieldArrays(uniforms: ArrayCapturingUniforms, upload: (GlassMergedField) -> Unit) {
  val uploads = listOf(4, 2).map { count ->
    uniforms.arrays.clear()
    upload(mergedField(*Array(count) { mergedMember(it * 20f, 0f, 10f, 10f, radius = 3f) }))
    uniforms.arrays.toMap()
  }
  assertThat(uploads[0].keys).contains("memberRects")
  assertThat(uploads[1].keys).isEqualTo(uploads[0].keys)
  for ((name, array) in uploads[0]) assertThat(uploads[1].getValue(name), name).isSameInstanceAs(array)
}
