// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.gradle

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isTrue
import java.io.File
import org.jetbrains.kotlin.CoreEnvironmentDeprecation
import org.jetbrains.kotlin.cli.extensionsStorage
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RepositoryConventionsTest {
  private val root = File(".").canonicalFile.also {
    assertThat(
      it.resolve("settings.gradle.kts").isFile && it.resolve("CHANGELOG.md").isFile,
      "Haze repository root at $it (expected settings.gradle.kts and CHANGELOG.md)",
    ).isTrue()
  }
  private val disposable = Disposer.newDisposable()

  @OptIn(CoreEnvironmentDeprecation::class, CompilerConfiguration.Internals::class, ExperimentalCompilerApi::class)
  private val psiFactory by lazy {
    val environment = KotlinCoreEnvironment.createForProduction(
      disposable,
      CompilerConfiguration().apply { extensionsStorage = CompilerPluginRegistrar.ExtensionStorage() },
      EnvironmentConfigFiles.JVM_CONFIG_FILES,
    )
    KtPsiFactory(environment.project, markGenerated = false)
  }
  private val files by lazy {
    root.walkTopDown().onEnter { dir ->
      !dir.name.startsWith('.') && dir.name !in setOf("build", "node_modules")
    }.filter { it.isFile }.toList()
  }
  private val kotlinSources by lazy {
    val sourcePath = Regex("""^(.+)/src/([^/]+)/kotlin/.+\.kt$""")
    files.mapNotNull { file ->
      val path = file.relativeTo(root).invariantSeparatorsPath
      val (_, module, sourceSet) = sourcePath.matchEntire(path)?.groupValues ?: return@mapNotNull null
      KotlinSource(path, module, sourceSet, psiFactory.createFile(file.name, file.readText()))
    }
  }
  private val librarySources by lazy {
    val libraries = root.listFiles().orEmpty().filter { dir ->
      dir.resolve("build.gradle.kts").let { it.isFile && "id(\"dev.chrisbanes.metalava\")" in it.readText() }
    }.map { it.name }.toSet()
    kotlinSources.filter { it.module in libraries && it.sourceSet.endsWith("Main", ignoreCase = true) }
  }
  private val testSources by lazy { kotlinSources.filter { it.sourceSet.endsWith("Test", ignoreCase = true) } }

  @AfterAll
  fun disposeParser() = Disposer.dispose(disposable)

  @Test
  fun publicEnumsAndSealedTypes_documentFutureAdditions() = checkSources(librarySources, KtFile::missingElseBranchNotes)

  @Test
  fun publicPokoValueTypes_declareExplicitCopy() = checkSources(librarySources) { it.missingPokoCopies() }

  @Test
  fun tests_useSemanticAssertKAssertions() = checkSources(testSources, KtFile::bannedAssertions)

  @Test
  fun publicLibraryDeclarations_useHazePackages() = checkSources(librarySources, KtFile::invalidPublicPackage)

  @Test
  fun effectRuntimes_areStable() = checkSources(librarySources, KtFile::unstableEffectRuntimes)

  @Test
  fun robolectricConfigs_useProvisionedSdks() {
    val constants = kotlinSources.groupBy(KotlinSource::module).mapValues { (_, sources) ->
      sources.flatMap { it.psi.integerConstants().entries }.associate { it.key to it.value }
    }
    val annotationViolations = testSources.flatMap { source ->
      source.psi.robolectricSdkViolations(constants.getValue(source.module)).map { "${source.path}:$it" }
    }
    val propertyViolations = files.filter { it.name == "robolectric.properties" && "/src/" in it.invariantSeparatorsPath }
      .flatMap { file ->
        robolectricPropertiesViolations(file.readText()).map { "${file.relativeTo(root)}: $it" }
      }
    assertThat(annotationViolations + propertyViolations).isEmpty()
  }

  @Test
  fun changelog_linksIssueAndPullRequestNumbers() {
    assertThat(bareChangelogReferences(root.resolve("CHANGELOG.md").readText()), "CHANGELOG.md").isEmpty()
  }

  @Test
  fun elseBranchNotes_requireBothPartsOnPublicEnumAndSealedTypes() {
    val file = kotlin(
      """
      /** Future minor releases may add entries. Keep an `else` branch when you match exhaustively with `when`. */
      enum class Documented { FIRST }
      private class Hidden { sealed interface NoPublicApi }
      /** Keep an `else` branch when you match exhaustively with `when`. */
      enum class UndocumentedEnum { FIRST }
      /** Future minor releases may add subtypes. */
      public sealed interface UndocumentedSealed
      """,
    )
    assertThat(file.missingElseBranchNotes().map { it.substringBefore(':') })
      .containsExactly("UndocumentedEnum", "UndocumentedSealed")
  }

  @Test
  fun pokoCopies_requireAPublicMemberAndHonorNamedExceptions() {
    val file = kotlin(
      """
      package dev.chrisbanes.haze
      @Poko class Copyable { fun copy() = Copyable() }
      @Poko internal class InternalType
      @Poko class NonCopyable
      @Poko class Enclosing {
        private fun copy() = Enclosing()
        class Nested { fun copy() = Nested() }
      }
      fun Enclosing.copy() = Enclosing()
      """,
    )
    val allowlist = setOf("dev.chrisbanes.haze.NonCopyable")
    assertThat(file.missingPokoCopies(allowlist))
      .containsExactly("dev.chrisbanes.haze.Enclosing must declare an explicit public copy function")
  }

  @Test
  fun bannedAssertions_findImportsQualifiedCallsAndLiteralEquality() {
    val file = kotlin(
      """
      import kotlin.test.Test
      import kotlin.test.assertEquals as equals
      import org.junit.Assert.*
      import com.google.common.truth.Truth.assertThat
      import assertk.assertions.isEqualTo
      import assertk.assertions.isEqualTo as isSameValue

      fun check() {
        kotlin.test.assertNotNull(1)
        assertThat(value).isEqualTo(
          (true),
        )
        assertThat(value).isSameValue(false)
        assertThat(value).isEqualTo(expected = null)
        assertThat(value).isEqualTo(1)
        assertThat(value).isNull()
        // assertThat(value).isEqualTo(false)
        val example = "assertThat(value).isEqualTo(null)"
      }
      """,
    )
    assertThat(file.bannedAssertions().map { it.substringBefore(':') })
      .containsExactly("2", "3", "4", "9", "10", "13", "14")
    assertThat(kotlin("fun check() { value.isEqualTo(null) }").bannedAssertions()).isEmpty()
  }

  @Test
  fun bannedAssertions_rejectJUnitJupiterAndJUnit3Assertions() {
    val file = kotlin(
      """
      import org.junit.jupiter.api.Test
      import org.junit.jupiter.api.Assertions.assertTrue
      import org.junit.jupiter.api.assertThrows
      import junit.framework.Assert.*

      fun check() {
        org.junit.jupiter.api.Assertions.assertFalse(false)
        junit.framework.Assert.assertEquals(1, 1)
      }
      """,
    )
    assertThat(file.bannedAssertions().map { it.substringBefore(':') }.distinct())
      .containsExactly("2", "3", "4", "7", "8")
  }

  @Test
  fun publicPackages_rejectPrefixLookalikesAndAllowPrivateFiles() {
    assertThat(kotlin("package dev.chrisbanes.haze.blur\nfun effect() {}").invalidPublicPackage()).isEmpty()
    assertThat(kotlin("package private.helpers\ninternal class Helper").invalidPublicPackage()).isEmpty()
    assertThat(kotlin("package dev.chrisbanes.hazelnut\nfun effect() {}").invalidPublicPackage())
      .containsExactly("public declarations in 'dev.chrisbanes.hazelnut' must be in dev.chrisbanes.haze or a subpackage")
  }

  @Test
  fun runtimeStability_checksRendererImplementationsIncludingInternalClasses() {
    val file = kotlin(
      """
      import androidx.compose.runtime.Stable as ComposeStable
      import dev.chrisbanes.haze.HazeEffectRenderer as Renderer
      @ComposeStable internal class StableRenderer : Renderer<Unit>
      internal class UnstableRenderer : Renderer<Unit>
      internal class Delegate
      """,
    )
    assertThat(file.unstableEffectRuntimes()).containsExactly(
      "UnstableRenderer: effect runtimes implementing HazeEffectRenderer must be annotated @Stable",
    )
  }

  @Test
  fun robolectricSdks_validateLiteralsAndNamedConstantsInAnnotationsAndProperties() {
    val file = kotlin(
      """
      package examples
      import org.robolectric.annotation.Config as RobotConfig
      @RobotConfig(sdk = [31, SUPPORTED])
      class Supported
      @org.robolectric.annotation.Config(
        sdk = [31, UNSUPPORTED],
      )
      class Unsupported
      """,
    )
    val constants = kotlin("package examples\nconst val SUPPORTED = 35\nconst val UNSUPPORTED = 99").integerConstants()
    assertThat(file.robolectricSdkViolations(constants))
      .containsExactly("6: Robolectric SDK 99 is missing from Versions.ROBOLECTRIC_SDKS")
    assertThat(robolectricPropertiesViolations("# sdk=99\nsdk = 31, 35")).isEmpty()
    assertThat(robolectricPropertiesViolations("sdk=31,99"))
      .containsExactly("Robolectric SDK 99 is missing from Versions.ROBOLECTRIC_SDKS")
  }

  @Test
  fun changelogReferences_acceptInlineLinksAndRejectBareNumbers() {
    val source = """
      - Fix [#123](https://github.com/chrisbanes/haze/issues/123) and [PR #124](https://github.com/chrisbanes/haze/pull/124 "Fix").
      - Fix #125, [#126], and chrisbanes/haze#127.
    """.trimIndent()
    assertThat(bareChangelogReferences(source)).containsExactly(
      "2: link #125 explicitly",
      "2: link #126 explicitly",
      "2: link #127 explicitly",
    )
  }

  private fun kotlin(text: String): KtFile = psiFactory.createFile("Fixture.kt", text.trimIndent())

  private fun checkSources(sources: List<KotlinSource>, check: (KtFile) -> List<String>) {
    assertThat(sources.flatMap { source -> check(source.psi).map { "${source.path}: $it" } }).isEmpty()
  }

  private data class KotlinSource(val path: String, val module: String, val sourceSet: String, val psi: KtFile)
}
