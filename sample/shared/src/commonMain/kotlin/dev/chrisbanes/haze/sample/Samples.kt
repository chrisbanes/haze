// Copyright 2023, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.sample

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldDestinationItem
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.savedstate.read
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import dev.chrisbanes.haze.LocalHazePerformanceMode
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.LocalHazeBlurStyle

expect val Samples: List<Sample>

private const val SAMPLES_ROUTE = "samples"
private const val PLAYGROUND_STYLE_ARGUMENT = "style"

internal val LocalInitialProfilingScenarioId = staticCompositionLocalOf<String?> { null }

enum class SampleEffect(val label: String) {
  Blur("Blur"),
  Glass("Glass"),
}

private fun SampleEffect.route(): String = "$SAMPLES_ROUTE/${name.lowercase()}"

private fun Sample.route(effect: SampleEffect): String = "$route/${effect.name.lowercase()}"

internal fun List<Sample>.forEffect(effect: SampleEffect): List<Sample> = filter {
  effect in it.effects
}

val CommonSamples: List<Sample> = listOf(
  Sample.Scaffold,
  Sample.ScaffoldProgressive,
  Sample.ScaffoldMasked,
  Sample.CreditCard,
  Sample.ImageList,
  Sample.ListOverImage,
  Sample.Dialog,
  Sample.Popup,
  Sample.Materials,
  Sample.ListWithStickyHeaders,
  Sample.BottomSheet,
  Sample.ContentBlurring,
  Sample.CustomVisualEffect,
  Sample.LayerTransformations,
  Sample.GlassProduct,
  Sample.GlassPlayground,
  Sample.GlassPressToGrow,
  Sample.GlassMusicPlayer,
  Sample.GlassShapeMorph,
  Sample.GlassContainer,
  Sample.GlassContainerShowcase,
  Sample.GlassRefresh,
)

