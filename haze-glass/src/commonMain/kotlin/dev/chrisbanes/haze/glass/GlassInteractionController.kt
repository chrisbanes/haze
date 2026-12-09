// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import dev.chrisbanes.haze.HazeEffectLifecycleScope
import dev.chrisbanes.haze.InternalHazeApi
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

internal data class GlassInteractionSlots(
  val focused: GlassInteractionSlot? = null,
  val hovered: GlassInteractionSlot? = null,
  val pressed: GlassInteractionSlot? = null,
)

internal enum class GlassInteractionState {
  Focused,
  Hovered,
  Pressed,
}

internal data class GlassInteractionSignals(
  val rawHovered: Boolean = false,
  val sourceHovered: Boolean = false,
  val sourceFocused: Boolean = false,
  val rawPressed: Boolean = false,
  val sourcePressed: Boolean = false,
) {
  val hovered: Boolean get() = rawHovered || sourceHovered
  val focused: Boolean get() = sourceFocused
  val pressed: Boolean get() = rawPressed || sourcePressed

  fun isActive(state: GlassInteractionState): Boolean = when (state) {
    GlassInteractionState.Focused -> focused
    GlassInteractionState.Hovered -> hovered
    GlassInteractionState.Pressed -> pressed
  }
}

internal data class OwnedGlassResponseValue(
  val state: GlassInteractionState?,
  val owner: GlassInteractionSlot?,
  val declaration: GlassResponseValue?,
  val identity: Float,
) {
  val value: Float get() = declaration?.value ?: identity
}

internal data class GlassInteractionTargets(
  val lightingIntensity: OwnedGlassResponseValue,
  val refractionMultiplier: OwnedGlassResponseValue,
  val whitePointDelta: OwnedGlassResponseValue,
  val scaleX: OwnedGlassResponseValue,
  val scaleY: OwnedGlassResponseValue,
)

internal data class GlassInteractionRenderState(
  val position: Offset,
  val lightingIntensity: Float = 0f,
  val refractionMultiplier: Float = 1f,
  val whitePointDelta: Float = 0f,
  val scaleX: Float = 1f,
  val scaleY: Float = 1f,
) {
  val hasLighting: Boolean get() = lightingIntensity > 0f
  val hasOptics: Boolean get() = refractionMultiplier != 1f || whitePointDelta != 0f
  val hasTransform: Boolean get() = scaleX != 1f || scaleY != 1f
}

internal data class GlassInteractionControllerConfiguration(
  val slots: GlassInteractionSlots,
  val positionAnimationSpec: FiniteAnimationSpec<Offset>,
  val reducedMotion: Boolean,
  val forceFullMotion: Boolean,
)

internal fun resolveGlassInteractionTargets(
  slots: GlassInteractionSlots,
  signals: GlassInteractionSignals,
): GlassInteractionTargets {
  fun resolve(
    identity: Float,
    property: (GlassInteractionResponse) -> GlassResponseValue?,
  ): OwnedGlassResponseValue {
    var result = OwnedGlassResponseValue(null, null, null, identity)
    fun apply(
      state: GlassInteractionState,
      active: Boolean,
      slot: GlassInteractionSlot?,
    ) {
      if (!active || slot == null) return
      property(slot.response)?.let { declaration ->
        result = OwnedGlassResponseValue(state, slot, declaration, identity)
      }
    }
    apply(GlassInteractionState.Focused, signals.focused, slots.focused)
    apply(GlassInteractionState.Hovered, signals.hovered, slots.hovered)
    apply(GlassInteractionState.Pressed, signals.pressed, slots.pressed)
    return result
  }

  return GlassInteractionTargets(
    lightingIntensity = resolve(0f, GlassInteractionResponse::lightingIntensity),
    refractionMultiplier = resolve(1f, GlassInteractionResponse::refractionMultiplier),
    whitePointDelta = resolve(0f, GlassInteractionResponse::whitePointDelta),
    scaleX = resolve(1f, GlassInteractionResponse::scaleX),
    scaleY = resolve(1f, GlassInteractionResponse::scaleY),
  )
}

