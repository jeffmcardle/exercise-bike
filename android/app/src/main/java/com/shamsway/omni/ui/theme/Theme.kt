package com.shamsway.omni.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes as M3Shapes

/**
 * The single theme wrapper. Everything drawn by the app sits inside one of
 * these; nothing below it should reach for a raw [androidx.compose.ui.graphics.Color]
 * or a literal dp.
 *
 * @param dynamicColor use the wallpaper-derived Material You palette on
 *   Android 12+. Exposed rather than hardcoded because dynamic schemes are
 *   tuned for contrast against *prose*, and a pastel wallpaper can drag the
 *   96sp speed readout down to something you cannot read mid-sprint. The
 *   settings sheet lets you fall back to the hand-picked palette.
 */
@Composable
fun AppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val useDynamic = dynamicColor && supportsDynamic

    val colorScheme = when {
        useDynamic && darkTheme -> dynamicDarkColorScheme(context)
        useDynamic -> dynamicLightColorScheme(context)
        darkTheme -> OmniDarkColors
        else -> OmniLightColors
    }

    val metrics = remember(useDynamic, darkTheme, colorScheme) {
        when {
            useDynamic -> colorScheme.metricColorsFromScheme(darkTheme)
            darkTheme -> OmniDarkMetrics
            else -> OmniLightMetrics
        }
    }

    // Draw behind the system bars and match the icon tint to the scheme. The
    // hardcoded statusBarColor in themes.xml only covers the pre-Compose frame
    // before first draw.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, view)
                .isAppearanceLightStatusBars = !darkTheme
        }
    }

    val shapeTokens = remember { Shapes() }

    CompositionLocalProvider(
        LocalSpacing provides Spacing(),
        LocalShapeTokens provides shapeTokens,
        LocalMetricColors provides metrics,
        LocalMetricTypography provides MetricTypography(),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = OmniTypography,
            shapes = M3Shapes(
                extraSmall = RoundedCornerShape(6.dp),
                small = RoundedCornerShape(10.dp),
                medium = RoundedCornerShape(shapeTokens.chip),
                large = RoundedCornerShape(shapeTokens.card),
                extraLarge = RoundedCornerShape(28.dp),
            ),
            content = content,
        )
    }
}

/** Token accessors, so call sites read `AppTheme.spacing.md`. */
object AppTheme {
    val spacing: Spacing
        @Composable @ReadOnlyComposable get() = LocalSpacing.current

    val shapeTokens: Shapes
        @Composable @ReadOnlyComposable get() = LocalShapeTokens.current

    val metrics: MetricColors
        @Composable @ReadOnlyComposable get() = LocalMetricColors.current

    val metricType: MetricTypography
        @Composable @ReadOnlyComposable get() = LocalMetricTypography.current
}
