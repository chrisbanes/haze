# Repository guidance

Haze is a Kotlin Multiplatform library. Core APIs live in `haze`, effects in `haze-blur` and
`haze-glass`, presets in the materials modules, and shared tooling in `internal/`. Examples live
in `sample/`; library screenshots in `haze-screenshot-tests`, sample screenshots in
`sample/screenshot-tests`, and site content in `docs/`.

## Everyday rules

- Use `rg` and `rg --files` for searches. Use worktrees or subagents when isolation or independent
  work makes them worthwhile; keep validation proportional to the change.
- Pass `-Phaze.useMavenLocal=true` to resolve locally published artifacts during development.
- Use Java 21. Agent-invoked Gradle commands must use `--no-scan` unless a Build Scan is explicitly
  authorized. Preserve the repository's configured CI Build Scan behaviour.
  Before the first push of a PR, run `scripts/preflight.sh` once: it runs the changed modules'
  checks and their dependents' JVM tests, and leaves screenshot suites, other targets and device
  tests to CI. While fixing, rerun only the failing tests (`--tests`); rerun preflight only when a
  fix touches another module. Put its command and result in the PR's Validation section. If your
  Gradle runner accepts only Gradle commands, run `scripts/preflight.sh --print-commands`, run the
  `python3` lines directly and each `./gradlew` line through your runner, and paste the printed
  commands into the Validation section. Batch
  fixes for CI failures and review feedback on one commit into a single push.
  For published site documentation, run `./scripts/build_docs.sh build`; its strict ProperDocs build
  checks internal links and navigation. Check affected external links separately. For excluded docs
  such as `docs/agents/` and for `AGENTS.md`, check affected references directly. Repository-wide
  Gradle checks are unnecessary for documentation-only changes unless build behavior is also affected.
- Follow `.editorconfig`: two-space Kotlin indentation, ktlint `intellij_idea`, and trailing commas.
  Apply Spotless to changed modules before committing.
- Keep public packages under `dev.chrisbanes.haze.*`; use PascalCase for composables, camelCase
  for parameters, and `*Defaults` for reusable configuration containers.
- Prefer `@Poko` for value types. Configure `pokoAnnotation.set("dev/chrisbanes/haze/Poko")`. For
  internal or private types, use `data class` when `copy` or destructuring is intentional. Public
  value types use `@Poko` with an explicit `copy`, because adding a property to a public
  `data class` breaks binary compatibility.
- Binary compatibility binds only released signatures: those in the module's latest
  `api/<version>.txt`. Evolve an unreleased declaration in place, such as adding a parameter with
  a default, and add forwarding overloads only to keep a released signature working.
- Public enums and sealed types may gain entries or subtypes in minor releases. Record each
  addition in `CHANGELOG.md`.
- See [`missingElseBranchNotes`](gradle/build-logic/convention/src/test/kotlin/dev/chrisbanes/gradle/RepositoryConventions.kt) for the required public enum and sealed-type KDoc.
- Use AssertK for value, type, collection, boolean, and exception assertions, including custom
  assertion helpers. Do not use assertions from `kotlin.test`, JUnit, or Truth. Prefer semantic
  assertions (`isNull`, `contains`, `isInstanceOf`); use `isTrue`/`isFalse` only for boolean results.
  Give tests descriptive names such as `functionName_emitsExpectedBlur`.
- Keep commits focused with imperative subjects. PRs should explain motivation, affected modules,
  relevant issues, validation, and updated screenshots for UI changes. Include configuration
  changes needed by generated artifacts.

## Samples

Sample code is teaching material intended to be copied independently. Keep each example explicit
and locally complete. Do not extract helpers or parameterize sample composables just to remove
duplication; flag duplication only when it creates a concrete correctness or maintenance risk.
Share application infrastructure, fixtures, or abstractions that are themselves being demonstrated.

## Android emulator work

- Prefer targeted Gradle-managed device tasks for automated instrumentation,
  such as `./gradlew :haze-blur:pixel6Api31Check --no-scan`.
  Blur and Glass opt into `dev.chrisbanes.android.managed-devices`, which owns
  their API 30–34 AOSP matrix. Keep benchmark/profile devices separate.
  Use an interactive device when the task needs visual reproduction, manual
  interaction, or device screenshots and recordings. Follow the screenshot-test
  guide for automated screenshot coverage.
- Approved interactive profiles are ARM64 AOSP `default` images:
  `Agent_Pixel5_API30_AOSP`, `Agent_Pixel6_API31_AOSP`, and
  `Agent_Pixel6_API34_AOSP`. Create them only when needed, reusing a suitable
  existing AVD first.
