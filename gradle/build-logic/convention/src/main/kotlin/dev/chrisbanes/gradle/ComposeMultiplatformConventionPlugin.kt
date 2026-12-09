// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

class ComposeMultiplatformConventionPlugin : Plugin<Project> {
  override fun apply(target: Project) = with(target) {
    pluginManager.apply("org.jetbrains.compose")
    pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

    // Reports and metrics go to each module's build/compose-compiler/ directory.
    // shortcut: compilations share report filenames, split the output by compilation if auditing multiple targets at once.
    // Run one compilation per module, such as :haze:compileKotlinJvm.
    if (providers.gradleProperty("haze.composeCompilerReports").orNull == "true") {
      extensions.configure<ComposeCompilerGradlePluginExtension> {
        reportsDestination.set(layout.buildDirectory.dir("compose-compiler"))
        metricsDestination.set(layout.buildDirectory.dir("compose-compiler"))
      }

      // Kotlin tasks don't track these outputs, so up-to-date and cached compiles can skip report generation.
      tasks.withType<KotlinCompilationTask<*>>().configureEach {
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
      }
    }
  }
}
