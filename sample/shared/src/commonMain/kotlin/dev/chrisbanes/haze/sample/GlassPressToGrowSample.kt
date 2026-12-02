// Copyright 2026, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.sample

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.GlassTransformPivot
import dev.chrisbanes.haze.glass.GlassTransformTarget
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.glass.hazeGlassContainer
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

@Composable
internal fun GlassPressToGrowSample(onBack: () -> Unit) {
  val hazeState = rememberHazeState()
  val style = remember {
    GlassStyle.regular.then {
      shape(CircleShape)
      tint(Color.White.copy(alpha = 0.18f))
      pressed {
        lightingIntensity(1f)
        scale(1.2f)
      }
    }
  }

  Box(Modifier.fillMaxSize()) {
    Box(
      Modifier
        .matchParentSize()
        .hazeSource(hazeState)
        .background(Brush.linearGradient(listOf(Color(0xFF10274E), Color(0xFF4051A0), Color(0xFF762B6B)))),
    )
    Column(
      modifier = Modifier.align(Alignment.Center),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
      Row(
        modifier = Modifier.hazeGlassContainer(mergeDistance = 10.dp),
        // A centred 1.2× press closes the 12 dp gap to 0.8 dp, inside the 5 dp bridge threshold.
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        listOf(Icons.Filled.FavoriteBorder to "Heart", Icons.Filled.Star to "Star").forEach { (icon, label) ->
          val interactionSource = remember { MutableInteractionSource() }
          IconButton(
            onClick = {},
            interactionSource = interactionSource,
            modifier = Modifier
              .size(width = 112.dp, height = 64.dp)
              .hazeGlass(
                input = HazeInput.Sources(hazeState),
                style = style,
                interactionSource = interactionSource,
                interactionTransformTarget = GlassTransformTarget.MaterialAndContent,
                interactionTransformPivot = GlassTransformPivot.Center,
              ),
          ) {
            Icon(icon, contentDescription = label, tint = Color.White)
          }
        }
      }
      Text("Hold either control to join the glass", color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
    if (LocalSampleNavigationEnabled.current) {
      IconButton(onClick = onBack, modifier = Modifier.safeDrawingPadding().padding(8.dp)) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
      }
    }
  }
}