class Sample(
  val route: String,
  val title: String,
  val effects: List<SampleEffect> = listOf(SampleEffect.Blur),
  val content: @Composable (NavHostController, SampleEffect) -> Unit,
) {
  init {
    require(effects.isNotEmpty())
  }

  companion object {
    private val BuiltInEffects = listOf(SampleEffect.Blur, SampleEffect.Glass)

    val Scaffold = Sample(
      route = "scaffold",
      title = "Scaffold",
      effects = BuiltInEffects,
    ) { navController, effect ->
      ScaffoldSample(navController = navController, effect = effect)
    }

    val ScaffoldProgressive = Sample(
      route = "scaffold-progressive",
      title = "Scaffold (progressive blur)",
      effects = BuiltInEffects,
    ) { navController, effect ->
      ScaffoldSample(
        navController = navController,
        effect = effect,
        mode = ScaffoldSampleMode.Progressive,
      )
    }

    val ScaffoldMasked = Sample(
      route = "scaffold-masked",
      title = "Scaffold (masked)",
      effects = BuiltInEffects,
    ) { navController, effect ->
      ScaffoldSample(
        navController = navController,
        effect = effect,
        mode = ScaffoldSampleMode.Mask,
      )
    }

    val CreditCard = Sample(
      route = "credit-card",
      title = "Credit Card",
      effects = BuiltInEffects,
    ) { navController, effect ->
      CreditCardSample(navController = navController, effect = effect)
    }

    val ImageList = Sample(
      route = "images-list",
      title = "Images List",
      effects = BuiltInEffects,
    ) { navController, effect ->
      ImagesList(navController = navController, effect = effect)
    }

    val ListOverImage = Sample(
      route = "list-over-image",
      title = "List over Image",
      effects = BuiltInEffects,
    ) { navController, effect ->
      ListOverImage(navController, effect)
    }

    val Dialog = Sample(
      route = "dialog",
      title = "Dialog",
      effects = BuiltInEffects,
    ) { navController, effect ->
      DialogSample(navController, effect)
    }

    val Popup = Sample(
      route = "popup",
      title = "Popup",
      effects = BuiltInEffects,
    ) { navController, effect ->
      PopupSample(navController, effect)
    }

    val Materials = Sample(
      route = "materials",
      title = "Materials",
      effects = BuiltInEffects,
    ) { navController, effect ->
      MaterialsSample(navController, effect)
    }

    val ListWithStickyHeaders = Sample(
      route = "list-with-sticky-headers",
      title = "List with Sticky Headers",
      effects = BuiltInEffects,
    ) { navController, effect ->
      ListWithStickyHeaders(navController, effect)
    }

    val BottomSheet = Sample(
      route = "bottom-sheet",
      title = "Bottom Sheet",
      effects = BuiltInEffects,
    ) { navController, effect ->
      BottomSheet(navController, effect)
    }

    val ContentBlurring = Sample(
      route = "content-blurring",
      title = "Content Blurring",
      effects = BuiltInEffects,
    ) { navController, effect ->
      ContentBlurring(navController, effect)
    }

    val CustomVisualEffect = Sample(
      route = "custom-visual-effect",
      title = "Custom VisualEffect",
    ) { navController, _ ->
      CustomVisualEffectSample(navController)
    }

    val LayerTransformations = Sample(
      route = "layer-transformations",
      title = "Layer Transformations",
      effects = BuiltInEffects,
    ) { navController, effect ->
      LayerTransformations(
        effect = effect,
        onBack = navController::navigateUp,
      )
    }

    val GlassProduct = Sample(
      route = "glass-product",
      title = "Glass — Product",
      effects = listOf(SampleEffect.Glass),
    ) { navController, _ ->
      GlassProductSample(navController = navController)
    }

    val GlassPlayground = Sample(
      route = "glass-playground",
      title = "Glass — Playground",
      effects = listOf(SampleEffect.Glass),
    ) { navController, _ ->
      GlassPlaygroundSample(navController = navController)
    }

    val GlassPressToGrow = Sample(
      route = "glass-press-to-grow",
      title = "Glass — Press to Grow",
      effects = listOf(SampleEffect.Glass),
    ) { navController, _ ->
      GlassPressToGrowSample(onBack = navController::navigateUp)
    }

    val GlassMusicPlayer = Sample(
      route = "glass-music-player",
      title = "Glass — Music Player",
      effects = listOf(SampleEffect.Glass),
    ) { navController, _ ->
      GlassMusicPlayerSample(navController = navController)
    }

    val GlassShapeMorph = Sample(
      route = "glass-shape-morph",
      title = "Glass — Shape Morph",
      effects = listOf(SampleEffect.Glass),
    ) { navController, _ ->
      GlassShapeMorphSample(navController = navController)
    }

    val GlassContainer = Sample(
      route = "glass-container",
      title = "Glass — Container",
      effects = listOf(SampleEffect.Glass),
    ) { navController, _ ->
      GlassContainerSample(navController = navController)
    }

    val GlassContainerShowcase = Sample(
      route = "glass-container-showcase",
      title = "Glass — Container Showcase",
      effects = listOf(SampleEffect.Glass),
    ) { navController, _ ->
      GlassContainerShowcaseSample(navController = navController)
    }

    val GlassRefresh = Sample(
      route = "glass-refresh",
      title = "Glass — Refresh",
      effects = listOf(SampleEffect.Glass),
    ) { navController, _ ->
      GlassRefreshSample(navController = navController)
    }
  }
}

@Composable
fun SamplesTheme(
  useDarkColors: Boolean = isSystemInDarkTheme(),
  content: @Composable () -> Unit,
) {
  MaterialTheme(
    colorScheme = if (useDarkColors) darkColorScheme() else lightColorScheme(),
    content = content,
  )
}

