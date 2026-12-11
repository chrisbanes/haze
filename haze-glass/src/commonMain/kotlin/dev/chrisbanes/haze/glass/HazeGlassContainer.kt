// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(dev.chrisbanes.haze.InternalHazeApi::class)

package dev.chrisbanes.haze.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.TraversableNode.Companion.TraverseDescendantsAction
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.node.traverseDescendants
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import dev.chrisbanes.haze.HazeEffectContentTransform
import dev.chrisbanes.haze.HazeEffectSurface
import dev.chrisbanes.haze.HazeEffectSurfaceOwner
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeLogger
import dev.chrisbanes.haze.Poko
import dev.chrisbanes.haze.drawHazeEffectSurfaces
import dev.chrisbanes.haze.trace
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Groups nearby, compatible Glass members belonging to this nearest container.
 *
 * All Glass output draws behind every container child. Backdrop input samples only drawing before
 * the container. Members use the largest member's shortest side for optics, retaining their own
 * styles and shape/colour values, except members of a group (see `hazeGlass`'s `groupKey`), which
 * draw with the first member's shape and appearance and count as one member for optics.
 *
 * [mergeDistance] has two roles. It decides which compatible members merge: members whose
 * edge-to-edge gap is less than [mergeDistance] join one Glass cluster. It also shapes the merge.
 * As the gap closes from [mergeDistance] to half of it, facing edges stretch towards each other and
 * each member's optics blend into the cluster's; below half, a bridge joins them. It does not
 * position or space the container's children. [mergeDistance] must be finite and non-negative, and
 * zero disables merging by proximity. Defaults to [GlassDefaults.mergeDistance].
 *
 * Without RuntimeShader support, or when a cluster exceeds the render budget, each cluster draws
 * as one surface clipped to the hard union of its members, with no bridge. Members keep their own
 * tint and background, except that a group draws as its single shape with its first member's tint
 * and background. Where members overlap, the colours of the member earlier in layout order apply.
 *
 * Members that attach or detach after the container's first draw animate their glass as each
 * member's [GlassMemberTransition] declares, timed by [memberTransitionSpec], which defaults to
 * `spring()`. [GlassReducedMotionPolicy.Reduced] keeps the morph with a critically damped spring at
 * full duration, whatever the platform scale is. [GlassReducedMotionPolicy.System] snaps,
 * as with [GlassMemberTransition.None], when the platform motion-duration scale is zero.
 * [memberReducedMotionPolicy] covers container member transitions only. It does not change the
 * members' interaction responses, which follow each `hazeGlass`'s `interactionReducedMotionPolicy`.
 *
 * A detached member's glass is drawn by the container through a live member with the same input,
 * resolving the same sources, until its animation ends. When no such member remains, for example
 * when the last member leaves, the glass disappears immediately. So does the glass of a member
 * that is rotated or scaled, or that uses [HazeInput.Content], whose content leaves with it.
 *
 * A running transition ends without animating when the member it grows from, retracts into or is
 * drawn through leaves, or when its member is no longer within [mergeDistance] of that member,
 * unless both are members of the same group, which stay neighbours at any distance. A
 * member whose nearest container changes while it stays in the layout, for example when a nested
 * container is added or removed around it, appears in the new container immediately. Moving a
 * member with `movableContentOf` detaches and reattaches it, so it detaches from the old container
 * and attaches to the new one, each with the transition described above. A member whose parent
 * stops placing it while keeping it in the layout leaves as if it detached, and appears again as
 * if it attached when it is placed again. [memberTransitionSpec] and [memberReducedMotionPolicy]
 * changes apply from the next transition. Leaving members never count towards the shared optical
 * size. Haze animates only the glass, so callers animate member content themselves, for example
 * with `AnimatedVisibility`. Cap diagnostics follow [HazeLogger.enabled].
 *
 * For the items of a scrollable layout, such as a `LazyRow` or `LazyColumn`, pass its
 * [scrollState]. While [scrollState] [is scrolling][ScrollableState.isScrollInProgress], including
 * the frame in which it stops, members that attach appear immediately and members that detach
 * disappear immediately, whatever their [GlassMemberTransition], so items do not animate as they
 * scroll into or out of view. Members that attach or detach while the layout is idle animate as
 * usual. A scroll that starts while a member's glass is still animating out ends that animation
 * immediately. Position changes made outside a scroll, such as `LazyListState.requestScrollToItem`,
 * are not scrolls. Without a [scrollState], items of a lazy layout that scroll into view animate like
 * any member that attaches after the first draw.
 *
 * The container draws its members' glass itself, on its own canvas, so a clip or `graphicsLayer`
 * alpha on a layout between the container and a member applies to the member's content but not to
 * its glass. A lazy layout adds its viewport clip after the modifiers it is given, so a container
 * on the lazy layout sits outside that clip: in an inset list, a member scrolled half out keeps its
 * full glass over the surrounding space. Put `Modifier.clipToBounds()` before `hazeGlassContainer`
 * on the lazy layout to cut the glass at its bounds, which also cuts any glass that overflows them,
 * such as a bridge. To fade glass, use the style's `alpha`.
 */
@Stable
public fun Modifier.hazeGlassContainer(
  mergeDistance: Dp = GlassDefaults.mergeDistance,
  scrollState: ScrollableState? = null,
  memberTransitionSpec: FiniteAnimationSpec<Float> = spring(),
  memberReducedMotionPolicy: GlassReducedMotionPolicy = GlassReducedMotionPolicy.System,
): Modifier {
  requireSpecifiedFiniteNonNegative("mergeDistance", mergeDistance)
  return then(GlassContainerElement(mergeDistance, scrollState, memberTransitionSpec, memberReducedMotionPolicy))
}

internal object GlassContainerTraversalKey

@Poko
internal class GlassContainerElement(
  val mergeDistance: Dp,
  val scrollState: ScrollableState?,
  val memberTransitionSpec: FiniteAnimationSpec<Float>,
  val memberReducedMotionPolicy: GlassReducedMotionPolicy,
) : ModifierNodeElement<GlassContainerNode>() {
  override fun create() = GlassContainerNode(mergeDistance, scrollState, memberTransitionSpec, memberReducedMotionPolicy)
  override fun update(node: GlassContainerNode) {
    node.mergeDistance = mergeDistance
    node.scrollState = scrollState
    node.memberTransitionSpec = memberTransitionSpec
    node.memberReducedMotionPolicy = memberReducedMotionPolicy
    node.memberChanged()
  }
  override fun InspectorInfo.inspectableProperties() {
    name = "hazeGlassContainer"
    properties["mergeDistance"] = mergeDistance
    properties["scrollState"] = scrollState
    properties["memberTransitionSpec"] = memberTransitionSpec
    properties["memberReducedMotionPolicy"] = memberReducedMotionPolicy
  }
}

internal class GlassContainerNode(
  var mergeDistance: Dp,
  var scrollState: ScrollableState?,
  var memberTransitionSpec: FiniteAnimationSpec<Float>,
  var memberReducedMotionPolicy: GlassReducedMotionPolicy,
) : Modifier.Node(), TraversableNode, DrawModifierNode, LayoutAwareModifierNode, HazeEffectSurfaceOwner {
  override val traverseKey: Any get() = GlassContainerTraversalKey
  override var surfaceCoordinates: LayoutCoordinates? = null
    private set

  /** Live members in layout order (see [orderRegistrationsByLayout]), and ghosts in the position of the member that left. */
  private val registrations = mutableListOf<GlassContainerParticipant>()
  private val members: List<GlassMemberNode> get() = registrations.filterIsInstance<GlassMemberNode>()

  /** Members whose glass has not appeared yet; their transition starts with their first snapshot. */
  private val pending = mutableSetOf<GlassMemberNode>()

  /** Registered members that have already left because their parent stopped placing them. */
  private val unplacedMembers = mutableSetOf<GlassMemberNode>()
  private val attaching = mutableMapOf<GlassMemberNode, GlassMemberAttach>()

  /** Each registration's last drawn snapshot; a leaving member's surface may already be released. */
  private val latest = mutableMapOf<GlassContainerParticipant, GlassMemberSnapshot>()

  /**
   * Members that attach or detach while this is true appear or disappear without a transition:
   * before the first draw, and from a scroll until the next draw. A lazy layout can detach
   * scrolled-out items after its scroll ends, so a scroll seen since the previous draw still counts.
   */
  private var suppressTransitions = true

  /**
   * Whether the system has turned animations off under [GlassReducedMotionPolicy.System], in which
   * case members snap as with [GlassMemberTransition.None]. Read it only while attached.
   */
  private val transitionsOff: Boolean
    get() = memberReducedMotionPolicy == GlassReducedMotionPolicy.System &&
      coroutineScope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f

  private fun observeScroll() {
    if (suppressTransitions) return
    val state = scrollState ?: return
    if (Snapshot.withoutReadObservation { state.isScrollInProgress }) {
      suppressTransitions = true
      // A ghost's rect is fixed in owner space, so it would stay behind scrolled content.
      endGhosts { true }
    }
  }
  private var children: GraphicsLayer? = null
  private var membersClaimed = false
  private var refreshing = false

  /** True while [renderer] reconciles during a draw; the surfaces it creates, updates and disposes are not membership changes. */
  private var reconciling = false
  private var mergeDistanceCheckPending = false

  /** Set by [memberChanged]; the next draw (or a leaving member's ghost) reclusters once for all of them. */
  private var reclusterPending = false
  private var modelDirty = true
  private var canReusePlacement = false
  internal var placementPreviousModel: GlassClusterModel? = null
    private set
  internal var placementOffset: Offset = Offset.Zero
    private set

  /** Reclustering passes run so far; tests count them to prove a frame reclusters once. */
  internal var reclusterPasses = 0
    private set
  private var overflow = emptyList<GlassClusterOverflow>()
  internal val renderer = GlassContainerRenderer(this)
  internal val mergeDistancePx: Float get() = with(requireDensity()) { mergeDistance.toPx() }
  internal var model = GlassClusterModel(emptyList(), null, emptyList())
    private set

  /** The snapshots and merge distance [model] was clustered from, which a translated pass reuses. */
  private var clustered = emptyList<GlassMemberSnapshot>()
  private var clusteredMergeDistance = Float.NaN

  /** Clustering passes run so far, which a translated pass skips; tests count them. */
  internal var clusteringPasses = 0
    private set

  internal var placementReusePasses = 0
    private set

  /** Members' owner bounds, read once per [recluster] pass: layout cannot change during one. */
  private var passBounds: HashMap<HazeEffectSurface, Rect?>? = null

  /** Members' interaction transforms by size, resolved once per [recluster] pass: animations do not advance during one. */
  private var passTransforms: HashMap<GlassRuntimeEffect, Pair<Size, HazeEffectContentTransform>>? = null

  override fun onAttach() {
    children = requireGraphicsContext().createGraphicsLayer()
    // Reactivation with an unchanged layout is not placed again (#1473), so members reattaching
    // after this node would find no coordinates and never recluster; a first attach is unmeasured.
    val coordinates = requireLayoutCoordinates()
    if (coordinates.isAttached && coordinates.size != IntSize.Zero) surfaceCoordinates = coordinates
  }
  override fun onPlaced(coordinates: LayoutCoordinates) {
    surfaceCoordinates = coordinates
    if (!membersClaimed) {
      membersClaimed = true
      // Claim members that were placed before this container: an unchanged member is not re-placed
      // or re-published, so nothing else reconnects it.
      traverseDescendants(GlassMemberTraversalKey) {
        if (it is GlassMemberNode) it.connect()
        TraverseDescendantsAction.ContinueTraversal
      }
    }
    placementChanged()
  }

  /** [appearing] is false when the member moves from another container, where it was visible. */
  fun add(member: GlassMemberNode, appearing: Boolean = true) {
    if (member !in registrations) {
      registrations += member
      // A member that appears before the first draw or during a scroll does not animate, even when
      // its first snapshot arrives later.
      observeScroll()
      if (appearing && !suppressTransitions) pending += member
    }
    memberChanged()
  }

  /** [leaving] is false when the member moves to another container, where it stays visible. */
  fun remove(member: GlassMemberNode, leaving: Boolean = true) {
    observeScroll()
    // ghostOf reads latest, so the pass that records this member's departure snapshot (or drops a
    // collapsed member's) runs before it is removed. An unplaced member already left in an earlier
    // pass, which consumed its last drawn snapshot. While suppressed or off, no ghost is made.
    if (leaving && reclusterPending && !suppressTransitions && !transitionsOff) recluster(layoutComplete = false)
    renderer.releaseMember(member)
    pending -= member
    unplacedMembers -= member
    attaching.remove(member)?.job?.cancel()
    // Transitions with the leaving member end now rather than retargeting: a growing member snaps
    // to its own shape (or fades in, if it had not started) and a ghost drawn through the leaving
    // member disappears.
    attaching.filterValues { it.neighbour === member }.keys.forEach { endGrow(it) }
    endGhosts { it.anchor === member }
    member.binding.runtime?.let {
      it.opticalSizeOverride = null
      it.transitionAlpha = 1f
    }
    val last = latest.remove(member)
    val index = registrations.indexOf(member)
    if (index >= 0) {
      val ghost = last?.takeIf { leaving }?.let { ghostOf(member, it) }
      if (ghost != null) registrations[index] = ghost else registrations.removeAt(index)
    }
    memberChanged()
  }

  /**
   * Refills the slots held by members this container's layout walk visits, in layout order. A member
   * that reattaches keeps its place among its neighbours instead of joining the end. Ghosts and
   * members the walk does not visit keep their slots.
   */
  private fun orderRegistrationsByLayout() {
    val (slots, visited) = layoutOrderedSlots()
    slots.forEachIndexed { i, slot ->
      if (registrations[slot] !== visited[i]) modelDirty = true
      registrations[slot] = visited[i]
    }
  }

  /**
   * Whether layout has reordered members without moving them. Nothing is placed again then, so
   * no placement callback reaches the container; the draw checks for it.
   */
  private fun layoutOrderChanged(): Boolean {
    if (registrations.count { it is GlassMemberNode } <= 1) return false
    // Registration indices are distinct, so the order differs exactly when one decreases. Each
    // member is searched for only after the previous one's index, so an unchanged order is linear.
    var previous = -1
    var changed = false
    traverseDescendants(GlassMemberTraversalKey) { node ->
      // Members of a nested container register with that container.
      if (node !is GlassMemberNode || node.container !== this@GlassContainerNode) {
        return@traverseDescendants TraverseDescendantsAction.ContinueTraversal
      }
      var index = previous + 1
      while (index < registrations.size && registrations[index] !== node) index++
      when {
        index < registrations.size -> {
          previous = index
          TraverseDescendantsAction.ContinueTraversal
        }
        // Registered, but not after the previous member, so before it.
        registrations.any { it === node } -> {
          changed = true
          TraverseDescendantsAction.CancelTraversal
        }
        // A removed member can still be in the layout, with its slot held by a ghost or gone.
        else -> TraverseDescendantsAction.ContinueTraversal
      }
    }
    return changed
  }

  private fun layoutOrderedSlots(): Pair<List<Int>, List<GlassMemberNode>> {
    val ordered = mutableListOf<GlassMemberNode>()
    traverseDescendants(GlassMemberTraversalKey) {
      // Members of a nested container register with that container.
      if (it is GlassMemberNode && it.container === this@GlassContainerNode) ordered += it
      TraverseDescendantsAction.ContinueTraversal
    }
    // A removed member can still be in the layout, with its slot held by a ghost or gone.
    val registered = registrations.toHashSet()
    val visited = ordered.filter { it in registered }
    val visitedSet = visited.toHashSet()
    return registrations.indices.filter { registrations[it] in visitedSet } to visited
  }

  /**
   * A registered member whose parent stopped placing it leaves as if it detached: its last drawn
   * snapshot becomes a ghost in its slot. When it is placed again its ghost ends and it appears again.
   */
  private fun leaveOrRejoinUnplacedMembers() {
    for (member in members) {
      if (member.isUnplaced) {
        if (!unplacedMembers.add(member)) continue
        pending -= member
        attaching.remove(member)?.job?.cancel()
        val last = latest.remove(member) ?: continue
        ghostOf(member, last)?.let { registrations.add(registrations.indexOf(member), it) }
      } else if (unplacedMembers.remove(member)) {
        endGhosts { it.last.identity === member }
        observeScroll()
        if (!suppressTransitions) pending += member
      }
    }
  }

  private fun endGhosts(predicate: (GlassMemberGhost) -> Boolean) {
    val ended = registrations.filterIsInstance<GlassMemberGhost>().filter(predicate)
    if (ended.isNotEmpty()) modelDirty = true
    ended.forEach {
      it.job?.cancel()
      latest.remove(it)
    }
    registrations.removeAll(ended)
  }

  private fun ghostOf(member: GlassMemberNode, last: GlassMemberSnapshot): GlassMemberGhost? {
    // An axis-aligned field rect cannot draw a rotated or scaled member's glass.
    // A Content member's glass samples its own content, which leaves with it; another member's
    // surface would draw unrelated content in its place.
    if (!isAttached || suppressTransitions || transitionsOff || member.transition == GlassMemberTransition.None || !last.translationOnly ||
      !last.layoutRect.isValidGlassMember() || !last.rect.isValidGlassMember() || last.key.input is HazeInput.Content
    ) {
      return null
    }
    // Only members that can draw now may carry a ghost or split its neighbour's run; a member whose
    // material is unpublished keeps a stale snapshot.
    val live = liveSnapshots().filterValues { it.layoutRect.isValidGlassMember() && it.rect.isValidGlassMember() }.keys
    val ordered = registrations.mapNotNull { if (it === member) last else latest[it] }
      .filter { it.identity === member || it.identity !is GlassMemberNode || it.identity in live }
    // A ghost draws through its anchor's input, so the anchor must resolve the same sources.
    val neighbour = if (member.transition == GlassMemberTransition.MatchedGeometry) resolveGlassNeighbour(last, ordered, mergeDistancePx) else null
    // A detached member has released its own renderer, so a live member with the same input draws it.
    val anchor = neighbour ?: resolveGlassBorrowedAnchor(last, ordered.filter { it.drawsSourcesOf(last) }) ?: return null
    val ghost = GlassMemberGhost(last, neighbour, anchor)
    ghost.job = animate(ghost.progress, 0f) {
      registrations.remove(ghost)
      latest.remove(ghost)
    }
    return ghost
  }

  private fun animate(progress: Animatable<Float, AnimationVector1D>, target: Float, onEnd: () -> Unit): Job {
    val systemScale = coroutineScope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val (reduced, full) = reducedMotion(memberReducedMotionPolicy, systemScale)
    // Reduced keeps a non-overshooting morph at a zero scale; System at zero snaps before reaching here.
    return coroutineScope.launch(if (reduced || full) FullMotionDurationScale else EmptyCoroutineContext) {
      progress.animateTo(target, glassTransitionSpec(memberTransitionSpec, reduced)) { memberChanged() }
      onEnd()
      memberChanged()
    }
  }

  /**
   * Notes that a member, its material or a transition changed. Every placement during a scroll
   * passes through here, so this only marks the container dirty; [recluster] runs once per frame.
   */
  fun memberChanged() {
    modelDirty = true
    placementChanged()
  }

  private fun placementChanged() {
    // A member can register before this container has coordinates; onPlaced marks it dirty then.
    if (!isAttached || refreshing || surfaceCoordinates == null) return
    // A scroll that ends before the next draw must still suppress transitions.
    observeScroll()
    reclusterPending = true
    invalidateDraw()
  }

  private fun recluster(layoutComplete: Boolean): Unit = trace(GlassTraceSection.ContainerRecluster) {
    if (!isAttached || refreshing || surfaceCoordinates == null) return@trace
    reclusterPending = false
    placementPreviousModel = null
    reclusterPasses++
    if (layoutComplete) mergeDistanceCheckPending = false
    refreshing = true
    passBounds = HashMap()
    passTransforms = HashMap()
    try {
      // Reached from a draw or a member's removal: the animated interaction and transition reads
      // below must not make that draw observe them and re-run every frame.
      Snapshot.withoutReadObservation {
        // Before reordering, which would move an unplaced lazy item's slot to the end before its ghost takes it.
        leaveOrRejoinUnplacedMembers()
        // A lazy layout parks the nodes it is about to remove at the end of its children, so the
        // pass before a removal keeps the slots from the last draw for the ghost to take.
        if (layoutComplete) orderRegistrationsByLayout()
        if (layoutComplete && !modelDirty && trace(GlassTraceSection.ContainerPlacement) { reusePlacedModel() }) return@withoutReadObservation
        if (pending.isNotEmpty()) startTransitions(liveSnapshots())
        val registered = members
        val opticalSize = glassOpticalSize(opticalSizes(registered))
        registered.forEach { member ->
          val runtime = member.binding.runtime ?: return@forEach
          val alpha = attaching[member]?.takeIf { it.neighbour == null }?.progress?.value?.coerceIn(0f, 1f) ?: 1f
          if (runtime.opticalSizeOverride == opticalSize && runtime.transitionAlpha == alpha) return@forEach
          runtime.opticalSizeOverride = opticalSize
          runtime.transitionAlpha = alpha
          // Snapshots below must not use material resolved at the previous optical size or alpha.
          runtime.refreshMemberMaterial()
        }
        var live = liveSnapshots()
        // A collapsed member keeps its last full-size snapshot, which would become its ghost when it
        // leaves. A leaving member's release pass still has valid bounds, so it keeps its departure snapshot.
        // An unplaced member's snapshot was already consumed by leaveOrRejoinUnplacedMembers.
        registered.forEach { member ->
          if (member !in live && member.binding.surface?.let { it.ownerBounds() == null } == true) latest.remove(member)
        }
        // Liveness and compatibility hold on every pass; merge distance is checked once layout is
        // complete.
        // Built at most once per stage, since transitions and ghosts alike measure to unit bounds.
        val attachBounds by lazy { glassUnitLayoutBounds(drawnSnapshots(live)) }
        val broken = attaching.filter { (member, attach) ->
          val neighbour = attach.neighbour ?: return@filter false
          val snapshot = live[member] ?: return@filter false
          val neighbourSnapshot = live[neighbour] ?: return@filter true
          if (!snapshot.canTransitionWith(neighbourSnapshot)) return@filter true
          // Placement moves members one at a time, so merge distance can be transiently wrong
          // mid-layout.
          if (snapshot.isWithinMergeDistanceOf(neighbour, live, attachBounds)) return@filter false
          if (!layoutComplete) {
            mergeDistanceCheckPending = true
            return@filter false
          }
          true
        }
        // A converted member's material changed, so its snapshot is retaken.
        if (broken.keys.map { endGrow(it) }.any { it }) live = liveSnapshots()
        // A ghost draws through its anchor's surface, so it ends once that anchor cannot draw it:
        // the anchor collapsed, left the layout, or changed input or resolved sources. An anchor valid
        // in both layout and interaction (press) space also keeps the model's optical size non-null
        // while ghosts remain. A retracting ghost also needs a neighbour it could still have chosen:
        // compatible and within the current merge distance.
        val ghostBounds by lazy { glassUnitLayoutBounds(drawnSnapshots(live)) }
        endGhosts { ghost ->
          val anchor = live[ghost.anchor]
          anchor == null || !anchor.layoutRect.isValidGlassMember() || !anchor.rect.isValidGlassMember() ||
            !anchor.drawsSourcesOf(ghost.last) ||
            anchor.key.input != ghost.last.key.input || anchor.key.expandLayerBounds != ghost.last.key.expandLayerBounds ||
            (ghost.neighbour != null && (!ghost.last.canTransitionWith(anchor) || !ghost.last.isWithinMergeDistanceOf(ghost.anchor, live, ghostBounds)))
        }
        // A transition's link only draws when it shares its neighbour's cluster, which can stop
        // holding when registrations between them change (for example a fading ghost splits a run).
        // Such a transition ends, like any other broken start condition, and the pass reclusters.
        while (true) {
          // Morphs follow what their neighbour draws now, which may itself still be growing.
          val drawn = mutableMapOf<GlassContainerParticipant, GlassMemberSnapshot>()
          val snapshots = registrations.mapNotNull { registration ->
            when (registration) {
              is GlassMemberNode -> live[registration]?.let { snapshot ->
                val attach = attaching[registration] ?: return@let snapshot
                // A fading member draws alone until it is opaque, even beside an equally faded member.
                if (attach.neighbour == null) return@let snapshot.copy(fading = true)
                val neighbour = drawn[attach.neighbour] ?: drawnSnapshot(attach.neighbour, live) ?: return@let snapshot
                val (rect, material) = snapshot.morphedFrom(neighbour, attach.progress.value)
                registration.snapshot(rect, snapshot.key, material, link = neighbour.identity).copy(
                  sourceSelection = snapshot.sourceSelection,
                  lightAlignment = lerpLightAlignment(neighbour.lightAlignment, snapshot.lightAlignment, attach.progress.value),
                )
              }
              // A ghost's neighbour is its anchor, which is live after the pruning above.
              is GlassMemberGhost -> registration.snapshot(registration.neighbour?.let { drawn[it] ?: checkNotNull(drawnSnapshot(it, live)) })
            }?.also { drawn[registration] = it }
          }
          snapshots.forEach { latest[it.identity] = it }
          // Optical size changes immediately and counts live layout rects only, never ghosts.
          val liveOpticalSize = glassOpticalSize(opticalSizes(live.keys))
          val mergeDistance = mergeDistancePx
          model = trace(GlassTraceSection.ContainerTranslate) {
            model.takeIf { mergeDistance == clusteredMergeDistance }?.translatedTo(clustered, snapshots, liveOpticalSize)
          } ?: trace(GlassTraceSection.ContainerCluster) {
            clusterGlassMembers(snapshots, mergeDistance, liveOpticalSize).also { clusteringPasses++ }
          }
          clustered = snapshots
          clusteredMergeDistance = mergeDistance
          val split = model.surfaces.flatMap { cluster ->
            cluster.members.filter { member -> member.link != null && cluster.members.none { it.identity === member.link } }
          }.map { it.identity }
          if (split.isEmpty()) break
          // A grow converted to a fade has no link, so it cannot split again and the loop ends.
          if (split.filterIsInstance<GlassMemberNode>().map { endGrow(it) }.any { it }) live = liveSnapshots()
          endGhosts { it in split }
        }
        canReusePlacement = pending.isEmpty() && attaching.isEmpty() &&
          registrations.none { it is GlassMemberGhost } && clustered.isNotEmpty() &&
          clustered.all {
            it.identity is GlassMemberNode && it.translationOnly && it.link == null && !it.fading &&
              it.rect == it.layoutRect && it.sampleLayoutRect == it.layoutRect
          }
        modelDirty = false
        if (model.overflow != overflow) {
          overflow = model.overflow
          overflow.forEach { component ->
            HazeLogger.d("GlassContainer") { "Glass component exceeds cap $MAX_GLASS_MERGED_MEMBERS by ${component.excessCount}" }
          }
        }
      }
    } finally {
      refreshing = false
      passBounds = null
      passTransforms = null
    }
  }

  /** Placement notifications certify unchanged member size, transforms and model inputs. */
  private fun reusePlacedModel(): Boolean {
    if (!canReusePlacement || mergeDistancePx != clusteredMergeDistance) return false
    val snapshots = ArrayList<GlassMemberSnapshot>(clustered.size)
    for (before in clustered) {
      val member = when (val identity = before.identity) {
        is GlassMemberNode -> identity
        is GlassMemberGhost -> return false
      }
      val bounds = member.binding.surface?.ownerBounds()?.takeIf { it.isValidGlassMember() } ?: return false
      snapshots += before.copy(rect = bounds, layoutRect = bounds, sampleLayoutRect = bounds)
    }
    val translated = model.translatedTo(clustered, snapshots, model.opticalSize) ?: return false
    placementPreviousModel = model
    placementOffset = snapshots.first().rect.topLeft - clustered.first().rect.topLeft
    snapshots.forEach { latest[it.identity] = it }
    clustered = snapshots
    model = translated
    placementReusePasses++
    return true
  }

  private fun GlassRuntimeEffect.passInteractionTransform(size: Size): HazeEffectContentTransform {
    val cache = passTransforms ?: return currentInteractionTransform(size)
    cache[this]?.takeIf { it.first == size }?.let { return it.second }
    return currentInteractionTransform(size).also { cache[this] = size to it }
  }

  private fun HazeEffectSurface.ownerBounds(): Rect? {
    val cache = passBounds ?: return boundsInOwner()
    return if (cache.containsKey(this)) cache[this] else boundsInOwner().also { cache[this] = it }
  }

  /**
   * Ends [member]'s grow, snapping it to its own shape. A grow still at its start has not drawn
   * a morphed frame, so it fades in instead of popping in at full size. Returns whether the grow
   * became a fade.
   */
  private fun endGrow(member: GlassMemberNode): Boolean {
    val attach = attaching.remove(member) ?: return false
    attach.job?.cancel()
    if (attach.neighbour == null || attach.progress.value != 0f || suppressTransitions || transitionsOff) return false
    val fade = GlassMemberAttach(null)
    attaching[member] = fade
    fade.job = animate(fade.progress, 1f) { attaching.remove(member) }
    // This pass has already applied transition alphas, so the fade starts transparent here.
    member.binding.runtime?.let {
      it.transitionAlpha = 0f
      it.refreshMemberMaterial()
    }
    return true
  }

  /**
   * The member's untransformed size, or null until it is placed or while its owner-space bounds or interaction rect
   * are degenerate, matching its exclusion from clusters. Those rects would grow with rotation or scale, so they only gate.
   */
  private fun GlassMemberNode.localSize(): Size? {
    if (!isAttached || isUnplaced) return null
    val bounds = binding.surface?.ownerBounds()?.takeIf { it.isValidGlassMember() } ?: return null
    val transform = binding.runtime?.passInteractionTransform(bounds.size)
    if (transform != null && !bounds.transformedBy(transform).isValidGlassMember()) return null
    return requireLayoutCoordinates().size.toSize()
  }

  /**
   * Each member's [localSize], except that a run of consecutive members sharing a non-null group
   * key counts once, at the size of the union of their layout rects. A member whose merge key
   * differs from the run's first, apart from optics resolved from the optical size and transition
   * alpha, draws apart from it, so it starts a run of its own. Fading and pressed members stay in
   * their run, so the optical size does not jump when a fade ends or a press starts.
   */
  private fun opticalSizes(nodes: Collection<GlassMemberNode>): List<Size> {
    val owner = surfaceCoordinates
    val sizes = mutableListOf<Size>()
    var runFirst: GlassMemberNode? = null
    var runBounds: Rect? = null
    for (node in nodes) {
      val size = node.localSize() ?: continue
      val key = node.groupKey
      // A rotated or scaled member leaves the drawn group, so it counts alone like an ungrouped one.
      val bounds = if (key != null && owner != null && node.hasTranslationOnlyTransform(owner)) node.binding.surface?.ownerBounds() else null
      val current = runBounds
      if (bounds == null) {
        runFirst = null
        runBounds = null
        sizes += size
      } else if (current != null && runFirst != null && key == runFirst.groupKey && node.drawsWithGroupOf(runFirst)) {
        val union = listOf(current, bounds).union()
        runBounds = union
        sizes[sizes.lastIndex] = union.size
      } else {
        runFirst = node
        runBounds = bounds
        sizes += size
      }
    }
    return sizes
  }

  private fun GlassMemberNode.drawsWithGroupOf(first: GlassMemberNode): Boolean {
    val runtime = binding.runtime
    val firstRuntime = first.binding.runtime
    val key = binding.key
    val firstKey = first.binding.key
    // Optics resolved from the optical size itself, and the transition part of alpha, never split a run.
    return runtime != null && firstRuntime != null && key != null && firstKey != null &&
      runtime.styleAlpha == firstRuntime.styleAlpha &&
      key.copy(resolvedOptics = firstKey.resolvedOptics, alpha = firstKey.alpha) == firstKey
  }

  private fun liveSnapshots(): Map<GlassMemberNode, GlassMemberSnapshot> = members.mapNotNull { member ->
    if (member.isUnplaced) return@mapNotNull null
    val binding = member.binding
    val layoutRect = binding.surface?.ownerBounds() ?: return@mapNotNull null
    val key = binding.key ?: return@mapNotNull null
    val material = binding.material ?: return@mapNotNull null
    member to member.snapshot(layoutRect, key, material).copy(sourceSelection = checkNotNull(binding.surface).inputSelection())
  }.toMap()

  /** [layoutRect] is the member's layout rect, or its transition rect while it animates. */
  private fun GlassMemberNode.snapshot(layoutRect: Rect, key: GlassMergeKey, material: ResolvedGlassStyle, link: GlassContainerParticipant? = null): GlassMemberSnapshot {
    val owner = checkNotNull(surfaceCoordinates)
    // Interaction transforms are draw-time scales, applied after the transition rect.
    val transform = binding.runtime?.passInteractionTransform(layoutRect.size)
    val rect = transform?.let { layoutRect.transformedBy(it) } ?: layoutRect
    // A merged member is one rounded rect with one circular light, so unequal axes draw standalone.
    val uniformScale = transform == null || abs(transform.scaleX - transform.scaleY) < 1e-4f
    return GlassMemberSnapshot(
      this, rect, key, material, uniformScale && hasTranslationOnlyTransform(owner), layoutRect, link,
      groupKey = groupKey, shape = binding.runtime?.shape,
      interactionTransform = transform?.takeUnless { it == HazeEffectContentTransform.Identity },
      transformPivot = binding.runtime?.interactionTransformPivot ?: GlassTransformPivot.Pointer,
      lightAlignment = binding.runtime?.lightPosition ?: Alignment.Center,
    )
  }

  /** [unitBounds] is [glassUnitLayoutBounds] of [drawnSnapshots], which callers build once per stage. */
  private fun GlassMemberSnapshot.isWithinMergeDistanceOf(
    neighbour: GlassMemberNode,
    live: Map<GlassMemberNode, GlassMemberSnapshot>,
    unitBounds: Map<GlassContainerParticipant, Rect>,
  ): Boolean {
    val drawn = drawnSnapshot(neighbour, live) ?: return false
    if (isGroupedWith(drawn)) return true
    // A group counts as one member, so measure to its unit's bounds. A growing neighbour can
    // overshoot away from its own layout rect, which stays as near as it was.
    val unit = unitBounds[neighbour] ?: drawn.layoutRect
    return minOf(glassMemberGap(layoutRect, unit), glassMemberGap(layoutRect, live.getValue(neighbour).layoutRect)) < mergeDistancePx
  }

  /** Every registration's snapshot as drawn now, in order. */
  private fun drawnSnapshots(live: Map<GlassMemberNode, GlassMemberSnapshot>): List<GlassMemberSnapshot> =
    registrations.mapNotNull { if (it is GlassMemberNode) drawnSnapshot(it, live) else latest[it] }

  /** What [member] draws now: a member growing out of its neighbour is at its last morphed shape. */
  private fun drawnSnapshot(member: GlassMemberNode, live: Map<GlassMemberNode, GlassMemberSnapshot>): GlassMemberSnapshot? =
    live[member]?.let { snapshot -> latest[member]?.takeIf { attaching[member]?.neighbour != null } ?: snapshot }

  private fun startTransitions(live: Map<GlassMemberNode, GlassMemberSnapshot>) {
    val ordered = drawnSnapshots(live)
    // Members appearing in this pass are not visible yet, so none can grow out of another.
    val appearing = pending.toSet()
    for (member in pending.toList()) {
      val snapshot = live[member] ?: continue
      pending -= member
      if (suppressTransitions || transitionsOff || member.transition == GlassMemberTransition.None) continue
      val neighbour = if (member.transition == GlassMemberTransition.MatchedGeometry) resolveGlassNeighbour(snapshot, ordered, mergeDistancePx, excluded = appearing) else null
      val attach = GlassMemberAttach(neighbour)
      attaching[member] = attach
      attach.job = animate(attach.progress, 1f) { attaching.remove(member) }
    }
  }

  // A release outside draw (releaseMember, remove) still notifies; the renderer's own slots do not.
  override fun onSurfaceChanged(surface: HazeEffectSurface) {
    if (!reconciling) memberChanged()
  }
  override fun onSurfacePlacementChanged(surface: HazeEffectSurface) {
    if (!reconciling) placementChanged()
  }
  override fun onSurfaceReleased(surface: HazeEffectSurface) {
    if (!reconciling) memberChanged()
  }
  override fun canComposeNativeSurfaces(bounds: Rect): Boolean = renderer.canComposeNativeSurfaces(bounds)

  override fun ContentDrawScope.draw() {
    if (reclusterPending || mergeDistanceCheckPending || (surfaceCoordinates != null && trace(GlassTraceSection.ContainerLayoutOrder) { layoutOrderChanged() })) recluster(layoutComplete = true)
    // A detached node (deactivated reusable content) can still be drawn once more.
    val layer = children ?: return
    drawHazeEffectSurfaces(
      this@GlassContainerNode,
      {
        // Recording the children can publish a member's first material, which would otherwise
        // reach the model a frame late.
        if (reclusterPending) recluster(layoutComplete = true)
        reconciling = true
        try {
          renderer.reconcile()
        } finally {
          reconciling = false
        }
      },
      layer,
    )
    suppressTransitions = false
  }

  override fun onDetach() {
    // Releasing member surfaces below notifies memberChanged; without coordinates it returns early,
    // so no later pass restores the overrides this resets.
    surfaceCoordinates = null
    membersClaimed = false
    renderer.release()
    // Detaching cancels coroutineScope, so transitions end here without completing.
    members.forEach {
      it.binding.surface?.relocateTo(null)
      it.binding.runtime?.opticalSizeOverride = null
      it.binding.runtime?.transitionAlpha = 1f
    }
    registrations.clear()
    pending.clear()
    unplacedMembers.clear()
    attaching.clear()
    latest.clear()
    reclusterPending = false
    modelDirty = true
    canReusePlacement = false
    placementPreviousModel = null
    model = GlassClusterModel(emptyList(), null, emptyList())
    clustered = emptyList()
    clusteredMergeDistance = Float.NaN
    suppressTransitions = true
    children?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
    children = null
  }
}

/**
 * Grows this rect to contain every rect it can scale to at [maxScale]. A [GlassTransformPivot.Pointer]
 * pivot can sit at either edge, so it grows each side by the full growth; a center pivot by half.
 */
internal fun Rect.inflatedForInteractionScale(maxScale: Float, pivot: GlassTransformPivot): Rect {
  if (maxScale <= 1f) return this
  val fraction = if (pivot == GlassTransformPivot.Center) (maxScale - 1f) / 2f else maxScale - 1f
  val dx = width * fraction
  val dy = height * fraction
  return Rect(left - dx, top - dy, right + dx, bottom + dy)
}

/** Scales this rect about the transform's pivot, which is relative to the rect's top-left. */
internal fun Rect.transformedBy(transform: HazeEffectContentTransform): Rect {
  val pivot = topLeft + transform.pivot
  return Rect(
    left = pivot.x + (left - pivot.x) * transform.scaleX,
    top = pivot.y + (top - pivot.y) * transform.scaleY,
    right = pivot.x + (right - pivot.x) * transform.scaleX,
    bottom = pivot.y + (bottom - pivot.y) * transform.scaleY,
  )
}
