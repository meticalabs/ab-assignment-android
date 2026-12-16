package com.metica.abassignment

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

// The Unity package runs on Mono (.NET). These helpers give the few .NET behaviours the port depends on, so that the
// same input gives the same output on both platforms.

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

/**
 * Double formatting and parsing as Unity's Mono does them, for both JSON writers (Json.cs and Json.NET) and for numbers
 * read back from the stored queue. Same model as the iOS library's DotNetDouble.
 */
internal object DotNetDouble {
    private class NumberBuffer(var isNegative: Boolean, var digits: MutableList<Int>, var scale: Int)

    private const val MAX_BUFFERED_DIGITS = 50

    private val POWERS_OF_TEN: List<ULong> = listOf(
        0xa000_0000_0000_0000uL, 0xc800_0000_0000_0000uL, 0xfa00_0000_0000_0000uL, 0x9c40_0000_0000_0000uL,
        0xc350_0000_0000_0000uL, 0xf424_0000_0000_0000uL, 0x9896_8000_0000_0000uL, 0xbebc_2000_0000_0000uL,
        0xee6b_2800_0000_0000uL, 0x9502_f900_0000_0000uL, 0xba43_b740_0000_0000uL, 0xe8d4_a510_0000_0000uL,
        0x9184_e72a_0000_0000uL, 0xb5e6_20f4_8000_0000uL, 0xe35f_a931_a000_0000uL,
        0xcccc_cccc_cccc_cccduL, 0xa3d7_0a3d_70a3_d70buL, 0x8312_6e97_8d4f_df3cuL, 0xd1b7_1758_e219_652euL,
        0xa7c5_ac47_1b47_8425uL, 0x8637_bd05_af6c_69b7uL, 0xd6bf_94d5_e57a_42beuL, 0xabcc_7711_8461_ceffuL,
        0x8970_5f41_36b4_a599uL, 0xdbe6_fece_bded_d5c2uL, 0xafeb_ff0b_cb24_ab02uL, 0x8cbc_cc09_6f50_88cfuL,
        0xe12e_1342_4bb4_0e18uL, 0xb424_dc35_095c_d813uL, 0x901d_7cf7_3ab0_acdcuL,
    )
    private val POWERS_OF_TEN_EXPONENTS = intArrayOf(4, 7, 10, 14, 17, 20, 24, 27, 30, 34, 37, 40, 44, 47, 50)
    private val POWERS_OF_TEN_BY_16: List<ULong> = listOf(
        0x8e1b_c9bf_0400_0000uL, 0x9dc5_ada8_2b70_b59euL, 0xaf29_8d05_0e43_95d6uL, 0xc278_1f49_ffcf_a6d4uL,
        0xd7e7_7a8f_87da_f7fauL, 0xefb3_ab16_c59b_14a0uL, 0x850f_adc0_9923_329cuL, 0x93ba_47c9_80e9_8cdeuL,
        0xa402_b9c5_a8d3_a6e6uL, 0xb616_a12b_7fe6_17a8uL, 0xca28_a291_859b_bf90uL, 0xe070_f78d_3927_5566uL,
        0xf92e_0c35_3782_6140uL, 0x8a52_96ff_e33c_c92cuL, 0x9991_a6f3_d6bf_1762uL, 0xaa7e_ebfb_9df9_de8auL,
        0xbd49_d14a_a79d_bc7euL, 0xd226_fc19_5c6a_2f88uL, 0xe950_df20_247c_83f8uL, 0x8184_2f29_f2cc_e373uL,
        0x8fca_c257_558e_e4e2uL,
        0xe695_94be_c44d_e160uL, 0xcfb1_1ead_4539_94c3uL, 0xbb12_7c53_b17e_c165uL, 0xa87f_ea27_a539_e9b3uL,
        0x97c5_60ba_6b09_19b5uL, 0x88b4_02f7_fd75_53abuL, 0xf643_35bc_f065_d3a0uL, 0xddd0_467c_64bc_e4c4uL,
        0xc7ca_ba6e_7c53_82eduL, 0xb3f4_e093_db73_a0b7uL, 0xa217_27db_38cb_0053uL, 0x91ff_8377_5423_cc29uL,
        0x8380_dea9_3da4_bc82uL, 0xece5_3cec_4a31_4f00uL, 0xd560_5fcd_cf32_e217uL, 0xc031_4325_637a_1978uL,
        0xad1c_8eab_5ee4_3ba2uL, 0x9bec_ce62_836a_c5b0uL, 0x8c71_dcd9_ba0b_495cuL, 0xfd00_b897_4782_3938uL,
        0xe3e2_7a44_4d8d_991auL,
    )
    private val POWERS_OF_TEN_BY_16_EXPONENTS = intArrayOf(
        54, 107, 160, 213, 266, 319, 373, 426, 479, 532, 585, 638, 691, 745, 798, 851, 904, 957, 1010, 1064, 1117,
    )

