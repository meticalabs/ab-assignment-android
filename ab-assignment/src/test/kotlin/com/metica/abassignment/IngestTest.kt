package com.metica.abassignment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Delivery to Metica ingestion: request shape, queue, retries, host fallback and listeners. */
// Port of the Unity package's Tests/Editor/IngestTests.cs.
internal class IngestTest : AssignmentTestBase() {

    // ---- request shape ----

    // Unity: IngestTests.BodyHasOnlyTheMinimalFields
    @Test
    fun `body has only the minimal fields`() {
        val e = QueuedEvent(
            "upliftAssignment",
            linkedMapOf(
                "experiment_id" to "studio_mygame-20261016-50",
                "group" to "metica",
                "metica_route" to true,
                "metica_percentage" to 50.0,
                "config_source" to "remote_this_session",
                "session_id" to "18e09451d68345aeacfe1f44cfdbb6e1",
                "activity_date_utc" to "2026-10-21",
                "fetch_latency_ms" to 812L,
                "error" to null,
            ),
        )
        e.eventId = "134e4d62-421c-437a-975d-b3b5545ddfbe"
        e.eventTimeMs = 1792592101176L
        e.userId = "6c0f2b0e9d6a4f7f8a0c1d2e3f405162"
        e.appVersion = "1.0.36"
        val body = MeticaIngestEventSender.buildBody(listOf(e), "test-app-id", ANDROID, "granted")
        val golden =
            "{\"events\":[{\"eventType\":\"upliftAssignment\",\"eventId\":\"134e4d62-421c-437a-975d-b3b5545ddfbe\"," +
                "\"appId\":\"test-app-id\",\"eventTime\":1792592101176,\"userId\":\"6c0f2b0e9d6a4f7f8a0c1d2e3f405162\"," +
                "\"platform\":\"android\",\"appVersion\":\"1.0.36\",\"customPayload\":{\"experiment_id\":\"studio_mygame-20261016-50\",\"group\":\"metica\",\"metica_route\":true," +
                "\"metica_percentage\":50.0,\"config_source\":\"remote_this_session\",\"session_id\":\"18e09451d68345aeacfe1f44cfdbb6e1\"," +
                "\"activity_date_utc\":\"2026-10-21\",\"fetch_latency_ms\":812,\"error\":null,\"consent_status\":\"granted\"}}]}"
        assertEquals(golden, body)
    }

    // Unity: IngestTests.BodyLeavesOutAnUnknownAppVersion
    @Test
    fun `body leaves out an unknown app version`() {
        val e = QueuedEvent("upliftConfigFetch", linkedMapOf("fetch_status" to "timeout"))
        e.eventId = "134e4d62-421c-437a-975d-b3b5545ddfbe"
        e.eventTimeMs = 1792592101176L
        e.userId = "u1"
        val body = MeticaIngestEventSender.buildBody(listOf(e), "test-app-id", ANDROID, "unknown")
        val golden =
            "{\"events\":[{\"eventType\":\"upliftConfigFetch\",\"eventId\":\"134e4d62-421c-437a-975d-b3b5545ddfbe\"," +
                "\"appId\":\"test-app-id\",\"eventTime\":1792592101176,\"userId\":\"u1\",\"platform\":\"android\"," +
                "\"customPayload\":{\"fetch_status\":\"timeout\",\"consent_status\":\"unknown\"}}]}"
        assertEquals(golden, body)
    }

