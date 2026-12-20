package app.guitar.theory

internal actual fun plainDecimal(d: Double): String =
    java.math.BigDecimal(d.toString()).stripTrailingZeros().toPlainString()
