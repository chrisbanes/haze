// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0


import com.android.compose.screenshot.tasks.PreviewScreenshotValidationTask

plugins {
  id("dev.chrisbanes.android.application")
  id("dev.chrisbanes.kotlin.android")
  id("dev.chrisbanes.compose")
  alias(libs.plugins.compose.screenshot)
}

android {
  namespace = "dev.chrisbanes.haze.layoutlib"
  experimentalProperties["android.experimental.enableScreenshotTest"] = true
}

dependencies {
  implementation(projects.haze)
  implementation(projects.hazeBlur)
  implementation(projects.hazeGlass)
  implementation(libs.compose.foundation)
  add("screenshotTestImplementation", libs.androidx.compose.ui.tooling)
  add("screenshotTestImplementation", libs.compose.screenshot.validation)
}

tasks.withType<PreviewScreenshotValidationTask>().configureEach {
  // Allow small renderer differences without accepting a missing effect.
  testEngineInput.threshold.set(0.005f)
}
