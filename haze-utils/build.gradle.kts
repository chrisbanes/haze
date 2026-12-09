// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0


import dev.chrisbanes.gradle.addDefaultHazeTargets
import dev.chrisbanes.gradle.checkPublishedDependencies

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
    namespace = "dev.chrisbanes.haze.utils"

    withHostTest {}
  }

  addDefaultHazeTargets(project, withSkikoMain = true)
  explicitApi()

  sourceSets {
    commonMain {
      dependencies {
        api(libs.compose.ui)
      }
    }

    commonTest {
      dependencies {
        implementation(kotlin("test"))
        implementation(libs.assertk)
      }
    }

    androidMain {
      dependencies {
        implementation(libs.androidx.tracing)
      }
    }

    jvmTest {
      dependencies {
        implementation(compose.desktop.currentOs)
      }
    }

    named("androidHostTest") {
      dependencies {
        implementation(projects.internal.contextTest)
        implementation(libs.skiko.awt)
        // Bundle macOS and Linux natives without selecting an OS or architecture in the build.
        runtimeOnly(libs.skiko.awt.runtime.all)
      }
    }
  }
}

val checkSkikoVersion = tasks.register("checkSkikoVersion") {
  group = "verification"
  val pinnedVersion = libs.versions.skiko.get()
  val runtime = configurations.getByName("jvmTestRuntimeClasspath").incoming.resolutionResult
  doLast {
    val resolvedSkiko = runtime.allComponents.mapNotNull { it.moduleVersion }
      .singleOrNull { it.group == "org.jetbrains.skiko" && it.name == "skiko" }
      ?: error("Expected org.jetbrains.skiko:skiko on jvmTestRuntimeClasspath")
    check(pinnedVersion == resolvedSkiko.version) {
      "Skiko host-test pin is $pinnedVersion, but Compose resolves ${resolvedSkiko.version}. " +
        "Set versions.skiko in gradle/libs.versions.toml to ${resolvedSkiko.version}."
    }
  }
}

tasks.named("check") {
  dependsOn(checkSkikoVersion)
}
