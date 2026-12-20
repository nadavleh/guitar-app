package app.guitar.theory.tools

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * BigDecimal is exact, so this is JDK-independent unlike Double.toString before JDK 19.
 *
 * For each precision p, the shortest decimal need not be the NEAREST p-digit rounding of
 * the exact value: a neighbour one unit away can also parse back to [d] (5.684341886080802e-14
 * does, while the nearest 16-digit rounding ...801 does not). ECMAScript's Number-to-String
 * takes the closest p-digit decimal that round-trips, so test the rounding and both
 * neighbours and keep the closest — otherwise the JVM wrote 17 digits where Kotlin/JS (and
 * the web) write 16, and the kotlin-js goldens parity job failed.
 */
internal actual fun shortestRoundTrip(d: Double): String {
    val exact = BigDecimal(d)
    for (p in 1..17) {
        val r = exact.round(MathContext(p, RoundingMode.HALF_EVEN))
        val unit = r.ulp()
        val ok = listOf(r, r.subtract(unit), r.add(unit)).filter { it.toDouble() == d }
        if (ok.isNotEmpty()) {
            return ok.minWith(compareBy<BigDecimal> { it.subtract(exact).abs() }).stripTrailingZeros().toPlainString()
        }
    }
    return exact.toPlainString()
}
