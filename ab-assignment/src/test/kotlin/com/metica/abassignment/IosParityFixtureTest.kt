package com.metica.abassignment

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Replays the pure-function sections and the request bodies of the iOS parity fixture (spec/ios-parity-fixture.json,
 * a copy of ab-assignment-ios Tests/ABAssignmentKitTests/Fixtures/parity-fixture.json). The fixture was recorded by
 * running the Unity package in the Unity editor, so it checks the port against Unity on Mono, including inputs the
 * golden vectors do not cover. Every mismatch is collected and reported at once.
 */
internal class IosParityFixtureTest {
    private var previousHandler: ((LogLevel, String) -> Unit)? = null
    private val mismatches = ArrayList<String>()

    @Before
    fun setUp() {
        previousHandler = AssignmentLog.handler
        AssignmentLog.handler = { _, _ -> }
    }

    @After
    fun tearDown() {
        AssignmentLog.handler = previousHandler!!
    }

    @Test
    fun `fixture comes from the same Unity commit as the golden vectors`() {
        val source = GoldenVectorTest.vectors("bucketing.json").str("source")!!
        val commit = source.removePrefix("ab-assignment-unity ").substringBefore(' ')
        val fixtureCommit = fixture().str("unity_package_commit")!!
        assertTrue(
            "fixture $fixtureCommit, golden vectors $commit",
            commit.length >= 7 && fixtureCommit.startsWith(commit),
        )
    }

    @Test
    fun `pure functions match the fixture`() {
        val fx = fixture()

        for ((i, c) in fx.list("bucketing").withIndex()) {
            check("bucketing", i, c.int("bucket"), Bucketing.bucket(c.str("experiment_id")!!, c.str("user_id")!!))
        }
        for ((i, c) in fx.list("group_for").withIndex()) {
            val group = Bucketing.groupFor(c.int("bucket"), c.int("basis_points"))
            check("group_for", i, c.str("group"), Labels.forGroup(group))
        }
        for ((i, c) in fx.list("config").withIndex()) {
            val result = AssignmentConfig.tryParse(c.str("raw"))
            val config = result.config
            check("config.valid", i, c["valid"], config != null)
            if (config != null) {
                check("config.experiment_id", i, c.str("experiment_id"), config.experimentId)
                val bucketingId = config.bucketingExperimentId
                check("config.bucketing_experiment_id", i, c.str("bucketing_experiment_id"), bucketingId)
                val basisPoints = config.meticaPercentageBasisPoints
                check("config.basis_points", i, c.int("metica_percentage_basis_points"), basisPoints)
                check("config.enabled", i, c["enabled"], config.enabled)
            } else {
                check("config.error", i, c.str("error"), result.error)
            }
            check("config.isValidConfig", i, c["valid"], ABAssignment.isValidConfig(c.str("raw")).isValid)
        }
        for ((i, c) in fx.list("custom_ids_encoding").withIndex()) {
            val ids = LinkedHashMap<String, String>()
            for (pair in c["pairs"] as List<*>) {
                val p = pair as List<*>
                ids[p[0] as String] = p[1] as String
            }
            val omitted = ArrayList<String>()
            check("custom_ids_encoding.encoded", i, c.str("encoded"), AssignmentEngine.encodeCustomIds(ids, omitted))
            check("custom_ids_encoding.omitted", i, c["omitted_sources"], omitted)
        }
        for ((i, c) in fx.list("query_encoding").withIndex()) {
            check("query_encoding", i, c.str("encoded"), MeticaIngestEventSender.encode(c.str("input")))
        }
        for ((i, c) in fx.list("cap").withIndex()) {
            val output = EventValidation.cap(c.str("input"))!!
            val units = (c["output_utf16"] as List<*>).map { ((it as JsonNumber).toLongOrDouble() as Long).toInt() }
            if (c.str("output") != null) {
                check("cap", i, units, output.map { it.code })
            } else {
                // Unity's output ends in a lone surrogate, which the fixture keeps only as UTF-16 units; the input
                // was recorded without it, so only the length can be compared.
                check("cap.length", i, units.size, output.length)
            }
        }
        for ((i, c) in fx.list("event_type").withIndex()) {
            val result = EventValidation.tryValidate(c.str("name"), LinkedHashMap<String, Any?>(), 0)
            check("event_type.valid", i, c["valid"], result.isValid)
            check("event_type.error", i, c.str("error"), result.error)
        }
        for ((i, c) in fx.list("custom_domain").withIndex()) {
            val raw = c.str("raw")
            val actual = try {
                if (c.str("function") == "normalize") {
                    CustomDomainValidator.normalize(raw!!)
                } else {
                    CustomDomainValidator.resolveBaseUrl(raw, c.str("default_base_url")!!)
                }
            } catch (e: IllegalArgumentException) {
                "error: " + e.message
            }
            check("custom_domain", i, c.str("result") ?: ("error: " + c.str("error")), actual)
        }
        for ((i, c) in fx.list("backoff").withIndex()) {
            val jitter = (c["jitter"] as JsonNumber).raw.toDouble()
            check("backoff", i, c.long("ms"), MeticaIngestEventSender.backoffMs(c.int("failed_sends"), jitter))
        }
        for ((i, c) in fx.list("permanent_failure").withIndex()) {
            check("permanent_failure", i, c["permanent"], MeticaIngestEventSender.isPermanentFailure(c.long("status")))
        }
        for ((i, c) in fx.list("json_roundtrip").withIndex()) {
            val parsed = Json.tryParse(c.str("text"))
            check("json_roundtrip.ok", i, c["ok"], parsed.success)
            if (parsed.success) {
                check("json_roundtrip.written", i, c.str("written"), Json.write(parsed.value))
            } else {
                check("json_roundtrip.error", i, c.str("error"), parsed.error)
            }
        }
        assertTrue(mismatches.size.toString() + " mismatches:\n" + mismatches.joinToString("\n"), mismatches.isEmpty())
    }

