package com.metica.abassignment

import org.junit.After
import org.junit.Before

// Port of the Unity package's Tests/Editor/TestSupport.cs.

internal class FakeStore : KeyValueStore {
    val values = HashMap<String, String>()
    private val ownerThread: Thread = Thread.currentThread()

    @Volatile
    var accessedFromOtherThread = false

    /** Reading this key throws, to simulate a storage failure. */
    var throwOnKey: String? = null

    /** Writing this key throws, to simulate a failed save. */
    var throwOnWriteKey: String? = null

    override fun getString(key: String): String? {
        checkThread()
        if (key == throwOnKey) {
            throw IllegalStateException("storage failure")
        }
        return values[key]
    }

    override fun setString(key: String, value: String) {
        checkThread()
        if (key == throwOnWriteKey) {
            throw IllegalStateException("storage failure")
        }
        values[key] = value
    }

    override fun deleteKey(key: String) {
        checkThread()
        values.remove(key)
    }

    override fun save(): Boolean {
        checkThread()
        return true
    }

    private fun checkThread() {
        if (Thread.currentThread() !== ownerThread) {
            accessedFromOtherThread = true
        }
    }
}

internal class FakeClock(override var utcNowMs: Long) : Clock {
    override var elapsedMilliseconds: Long = 0

    fun advance(ms: Long) {
        utcNowMs += ms
        elapsedMilliseconds += ms
    }
}

internal class SentEvent(val name: String, val payload: Map<String, Any?>)

/** An event listener that records every event. */
internal class FakeListener : EventLoggedListener {
    val sent = ArrayList<SentEvent>()

    override fun onEventLogged(eventName: String, payload: Map<String, Any?>) {
        sent.add(SentEvent(eventName, LinkedHashMap(payload)))
    }

    fun named(eventName: String): List<SentEvent> = sent.filter { it.name == eventName }
}

internal class FakeRequest(
    val url: String,
    val apiKey: String,
    val body: String,
    private val complete: (IngestResponse) -> Unit,
) {
    /** The events in the body, parsed with document order kept. */
    @Suppress("UNCHECKED_CAST")
    val events: List<Map<String, Any?>>
        get() = (Json.tryParse(body).value as Map<String, Any?>)["events"] as List<Map<String, Any?>>

    fun answer(status: Long) {
        complete(IngestResponse(status = status))
    }

    fun fail(timedOut: Boolean = false) {
        complete(IngestResponse(error = "network down", timedOut = timedOut))
    }
}

/**
 * Records every POST. With [autoStatus] set, answers at once with that status; with null, the request stays pending
 * until the test answers it.
 */
internal class FakeTransport : IngestTransport {
    val requests = ArrayList<FakeRequest>()
    var autoStatus: Long? = 202

    override fun post(url: String, apiKey: String, body: String, onComplete: (IngestResponse) -> Unit) {
        val request = FakeRequest(url, apiKey, body, onComplete)
        requests.add(request)
        val status = autoStatus
        if (status != null) {
            request.answer(status)
        }
    }

    val last: FakeRequest
        get() = requests[requests.size - 1]

    /** Every event sent in any request, in order. */
    fun allEvents(): List<Map<String, Any?>> = requests.flatMap { it.events }
}

/** Reads a field of a parsed JSON object. */
@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.obj(key: String): Map<String, Any?> = this[key] as Map<String, Any?>

/** A parsed JSON number as Long. */
internal fun Map<String, Any?>.long(key: String): Long = (this[key] as JsonNumber).toLongOrDouble() as Long

internal fun Map<String, Any?>.str(key: String): String? = this[key] as String?

/**
 * Base fixture: fake storage, clock, listener, transport and captured logs. Each startSession call is a new cold start
 * over the same storage; the first read of current decides the group.
 */
internal abstract class AssignmentTestBase {
    protected lateinit var store: FakeStore
    protected lateinit var clock: FakeClock
    protected lateinit var sink: FakeListener
    protected lateinit var transport: FakeTransport
    protected var platform: String? = ANDROID
    protected var appVersion: String? = VERSION
    protected lateinit var errors: MutableList<String>
    protected lateinit var warnings: MutableList<String>
    protected lateinit var infos: MutableList<String>
    private var previousHandler: ((LogLevel, String) -> Unit)? = null

    @Before
    fun setUpBase() {
        store = FakeStore()
        clock = FakeClock(START)
        sink = FakeListener()
        transport = FakeTransport()
        platform = ANDROID
        appVersion = VERSION
        errors = ArrayList()
        warnings = ArrayList()
        infos = ArrayList()
        previousHandler = AssignmentLog.handler
        val errorList = errors
        val warningList = warnings
        val infoList = infos
        AssignmentLog.handler = { level, message ->
            synchronized(errorList) {
                if (level == LogLevel.ERROR) {
                    errorList.add(message)
                } else if (level == LogLevel.WARNING) {
                    warningList.add(message)
                } else {
                    infoList.add(message)
                }
            }
        }
    }

