// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0


import dev.chrisbanes.gradle.addDefaultHazeTargets

plugins {
  id("dev.chrisbanes.android.library")
  id("dev.chrisbanes.kotlin.multiplatform")
  id("dev.chrisbanes.compose")
}

kotlin {
  android {
    namespace = "dev.chrisbanes.haze.internal.context"
  }

  addDefaultHazeTargets(project)

  sourceSets {
    val javaMain = create("javaMain") {
      dependsOn(commonMain.get())
    }

    commonMain {
      dependencies {
        implementation(libs.compose.runtime)
        implementation(libs.compose.foundation)
        api(libs.compose.ui)
      }
    }

    androidMain {
      dependsOn(javaMain)
      dependencies {
        implementation(libs.androidx.test.ext.junit)
        implementation(libs.androidx.compose.ui.test.manifest)
        api(libs.robolectric)
        implementation(libs.assertk)
      }
    }

    jvmMain {
      dependsOn(javaMain)
    }
  }
}