- Normally use API 34; use API 30 for pre-31 fallback behavior and API 31 for
  its rendering path. Request another API when the affected behavior requires
  it. The library/sample/benchmark minimums of 24/24/28 do not require keeping
  an interactive AVD for each minimum.
- Use full-rendering images for interactive visual work; ATD images are
  unsuitable. Request Google APIs or Play Store images only when the
  reproduction requires those services.
- Preserve the personal `Medium_Phone` AVD. Use its preview image for
  preview-specific investigation; qualify evidence from that environment.
- Use physical hardware for performance measurements, following the benchmark
  runbook.

## Android physical-device benchmarks

- Read [`internal/benchmark/README.md`](internal/benchmark/README.md) before running or interpreting
  Macrobenchmarks. Use a physical device, keep it plugged in, awake, and unlocked for the complete
  run, and restore temporary device settings such as fixed-performance mode afterward.
- Use eight measured iterations for comparable Blur and Glass results. Use dry-run mode for one
  automation-validation iteration; do not publish dry-run results as benchmark evidence.
- Launch measured samples and profiling scenarios directly through their benchmark intent extras.
  Do not scroll through the sample list in per-iteration setup. Disable UiAutomator's idle wait only
  around continuously animating profiling scenarios and restore its previous timeout afterward.
- On Android 17 beta devices, a Chromium process hosted by the Google app can leave Perfetto waiting
  about 30 seconds for the `track_event` data source on every iteration. If logcat reports that
  producer timing out, run `adb shell am force-stop com.google.android.googlequicksearchbox` before
  restarting the suite. If the package immediately respawns, use the runbook's temporary-disable
  fallback and restore its original state afterward. Do not attribute that delay to the measured
  workload.
- Run performance-mode matrices as explicit per-method invocations. A combined method selector can
  execute only its first entry while Gradle still reports success; verify and preserve each method's
  XML, JSON iteration count, and traces before continuing.
- Treat Gradle wall time, instrumentation time, and the fixed-duration measured window as separate
  quantities. Preserve every completed iteration and its trace, confirm the expected result and
  artifact count, and inspect thermal state and CPU placement before attributing a regression.

## Performance documentation

- Keep `docs/performance.md` action-oriented: defaults, trade-offs, and troubleshooting, supported
  by a few qualified measurements rather than full result tables.
- Keep full tables in `docs/benchmark-results.md`, organised by comparison, with build identifiers
  and artifact provenance in collapsible measurement details.
- Publish only the latest results per comparison; avoid dated or versioned sections. Historical
  version comparisons belong in migration material, and superseded results remain in git history.
- Preserve measurement limits: identify devices, conditions, aggregation, and single-pass
  uncertainty. Keep controlled CPU-placement results separate from normal scheduling, and do not
  describe CPU frame timings as GPU shader cost.

## Task guides

Read the relevant guide before starting that work:

- See [`bareChangelogReferences`](gradle/build-logic/convention/src/test/kotlin/dev/chrisbanes/gradle/RepositoryConventions.kt) for changelog issue and PR link formatting.
- Whenever editing `CHANGELOG.md`, link entries to the relevant GitHub issues where available,
  verifying that each issue matches the change. For pull requests by non-maintainers, include
  the contributor's name or username linked to their GitHub profile, and verify the author and
  maintainer status before attributing them.
- During a GitHub Project `drain`, a ticket PR may defer its `CHANGELOG.md` entries under
  `## Unreleased` to one batch PR opened after the source PRs merge; this is the repository's only
  batched post-merge update. The ticket PR leaves `CHANGELOG.md` unchanged and records each entry
  verbatim in a `Deferred updates` section of its body. The batch PR adds only the recorded entries
  of merged PRs, edits nothing outside `## Unreleased`, and passes `./scripts/build_docs.sh build`.
  Keep the entry in the ticket PR when the entry is itself the ticket's deliverable.

| Task | Guidance |
| --- | --- |
| Android physical-device benchmarks | [Runbook](internal/benchmark/README.md) |
| Screenshot tests | [Agent rules](docs/agents/screenshot-tests.md) and [commands, profiles, recording](docs/screenshot-tests.md) |
| Record or update documentation demo videos | [JVM recording, encoding and playback checks](docs/agents/demo-videos.md) |
| Built-in effect runtimes | [Implementation patterns](docs/agents/effect-runtimes.md) |
| Release changelog | [Release guidance](docs/agents/releases.md) |
| Issues and PRDs | [Issue tracker](docs/agents/issue-tracker.md) |
| Triage | [Canonical labels](docs/agents/triage-labels.md) |
| Domain documentation | [Root context and ADRs](docs/agents/domain.md) |
| GitHub Project execution | [Project binding and policy](docs/agents/deliver-tasks.md) |
