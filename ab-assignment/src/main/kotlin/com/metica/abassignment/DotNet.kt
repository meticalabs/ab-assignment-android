package com.metica.abassignment

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

// The Unity package runs on .NET. These helpers give the few .NET behaviours the port depends on, so that the same
// input gives the same output on both platforms.

/** .NET text rules: char.IsWhiteSpace, string.Trim, Encoding.UTF8 and Uri.EscapeDataString. */
internal object DotNetText {

    /** char.IsWhiteSpace: Unicode separators, U+0009..U+000D, U+0085 and U+00A0. Not Java's isWhitespace. */
    fun isWhiteSpace(c: Char): Boolean {
        if (c in '\u0009'..'\u000D' || c == ' ' || c == '\u0085' || c == ' ') {
            return true
        }
        val type = Character.getType(c)
        return type == Character.SPACE_SEPARATOR.toInt() ||
            type == Character.LINE_SEPARATOR.toInt() ||
            type == Character.PARAGRAPH_SEPARATOR.toInt()
    }

    /** string.Trim() with no arguments. */
    fun trim(s: String): String = s.trim { isWhiteSpace(it) }

    /** string.IsNullOrWhiteSpace. */
    fun isNullOrWhiteSpace(s: String?): Boolean = s == null || s.all { isWhiteSpace(it) }

    /** Encoding.UTF8.GetBytes: a lone surrogate becomes U+FFFD (EF BF BD), not '?' as in String.getBytes. */
    fun utf8(s: String): ByteArray {
        val encoder = Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
            .replaceWith(byteArrayOf(0xEF.toByte(), 0xBF.toByte(), 0xBD.toByte()))
        val buffer: ByteBuffer = encoder.encode(CharBuffer.wrap(s))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        return bytes
    }

    /** Uri.EscapeDataString: RFC 3986 unreserved characters kept, everything else %XX of its UTF-8 bytes. */
    fun escapeDataString(s: String): String {
        val sb = StringBuilder()
        for (b in utf8(s)) {
            val c = (b.toInt() and 0xFF).toChar()
            if ((c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') ||
                c == '-' || c == '_' || c == '.' || c == '~'
            ) {
                sb.append(c)
            } else {
                sb.append('%').append(String.format(Locale.ROOT, "%02X", b.toInt() and 0xFF))
            }
        }
        return sb.toString()
    }
}

/** .NET double formatting as used by both JSON writers. */
internal object DotNetDouble {

    /**
     * double.ToString("R", InvariantCulture) followed by ".0" on whole numbers, as Json.cs and Newtonsoft's
     * JsonConvert.ToString(double) write it.
     */
    fun formatForJson(d: Double): String {
        if (d.isNaN() || d.isInfinite()) {
            throw IllegalArgumentException("JSON cannot hold NaN or Infinity")
        }
        val text = roundTrip(d)
        if (text.indexOf('.') < 0 && text.indexOf('E') < 0 && text.indexOf('e') < 0) {
            return "$text.0"
        }
        return text
    }

    /**
     * double.ToString("R") on .NET Core 3.0 and later: the shortest digits that read back as the same double; fixed
     * notation for decimal exponents -4 to 16, otherwise "d.dddE+XX" (checked against .NET 8 in
     * spec/golden-vectors/json.json).
     */
    fun roundTrip(d: Double): String {
        if (d == 0.0) {
            if (1.0 / d < 0) {
                return "-0"
            }
            return "0"
        }
        val exact = BigDecimal(d)
        var shortest: BigDecimal = exact
        for (precision in 1..17) {
            val candidate = exact.round(MathContext(precision, RoundingMode.HALF_EVEN))
            if (candidate.toDouble() == d) {
                shortest = candidate
                break
            }
        }
        val unscaled = shortest.unscaledValue().abs().toString().trimEnd('0')
        val digits = unscaled.ifEmpty { "0" }
        // Decimal exponent of the first digit: value = 0.d1d2... x 10^(exponent + 1).
        val exponent = shortest.precision() - shortest.scale() - 1
        val sb = StringBuilder()
        if (d < 0) {
            sb.append('-')
        }
        if (exponent >= -4 && exponent < 17) {
            if (exponent < 0) {
                sb.append("0.")
                repeat(-exponent - 1) { sb.append('0') }
                sb.append(digits)
            } else if (digits.length <= exponent + 1) {
                sb.append(digits)
                repeat(exponent + 1 - digits.length) { sb.append('0') }
            } else {
                sb.append(digits, 0, exponent + 1).append('.').append(digits, exponent + 1, digits.length)
            }
        } else {
            sb.append(digits[0])
            if (digits.length > 1) {
                sb.append('.').append(digits, 1, digits.length)
            }
            sb.append('E')
            if (exponent < 0) {
                sb.append('-')
            } else {
                sb.append('+')
            }
            sb.append(String.format(Locale.ROOT, "%02d", Math.abs(exponent)))
        }
        return sb.toString()
    }
}

/**
 * System.Decimal arithmetic as AssignmentConfig.cs uses it: a 96-bit mantissa with a scale of at most 28, rounded half
 * to even when a value does not fit.
 */
internal object DotNetDecimal {
    private const val MAX_SCALE = 28
    private val MAX_MANTISSA: BigInteger = BigInteger.ONE.shiftLeft(96).subtract(BigInteger.ONE)
    private val MAX_VALUE: BigDecimal = BigDecimal(MAX_MANTISSA)

