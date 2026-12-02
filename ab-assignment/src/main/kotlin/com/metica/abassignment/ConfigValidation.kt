package com.metica.abassignment

/**
 * Result of [ABAssignment.isValidConfig]: whether the value is valid and, if not, why.
 */
public class ConfigValidation internal constructor(
    /** True if the value passes every rule the library applies at runtime. */
    public val isValid: Boolean,
    /** Why the value is invalid; null when it is valid. */
    public val error: String?,
) {
    override fun toString(): String = "ConfigValidation(isValid=$isValid, error=$error)"
}
