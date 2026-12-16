package com.metica.abassignment

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Checks the port against the golden vectors in spec/golden-vectors, which spec/generate.sh makes by running the Unity
 * package's C# code on the Mono of the Unity editor (see spec/GENERATING.md). The iOS port's fixture, recorded in the
 * Unity editor, is replayed by IosParityFixtureTest.
 */
internal class GoldenVectorTest {
    private var previousHandler: ((LogLevel, String) -> Unit)? = null

    @Before
    fun setUp() {
        previousHandler = AssignmentLog.handler
    }

    @After
    fun tearDown() {
        AssignmentLog.handler = previousHandler!!
        ABAssignment.resetForTests(FakeStore(), FakeClock(AssignmentTestBase.START), FakeTransport(), "android", "1.0.36")
    }

    @Test
    fun `bucketing vectors`() {
        val cases = vectors("bucketing.json").list("cases")
        assertTrue(cases.size >= 50)
        for (c in cases) {
            val experimentId = c.str("experiment_id")!!
            val userId = c.str("user_id")!!
            val bucket = Bucketing.bucket(experimentId, userId)
            assertEquals("$experimentId / $userId", c.int("bucket"), bucket)
            val group = Bucketing.groupFor(bucket, c.int("metica_percentage_bp"))
            assertEquals("$experimentId / $userId", c.str("group"), Labels.forGroup(group))
        }
    }

    @Test
    fun `config vectors`() {
        for (c in vectors("config.json").list("cases")) {
            val value = c.str("value")
            val result = AssignmentConfig.tryParse(value)
            val config = result.config
            if (c["valid"] == true) {
                assertNotNull("$value: ${result.error}", config)
                assertEquals(value, c.str("experiment_id"), config!!.experimentId)
                assertEquals(value, c.str("bucketing_experiment_id"), config.bucketingExperimentId)
                assertEquals(value, c.int("metica_percentage_bp"), config.meticaPercentageBasisPoints)
                assertEquals(value, c["enabled"], config.enabled)
                assertTrue(ABAssignment.isValidConfig(value).isValid)
            } else {
                assertEquals(value, c.str("error"), result.error)
                assertEquals(value, c.str("error"), ABAssignment.isValidConfig(value).error)
            }
        }
    }

    @Test
    fun `custom domain vectors`() {
        val file = vectors("custom-domain.json")
        for (c in file.list("cases")) {
            val input = c.str("input")!!
            assertEquals("'$input'", c.str("base_url") ?: ("error: " + c.str("error")), normalizeOrError(input))
        }
        for (c in file.list("resolve")) {
            val input = c.str("input")
            val actual = try {
                CustomDomainValidator.resolveBaseUrl(input, MeticaIngestEventSender.PRODUCTION_BASE_URL)
            } catch (e: IllegalArgumentException) {
                "error: " + e.message
            }
            assertEquals("'$input'", c.str("base_url") ?: ("error: " + c.str("error")), actual)
        }
    }

    @Test
    fun `event validation vectors`() {
        val file = vectors("event-validation.json")
        for (c in file.list("validate")) {
            val payload = c["payload"]?.let { typedPayload(it as List<*>) }
            val result = EventValidation.tryValidate(c.str("event_type"), payload, c.int("reserved_keys"))
            assertEquals("${c.str("event_type")} $payload", c["valid"], result.isValid)
            val expected = c.str("error")
            if (expected != null) {
                // The type name after "has unsupported type" is the platform's own (.NET: Dictionary`2, Kotlin:
                // LinkedHashMap).
                val marker = " has unsupported type "
                if (expected.contains(marker)) {
                    assertEquals(expected.substringBefore(marker), result.error!!.substringBefore(marker))
                } else {
                    assertEquals(expected, result.error)
                }
            }
        }
        for (c in file.list("cap")) {
            assertEquals(c.str("output"), EventValidation.cap(c.str("input")))
        }
    }

