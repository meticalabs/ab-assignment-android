package com.metica.abassignment

/**
 * Writes the request body as Newtonsoft's JsonConvert.SerializeObject(value, Formatting.None) does in the Unity
 * package (Json.NET 13, default settings), so the bytes sent are the same.
 */
internal object IngestJson {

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
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((key, item) in value) {
                    if (!first) {
                        sb.append(',')
                    }
                    first = false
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

    // StringEscapeHandling.Default: quote, backslash, control characters, U+0085, U+2028 and U+2029.
    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\t' -> sb.append("\\t")
                '\n' -> sb.append("\\n")
                '\u000C' -> sb.append("\\f")
                '\r' -> sb.append("\\r")
                '\u0085', ' ', ' ' -> appendUnicodeEscape(sb, c)
                else -> {
                    if (c.code < 0x20) {
                        appendUnicodeEscape(sb, c)
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
    }

    private fun appendUnicodeEscape(sb: StringBuilder, c: Char) {
        sb.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code))
    }
}
