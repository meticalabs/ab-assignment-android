package com.metica.abassignment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Port of the Unity package's Tests/Editor/ConfigTests.cs.
class ConfigTest {

    private fun config(experimentId: String, percentage: String): String =
        "{\"experiment_id\":\"$experimentId\",\"metica_percentage\":$percentage,\"enabled\":true}"

    // Unity: ConfigTests.AcceptsValidExperimentIds
    @Test
    fun `accepts valid experiment ids`() {
        val cases = listOf(
            Triple(GAME + "50", "50", 5000),
            Triple(GAME + "0", "0", 0),
            Triple(GAME + "100", "100", 10000),
            Triple(GAME + "12.5", "12.5", 1250),
            Triple(GAME + "0.05", "0.05", 5),
            Triple("com.studio.mygame-20261016-50", "50", 5000),
        )
        for ((experimentId, percentage, expectedBasisPoints) in cases) {
            val result = AssignmentConfig.tryParse(config(experimentId, percentage))
            val parsed = result.config
            assertNotNull(result.error, parsed)
            assertEquals(experimentId, parsed!!.experimentId)
            assertEquals(expectedBasisPoints, parsed.meticaPercentageBasisPoints)
            assertTrue(parsed.enabled)
        }
    }

    // Unity: ConfigTests.RejectsInvalidExperimentIds
    @Test
    fun `rejects invalid experiment ids`() {
        val cases = listOf(
            "Rejects upper-case game segment" to config("Com.studio.mygame-20261016-50", "50"),
            "Rejects '-' inside the game segment" to config("com-studio-20261016-50", "50"),
            "Rejects leading zero" to config(GAME + "050", "50"),
            "Rejects trailing decimal zero" to config(GAME + "50.0", "50"),
            "Rejects 12.50" to config(GAME + "12.50", "12.5"),
            "Rejects 100.5" to config(GAME + "100.5", "100"),
            "Rejects date 20261332" to config("studio_mygame-20261332-50", "50"),
            "Rejects date 20260230" to config("studio_mygame-20260230-50", "50"),
            "Rejects percentage segment != metica_percentage" to config(GAME + "50", "90"),
            "Rejects studio_game_yyyy_mm format" to config("studio_mygame_2026_10", "50"),
            "Rejects an id without date and percentage segments" to config("studio_game_2026_10", "50"),
            "Rejects empty id" to config("", "50"),
        )
        for ((name, json) in cases) {
            val result = AssignmentConfig.tryParse(json)
            assertNull(name, result.config)
            assertNotNull(name, result.error)
        }
    }

    // Unity: ConfigTests.RejectsGameSegmentLongerThan64Characters
    @Test
    fun `rejects game segment longer than 64 characters`() {
        val id = "a".repeat(65) + "-20261016-50"
        assertEquals(77, id.length)
        assertNull(AssignmentConfig.tryParse(config(id, "50")).config)
        val longest = "a".repeat(64) + "-20261016-0.05"
        assertEquals(78, longest.length)
        val result = AssignmentConfig.tryParse(config(longest, "0.05"))
        assertNotNull(result.error, result.config)
    }

    // Unity: ConfigTests.RejectsTrailingNewlineInId
    @Test
    fun `rejects trailing newline in id`() {
        assertNull(AssignmentConfig.tryParse(config(GAME + "50\\n", "50")).config)
    }

    // Unity: ConfigTests.AcceptsUnknownExtraFields
    @Test
    fun `accepts unknown extra fields`() {
        val json = "{\"experiment_id\":\"" + GAME + "50\",\"metica_percentage\":50,\"enabled\":false," +
            "\"future_field\":{\"nested\":[1,2,{\"x\":null}]},\"other\":\"x\"}"
        val result = AssignmentConfig.tryParse(json)
        assertNotNull(result.error, result.config)
        assertFalse(result.config!!.enabled)
    }

    // Unity: ConfigTests.BucketingExperimentIdDefaultsToTheExperimentId
    @Test
    fun `bucketing experiment id defaults to the experiment id`() {
        val result = AssignmentConfig.tryParse(config(GAME + "50", "50"))
        assertNotNull(result.error, result.config)
        assertEquals(GAME + "50", result.config!!.bucketingExperimentId)
    }

