/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object DroidDebShapes {
    val Card = RoundedCornerShape(12.dp)
    val Control = RoundedCornerShape(8.dp)
}

val AppShapes = Shapes(
    extraSmall = DroidDebShapes.Control,
    small = DroidDebShapes.Control,
    medium = DroidDebShapes.Card,
    large = DroidDebShapes.Card,
    extraLarge = DroidDebShapes.Card
)
