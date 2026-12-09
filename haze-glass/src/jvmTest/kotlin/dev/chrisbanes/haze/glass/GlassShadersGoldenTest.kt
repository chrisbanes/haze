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
 * fragment. The fused and optical sources were re-recorded when their Fresnel term clamped its dot
 * product (#1916). The merged sources were re-recorded when press transform denominators gained
 * a normal float floor (#2021).
 * Pixel and profile regressions cover their rendering behavior.
 *
 * To re-record after an intended source change, run
 * `./gradlew :haze-glass:jvmTest --tests '*GlassShadersGoldenTest*' -Phaze.recordShaderDigests=true --no-scan`,
 * then the same command without the property, and add the reason to this history.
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
    assertDigests("single", sources)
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
    assertDigests("additional", sources)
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
    assertDigests("continuous", sources)
  }

  private fun String.sha256(): String = MessageDigest.getInstance("SHA-256")
    .digest(encodeToByteArray())
    .joinToString("") { "%02x".format(it) }

  private fun assertDigests(group: String, sources: Map<String, String>) {
    val actual = sources.mapValues { (_, source) -> source.sha256() }
    if (RECORD) {
      record(group, actual)
    } else {
      assertThat(actual).isEqualTo(load().filterGroup(group))
    }
  }

  private fun Map<String, String>.filterGroup(group: String): Map<String, String> = entries
    .filter { it.key.startsWith("$group.") }
    .associate { it.key.removePrefix("$group.") to it.value }

  private companion object {
    val RECORD = System.getProperty("haze.recordShaderDigests") == "true"
    val LOCK = Any()

    // Digests live in glass-shader-digests.txt as `<group>.<key>=<sha256>` lines.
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
    fun load(): Map<String, String> {
      val url = checkNotNull(GlassShadersGoldenTest::class.java.getResource("/glass-shader-digests.txt")) {
        "glass-shader-digests.txt is missing from the test classpath"
      }
      return url.readText().lineSequence()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    fun record(group: String, actual: Map<String, String>) {
      val path = checkNotNull(System.getProperty("haze.shaderDigestsFile")) {
        "Record mode needs haze.shaderDigestsFile; run ./gradlew :haze-glass:jvmTest " +
          "--tests '*GlassShadersGoldenTest*' -Phaze.recordShaderDigests=true --no-scan"
      }
      synchronized(LOCK) {
        val file = java.io.File(path)
        val kept = file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
          .filterNot { it.startsWith("$group.") }
        val entries = (kept + actual.map { (k, v) -> "$group.$k=$v" }).sortedBy { it.substringBefore('=') }
        val header = file.readLines().takeWhile { it.startsWith("#") }
        file.writeText((header + entries).joinToString("\n", postfix = "\n"))
      }
    }
  }
}
