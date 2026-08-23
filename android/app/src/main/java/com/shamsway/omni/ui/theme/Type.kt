package com.shamsway.omni.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal val OmniTypography = Typography().run {
    copy(
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.Medium),
        labelLarge = labelLarge.copy(letterSpacing = 0.5.sp),
        // Unit captions ("MPH", "WATTS") are set in wide-tracked small caps.
        labelSmall = labelSmall.copy(
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.6.sp,
        ),
    )
}

/**
 * Styles for the numeric readouts.
 *
 * These live outside [Typography] because M3's slots are semantic roles for
 * prose, and none of them mean "the number you stare at from four feet away".
 *
 * Every style is monospaced with `tnum` on. Non-tabular digits change width as
 * they animate, so a value sweeping 9.8 -> 12.4 makes the whole readout twitch
 * sideways on every frame. This is the single most important line in the file.
 */
@Immutable
data class MetricTypography(
    /** The one number the ride screen is built around. */
    val hero: TextStyle = TextStyle(
        fontSize = 96.sp,
        lineHeight = 100.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
    ),
    /** Second tier — resistance, and the gauge centre. */
    val primary: TextStyle = TextStyle(
        fontSize = 56.sp,
        lineHeight = 60.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
    ),
    /** The heart-rate readout under the zone meter in landscape: bigger than a
     *  tile value, smaller than the card values, so it reads as the number the
     *  meter above it is pointing at. */
    val readout: TextStyle = TextStyle(
        fontSize = 36.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
    ),
    /** Stat-tile values. */
    val secondary: TextStyle = TextStyle(
        fontSize = 26.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
    ),
    /** Inline figures in prose-ish contexts. */
    val inline: TextStyle = TextStyle(
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
    ),
    /** The unit caption sitting under a value. */
    val unit: TextStyle = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 2.4.sp,
    ),
    /**
     * Chart tick labels. Small and monospaced: the axis re-labels itself as the
     * rolling window advances, and proportional digits make the labels jitter
     * horizontally every time they change.
     */
    val axis: TextStyle = TextStyle(
        fontSize = 10.sp,
        lineHeight = 12.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
    ),
)

internal val LocalMetricTypography = staticCompositionLocalOf { MetricTypography() }