internal fun selectTransitionSpec(
  previous: OwnedGlassResponseValue,
  next: OwnedGlassResponseValue,
  previousSlots: GlassInteractionSlots,
  nextSlots: GlassInteractionSlots,
  previousSignals: GlassInteractionSignals,
  nextSignals: GlassInteractionSignals,
): FiniteAnimationSpec<Float>? {
  if (previous == next) return null

  fun GlassInteractionSlots.slot(state: GlassInteractionState?): GlassInteractionSlot? =
    when (state) {
      GlassInteractionState.Focused -> focused
      GlassInteractionState.Hovered -> hovered
      GlassInteractionState.Pressed -> pressed
      null -> null
    }

  val nextStateEntered = next.state != null &&
    !previousSignals.isActive(next.state) &&
    nextSignals.isActive(next.state)
  val nextResponseIsNew = next.owner != null &&
    previousSlots.slot(next.state)?.revision != next.owner.revision &&
    nextSlots.slot(next.state)?.revision == next.owner.revision

  return when {
    nextStateEntered || nextResponseIsNew -> next.declaration?.toSpec
    previous.declaration != null -> previous.declaration.fromSpec
    else -> next.declaration?.toSpec
  }
}

internal class GlassInteractionController(
  context: HazeEffectLifecycleScope,
  private val onResponseCompleted: (GlassInteractionController) -> Unit = {},
) {
  private val scope = context.coroutineScope
  private val hasFrameClock = scope.coroutineContext[MonotonicFrameClock] != null
  private val sizeProvider = { context.modifierSize }
  private val invalidateDraw = context::invalidateDraw
  private val lightingIntensity = AnimatedFloatChannel(0f, scope, invalidateDraw, ::responseCompleted)
  private val refractionMultiplier = AnimatedFloatChannel(1f, scope, invalidateDraw, ::responseCompleted)
  private val whitePointDelta = AnimatedFloatChannel(0f, scope, invalidateDraw, ::responseCompleted)
  private val scaleX = AnimatedFloatChannel(1f, scope, invalidateDraw, ::responseCompleted)
  private val scaleY = AnimatedFloatChannel(1f, scope, invalidateDraw, ::responseCompleted)
  private val position = Animatable(Offset.Zero, Offset.VectorConverter)

  private var configuration = GlassInteractionControllerConfiguration(
    slots = GlassInteractionSlots(),
    positionAnimationSpec = GlassDefaults.interactionPositionAnimationSpec,
    reducedMotion = false,
    forceFullMotion = false,
  )
  private var signals = GlassInteractionSignals()
  private var positionTarget = Offset.Zero
  private var hasInitialPositionTarget = false
  private var positionJob: Job? = null
  private var positionJobAnimates = false
  private var primaryPointerId: PointerId? = null

  // The pointer whose raw press was cancelled; a source drag keeps following it until it lifts.
  private var cancelledPointerId: PointerId? = null
  private var rawHovered = false
  private var rawPressed = false
  private var rawPosition: Offset? = null
  private var hoverPosition: Offset? = null
  private var interactionSource: InteractionSource? = null
  private var sourceJob: Job? = null
  private val sourcePresses = mutableSetOf<PressInteraction.Press>()
  private val sourceDrags = mutableSetOf<DragInteraction.Start>()
  private val sourceHovers = mutableSetOf<HoverInteraction.Enter>()
  private val sourceFocuses = mutableSetOf<FocusInteraction.Focus>()
  private var sourcePosition: Offset? = null
  private var disposed = false
  private var renderStateSnapshot = GlassInteractionRenderState(Offset.Zero)

  private var declaredTopology = configuration.slots.resolveInteractionTopology()
  private var renderTopologySnapshot = declaredTopology

  internal val renderTopology: GlassInteractionTopology
    get() {
      val declared = declaredTopology
      val snapshot = renderTopologySnapshot
      val animatingRefraction = refractionMultiplier.isAnimating
      // A moving refraction keeps the largest multiplier it reached until it settles.
      val maxRefractionMultiplier = if (animatingRefraction) {
        maxOf(snapshot.maxRefractionMultiplier, declared.maxRefractionMultiplier)
      } else {
        declared.maxRefractionMultiplier
      }
      // Likewise a moving scale keeps its largest scale, so bounds hold until the scale settles.
      val maxScale = if (scaleX.isAnimating || scaleY.isAnimating) {
        maxOf(snapshot.maxScale, declared.maxScale)
      } else {
        declared.maxScale
      }
      val hasOptics = declared.hasOptics || refractionMultiplier.isPending || whitePointDelta.isPending
      val hasLighting = declared.hasLighting || lightingIntensity.isPending
      if (snapshot.hasOptics == hasOptics &&
        snapshot.hasLighting == hasLighting &&
        snapshot.maxRefractionMultiplier == maxRefractionMultiplier &&
        snapshot.maxScale == maxScale
      ) {
        return snapshot
      }
      return GlassInteractionTopology(
        hasOptics = hasOptics,
        hasLighting = hasLighting,
        maxRefractionMultiplier = maxRefractionMultiplier,
        maxScale = maxScale,
      ).also { renderTopologySnapshot = it }
    }

  internal val hasRunningResponseAnimations: Boolean
    get() = lightingIntensity.isAnimating || refractionMultiplier.isAnimating ||
      whitePointDelta.isAnimating || scaleX.isAnimating || scaleY.isAnimating

  internal val hasPendingResponseWork: Boolean
    get() = lightingIntensity.isPending || refractionMultiplier.isPending ||
      whitePointDelta.isPending || scaleX.isPending || scaleY.isPending

  private fun responseCompleted() {
    if (!disposed) {
      if (positionJobAnimates && positionJob?.isActive == true && !hasPendingResponseWork) {
        retargetPosition(positionTarget)
      }
      onResponseCompleted(this)
    }
  }

  internal val configurationForTest: GlassInteractionControllerConfiguration
    get() = configuration

  internal val currentSignals: GlassInteractionSignals
    get() = GlassInteractionSignals(
      rawHovered = rawHovered,
      sourceHovered = sourceHovers.isNotEmpty(),
      sourceFocused = sourceFocuses.isNotEmpty(),
      rawPressed = rawPressed,
      sourcePressed = sourcePresses.isNotEmpty() || sourceDrags.isNotEmpty(),
    )

  /** [renderState]'s [GlassInteractionRenderState.hasTransform], reading only the scale channels. */
  val hasTransform: Boolean
    get() = !configuration.reducedMotion &&
      (scaleX.currentValue.validScaleForRender() != 1f || scaleY.currentValue.validScaleForRender() != 1f)

  val renderState: GlassInteractionRenderState
    get() {
      val position = position.value
      val lightingIntensity = lightingIntensity.currentValue
      val refractionMultiplier = refractionMultiplier.currentValue
      val whitePointDelta = whitePointDelta.currentValue
      val scaleX = if (configuration.reducedMotion) 1f else scaleX.currentValue.validScaleForRender()
      val scaleY = if (configuration.reducedMotion) 1f else scaleY.currentValue.validScaleForRender()
      return renderStateSnapshot.takeIf {
        it.position == position &&
          it.lightingIntensity == lightingIntensity &&
          it.refractionMultiplier == refractionMultiplier &&
          it.whitePointDelta == whitePointDelta &&
          it.scaleX == scaleX &&
          it.scaleY == scaleY
      } ?: GlassInteractionRenderState(
        position = position,
        lightingIntensity = lightingIntensity,
        refractionMultiplier = refractionMultiplier,
        whitePointDelta = whitePointDelta,
        scaleX = scaleX,
        scaleY = scaleY,
      ).also { renderStateSnapshot = it }
    }

  fun updateConfiguration(configuration: GlassInteractionControllerConfiguration) {
    if (disposed || configuration == this.configuration) return
    val previous = this.configuration
    // Latch the exit's refraction maximum against the outgoing declarations.
    renderTopology
    this.configuration = configuration
    if (previous.slots != configuration.slots) declaredTopology = configuration.slots.resolveInteractionTopology()
    val forceFullMotionChanged = previous.forceFullMotion != configuration.forceFullMotion
    val positionAnimationSpecChanged =
      previous.positionAnimationSpec != configuration.positionAnimationSpec
    retarget(
      previousSlots = previous.slots,
      nextSlots = configuration.slots,
      previousSignals = signals,
      nextSignals = signals,
      restartForMotionPolicy = forceFullMotionChanged,
    )
    if ((forceFullMotionChanged || positionAnimationSpecChanged) && positionJob?.isActive == true) {
      retargetPosition(positionTarget, force = true)
    }
    if (!previous.reducedMotion && configuration.reducedMotion) {
      snapActiveTargetsForReducedMotion()
      retargetPosition(positionTarget, force = true)
    }
  }

  fun updateSignals(signals: GlassInteractionSignals) {
    if (disposed || signals == this.signals) return
    val previous = this.signals
    this.signals = signals
    retarget(
      previousSlots = configuration.slots,
      nextSlots = configuration.slots,
      previousSignals = previous,
      nextSignals = signals,
      restartForMotionPolicy = false,
    )
  }

  fun updatePosition(position: Offset) {
    if (disposed || !position.isSpecified) return
    retargetPosition(position)
  }

  fun onPointerEvent(event: PointerEvent, size: Size, touchSlop: Float) {
    if (disposed) return
    val hasDrawableSize = size.isDrawable()
    var directPosition: Offset? = null

    val primaryChange = primaryPointerId?.let { id ->
      event.changes.firstOrNull { it.id == id }
    }
    if (primaryChange?.isConsumed == true && primaryChange.positionChangedIgnoreConsumed()) {
      if (hasDrawableSize) {
        directPosition = captureRawPosition(primaryChange.position, size)
      }
      cancelRawPress()
    }

    if (
      hasDrawableSize &&
      (event.type == PointerEventType.Enter || event.type == PointerEventType.Move)
    ) {
      event.changes
        .lastOrNull { it.type == PointerType.Mouse || it.type == PointerType.Stylus }
        ?.position
        ?.validOrNull()
        ?.let { position ->
          rawHovered = position.x in 0f..size.width && position.y in 0f..size.height
          if (rawHovered) hoverPosition = position
        }
    }
    if (event.type == PointerEventType.Exit) {
      rawHovered = false
    }

    if (primaryPointerId == null) {
      cancelledPointerId?.let { id ->
        event.changes.firstOrNull { it.id == id }?.let { change ->
          if (hasDrawableSize && sourceDrags.isNotEmpty()) {
            directPosition = captureRawPosition(change.position, size)
          }
          if (change.changedToUpIgnoreConsumed()) cancelledPointerId = null
        }
      }
      event.changes.firstOrNull { it.changedToDownIgnoreConsumed() }?.let { change ->
        cancelledPointerId = null
        primaryPointerId = change.id
        rawPressed = true
        if (hasDrawableSize) {
          directPosition = captureRawPosition(change.position, size)
        }
      }
    } else {
      event.changes.firstOrNull { it.id == primaryPointerId }?.let { change ->
        if (hasDrawableSize) {
          directPosition = captureRawPosition(change.position, size)
        }
        if (change.changedToUpIgnoreConsumed()) {
          primaryPointerId = null
          rawPressed = false
        } else if (hasDrawableSize && change.position.isOutsideBounds(size, touchSlop)) {
          // Same shape as Compose's isOutOfBounds, with touch slop as the margin.
          cancelRawPress()
        }
      }
    }

    updateSignalsAndPosition(size, directPosition)
  }

  fun cancelPointerInput(size: Size) {
    if (disposed) return
    rawHovered = false
    cancelRawPress()
    cancelledPointerId = null
    updateSignalsAndPosition(size)
  }

  fun updateInteractionSource(source: InteractionSource?, size: Size) {
    if (disposed) return
    if (source === interactionSource) {
      updatePositionForCurrentInputs(size)
      return
    }
    sourceJob?.cancel()
    sourceJob = null
    interactionSource = source
    sourcePresses.clear()
    sourceDrags.clear()
    sourceHovers.clear()
    sourceFocuses.clear()
    sourcePosition = null
    updateSignalsAndPosition(size)

    if (source != null) {
      sourceJob = scope.launch {
        source.interactions.collect { interaction ->
          when (interaction) {
            is PressInteraction.Press -> {
              sourcePresses += interaction
              updateSourcePosition()
            }

            is PressInteraction.Release -> {
              sourcePresses -= interaction.press
              updateSourcePosition()
            }

            is PressInteraction.Cancel -> {
              sourcePresses -= interaction.press
              updateSourcePosition()
            }

            is DragInteraction.Start -> sourceDrags += interaction
            is DragInteraction.Stop -> sourceDrags -= interaction.start
            is DragInteraction.Cancel -> sourceDrags -= interaction.start

            is HoverInteraction.Enter -> sourceHovers += interaction
            is HoverInteraction.Exit -> sourceHovers -= interaction.enter
            is FocusInteraction.Focus -> sourceFocuses += interaction
            is FocusInteraction.Unfocus -> sourceFocuses -= interaction.focus
          }
          updateSignalsAndPosition(sizeProvider())
        }
      }
    }
  }

  internal fun setRawPressedForTest(pressed: Boolean, position: Offset, size: Size) {
    if (disposed) return
    rawPressed = pressed
    primaryPointerId = null
    position.validOrNull()?.let { rawPosition = it.clampTo(size) }
    updateSignalsAndPosition(size)
  }

  fun dispose() {
    if (disposed) return
    disposed = true
    sourceJob?.cancel()
    sourceJob = null
    interactionSource = null
    sourcePresses.clear()
    sourceDrags.clear()
    sourceHovers.clear()
    sourceFocuses.clear()
    sourcePosition = null
    lightingIntensity.cancel()
    refractionMultiplier.cancel()
    whitePointDelta.cancel()
    scaleX.cancel()
    scaleY.cancel()
    positionJob?.cancel()
    positionJob = null
  }

  private fun captureRawPosition(position: Offset, size: Size): Offset? =
    position.validOrNull()?.clampTo(size)?.also { rawPosition = it }

  private fun cancelRawPress() {
    cancelledPointerId = primaryPointerId
    primaryPointerId = null
    rawPressed = false
  }

  private fun updateSourcePosition() {
    sourcePosition = sourcePresses
      .lastOrNull { it.pressPosition.validOrNull() != null }
      ?.pressPosition
      ?.validOrNull()
  }

  private fun updateSignalsAndPosition(size: Size, directPosition: Offset? = null) {
    updateSignals(currentSignals)
    updatePositionForCurrentInputs(size, directPosition)
  }

  private fun updatePositionForCurrentInputs(size: Size, directPosition: Offset? = null) {
    if (!size.isDrawable()) return
    when {
      rawPressed -> retargetPosition(
        target = (rawPosition ?: sourcePosition ?: size.center).clampTo(size),
        immediate = rawPosition != null,
      )
      sourceDrags.isNotEmpty() -> retargetPosition(
        target = (rawPosition ?: size.center).clampTo(size),
        immediate = rawPosition != null,
      )
      sourcePresses.isNotEmpty() -> updatePosition(
        (sourcePosition ?: rawPosition ?: size.center).clampTo(size),
      )
      rawHovered -> retargetPosition(
        target = (directPosition ?: hoverPosition ?: size.center).clampTo(size),
        immediate = directPosition != null || hoverPosition != null,
      )
      sourceHovers.isNotEmpty() || sourceFocuses.isNotEmpty() -> updatePosition(size.center)
      directPosition != null -> retargetPosition(directPosition, immediate = true)
      else -> updatePosition((hoverPosition ?: rawPosition ?: size.center).clampTo(size))
    }
  }

  private fun retarget(
    previousSlots: GlassInteractionSlots,
    nextSlots: GlassInteractionSlots,
    previousSignals: GlassInteractionSignals,
    nextSignals: GlassInteractionSignals,
    restartForMotionPolicy: Boolean,
  ) {
    val targets = resolveGlassInteractionTargets(nextSlots, nextSignals)
    fun AnimatedFloatChannel.retargetTo(target: OwnedGlassResponseValue) = retarget(
      target,
      previousSlots,
      nextSlots,
      previousSignals,
      nextSignals,
      configuration.reducedMotion,
      configuration.forceFullMotion,
      restartForMotionPolicy,
    )
    lightingIntensity.retargetTo(targets.lightingIntensity)
    refractionMultiplier.retargetTo(targets.refractionMultiplier)
    whitePointDelta.retargetTo(targets.whitePointDelta)
    scaleX.retargetTo(targets.scaleX)
    scaleY.retargetTo(targets.scaleY)
  }

  private fun snapActiveTargetsForReducedMotion() {
    val targets = resolveGlassInteractionTargets(configuration.slots, signals)
    lightingIntensity.snapTo(targets.lightingIntensity)
    refractionMultiplier.snapTo(targets.refractionMultiplier)
    whitePointDelta.snapTo(targets.whitePointDelta)
    scaleX.snapTo(targets.scaleX)
    scaleY.snapTo(targets.scaleY)
  }

  private fun retargetPosition(
    target: Offset,
    force: Boolean = false,
    immediate: Boolean = false,
  ) {
    // The position has no visual effect while all response channels are at rest. Keep the
    // next interaction's starting point current without animating idle layout-size changes.
    val affectsRendering = Snapshot.withoutReadObservation { hasPendingResponseWork }
    val stopIdleAnimation = !affectsRendering && positionJobAnimates && positionJob?.isActive == true
    if (hasInitialPositionTarget && !force && !stopIdleAnimation &&
      target == positionTarget && (!immediate || position.value == target)
    ) {
      return
    }
    val animate = hasInitialPositionTarget && affectsRendering &&
      !immediate && !configuration.reducedMotion && hasFrameClock
    hasInitialPositionTarget = true
    positionTarget = target
    positionJob?.cancel()
    positionJobAnimates = animate
    positionJob = scope.launch(
      if (configuration.forceFullMotion) FullMotionDurationScale else EmptyCoroutineContext,
    ) {
      if (!animate) {
        position.snapTo(target)
        if (affectsRendering) invalidateDraw()
      } else {
        position.animateTo(target, configuration.positionAnimationSpec) {
          invalidateDraw()
        }
      }
    }
  }
}

