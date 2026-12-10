// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0


import dev.chrisbanes.gradle.addDefaultHazeTargets
import dev.chrisbanes.gradle.checkPublishedDependencies
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest

plugins {
  id("dev.chrisbanes.android.library")
  id("dev.chrisbanes.kotlin.multiplatform")
  id("dev.chrisbanes.compose")
  id("org.jetbrains.dokka")
  id("com.vanniktech.maven.publish")
  id("dev.chrisbanes.metalava")
}

checkPublishedDependencies()

kotlin {
  android {
    namespace = "dev.chrisbanes.haze.materials"

    withHostTest {}
  }

  addDefaultHazeTargets(project)
  explicitApi()

  sourceSets {
    commonMain {
      dependencies {
        api(projects.hazeBlur)
        implementation(libs.compose.material3)
        implementation(projects.hazeUtils)
      }
    }

    commonTest {
      dependencies {
        implementation(kotlin("test"))
        implementation(libs.assertk)
      }
    }

    jvmTest {
      dependencies {
        implementation(libs.compose.ui.test)
        implementation(compose.desktop.currentOs)
      }
    }
  }
}

tasks.withType<KotlinJsTest>().configureEach {
  if (name == "jsBrowserTest" || name == "wasmJsBrowserTest") {
    enabled = true
    useKarma { useChromeHeadless() }
  }
}
