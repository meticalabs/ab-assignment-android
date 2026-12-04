package com.metica.abassignment

import org.junit.Assert.assertEquals
import java.time.Instant

/**
 * Runs one scenario of spec/golden-vectors/scenarios.json against the Kotlin engine with the same fakes as the
 * generator, and compares everything observable after the same placeholder replacement (spec/README.md).
 */
internal class ScenarioRunner(private val appId: String, private val apiKey: String) {
    private val store = FakeStore()
    private val clock = FakeClock(AssignmentTestBase.START)
    private val transport = FakeTransport()
    private val events = ArrayList<Pair<String, String>>()
    private val results = ArrayList<Pair<Int, String>>()
    private val logs = ArrayList<Pair<String, String>>()
    private var platform: String? = "android"
    private var appVersion: String? = "1.0.36"
    private var experimentCounter = 0

    private val listener = EventLoggedListener { name, payload -> events.add(name to IngestJson.write(payload)) }

    fun run(scenario: Map<String, Any?>) {
        val name = scenario.str("name")!!
        AssignmentLog.handler = { level, message ->
            if (level == LogLevel.ERROR) {
                logs.add("error" to message)
            } else if (level == LogLevel.WARNING) {
                logs.add("warning" to message)
            }
        }
        val steps = scenario.list("steps")
        for ((index, step) in steps.withIndex()) {
            runStep(index, step)
        }
        AssignmentLog.handler = { _, _ -> }

        val placeholders = Placeholders(scenario.str("user_id")!!)
        val actualEvents = events.map { (event, payload) -> event to placeholders.replace(payload) }
        val actualRequests = transport.requests.map {
            Triple(placeholders.replace(it.url), it.apiKey, placeholders.replace(it.body))
        }
        val actualResults = results.map { (step, value) -> step to placeholders.replace(value) }
        val actualLogs = logs.map { (level, message) -> level to placeholders.replace(message) }
        val actualStore = store.values.keys.sorted().associateWith { placeholders.replace(store.values[it]!!) }

        val expected = scenario.obj("expected")
        assertEquals(
            "$name: events",
            expected.list("events").map { it.str("name") to it.str("payload") },
            actualEvents
        )
        assertEquals(
            "$name: requests",
            expected.list("requests").map { Triple(it.str("url"), it.str("api_key"), it.str("body")) },
            actualRequests
        )
        assertEquals(
            "$name: results",
            expected.list("results").map { it.int("step") to it.str("value") },
            actualResults
        )
        assertEquals(
            "$name: logs",
            expected.list("logs").map { it.str("level") to it.str("message") },
            actualLogs
        )
        val expectedStore = expected.obj("store")
        assertEquals("$name: store keys", expectedStore.keys.toList(), actualStore.keys.toList())
        for ((key, value) in expectedStore) {
            assertEquals("$name: store $key", value, actualStore[key])
        }
    }

    private fun newProcess(initialize: Boolean, listen: Boolean) {
        ABAssignment.resetForTests(store, clock, transport, platform, appVersion)
        if (listen) {
            ABAssignment.addEventLoggedListener(listener)
        }
        if (initialize) {
            ABAssignment.initialize(AssignmentTestBase.NO_CONTEXT, ABAssignmentOptions(appId, apiKey))
        }
    }

