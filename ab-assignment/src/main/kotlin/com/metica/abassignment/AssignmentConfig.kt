package com.metica.abassignment

/** Result of [AssignmentConfig.tryParse]: the config on success, otherwise the error. */
internal class ConfigParseResult(val config: AssignmentConfig?, val error: String?)

/** Result of [AssignmentConfig.tryParseExperimentId]: the percentage segment in basis points, or the error. */
internal class ExperimentIdParseResult(val percentageBasisPoints: Int, val error: String?)

/**
 * A validated metica_assignment config value.
 */
internal class AssignmentConfig private constructor(
    val experimentId: String,
    /**
     * The experiment id that salts the bucket. It is [experimentId] unless the config names an earlier experiment to
     * keep its buckets across a percentage change.
     */
    val bucketingExperimentId: String,
    val meticaPercentageBasisPoints: Int,
    val enabled: Boolean,
) {
    companion object {
        const val EXPERIMENT_ID_FIELD = "experiment_id"
        const val METICA_PERCENTAGE_FIELD = "metica_percentage"
        const val ENABLED_FIELD = "enabled"
        const val BUCKETING_EXPERIMENT_ID_FIELD = "bucketing_experiment_id"

        // <game-applovin-id>-<YYYYMMDD>-<canonical percentage>. \z, not $, so a trailing newline is rejected.
        private val EXPERIMENT_ID_PATTERN = Regex(
            "^[a-z0-9._]{1,64}-([0-9]{8})-(100|[1-9]?[0-9](?:\\.[0-9]?[1-9])?)\\z"
        )

        private val ONE_HUNDRED = java.math.BigDecimal(100)

        /**
         * Parses and validates a config JSON value. Unknown extra fields are ignored.
         */
        fun tryParse(json: String?): ConfigParseResult {
            if (json.isNullOrEmpty()) {
                return ConfigParseResult(null, "config value is empty")
            }
            val parsed = Json.tryParse(json)
            if (!parsed.success) {
                return ConfigParseResult(null, "config value is not valid JSON: " + parsed.error)
            }
            val fields = parsed.value as? Map<*, *> ?: return ConfigParseResult(null, "config value is not a JSON object")

            if (!fields.containsKey(EXPERIMENT_ID_FIELD)) {
                return ConfigParseResult(null, "$EXPERIMENT_ID_FIELD is missing")
            }
            val experimentId = fields[EXPERIMENT_ID_FIELD] as? String
                ?: return ConfigParseResult(null, "$EXPERIMENT_ID_FIELD is not a string")

            if (!fields.containsKey(METICA_PERCENTAGE_FIELD)) {
                return ConfigParseResult(null, "$METICA_PERCENTAGE_FIELD is missing")
            }
            val percentageNumber = fields[METICA_PERCENTAGE_FIELD] as? JsonNumber
                ?: return ConfigParseResult(null, "$METICA_PERCENTAGE_FIELD is not a number")
            val percentage = tryPercentageToBasisPoints(percentageNumber)
            if (percentage.error != null) {
                return ConfigParseResult(null, percentage.error)
            }

            if (!fields.containsKey(ENABLED_FIELD)) {
                return ConfigParseResult(null, "$ENABLED_FIELD is missing")
            }
            val enabled = fields[ENABLED_FIELD] as? Boolean
                ?: return ConfigParseResult(null, "$ENABLED_FIELD is not a bool")

            val id = tryParseExperimentId(EXPERIMENT_ID_FIELD, experimentId)
            if (id.error != null) {
                return ConfigParseResult(null, id.error)
            }
            if (id.percentageBasisPoints != percentage.percentageBasisPoints) {
                return ConfigParseResult(
                    null,
                    "the percentage segment of $EXPERIMENT_ID_FIELD \"$experimentId\" does not equal " +
                        "$METICA_PERCENTAGE_FIELD ${percentageNumber.raw}"
                )
            }

            var bucketingExperimentId = experimentId
            if (fields.containsKey(BUCKETING_EXPERIMENT_ID_FIELD)) {
                val bucketingId = fields[BUCKETING_EXPERIMENT_ID_FIELD] as? String
                    ?: return ConfigParseResult(null, "$BUCKETING_EXPERIMENT_ID_FIELD is not a string")
                val bucketing = tryParseExperimentId(BUCKETING_EXPERIMENT_ID_FIELD, bucketingId)
                if (bucketing.error != null) {
                    return ConfigParseResult(null, bucketing.error)
                }
                bucketingExperimentId = bucketingId
            }

            return ConfigParseResult(
                AssignmentConfig(experimentId, bucketingExperimentId, percentage.percentageBasisPoints, enabled),
                null
            )
        }

        /**
         * Checks the experiment id rules and returns the percentage segment in basis points.
         * [field] is the config field that holds the id; the error text names it.
         */
        fun tryParseExperimentId(field: String, experimentId: String?): ExperimentIdParseResult {
            val match = EXPERIMENT_ID_PATTERN.find(experimentId ?: "")
                ?: return ExperimentIdParseResult(
                    0,
                    field + " \"" + (experimentId ?: "") +
                        "\" does not match <game-applovin-id>-<YYYYMMDD>-<metica_percentage>"
                )
            val datestamp = match.groupValues[1]
            if (!UtcTime.isRealDate(datestamp)) {
                return ExperimentIdParseResult(
                    0,
                    "$field datestamp \"$datestamp\" is not a real calendar date"
                )
            }
            // The pattern only lets through 0..100 with at most two decimals, so this is exact.
            val percentage = java.math.BigDecimal(match.groupValues[2])
            return ExperimentIdParseResult(percentage.multiply(ONE_HUNDRED).toInt(), null)
        }

        private fun tryPercentageToBasisPoints(number: JsonNumber): ExperimentIdParseResult {
            val percentage = number.tryGetDecimal()
                ?: return ExperimentIdParseResult(0, "$METICA_PERCENTAGE_FIELD ${number.raw} is out of range")
            if (percentage.signum() < 0 || percentage > ONE_HUNDRED) {
                return ExperimentIdParseResult(0, "$METICA_PERCENTAGE_FIELD ${number.raw} is not between 0 and 100")
            }
            val scaled = DotNetDecimal.multiply(percentage, ONE_HUNDRED)
            if (scaled == null || DotNetDecimal.hasFraction(scaled)) {
                return ExperimentIdParseResult(0, "$METICA_PERCENTAGE_FIELD ${number.raw} has more than two decimals")
            }
            return ExperimentIdParseResult(scaled.toInt(), null)
        }
    }
}