    @After
    fun tearDownBase() {
        AssignmentLog.handler = previousHandler!!
        ABAssignment.resetForTests(FakeStore(), FakeClock(START), FakeTransport(), ANDROID, VERSION)
    }

    /** A new process over the same storage, not initialized and without the listener. */
    protected fun newBareProcess() {
        ABAssignment.resetForTests(store, clock, transport, platform, appVersion)
    }

    /**
     * A new process over the same storage, initialized for production with the listener added. Nothing is decided
     * yet.
     */
    protected fun newProcess() {
        newBareProcess()
        ABAssignment.addEventLoggedListener(sink)
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY))
    }

    /**
     * A new cold start: new process, optionally a valid Firebase value reported before the group is needed, then the
     * first read of current decides the group.
     */
    protected fun startSession(remoteBeforeNeed: String? = null): AssignmentResult {
        newProcess()
        if (remoteBeforeNeed != null) {
            ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, remoteBeforeNeed, null)
        }
        return ABAssignment.current!!
    }

    /** Writes a remote value to the cache, as if a previous session had received it. */
    protected fun cacheConfig(json: String) {
        store.values[AssignmentEngine.CONFIG_KEY] = Json.write(
            linkedMapOf<String, Any?>("value" to json, "received_at_utc" to "2026-10-15T00:00:00Z")
        )
    }

    /** A cold start assigned from a cached value; emits only the upliftAssignment event. */
    protected fun startSessionCached(json: String): AssignmentResult {
        cacheConfig(json)
        return startSession()
    }

    protected fun setUserId(userId: String) {
        store.values[AssignmentEngine.USER_ID_KEY] = userId
    }

    protected fun assignments(): List<SentEvent> = sink.named(AssignmentEngine.ASSIGNMENT_EVENT)

    protected fun configFetches(): List<SentEvent> = sink.named(AssignmentEngine.CONFIG_FETCH_EVENT)

    protected fun adsInits(): List<SentEvent> = sink.named(AssignmentEngine.ADS_INIT_EVENT)

    companion object {
        const val EXPERIMENT_A = "studio_mygame-20261016-50"
        const val EXPERIMENT_B = "studio_mygame-20261020-90"

        /** 2026-10-16T10:00:00Z. */
        const val START = 1792144800000L

        const val MINUTE = 60_000L
        const val HOUR = 3_600_000L
        const val DAY = 86_400_000L

        const val APP_ID = "testApp"
        const val API_KEY = "test-api-key"

        const val ANDROID = "android"
        const val VERSION = "1.0.36"

        /** The tests' engine needs no Context; initialize only records it. */
        val NO_CONTEXT: android.content.Context = io.mockk.mockk(relaxed = true)

        fun config(experimentId: String, percentage: String, enabled: Boolean): String {
            var enabledText = "false"
            if (enabled) {
                enabledText = "true"
            }
            return "{\"experiment_id\":\"$experimentId\",\"metica_percentage\":$percentage,\"enabled\":$enabledText}"
        }

        fun rampConfig(
            experimentId: String,
            percentage: String,
            bucketingExperimentId: String,
            enabled: Boolean = true,
        ): String {
            var enabledText = "false"
            if (enabled) {
                enabledText = "true"
            }
            return "{\"experiment_id\":\"$experimentId\",\"metica_percentage\":$percentage,\"enabled\":$enabledText," +
                "\"bucketing_experiment_id\":\"$bucketingExperimentId\"}"
        }

        fun configA(enabled: Boolean = true): String = config(EXPERIMENT_A, "50", enabled)

        fun configB(enabled: Boolean = true): String = config(EXPERIMENT_B, "90", enabled)

        /** First id of the form user-N whose group under the experiment is the wanted one. */
        fun findUserId(experimentId: String, percentageBasisPoints: Int, wanted: Group): String {
            for (i in 0 until 100000) {
                val id = "user-$i"
                if (Bucketing.groupFor(Bucketing.bucket(experimentId, id), percentageBasisPoints) == wanted) {
                    return id
                }
            }
            throw IllegalStateException("no user id found")
        }

        /** First id of the form user-N with these groups at 50 % and at 90 % under EXPERIMENT_A's buckets. */
        fun findRampUserId(at50: Group, at90: Group): String {
            for (i in 0 until 100000) {
                val id = "user-$i"
                val bucket = Bucketing.bucket(EXPERIMENT_A, id)
                if (Bucketing.groupFor(bucket, 5000) == at50 && Bucketing.groupFor(bucket, 9000) == at90) {
                    return id
                }
            }
            throw IllegalStateException("no user id found")
        }

        /** 2026-10-16 at the given UTC time of day. */
        fun utc(day: Int, hour: Int, minute: Int): Long =
            START - 10 * HOUR + (day - 16) * DAY + hour * HOUR + minute * MINUTE
    }
}
