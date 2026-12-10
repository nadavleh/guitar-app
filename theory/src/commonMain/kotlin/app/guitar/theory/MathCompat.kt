package app.guitar.theory

import kotlin.math.floor

/**
 * Common-code stand-ins for the few JVM-only calls the engine used before it became a
 * Kotlin Multiplatform module (backend review G3). Each one reproduces the JVM result
 * exactly, so the JVM build's behaviour (and every golden) is unchanged.
 */

/**
 * `java.lang.Math.round(double)`: nearest integer, ties toward +infinity, NaN -> 0,
 * saturating at the Long range. Not `kotlin.math.round` (ties-to-even) and not
 * `roundToLong()` (throws on NaN). `x - floor(x)` is exact for every finite double
 * (or rounds to a value on the same side of 0.5 as the true fraction), so the tie test
 * is exact.
 */
internal fun javaRound(x: Double): Long {
    if (x.isNaN()) return 0L
    if (x.isInfinite()) return if (x > 0) Long.MAX_VALUE else Long.MIN_VALUE
    val f = floor(x)
    return (if (x - f >= 0.5) f + 1.0 else f).toLong()
}

/**
 * A finite double as plain decimal text, as the JVM's
 * `BigDecimal(d.toString()).stripTrailingZeros().toPlainString()` writes it (JVM), or
 * from ECMAScript's shortest Number-to-String expanded out of exponent form (JS).
 */
internal expect fun plainDecimal(d: Double): String

/** `"%04x".format(code)`: lowercase hex, zero-padded to at least 4 digits. */
internal fun hex4(code: Int): String = code.toString(16).padStart(4, '0')
