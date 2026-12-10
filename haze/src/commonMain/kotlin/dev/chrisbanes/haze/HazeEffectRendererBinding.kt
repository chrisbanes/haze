// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalHazeApi::class, InternalHazeApi::class)

package dev.chrisbanes.haze

import androidx.compose.ui.geometry.Rect

/** Keeps a renderer and its optional capabilities bound to the factory's style type. */
internal class HazeEffectRendererBinding<Style>(
  val factory: HazeEffectFactory<Style>,
  style: Style,
  sampling: HazeSampling,
  renderer: HazeEffectRenderer<Style>,
) {
  var style: Style = style
    private set

  var sampling: HazeSampling = sampling
    private set

  // The configuration survives detachment, but the renderer instance does not.
  private var instance: RendererInstance<Style>? = RendererInstance(renderer)
  val renderer: HazeEffectRenderer<Style>? get() = instance?.renderer

  fun updateStyle(style: Style, sampling: HazeSampling): Boolean {
    if (this.style == style && this.sampling == sampling) return false
    this.style = style
    this.sampling = sampling
    return true
  }

  fun attach(scope: HazeEffectLifecycleScope) {
    val renderer = renderer ?: factory.createRenderer().also { instance = RendererInstance(it) }
    val lifecycle = renderer.capability<HazeEffectRendererLifecycle<Style>>()
    try {
      lifecycle?.attach(scope)
    } catch (throwable: Throwable) {
      runCatching { lifecycle?.detach() }
        .exceptionOrNull()
        ?.let(throwable::addSuppressed)
      runCatching { renderer.dispose() }
        .exceptionOrNull()
        ?.let(throwable::addSuppressed)
      throw throwable
    }
  }

  fun markAttached() {
    instance?.attached = true
  }

  fun update(scope: HazeEffectLifecycleScopeImpl) {
    val renderer = renderer ?: return
    scope.recordUpdate {
      renderer.capability<HazeEffectRendererLifecycle<Style>>()?.update(scope, style, sampling)
    }
  }

  fun dispose() {
    val instance = instance ?: return
    clearRenderer()
    val renderer = instance.renderer
    if (instance.attached) {
      try {
        renderer.capability<HazeEffectRendererLifecycle<Style>>()?.detach()
      } finally {
        renderer.dispose()
      }
    } else {
      renderer.dispose()
    }
  }

  fun clearRenderer() {
    instance = null
  }

  private val drawHooks: HazeEffectRendererDrawHooks<Style>?
    get() = renderer?.capability<HazeEffectRendererDrawHooks<Style>>()

  fun shouldPrepareDraw(): Boolean = drawHooks?.shouldPrepareDraw(style) ?: true

  fun prepareDraw(scope: HazeEffectRuntimeDrawScope) {
    drawHooks?.run { scope.prepareDraw(style) }
  }

  fun draw(scope: HazeEffectDrawScope) {
    renderer?.run { scope.draw(style) }
  }

  fun drawForeground(scope: HazeEffectRuntimeDrawScope) {
    drawHooks?.run { scope.drawForeground(style) }
  }

  inline fun calculateLayerBounds(scope: () -> HazeEffectLayoutScope): Rect? =
    renderer?.run { scope().calculateLayerBounds(style) }

  val backdrop: HazeEffectRendererBackdrop<Style>?
    get() = renderer?.capability<HazeEffectRendererBackdrop<Style>>()

  inline fun backdropEffect(scope: () -> HazeEffectRuntimeDrawScope): HazeEffectBackdrop? =
    backdrop?.run { scope().backdropEffect(style) }

  inline fun backdropMaterialTransform(scope: () -> HazeEffectRuntimeDrawScope): HazeEffectContentTransform {
    val backdrop = renderer.requireCapability<HazeEffectRendererBackdrop<Style>>()
    return with(backdrop) { scope().backdropMaterialTransform(style) }
  }

  // A renderer implements its optional capabilities with the same Style as its primary interface.
  private inline fun <reified Capability> HazeEffectRenderer<Style>.capability(): Capability? =
    this as? Capability

  private inline fun <reified Capability : Any> HazeEffectRenderer<Style>?.requireCapability(): Capability =
    (this as Capability?)!!

  private class RendererInstance<Style>(val renderer: HazeEffectRenderer<Style>) {
    var attached = false
  }
}
