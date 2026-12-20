package app.guitar.theory.tools

import app.guitar.theory.plainDecimal

/**
 * ECMAScript's Number-to-String is already the shortest round-trip decimal (nearest
 * among the shortest), the same digits the JVM's exact BigDecimal search finds; only
 * the exponent form differs, and [plainDecimal] expands that.
 */
internal actual fun shortestRoundTrip(d: Double): String = plainDecimal(d)