    /**
     * double.ToString("R", InvariantCulture) followed by ".0" on whole numbers, as Json.cs and Newtonsoft's
     * JsonConvert.ToString(double) write it.
     */
    fun formatForJson(d: Double): String {
        if (d.isNaN() || d.isInfinite()) {
            throw IllegalArgumentException("JSON cannot hold NaN or Infinity")
        }
        val text = roundTripText(d)
        if (text.indexOf('.') < 0 && text.indexOf('E') < 0 && text.indexOf('e') < 0) {
            return "$text.0"
        }
        return text
    }

    /**
     * double.ToString("R") on Mono: 15 significant digits when they read back (by Mono's parser) as the same double,
     * otherwise 17; fixed notation unless the exponent is above the precision or below -4, then "d.dddE+XX". Negative
     * zero is written "0".
     */
    fun roundTripText(value: Double): String {
        val fifteenDigits = number(value, 15)
        if (toDouble(fifteenDigits) == value) {
            return general(fifteenDigits, 15)
        }
        return general(number(value, 17), 17)
    }

    /**
     * double.Parse(text, NumberStyles.Float, InvariantCulture) on Mono for a JSON number literal, including its lossy
     * 64-bit arithmetic. Null when the value is outside the double range; negative zero reads as zero.
     */
    fun parse(text: String): Double? {
        val number = NumberBuffer(false, ArrayList(), 0)
        val significantDigits = ArrayList<Int>()
        var lastNonZeroCount = 0
        var seenNonZero = false
        var inFraction = false
        var index = 0
        if (text.startsWith("-")) {
            number.isNegative = true
            index++
        }
        while (index < text.length && text[index] != 'e' && text[index] != 'E') {
            val character = text[index]
            index++
            if (character == '.') {
                inFraction = true
                continue
            }
            val digit = character - '0'
            if (digit != 0 || seenNonZero) {
                if (significantDigits.size < MAX_BUFFERED_DIGITS) {
                    significantDigits.add(digit)
                    if (digit != 0) {
                        lastNonZeroCount = significantDigits.size
                    }
                }
                if (!inFraction) {
                    number.scale++
                }
                seenNonZero = true
            } else if (inFraction) {
                number.scale--
            }
        }
        number.digits = significantDigits.subList(0, lastNonZeroCount).toMutableList()
        if (index < text.length) {
            number.scale += exponent(text.substring(index + 1))
        }
        val value = toDouble(number)
        if (value.isInfinite()) {
            return null
        }
        if (value == 0.0) {
            return 0.0
        }
        return value
    }

    private fun exponent(text: String): Int {
        var digits = text
        val isNegative = digits.startsWith("-")
        if (digits.startsWith("-") || digits.startsWith("+")) {
            digits = digits.substring(1)
        }
        var exponent = 0
        for (character in digits) {
            exponent = exponent * 10 + (character - '0')
            if (exponent > 1000) {
                exponent = 9999
                break
            }
        }
        if (isNegative) {
            return -exponent
        }
        return exponent
    }