    // Unity: IngestTests.ProductionRequestHasTheMinimalUrlAndFields
    @Test
    fun `production request has the minimal url and fields`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.METICA)
        setUserId(user)
        val a = startSessionCached(configA())

        assertEquals(1, transport.requests.size)
        val request = transport.last
        assertEquals("$PROD_EVENTS?appId=testApp&userId=$user&platform=android", request.url)
        assertEquals(API_KEY, request.apiKey)
        val e = request.events[0]
        assertEquals(
            "no device or SDK version fields",
            listOf("eventType", "eventId", "appId", "eventTime", "userId", "platform", "appVersion", "customPayload"),
            e.keys.toList()
        )
        assertEquals("upliftAssignment", e.str("eventType"))
        assertEquals(VERSION, e.str("appVersion"))
        assertTrue(LOWERCASE_UUID_V4.matches(e.str("eventId")!!))
        assertEquals(APP_ID, e.str("appId"))
        assertTrue("an integer", (e["eventTime"] as JsonNumber).toLongOrDouble() is Long)
        assertEquals(1792144800000L, e.long("eventTime"))
        assertEquals(a.userId, e.str("userId"))
        assertEquals("the id the game gives the Metica SDK", ABAssignment.userId, e.str("userId"))
        assertEquals("metica", e.obj("customPayload").str("group"))
        assertTrue("a float", (e.obj("customPayload")["metica_percentage"] as JsonNumber).toLongOrDouble() is Double)
        assertTrue("an integer", (e.obj("customPayload")["bucket"] as JsonNumber).toLongOrDouble() is Long)
        assertEquals("unknown", e.obj("customPayload").str("consent_status"))
    }

    // Unity: IngestTests.CustomDomainIsNormalizedAndUsedAsTheOnlyHost
    @Test
    fun `custom domain is normalized and used as the only host`() {
        transport.autoStatus = null
        newBareProcess()
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, " Events.Example.COM/ "))
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        val customEvents = "https://events.example.com/ingest/v1/events"
        assertTrue(transport.last.url.startsWith("$customEvents?appId=testApp&"))
        assertEquals(API_KEY, transport.last.apiKey)

        transport.last.fail(timedOut = true)
        for (i in 0 until 3) {
            clock.advance(10 * MINUTE)
            ABAssignment.tick()
            transport.last.fail()
        }
        assertEquals(4, transport.requests.size)
        assertTrue("a custom domain has no relay", transport.requests.all { it.url.startsWith(customEvents) })
        assertTrue(errors.isEmpty())
    }

    // Unity: IngestTests.CustomDomainKeepsThePortAndScheme
    @Test
    fun `custom domain keeps the port and scheme`() {
        newBareProcess()
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, "http://localhost:8080"))
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertTrue(transport.last.url.startsWith("http://localhost:8080/ingest/v1/events?appId=testApp&"))
        assertTrue("http is warned about", warnings.any { it.contains("cleartext http") })
    }

    // Unity: IngestTests.InvalidCustomDomainThrowsAndSendsNothingAndACorrectedCallWorks
    @Test
    fun `invalid custom domain throws and sends nothing and a corrected call works`() {
        newBareProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        val queued = storedQueue().size
        assertEquals("logged before initialize", 1, queued)
        warnings.clear()

        val e = assertThrows(IllegalArgumentException::class.java) {
            ABAssignment.initialize(
                NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, "https://events.example.com/metica")
            )
        }
        assertEquals(
            "customDomain must not contain a path, was '/metica': 'https://events.example.com/metica'", e.message
        )
        assertFalse(e.message!!.contains(API_KEY))

        clock.advance(10 * MINUTE)
        ABAssignment.tick()
        ABAssignment.flushEvents()
        assertEquals("no fallback to production, nothing sent", 0, transport.requests.size)
        assertEquals("the queue is unchanged", queued, storedQueue().size)
        assertTrue("not treated as a second initialize", warnings.isEmpty())

        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, "events.example.com"))
        assertEquals(1, transport.requests.size)
        assertTrue(transport.last.url.startsWith("https://events.example.com/ingest/v1/events?appId=testApp&"))
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.EachCustomDomainRejectRuleThrowsFromInitialize
    @Test
    fun `each custom domain reject rule throws from initialize`() {
        val cases = listOf(
            "api customer.com" to "customDomain must not contain whitespace",
            "api.metica。com" to "customDomain must be ASCII only",
            "ftp://api.customer.com" to "customDomain scheme must be https or http",
            "https://" to "customDomain is not a valid host",
            "api_customer.com" to "customDomain host contains invalid characters",
            // .NET's Uri already refuses a leading dot and an empty label, before the explicit checks.
            ".api.customer.com" to "customDomain is not a valid host",
            "api..customer.com" to "customDomain is not a valid host",
            "https://user:pass@api.customer.com" to "customDomain must not contain credentials",
            "https://api.customer.com?env=test" to "customDomain must not contain a query string",
            "https://api.customer.com#frag" to "customDomain must not contain a fragment",
            "https://api.customer.com/metica" to "customDomain must not contain a path",
            "api.customer.com:0" to "customDomain port must be between 1 and 65535",
        )
        newBareProcess()
        for ((raw, prefix) in cases) {
            val e = assertThrows("raw: '$raw'", IllegalArgumentException::class.java) {
                ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, raw))
            }
            assertTrue("raw: '$raw': ${e.message}", e.message!!.startsWith(prefix))
            assertFalse(e.message!!.contains(API_KEY))
        }
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals("still not initialised, nothing sent", 0, transport.requests.size)
    }

    // Unity: IngestTests.BlankCustomDomainUsesProductionWithoutAnError
    @Test
    fun `blank custom domain uses production without an error`() {
        for (blank in listOf(null, "", "   ", "\t\n")) {
            transport.requests.clear()
            newBareProcess()
            ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, blank))
            ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
            assertTrue(transport.last.url.startsWith("$PROD_EVENTS?appId=testApp&"))
        }
        assertTrue(errors.isEmpty())
    }

    // Unity: IngestTests.CustomDomainEqualToProductionKeepsTheRelayAsInTheSdk
    @Test
    fun `custom domain equal to production keeps the relay as in the sdk`() {
        transport.autoStatus = null
        newBareProcess()
        ABAssignment.initialize(
            NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, "api-global-gateway.prod-eu.metica.com")
        )
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertTrue(transport.last.url.startsWith(PROD_EVENTS))
        transport.last.fail(timedOut = true)
        clock.advance(10 * MINUTE)
        ABAssignment.tick()
        assertTrue(transport.last.url.startsWith(RELAY_EVENTS))
    }

    // Unity: IngestTests.QueryValuesAreEncodedLikeTheSdk
    @Test
    fun `query values are encoded like the sdk`() {
        assertEquals("a%20b*-_.%7E%2F%C3%A9", MeticaIngestEventSender.encode(" a b*-_.~/é "))
    }

    // ---- validation ----

    // Unity: IngestTests.EventNamesMustBeCamelCaseLetters
    @Test
    fun `event names must be camel case letters`() {
        val payload = LinkedHashMap<String, Any?>()
        assertTrue(EventValidation.tryValidate("upliftAssignment", payload, 1).isValid)
        assertTrue(EventValidation.tryValidate("upliftAdsInit", payload, 1).isValid)
        assertFalse(EventValidation.tryValidate("uplift_assignment", payload, 1).isValid)
        assertFalse(EventValidation.tryValidate("UpliftAssignment", payload, 1).isValid)
        assertFalse(EventValidation.tryValidate("uplift2", payload, 1).isValid)
        assertFalse(EventValidation.tryValidate("", payload, 1).isValid)
    }

    // Unity: IngestTests.PayloadMustBeFlatAndAtMostOneHundredKeys
    @Test
    fun `payload must be flat and at most one hundred keys`() {
        val ok = linkedMapOf<String, Any?>("s" to "x", "b" to true, "l" to 1L, "d" to 1.5, "n" to null)
        assertTrue(EventValidation.tryValidate("upliftAssignment", ok, 1).isValid)
        val nested = linkedMapOf<String, Any?>("o" to LinkedHashMap<String, Any?>())
        assertFalse(EventValidation.tryValidate("upliftAssignment", nested, 1).isValid)
        val array = linkedMapOf<String, Any?>("a" to ArrayList<Any?>())
        assertFalse(EventValidation.tryValidate("upliftAssignment", array, 1).isValid)
        val nan = linkedMapOf<String, Any?>("d" to Double.NaN)
        assertFalse(EventValidation.tryValidate("upliftAssignment", nan, 1).isValid)
        val many = LinkedHashMap<String, Any?>()
        for (i in 0 until 99) {
            many["k$i"] = i
        }
        assertTrue("99 + consent_status", EventValidation.tryValidate("upliftAssignment", many, 1).isValid)
        many["k99"] = 99
        assertFalse(EventValidation.tryValidate("upliftAssignment", many, 1).isValid)
    }

    // Unity: IngestTests.LongStringsAreCutToTwoHundredCharactersLikeTheSdk
    @Test
    fun `long strings are cut to two hundred characters like the sdk`() {
        val capped = EventValidation.cap("a".repeat(300))!!
        assertEquals(200, capped.length)
        assertEquals("a".repeat(186) + "...[truncated]", capped)
        assertEquals("a".repeat(200), EventValidation.cap("a".repeat(200)))

        transport.autoStatus = 202
        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "e".repeat(250))
        val sent = transport.last.events[0].obj("customPayload").str("error")!!
        assertEquals(200, sent.length)
        assertEquals("the listener gets the same capped value", sent, sink.sent[0].payload["error"])
    }

    // ---- queue: ack, retry, drop ----

    // Unity: IngestTests.EventsStayQueuedUntilIngestionAnswers2xx
    @Test
    fun `events stay queued until ingestion answers 2xx`() {
        transport.autoStatus = null
        startSessionCached(configA())
        assertEquals(1, transport.requests.size)
        assertEquals("in flight, still persisted", 1, storedQueue().size)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals("one request at a time", 1, transport.requests.size)
        assertEquals(2, storedQueue().size)

        transport.requests[0].answer(202)
        assertEquals("the next batch goes out after the answer", 2, transport.requests.size)
        assertEquals(1, storedQueue().size)
        transport.requests[1].answer(200)
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.ServerErrorsRetryWithExponentialBackoffAndKeepTheEventId
    @Test
    fun `server errors retry with exponential backoff and keep the event id`() {
        transport.autoStatus = 500
        startSessionCached(configA())
        val eventId = transport.last.events[0].str("eventId")
        assertEquals(1, transport.requests.size)

        clock.advance(1999)
        ABAssignment.tick()
        assertEquals("2 s after the first failure", 1, transport.requests.size)
        clock.advance(1)
        ABAssignment.tick()
        assertEquals(2, transport.requests.size)

        clock.advance(3999)
        ABAssignment.tick()
        assertEquals("4 s after the second failure", 2, transport.requests.size)
        transport.autoStatus = 202
        clock.advance(1)
        ABAssignment.tick()
        assertEquals(3, transport.requests.size)
        assertEquals(eventId, transport.last.events[0].str("eventId"))
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.BackoffIsCappedAtFiveMinutes
    @Test
    fun `backoff is capped at five minutes`() {
        assertEquals(2000L, MeticaIngestEventSender.backoffMs(1, 1.0))
        assertEquals(1000L, MeticaIngestEventSender.backoffMs(1, 0.5))
        assertEquals(256000L, MeticaIngestEventSender.backoffMs(8, 1.0))
        assertEquals(300000L, MeticaIngestEventSender.backoffMs(9, 1.0))
        assertEquals(300000L, MeticaIngestEventSender.backoffMs(1000, 1.0))
    }

    // Unity: IngestTests.TimeoutAndTooManyRequestsAreRetried
    @Test
    fun `timeout and too many requests are retried`() {
        assertFalse(MeticaIngestEventSender.isPermanentFailure(408))
        assertFalse(MeticaIngestEventSender.isPermanentFailure(429))
        assertFalse(MeticaIngestEventSender.isPermanentFailure(500))
        assertFalse(MeticaIngestEventSender.isPermanentFailure(302))
        assertTrue(MeticaIngestEventSender.isPermanentFailure(400))
        assertTrue(MeticaIngestEventSender.isPermanentFailure(401))
        assertTrue(MeticaIngestEventSender.isPermanentFailure(403))

        transport.autoStatus = 429
        startSessionCached(configA())
        assertEquals(1, storedQueue().size)
    }

    // Unity: IngestTests.ClientErrorsDropTheBatchWithAnErrorAndSendTheRest
    @Test
    fun `client errors drop the batch with an error and send the rest`() {
        transport.autoStatus = null
        startSessionCached(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        transport.requests[0].answer(401)
        assertEquals(1, errors.count { it.contains("HTTP 401") })
        assertEquals("the next event is sent at once", 2, transport.requests.size)
        assertEquals("upliftConfigFetch", transport.last.events[0].str("eventType"))
        transport.last.answer(400)
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.BatchesHoldAtMostTenEventsInOrder
    @Test
    fun `batches hold at most ten events in order`() {
        transport.autoStatus = null
        newBareProcess()
        cacheConfig(configA())
        assertNotNull(ABAssignment.current)
        for (i in 0 until 12) {
            ABAssignment.addCustomUserId("login", "id-$i")
        }
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(14, storedQueue().size)

        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY))
        assertEquals(1, transport.requests.size)
        assertEquals(10, transport.last.events.size)
        assertEquals("upliftAssignment", transport.last.events[0].str("eventType"))
        assertEquals("login=id-0", transport.last.events[1].obj("customPayload").str("custom_user_ids"))
        transport.last.answer(202)
        assertEquals(4, transport.last.events.size)
        assertEquals("login=id-9", transport.last.events[0].obj("customPayload").str("custom_user_ids"))
        assertEquals("upliftConfigFetch", transport.last.events[3].str("eventType"))
    }

    // Unity: IngestTests.EventsBeforeInitializeAreQueuedAndSentOnInitialize
    @Test
    fun `events before initialize are queued and sent on initialize`() {
        newBareProcess()
        cacheConfig(configA())
        assertNotNull(ABAssignment.current)
        assertEquals(0, transport.requests.size)
        assertTrue(warnings.any { it.contains("Initialize has not been called") })
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY))
        assertEquals(1, transport.requests.size)
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.InitializeWithoutAppIdOrKeyIsRejected
    @Test
    fun `initialize without app id or key is rejected`() {
        newBareProcess()
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, ""))
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(null, API_KEY))
        ABAssignment.initialize(NO_CONTEXT, null)
        assertEquals(3, errors.size)
        cacheConfig(configA())
        assertNotNull(ABAssignment.current)
        assertEquals(0, transport.requests.size)
        assertEquals(1, storedQueue().size)
    }

    // Unity: IngestTests.QueueSurvivesRestartsAndDropsTheOldestBeyondTheLimit
    @Test
    fun `queue survives restarts and drops the oldest beyond the limit`() {
        transport.autoStatus = 503
        startSessionCached(configA())
        val firstId = transport.last.events[0].str("eventId")
        for (i in 0 until EventQueue.CAPACITY + 2) {
            startSession()
        }
        assertEquals(EventQueue.CAPACITY, storedQueue().size)
        assertTrue(warnings.any { it.contains("queue is full") })

        transport.autoStatus = 202
        transport.requests.clear()
        startSession()
        val sent = transport.allEvents()
        assertEquals("the queue, then this session's event", EventQueue.CAPACITY + 1, sent.size)
        assertFalse(sent.any { it.str("eventId") == firstId })
        assertEquals(sent.size, sent.map { it.str("eventId") }.distinct().size)
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.ARestartResendsAnInFlightBatchWithTheSameIds
    @Test
    fun `a restart resends an in-flight batch with the same ids`() {
        transport.autoStatus = null
        startSessionCached(configA())
        val eventId = transport.last.events[0].str("eventId")
        val eventTime = transport.last.events[0].long("eventTime")

        // The app is killed before the answer arrives.
        clock.advance(5 * MINUTE)
        transport.autoStatus = 202
        newProcess()
        val resent = transport.last.events[0]
        assertEquals(eventId, resent.str("eventId"))
        assertEquals(eventTime, resent.long("eventTime"))
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.ASameAppDomainChangeSendsTheQueuedEventsToTheNewHost
    @Test
    fun `a same-app domain change sends the queued events to the new host`() {
        transport.autoStatus = null
        newBareProcess()
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, customDomain = "events.example.com"))
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        val eventId = transport.last.events[0].str("eventId")
        assertTrue(transport.last.url.startsWith("https://events.example.com/ingest/v1/events?appId=testApp&"))
        transport.last.fail()

        transport.requests.clear()
        newBareProcess()
        ABAssignment.initialize(
            NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY, customDomain = "http://localhost:8080")
        )
        assertTrue(transport.last.url.startsWith("http://localhost:8080/ingest/v1/events?appId=testApp&"))
        assertEquals("the same event, on the new host", eventId, transport.last.events[0].str("eventId"))
        transport.last.fail()

        transport.autoStatus = 202
        transport.requests.clear()
        newBareProcess()
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY))
        assertTrue(transport.requests[0].url.startsWith("$PROD_EVENTS?appId=testApp&"))
        assertEquals(eventId, transport.requests[0].events[0].str("eventId"))
        assertEquals(0, storedQueue().size)
        assertTrue(errors.isEmpty())
    }

    // Unity: IngestTests.AFailedQueueReadKeepsTheStoredEventsForTheNextSession
    @Test
    fun `a failed queue read keeps the stored events for the next session`() {
        transport.autoStatus = 503
        startSessionCached(configA())
        val storedEventId = transport.last.events[0].str("eventId")
        val stored = store.values[EventQueue.STORE_KEY]

        transport.autoStatus = 202
        transport.requests.clear()
        store.throwOnKey = EventQueue.STORE_KEY
        startSession()
        assertTrue(errors.any { it.contains("Loading the stored event queue failed") })
        assertEquals("this session's event is still sent", 1, transport.requests.size)
        assertNotEquals(storedEventId, transport.last.events[0].str("eventId"))
        assertEquals("the stored queue is not overwritten", stored, store.values[EventQueue.STORE_KEY])

        store.throwOnKey = null
        transport.requests.clear()
        newProcess()
        assertTrue(transport.allEvents().any { it.str("eventId") == storedEventId })
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.QueueStoredByTheOldVersionIsSent
    @Test
    fun `queue stored by the old version is sent`() {
        store.values[EventQueue.STORE_KEY] =
            "[{\"name\":\"upliftConfigFetch\",\"payload\":{\"rc_received\":false,\"fetch_status\":\"timeout\"," +
            "\"fetch_latency_ms\":10000,\"session_id\":\"old\",\"activity_date_utc\":\"2026-10-15\"}}]"
        setUserId("user-0")
        newProcess()
        val e = transport.last.events[0]
        assertEquals("upliftConfigFetch", e.str("eventType"))
        assertTrue(LOWERCASE_UUID_V4.matches(e.str("eventId")!!))
        assertEquals("user-0", e.str("userId"))
        assertEquals(10000L, e.obj("customPayload").long("fetch_latency_ms"))
        assertEquals("android", e.str("platform"))
        assertFalse("the version that logged it is unknown", e.containsKey("appVersion"))
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.LongStringsInAnOldQueueAreCappedBeforeSending
    @Test
    fun `long strings in an old queue are capped before sending`() {
        store.values[EventQueue.STORE_KEY] =
            "[{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"fetch_failed\",\"error\":\"" +
            "e".repeat(256) + "\"}}]"
        newProcess()
        val sent = transport.last.events[0].obj("customPayload").str("error")!!
        assertEquals(200, sent.length)
        assertTrue(sent.endsWith(EventValidation.TRUNCATION_SUFFIX))
    }

    // Unity: IngestTests.StoredEventsThatCannotBeSentAreDroppedAndRemovedAtOnce
    @Test
    fun `stored events that cannot be sent are dropped and removed at once`() {
        store.values[EventQueue.STORE_KEY] =
            "[{\"name\":\"upliftAssignment\",\"payload\":{\"experiment_id\":\"e\",\"x\":{\"y\":1}}," +
            "\"id\":\"00000000-0000-4000-8000-000000000001\",\"time\":1792144800000,\"user\":\"user-0\"}," +
            "{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"timeout\",\"x\":[1]}," +
            "\"id\":\"00000000-0000-4000-8000-000000000002\",\"time\":1792144800000,\"user\":\"user-0\"}," +
            "{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"timeout\",\"fetch_latency_ms\":1e400}," +
            "\"id\":\"00000000-0000-4000-8000-000000000003\",\"time\":1792144800000,\"user\":\"user-0\"}," +
            "{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"timeout\",\"x\":{\"y\":\"text\"}}," +
            "\"id\":\"00000000-0000-4000-8000-000000000004\",\"time\":1792144800000,\"user\":\"user-0\"}," +
            "{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"success\"}," +
            "\"id\":\"00000000-0000-4000-8000-000000000005\",\"time\":1e400,\"user\":\"user-0\"}]"
        setUserId("user-0")
        transport.autoStatus = null
        newProcess()
        assertEquals(
            listOf(
                "[ABAssignment] Dropped a stored event that cannot be sent: upliftAssignment.",
                "[ABAssignment] Dropped a stored event that cannot be sent: upliftConfigFetch.",
                "[ABAssignment] Dropped a stored event that cannot be sent: upliftConfigFetch.",
            ),
            warnings
        )
        assertTrue(errors.isEmpty())
        val stored = storedQueue()
        assertEquals("the dropped events are removed from storage before anything is sent", 2, stored.size)
        val kept = stored[0] as Map<*, *>
        assertEquals("a nested object without numbers is kept", "00000000-0000-4000-8000-000000000004", kept["id"])
        val completed = stored[1] as Map<*, *>
        assertNotEquals(
            "a time outside the long range is completed like an event from 0.1.0",
            "00000000-0000-4000-8000-000000000005",
            completed["id"]
        )
        assertEquals("user-0", completed["user"])
    }

    // Unity: IngestTests.StoredEventWithANestedNumberIsDropped
    // Without an event to complete, the drop alone rewrites the stored queue. The event that can be sent is then sent,
    // and nothing throws out of initialize.
    @Test
    fun `a stored event with a nested number is dropped`() {
        store.values[EventQueue.STORE_KEY] =
            "[{\"name\":\"upliftAssignment\",\"payload\":{\"experiment_id\":\"e\",\"x\":{\"y\":1}}," +
            "\"id\":\"00000000-0000-4000-8000-000000000001\",\"time\":1792144800000,\"user\":\"user-0\"}," +
            "{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"timeout\",\"x\":[1]}," +
            "\"id\":\"00000000-0000-4000-8000-000000000002\",\"time\":1792144800000,\"user\":\"user-0\"}," +
            "{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"timeout\",\"x\":{\"y\":\"text\"}}," +
            "\"id\":\"00000000-0000-4000-8000-000000000003\",\"time\":1792144800000,\"user\":\"user-0\"}]"
        setUserId("user-0")
        transport.autoStatus = null
        newProcess()
        assertEquals(
            listOf(
                "[ABAssignment] Dropped a stored event that cannot be sent: upliftAssignment.",
                "[ABAssignment] Dropped a stored event that cannot be sent: upliftConfigFetch.",
            ),
            warnings
        )
        assertEquals(
            "the dropped events are removed from storage before anything is sent",
            listOf("00000000-0000-4000-8000-000000000003"),
            storedQueue().map { (it as Map<*, *>)["id"] }
        )
        transport.last.answer(202)
        assertEquals(
            "a nested object without numbers is still sent",
            listOf("00000000-0000-4000-8000-000000000003"),
            transport.allEvents().map { it.str("eventId") }
        )
        assertEquals(0, storedQueue().size)
        assertTrue(errors.isEmpty())
    }

    // Unity: IngestTests.DeviceFieldsStoredBy100AreNotSent
    @Test
    fun `device fields stored by 1_0_0 are not sent`() {
        store.values[EventQueue.STORE_KEY] =
            "[{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"success\"}," +
            "\"id\":\"134e4d62-421c-437a-975d-b3b5545ddfbe\",\"time\":1792592101176,\"user\":\"u1\"," +
            "\"env\":{\"appVersion\":\"1.0.34\",\"platform\":\"android\",\"deviceModel\":\"CPH2487\"}}]"
        newProcess()
        val e = transport.requests[0].events[0]
        assertEquals("same event, same id", "134e4d62-421c-437a-975d-b3b5545ddfbe", e.str("eventId"))
        assertEquals(
            listOf("eventType", "eventId", "appId", "eventTime", "userId", "platform", "customPayload"),
            e.keys.toList()
        )
    }

    // Unity: IngestTests.EventKeepsTheAppVersionItWasLoggedWith
    @Test
    fun `event keeps the app version it was logged with`() {
        transport.autoStatus = null
        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(VERSION, (storedQueue()[0] as Map<*, *>)["app_version"])

        // The app is updated before the event is sent.
        val before = transport.requests.size
        transport.autoStatus = 202
        appVersion = "1.0.37"
        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        val sent = transport.requests.drop(before).flatMap { it.events }
        assertEquals(2, sent.size)
        assertEquals("logged by the old build", VERSION, sent[0].str("appVersion"))
        assertEquals("1.0.37", sent[1].str("appVersion"))
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.UnknownAppVersionIsLeftOut
    @Test
    fun `unknown app version is left out`() {
        for (version in listOf(null, "")) {
            tearDownBase()
            setUpBase()
            appVersion = version
            startSessionCached(configA())
            val e = transport.last.events[0]
            assertEquals(
                "'$version'",
                listOf("eventType", "eventId", "appId", "eventTime", "userId", "platform", "customPayload"),
                e.keys.toList()
            )
            assertTrue(errors.isEmpty())
        }
    }

    // Unity: IngestTests.AppVersionReadFailureIsLoggedAndEventsAreSentWithoutIt
    @Test
    fun `app version read failure is logged and events are sent without it`() {
        val engine = AssignmentEngine(
            store, clock, transport, ANDROID, { throw IllegalStateException("no version") }, { 1.0 }, { true }, {}
        )
        engine.initialize(ABAssignmentOptions(APP_ID, API_KEY))
        engine.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(1, errors.size)
        assertTrue(errors[0], errors[0].startsWith("[ABAssignment] Could not read the app version; events are sent without it: "))
        val e = transport.last.events[0]
        assertEquals("upliftConfigFetch", e.str("eventType"))
        assertFalse(e.containsKey("appVersion"))
    }

    // Unity: IngestTests.LongAppVersionIsCapped
    @Test
    fun `long app version is capped`() {
        appVersion = "9".repeat(300)
        startSessionCached(configA())
        val sent = transport.last.events[0].str("appVersion")!!
        assertEquals(200, sent.length)
        assertTrue(sent.endsWith(EventValidation.TRUNCATION_SUFFIX))
    }

    // Unity: IngestTests.AppVersionIsNotInTheListenerPayload
    @Test
    fun `app version is not in the listener payload`() {
        startSessionCached(configA())
        assertFalse(assignments()[0].payload.containsKey("appVersion"))
        assertFalse(assignments()[0].payload.containsKey("app_version"))
    }

    // Unity: IngestTests.PauseSendsAtOnceInsteadOfWaitingForTheBackoff
    @Test
    fun `pause sends at once instead of waiting for the backoff`() {
        transport.autoStatus = 503
        startSessionCached(configA())
        transport.autoStatus = 202
        ABAssignment.tick()
        assertEquals(1, transport.requests.size)
        ABAssignment.onApplicationPaused()
        assertEquals(2, transport.requests.size)
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.UnsupportedPlatformLogsAndDiscardsInsteadOfSending
    @Test
    fun `unsupported platform logs and discards instead of sending`() {
        platform = null
        startSessionCached(configA())
        assertEquals(0, transport.requests.size)
        assertEquals(0, storedQueue().size)
        assertEquals("listeners still get the event", 1, assignments().size)
    }

    // ---- host fallback (production only) ----

    // Unity: IngestTests.TwoUnreachableSendsMoveToTheRelayAndRelay5xxMovesBack
    @Test
    fun `two unreachable sends move to the relay and relay 5xx moves back`() {
        transport.autoStatus = null
        startSessionCached(configA())
        transport.last.fail()
        clock.advance(10 * MINUTE)
        ABAssignment.tick()
        assertTrue("one failure does not move the route", transport.last.url.startsWith(PROD_EVENTS))
        transport.last.fail()
        clock.advance(10 * MINUTE)
        ABAssignment.tick()
        assertTrue(transport.last.url.startsWith(RELAY_EVENTS))

        transport.last.answer(502)
        clock.advance(10 * MINUTE)
        ABAssignment.tick()
        assertTrue(transport.last.url.startsWith(RELAY_EVENTS))
        transport.last.answer(502)
        clock.advance(10 * MINUTE)
        ABAssignment.tick()
        assertTrue("two relay 5xx count as unreachable", transport.last.url.startsWith(PROD_EVENTS))
        transport.last.answer(202)
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.AStallMovesToTheRelayAtOnce
    @Test
    fun `a stall moves to the relay at once`() {
        transport.autoStatus = null
        startSessionCached(configA())
        transport.last.fail(timedOut = true)
        clock.advance(10 * MINUTE)
        ABAssignment.tick()
        assertTrue(transport.last.url.startsWith(RELAY_EVENTS))
    }

    // Unity: IngestTests.Ga5xxDoesNotMoveTheRoute
    @Test
    fun `ga 5xx does not move the route`() {
        transport.autoStatus = null
        startSessionCached(configA())
        for (i in 0 until 3) {
            transport.last.answer(503)
            clock.advance(10 * MINUTE)
            ABAssignment.tick()
        }
        assertEquals(4, transport.requests.size)
        assertTrue(transport.requests.all { it.url.startsWith(PROD_EVENTS) })
    }

    // ---- listeners ----

    // Unity: IngestTests.ListenerGetsAllThreeEventsAndMeticaGetsThemToo
    @Test
    fun `listener gets all three events and metica gets them too`() {
        startSessionCached(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED)
        assertEquals(listOf("upliftAssignment", "upliftConfigFetch", "upliftAdsInit"), sink.sent.map { it.name })
        assertEquals(
            listOf("upliftAssignment", "upliftConfigFetch", "upliftAdsInit"),
            transport.allEvents().map { it.str("eventType") }
        )
        assertEquals("unknown", sink.sent[0].payload["consent_status"])
    }

    // Unity: IngestTests.ListenerCopyIsReadOnly
    @Test
    fun `listener copy is read only`() {
        var received: Map<String, Any?>? = null
        newProcess()
        ABAssignment.addEventLoggedListener { _, payload -> received = payload }
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertNotNull(received)
        assertFalse("not a LinkedHashMap that could be changed", received is LinkedHashMap<*, *>)
        @Suppress("UNCHECKED_CAST")
        val mutable = received as MutableMap<String, Any?>
        assertThrows(UnsupportedOperationException::class.java) { mutable["fetch_status"] = "x" }
    }

    // Unity: IngestTests.ThrowingListenerIsLoggedAndBlocksNeitherMeticaNorOtherListeners
    @Test
    fun `throwing listener is logged and blocks neither metica nor other listeners`() {
        newBareProcess()
        ABAssignment.addEventLoggedListener { _, _ -> throw IllegalStateException("listener bug") }
        ABAssignment.addEventLoggedListener(sink)
        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY))
        cacheConfig(configA())
        assertNotNull(ABAssignment.current)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(2, errors.count { it.contains("listener threw") })
        assertEquals(2, sink.sent.size)
        assertEquals(2, transport.allEvents().size)
        assertEquals(0, storedQueue().size)
    }

    // Unity: IngestTests.ListenerMayCallTheLibraryFromItsCallback
    @Test
    fun `listener may call the library from its callback`() {
        newProcess()
        cacheConfig(configA())
        var linked = false
        ABAssignment.addEventLoggedListener { _, _ ->
            if (!linked) {
                linked = true
                ABAssignment.addCustomUserId("login", "from-listener")
            }
        }
        assertNotNull(ABAssignment.current)
        assertEquals(listOf("upliftAssignment", "upliftAssignment"), transport.allEvents().map { it.str("eventType") })
        assertEquals("login=from-listener", transport.allEvents()[1].obj("customPayload").str("custom_user_ids"))
        assertEquals(2, sink.sent.size)
        assertEquals(0, storedQueue().size)
        assertEquals(0, errors.size)
    }

    // Unity: IngestTests.RemovedListenerGetsNothing
    @Test
    fun `removed listener gets nothing`() {
        newProcess()
        ABAssignment.removeEventLoggedListener(sink)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(0, sink.sent.size)
        assertEquals(1, transport.requests.size)
    }

    // Unity: IngestTests.ObsoleteSinkIsIgnoredAndCannotStopOrReplaceMeticaDelivery is not ported: the obsolete
    // SetEventSink / IAssignmentEventSink API was dropped from the Android library.

    private fun storedQueue(): List<Any?> {
        val stored = store.values[EventQueue.STORE_KEY] ?: return emptyList()
        val parsed = Json.tryParse(stored)
        assertTrue(parsed.error, parsed.success)
        return parsed.value as List<*>
    }

    private companion object {
        const val PROD_EVENTS = "https://api-global-gateway.prod-eu.metica.com/ingest/v1/events"
        const val RELAY_EVENTS = "https://relay.prod-eu.metica.com/ingest/v1/events"

        val LOWERCASE_UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    }
}
