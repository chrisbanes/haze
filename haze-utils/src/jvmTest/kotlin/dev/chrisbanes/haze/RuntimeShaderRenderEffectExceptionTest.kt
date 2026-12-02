// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.messageContains
import kotlin.test.Test

class RuntimeShaderRenderEffectExceptionTest {

  @Test
  fun createRuntimeEffect_withSyntaxError_throwsWithCompilerMessage() {
    assertFailure {
      createRuntimeEffect("half4 main(float2 p) {\n  return half4(undefinedHazeSymbol);\n}\n")
    }
      .isInstanceOf<RuntimeShaderRenderEffectException>()
      .also {
        it.messageContains("Unable to construct a runtime shader render effect: ")
        it.messageContains("undefinedHazeSymbol")
        it.messageContains("error: 2:")
      }
  }

  @Test
  fun runtimeShaderRenderEffectException_withoutCauseMessage_keepsBaseMessage() {
    assertThat(RuntimeShaderRenderEffectException(IllegalStateException()).message)
      .isEqualTo("Unable to construct a runtime shader render effect")
  }
}
