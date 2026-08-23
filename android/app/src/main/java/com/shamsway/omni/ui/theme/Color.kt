package com.shamsway.omni.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// ---------------------------------------------------------------------------
// Static fallback palette (pre-Android 12, or dynamic colour switched off)
//
// These are the v0.1 hand-picked values, kept deliberately: the app is read at
// arm's length while pedalling, so the dark scheme is near-black with high
// chroma accents rather than a tinted M3 surface.
// ---------------------------------------------------------------------------

private val Ink = Color(0xFF0B0F14)          // page background
private val InkElevated = Color(0xFF141B23)  // card / surface variant
private val InkHigh = Color(0xFF1D262F)      // pressed + outline-adjacent

private val Cyan = Color(0xFF4DD0E1)
private val CyanDim = Color(0xFF0E3339)
private val Amber = Color(0xFFFFCA28)
private val AmberDim = Color(0xFF3A2E06)
private val Green = Color(0xFF66BB6A)
private val GreenDim = Color(0xFF122C14)
private val Red = Color(0xFFEF5350)
private val Violet = Color(0xFFB388FF)   // cadence; the one metric with no M3 role

private val Muted = Color(0xFF7A8896)
private val Paper = Color(0xFFF7F9FB)
private val PaperElevated = Color(0xFFFFFFFF)

private val Rose = Color(0xFFF06292)      // heart rate; red is the convention
private val RoseDeep = Color(0xFFAD1457)

// Heart-rate zone ramp — Fitbit's four zones (Light, Moderate, Vigorous,
// Peak), which is where the boundaries the user configures come from too.
// Semantic — cool to hot is how every fitness product on earth draws
// intensity — so these do NOT follow the wallpaper under dynamic colour,
// only the light/dark switch. The light set is darker versions of the same
// hues so the segments still register against Paper.
private val HrZonesDark = listOf(
    Color(0xFF42A5F5), // Light
    Color(0xFF66BB6A), // Moderate
    Color(0xFFFFA726), // Vigorous
    Color(0xFFEF5350), // Peak
)
private val HrZonesLight = listOf(
    Color(0xFF1E88E5),
    Color(0xFF43A047),
    Color(0xFFFB8C00),
    Color(0xFFE53935),
)

internal val OmniDarkColors: ColorScheme = darkColorScheme(
    primary = Cyan,
    onPrimary = Color(0xFF00363D),
    primaryContainer = CyanDim,
    onPrimaryContainer = Cyan,
    secondary = Amber,
    onSecondary = Color(0xFF3E2E00),
    secondaryContainer = AmberDim,
    onSecondaryContainer = Amber,
    tertiary = Green,
    onTertiary = Color(0xFF00390A),
    tertiaryContainer = GreenDim,
    onTertiaryContainer = Green,
    background = Ink,
    onBackground = Color(0xFFE3E8ED),
    surface = Ink,
    onSurface = Color(0xFFE3E8ED),
    surfaceVariant = InkElevated,
    onSurfaceVariant = Muted,
    surfaceContainerLowest = Ink,
    surfaceContainerLow = InkElevated,
    surfaceContainer = InkElevated,
    surfaceContainerHigh = InkHigh,
    surfaceContainerHighest = InkHigh,
    outline = Color(0xFF3A4653),
    outlineVariant = Color(0xFF232D38),
    error = Red,
    onError = Color(0xFF5F0000),
)

internal val OmniLightColors: ColorScheme = lightColorScheme(
    primary = Color(0xFF00697A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFAFECFB),
    onPrimaryContainer = Color(0xFF001F26),
    secondary = Color(0xFF7A5900),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDF9B),
    onSecondaryContainer = Color(0xFF261A00),
    tertiary = Color(0xFF2A6B2E),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFAAF3A6),
    onTertiaryContainer = Color(0xFF002204),
    background = Paper,
    onBackground = Color(0xFF191C1E),
    surface = Paper,
    onSurface = Color(0xFF191C1E),
    surfaceVariant = Color(0xFFE4E9EE),
    onSurfaceVariant = Color(0xFF475059),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = PaperElevated,
    surfaceContainer = Color(0xFFEDF1F5),
    surfaceContainerHigh = Color(0xFFE7EBF0),
    surfaceContainerHighest = Color(0xFFE1E6EB),
    outline = Color(0xFF77808A),
    outlineVariant = Color(0xFFC7CDD3),
    error = Color(0xFFB3261E),
    onError = Color.White,
)

// ---------------------------------------------------------------------------
// Metric accents
//
// M3's role names (primary/secondary/tertiary) say nothing about *which*
// metric they belong to, and under Material You the concrete hues are the
// wallpaper's, not ours. Screens therefore ask for `AppTheme.metrics.speed`
// rather than a colour, and this layer decides what that resolves to.
// ---------------------------------------------------------------------------

@Immutable
data class MetricColors(
    val speed: Color,
    val power: Color,
    val resistance: Color,
    val distance: Color,
    val energy: Color,
    val cadence: Color,
    /** Heart rate, from a paired BLE broadcast (not the console — it has none). */
    val heartRate: Color,
    /** Zone bar segments — Light, Moderate, Vigorous, Peak. Fixed intensity
     *  ramp; see HrZonesDark. */
    val hrZones: List<Color>,
    /** Console is actively sending frames. */
    val live: Color,
    /** Deemphasised labels, units, placeholder dashes. */
    val muted: Color,
)

/**
 * Under dynamic colour the accents are pulled from the generated scheme so the
 * screen still reads as one palette. Note this collapses speed and distance
 * onto the same hue — the wallpaper only gives us three usable accent roles,
 * and inventing a fourth from thin air is what makes Material You apps look
 * broken.
 */
internal fun ColorScheme.metricColorsFromScheme(darkTheme: Boolean): MetricColors = MetricColors(
    speed = primary,
    power = tertiary,
    resistance = secondary,
    distance = primary,
    energy = secondary,
    // Shares secondary rather than reaching for a fourth accent -- see above.
    cadence = secondary,
    // The error role is the only scheme slot that stays red-toned no matter
    // what the wallpaper is, and red is what heart rate reads as.
    heartRate = error,
    hrZones = if (darkTheme) HrZonesDark else HrZonesLight,
    live = tertiary,
    muted = onSurfaceVariant,
)

internal val OmniDarkMetrics = MetricColors(
    speed = Cyan,
    power = Green,
    resistance = Amber,
    distance = Cyan,
    energy = Amber,
    cadence = Violet,
    heartRate = Rose,
    hrZones = HrZonesDark,
    live = Green,
    muted = Muted,
)

internal val OmniLightMetrics = MetricColors(
    speed = Color(0xFF00697A),
    power = Color(0xFF2A6B2E),
    resistance = Color(0xFF8A6400),
    distance = Color(0xFF00697A),
    energy = Color(0xFF8A6400),
    cadence = Color(0xFF5A3FA8),
    heartRate = RoseDeep,
    hrZones = HrZonesLight,
    live = Color(0xFF2A6B2E),
    muted = Color(0xFF5B646D),
)

internal val LocalMetricColors = staticCompositionLocalOf { OmniDarkMetrics }
