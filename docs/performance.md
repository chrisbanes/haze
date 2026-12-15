# Performance

Start with Haze's defaults, then tune the effects that cause problems on your screen. Check
scrolling, transitions, and visual quality together: a setting is useful only if the screen still
looks right and feels smooth.

## Start with the defaults

Use [`HazePerformanceMode.Default`][HazePerformanceMode.Default] for built-in Blur and Glass, and start Glass with
[`GlassStyle.regular`][GlassStyle.regular]. `Default` selects the fixed `Balanced` profile. Custom effects use
[`HazeSampling.Default`][HazeSampling.Default].

Build the complete screen before choosing overrides. The area covered by effects, their number,
and the content moving behind them all affect the cost.

<a id="measure-on-target-devices"></a>

## Measure your screen

Use a release-like build on physical devices, including the slowest devices you support. Test
scrolling, transitions, and the first appearance of an effect. For interactive Glass surfaces,
also test hover, focus, and press responses.

Change one setting at a time. Keep device conditions and refresh rate consistent, then repeat the
same interaction. Look for fewer missed frame deadlines and smoother motion without an
unacceptable loss of detail.

On Android, [Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview)
can measure these interactions. Frame overrun tells you whether frames finish before their
deadline; positive values indicate misses. CPU frame duration helps assess UI-thread and
RenderThread cost, but does not directly measure GPU shader time. Check both metrics before
deciding that a change helped.

<a id="common-cost-drivers"></a>

## If frames are slow

Try these changes in order, measuring after each:

1. **Reduce the affected area.** Apply the effect only where it is visible. Smaller surfaces
   process less content.
2. **Reduce unnecessary effects.** Remove effects that add little to the design. Where the design
   allows it, compare one shared surface with several independent surfaces.
