package app.guitar.theory.tools

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** BigDecimal is exact, so this is JDK-independent unlike Double.toString before JDK 19. */
internal actual fun shortestRoundTrip(d: Double): String {
    val exact = BigDecimal(d)
    for (p in 1..17) {
        val r = exact.round(MathContext(p, RoundingMode.HALF_EVEN))
        if (r.toDouble() == d) return r.stripTrailingZeros().toPlainString()
    }
    return exact.toPlainString()
}
