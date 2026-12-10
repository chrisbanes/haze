# Glass

A refraction-driven Glass effect that combines refraction, depth blur, tint, Fresnel/ambient lift, and specular highlights with optional rounded shapes and dispersion.

![type:video](../../media/glass.mp4)

## Download

Glass is published to Maven Central starting with Haze `2.0.0-alpha04`. Use the same version for
the core and Glass artifacts:

```kotlin
dependencies {
    implementation("dev.chrisbanes.haze:haze:<version>")
    implementation("dev.chrisbanes.haze:haze-glass:<version>")
}
```

For unreleased changes, follow the [snapshot build instructions](../../using-snapshot-version.md) and
use the same snapshot version for both artifacts.

### Material 3

Add the optional Material 3 integration when a Glass surface should use the current theme surface
color:

```kotlin
dependencies {
  implementation("dev.chrisbanes.haze:haze-glass-material3:<version>")
}
```

[`material3()`][material3] uses `MaterialTheme.colorScheme.surface` as its background color. Pass
`containerColor` to use a different color. It leaves the tint unset unless you pass one. It is
composable, so the Style follows theme changes when the call site recomposes.

Material 3 supplies only colors. Regular picks its light or dark response from the system
appearance, not from `MaterialTheme`; Clear uses its light response in both appearances. Neither
requires Material 3.

`material3()` is named in lower case because it applies to an existing Style; `HazeBlurStyle.Material3()`
creates one. A `Color.Unspecified` `tint` is not treated as null: the Style rejects it when it is
evaluated, so pass null to omit the tint.

Apply Material 3 to a built-in or custom Style with `material3()`. The Material 3 colors are
written first, so the receiver Style can override either:

```kotlin
val regular = GlassStyle.regular.material3()
val clear = GlassStyle.clear.material3(tint = Color.White.copy(alpha = 0.16f))

val custom = remember {
  GlassStyle { optics(GlassOptics.regular.copy(refractionStrength = 0.8f)) }
}
Modifier.hazeGlass(
  input = HazeInput.Backdrop(hazeState),
  style = custom.material3(tint = Color.White.copy(alpha = 0.16f)),
)
```

Call it on [`GlassStyle`][GlassStyle] for the Material 3 colors alone, for example as a subtree default:

```kotlin
CompositionLocalProvider(LocalGlassStyle provides GlassStyle.material3()) {
  // Glass modifiers in this subtree inherit the Material 3 surface background.
}
```

### Built-in styles

[`GlassStyle.regular`][GlassStyle.regular] is the default style. Its blur and depth grow with the surface's shortest
side: compact controls keep some refracted detail and a curved edge, while larger surfaces fully
diffuse the backdrop. In dark appearance it uses a darker tone, edge, and lighting response, with
less backdrop contrast and a fainter rim highlight.

[`GlassStyle.clear`][GlassStyle.clear] keeps more of the background visible. It uses the same shallow blur at every
size, with refraction concentrated in a band along the edge that forms loops around the corners.
Clear uses its light response in both system appearances. Fallback renderers simplify its optics;
on Android 12 and 12L they keep an approximation of blur and tone.

Both styles draw a 0.7 dp black outline outside the surface and a 1 dp light band inside its top
and bottom edges. As on iOS 27, the outline is strongest on the left and right: Regular keeps a
fainter outline on the top and bottom, and Clear draws none there. The band is stronger on Clear.
Custom styles inherit Regular's edges; disable them with later writes when needed:

```kotlin
val withoutEdges = GlassStyle.regular.then {
  edgeOutline(Color.Transparent, 0.dp)
  rimHighlight(0f, 0.dp, 0f)
}
```

