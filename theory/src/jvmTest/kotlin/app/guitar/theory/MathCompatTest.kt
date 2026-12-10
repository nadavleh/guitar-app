package app.guitar.theory

import org.junit.jupiter.api.Tag
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The common-code stand-ins for JVM-only calls (backend review G3) must reproduce the
 * JVM exactly, or moving the engine to commonMain would have changed its behaviour.
 */
@Tag("theory-core")
class MathCompatTest {

    @Test fun `javaRound matches java lang Math round`() {
        val edges = doubleArrayOf(
            0.0, -0.0, 0.5, -0.5, 1.5, -1.5, 2.5, -2.5, 0.49999999999999994, -0.49999999999999994,
            0.5000000000000001, -0.5000000000000001, 4503599627370495.5, -4503599627370495.5,
            4503599627370497.0, 9.3e18, -9.3e18, 1e300, -1e300, Double.MIN_VALUE, -Double.MIN_VALUE,
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 62.5, 187.49999999999997,
        )
        for (x in edges) assertEquals(Math.round(x), javaRound(x), "x=$x")
        val r = Random(7)
        repeat(200_000) {
            val x = when (it % 3) {
                0 -> r.nextDouble(-1e6, 1e6)
                1 -> (r.nextInt(-20_000, 20_000) / 2.0) // exact ties
                else -> Double.fromBits(r.nextLong()).takeIf { d -> d.isFinite() } ?: 0.0
            }
            assertEquals(Math.round(x), javaRound(x), "x=$x")
        }
    }

    @Test fun `hex4 matches String format`() {
        for (c in 0..0x2000) assertEquals("%04x".format(c), hex4(c))
    }
}
