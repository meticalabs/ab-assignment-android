package com.metica.abassignment

/** Result of [EventValidation.tryValidate]: null error when valid. */
internal class ValidationResult(val error: String?) {
    val isValid: Boolean
        get() = error == null
}

/**
 * The checks the Metica SDK applies to a custom event before queueing it. Metica ingestion answers 202 before it
 * validates, so an event that breaks these rules would be accepted and then lost; the library checks them itself.
 */
internal object EventValidation {
    const val MAX_PAYLOAD_KEYS = 100
    const val MAX_STRING_LENGTH = 200
    const val TRUNCATION_SUFFIX = "...[truncated]"

    // Same as the SDK: camelCase letters only, no digits or underscores.
    private val EVENT_TYPE_PATTERN = Regex("^[a-z]+(?:[A-Z][a-z]*)*\\z")

    /**
     * Valid if the event name and payload are valid. [reservedKeys] counts keys added at send time (consent_status)
     * towards the key limit. Values must be null, String, Boolean, Int, Long or a finite Double; nested objects and
     * arrays are not allowed.
     */
    fun tryValidate(eventType: String?, payload: Map<String, Any?>?, reservedKeys: Int): ValidationResult {
        if (eventType == null || !EVENT_TYPE_PATTERN.containsMatchIn(eventType)) {
            // C# string concatenation writes null as "".
            return ValidationResult("event name \"" + (eventType ?: "") + "\" is not camelCase letters only")
        }
        if (payload == null) {
            return ValidationResult("payload is null")
        }
        if (payload.size + reservedKeys > MAX_PAYLOAD_KEYS) {
            return ValidationResult("payload has more than $MAX_PAYLOAD_KEYS keys")
        }
        for ((key, value) in payload) {
            if (key.isEmpty()) {
                return ValidationResult("payload has an empty key")
            }
            if (!isAllowedValue(value)) {
                return ValidationResult("payload value $key has unsupported type " + value!!.javaClass.simpleName)
            }
        }
        return ValidationResult(null)
    }

    /** The SDK's cap: at most 200 characters, the suffix included. */
    fun cap(value: String?): String? {
        if (value == null || value.length <= MAX_STRING_LENGTH) {
            return value
        }
        return value.substring(0, MAX_STRING_LENGTH - TRUNCATION_SUFFIX.length) + TRUNCATION_SUFFIX
    }

    /** Caps every string value in place. Returns true if any value was cut. */
    fun capStrings(values: MutableMap<String, Any?>): Boolean {
        val longKeys = values.filter { (_, value) -> value is String && value.length > MAX_STRING_LENGTH }.keys
        if (longKeys.isEmpty()) {
            return false
        }
        for (key in longKeys) {
            values[key] = cap(values[key] as String)
        }
        return true
    }

    private fun isAllowedValue(value: Any?): Boolean = when (value) {
        null, is String, is Boolean, is Int, is Long -> true
        is Double -> !value.isNaN() && !value.isInfinite()
        else -> false
    }
}