    // Unity: ConfigTests.AcceptsBucketingExperimentIdOfAnEarlierExperiment
    @Test
    fun `accepts bucketing experiment id of an earlier experiment`() {
        val json = "{\"experiment_id\":\"studio_mygame-20261020-90\",\"metica_percentage\":90,\"enabled\":true," +
            "\"bucketing_experiment_id\":\"" + GAME + "50\"}"
        val result = AssignmentConfig.tryParse(json)
        val parsed = result.config
        assertNotNull(result.error, parsed)
        assertEquals("studio_mygame-20261020-90", parsed!!.experimentId)
        assertEquals(GAME + "50", parsed.bucketingExperimentId)
        assertEquals(9000, parsed.meticaPercentageBasisPoints)
    }

    // Unity: ConfigTests.InvalidBucketingExperimentIdErrorNamesTheField
    @Test
    fun `invalid bucketing experiment id error names the field`() {
        val cases = listOf(
            "studio_mygame-20261016" to "bucketing_experiment_id \"studio_mygame-20261016\" does not match " +
                "<studio>_<game>-<YYYYMMDD>-<metica_percentage>",
            "studio_mygame-20261332-50" to "bucketing_experiment_id datestamp \"20261332\" is not a real calendar date",
        )
        for ((bucketingId, expectedError) in cases) {
            val json = "{\"experiment_id\":\"" + GAME + "90\",\"metica_percentage\":90,\"enabled\":true," +
                "\"bucketing_experiment_id\":\"" + bucketingId + "\"}"
            val result = AssignmentConfig.tryParse(json)
            assertNull(result.config)
            assertEquals(expectedError, result.error)
        }
    }

    // Unity: ConfigTests.RejectsInvalidValues
    @Test
    fun `rejects invalid values`() {
        val cases = listOf(
            "bucketing_experiment_id wrong type" to "{\"experiment_id\":\"" + GAME +
                "90\",\"metica_percentage\":90,\"enabled\":true,\"bucketing_experiment_id\":50}",
            "bucketing_experiment_id null" to "{\"experiment_id\":\"" + GAME +
                "90\",\"metica_percentage\":90,\"enabled\":true,\"bucketing_experiment_id\":null}",
            "bucketing_experiment_id empty" to "{\"experiment_id\":\"" + GAME +
                "90\",\"metica_percentage\":90,\"enabled\":true,\"bucketing_experiment_id\":\"\"}",
            "bucketing_experiment_id without percentage segment" to "{\"experiment_id\":\"" + GAME +
                "90\",\"metica_percentage\":90,\"enabled\":true," +
                "\"bucketing_experiment_id\":\"studio_mygame-20261016\"}",
            "Missing experiment_id" to "{\"metica_percentage\":50,\"enabled\":true}",
            "Missing metica_percentage" to "{\"experiment_id\":\"" + GAME + "50\",\"enabled\":true}",
            "Missing enabled" to "{\"experiment_id\":\"" + GAME + "50\",\"metica_percentage\":50}",
            "experiment_id wrong type" to "{\"experiment_id\":50,\"metica_percentage\":50,\"enabled\":true}",
            "metica_percentage wrong type" to
                "{\"experiment_id\":\"" + GAME + "50\",\"metica_percentage\":\"50\",\"enabled\":true}",
            "enabled wrong type" to "{\"experiment_id\":\"" + GAME + "50\",\"metica_percentage\":50,\"enabled\":\"true\"}",
            "enabled as number" to "{\"experiment_id\":\"" + GAME + "50\",\"metica_percentage\":50,\"enabled\":1}",
            "percentage above 100" to
                "{\"experiment_id\":\"" + GAME + "100\",\"metica_percentage\":100.5,\"enabled\":true}",
            "percentage below 0" to "{\"experiment_id\":\"" + GAME + "0\",\"metica_percentage\":-1,\"enabled\":true}",
            "percentage with three decimals" to
                "{\"experiment_id\":\"" + GAME + "12.5\",\"metica_percentage\":12.501,\"enabled\":true}",
            "Duplicate key" to "{\"experiment_id\":\"" + GAME + "50\",\"experiment_id\":\"" + GAME +
                "50\",\"metica_percentage\":50,\"enabled\":true}",
            "Not an object" to "[1,2]",
            "Truncated JSON" to "{\"experiment_id\":",
            "Trailing garbage" to
                "{\"experiment_id\":\"" + GAME + "50\",\"metica_percentage\":50,\"enabled\":true} x",
            "Empty value" to "",
        )
        for ((name, json) in cases) {
            val result = AssignmentConfig.tryParse(json)
            assertNull(name, result.config)
            assertNotNull(name, result.error)
        }
    }

