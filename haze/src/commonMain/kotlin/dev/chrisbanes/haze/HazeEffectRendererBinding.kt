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
    val lifecycle = lifecycleCapability(renderer)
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
      lifecycleCapability(renderer)?.update(scope, style, sampling)
    }
  }

  fun dispose() {
    val instance = instance ?: return
    this.instance = null
    val renderer = instance.renderer
    if (instance.attached) {
      try {
        lifecycleCapability(renderer)?.detach()
      } finally {
        renderer.dispose()
      }
    } else {
      renderer.dispose()
    }
  }

  private val drawHooks: HazeEffectRendererDrawHooks<Style>?
    get() = drawHooksCapability(renderer)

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
    get() = backdropCapability(renderer)

  inline fun backdropEffect(scope: () -> HazeEffectRuntimeDrawScope): HazeEffectBackdrop? =
    backdrop?.run { scope().backdropEffect(style) }

  inline fun backdropMaterialTransform(scope: () -> HazeEffectRuntimeDrawScope): HazeEffectContentTransform {
    val backdrop = requireBackdropCapability(renderer)
    return with(backdrop) { scope().backdropMaterialTransform(style) }
  }

  companion object {
    fun <Style> lifecycleCapability(renderer: HazeEffectRenderer<Style>?): HazeEffectRendererLifecycle<Style>? {
      // Renderer implementations supply lifecycle hooks with their renderer's Style.
      @Suppress("UNCHECKED_CAST")
      val lifecycle = renderer as? HazeEffectRendererLifecycle<Style>
      return lifecycle
    }

    fun <Style> drawHooksCapability(renderer: HazeEffectRenderer<Style>?): HazeEffectRendererDrawHooks<Style>? {
      // Renderer implementations supply draw hooks with their renderer's Style.
      @Suppress("UNCHECKED_CAST")
      val hooks = renderer as? HazeEffectRendererDrawHooks<Style>
      return hooks
    }

    fun <Style> backdropCapability(renderer: HazeEffectRenderer<Style>?): HazeEffectRendererBackdrop<Style>? {
      // Renderer implementations supply their backdrop capability with their renderer's Style.
      @Suppress("UNCHECKED_CAST")
      val backdrop = renderer as? HazeEffectRendererBackdrop<Style>
      return backdrop
    }

    fun <Style> requireBackdropCapability(renderer: HazeEffectRenderer<Style>?): HazeEffectRendererBackdrop<Style> {
      // Renderer implementations supply their backdrop capability with their renderer's Style.
      @Suppress("UNCHECKED_CAST")
      val backdrop = renderer as HazeEffectRendererBackdrop<Style>?
      return backdrop!!
    }
  }

  private class RendererInstance<Style>(val renderer: HazeEffectRenderer<Style>) {
    var attached = false
  }
}
