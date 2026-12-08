// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isNull
import dev.chrisbanes.haze.test.testGraphicsContext
import kotlin.test.Test

class GlassLayersTest {
  @Test
  fun releaseLayer_withoutContext_releasesThroughAcquiringContext() {
    val acquiring = testGraphicsContext()
    val layers = GlassLayers()
    val source = layers.ensureSource(acquiring)
    val rim = layers.ensureRim(acquiring)

    layers.releaseRim(null)
    layers.release(null)

    assertThat(acquiring.releasedLayers).containsExactly(rim, source)
    assertThat(layers.source).isNull()
    assertThat(layers.rim).isNull()
    // A second release finds nothing left to release.
    layers.release(null)
    assertThat(acquiring.releasedLayers).containsExactly(rim, source)
  }

  @Test
  fun release_usesAcquiringContextEvenWhenAnotherContextIsPassed() {
    val acquiring = testGraphicsContext()
    val other = testGraphicsContext()
    val layers = GlassLayers()
    val optical = layers.ensureOptical(acquiring)
    val lighting = layers.ensureRim(acquiring)

    layers.release(other)

    assertThat(acquiring.releasedLayers).containsExactly(optical, lighting)
    assertThat(other.releasedLayers).isEmpty()
  }

  @Test
  fun release_fallsBackToPassedContextForALayerAssignedDirectly() {
    val context = testGraphicsContext()
    val layers = GlassLayers()
    val layer = context.createGraphicsLayer()
    layers.rim = layer

    layers.release(context)

    assertThat(context.releasedLayers).containsExactly(layer)
  }

  @Test
  fun release_afterTheSameLayerIsAssignedBack_stillReleasesThroughAcquiringContext() {
    val acquiring = testGraphicsContext()
    val layers = GlassLayers()
    val source = layers.ensureSource(acquiring)

    // A recording that reuses the live layer assigns the same instance back.
    layers.source = layers.source
    layers.release(null)

    assertThat(acquiring.releasedLayers).containsExactly(source)
  }

  @Test
  fun adoptSource_recordsTheCreatorOfANewLayerAndKeepsItForTheSameLayer() {
    val creator = testGraphicsContext()
    val layers = GlassLayers()
    val source = creator.createGraphicsLayer()

    layers.adoptSource(source, creator)
    layers.adoptSource(source, testGraphicsContext())
    layers.release(null)

    assertThat(creator.releasedLayers).containsExactly(source)
  }

  @Test
  fun groupAlphaRelease_withoutContext_releasesThroughAcquiringContext() {
    val acquiring = testGraphicsContext()
    val groupAlpha = RetainedGlassGroupAlphaLayer()
    groupAlpha.prepare(required = true, graphicsContext = acquiring)
    val layer = checkNotNull(groupAlpha.layer)

    groupAlpha.release(null)

    assertThat(acquiring.releasedLayers).containsExactly(layer)
    assertThat(groupAlpha.layer).isNull()
  }
}