    @Test
    fun `json vectors`() {
        val file = vectors("json.json")
        for (c in file.list("parse")) {
            val text = c.str("text")
            val parsed = Json.tryParse(text)
            assertEquals("'$text'", c["valid"], parsed.success)
            if (parsed.success) {
                assertEquals("'$text'", c.str("write"), Json.write(parsed.value))
            } else {
                assertEquals("'$text'", c.str("error"), parsed.error)
            }
        }
        for (c in file.list("doubles")) {
            val value = DotNetDouble.parse(c.str("input")!!)!!
            assertEquals(c.str("input"), c.str("json_write"), Json.write(value))
            assertEquals(c.str("input"), c.str("newtonsoft"), IngestJson.write(value))
        }
        for (c in file.list("strings")) {
            assertEquals(c.str("json_write"), Json.write(c.str("input")))
            assertEquals(c.str("newtonsoft"), IngestJson.write(c.str("input")))
        }
        for (c in file.list("numbers")) {
            val value = JsonNumber(c.str("raw")!!).toLongOrDouble()
            if (c.str("type") == "long") {
                assertEquals(c.str("raw"), c.str("value")!!.toLong(), value)
            } else if (c.str("type") == "out_of_range") {
                assertNull(c.str("raw"), value)
            } else {
                assertTrue(c.str("raw"), value is Double)
                assertEquals(c.str("raw"), c.str("value"), DotNetDouble.roundTripText(value as Double))
            }
        }
    }

    @Test
    fun `payload vectors`() {
        val file = vectors("payloads.json")
        for (c in file.list("bodies")) {
            val events = c.list("events").map { e ->
                val q = QueuedEvent(e.str("name")!!, typedPayload(e["payload"] as List<*>))
                q.eventId = e.str("event_id")!!
                q.eventTimeMs = e.long("event_time_ms")
                q.userId = e.str("user_id")!!
                q.appVersion = e.str("app_version")
                q
            }
            val body = MeticaIngestEventSender.buildBody(events, c.str("app_id")!!, c.str("platform"), c.str("consent_status")!!)
            assertEquals(c.str("name"), c.str("body"), body)
        }
        for (c in file.list("encode")) {
            assertEquals("'${c.str("input")}'", c.str("output"), MeticaIngestEventSender.encode(c.str("input")))
        }
        for (c in file.list("custom_user_ids")) {
            val ids = LinkedHashMap<String, String>()
            for (pair in c["pairs"] as List<*>) {
                val p = pair as List<*>
                ids[p[0] as String] = p[1] as String
            }
            assertEquals(c.str("output"), AssignmentEngine.encodeCustomIds(ids, ArrayList()))
        }
        for (c in file.list("backoff")) {
            val jitter = (c["jitter"] as JsonNumber).raw.toDouble()
            assertEquals(c.long("delay_ms"), MeticaIngestEventSender.backoffMs(c.int("failed_sends"), jitter))
        }
        for (c in file.list("permanent_failure")) {
            assertEquals(c["permanent"], MeticaIngestEventSender.isPermanentFailure(c.long("status")))
        }
    }

    @Test
    fun `scenario vectors`() {
        val file = vectors("scenarios.json")
        val scenarios = file.list("scenarios")
        assertFalse(scenarios.isEmpty())
        for (scenario in scenarios) {
            ScenarioRunner(file.str("app_id")!!, file.str("api_key")!!).run(scenario)
        }
    }

    private fun normalizeOrError(input: String): String = try {
        CustomDomainValidator.normalize(input)
    } catch (e: IllegalArgumentException) {
        "error: " + e.message
    }

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun vectors(name: String): Map<String, Any?> {
            val stream = GoldenVectorTest::class.java.classLoader!!.getResourceAsStream("golden-vectors/$name")
            assertNotNull("golden-vectors/$name on the test classpath", stream)
            val text = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = Json.tryParse(text)
            assertTrue(parsed.error, parsed.success)
            return parsed.value as Map<String, Any?>
        }

        /** [key, type, value] entries as in the vector files: s, b, i, l, d (text), n, o, a. */
        fun typedPayload(entries: List<*>): MutableMap<String, Any?> {
            val payload = LinkedHashMap<String, Any?>()
            for (entry in entries) {
                val e = entry as List<*>
                val key = e[0] as String
                payload[key] = when (e[1] as String) {
                    "s" -> e[2] as String
                    "b" -> e[2] as Boolean
                    "i" -> ((e[2] as JsonNumber).toLongOrDouble() as Long).toInt()
                    "l" -> (e[2] as JsonNumber).toLongOrDouble() as Long
                    "d" -> (e[2] as String).toDouble()
                    "n" -> null
                    "o" -> LinkedHashMap<String, Any?>()
                    "a" -> ArrayList<Any?>()
                    else -> throw IllegalArgumentException(e[1] as String)
                }
            }
            return payload
        }
    }
}

@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.list(key: String): List<Map<String, Any?>> = this[key] as List<Map<String, Any?>>

internal fun Map<String, Any?>.int(key: String): Int = long(key).toInt()
