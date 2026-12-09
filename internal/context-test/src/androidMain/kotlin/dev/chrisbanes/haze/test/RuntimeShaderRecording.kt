// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.test

import android.graphics.BitmapShader
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import assertk.assertThat
import assertk.assertions.isEmpty
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

class RuntimeShaderRecording(val source: String, private val uploads: ShaderUniformUploads) {
  fun assertParity(
    variant: String,
    source: String = this.source,
    compile: (String) -> AutoCloseable,
  ) {
    try {
      compile(source).close()
    } catch (e: RuntimeException) {
      throw AssertionError("Skiko could not compile $variant", e)
    }
    assertThat(uploads.diff(source), variant).isEmpty()
    assertThat(uploads.counts.filterValues { it > 1 }, "$variant repeated uploads").isEmpty()
  }
}

/** Captures Android's final shader uploads while the Kotlin renderer runs unchanged. */
@Implements(RuntimeShader::class, minSdk = 35, maxSdk = 35)
@Suppress("UNUSED_PARAMETER")
class RecordingRuntimeShader {
  private lateinit var source: String

  @Implementation
  @Suppress("ktlint:standard:function-naming")
  protected fun __constructor__(source: String) {
    this.source = source
  }

  // SDK 35 funnels all color, array, and fixed-arity uploads through these methods.
  @Implementation
  protected fun setUniform(name: String, values: FloatArray, color: Boolean) =
    record(name, if (color) "color" else "float[${values.size}]")

  @Implementation
  protected fun setFloatUniform(name: String, v1: Float, v2: Float, v3: Float, v4: Float, count: Int) =
    record(name, "float[$count]")

  @Implementation
  protected fun setIntUniform(name: String, v1: Int, v2: Int, v3: Int, v4: Int, count: Int) =
    record(name, "int[$count]")

  @Implementation
  protected fun setIntUniform(name: String, values: IntArray) = record(name, "int[${values.size}]")

  @Implementation
  protected fun setInputShader(name: String, shader: Shader) = record(name, "shader")

  @Implementation
  protected fun setInputBuffer(name: String, shader: BitmapShader) = record(name, "shader")

  private fun record(name: String, type: String) {
    pending.getOrPut(this, ::ShaderUniformUploads).record(name, type)
  }

  companion object {
    private val pending = mutableMapOf<RecordingRuntimeShader, ShaderUniformUploads>()
    private val effects = mutableListOf<RuntimeShaderRecording>()

    fun captureShader(create: () -> RuntimeShader): RuntimeShaderRecording = capture {
      take(create())
    }

    fun captureEffects(create: () -> Unit): List<RuntimeShaderRecording> = capture {
      create()
      effects.toList()
    }

    private fun <T> capture(block: () -> T): T = try {
      block()
    } finally {
      pending.clear()
      effects.clear()
    }

    private fun take(shader: RuntimeShader, inputName: String? = null): RuntimeShaderRecording {
      val shadow = Shadow.extract<RecordingRuntimeShader>(shader)
      val uploads = pending.remove(shadow) ?: ShaderUniformUploads()
      if (inputName != null) uploads.record(inputName, "shader")
      return RuntimeShaderRecording(shadow.source, uploads)
    }

    internal fun recordEffect(shader: RuntimeShader, inputName: String) {
      // Snapshot before SharedRuntimeShader unbinds its child inputs.
      effects += take(shader, inputName)
    }
  }
}

/** Captures the content binding supplied to RenderEffect outside the uniform setters. */
@Implements(RenderEffect::class, minSdk = 35, maxSdk = 35)
class RecordingRuntimeShaderRenderEffect {
  companion object {
    @JvmStatic
    @Implementation
    protected fun createRuntimeShaderEffect(shader: RuntimeShader, inputName: String): RenderEffect {
      RecordingRuntimeShader.recordEffect(shader, inputName)
      return RenderEffect.createOffsetEffect(0f, 0f)
    }
  }
}