private class AnimatedFloatChannel(
  private val identity: Float,
  private val scope: CoroutineScope,
  private val invalidateDraw: () -> Unit,
  private val onCompleted: () -> Unit,
) {
  private val hasFrameClock = scope.coroutineContext[MonotonicFrameClock] != null
  private val value = Animatable(identity)
  private var owner = OwnedGlassResponseValue(null, null, null, identity)
  private var animationSpec: FiniteAnimationSpec<Float>? = null
  private var job: Job? = null
  private var workRevision = 0L
  private var hasPendingAnimation = false

  val currentValue: Float get() = value.value
  val isAnimating: Boolean get() = hasPendingAnimation || value.isRunning
  val isPending: Boolean get() = isAnimating || currentValue != identity

  fun retarget(
    target: OwnedGlassResponseValue,
    previousSlots: GlassInteractionSlots,
    nextSlots: GlassInteractionSlots,
    previousSignals: GlassInteractionSignals,
    nextSignals: GlassInteractionSignals,
    reducedMotion: Boolean,
    forceFullMotion: Boolean,
    restartForMotionPolicy: Boolean,
  ) {
    if (target == owner) {
      if (restartForMotionPolicy && job?.isActive == true) {
        launchAnimation(target.value, animationSpec, reducedMotion, forceFullMotion)
      }
      return
    }
    val previous = owner
    owner = target
    val spec = selectTransitionSpec(
      previous = previous,
      next = target,
      previousSlots = previousSlots,
      nextSlots = nextSlots,
      previousSignals = previousSignals,
      nextSignals = nextSignals,
    )
    animationSpec = spec
    launchAnimation(target.value, spec, reducedMotion, forceFullMotion)
  }

  private fun launchAnimation(
    target: Float,
    spec: FiniteAnimationSpec<Float>?,
    reducedMotion: Boolean,
    forceFullMotion: Boolean,
  ) {
    val revision = ++workRevision
    job?.cancel()
    hasPendingAnimation = true
    job = scope.launch(if (forceFullMotion) FullMotionDurationScale else EmptyCoroutineContext) {
      if (reducedMotion || spec == null || !hasFrameClock) {
        value.snapTo(target)
        invalidateDraw()
      } else {
        value.animateTo(target, spec) {
          invalidateDraw()
        }
      }
      if (revision == workRevision) {
        hasPendingAnimation = false
        // The final value was drawn by the last animation frame; the owner decides on any redraw.
        onCompleted()
      }
    }
  }

  fun snapTo(target: OwnedGlassResponseValue) {
    owner = target
    animationSpec = null
    launchAnimation(target.value, null, reducedMotion = true, forceFullMotion = false)
  }

  fun cancel() {
    workRevision++
    hasPendingAnimation = false
    job?.cancel()
    job = null
  }
}

internal object FullMotionDurationScale : MotionDurationScale {
  override val scaleFactor: Float = 1f
}

private fun Offset.validOrNull(): Offset? = takeIf { isFinite }

private fun Offset.isOutsideBounds(size: Size, slop: Float): Boolean =
  isFinite && (x < -slop || x > size.width + slop || y < -slop || y > size.height + slop)

// Accepted spring targets can overshoot; constrain derived samples without changing authored validation.
internal fun Float.validScaleForRender(): Float = when {
  !isFinite() -> 1f
  else -> coerceAtLeast(MIN_GLASS_RENDER_VALUE)
}