    /**
     * decimal.TryParse(raw, NumberStyles.Float, InvariantCulture) for a JSON number literal. Null when the value is
     * beyond decimal's range (decimal.TryParse returns false); values too small for decimal become zero.
     */
    fun parse(raw: String): BigDecimal? {
        val match = NUMBER.matchEntire(raw) ?: return null
        val intDigits = match.groupValues[2]
        val fracDigits = match.groupValues[3]
        val expText = match.groupValues[4]
        val negative = match.groupValues[1] == "-"
        val digits = (intDigits + fracDigits).trimStart('0')
        if (digits.isEmpty()) {
            return BigDecimal.ZERO
        }
        // A huge exponent does not fit in a Long; it is clearly out of range in either direction.
        var exponent: Long = 0
        if (expText.isNotEmpty()) {
            val parsed = expText.toLongOrNull()
            if (parsed != null) {
                exponent = parsed
            } else if (expText.startsWith("-")) {
                exponent = Long.MIN_VALUE / 4
            } else {
                exponent = Long.MAX_VALUE / 4
            }
        }
        // value = digits x 10^(exponent - fracDigits.length); the leading digit is at 10^(magnitude).
        val pointShift = exponent - fracDigits.length
        val magnitude = pointShift + digits.length - 1
        if (magnitude > 28) {
            return null
        }
        if (magnitude < -(MAX_SCALE + 1)) {
            return BigDecimal.ZERO
        }
        var value = BigDecimal(BigInteger(digits), (-pointShift).toInt())
        if (negative) {
            value = value.negate()
        }
        return fit(value)
    }

    /** decimal multiplication: the exact product, rounded to fit 96 bits. */
    fun multiply(a: BigDecimal, b: BigDecimal): BigDecimal? = fit(a.multiply(b))

    /** decimal.Truncate(value) != value. */
    fun hasFraction(value: BigDecimal): Boolean = value.signum() != 0 && value.stripTrailingZeros().scale() > 0

    private fun fit(value: BigDecimal): BigDecimal? {
        var scale = minOf(maxOf(value.scale(), 0), MAX_SCALE)
        var rounded = value.setScale(scale, RoundingMode.HALF_EVEN)
        while (rounded.unscaledValue().abs() > MAX_MANTISSA) {
            if (scale == 0) {
                return null
            }
            scale--
            rounded = value.setScale(scale, RoundingMode.HALF_EVEN)
        }
        if (rounded.abs() > MAX_VALUE) {
            return null
        }
        return rounded
    }

    private val NUMBER = Regex("^(-?)([0-9]+)(?:\\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?$")
}

/** UTC calendar arithmetic on Unix epoch milliseconds (java.time needs API 26). */
internal object UtcTime {
    private const val MS_PER_DAY = 86_400_000L

    /** Days since 1970-01-01, the equivalent of DateTime.Date for comparisons. */
    fun dayNumber(epochMs: Long): Long = Math.floorDiv(epochMs, MS_PER_DAY)

    /** "yyyy-MM-dd". */
    fun formatDate(epochMs: Long): String {
        val (y, m, d) = civilFromDays(dayNumber(epochMs))
        return String.format(Locale.ROOT, "%04d-%02d-%02d", y, m, d)
    }

    /** "yyyy-MM-ddTHH:mm:ssZ". */
    fun formatDateTime(epochMs: Long): String {
        val days = dayNumber(epochMs)
        val (y, m, d) = civilFromDays(days)
        val secondsOfDay = (epochMs - days * MS_PER_DAY) / 1000
        return String.format(
            Locale.ROOT, "%04d-%02d-%02dT%02d:%02d:%02dZ",
            y, m, d, secondsOfDay / 3600, (secondsOfDay / 60) % 60, secondsOfDay % 60
        )
    }

    /** DateTime.TryParseExact(text, "yyyyMMdd", ...) for 8 ASCII digits: a real date in years 0001 to 9999. */
    fun isRealDate(yyyyMMdd: String): Boolean {
        if (yyyyMMdd.length != 8 || yyyyMMdd.any { it !in '0'..'9' }) {
            return false
        }
        val year = yyyyMMdd.substring(0, 4).toInt()
        val month = yyyyMMdd.substring(4, 6).toInt()
        val day = yyyyMMdd.substring(6, 8).toInt()
        if (year < 1 || month < 1 || month > 12 || day < 1) {
            return false
        }
        return day <= daysInMonth(year, month)
    }

    private fun daysInMonth(year: Int, month: Int): Int {
        if (month == 2) {
            if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) {
                return 29
            }
            return 28
        }
        if (month == 4 || month == 6 || month == 9 || month == 11) {
            return 30
        }
        return 31
    }

    // Howard Hinnant's civil_from_days.
    private fun civilFromDays(days: Long): Triple<Long, Int, Int> {
        val z = days + 719468
        val era = Math.floorDiv(z, 146097L)
        val doe = z - era * 146097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        var m = (mp - 9).toInt()
        if (mp < 10) {
            m = (mp + 3).toInt()
        }
        var y = yoe + era * 400
        if (m <= 2) {
            y++
        }
        return Triple(y, m, d)
    }
}