Prefer Regular when background content could interfere with labels or controls, especially for
surfaces containing substantial text. Use Clear for controls over photos and video where the
underlying content should remain visible. This follows Apple's
[Materials guidance](https://developer.apple.com/design/human-interface-guidelines/materials).
For Clear over bright content, add a dark dimming layer behind the controls when needed for
contrast. Haze does not add dimming automatically.

Both styles are informed by iOS 27 Liquid Glass, but Haze does not promise pixel parity with iOS.
Regular follows the system appearance supplied by the Compose host, which may reflect an app or
window override; an unknown appearance uses the light response. Clear uses the same ordinary
material response in both appearances. Reduced transparency is an exception: its opaque fallback
uses the actual appearance. Neither style follows the iOS appearance slider or adapts to the content
beneath it, so check foreground contrast with your own content.

To reproduce the former dark Clear response, apply these overrides after `GlassStyle.clear`:

```kotlin
val legacyDarkClear = GlassStyle.clear.then {
  specularIntensity(0.42f)
  edgeShadow(Color.Black.copy(alpha = 0.25f))
  ambientResponse(0.22f)
  contrast(0.12f)
  whitePoint(-0.18f)
  chromaMultiplier(1f)
}
```

Later style writes take precedence over earlier ones.

```kotlin
Modifier.hazeGlass(
  input = HazeInput.Backdrop(hazeState),
  style = GlassStyle.clear.material3(tint = Color.White.copy(alpha = 0.12f)),
)
```

## Parameters

- **backgroundColor**: Color composited behind captured content before refraction and blur
  (defaults to transparent). Use an opaque color when transparent captured content must fully
  obscure the original sharp source.
- **tint**: Glass tint (defaults to transparent).
- **optics**: Optical configuration. See [Choosing optics](#choosing-optics).
- **refractionDetailIntensity**: Secondary edge-refraction detail strength `0..1`. `0` disables it.
  [`GlassOptics`][GlassOptics] defaults to `0.76`; Regular uses `0`, and Clear uses `0.76`. Non-zero values add
  rendering work on full renderers.
- **specularIntensity**: Highlight strength `0..1` (default 0.48).
- **edgeShadow**: Shape-following dark rim beneath the specular highlight (defaults to black at 14%
  opacity). Its alpha controls strength; set `Color.Transparent` to disable it.
- **rimHighlight**(intensity, width, sides): Thin light band just inside the top and bottom edges,
  drawn above content. `sides` scales the left and right edges: `0` lights only the top and bottom,
  `1` lights every edge equally. It ignores `lightPosition`, follows merged container shapes, and is
  enabled by default at intensity `0.7f` for Regular (`0.25f` in dark appearance) and `1f` for
  Clear, with width `1.dp` and sides `0f`. Limited renderers approximate it.
- **edgeOutline**(color, width, topAndBottomStrength): Hard line of `width` drawn just outside the
  shape, composited with the color's alpha over what lies behind the Glass. It follows merged
  container shapes, limited renderers draw an equivalent stroke. `topAndBottomStrength` scales the
  top and bottom edges relative to the left and right, blending through corners: `1f` (the default)
  draws the same line on every edge, `0f` draws only the left and right. Limited renderers draw a
  uniform outline at the mean of the two strengths. Both built-ins use black, width `0.7.dp`, at
  58% opacity (60% for dark Regular), with `topAndBottomStrength` `0.42f` for Regular (`0.1f` in
  dark appearance) and `0f` for Clear. An outer `Modifier.clip()` hides it.
- **ambientResponse**: Fresnel/edge lift `0..1` (default 0.15).
- **edgeSoftness**: Soft fade at the edges (default 1.dp). Set to 0.dp for hard edges.
- **shape** (`RoundedCornerShape` or `ContinuousRoundedCornerShape`): Boundary for refraction and
  masking (default 16.dp continuous corners). `ContinuousRoundedCornerShape` gives continuous,
  iOS-style corners that ease into each edge; its `smoothing` runs from `0f` (circular) to `1f`
  (the default, matching SwiftUI's `.continuous` style). When a corner cannot ease within its edges,
  as in a capsule, its smoothing is reduced and its radius kept. Opposite corners may overlap, as
  in a leaf shape, and keep their smoothing. Add an outer `Modifier.clip()` with the same shape
  only when child content also needs clipping.
- **surfaceProfile**: Cross-section for lighting and, with [`RefractionProfile.Surface`][RefractionProfile.Surface], refraction. Options: `Circle` (default), `Squircle`, `Lip`, `Concave`.
- **lightPosition**: `Alignment` of the light within the surface (default `Alignment.Center`).
  Start and end follow layout direction.
- **chromaticAberrationStrength**: Dispersion strength `0..1` (default 0). Higher values produce prismatic color splitting at edges.
- **chromaticAberrationMode**: `Simple` (default, cheaper) or `Full` (spectral, more expensive).
- **alpha**: Overall opacity multiplier `0..1` (default 1). Values outside that range are clamped.

Use `GlassDefaults.continuousShape` to match the default silhouette in a clip, border or indication.
The default applies whenever no shape is authored, including custom styles. An authored shape keeps
its radii and smoothing whether it is composed before or after a built-in style.
`GlassDefaults.shape` is deprecated and retains its former circular value; use
`RoundedCornerShape(16.dp)` explicitly to keep those corners.

```kotlin
val shape = GlassDefaults.continuousShape
val matchingClipAndBorder = Modifier
  .clip(shape)
  .border(1.dp, Color.White, shape)
```

An outer clip also clips Glass's outline, so add it only when child content needs clipping.

### Shape support

Glass accepts only corner-based shapes through its `RoundedCornerShape` (including `CircleShape`)
and `ContinuousRoundedCornerShape` overloads. Glass uses corner radii and smoothing to compute
refraction, lighting, the rim, and container merging. A general Compose `Shape` supplies only an
`Outline`, which rules out Compose 1.13's `PolygonShape` and `MorphPolygonShape`.

For [Blur](../../blur/index.md), place `Modifier.clip(shape)` before `hazeBlur` to bound the effect
with a Compose clip.

To show polygon-shaped content on Glass, apply `Modifier.clip(polygonShape)` to a child of the
Glass surface. The clip applies only to that child. Glass draws its own edge, refraction, and rim
along its rounded boundary.

### Color handling

`chromaMultiplier` values above `1f` boost saturation without clipping colors that are already in
the sRGB gamut; out-of-gamut source colors are left unchanged. `tint` and `edgeShadow` keep their
Compose `ColorSpace`.

## GlassStyle

`GlassStyle` is safe to share. Build a base Style and use [`then`][GlassStyle.then] for variations:

```kotlin
val baseStyle = GlassStyle {
  backgroundColor(Color.White)
  tint(Color.White.copy(alpha = 0.16f))
  optics(GlassOptics.regular.copy(refractionStrength = 0.8f))
  shape(RoundedCornerShape(20.dp))
}
val emphasizedStyle = baseStyle.then { specularIntensity(0.7f) }

CompositionLocalProvider(LocalGlassStyle provides baseStyle) {
  // Use baseStyle as the default for Glass in this subtree.
}
```

For continuous, iOS-style corners, pass a `ContinuousRoundedCornerShape`. It is a Compose shape, so
the same instance can clip content or draw a border that matches the Glass silhouette:

```kotlin
val shape = ContinuousRoundedCornerShape(20.dp)
val style = remember { GlassStyle { shape(shape) } }
Box(
  Modifier
    .border(1.dp, Color.White.copy(alpha = 0.3f), shape)
    .hazeGlass(input = HazeInput.Backdrop(hazeState), style = style),
)
```

Use Compose's `Interpolatable.lerp` to interpolate between two continuous shapes. Each corner is
resolved at the actual size and density, including mixed dp, pixel, and percentage sizes; start and
end follow the layout direction. Finite overshoot is supported: negative radii become zero and
smoothing stays between `0f` and `1f`. Other shape types follow Compose's normal interpolation
dispatch. If neither shape supports the pair, Compose selects the first below `0.5f` and the second
otherwise.

A Style's block runs whenever a Glass surface resolves its style, not when the Style is built. The
block may read snapshot state, such as an animated value; changes apply on the next frame without
recomposing the [`hazeGlass`][hazeGlass] call site. Keep the block free of side effects. Styles compare by
identity, so `remember` or hoist a Style: a new Style in each composition replaces it on every
surface.

```kotlin
val radius = animateDpAsState(if (expanded) 20.dp else 28.dp)
val style = remember {
  GlassStyle.regular.then { shape(RoundedCornerShape(radius.value)) }
}
```

Invalid values in a block throw `IllegalArgumentException` when the block runs, not where the Style
is built; a `GlassOptics` value is validated when it is created. Values that animation can overshoot
are coerced instead: `alpha` and tint alpha are clamped into `0f..1f`, and negative corner radii are
treated as zero. Validate or clamp other values from user input and remote data. Percent corner
sizes, such as `CircleShape`, follow size changes without any state in the Style.

Each surface applies [`LocalGlassStyle`][LocalGlassStyle] and then its explicit Style. Values that neither sets come
from Regular and [`GlassDefaults`][GlassDefaults].

### Accessibility preferences

Haze does not read platform accessibility settings. Map them to [`GlassAccessibilitySettings`][GlassAccessibilitySettings] and
provide it where Glass is used:

```kotlin
CompositionLocalProvider(
  LocalGlassAccessibilitySettings provides GlassAccessibilitySettings(
    reduceTransparency = reduceTransparency,
    increaseContrast = increaseContrast,
    showBorders = showBorders,
  ),
) {
  // Glass here diffuses the background more or strengthens its separating edge when requested.
}
```

The defaults leave the Style unchanged, and the settings never modify your Style values.
`reduceTransparency` uses a stronger, fully diffused blur during full rendering. In fallback rendering,
it hides source detail with an opaque base: white in light appearance (also the default when appearance
is unknown), or black in dark appearance. Light or dark comes from the system appearance that the Compose host supplies:
`LocalConfiguration.uiMode` on Android, where anything other than night mode is light, and
`LocalSystemTheme` on other platforms. An app or window override of those values is followed.
`MaterialTheme` and other in-app theme state are not read. Set `reducedTransparencyFallbackColor`
to an opaque `Color` to override this base, for example when your app has its own light and dark
setting; null selects the automatic colour. Translucent and
unspecified overrides are rejected.

Fallback draws this base, then your background colour, then tint. Overall `alpha` still fades the
whole material, so source detail is hidden at alpha 1 and can show through during a fade. Turning
`reduceTransparency` off restores ordinary fallback rendering. The colour override only affects
reduced-transparency fallback; full rendering keeps its stronger blur.

`increaseContrast` raises tone contrast and enforces a visible
edge. Android 12 and 12L fallback approximates tone contrast as well; other fallback renderers
use the stronger edge alone. `showBorders` enforces a visible edge without changing tone. The
edge appears even when the Style has zero edge softness.

### Light alignment

Use Compose `Alignment` values so lighting adapts to each surface. Logical alignments such as
`Alignment.CenterStart` and `Alignment.CenterEnd` also follow LTR or RTL layout direction.

```kotlin
val sharedLighting = GlassStyle {
  lightPosition(Alignment.CenterStart)
}
```

Use `BiasAlignment` for a continuous proportional position:

```kotlin
val movingLighting = GlassStyle {
  lightPosition(BiasAlignment(horizontalBias = 0.4f, verticalBias = -0.6f))
}
```

## Style defaults

`hazeGlass` uses `GlassStyle.regular` when you omit `style`. Use `LocalGlassStyle` to set a default
for a subtree, and pass an explicit Style when one element needs to differ.

```kotlin
Box(
  Modifier
    .size(180.dp)
    .hazeGlass(input = HazeInput.Backdrop(hazeState)),
)
```

### Choosing optics

Use `GlassStyle.regular` for the built-in material:

```kotlin
val regular = GlassStyle.regular
```

For direct optical control, call `optics(...)` in a custom Style. The `GlassOptics` constructor
defaults are not Regular's. For example, the constructor defaults to a `15.dp` refraction
displacement and `RefractionProfile.Surface`, while Regular uses `48.dp` and `Edge(20.dp)`. To
change part of the built-in material, start from `GlassOptics.regular.copy(...)`:

```kotlin
GlassStyle {
  optics(
    GlassOptics.regular.copy(
      blurRadius = OpticalSizeValue.Fixed(20.dp),
      refractionStrength = 0.8f,
      refractionHeightFraction = 0.3f,
      refractionDisplacement = 18.dp,
      refractionFoldStrength = 0.65f,
      depth = OpticalSizeValue.Fixed(0.5f),
    ),
  )
}
```

Use `optics { copy(...) }` to adjust the optical configuration established by earlier style writes:

```kotlin
val softerClear = GlassStyle.clear.then {
  optics { copy(blurRadius = OpticalSizeValue.Fixed(4.dp)) }
}
```

The receiver starts from [`GlassOptics.regular`][GlassOptics.regular] and then includes optics from `LocalGlassStyle` and
earlier writes in the Style, including built-in Styles it extends.
The block runs on every style evaluation and can read snapshot state without recomposing the call
site. Keep it free of side effects. Later `optics(value)` writes or built-in styles replace its result.

For a configuration you want to store or choose outside a style, copy `GlassOptics.regular` or
[`GlassOptics.clear`][GlassOptics.clear]:

```kotlin
val softerClearOptics = GlassOptics.clear.copy(blurRadius = OpticalSizeValue.Fixed(4.dp))
val softerClear = GlassStyle.clear.then { optics(softerClearOptics) }
```

`optics(value)` replaces the whole optical model. To vary blur or depth with size, give
`GlassOptics` points keyed by the surface's shortest side. Values hold at the end points and blend smoothly between them. Each
responsive value needs at least two points with positive, finite, strictly increasing sizes:

```kotlin
val responsiveOptics = GlassOptics.regular.copy(
  blurRadius = OpticalSizeValue.Responsive(
    OpticalSizePoint(176.dp, 8.dp),
    OpticalSizePoint(300.dp, 12.dp),
  ),
  depth = OpticalSizeValue.Fixed(0.4f),
)
val style = GlassStyle { optics(responsiveOptics) }
```

Keep a `GlassOptics` value when it is reused, stored, copied, or selected programmatically:

```kotlin
val reusableOptics = GlassOptics.regular.copy(
  blurRadius = OpticalSizeValue.Fixed(20.dp),
)
val style = GlassStyle { optics(reusableOptics) }
```

Optics also accept a progressive intensity:

```kotlin
GlassStyle {
  tint(Color.White.copy(alpha = 0.20f))
  optics(
    GlassOptics.regular.copy(
      progressive = HazeProgressive.verticalGradient(
        startIntensity = 1f,
        endIntensity = 0.25f,
      ),
    ),
  )
}
```

`refractionProfile` chooses where refraction happens:

- `RefractionProfile.Surface` (the `GlassOptics` default) refracts across the surface, following
  `surfaceProfile` and `refractionHeightFraction`.
- `RefractionProfile.Edge(width)` refracts most at the boundary and fades to none over `width`.
  Refraction follows wider corners than the visible shape, and displacement is capped at half the
  shortest side, so compact capsules refract less than large cards. `refractionHeightFraction`
  then affects lighting only. A zero width disables refraction.

Regular uses `Edge(20.dp)`, strength `0.7`, displacement `48.dp`, and lighting height fraction
`0.15`. Clear uses `Edge(28.dp)`, strength `0.85`, displacement `56.dp`, and lighting height
fraction `0.35`.

`refractionFoldStrength` (`0f..1f`, default `0f`) folds refraction back on itself near the edge. It
works with every [`SurfaceProfile`][SurfaceProfile] and stays within `refractionDisplacement`.

`GlassOptics` controls appearance; [`HazePerformanceMode`][HazePerformanceMode] controls the quality and cost trade-off.

### Retained output

When all of its sources disappear, Glass keeps drawing its last output by default
([`HazeSourceRetention.KeepLastFrame`][HazeSourceRetention.KeepLastFrame]). This keeps source transitions smooth, but can briefly show
pixels from removed content.

This is not a frozen copy of the last frame. On Android, retained Glass can redraw from a source's
current pixels when it becomes visible again, and content changed inside a source after capture can
appear. For privacy-sensitive content, use `ClearWhenUnavailable`:

```kotlin
Modifier.hazeGlass(
  input = HazeInput.Sources(
    state = hazeState,
    retention = HazeSourceRetention.ClearWhenUnavailable,
  ),
)
```

### Android window-backdrop Glass

[`HazeInput.Backdrop`][HazeInput.Backdrop] samples the pixels already drawn earlier in the current window. On Android its
native path is experimental; enable it before the Glass surface attaches:

```kotlin
HazeFeatureFlags.isPlatformBackdropEnabled = true

Modifier.hazeGlass(
  input = HazeInput.Backdrop(hazeState),
  style = GlassStyle.regular,
)
```

Native Glass keeps the full look, including refraction, blur, chromatic aberration, rim lighting,
and interaction lighting. It cannot select a Haze source, include content drawn later, or cross a
dialog, popup, or window boundary.

The flag makes Glass eligible, not guaranteed. Where native rendering is unavailable or fails,
`HazeInput.Backdrop(hazeState)` renders from its source fallback, while `HazeInput.Backdrop()`,
which has no fallback, draws its content without Glass. A frame that native rendering cannot
handle after it has started also draws content without Glass for that frame. Changing the flag
affects later attachments only. See
[Android window backdrops](../../core-concepts.md#android-window-backdrops) for eligibility,
fallback, and diagnostics.

Use [`HazeInput.Sources`][HazeInput.Sources] directly when exact source selection, cross-window alignment, or retained
output must govern the actual input rather than only the fallback.

## Fallbacks

Use one `GlassStyle` on every platform. Haze chooses the available renderer automatically, so you
don't need capability checks or a second Style.

Fallback rendering keeps the material recognizable but simplifies advanced optics:

| Authored behavior | Preferred rendering | Fallback |
| --- | --- | --- |
| Tint, alpha, and rounded shape | Preserved | Preserved |
| Ambient edge response and edge softness | Preserved | Approximated as a soft rim |
| Specular intensity and resolved light `Alignment` | Preserved | Approximated as an aligned radial highlight |
| Interaction lighting and transforms | Preserved | Preserved |
| Blur and progressive optics | Preserved | Android 12 and 12L hardware: blur with a masked progressive approximation; other fallbacks: scrim |
| Refraction | Preserved | Omitted |
| Tone and saturation | Preserved | Android 12 and 12L hardware: approximated; other fallbacks: omitted |
| Chromatic aberration and surface profile | Preserved | Omitted |
| Interaction refraction and white-point deltas | Preserved | Omitted |
| [Glass container](containers.md) clusters | Members merge into one shape with smooth bridges | One surface per cluster, clipped to the hard union of the member shapes, with no bridge |

On Android 12 and 12L, hardware fallback blurs the captured input and approximates tone and
progressive blur. Captured content updates when the source changes, even if the Glass stays in
place. Other fallback paths leave input unblurred and add a scrim whose opacity follows
the resolved blur and depth. Regular uses a light or dark scrim with system appearance; Clear uses
the light response. Set `fallbackColor(Color.Transparent)` to disable the scrim, or provide a
colour to replace it. `Color.Unspecified` restores the automatic choice. This setting does not
affect the opaque base used by reduced transparency.

```kotlin
val style = GlassStyle.regular.then {
  fallbackColor(Color.Black.copy(alpha = 0.2f))
}
```

Don't make essential meaning depend on refraction or chromatic aberration alone, because fallback
rendering omits them.

## Performance

Start with [`HazePerformanceMode.Default`][HazePerformanceMode.Default] (the fixed `Balanced` profile) and tune only after
measuring a representative screen. The [performance guide](../../performance.md#glass) explains
which Glass-specific workloads and interactions to test.

## Interaction

Glass interaction is opt-in. It adds a visual response only: no click handling, focusability,
semantics, or keyboard/D-pad activation.

```kotlin
Modifier.hazeGlass(
  input = HazeInput.Backdrop(hazeState),
  style = GlassStyle {
    pressed {
      lightingIntensity(1f)
      refractionMultiplier(1.08f)
      whitePointDelta(0.04f)
      scale(0.98f)
    }
  },
)
```

`scale` accepts values up to `1.2f`. Values above `1` grow the pressed surface instead of shrinking
it, similar to iOS interactive Liquid Glass. A grown surface draws outside its layout bounds without
`expandLayerBounds`, but a parent that clips its children still clips the growth.

Declare only the states and responses you need. For focus and keyboard/D-pad activation, share one
remembered `MutableInteractionSource` between the Glass modifier and your behavior modifiers:

```kotlin
val interactionStyle = GlassStyle {
  hovered { lightingIntensity(0.35f) }
  focused { lightingIntensity(0.35f) }
  pressed {
    lightingIntensity(1f)
    refractionMultiplier(1.08f)
    whitePointDelta(0.04f)
    scale(0.98f)
  }
  interactionLightRadiusFraction(0.7f)
  interactionPositionAnimationSpec(
    spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium),
  )
}

val interactionSource = remember { MutableInteractionSource() }

Modifier
  .clickable(interactionSource = interactionSource, indication = null) { onClick() }
  .focusable(interactionSource = interactionSource)
  .hazeGlass(
    input = HazeInput.Backdrop(hazeState),
    style = interactionStyle,
    interactionSource = interactionSource,
    interactionTransformTarget = GlassTransformTarget.MaterialAndContent,
    interactionTransformPivot = GlassTransformPivot.Pointer,
    interactionReducedMotionPolicy = GlassReducedMotionPolicy.System,
  )
```

The visual response lives in `GlassStyle`; the interaction source and behavior options are passed
per element to `hazeGlass`, so one Style can be reused without sharing interaction state.

Mouse, stylus, and touch positions are tracked immediately. `interactionPositionAnimationSpec`
animates the light towards focus and other `InteractionSource`-derived positions.

A raw touch or pointer press ends on release, when a child consumes its movement (as scroll
containers do), or when the pointer moves beyond the node plus the platform touch slop. A
`PressInteraction` or `DragInteraction` from the `interactionSource` keeps the element pressed until
its release, cancel or stop, and during a drag the light follows the latest pointer position, or
sits at the centre if it has received no pointer events. A gesture detector that emits no
`DragInteraction` can emit `PressInteraction.Press` and `Release` or `Cancel` itself.

When states overlap, pressed takes priority over hovered, which takes priority over focused. Use
`animate(toSpec, fromSpec)` when arrival and departure need different motion.

```kotlin
GlassStyle {
  pressed {
    animate(
      toSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMedium),
      fromSpec = spring(
        dampingRatio = 0.72f,
        stiffness = Spring.StiffnessMediumLow,
      ),
    ) {
      scale(0.98f)
    }
  }
}
```

- `interactionTransformTarget` transforms the material only, or the material and its content.
- `interactionTransformPivot` scales around the `Pointer` or the `Center`.
- `interactionReducedMotionPolicy`: `System` follows the system animation scale and behaves as
  `Reduced` when that scale is zero, `Reduced` snaps lighting and optics and suppresses transforms,
  and `Full` always animates.

Omit a state block from a replacement Style to remove that response.

## Containers

Wrap nearby Glass surfaces in [`Modifier.hazeGlassContainer`][hazeGlassContainer] to merge them into one
shape, for controls that should read as one object, such as a toolbar or a segmented control. See
[Glass containers](containers.md) for the merge rule, transitions, lazy layouts and fallbacks.

## Usage

```kotlin
Box(
  Modifier
    .size(180.dp)
    .hazeGlass(
      input = HazeInput.Backdrop(hazeState),
      style = GlassStyle {
        tint(Color.White.copy(alpha = 0.16f))
        optics(
          GlassOptics.regular.copy(
            refractionStrength = 0.8f,
            refractionHeightFraction = 0.32f,
            depth = OpticalSizeValue.Fixed(0.5f),
          ),
        )
        specularIntensity(0.7f)
        ambientResponse(0.7f)
        edgeSoftness(14.dp)
        shape(RoundedCornerShape(20.dp))
        surfaceProfile(SurfaceProfile.Squircle)
        chromaticAberrationStrength(0.2f)
      },
    )
)
```

## Tips

- Keep `chromaticAberrationStrength` modest; start at 0.1-0.25 to avoid rainbow artifacts.
- Combine `edgeSoftness` with rounded shapes for smooth clipping; set `edgeSoftness = 0.dp` to rely purely on the shape.
- Use [`SurfaceProfile.Concave`][SurfaceProfile.Concave] for an inward-curving bezel or [`SurfaceProfile.Lip`][SurfaceProfile.Lip] for a raised rim effect.

[GlassAccessibilitySettings]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-accessibility-settings/index.html
[GlassDefaults]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-defaults/index.html
[GlassOptics]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-optics/index.html
[GlassOptics.clear]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-optics/-companion/clear.html
[GlassOptics.regular]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-optics/-companion/regular.html
[GlassStyle]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-style/index.html
[GlassStyle.clear]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-style/-companion/clear.html
[GlassStyle.regular]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-style/-companion/regular.html
[hazeGlass]: ../../api/haze-glass/dev.chrisbanes.haze.glass/haze-glass.html
[hazeGlassContainer]: ../../api/haze-glass/dev.chrisbanes.haze.glass/haze-glass-container.html
[HazeInput.Backdrop]: ../../api/haze/dev.chrisbanes.haze/-haze-input/-backdrop/index.html
[HazeInput.Sources]: ../../api/haze/dev.chrisbanes.haze/-haze-input/-sources/index.html
[HazePerformanceMode]: ../../api/haze/dev.chrisbanes.haze/-haze-performance-mode/index.html
[HazePerformanceMode.Default]: ../../api/haze/dev.chrisbanes.haze/-haze-performance-mode/-companion/-default.html
[HazeSourceRetention.KeepLastFrame]: ../../api/haze/dev.chrisbanes.haze/-haze-source-retention/-keep-last-frame/index.html
[LocalGlassStyle]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-local-glass-style.html
[material3]: ../../api/haze-glass-material3/dev.chrisbanes.haze.glass.material3/material3.html
[RefractionProfile.Surface]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-refraction-profile/-surface/index.html
[SurfaceProfile]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-surface-profile/index.html
[SurfaceProfile.Concave]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-surface-profile/-concave/index.html
[SurfaceProfile.Lip]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-surface-profile/-lip/index.html
[GlassStyle.then]: ../../api/haze-glass/dev.chrisbanes.haze.glass/-glass-style/then.html
