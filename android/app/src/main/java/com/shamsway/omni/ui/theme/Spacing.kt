package com.shamsway.omni.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The 4dp-grid spacing scale. Screens use `AppTheme.spacing.md` instead of a
 * literal `16.dp` so the rhythm can be retuned in one place.
 */
@Immutable
data class Spacing(
    /** 4dp — inside a single component, e.g. value to its unit label. */
    val xs: Dp = 4.dp,
    /** 8dp — between tightly related components. */
    val sm: Dp = 8.dp,
    /** 16dp — default gap, and the standard card inset. */
    val md: Dp = 16.dp,
    /** 24dp — screen edge gutter, and separation between sections. */
    val lg: Dp = 24.dp,
    /** 32dp — around the hero readout, which needs room to breathe. */
    val xl: Dp = 32.dp,
)

/**
 * Corner radii. Kept next to spacing because they are the same design decision:
 * how chunky the surfaces feel.
 */
@Immutable
data class Shapes(
    val card: Dp = 20.dp,
    val chip: Dp = 12.dp,
)

internal val LocalSpacing = staticCompositionLocalOf { Spacing() }
internal val LocalShapeTokens = staticCompositionLocalOf { Shapes() }
