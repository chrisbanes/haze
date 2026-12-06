# Blur usage

[`Modifier.hazeBlur`][hazeBlur] takes an input, which decides what gets blurred, and a Style, which decides how
it looks.

## Choosing the input

| Requirement | Input | What it blurs |
| --- | --- | --- |
| Blur whatever is behind a surface | `HazeInput.Backdrop(hazeState)` | Content drawn earlier in the same window, using your [`hazeSource`][hazeSource] content where native backdrop rendering isn't used. |
| Control exactly which sources are blurred | `HazeInput.Sources(hazeState)` | Content marked with selected `hazeSource` modifiers. |
| Blur the modifier's own content | [`HazeInput.Content`][HazeInput.Content] | The composable's own content. |

Use `Backdrop` for most cases.

## Source-backed Blur

```kotlin
val hazeState = rememberHazeState()
val style = HazeMaterials.thin()

Box {
  LazyColumn(
    modifier = Modifier
      .fillMaxSize()
      .hazeSource(hazeState),
  ) {
    // Content
  }

  TopAppBar(
    modifier = Modifier.hazeBlur(
      input = HazeInput.Sources(hazeState),
      style = style,
    ),
  )
}
```

[`HazeInput.Sources`][HazeInput.Sources] also controls which sources are used and what is shown while they are
unavailable. The default, `KeepLastFrame`, avoids an empty flash during source transitions, but the
retained output is not guaranteed to be an exact copy of the last frame (see
[Core concepts](../core-concepts.md)). Use `ClearWhenUnavailable` for privacy-sensitive content:

```kotlin
Modifier.hazeBlur(
  input = HazeInput.Sources(
    state = hazeState,
    retention = HazeSourceRetention.ClearWhenUnavailable,
  ),
)
```

## Own-content Blur

Use `HazeInput.Content` when the modifier's own content is the input:

```kotlin
Image(
  modifier = Modifier.hazeBlur(
    input = HazeInput.Content,
    style = HazeMaterials.thin(),
  ),
)
```

### Compared with Compose's Modifier.blur { #compose-modifier-blur }

Compose 1.13 adds progressive blur to [`Modifier.blur`][compose-blur]. A `BlurRadiusSpec` can vary the
radius with a linear or radial gradient, or with a shader. Like `HazeInput.Content`, it blurs the
composable's own content, not what is behind it.

