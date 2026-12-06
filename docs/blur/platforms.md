Haze works on every platform [Compose Multiplatform](https://www.jetbrains.com/compose-multiplatform/) supports: Android, iOS, macOS, Desktop (JVM), and Web (Wasm and JS).

!!! note "Compose Multiplatform platforms"

    Compose Multiplatform supports fewer platforms than Kotlin Multiplatform. Haze can only support a platform once Compose Multiplatform does.

## Android

Haze supports Android 7.0 (API 24) and newer. Android projects need compile SDK 37.1 or newer.

### Android 13+

SDK Levels: 33+

All features are fully supported.

### Android 12 & 12L

SDK Levels: 31 & 32

Blur is enabled by default, with these differences:

#### HazeProgressive

With a full-resolution performance mode, such as [`HazePerformanceMode.Quality`][HazePerformanceMode.Quality], linear [`HazeProgressive`][HazeProgressive] effects are drawn several times. This costs more, so measure it for your workload.

Lower-resolution modes, such as [`HazePerformanceMode.Balanced`][HazePerformanceMode.Balanced], and all non-linear progressive types use a gradient mask instead. This blends between blurred and unblurred content rather than varying the blur strength.

#### Extra redraws

On Android 12 (API 31) and below, Haze redraws Blur more often than strictly necessary so that it stays in sync with the content behind it.

On API 31 only, Blur that reads [`HazeInput.Sources`][HazeInput.Sources], including a [`HazeInput.Backdrop`][HazeInput.Backdrop] using its source fallback, also recaptures its input after any snapshot state change in the app, whichever window holds the source. With a hardware-accelerated canvas, Blur also rebuilds all of its effects, including every progressive band. With a software canvas, it blurs again with RenderScript instead. A running animation therefore does this once per frame, even if the animation is unrelated to the content behind the Blur. Blur that uses [`HazeInput.Content`][HazeInput.Content] is not affected. This cost has not been measured. If you target API 31, profile your screens and [disable Blur](usage.md#enabling-blur) where it is too slow.

Sources in another window also recapture their input on every snapshot change on other API levels, and on platforms where Haze detects separate windows. See [Dialogs](../core-concepts.md#dialogs).

### Android 11 and below

SDK Levels: 30 and below

Blur is disabled by default. Haze draws a translucent scrim instead:

![Scrim effect](../media/scrim.webp)

The scrim has no blurred content to filter. It draws a `HazeColorEffect.colorFilter(...)` as a white scrim passed through the filter, using the effect's blend mode, so a color filter that is the first color effect or the `fallbackColorEffect` may not look as intended. Set a tint as the `fallbackColorEffect` for a predictable scrim.

#### RenderScript blurring

You can [enable Blur](usage.md#enabling-blur) on these versions, which uses [RenderScript](https://developer.android.com/guide/topics/renderscript/compute).

!!! warning "Experimental"

    Blur on Android 11 and below is experimental. It may become the default in a future release, or be removed if it proves unstable. Please raise issues if you find problems.

This path is slower than on Android 12 and newer. To avoid dropping frames, Haze blurs on a background thread and skips frames while it is busy, so the Blur usually trails content changes by a frame or more. It can look laggy when the content behind it changes quickly. Progressive Blur uses a gradient mask, as described above.

RenderScript draws noise over the blur at the noise factor's opacity. On API 31 and newer with hardware acceleration, and on other platforms, noise uses the soft-light blend mode. The grain therefore looks different on the RenderScript path. API 31 and newer also use that path when the canvas is not hardware accelerated.

A `HazeColorEffect.colorFilter(...)` filters the blurred output, as it does on Android 12 and newer and on Skiko. It also filters the noise and any color effects before it in the list.

![type:video](../media/renderscript.mp4)

!!! info "Thanks"

    Big thanks to [Serhii Yaremych](https://github.com/desugar-64) for his help on this, as we have managed to get an optimized 'content write' working. 🚀

## Desktop

Desktop (JVM) is fully supported. See [Skiko platforms](#skiko).

## iOS

iOS is fully supported. See [Skiko platforms](#skiko).

## macOS

macOS is supported on Apple silicon (`macosArm64`). See [Skiko platforms](#skiko).

## Web

Web is fully supported on Kotlin/Wasm and Kotlin/JS. See [Skiko platforms](#skiko).

## Skiko

Desktop, iOS, macOS, and Web all render through [Skiko][skiko], which bundles the [Skia Graphics Library](https://skia.org) into your app. Blur behaves the same on all of them: every feature is supported and Blur is enabled by default.

Haze is built, tested, and released against the latest stable version of Compose Multiplatform.

### Using pre-release versions of Compose Multiplatform

We occasionally verify against pre-release versions of Compose Multiplatform, but don't guarantee compatibility. Test thoroughly if you use one.

 [skiko]: https://github.com/JetBrains/skiko

[HazeInput.Backdrop]: ../api/haze/dev.chrisbanes.haze/-haze-input/-backdrop/index.html
[HazeInput.Content]: ../api/haze/dev.chrisbanes.haze/-haze-input/-content/index.html
[HazeInput.Sources]: ../api/haze/dev.chrisbanes.haze/-haze-input/-sources/index.html
[HazePerformanceMode.Balanced]: ../api/haze/dev.chrisbanes.haze/-haze-performance-mode/-companion/-balanced.html
[HazePerformanceMode.Quality]: ../api/haze/dev.chrisbanes.haze/-haze-performance-mode/-companion/-quality.html
[HazeProgressive]: ../api/haze/dev.chrisbanes.haze/-haze-progressive/index.html
