package com.metica.abassignment

/**
 * A JSON number kept as its source text, so that decimal values are not rounded through double.
 */
internal class JsonNumber(val raw: String) {

    /** The value as .NET's decimal.TryParse reads it, or null when it is out of decimal's range. */
    fun tryGetDecimal(): java.math.BigDecimal? = DotNetDecimal.parse(raw)

    /**
     * Long for integer literals that fit, otherwise Double as Mono's double.Parse reads it, or null when the value is
     * outside the double range.
     */
    fun toLongOrDouble(): Any? {
        val isInteger = raw.indexOf('.') < 0 && raw.indexOf('e') < 0 && raw.indexOf('E') < 0
        if (isInteger) {
            val l = raw.toLongOrNull()
            if (l != null) {
                return l
            }
        }
        return DotNetDouble.parse(raw)
    }

    override fun equals(other: Any?): Boolean = other is JsonNumber && other.raw == raw

    override fun hashCode(): Int = raw.hashCode()

    override fun toString(): String = raw
}

internal class JsonFormatException(message: String) : Exception(message)

/** Result of [Json.tryParse]: the value on success, otherwise the error. */
internal class JsonParseResult(val success: Boolean, val value: Any?, val error: String?)

/**
 * Minimal strict JSON reader and writer, a port of the Unity package's Json.cs.
 * Objects parse to LinkedHashMap<String, Any?> (document order), arrays to ArrayList<Any?>, numbers to [JsonNumber].
 * Duplicate object keys are rejected.
 */
internal object Json {
    private const val MAX_DEPTH = 64

    fun tryParse(text: String?): JsonParseResult {
        if (text == null) {
            return JsonParseResult(false, null, "null input")
        }
        return try {
            JsonParseResult(true, Parser(text).parseDocument(), null)
        } catch (e: JsonFormatException) {
            JsonParseResult(false, null, e.message)
        }
    }

    fun write(value: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, value)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is String -> writeString(sb, value)
            is Boolean -> {
                if (value) {
                    sb.append("true")
                } else {
                    sb.append("false")
                }
            }
            is Int -> sb.append(value.toString())
            is Long -> sb.append(value.toString())
            is Double -> sb.append(DotNetDouble.formatForJson(value))
            is JsonNumber -> sb.append(value.raw)
            is Map<*, *> -> {
                sb.append('{')
                var firstPair = true
                for ((key, item) in value) {
                    if (!firstPair) {
                        sb.append(',')
                    }
                    firstPair = false
                    writeString(sb, key as String)
                    sb.append(':')
                    writeValue(sb, item)
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                for (index in value.indices) {
                    if (index > 0) {
                        sb.append(',')
                    }
                    writeValue(sb, value[index])
                }
                sb.append(']')
            }
            else -> throw IllegalArgumentException("Unsupported JSON value type: " + value.javaClass.name)
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (c.code < 0x20) {
                        sb.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val s: String) {
        private var i = 0
        private var depth = 0

        fun parseDocument(): Any? {
            val value = parseValue()
            skipWhitespace()
            if (i != s.length) {
                throw fail("unexpected trailing characters")
            }
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (i >= s.length) {
                throw fail("unexpected end of input")
            }
            val c = s[i]
            return when (c) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> {
                    expectLiteral("true")
                    true
                }
                'f' -> {
                    expectLiteral("false")
                    false
                }
                'n' -> {
                    expectLiteral("null")
                    null
                }
                else -> {
                    if (c == '-' || (c in '0'..'9')) {
                        parseNumber()
                    } else {
                        throw fail("unexpected character '$c'")
                    }
                }
            }
        }

        private fun parseObject(): LinkedHashMap<String, Any?> {
            enterNested()
            i++ // '{'
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                i++
                depth--
                return result
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') {
                    throw fail("expected a string key")
                }
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                if (result.containsKey(key)) {
                    throw fail("duplicate key \"$key\"")
                }
                result[key] = value
                skipWhitespace()
                val c = peek()
                if (c == ',') {
                    i++
                    continue
                }
                if (c == '}') {
                    i++
                    depth--
                    return result
                }
                throw fail("expected ',' or '}'")
            }
        }

        private fun parseArray(): ArrayList<Any?> {
            enterNested()
            i++ // '['
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                i++
                depth--
                return result
            }
            while (true) {
                result.add(parseValue())
                skipWhitespace()
                val c = peek()
                if (c == ',') {
                    i++
                    continue
                }
                if (c == ']') {
                    i++
                    depth--
                    return result
                }
                throw fail("expected ',' or ']'")
            }
        }

        private fun parseString(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) {
                    throw fail("unterminated string")
                }
                val c = s[i++]
                if (c == '"') {
                    return sb.toString()
                }
                if (c.code < 0x20) {
                    throw fail("control character in string")
                }
                if (c != '\\') {
                    sb.append(c)
                    continue
                }
                if (i >= s.length) {
                    throw fail("unterminated escape")
                }
                val e = s[i++]
                when (e) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 > s.length) {
                            throw fail("truncated \\u escape")
                        }
                        val code = parseHex4(s.substring(i, i + 4)) ?: throw fail("invalid \\u escape")
                        sb.append(code.toChar())
                        i += 4
                    }
                    else -> throw fail("invalid escape '\\$e'")
                }
            }
        }

        // -?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?
        private fun parseNumber(): JsonNumber {
            val start = i
            if (peek() == '-') {
                i++
            }
            if (peek() == '0') {
                i++
            } else if (isDigit(peek())) {
                readDigits()
            } else {
                throw fail("invalid number")
            }
            if (peek() == '.') {
                i++
                if (!isDigit(peek())) {
                    throw fail("invalid number")
                }
                readDigits()
            }
            if (peek() == 'e' || peek() == 'E') {
                i++
                if (peek() == '+' || peek() == '-') {
                    i++
                }
                if (!isDigit(peek())) {
                    throw fail("invalid number")
                }
                readDigits()
            }
            return JsonNumber(s.substring(start, i))
        }

        private fun readDigits() {
            while (isDigit(peek())) {
                i++
            }
        }

        private fun isDigit(c: Char): Boolean = c in '0'..'9'

        private fun expectLiteral(literal: String) {
            if (!s.regionMatches(i, literal, 0, literal.length)) {
                throw fail("invalid literal")
            }
            i += literal.length
        }

        private fun expect(c: Char) {
            if (peek() != c) {
                throw fail("expected '$c'")
            }
            i++
        }

        private fun peek(): Char {
            if (i < s.length) {
                return s[i]
            }
            return '\u0000'
        }

        private fun skipWhitespace() {
            while (i < s.length) {
                val c = s[i]
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return
                }
                i++
            }
        }

        private fun enterNested() {
            depth++
            if (depth > MAX_DEPTH) {
                throw fail("nesting too deep")
            }
        }

        private fun fail(message: String): JsonFormatException = JsonFormatException("$message at position $i")

        // int.TryParse(hex, NumberStyles.AllowHexSpecifier): exactly the four characters, hex digits only.
        private fun parseHex4(hex: String): Int? {
            var code = 0
            for (h in hex) {
                val digit = Character.digit(h, 16)
                if (digit < 0 || h.code > 0x7F) {
                    return null
                }
                code = code * 16 + digit
            }
            return code
        }
    }
}