    // The first precision digits of the exact value, rounded half up from the digit after them (Mono's digit
    // generation). The exact expansion is rounded half-even to 41 significant digits, as "%.40e" does.
    private fun number(value: Double, precision: Int): NumberBuffer {
        val isNegative = java.lang.Double.doubleToRawLongBits(value) < 0
        if (value == 0.0 && !isNegative) {
            return NumberBuffer(false, MutableList(precision) { 0 }, 0)
        }
        val exact = BigDecimal(Math.abs(value)).round(MathContext(41, RoundingMode.HALF_EVEN))
        val unscaled = exact.unscaledValue().toString()
        val allDigits = ArrayList<Int>(41)
        for (character in unscaled) {
            allDigits.add(character - '0')
        }
        while (allDigits.size < 41) {
            allDigits.add(0)
        }
        val exponent = exact.precision() - exact.scale() - 1
        val number = NumberBuffer(isNegative, allDigits.subList(0, precision).toMutableList(), exponent + 1)
        if (allDigits[precision] < 5) {
            return number
        }
        var index = precision - 1
        while (number.digits[index] == 9 && index > 0) {
            number.digits[index] = 0
            index--
        }
        if (index == 0 && number.digits[index] == 9) {
            number.digits[index] = 1
            number.scale++
        } else {
            number.digits[index]++
        }
        return number
    }