    private fun runStep(index: Int, step: Map<String, Any?>) {
        when (val op = step.str("op")) {
            "seed_store" -> store.values[step.str("key")!!] = step.str("value")!!
            "new_process" -> {
                platform = step.str("platform")
                appVersion = step.str("app_version")
                newProcess(step["initialize"] as Boolean, step["listen"] as Boolean)
            }
            "new_processes" -> {
                for (i in 0 until step.int("count")) {
                    newProcess(initialize = true, listen = true)
                    ABAssignment.current
                }
            }
            "initialize" -> {
                val result = LinkedHashMap<String, Any?>()
                try {
                    ABAssignment.initialize(
                        AssignmentTestBase.NO_CONTEXT,
                        ABAssignmentOptions(step.str("app_id"), step.str("api_key"), step.str("custom_domain"))
                    )
                    result["threw"] = false
                } catch (e: IllegalArgumentException) {
                    result["threw"] = true
                    result["message"] = e.message
                }
                record(index, result)
            }
            "user_id" -> record(index, ABAssignment.userId)
            "current" -> record(index, describe(ABAssignment.current))
            "try_get_current" -> record(index, describe(ABAssignment.tryGetCurrent()))
            "tag_placement" -> record(index, ABAssignment.tagPlacement(step.str("placement")))
            "report_remote_config" -> ABAssignment.reportRemoteConfig(
                remoteStatus(step.str("status")!!), step.str("value"), step.str("error")
            )
            "report_ads_init" -> ABAssignment.reportAdsInit(
                stage(step.str("stage")!!), step.str("error"), step.str("metica_internal_group"),
                step["forced_holdout"] as Boolean?
            )
            "set_consent_status" -> ABAssignment.setConsentStatus(consent(step.str("status")!!))
            "add_custom_user_id" -> ABAssignment.addCustomUserId(step.str("source"), step.str("id"))
            "add_custom_users" -> {
                for (i in 0 until step.int("count")) {
                    ABAssignment.addCustomUserId("login", "id-$i")
                }
            }
            "report_custom_id" -> ABAssignment.reportCustomId(step.str("custom_id"), step.str("source"))
            "set_assignment_mode" -> {
                var mode = AssignmentMode.AUTOMATIC
                if (step.str("mode") == "client_managed") {
                    mode = AssignmentMode.CLIENT_MANAGED
                }
                ABAssignment.setAssignmentMode(mode)
            }
            "report_client_assignment" -> ABAssignment.reportClientAssignment(
                group(step.str("group")!!), step.str("provider_user_id"), step.str("experiment_id")
            )
            "set_debug_override" -> {
                val g = step.str("group")
                var group: Group? = null
                if (g != null) {
                    group = group(g)
                }
                ABAssignment.setDebugOverride(group)
            }
            "experiments" -> {
                for (i in 0 until step.int("count")) {
                    experimentCounter++
                    val id = "studio_mygame-202611" + String.format(java.util.Locale.ROOT, "%02d", experimentCounter) + "-50"
                    newProcess(initialize = true, listen = true)
                    ABAssignment.reportRemoteConfig(
                        RemoteConfigStatus.SUCCESS, AssignmentTestBase.config(id, "50", true), null
                    )
                    ABAssignment.current
                }
            }
            "advance_ms" -> clock.advance(step.long("ms"))
            "set_utc" -> {
                val target = Instant.parse(step.str("utc")).toEpochMilli()
                clock.elapsedMilliseconds += target - clock.utcNowMs
                clock.utcNowMs = target
            }
            "tick" -> ABAssignment.tick()
            "resume" -> ABAssignment.onApplicationResumed()
            "pause" -> ABAssignment.onApplicationPaused()
            "flush" -> ABAssignment.flushEvents()
            "transport_auto_status" -> transport.autoStatus = (step["status"] as JsonNumber?)?.raw?.toLong()
            "answer" -> transport.last.answer(step.long("status"))
            "fail" -> transport.last.fail(step["timed_out"] == true)
            "clear_requests" -> transport.requests.clear()
            "add_listener" -> ABAssignment.addEventLoggedListener(listener)
            "remove_listener" -> ABAssignment.removeEventLoggedListener(listener)
            else -> throw IllegalArgumentException("unknown op $op")
        }
    }

    private fun record(index: Int, value: Any?) {
        results.add(index to IngestJson.write(value))
    }

    private fun describe(r: AssignmentResult?): Map<String, Any?>? {
        if (r == null) {
            return null
        }
        val d = LinkedHashMap<String, Any?>()
        d["group"] = Labels.forGroup(r.group)
        d["label"] = r.label
        d["run_metica"] = r.runMetica
        d["enabled"] = r.enabled
        d["experiment_id"] = r.experimentId
        d["metica_percentage_bp"] = r.meticaPercentageBasisPoints
        d["bucket"] = r.bucket
        d["user_id"] = r.userId
        d["session_id"] = r.sessionId
        d["config_source"] = r.configSource
        d["is_new_assignment"] = r.isNewAssignment
        return d
    }

    private fun remoteStatus(s: String): RemoteConfigStatus = when (s) {
        "success" -> RemoteConfigStatus.SUCCESS
        "fetch_failed" -> RemoteConfigStatus.FETCH_FAILED
        "activation_failed" -> RemoteConfigStatus.ACTIVATION_FAILED
        else -> throw IllegalArgumentException(s)
    }

    private fun stage(s: String): AdsInitStage = when (s) {
        "started" -> AdsInitStage.STARTED
        "succeeded" -> AdsInitStage.SUCCEEDED
        "failed" -> AdsInitStage.FAILED
        "skipped_low_memory" -> AdsInitStage.SKIPPED_LOW_MEMORY
        else -> throw IllegalArgumentException(s)
    }

    private fun consent(s: String): ConsentStatus = when (s) {
        "unknown" -> ConsentStatus.UNKNOWN
        "granted" -> ConsentStatus.GRANTED
        "denied" -> ConsentStatus.DENIED
        else -> throw IllegalArgumentException(s)
    }

    private fun group(s: String): Group = when (s) {
        "unassigned" -> Group.UNASSIGNED
        "metica" -> Group.METICA
        "baseline" -> Group.BASELINE
        else -> throw IllegalArgumentException(s)
    }

    /** The generator's placeholder rule; see spec/README.md. One instance per scenario, used in output order. */
    private class Placeholders(private val userId: String) {
        private val map = HashMap<String, String>()
        private var uuids = 0
        private var hexes = 0

        fun replace(s: String): String = PATTERN.replace(s) { m -> placeholderFor(m.value) }

        private fun placeholderFor(value: String): String {
            if (value == userId) {
                return value
            }
            val existing = map[value]
            if (existing != null) {
                return existing
            }
            val created: String
            if (value.length == 36) {
                uuids++
                created = "{uuid:$uuids}"
            } else {
                hexes++
                created = "{hex:$hexes}"
            }
            map[value] = created
            return created
        }

        companion object {
            private val PATTERN = Regex(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])"
            )
        }
    }
}
