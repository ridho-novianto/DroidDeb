/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val DebianCrimsonDarkScheme = darkColorScheme(
    primary = DroidDebColors.DebianCrimson,
    onPrimary = DroidDebColors.TextPrimary,
    primaryContainer = DroidDebColors.DebianSoftFill,
    onPrimaryContainer = DroidDebColors.DebianCrimsonBright,
    secondary = DroidDebColors.DebianCrimsonBright,
    onSecondary = DroidDebColors.BgMain,
    background = DroidDebColors.BgMain,
    onBackground = DroidDebColors.TextPrimary,
    surface = DroidDebColors.SurfaceCard,
    onSurface = DroidDebColors.TextPrimary,
    surfaceVariant = DroidDebColors.SurfaceElevated,
    onSurfaceVariant = DroidDebColors.TextSecondary,
    outline = DroidDebColors.BorderSubtle,
    error = DroidDebColors.StatusError
)

@Composable
fun DroidDebTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DebianCrimsonDarkScheme,
        typography = DroidDebTypography,
        shapes = AppShapes,
        content = content
    )
}
