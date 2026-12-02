// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

import assertk.assertThat
import assertk.assertions.isEqualTo
import java.security.MessageDigest
import kotlin.test.Test

/**
 * Pins the circular shader sources, which must stay identical to those before continuous corners,
 * apart from the rim sources, which gained the rim highlight and edge outline afterwards, the
 * fused and optical sources, which skip the flat interior lighting gradient (#1766), and the
 * merged sources, whose field skips far members (#1766) and takes its exact gradient once per
 * fragment. The fused
 * and optical sources were re-recorded when their Fresnel term clamped its dot product (#1916).
 * Pixel and profile regressions cover their rendering behavior.
 */
class GlassShadersGoldenTest {
  @Test
  fun singleSurfaceSources_matchRecordedDigests() {
    val sources = mapOf(
      "fused" to GlassShaders.buildFused(continuous = false),
      "fused-no-detail" to GlassShaders.buildFused(sharpDetail = false, continuous = false),
      "fused-interaction" to GlassShaders.buildFused(interactionOptics = true, continuous = false),
      "fused-interaction-no-detail" to GlassShaders.buildFused(interactionOptics = true, sharpDetail = false, continuous = false),
      "optical" to GlassShaders.buildOptical(continuous = false),
      "optical-interactive" to GlassShaders.buildOptical(interactive = true, continuous = false),
      "detail" to GlassShaders.buildRefractionDetail(continuous = false),
      "detail-coverage" to GlassShaders.buildRefractionDetail(coverageOnly = true, continuous = false),
      "detail-interactive" to GlassShaders.buildRefractionDetail(interactive = true, continuous = false),
      "detail-interactive-coverage" to GlassShaders.buildRefractionDetail(interactive = true, coverageOnly = true, continuous = false),
      "rim" to GlassShaders.buildRim(continuous = false),
    )
    assertThat(sources.mapValues { (_, source) -> source.sha256() }).isEqualTo(RECORDED)
  }

  @Test
  fun additionalSources_matchRecordedDigests() {
    val sources = mapOf(
      "fused-merged" to GlassShaders.buildFused(merged = true, continuous = false),
      "fused-merged-no-detail" to GlassShaders.buildFused(sharpDetail = false, merged = true, continuous = false),
      "optical-merged" to GlassShaders.buildOptical(merged = true, continuous = false),
      "detail-merged" to GlassShaders.buildRefractionDetail(merged = true, continuous = false),
      "detail-merged-coverage" to GlassShaders.buildRefractionDetail(coverageOnly = true, merged = true, continuous = false),
      "rim-merged" to GlassShaders.buildRim(merged = true, continuous = false),
      "lighting" to GlassShaders.buildInteractionLighting(continuous = false),
      "lighting-merged" to GlassShaders.buildInteractionLighting(merged = true, continuous = false),
      "merged-background" to GlassShaders.buildMergedBackground(continuous = false),
    )
    assertThat(sources.mapValues { (_, source) -> source.sha256() }).isEqualTo(ADDITIONAL_RECORDED)
  }

  @Test
  fun disjointContinuousSources_matchPreOverlapDigests() {
    val sources = mapOf(
      "fused" to GlassShaders.buildFused(continuous = true),
      "fused-merged" to GlassShaders.buildFused(merged = true, continuous = true),
      "fused-merged-circular-optics" to GlassShaders.buildFusedWithCircularOptics(merged = true),
      "optical-merged" to GlassShaders.buildOptical(merged = true, continuous = true),
      "rim-merged" to GlassShaders.buildRim(merged = true, continuous = true),
      "merged-background" to GlassShaders.buildMergedBackground(continuous = true),
    )
    // Recorded from cac1ddea5, before overlapping corners changed the continuous programs. The fused
    // and optical sources were re-recorded when their Fresnel term clamped its dot product (#1916).
    // The circular-optics source, built from the circular one, was re-recorded when circular fields
    // took their exact gradient, and again when refraction and lighting shared it.
    assertThat(sources.mapValues { (_, source) -> source.sha256() }).isEqualTo(
      mapOf(
        "fused" to "a9776aa7fd021d3f757b274a9cdf0def06293fe512c499438b0cb44e2ab43587",
        "fused-merged" to "d043ed0113c0e841fed1ada342ed6b31debe19f4eb1a5f7411ec2bf6c6c56cac",
        "fused-merged-circular-optics" to "732cecdb95e08e42d71e093475e1de661ffae8a319bff2ba086897ca0e8056aa",
        "optical-merged" to "47c93aaeda450cc805a1b1bffde02628e103417daccdcb54d4fd964e425b01be",
        "rim-merged" to "161776dffe3e59b03af307991f4e6c88e15ab1f79860cb0b0738ea2422bff25e",
        "merged-background" to "2e0d41190f67ca6edfdcae389fd0a591f4c7ae487d03c9eb3aa1bb9b1096083d",
      ),
    )
  }