| | `Modifier.blur` with a `BlurRadiusSpec` | `HazeInput.Content` |
| --- | --- | --- |
| What gets blurred | The composable's own content. | The composable's own content. |
| Android 13+ (API 33+) | Uniform and progressive blur. | Uniform and progressive Blur. |
| Android 12 & 12L (API 31–32) | Uniform blur. A gradient or shader spec is ignored, so the content draws unblurred. | Uniform and progressive Blur. Only linear progressive Blur in a full-resolution performance mode varies its strength. Other modes and non-linear progressive types blend blurred and unblurred content with a gradient mask. See [Android 12 & 12L](platforms.md#android-12-12l). |
| Android 11 and below | Ignored, so the content draws unblurred. | A translucent scrim by default. Blur is experimental and opt-in, and progressive Blur uses a gradient mask. See [Android 11 and below](platforms.md#android-11-and-below). |
| Desktop, iOS, macOS, and Web | In Compose Multiplatform 1.13.0, every `BlurRadiusSpec` draws the content unblurred ([CMP-10799][cmp-10799]). | Supported. |
| Tint, noise, and masks | Not available. | Part of [`HazeBlurStyle`][HazeBlurStyle]. |
| Styling | Configured separately. | Shares `HazeBlurStyle` and materials with backdrop Blur. |

Use `Modifier.blur` when:

- your app only needs the blur on Android 13 and newer, or can show unblurred content elsewhere;
- you don't need tint, noise, or masks;
- you'd rather use Compose's own API than a Haze modifier.

Use `HazeInput.Content` when:

- you need progressive Blur on Android 12 and 12L, opt-in Blur on Android 11 and below, or Blur on
  Desktop, iOS, macOS, or Web;
- you want tint, noise, or masks;
- you want own-content Blur to share a style with backdrop Blur.

For more on Compose's progressive blur, see [this post][compose-progressive-blur-post].

## Android window-backdrop Blur

On Android 17 (full SDK 37.2) or later, [`HazeInput.Backdrop`][HazeInput.Backdrop] can blur the window backdrop natively. This is
experimental and off by default. Enable it before the Blur modifiers you want to affect are
attached:

```kotlin
HazeFeatureFlags.isPlatformBackdropEnabled = true

Modifier.hazeBlur(
  input = HazeInput.Backdrop(hazeState),
  style = HazeMaterials.thin(),
)
```

Enabling the flag makes native rendering possible, not guaranteed. On other platforms, older
Android releases, a software canvas, or if native rendering fails, Haze uses your `hazeSource`
content instead; switching can take one frame. Changing the flag only affects modifiers attached
afterwards.

Native rendering blurs content drawn earlier in the same window. It can't see content drawn later,
or content in another dialog, popup, or window, and [`HazePerformanceMode`][HazePerformanceMode] doesn't reduce its
resolution. Use `HazeInput.Sources` when you need exact source selection, content from another
window, or a retention policy.

Set `HazeLogger.enabled = true` to log which path is chosen. A later release may enable native
rendering by default.

## Enabling Blur

Blur is enabled by default on Android 12 and newer and on all other platforms. On Android 11 and
below, Haze draws a translucent scrim instead unless you enable Blur (see
[Platforms](platforms.md#android-11-and-below)). To override the default, set `blurEnabled` in a
Style:

```kotlin
Modifier.hazeBlur(
  input = HazeInput.Backdrop(hazeState),
  style = HazeBlurStyle {
    blurEnabled(true)
  },
)
```

When Blur is disabled, Haze draws `fallbackColorEffect` instead.

## Replayable Styles

A [`HazeBlurStyle`][HazeBlurStyle] is a list of property writes:

```kotlin
val style = HazeBlurStyle {
  blurEnabled(true)
  blurRadius(20.dp)
  noiseFactor(0.15f)
  backgroundColor(Color.Black)
  colorEffects(
    listOf(
      HazeColorEffect.tint(Color.White.copy(alpha = 0.12f)),
    ),
  )
  fallbackColorEffect(HazeColorEffect.tint(Color.Black.copy(alpha = 0.7f)))
  alpha(1f)
  mask(null)
  progressive(null)
  blurredEdgeTreatment(BlurredEdgeTreatment.Rectangle)
}
```

Haze applies Styles in this order:

1. [`HazeBlurDefaults.style`][HazeBlurDefaults.style]
2. [`LocalHazeBlurStyle`][LocalHazeBlurStyle]
3. The explicit `hazeBlur` Style

The last write to a property wins, both across tiers and within a Style chain:

```kotlin
val compact = HazeMaterials.thin().then {
  blurRadius(12.dp)
  noiseFactor(0f)
}
```

Properties a Style doesn't write keep their inherited value. The block runs each time a node
resolves its Style, under snapshot observation: a change to snapshot state the block reads, such as
an animated value, updates the node on the next frame without recomposition.

```kotlin
val radius by animateDpAsState(if (expanded) 24.dp else 0.dp)
val style = remember { HazeBlurStyle { blurRadius(radius) } }
```

Only snapshot state schedules an update. A plain captured value, or a `MutableList` you mutate, does
not. A remembered block keeps what it captured, so give `remember` keys or use
`rememberUpdatedState` for non-state inputs that change. The built-in presets compare by value, so
calling a preset again with the same inputs yields an equal Style and does not update nodes.

`colorEffects` copies the list you pass each time the block runs, so mutating your list afterwards
does not schedule an update. An empty list clears inherited color effects:

```kotlin
val noColorEffects = HazeBlurStyle {
  colorEffects(emptyList())
}
```

## Progressive Blur and masks

Progressive Blur varies intensity across the surface:

```kotlin
val progressiveStyle = HazeBlurStyle {
  progressive(
    HazeProgressive.verticalGradient(
      startIntensity = 1f,
      endIntensity = 0f,
    ),
  )
}
```

On Android 13 and newer and on Skiko platforms, Progressive Blur samples at most 150 px either side
of each pixel, measured in the effect's own pixels (after density and input scaling). Where the
blur radius exceeds that, the kernel is truncated, so raising the radius further adds little blur.
Older Android versions do not use this shader, so the limit does not apply there.

A mask fades the effect's opacity instead, and is usually cheaper:

```kotlin
val maskedStyle = HazeBlurStyle {
  mask(
    Brush.verticalGradient(
      colors = listOf(Color.Black, Color.Transparent),
    ),
  )
}
```

The two can be combined. Progressive Blur varies the intensity first, then the mask fades the
complete result, so fully transparent mask regions show no effect:

```kotlin
val maskedProgressiveStyle = HazeBlurStyle {
  progressive(HazeProgressive.horizontalGradient())
  mask(
    Brush.verticalGradient(
      colors = listOf(Color.Black, Color.Transparent),
    ),
  )
}
```

On Android 12L and below, progressive Blur is approximated (see [Platforms](platforms.md)).

<a id="performance-mode"></a>

## Performance mode and layer expansion

Performance mode and layer expansion are `hazeBlur` parameters, not Style properties:

```kotlin
Modifier.hazeBlur(
  input = HazeInput.Sources(hazeState),
  style = style,
  performanceMode = HazePerformanceMode.Default,
  expandLayerBounds = true,
)
```

See the [performance guide](../performance.md#performance-mode) for choosing a mode, and
[Blur guidance](../performance.md#blur) for when to change `expandLayerBounds`. Measured results
are in the [benchmark results](../benchmark-results.md#performance-mode-calibration).

[hazeBlur]: ../api/haze-blur/dev.chrisbanes.haze.blur/haze-blur.html
[HazeBlurDefaults.style]: ../api/haze-blur/dev.chrisbanes.haze.blur/-haze-blur-defaults/style.html
[HazeBlurStyle]: ../api/haze-blur/dev.chrisbanes.haze.blur/-haze-blur-style/index.html
[HazeInput.Backdrop]: ../api/haze/dev.chrisbanes.haze/-haze-input/-backdrop/index.html
[HazeInput.Content]: ../api/haze/dev.chrisbanes.haze/-haze-input/-content/index.html
[HazeInput.Sources]: ../api/haze/dev.chrisbanes.haze/-haze-input/-sources/index.html
[HazePerformanceMode]: ../api/haze/dev.chrisbanes.haze/-haze-performance-mode/index.html
[hazeSource]: ../api/haze/dev.chrisbanes.haze/haze-source.html
[LocalHazeBlurStyle]: ../api/haze-blur/dev.chrisbanes.haze.blur/-local-haze-blur-style.html
[cmp-10799]: https://youtrack.jetbrains.com/issue/CMP-10799
[compose-blur]: https://developer.android.com/reference/kotlin/androidx/compose/ui/draw/blur.modifier
[compose-progressive-blur-post]: https://chrisbanes.me/posts/compose-progressive-blur/