    @Test
    fun `request bodies match the fixture`() {
        for ((i, c) in fixture().list("request_body").withIndex()) {
            val payload = LinkedHashMap<String, Any?>()
            for (field in c["fields"] as List<*>) {
                val f = field as Map<*, *>
                val value = f["value"]
                payload[f["key"] as String] = when (f["type"]) {
                    "string" -> value as String
                    "bool" -> value as Boolean
                    "long" -> (value as String).toLong()
                    "double" -> (value as String).toDouble()
                    "null" -> null
                    else -> throw IllegalArgumentException("unknown field type ${f["type"]}")
                }
            }
            val event = QueuedEvent(c.str("name")!!, payload)
            event.eventId = c.str("event_id")!!
            event.eventTimeMs = c.long("event_time_ms")
            event.userId = c.str("user_id")!!
            event.appVersion = c.str("app_version")
            val appId = c.str("app_id")!!
            val platform = c.str("platform")
            val consent = c.str("consent_status")!!
            val body = MeticaIngestEventSender.buildBody(listOf(event), appId, platform, consent)
            check("request_body.body", i, c.str("body"), body)

            val store = FakeStore()
            EventQueue(store).enqueue(event)
            check("request_body.stored_queue", i, c.str("stored_queue"), store.values[EventQueue.STORE_KEY])
            val reloaded = EventQueue(store)
            reloaded.load { throw AssertionError("the stored event has its identity") }
            val afterQueue = MeticaIngestEventSender.buildBody(reloaded.peekBatch(10), appId, platform, consent)
            check("request_body.body_after_queue", i, c.str("body_after_queue"), afterQueue)
        }
        assertTrue(mismatches.size.toString() + " mismatches:\n" + mismatches.joinToString("\n"), mismatches.isEmpty())
    }

    private fun check(section: String, index: Int, expected: Any?, actual: Any?) {
        if (expected != actual) {
            mismatches.add("$section[$index]: expected <$expected> got <$actual>")
        }
    }

    private companion object {
        @Suppress("UNCHECKED_CAST")
        fun fixture(): Map<String, Any?> {
            val stream = IosParityFixtureTest::class.java.classLoader!!.getResourceAsStream("ios-parity-fixture.json")
            assertNotNull("ios-parity-fixture.json on the test classpath", stream)
            val text = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = Json.tryParse(text)
            assertTrue(parsed.error, parsed.success)
            return parsed.value as Map<String, Any?>
        }
    }
}