    // Unity: ConfigTests.AcceptsEquivalentNumberForms
    @Test
    fun `accepts equivalent number forms`() {
        val a = AssignmentConfig.tryParse(config(GAME + "50", "50.00"))
        assertNotNull(a.error, a.config)
        assertEquals(5000, a.config!!.meticaPercentageBasisPoints)
        val b = AssignmentConfig.tryParse(config(GAME + "50", "5e1"))
        assertNotNull(b.error, b.config)
        assertEquals(5000, b.config!!.meticaPercentageBasisPoints)
    }

    // Mono keeps at most 50 digits and rounds half to even past 29 significant digits, so the tail of these values is
    // rounded away in Unity (recorded in the Unity editor, spec/ios-parity-fixture.json) and in iOS.
    @Test
    fun `percentage with more than 28 significant digits is rounded as on Mono`() {
        val cases = mapOf(
            "50.00000000000000000000000000050000000000000000000001" to 5000,
            "50.0000000000000000000000000005" to 5000,
            "50.000000000000000000000000000050000000000000000000000000000001" to 5000,
        )
        for ((percentage, basisPoints) in cases) {
            val result = AssignmentConfig.tryParse(config(GAME + "50", percentage))
            assertNotNull(percentage + ": " + result.error, result.config)
            assertEquals(percentage, basisPoints, result.config!!.meticaPercentageBasisPoints)
        }
        val tooPrecise = AssignmentConfig.tryParse(config(GAME + "50", "0.00500000000000000000000000000000000000000001"))
        assertEquals(
            "metica_percentage 0.00500000000000000000000000000000000000000001 has more than two decimals",
            tooPrecise.error
        )
    }

    // Unity: ConfigTests.PublicValidatorMatchesInternalRules
    @Test
    fun `public validator matches internal rules`() {
        val valid = ABAssignment.isValidConfig(config(GAME + "50", "50"))
        assertTrue(valid.error, valid.isValid)
        assertNull(valid.error)
        val invalid = ABAssignment.isValidConfig(config(GAME + "50", "90"))
        assertFalse(invalid.isValid)
        assertTrue(invalid.error!!.contains("does not equal"))
    }

    // Unity: ConfigTests.WholeDoublesKeepTheirTypeThroughJson
    @Test
    fun `whole doubles keep their type through json`() {
        assertEquals("50.0", Json.write(50.0))
        assertEquals("12.5", Json.write(12.5))
        val parsed = Json.tryParse(Json.write(50.0))
        assertTrue(parsed.error, parsed.success)
        val value = (parsed.value as JsonNumber).toLongOrDouble()
        assertTrue(value is Double)
        assertEquals(50.0, value)
    }

    // Unity: ConfigTests.JsonRoundTripKeepsEscapes
    @Test
    fun `json round trip keeps escapes`() {
        val text = Json.write(
            linkedMapOf<String, Any?>("s" to "a\"b\\c\n\u0001é", "b" to true, "l" to 42L, "d" to 12.5)
        )
        val parsed = Json.tryParse(text)
        assertTrue(parsed.error, parsed.success)
        @Suppress("UNCHECKED_CAST")
        val fields = parsed.value as Map<String, Any?>
        assertEquals("a\"b\\c\n\u0001é", fields["s"])
        assertEquals(true, fields["b"])
        assertEquals(42L, (fields["l"] as JsonNumber).toLongOrDouble())
        assertEquals(12.5, (fields["d"] as JsonNumber).toLongOrDouble())
    }

    // Values where Mono's double.Parse gives a different double than the JVM parser. The expected values come from
    // Unity 816b846 run on the Unity editor's Mono. Stored numbers are read with Mono's parser, and ToString("R")
    // checks its 15-digit text with that parser.
    @Test
    fun `doubles are read and written as Mono does`() {
        val monoBitsByLiteral = listOf(
            "5654750759e-300" to 264646980806064968L,
            "-7.05E-253" to -8388890210974063231L,
            "7147407950385044.500338808" to 4844013407746297748L,
        )
        for ((literal, bits) in monoBitsByLiteral) {
            val value = JsonNumber(literal).toLongOrDouble() as Double
            assertEquals(literal, bits, java.lang.Double.doubleToRawLongBits(value))
        }
        val monoTextByBits = listOf(
            -4601486721417831523L to "-10.117590999999999",
            4527410730737700473L to "4.9099999999999996E-06",
        )
        for ((bits, text) in monoTextByBits) {
            assertEquals(text, DotNetDouble.roundTripText(java.lang.Double.longBitsToDouble(bits)))
        }
    }

    private companion object {
        const val GAME = "studio_mygame-20261016-"
    }
}