3. **Try a lower quality setting.** Test `Performance`, then increase quality if the result looks
   too soft or pixelated. See [Choose a performance mode](#performance-mode).
4. **Simplify the styling.** Try uniform blur in place of progressive blur, or reduce Glass
   features such as Full chromatic aberration. Keep the simpler style if the visual difference
   does not justify the cost.
5. **Keep unrelated animation out of captured sources.** With [`HazeInput.Sources`][HazeInput.Sources], move animation
   outside the [`hazeSource`][hazeSource] subtree when the effect does not need to include it.

<a id="stable-and-changing-sources"></a>

A stable source can reuse captured and processed output. Scrolling or animated backgrounds need
fresh input, so always test those interactions as well as stationary content.

## Low-end Android devices and first-draw stalls

In tests on a 2 GB Android 12 (API 31) emulator, frozen frames (over 700 ms) occurred only when
Blur or Glass first drew after a cold start. A Glass trace showed the RenderThread compiling
shaders during those frames. With no background-app load, `MemAvailable` stayed at 729–797 MiB
and there were no low-memory kills or trim callbacks, so memory pressure didn't cause these stalls
on the emulator.

Since Haze 2.2.0, the hardware-accelerated Glass fallback on Android 12 and 12L can blur captured
content. In one post-2.2.0 build, enabling fallback blur added roughly 100–300 ms to first-draw
frames with nine Glass surfaces or a Glass container. Disabling it in the same build restored
2.1.0's scrim-only fallback.

The emulator used SwiftShader, which runs GPU work on the host CPU, so the timings apply only
to that setup. The low-RAM flag was unset and GPU memory couldn't be measured. Every cold launch
recompiled shaders because the cache didn't persist. With a persistent cache, the cost may fall
mostly on the first launch after an install or update. Haze hasn't checked stall duration or cache
persistence on physical low-RAM devices, or run this test on API 34.

- For slow scrolling or animation once the effect is visible, try `HazePerformanceMode.Performance`.
  See [Choose a performance mode](#performance-mode). Haze hasn't measured whether it shortens
  first-draw stalls.
- If you've enabled `inputSharing` and memory is tight, limit the number of active
  [shared sources](#input-sharing). On a Pixel 8a, each active full-screen shared source added
  about 25–33 MiB of peak GPU memory.
- For first-draw stalls on Android 12 and 12L, try fewer Glass surfaces. If heavier effects still
  stall, have your app skip them on devices it classifies as low-end using a RAM threshold or
  [`ActivityManager.isLowRamDevice()`](https://developer.android.com/reference/android/app/ActivityManager#isLowRamDevice()).

<a id="input-sharing"></a>

## Share one source render between effects

By default, each effect that samples a [`hazeSource`][hazeSource] through
[`HazeInput.Sources`][HazeInput.Sources] replays the source's content whenever it changes. A
busy source, such as a feed with playing video, then costs more for every effect over it.

The experimental `inputSharing` parameter changes that on Android. While sharing is active, the
source renders once into an offscreen layer, and the window and every effect draw from that layer
instead of replaying the source. The activation rules are
[`HazeInputSharing`][HazeInputSharing]'s: `Never` is the default, `Auto` shares on Android once
two or more effects sample the source, and `Always` shares once one does. Only Android reuses a
render. On Desktop, iOS and Web, `Always` applies the clipping and an offscreen pass without
reuse, so the source is still replayed for each effect, and it can cost more than `Never`. Haze
has not measured that path.

Sharing has two costs:

- **Clipping.** While sharing is active, the source's drawing is clipped to its layout bounds,
  expanded by `inputSharingOutsets`, both on screen and in effects. Anything drawn beyond that is
  not shown. Outsets don't change the source's layout size or position, and they have no effect
  while sharing is inactive, when the source draws normally again, overflow included.
- **Memory.** On a Pixel 8a, each active full-screen source added about 25–33 MiB of peak GPU
  memory, more than one source-sized RGBA8 buffer. The benchmark did not isolate the cause, so
  budget well above one source-sized buffer per shared source.

`Auto` re-decides on every draw (Android only). As effects come and go, crossing between one and
two consumers allocates or frees the source-sized layer and turns the overflow clipping on or off.
Use `Always` for a source that draws outside its bounds.

Count each member of a Glass container, not each cluster, when you judge whether `Auto` shares.
Every member is its own consumer, even when its cluster samples the source once, so two members
over one source are enough.

`inputSharing` is experimental, so opt in with `@OptIn(ExperimentalHazeApi::class)`. For a source
that stays inside its bounds, the default zero outsets are enough:

```kotlin
Modifier.hazeSource(state, inputSharing = HazeInputSharing.Auto)
```

If the source draws outside its bounds, for example a card with a shadow that reaches 4 dp to each
side and 16 dp below it, declare that on each edge. The edges are absolute and don't flip in a
right-to-left layout, so adjust them for the layout direction:

```kotlin
Modifier.hazeSource(
  state = state,
  inputSharing = HazeInputSharing.Auto,
  inputSharingOutsets = LayerOutsets(left = 4.dp, top = 0.dp, right = 4.dp, bottom = 16.dp),
)
```

Start with `Never`, and try sharing when the RenderThread spends its time replaying a source that
several effects sample. Compare both settings with the same interaction on your target devices:
look at CPU frame duration and frame overrun, at peak GPU memory, and at whether the clipped
edges still look right. CPU frame duration does not measure GPU work, and the offscreen layer is
re-rendered whenever the source changes, which adds GPU work while a source scrolls or animates.

In Haze's nested-source benchmark, sharing the inner feed source cut its replays from seven per
frame to one. On a Pixel 8a, that lowered P90 CPU frame duration by 2–6% and mean `DrawFrames`
time by 6–8%. Each active source added about 25–33 MiB of peak GPU memory. The P90 gains
were 0.15–0.50 ms, comparable to the variation between passes of up to 0.42 ms, and sharing the
outer source as well usually gave a smaller gain. This is one device and one synthetic feed, and
the benchmark measured no GPU time, so it does not predict your screen. See
[the measurements and their limits](benchmark-results.md#input-sharing).

<a id="input-scale"></a>
<a id="performance-mode"></a>
<a id="performance-modes"></a>
<a id="choosing-a-fixed-quality-level"></a>

## Choose a performance mode

[`HazePerformanceMode`][HazePerformanceMode] controls the quality and rendering cost of built-in Blur and Glass. Choose
based on the problem you can see:

| What you need | What to try |
| --- | --- |
| A starting point for most screens | `Default` (`Balanced`). |
| Lower rendering cost | `Performance`; check for softer or more pixelated detail. |
| A consistent middle quality setting | `Balanced`. |
| Sharper detail | `Quality`; check scrolling and transitions for missed deadlines. |
| A specific fixed quality setting | `Fixed(qualityFraction)`, after comparing the named modes. |

For example, to try a lower-cost Blur setting with an existing source input:

```kotlin
Modifier.hazeBlur(
  input = HazeInput.Sources(hazeState),
  performanceMode = HazePerformanceMode.Performance,
)
```

The same `performanceMode` parameter is available on [`hazeGlass`][hazeGlass]. To set a mode for a whole
subtree, provide [`LocalHazePerformanceMode`][LocalHazePerformanceMode]; an explicit `performanceMode` argument overrides it.

`Performance`, `Balanced`, and `Quality` correspond to `Fixed(0f)`, `Fixed(0.5f)`, and
`Fixed(1f)`. The fraction describes quality, not a percentage reduction in rendering time.

On Android, modes below `Balanced` also refract and light continuous Glass corners as circular
corners of the same radius, while the silhouette stays exact. For four merged continuous surfaces
on a Pixel 8a under controlled CPU placement, that left about 1.2–1.6 ms more frame headroom in
`Performance` ([details](benchmark-results.md#continuous-corner-optics)).

On Android, modes below `Quality` also blur a reduced copy of the backdrop for wide Glass blurs,
as the platform blur does internally, but in fewer render passes; lower quality fractions reduce
the copy further. For nine Glass surfaces on a Pixel 6, `Balanced` used about 21% less CPU frame
time at P90 ([details](benchmark-results.md#glass-blur-passes-and-source-capture)). `Quality`, and
Glass with refraction detail enabled, keep the platform blur; custom optics with a wide blur can set
`refractionDetailIntensity = 0f` to use the reduced copy.

!!! note "Measured quality trade-offs"

    In a two-pass test on a Pixel 8a (Android 17, 60 Hz, fixed-performance mode) with a changing
    background, Glass `Balanced` left about **8.1 ms** of frame-deadline headroom at P90 and
    `Performance` about **9.1 ms**, compared with **7.0 ms** for `Quality`. Glass `Performance`
    used about **14% less peak GPU memory** than `Quality` in both stable and changing-background
    tests, comparing each method's peak-memory median. Each method ran eight measured iterations
    in each pass. These are reference points, not guaranteed savings or a universal mode ranking.
    See the [full mode comparison and its
    limits](benchmark-results.md#performance-mode-calibration).

Keep a fixed override only when repeated measurements and visual checks show a useful benefit.
A lower quality setting does not guarantee a lower CPU frame time in every workload.

<a id="effect-specific-guidance"></a>

## Blur

If you only need to fade an effect's opacity, use a mask instead of progressive blur.
Progressive blur is useful when the blur intensity itself needs to vary across the surface.
See [Progressive Blur and masks](blur/usage.md#progressive-blur-and-masks).

Keep `expandLayerBounds` enabled unless a measured improvement justifies changing it. It lets
source-backed Blur sample surrounding content near the edges. Disabling it reduces the capture
area but can change the edge appearance. See the
[modifier example](blur/usage.md#performance-mode-and-layer-expansion).

## Glass

Start with `GlassStyle.regular` and add optical features only where they improve the design.
If Glass is expensive, compare simpler blur and chromatic aberration settings at the sizes and
effect counts your screen actually uses.

Check an effect's first appearance separately from its ongoing animation: smooth scrolling does
not rule out a pause when a Glass surface is first created. Include lighting, refraction, and
transform changes during interaction in your measurements.

Use a [Glass container](effects/glass/containers.md) only where surfaces should merge. A merged
cluster draws one larger surface that covers its members and the bridges between them, so
measure clustered screens against independent surfaces before adopting them. A container also
shares one optical size, so one large member changes the diffusion of the small members next to
it.

On a Pixel 8a (Android 17, 60 Hz, fixed-performance mode), in two passes run in opposite orders,
merging two nearby Regular Glass surfaces into one cluster over a changing source left about 4.0 ms
less frame deadline margin at P90 and used about 3.5% more peak GPU memory than drawing them
independently, with CPU frame duration P90 within the spread between passes (4.66 against 4.56 ms).
Members resting between half and the full merge distance left about 1.2 ms less margin again, and
pressing a merged member raised CPU frame duration P90 by about 1.8 ms.

A container around a dense scrolling grid cost more. With 40–45 visible members, its CPU frame
duration P90 was about 1.6 ms above the same grid of independent members, and neither met the
60 Hz deadline ([conditions and limits](benchmark-results.md#glass-containers)).

For styling examples, see the [Glass overview](effects/glass/index.md).

<a id="backdrop-input"></a>

## Backdrop versus Sources

[`HazeInput.Backdrop`][HazeInput.Backdrop] lets built-in Blur and Glass use pixels already drawn behind them in the
current window. On supported Android devices it can filter those pixels directly, without marking
the background with `hazeSource`.

Pass a [`HazeState`][HazeState] or `HazeInput.Sources` to `Backdrop` and keep the `hazeSource` setup if the
effect must work when native rendering is unavailable, including on other platforms or after a
native failure. Without captured sources, the fallback has no background content to process.

Use explicit `HazeInput.Sources` when you need to select particular captured content. Native
Backdrop uses the combined earlier pixels in the same window; it cannot include later drawing
or content from another dialog, popup, or window. See [Explicit inputs](core-concepts.md#explicit-inputs)
for examples.

!!! warning "Experimental native Backdrop"

    Native rendering requires a hardware-accelerated window on Android 17 (full SDK 37.2) or later and
    is disabled by default. Set `HazeFeatureFlags.isPlatformBackdropEnabled = true` before the
    effect is first composed to make it eligible. Unsupported configurations use source fallback.
    See [Android window backdrops](core-concepts.md#android-window-backdrops).

Compare native Backdrop with Sources before enabling it for performance reasons. Sources can
reuse processed output when their input is stable; native Backdrop filters window pixels again
when the effect draws.

!!! note "Measured Backdrop cost"

    On a Pixel 8a (Android 17, 60 Hz), native Backdrop had **23–46% higher CPU frame P90** than
    Sources in the tested single-surface Glass workloads. Those figures are based on two passes in
    opposite orders at `Quality`, with eight iterations per method per pass. Native rendering can
    simplify setup, but these tests did not show a CPU performance benefit for Glass.
    See the [full Backdrop comparison](benchmark-results.md#native-android-backdrop).

<a id="performance-measurements"></a>

The [benchmark results](benchmark-results.md) contain the complete tables and test conditions.
Use them as reference points when measuring your own screen.

[GlassStyle.regular]: api/haze-glass/dev.chrisbanes.haze.glass/-glass-style/-companion/regular.html
[hazeGlass]: api/haze-glass/dev.chrisbanes.haze.glass/haze-glass.html
[HazeInput.Backdrop]: api/haze/dev.chrisbanes.haze/-haze-input/-backdrop/index.html
[HazeInput.Sources]: api/haze/dev.chrisbanes.haze/-haze-input/-sources/index.html
[HazePerformanceMode]: api/haze/dev.chrisbanes.haze/-haze-performance-mode/index.html
[HazePerformanceMode.Default]: api/haze/dev.chrisbanes.haze/-haze-performance-mode/-companion/-default.html
[HazeSampling.Default]: api/haze/dev.chrisbanes.haze/-haze-sampling/-companion/-default.html
[hazeSource]: api/haze/dev.chrisbanes.haze/haze-source.html
[HazeInputSharing]: api/haze/dev.chrisbanes.haze/-haze-input-sharing/index.html
[HazeState]: api/haze/dev.chrisbanes.haze/-haze-state/index.html
[LocalHazePerformanceMode]: api/haze/dev.chrisbanes.haze/-local-haze-performance-mode.html