@Composable
fun Samples(
  appTitle: String,
  navController: NavHostController = rememberNavController(),
  samples: List<Sample> = Samples,
  forceBlur: Boolean = false,
  useDarkColors: Boolean = isSystemInDarkTheme(),
  initialSelection: SampleLaunchRequest.Selected? = null,
  initialProfilingScenarioId: String? = null,
) {
  val coilPlatformContext = LocalPlatformContext.current
  val inspectionMode = LocalInspectionMode.current
  LaunchedEffect(coilPlatformContext, inspectionMode) {
    if (!inspectionMode && initialSelection?.sample?.route?.endsWith("-profiling") != true) {
      // Preload the first 20 precanned image urls
      val imageLoader = SingletonImageLoader.get(coilPlatformContext)
      precannedImageUrls
        .asSequence()
        .map { ImageRequest.Builder(coilPlatformContext).data(it).build() }
        .forEach { imageLoader.enqueue(it) }
    }
  }

  val localBlurStyle = remember(forceBlur) {
    if (forceBlur) {
      HazeBlurStyle.then { blurEnabled(true) }
    } else {
      HazeBlurStyle
    }
  }
  val settings = rememberSamplePerformanceSettingsState()
  val chromeController = remember { SampleChromeController() }
  val metrics = remember { SampleFrameMetrics(SampleFrameMetricsSource.FrameCadence) }
  val currentDestination by navController.currentBackStackEntryAsState()
  val currentRoute = currentDestination?.destination?.route
  val profilingRoute = currentRoute?.startsWith("blur-profiling/") == true ||
    currentRoute?.startsWith("glass-profiling/") == true ||
    currentRoute?.startsWith("glass-feed-profiling/") == true
  LaunchedEffect(settings.performanceMode, currentRoute) {
    metrics.clear()
  }
  var showSettings by remember { mutableStateOf(false) }

  SamplesTheme(useDarkColors = useDarkColors) {
    CompositionLocalProvider(
      LocalHazeBlurStyle provides localBlurStyle,
      LocalHazePerformanceMode provides settings.performanceMode,
      LocalSampleChromeController provides chromeController,
      LocalInitialProfilingScenarioId provides initialProfilingScenarioId,
    ) {
      Box(Modifier.fillMaxSize()) {
        NavHost(
          navController = navController,
          startDestination = SAMPLES_ROUTE,
          modifier = Modifier.testTagsAsResourceId(true),
        ) {
          composable(SAMPLES_ROUTE) {
            EffectList(
              appTitle = appTitle,
              effects = SampleEffect.entries.toList(),
              onEffectSelected = { effect -> navController.navigate(effect.route()) },
            )
          }

          SampleEffect.entries.forEach { effect ->
            composable(effect.route()) {
              val effectSamples = remember(samples, effect) {
                samples.forEffect(effect).sortedBy(Sample::title)
              }
              SamplesListDetail(
                appTitle = "$appTitle — ${effect.label}",
                navController = navController,
                effect = effect,
                samples = effectSamples,
                selectedSample = null,
                onListNavigateUp = navController::navigateUp,
                onSampleSelected = { selected ->
                  navController.navigate(selected.route(effect))
                },
              )
            }
          }

          samples.forEach { sample ->
            sample.effects.forEach { effect ->
              val route = sample.route(effect)
              val playground = sample == Sample.GlassPlayground
              composable(
                route = if (playground) "$route?$PLAYGROUND_STYLE_ARGUMENT={$PLAYGROUND_STYLE_ARGUMENT}" else route,
                arguments = if (playground) {
                  listOf(navArgument(PLAYGROUND_STYLE_ARGUMENT) { defaultValue = GlassPlaygroundStyle.Regular.name })
                } else {
                  emptyList()
                },
              ) { entry ->
                val effectSamples = remember(samples, effect) {
                  samples.forEffect(effect).sortedBy(Sample::title)
                }
                val initialStyle = entry.arguments?.read { getStringOrNull(PLAYGROUND_STYLE_ARGUMENT) }
                  ?.let(GlassPlaygroundStyle::valueOf) ?: GlassPlaygroundStyle.Regular
                CompositionLocalProvider(LocalInitialPlaygroundStyle provides initialStyle) {
                  SamplesListDetail(
                    appTitle = "$appTitle — ${effect.label}",
                    navController = navController,
                    effect = effect,
                    samples = effectSamples,
                    selectedSample = sample,
                    onListNavigateUp = {
                      navController.popBackStack(SAMPLES_ROUTE, inclusive = false)
                    },
                    onSampleSelected = { selected ->
                      navController.navigate(selected.route(effect)) {
                        popUpTo(effect.route())
                        launchSingleTop = true
                      }
                    },
                  )
                }
              }
            }
          }
        }
        if (settings.metricsEnabled && !profilingRoute) {
          SampleFrameMetricsCollector(metrics = metrics)
          if (chromeController.isVisible) {
            SampleMetricsOverlay(
              isCustom = settings.selectedMode == null,
              performanceMode = settings.performanceMode,
              metrics = metrics,
              modifier = Modifier
                .align(Alignment.BottomStart)
                .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)
                .padding(16.dp),
            )
          }
        }
        if (chromeController.isVisible && !profilingRoute) {
          FilledIconButton(
            onClick = { showSettings = true },
            colors = IconButtonDefaults.filledIconButtonColors(),
            modifier = Modifier
              .align(Alignment.TopEnd)
              .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)
              .padding(8.dp)
              .testTag("sample_performance_settings"),
          ) {
            Icon(Icons.Default.Settings, contentDescription = "Performance settings")
          }
        }
      }
      if (showSettings) {
        SamplePerformanceSettingsSheet(state = settings, onDismissRequest = { showSettings = false })
      }
      var initialSelectionApplied by rememberSaveable { mutableStateOf(false) }
      LaunchedEffect(navController, initialSelection) {
        if (!initialSelectionApplied) {
          initialSelection?.let { selection ->
            navController.navigate(selection.effect.route())
            val route = selection.sample.route(selection.effect)
            val style = selection.playgroundStyle
            navController.navigate(if (style == null) route else "$route?$PLAYGROUND_STYLE_ARGUMENT=${style.name}")
          }
          initialSelectionApplied = true
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EffectList(
  appTitle: String,
  effects: List<SampleEffect>,
  onEffectSelected: (SampleEffect) -> Unit,
  modifier: Modifier = Modifier,
) {
  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(text = appTitle) },
        modifier = Modifier.fillMaxWidth(),
      )
    },
    modifier = modifier,
  ) { contentPadding ->
    LazyColumn(
      modifier = Modifier
        .testTag("sample_effect_list")
        .fillMaxSize(),
      contentPadding = contentPadding,
    ) {
      items(effects) { effect ->
        ListItem(
          headlineContent = { Text(text = effect.label) },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("sample_effect_${effect.name.lowercase()}")
            .clickable { onEffectSelected(effect) },
        )
      }
    }
  }
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun SamplesListDetail(
  appTitle: String,
  navController: NavHostController,
  effect: SampleEffect,
  samples: List<Sample>,
  selectedSample: Sample?,
  onListNavigateUp: () -> Unit,
  onSampleSelected: (Sample) -> Unit,
) {
  val initialDestinationHistory = remember(selectedSample) {
    buildList {
      if (selectedSample == null) {
        add(
          ThreePaneScaffoldDestinationItem<String?>(
            pane = ListDetailPaneScaffoldRole.Detail,
            contentKey = null,
          ),
        )
        add(ThreePaneScaffoldDestinationItem(ListDetailPaneScaffoldRole.List))
      } else {
        add(ThreePaneScaffoldDestinationItem<String?>(ListDetailPaneScaffoldRole.List))
        add(
          ThreePaneScaffoldDestinationItem(
            pane = ListDetailPaneScaffoldRole.Detail,
            contentKey = selectedSample.route,
          ),
        )
      }
    }
  }
  val navigator = rememberListDetailPaneScaffoldNavigator(
    initialDestinationHistory = initialDestinationHistory,
  )

  ListDetailPaneScaffold(
    directive = navigator.scaffoldDirective,
    scaffoldState = navigator.scaffoldState,
    modifier = Modifier.background(MaterialTheme.colorScheme.surface),
    listPane = {
      AnimatedPane(Modifier.preferredWidth(360.dp)) {
        SamplesList(
          appTitle = appTitle,
          samples = samples,
          selectedSample = selectedSample,
          onNavigateUp = onListNavigateUp,
          onSampleSelected = onSampleSelected,
        )
      }
    },
    detailPane = {
      AnimatedPane {
        if (selectedSample != null) {
          key(selectedSample.route) {
            selectedSample.content(navController, effect)
          }
        } else {
          Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
              .background(MaterialTheme.colorScheme.surface)
              .testTag("sample_detail_placeholder")
              .fillMaxSize(),
          ) {
            Text("Select a sample")
          }
        }
      }
    },
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SamplesList(
  appTitle: String,
  samples: List<Sample>,
  selectedSample: Sample? = null,
  onNavigateUp: () -> Unit,
  onSampleSelected: (Sample) -> Unit,
  modifier: Modifier = Modifier,
) {
  val initialFirstVisibleItemIndex = remember(samples, selectedSample) {
    samples.indexOfFirst { it === selectedSample }.coerceAtLeast(0)
  }
  val listState = rememberLazyListState(
    initialFirstVisibleItemIndex = initialFirstVisibleItemIndex,
  )

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(text = appTitle) },
        navigationIcon = {
          IconButton(
            onClick = onNavigateUp,
            modifier = Modifier.testTag("sample_list_back"),
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        modifier = Modifier.fillMaxWidth(),
      )
    },
    modifier = modifier,
  ) { contentPadding ->
    LazyColumn(
      state = listState,
      modifier = Modifier
        .testTag("sample_list")
        .fillMaxSize(),
      contentPadding = contentPadding,
    ) {
      items(samples) { sample ->
        val selected = sample === selectedSample
        ListItem(
          headlineContent = { Text(text = sample.title) },
          colors = ListItemDefaults.colors(
            containerColor = if (selected) {
              MaterialTheme.colorScheme.secondaryContainer
            } else {
              MaterialTheme.colorScheme.surface
            },
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag(sample.title)
            .selectable(
              selected = selected,
              onClick = {
                if (!selected) onSampleSelected(sample)
              },
            ),
        )
      }
    }
  }
}
