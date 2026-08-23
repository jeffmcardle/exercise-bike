package com.shamsway.omni

/**
 * Calories from mechanical work.
 *
 * The console has no live calorie field at all; it only reports calories in a
 * stored record after "End Workout". What the live frame gives us is a work
 * accumulator, and gross metabolic cost is roughly that divided by cycling's
 * ~22% mechanical efficiency. Expect it to be in the same neighborhood as the
 * console's post-workout figure, not identical to it — which is why everything
 * that displays it marks it with an asterisk.
 *
 * This lives here rather than in the UI because the Health Connect layer needs
 * the same number, and the 22% figure must not exist in two places.
 */
const val CYCLING_EFFICIENCY = 0.22
const val JOULES_PER_KCAL = 4184.0

fun kcalFromWork(joules: Double): Double =
    joules / CYCLING_EFFICIENCY / JOULES_PER_KCAL
