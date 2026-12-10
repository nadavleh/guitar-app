package app.guitar.theory

/**
 * ECMAScript's Number-to-String is the shortest round-trip decimal; expand its exponent
 * form ("1e-7", "1.5e+21") to plain notation. Caller passes a finite double.
 */
internal actual fun plainDecimal(d: Double): String {
    val s: String = js("String(d)").unsafeCast<String>()
    val e = s.indexOfFirst { it == 'e' || it == 'E' }
    if (e < 0) return s
    val negative = s.startsWith("-")
    val mantissa = s.substring(if (negative) 1 else 0, e)
    val exp = s.substring(e + 1).removePrefix("+").toInt()
    val dot = mantissa.indexOf('.')
    val digits = if (dot < 0) mantissa else mantissa.removeRange(dot, dot + 1)
    val intLen = (if (dot < 0) mantissa.length else dot) + exp // digits before the point
    val plain = when {
        intLen <= 0 -> "0." + "0".repeat(-intLen) + digits
        intLen >= digits.length -> digits + "0".repeat(intLen - digits.length)
        else -> digits.substring(0, intLen) + "." + digits.substring(intLen)
    }
    return if (negative) "-$plain" else plain
}
