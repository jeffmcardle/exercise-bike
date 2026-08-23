package com.shamsway.omni

import kotlin.math.sin

/**
 * The scripted workout behind the debug-only "demo ride" button.
 *
 * Exists for UI work: emulators have no Bluetooth, so without this the live
 * screen is unreachable on one, and on a real phone it beats pedalling for an
 * hour to judge an animation. The script only produces *targets* — MainActivity
 * turns them into synthetic [Omni.Event.Live] frames fed through the real
 * [LiveDecoder], so what the screen shows is the production decode path, not a
 * mock. Cadence falls out of the emission interval (one frame per revolution,
 * like the console), power out of the work-accumulator delta.
 *
 * Four-minute loop — warm-up, steady effort, sprint, recovery — so the
 * five-minute chart window always holds varied data, and the HR targets sweep
 * through all four Fitbit zones. A little sine wobble keeps it looking like a
 * human rather than a metronome. Deterministic on purpose: the same second of
 * the script always looks the same, which is what you want when comparing two
 * UI tweaks.
 */
object DemoScript {

    data class Target(
        val rpm: Double,
        val watts: Double,
        val resistance: Int,
        val bpm: Int,
    )

    private const val CYCLE_SEC = 240.0

    fun at(t: Double): Target {
        val c = t % CYCLE_SEC
        val wobble = sin(t / 3.1) // slow drift, ±1
        return when {
            // Warm-up: everything ramps, HR from resting toward Moderate.
            c < 60 -> Target(
                rpm = lerp(42.0, 56.0, c / 60) + wobble,
                watts = lerp(35.0, 60.0, c / 60) + wobble * 2,
                resistance = 4,
                bpm = lerp(96.0, 122.0, c / 60).toInt(),
            )
            // Steady effort: Vigorous by the end.
            c < 150 -> Target(
                rpm = 68.0 + wobble * 2,
                watts = 125.0 + wobble * 6,
                resistance = 7,
                bpm = lerp(126.0, 150.0, (c - 60) / 90).toInt(),
            )
            // Sprint: Peak zone.
            c < 195 -> Target(
                rpm = 84.0 + wobble * 2,
                watts = 185.0 + wobble * 8,
                resistance = 8,
                bpm = lerp(152.0, 167.0, (c - 150) / 45).toInt(),
            )
            // Recovery: HR decays back toward Light.
            else -> Target(
                rpm = 46.0 + wobble,
                watts = 42.0 + wobble * 2,
                resistance = 4,
                bpm = lerp(160.0, 112.0, (c - 195) / 45).toInt(),
            )
        }
    }

    private fun lerp(a: Double, b: Double, f: Double) = a + (b - a) * f.coerceIn(0.0, 1.0)
}