    private fun general(number: NumberBuffer, precision: Int): String {
        val digits = number.digits.toMutableList()
        while (digits.isNotEmpty() && digits.last() == 0) {
            digits.removeAt(digits.size - 1)
        }
        if (digits.isEmpty()) {
            return "0"
        }
        var digitPosition = number.scale
        val isScientific = digitPosition > precision || digitPosition < -3
        if (isScientific) {
            digitPosition = 1
        }
        val sb = StringBuilder()
        if (number.isNegative) {
            sb.append('-')
        }
        var next = 0
        if (digitPosition > 0) {
            repeat(digitPosition) {
                if (next < digits.size) {
                    sb.append(digits[next])
                    next++
                } else {
                    sb.append('0')
                }
            }
        } else {
            sb.append('0')
        }
        if (next < digits.size || digitPosition < 0) {
            sb.append('.')
            repeat(maxOf(0, -digitPosition)) { sb.append('0') }
            while (next < digits.size) {
                sb.append(digits[next])
                next++
            }
        }
        if (isScientific) {
            val exponent = number.scale - 1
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

    // Mono's NumberBufferToDouble: at most 18 digits, scaled by lossy 64-bit multiplications.
    private fun toDouble(number: NumberBuffer): Double {
        var firstNonZero = 0
        while (firstNonZero < number.digits.size && number.digits[firstNonZero] == 0) {
            firstNonZero++
        }
        val digits = number.digits.subList(firstNonZero, number.digits.size)
        if (digits.isEmpty()) {
            return 0.0
        }
        val total = number.digits.size
        var remaining = digits.size
        var count = minOf(remaining, 9)
        remaining -= count
        var mantissa: ULong = digitsToInt(digits, 0, count).toULong()
        if (remaining > 0) {
            count = minOf(remaining, 9)
            remaining -= count
            val multiplier = (POWERS_OF_TEN[count - 1] shr (64 - POWERS_OF_TEN_EXPONENTS[count - 1])).toUInt()
            mantissa = mantissa.toUInt().toULong() * multiplier.toULong() + digitsToInt(digits, 9, count).toULong()
        }
        val scale = number.scale - (total - remaining)
        val absoluteScale = Math.abs(scale)
        if (absoluteScale >= 22 * 16) {
            var infinityOrZero = 0.0
            if (scale > 0) {
                infinityOrZero = Double.POSITIVE_INFINITY
            }
            if (number.isNegative) {
                return -infinityOrZero
            }
            return infinityOrZero
        }

        var exponent = 64
        for (shift in intArrayOf(32, 16, 8, 4, 2, 1)) {
            if (mantissa and (ULong.MAX_VALUE shr shift).inv() == 0uL) {
                mantissa = mantissa shl shift
                exponent -= shift
            }
        }

        val smallIndex = absoluteScale and 15
        if (smallIndex != 0) {
            val multiplierExponent = POWERS_OF_TEN_EXPONENTS[smallIndex - 1]
            var tableIndex = smallIndex - 1
            if (scale < 0) {
                exponent += -multiplierExponent + 1
                tableIndex += 15
            } else {
                exponent += multiplierExponent
            }
            val product = multiplyLossy(mantissa, POWERS_OF_TEN[tableIndex])
            mantissa = product.first
            exponent += product.second
        }
        val largeIndex = absoluteScale shr 4
        if (largeIndex != 0) {
            val multiplierExponent = POWERS_OF_TEN_BY_16_EXPONENTS[largeIndex - 1]
            var tableIndex = largeIndex - 1
            if (scale < 0) {
                exponent += -multiplierExponent + 1
                tableIndex += 21
            } else {
                exponent += multiplierExponent
            }
            val product = multiplyLossy(mantissa, POWERS_OF_TEN_BY_16[tableIndex])
            mantissa = product.first
            exponent += product.second
        }

        if (mantissa and (1uL shl 10) != 0uL) {
            var rounded = mantissa + ((1uL shl 10) - 1uL) + ((mantissa shr 11) and 1uL)
            if (rounded < mantissa) {
                rounded = (rounded shr 1) or 0x8000_0000_0000_0000uL
                exponent++
            }
            mantissa = rounded
        }

        exponent += 0x3FE
        var bits: ULong
        if (exponent <= 0) {
            if (exponent == -52 && mantissa >= 0x8000_0000_0000_0058uL) {
                bits = 1uL
            } else if (exponent <= -52) {
                bits = 0uL
            } else {
                bits = mantissa shr (-exponent + 11 + 1)
            }
        } else if (exponent >= 0x7FF) {
            bits = 0x7FF0_0000_0000_0000uL
        } else {
            bits = (exponent.toULong() shl 52) + ((mantissa shr 11) and 0x000F_FFFF_FFFF_FFFFuL)
        }
        if (number.isNegative) {
            bits = bits or 0x8000_0000_0000_0000uL
        }
        return java.lang.Double.longBitsToDouble(bits.toLong())
    }

    private fun digitsToInt(digits: List<Int>, from: Int, count: Int): UInt {
        var value = 0u
        for (i in from until from + count) {
            value = value * 10u + digits[i].toUInt()
        }
        return value
    }

    // The high 64 bits of the 128-bit product, without the low-word carry, normalised so the top bit is set; the
    // second value is the change to the binary exponent.
    private fun multiplyLossy(lhs: ULong, rhs: ULong): Pair<ULong, Int> {
        val lhsHigh = lhs shr 32
        val lhsLow = lhs and 0xFFFF_FFFFuL
        val rhsHigh = rhs shr 32
        val rhsLow = rhs and 0xFFFF_FFFFuL
        val product = (lhsHigh * rhsHigh) + ((lhsHigh * rhsLow) shr 32) + ((lhsLow * rhsHigh) shr 32)
        if (product and 0x8000_0000_0000_0000uL == 0uL) {
            return Pair(product shl 1, -1)
        }
        return Pair(product, 0)
    }
}

/**
 * System.Decimal arithmetic as AssignmentConfig.cs uses it on Mono: a 96-bit mantissa with a scale of at most 28.
 * Same model as the iOS library's DotNetDecimal.
 */
internal object DotNetDecimal {
    private const val MAX_BUFFERED_DIGITS = 50
    private const val MAX_PRECISION = 29
    private const val MAX_SCALE = 28
    private val MAX_MANTISSA: BigInteger = BigInteger.ONE.shiftLeft(96).subtract(BigInteger.ONE)
    private val MAX_VALUE: BigDecimal = BigDecimal(MAX_MANTISSA)
    private val MULTIPLY_LIMIT = digits("7922816251426433759354395033")
    private val MANTISSA_OVERFLOW = digits("79228162514264337593543950336")
    private val MANTISSA_AFTER_OVERFLOW = digits("7922816251426433759354395034")

    /**
     * decimal.TryParse(raw, NumberStyles.Float, InvariantCulture) on Mono for a JSON number literal: Mono's
     * NumberBufferToDecimal, which keeps at most 50 digits and rounds half to even judged from at most 20 more digits.
     * Null when the value is beyond decimal's range; values too small for decimal become zero.
     */
    fun parse(raw: String): BigDecimal? {
        var index = 0
        val negative = raw.startsWith("-")
        if (negative) {
            index++
        }
        val buffer = ArrayList<Int>()
        var scale = 0
        var seenNonZero = false
        var inFraction = false
        while (index < raw.length && raw[index] != 'e' && raw[index] != 'E') {
            val character = raw[index]
            index++
            if (character == '.') {
                inFraction = true
                continue
            }
            val digit = character - '0'
            if (digit != 0 || seenNonZero) {
                if (buffer.size < MAX_BUFFERED_DIGITS) {
                    buffer.add(digit)
                }
                if (!inFraction) {
                    scale++
                }
                seenNonZero = true
            } else if (inFraction) {
                scale--
            }
        }
        if (index < raw.length) {
            index++
            val negativeExponent = raw[index] == '-'
            if (raw[index] == '-' || raw[index] == '+') {
                index++
            }
            var exponent = 0
            while (index < raw.length) {
                exponent = exponent * 10 + (raw[index] - '0')
                index++
                if (exponent > 1000) {
                    exponent = 9999
                    break
                }
            }
            if (negativeExponent) {
                scale -= exponent
            } else {
                scale += exponent
            }
        }
        val mantissa = toMantissa(buffer, scale) ?: return null
        if (mantissa.first.isEmpty()) {
            return BigDecimal.ZERO
        }
        var value = BigDecimal(BigInteger(mantissa.first.joinToString("")), mantissa.second)
        if (negative) {
            value = value.negate()
        }
        return value
    }

    /** decimal multiplication: the exact product, rounded to fit 96 bits. */
    fun multiply(a: BigDecimal, b: BigDecimal): BigDecimal? = fit(a.multiply(b))

    /** decimal.Truncate(value) != value. */
    fun hasFraction(value: BigDecimal): Boolean = value.signum() != 0 && value.stripTrailingZeros().scale() > 0

    // The mantissa digits (no leading zero) and the scale, or null when out of range.
    private fun toMantissa(buffer: List<Int>, pointScale: Int): Pair<List<Int>, Int>? {
        if (buffer.isEmpty()) {
            return Pair(emptyList(), 0)
        }
        var exponent = pointScale
        if (exponent > MAX_PRECISION) {
            return null
        }
        var mantissa: List<Int> = ArrayList()
        var position = 0
        while (exponent > 0 || (position < buffer.size && exponent > -MAX_SCALE)) {
            val comparison = compare(mantissa, MULTIPLY_LIMIT)
            var next = 0
            if (position < buffer.size) {
                next = buffer[position]
            }
            if (comparison > 0 || (comparison == 0 && next > 5)) {
                break
            }
            if (position < buffer.size) {
                position++
            }
            if (mantissa.isNotEmpty() || next != 0) {
                mantissa = mantissa + next
            }
            exponent--
        }
        if (position < buffer.size && buffer[position] >= 5 && shouldRoundUp(buffer, position)) {
            mantissa = increment(mantissa)
            if (mantissa == MANTISSA_OVERFLOW) {
                mantissa = MANTISSA_AFTER_OVERFLOW
                exponent++
            }
        }
        if (exponent > 0) {
            return null
        }
        if (exponent <= -MAX_PRECISION) {
            return Pair(emptyList(), 0)
        }
        return Pair(mantissa, -exponent)
    }

    // Half to even, judged from the previous digit and at most 20 more digits.
    private fun shouldRoundUp(buffer: List<Int>, position: Int): Boolean {
        val previousDigitIsEven = position == 0 || buffer[position - 1] % 2 == 0
        if (buffer[position] != 5 || !previousDigitIsEven) {
            return true
        }
        var index = position + 1
        var remainingLookahead = 20
        while (index < buffer.size && buffer[index] == 0 && remainingLookahead != 0) {
            index++
            remainingLookahead--
        }
        return index != buffer.size && remainingLookahead != 0
    }

    private fun increment(number: List<Int>): List<Int> {
        val result = number.toMutableList()
        var index = result.size - 1
        while (index >= 0) {
            if (result[index] < 9) {
                result[index]++
                return result
            }
            result[index] = 0
            index--
        }
        return listOf(1) + result
    }

    private fun compare(lhs: List<Int>, rhs: List<Int>): Int {
        if (lhs.size != rhs.size) {
            return lhs.size.compareTo(rhs.size)
        }
        for (i in lhs.indices) {
            if (lhs[i] != rhs[i]) {
                return lhs[i].compareTo(rhs[i])
            }
        }
        return 0
    }

    private fun digits(text: String): List<Int> = text.map { it - '0' }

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
