// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze

import android.graphics.RenderEffect
import android.graphics.Shader
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import dev.chrisbanes.haze.test.ScreenshotTest
import dev.chrisbanes.haze.test.runScreenshotTest
import org.junit.Test
import org.robolectric.annotation.Config

@Config(sdk = [37])
class HazeConfiguredSurfaceBackdropAndroidTest : ScreenshotTest() {
  @Test
  fun nativeBackdrop_rejectedClusterKeepsCaptureFootprintAndRestoresMember() = runScreenshotTest {
    val measureWaitingFootprint = mutableStateOf(false)
    val owner = object : HazeEffectSurfaceOwner {
      override var surfaceCoordinates: LayoutCoordinates? = null
      override fun onSurfaceChanged(surface: HazeEffectSurface) = Unit
      override fun onSurfaceReleased(surface: HazeEffectSurface) = Unit
      override fun canComposeNativeSurfaces(bounds: Rect): Boolean = false
    }
    val input = HazeInput.Backdrop(HazeState())
    val effect = RenderEffect.createBlurEffect(4f, 4f, Shader.TileMode.CLAMP)
    val member = BackdropFactory(owner, effect)
    val configuredFactory = HazeEffectFactory {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererBackdrop<Unit> {
        override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit) = HazeEffectBackdrop(effect)
      }
    }
    var cluster: HazeConfiguredEffectSurface<Unit>? = null
    var initialFootprint: HazeSurfaceFootprint? = null
    var waitingFootprint: HazeSurfaceFootprint? = null
    val previousFlag = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      setContent {
        Box(
          Modifier.size(200.dp, 100.dp)
            .onGloballyPositioned { owner.surfaceCoordinates = it }
            .drawWithContent {
              drawContent()
              val waiting = measureWaitingFootprint.value
              val bounds = member.surface.boundsInOwner() ?: return@drawWithContent
              val configured = cluster ?: member.surface.createConfiguredSurface(
                configuredFactory, Unit, bounds, listOf(member.surface),
              ).also { cluster = it }
              if (waiting) {
                waitingFootprint = configured.surface.footprint(this)
              } else if (initialFootprint == null) {
                initialFootprint = configured.surface.footprint(this)
                if (initialFootprint?.nativeCapture != null) configured.surface.usePortableInput()
              }
            },
        ) {
          Box(Modifier.size(100.dp, 80.dp).hazeEffect(member, input, Unit))
        }
      }
      composeTestRule.runOnIdle {
        assertThat(initialFootprint?.nativeCapture).isNotNull()
        assertThat(member.surface.node.resolvedSourcesInput()).isEqualTo(input.fallback)
        measureWaitingFootprint.value = true
      }
      composeTestRule.runOnIdle { composeTestRule.activity.window.decorView.invalidate() }
      composeTestRule.runOnIdle {
        assertThat(waitingFootprint?.nativeCapture, "the waiting cluster still reports native capture")
          .isEqualTo(initialFootprint?.nativeCapture)
        checkNotNull(cluster).surface.useNativeInput()
        assertThat(member.surface.node.resolvedSourcesInput(), "the member returns to native").isNull()
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousFlag
      composeTestRule.runOnIdle { cluster?.dispose() }
    }
  }

  @Test
  fun nativeBackdrop_configuredClusterBudgetRejected_keepsNativeRenderer() = runScreenshotTest {
    var rejectedGroups = 0
    val frame = mutableIntStateOf(0)
    val owner = object : HazeEffectSurfaceOwner {
      override var surfaceCoordinates: LayoutCoordinates? = null
      override fun onSurfaceChanged(surface: HazeEffectSurface) = Unit
      override fun onSurfaceReleased(surface: HazeEffectSurface) = Unit
      override fun canComposeNativeSurfaces(bounds: Rect): Boolean {
        rejectedGroups++
        return false
      }
    }
    val input = HazeInput.Backdrop(HazeState())
    val effect = RenderEffect.createBlurEffect(4f, 4f, Shader.TileMode.CLAMP)
    val first = BackdropFactory(owner, effect)
    val sibling = BackdropFactory(owner, effect)
    val configuredFactory = HazeEffectFactory {
      object : HazeEffectRenderer<Unit>, HazeEffectRendererBackdrop<Unit> {
        override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit) = HazeEffectBackdrop(effect)
      }
    }
    var cluster: HazeConfiguredEffectSurface<Unit>? = null
    val previousBackdropEnabled = HazeFeatureFlags.isPlatformBackdropEnabled
    HazeFeatureFlags.isPlatformBackdropEnabled = true
    try {
      setContent {
        val children = rememberGraphicsLayer()
        Box(
          Modifier.size(200.dp, 100.dp)
            .onGloballyPositioned { owner.surfaceCoordinates = it }
            .drawWithContent {
              frame.intValue
              drawHazeEffectSurfaces(
                owner = owner,
                surfaces = {
                  val bounds = first.surface.boundsInOwner()
                  if (bounds == null) {
                    emptyList()
                  } else {
                    val configured = cluster ?: first.surface.createConfiguredSurface(
                      configuredFactory, Unit, bounds, listOf(first.surface),
                    ).also { cluster = it }
                    listOf(configured.surface, sibling.surface)
                  }
                },
                children = children,
              )
            },
        ) {
          Box(Modifier.size(100.dp, 80.dp).hazeEffect(first, input, Unit))
          Box(Modifier.offset(x = 60.dp).size(100.dp, 80.dp).hazeEffect(sibling, input, Unit))
        }
      }
      composeTestRule.runOnIdle { composeTestRule.activity.window.decorView.invalidate() }
      val renderer = composeTestRule.runOnIdle {
        assertThat(rejectedGroups).isGreaterThan(0)
        checkNotNull(cluster).nativeRendererIdentityForTest
      }
      assertThat(renderer, "a rejected cluster keeps its native renderer").isNotNull()
      repeat(3) {
        val previousRejections = composeTestRule.runOnIdle {
          frame.intValue++
          rejectedGroups
        }
        composeTestRule.runOnIdle { composeTestRule.activity.window.decorView.invalidate() }
        composeTestRule.runOnIdle {
          assertThat(rejectedGroups).isGreaterThan(previousRejections)
          assertThat(checkNotNull(cluster).nativeRendererIdentityForTest).isSameInstanceAs(renderer)
        }
      }
    } finally {
      HazeFeatureFlags.isPlatformBackdropEnabled = previousBackdropEnabled
      composeTestRule.runOnIdle { cluster?.dispose() }
    }
  }

  private class BackdropFactory(
    private val owner: HazeEffectSurfaceOwner,
    private val effect: RenderEffect,
  ) : HazeEffectFactory<Unit> {
    lateinit var surface: HazeEffectSurface
    override fun createRenderer(): HazeEffectRenderer<Unit> =
      object : HazeEffectRenderer<Unit>, HazeEffectRendererLifecycle<Unit>, HazeEffectRendererBackdrop<Unit> {
        override fun attach(scope: HazeEffectLifecycleScope) {
          surface = scope.surface
          surface.relocateTo(owner)
        }
        override fun HazeEffectDrawScope.draw(style: Unit) = drawInput()
        override fun HazeEffectRuntimeDrawScope.backdropEffect(style: Unit) = HazeEffectBackdrop(effect)
      }
  }
}