  private fun String.sha256(): String = MessageDigest.getInstance("SHA-256")
    .digest(encodeToByteArray())
    .joinToString("") { "%02x".format(it) }

  private companion object {
    // Recorded from the circular sources of main, before continuous corners were added. The rim
    // sources were re-recorded when the rim highlight and edge outline were added, the fused and
    // optical sources when the flat interior lighting gradient was skipped (#1766), and the merged
    // sources when the field began to skip far members (#1766). The rim sources were re-recorded
    // when they gained node-bound edge coverage (#1798), and the standalone rim was re-recorded
    // when its straight outlines gained centered outer-edge coverage. Both rim sources were
    // re-recorded when the outline gained topAndBottomStrength (#1755). The fused and optical sources
    // were re-recorded when their Fresnel term clamped its dot product (#1916). The merged sources
    // were re-recorded when circular fields took their exact gradient instead of central differences,
    // and again when refraction and lighting shared it.
    val ADDITIONAL_RECORDED = mapOf(
      "fused-merged" to "c2a43531813234f3235ae4bb0912db503699e259ee415c6a154df1084d41e50f",
      "fused-merged-no-detail" to "664fc0a4eca36a0f568c0dab25179b32ea3a5136966a9308543908106b933e4a",
      "optical-merged" to "76cd2d25417f926632f54f6f1987e7dadd536ca600d73f3e2ed0574c819c1949",
      "detail-merged" to "24357150a5a474ea299b88cdb9f211ada054060a013a670c2e36bcc9a9832199",
      "detail-merged-coverage" to "983d0f3facc7e0422dbfa7b24b615007da473884753508f9361534e6eeb15fa4",
      "rim-merged" to "2c4a21d595329f64f44e50f620cd4f4a1ba35650224de8f3bf6aecb0417b8318",
      "lighting" to "d956b1c8f406d634b73f8d3db694422582afe99427ae71a354073dcb06e53e24",
      "lighting-merged" to "fb4070698512ad824e538a4b657eb5661e58e853f959f10ee397d83e5e8a06ec",
      "merged-background" to "b55ffc3933f7106cf7cdcc47a50cfd41dc07d2c86e207baa979b0e28255d8ee5",
    )

    val RECORDED = mapOf(
      "fused" to "cc7345e430be7c14027d8568c6f4efb3571c036490901a993f7911df16044da8",
      "fused-no-detail" to "ea3dbbdc883a302013f8e8a607c017c93903ee18e5fd40a59e78f8879f911431",
      "fused-interaction" to "f61dc1327ec7c7d67c3a502b09778b8c51f538a0e05109127138a4675401f6f9",
      "fused-interaction-no-detail" to "914fd95338c6cc12a1f37908e8a5fcd263d9d6502a52080cdb5ebe53d244d0a5",
      "optical" to "4c821b24b92176adbd4f28013815809eaa26b4807b57042b6d0734718e2810d0",
      "optical-interactive" to "ae55d635792f7f8463f05d5631e22cb7d515552382992fce03f1d1f733c30507",
      "detail" to "c608bf4734727c99432fb016ad5be44c23099060d2e50748d73d78faadcca091",
      "detail-coverage" to "4d835b4c6039dff868a024c3bccc9edb4ac28135830b757dac690e942b1fb950",
      "detail-interactive" to "16052b1e27e9494c1d7c3596074682e5f16cc4a1fc743151e804d8dedebd4972",
      "detail-interactive-coverage" to "03d2bde609e92cf53438759b90a99ecfa4597df91610be182e81c7a77d0b9d35",
      "rim" to "758691b6ead4918e9c7b5fb24f483aadff0e9c73dfa2d5a5a18804adcfbbe623",
    )
  }
}
