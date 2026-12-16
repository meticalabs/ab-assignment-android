package com.metica.abassignment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

// Port of the Unity package's Tests/Editor/EventTests.cs.
internal class EventTest : AssignmentTestBase() {

    // ---- upliftAssignment: cold start and daily ping ----

    // Unity: EventTests.ColdStartSendsOneAssignmentWithDocumentedFields
    @Test
    fun `cold start sends one assignment with documented fields`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.METICA)
        setUserId(user)
        val result = startSessionCached(configA())

        assertEquals(1, sink.sent.size)
        val e = assignments()[0]
        assertEquals(EXPERIMENT_A, e.payload["experiment_id"])
        assertEquals("metica", e.payload["group"])
        assertEquals(true, e.payload["metica_route"])
        assertTrue(e.payload["metica_percentage"] is Double)
        assertEquals(50.0, e.payload["metica_percentage"])
        assertEquals("cached_remote", e.payload["config_source"])
        assertEquals(result.sessionId, e.payload["session_id"])
        assertEquals("2026-10-16", e.payload["activity_date_utc"])
        assertEquals("never assumed given", "unknown", e.payload["consent_status"])
        assertFalse(e.payload.containsKey("custom_user_ids"))
        assertFalse(e.payload.containsKey("error"))
        assertFalse("the SDK adds the user id", e.payload.containsKey("user_id"))
        assertEquals("experiment_id when the value has none", EXPERIMENT_A, e.payload["bucketing_experiment_id"])
        assertTrue(e.payload["bucket"] is Long)
        assertEquals(Bucketing.bucket(EXPERIMENT_A, user).toLong(), e.payload["bucket"])
    }

    // Unity: EventTests.TheEventIsSentWhenTheGroupIsDecidedNotAtStartup
    @Test
    fun `the event is sent when the group is decided, not at startup`() {
        newProcess()
        assertNotNull(ABAssignment.userId)
        clock.advance(DAY)
        ABAssignment.tick()
        assertEquals("no group needed yet, so no assignment and no day ping", 0, assignments().size)

        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        assertNotNull(ABAssignment.current)
        assertEquals(1, assignments().size)
        assertEquals("remote_this_session", assignments()[0].payload["config_source"])
    }

    // Unity: EventTests.EveryAssignmentRowSplitsBySource
    @Test
    fun `every assignment row splits by source`() {
        // Fresh install, fetch failed before the group was needed: unassigned, waiting.
        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertNotNull(ABAssignment.current)
        val waiting = assignments()[0]
        assertEquals("unassigned", waiting.payload["group"])
        assertEquals("unassigned_waiting", waiting.payload["config_source"])
        assertFalse((waiting.payload["error"] as String?).isNullOrEmpty())
        assertFalse(waiting.payload.containsKey("metica_percentage"))
        assertFalse(waiting.payload.containsKey("bucketing_experiment_id"))
        assertFalse(waiting.payload.containsKey("bucket"))
        // Next session the value arrives before the group is needed: assigned from it.
        startSession(configA())
        assertAssignedFrom(assignments()[1], "remote_this_session")
        // Next session nothing new arrives in time: assigned from the cache.
        startSession()
        assertAssignedFrom(assignments()[2], "cached_remote")
        // A day-change ping keeps the session's source.
        clock.advance(DAY)
        ABAssignment.tick()
        assertAssignedFrom(assignments()[3], "cached_remote")

        // Storage failure: unassigned with an error.
        store = FakeStore()
        store.throwOnKey = AssignmentEngine.USER_ID_KEY
        sink.sent.clear()
        startSessionCached(configA())
        val failed = assignments()[0]
        assertEquals("unassigned", failed.payload["group"])
        assertEquals("unassigned_error", failed.payload["config_source"])
        assertFalse((failed.payload["error"] as String?).isNullOrEmpty())
        assertFalse(failed.payload.containsKey("bucket"))
    }

    private fun assertAssignedFrom(e: SentEvent, configSource: String) {
        assertNotEquals("unassigned", e.payload["group"])
        assertEquals(configSource, e.payload["config_source"])
        assertFalse(e.payload.containsKey("error"))
    }

    // Unity: EventTests.DecimalPercentageIsSentAsDouble
    @Test
    fun `decimal percentage is sent as double`() {
        startSessionCached(config("studio_mygame-20261016-12.5", "12.5", true))
        assertTrue(assignments()[0].payload["metica_percentage"] is Double)
        assertEquals(12.5, assignments()[0].payload["metica_percentage"])
    }

    // Unity: EventTests.EveryColdStartSendsOneEventEvenOnACoveredDay
    @Test
    fun `every cold start sends one event even on a covered day`() {
        startSessionCached(configA())
        startSessionCached(configA())
        assertEquals(2, assignments().size)
        assertNotEquals(assignments()[0].payload["session_id"], assignments()[1].payload["session_id"])
    }

    // Unity: EventTests.ResumeOnTheSameDaySendsNothing
    @Test
    fun `resume on the same day sends nothing`() {
        startSessionCached(configA())
        clock.advance(3 * HOUR)
        ABAssignment.onApplicationResumed()
        ABAssignment.onApplicationResumed()
        ABAssignment.tick()
        assertEquals(1, assignments().size)
    }

    // Unity: EventTests.ForegroundAcrossMidnightSendsOneForTheNewDayWithoutResume
    @Test
    fun `foreground across midnight sends one for the new day without resume`() {
        clock.utcNowMs = utc(16, 23, 55)
        startSessionCached(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        for (minute in 0 until 15) {
            clock.advance(MINUTE)
            ABAssignment.tick()
        }
        assertEquals(2, assignments().size)
        assertEquals("2026-10-17", assignments()[1].payload["activity_date_utc"])
        assertEquals(assignments()[0].payload["session_id"], assignments()[1].payload["session_id"])
    }

    // Unity: EventTests.BackgroundPastMidnightThenResumeSendsOneAndFurtherResumesNone
    @Test
    fun `background past midnight then resume sends one and further resumes none`() {
        clock.utcNowMs = utc(16, 22, 0)
        startSessionCached(configA())
        clock.advance(4 * HOUR)
        ABAssignment.onApplicationResumed()
        ABAssignment.tick()
        clock.advance(HOUR)
        ABAssignment.onApplicationResumed()
        ABAssignment.onApplicationResumed()
        assertEquals(2, assignments().size)
        assertEquals("2026-10-17", assignments()[1].payload["activity_date_utc"])
    }

    // Unity: EventTests.DayAlreadyCoveredOnTheDeviceIsNotSentAgainOnDayChange
    @Test
    fun `day already covered on the device is not sent again on day change`() {
        clock.utcNowMs = utc(16, 23, 0)
        startSessionCached(configA())
        // Another event already covered day 17 for this experiment (as a cold start or a custom-id event would).
        store.values[AssignmentEngine.DAILY_KEY] = "$EXPERIMENT_A|2026-10-17"
        clock.advance(2 * HOUR)
        ABAssignment.onApplicationResumed()
        ABAssignment.tick()
        assertEquals(1, assignments().size)
    }

    // Unity: EventTests.EventQueuedOnDayOneAndSentOnDayTwoKeepsDayOneAndItsTime
    @Test
    fun `event queued on day one and sent on day two keeps day one and its time`() {
        transport.autoStatus = 503
        startSessionCached(configA())
        clock.advance(DAY)
        transport.autoStatus = 202
        ABAssignment.tick()
        // The first event sent is the one logged on day one; the new day's ping follows it.
        val sent = transport.allEvents()[0]
        assertEquals("upliftAssignment", sent.str("eventType"))
        assertEquals("2026-10-16", sent.obj("customPayload").str("activity_date_utc"))
        assertEquals("2026-10-16T10:00:00Z, the time it was logged", 1792144800000L, sent.long("eventTime"))
    }

    // ---- custom ids ----

    // Unity: EventTests.CustomIdChangeSendsOneEventAndRepeatsAreSilent
    @Test
    fun `custom id change sends one event and repeats are silent`() {
        startSessionCached(configA())
        ABAssignment.addCustomUserId("device_unique_identifier", "abc")
        ABAssignment.addCustomUserId("device_unique_identifier", "abc")
        assertEquals(2, assignments().size)
        assertEquals("device_unique_identifier=abc", assignments()[1].payload["custom_user_ids"])

        ABAssignment.addCustomUserId("device_unique_identifier", "def")
        assertEquals(3, assignments().size)
        assertEquals("device_unique_identifier=def", assignments()[2].payload["custom_user_ids"])
    }

    // Unity: EventTests.CustomIdsAreEncodedSortedAndOnEveryDailyPing
    @Test
    fun `custom ids are encoded, sorted and on every daily ping`() {
        startSessionCached(configA())
        ABAssignment.addCustomUserId("player", "p,1 x")
        ABAssignment.addCustomUserId("device_unique_identifier", "abc=")
        val expected = "device_unique_identifier=abc%3D,player=p%2C1%20x"
        assertEquals(expected, assignments()[2].payload["custom_user_ids"])

        startSessionCached(configA())
        assertEquals(expected, assignments()[3].payload["custom_user_ids"])
        clock.advance(DAY)
        ABAssignment.tick()
        assertEquals(expected, assignments()[4].payload["custom_user_ids"])
    }

    // Unity: EventTests.CustomIdAddedBeforeTheGroupIsDecidedIsOnTheFirstEvent
    @Test
    fun `custom id added before the group is decided is on the first event`() {
        cacheConfig(configA())
        newProcess()
        ABAssignment.addCustomUserId("device_unique_identifier", "abc")
        assertEquals(0, assignments().size)
        assertNotNull(ABAssignment.current)
        assertEquals(1, assignments().size)
        assertEquals("device_unique_identifier=abc", assignments()[0].payload["custom_user_ids"])

        ABAssignment.addCustomUserId("player", "p-1")
        assertEquals(2, assignments().size)
    }

    // Unity: EventTests.LostLinkEventIsRecoveredByTheNextDailyPing
    @Test
    fun `lost link event is recovered by the next daily ping`() {
        startSessionCached(configA())
        ABAssignment.addCustomUserId("device_unique_identifier", "abc")
        assertEquals(2, assignments().size)
        sink.sent.clear() // the change event was lost after sending (no cold start follows)
        clock.advance(DAY)
        ABAssignment.tick()
        assertEquals(1, assignments().size)
        val nextDay = assignments()[0]
        assertEquals("2026-10-17", nextDay.payload["activity_date_utc"])
        assertEquals("device_unique_identifier=abc", nextDay.payload["custom_user_ids"])
    }

    // Unity: EventTests.EmptyCustomIdIsRejected
    @Test
    fun `empty custom id is rejected`() {
        startSessionCached(configA())
        ABAssignment.addCustomUserId("player", "")
        ABAssignment.addCustomUserId(null, "x")
        assertEquals(1, assignments().size)
        assertEquals(2, errors.size)
    }

    // Unity: EventTests.ACustomIdThatDoesNotFitIsLeftOutWholeNeverCut
    @Test
    fun `a custom id that does not fit is left out whole, never cut`() {
        startSessionCached(configA())
        ABAssignment.addCustomUserId("long", "x".repeat(250))
        ABAssignment.addCustomUserId("player", "p-1")
        assertEquals("player=p-1", assignments()[2].payload["custom_user_ids"])
        assertTrue(
            errors.contains(
                "[ABAssignment] Custom user id \"long\" was left out of custom_user_ids: " +
                    "it does not fit in 200 characters with the other ids."
            )
        )
    }

    // Unity: EventTests.CustomIdsBeyondTwoHundredCharactersKeepEveryIncludedPairWhole
    @Test
    fun `custom ids beyond two hundred characters keep every included pair whole`() {
        startSessionCached(configA())
        val added = ArrayList<String>()
        for (i in 0 until 12) {
            val source = "source" + String.format(java.util.Locale.ROOT, "%02d", i)
            val id = "player-id-$i"
            ABAssignment.addCustomUserId(source, id)
            added.add("$source=$id")
        }
        val sent = assignments()[assignments().size - 1].payload["custom_user_ids"] as String
        assertTrue(sent.length <= EventValidation.MAX_STRING_LENGTH)
        assertFalse(sent.endsWith(EventValidation.TRUNCATION_SUFFIX))
        val pairs = sent.split(",")
        assertTrue("every sent pair is a whole added pair", added.containsAll(pairs))
        assertEquals("sorted by source, the first ones that fit", added.subList(0, pairs.size), pairs)
        assertTrue(errors.any { it.contains("\"source11\"") })
    }

    // Unity: EventTests.CustomUserIdsLengthBoundary (the four test cases)
    @Test
    fun `custom user ids length boundary`() {
        val cases = listOf(
            Triple("x", 198, true), // exactly 200 characters is kept
            Triple("x", 199, false), // 201 characters is left out
            Triple("=", 66, true), // escaped characters count after escaping (200)
            Triple("=", 67, false), // escaped characters count after escaping (203)
        )
        for ((character, count, kept) in cases) {
            val omitted = ArrayList<String>()
            val encoded = AssignmentEngine.encodeCustomIds(mapOf("a" to character.repeat(count)), omitted)
            if (kept) {
                assertEquals("$character x $count", 200, encoded.length)
                assertTrue(omitted.isEmpty())
            } else {
                assertEquals("$character x $count", "", encoded)
                assertEquals(listOf("a"), omitted)
            }
        }
    }

    // Unity: EventTests.CustomUserIdsCountTheSeparatorAndKeepLaterPairsThatFit
    @Test
    fun `custom user ids count the separator and keep later pairs that fit`() {
        val omitted = ArrayList<String>()
        var encoded = AssignmentEngine.encodeCustomIds(mapOf("a" to "x".repeat(98), "b" to "y".repeat(98)), omitted)
        assertEquals("100 + 1 + 100 is 201", "a=" + "x".repeat(98), encoded)
        assertEquals(listOf("b"), omitted)

        omitted.clear()
        encoded = AssignmentEngine.encodeCustomIds(
            mapOf("a" to "x".repeat(150), "b" to "y".repeat(60), "c" to "z".repeat(45)), omitted
        )
        assertEquals("a=" + "x".repeat(150) + ",c=" + "z".repeat(45), encoded)
        assertEquals(200, encoded.length)
        assertEquals(listOf("b"), omitted)
    }

    // ---- upliftConfigFetch ----

    // Unity: EventTests.SuccessfulFetchSendsReceivedWithLatency
    @Test
    fun `successful fetch sends received with latency`() {
        val result = startSessionCached(configA())
        clock.advance(2140)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(), null)
        val e = configFetches()[0]
        assertEquals(true, e.payload["rc_received"])
        assertEquals("success", e.payload["fetch_status"])
        assertEquals(2140L, e.payload["fetch_latency_ms"])
        assertEquals(result.sessionId, e.payload["session_id"])
        assertEquals("2026-10-16", e.payload["activity_date_utc"])
        assertFalse(e.payload.containsKey("error"))
    }

    // Unity: EventTests.FailedOutcomesAreDistinct
    @Test
    fun `failed outcomes are distinct`() {
        val cases = listOf(
            Triple(RemoteConfigStatus.SUCCESS, null, "missing"),
            Triple(RemoteConfigStatus.SUCCESS, "", "missing"),
            Triple(RemoteConfigStatus.FETCH_FAILED, null, "fetch_failed"),
            Triple(RemoteConfigStatus.ACTIVATION_FAILED, null, "activation_failed"),
            Triple(RemoteConfigStatus.SUCCESS, "{\"experiment_id\":\"x\"}", "invalid"),
        )
        for ((status, value, expected) in cases) {
            tearDownBase()
            setUpBase()
            startSession()
            ABAssignment.reportRemoteConfig(status, value, "some error")
            val e = configFetches()[0]
            assertEquals(false, e.payload["rc_received"])
            assertEquals(expected, e.payload["fetch_status"])
            assertTrue(e.payload.containsKey("error"))
            assertFalse(store.values.containsKey(AssignmentEngine.CONFIG_KEY))
        }
    }

    // Unity: EventTests.TimeoutAfterTenSecondsThenAtMostOneLateResult
    @Test
    fun `timeout after ten seconds then at most one late result`() {
        startSessionCached(configA())
        clock.advance(9999)
        ABAssignment.tick()
        assertEquals(0, configFetches().size)
        clock.advance(1)
        ABAssignment.tick()
        ABAssignment.tick()
        assertEquals(1, configFetches().size)
        assertEquals("timeout", configFetches()[0].payload["fetch_status"])

        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(), null)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(), null)
        assertEquals(2, configFetches().size)
        assertEquals("success", configFetches()[1].payload["fetch_status"])
        assertEquals("a late valid value is still cached", EXPERIMENT_B, startSession().experimentId)
    }

    // A process started in the background (a push, a job) starts the session at process start, but the fetch window
    // starts when the app first comes to the foreground. iOS: same rule and test. A Unity session starts only in a
    // foreground player, so it has no background start.
    @Test
    fun `fetch window starts at the first foreground`() {
        newProcess()
        clock.advance(60_000)
        ABAssignment.onApplicationResumed()
        ABAssignment.tick()
        assertEquals("no timeout when the app is opened", 0, configFetches().size)
        clock.advance(1_000)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        assertEquals(1, configFetches().size)
        assertEquals("success", configFetches()[0].payload["fetch_status"])
        assertEquals("latency from the first foreground", 1_000L, configFetches()[0].payload["fetch_latency_ms"])
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, ABAssignment.current!!.configSource)
    }

    // The timeout counts from the first foreground, and a later resume does not start it again. Unity:
    // EventTests.PauseAndResumeDoNotRestartTheFetchWindow; iOS: same test.
    @Test
    fun `timeout counts from the first foreground`() {
        newProcess()
        clock.advance(60_000)
        ABAssignment.onApplicationResumed()
        clock.advance(5_000)
        ABAssignment.onApplicationPaused()
        ABAssignment.onApplicationResumed()
        clock.advance(4_999)
        ABAssignment.tick()
        assertEquals(0, configFetches().size)
        clock.advance(1)
        ABAssignment.tick()
        assertEquals(1, configFetches().size)
        assertEquals("timeout", configFetches()[0].payload["fetch_status"])
        assertEquals(10_000L, configFetches()[0].payload["fetch_latency_ms"])
    }

    // Unity: EventTests.SecondFetchResultWithoutTimeoutSendsNoSecondEvent
    @Test
    fun `second fetch result without timeout sends no second event`() {
        startSessionCached(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "throttled")
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(), null)
        clock.advance(20_000)
        ABAssignment.tick()
        assertEquals(1, configFetches().size)
    }

    // ---- consent status ----

    // Unity: EventTests.EveryEventCarriesTheConsentStatusAtSendTime
    @Test
    fun `every event carries the consent status at send time`() {
        transport.autoStatus = 503
        startSessionCached(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        ABAssignment.reportAdsInit(AdsInitStage.SKIPPED_LOW_MEMORY)
        ABAssignment.setConsentStatus(ConsentStatus.GRANTED)
        transport.autoStatus = 202
        clock.advance(10 * MINUTE)
        ABAssignment.flushEvents()
        val events = transport.last.events
        assertEquals(3, events.size)
        for (e in events) {
            assertEquals(e.str("eventType"), "granted", e.obj("customPayload").str("consent_status"))
        }
        // The listener got each copy when the event was logged, before the status changed.
        for (e in sink.sent) {
            assertEquals(e.name, "unknown", e.payload["consent_status"])
        }
    }

    // Unity: EventTests.EventsAreSentWhateverTheConsentStatus
    @Test
    fun `events are sent whatever the consent status`() {
        newProcess()
        ABAssignment.setConsentStatus(ConsentStatus.DENIED)
        cacheConfig(configA())
        assertNotNull(ABAssignment.current)
        assertEquals(1, assignments().size)
        assertEquals("denied", assignments()[0].payload["consent_status"])
        assertNotEquals("consent never changes the group", Group.UNASSIGNED, ABAssignment.current!!.group)
    }

    // Unity: EventTests.ConsentStatusIsPersistedAndUnknownClearsIt
    @Test
    fun `consent status is persisted and unknown clears it`() {
        newProcess()
        ABAssignment.setConsentStatus(ConsentStatus.GRANTED)
        startSessionCached(configA())
        assertEquals("granted", assignments()[0].payload["consent_status"])

        ABAssignment.setConsentStatus(ConsentStatus.UNKNOWN)
        assertFalse(store.values.containsKey(AssignmentEngine.CONSENT_KEY))
        startSession()
        assertEquals("unknown", assignments()[1].payload["consent_status"])
    }

    // Unity: EventTests.OffThreadConsentStatusIsLoggedAndIgnored
    @Test
    fun `off-thread consent status is logged and ignored`() {
        startSessionCached(configA())
        thread { ABAssignment.setConsentStatus(ConsentStatus.GRANTED) }.join()
        assertEquals(1, errors.size)
        assertFalse(store.accessedFromOtherThread)
        clock.advance(DAY)
        ABAssignment.tick()
        assertEquals("unknown", assignments()[1].payload["consent_status"])
    }

    // ---- upliftAdsInit ----

    // Unity: EventTests.StartedThenSucceededSendsOneSuccess
    @Test
    fun `started then succeeded sends one success`() {
        setUserId(findUserId(EXPERIMENT_A, 5000, Group.METICA))
        val result = startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(3120)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)

        assertEquals(1, adsInits().size)
        val e = adsInits()[0]
        assertEquals(result.sessionId, e.payload["session_id"])
        assertEquals(EXPERIMENT_A, e.payload["experiment_id"])
        assertEquals(result.label, e.payload["group"])
        assertEquals("metica", e.payload["network"])
        assertEquals("success", e.payload["outcome"])
        assertEquals(3120L, e.payload["elapsed_ms"])
        assertEquals("TRIAL", e.payload["metica_internal_group"])
        assertEquals(false, e.payload["forced_holdout"])
    }

    // Unity: EventTests.ForcedHoldoutIsATypedBool
    @Test
    fun `forced holdout is a typed bool`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "HOLDOUT", true)
        assertEquals(true, adsInits()[0].payload["forced_holdout"])
    }

    // Unity: EventTests.StartedThenFailedSendsFailedWithError
    @Test
    fun `started then failed sends failed with error`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.FAILED, "init threw", "TRIAL", true)
        val e = adsInits()[0]
        assertEquals("failed", e.payload["outcome"])
        assertEquals("init threw", e.payload["error"])
        assertFalse("only recorded on success", e.payload.containsKey("metica_internal_group"))
        assertFalse(e.payload.containsKey("forced_holdout"))
    }

    // Unity: EventTests.PendingTimeoutAfterThirtySecondsThenExactlyOneLateOutcome
    @Test
    fun `pending timeout after thirty seconds then exactly one late outcome`() {
        setUserId(findUserId(EXPERIMENT_A, 5000, Group.METICA))
        startSessionCached(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, null, null)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(29_999)
        ABAssignment.tick()
        assertEquals(0, adsInits().size)
        clock.advance(1)
        ABAssignment.tick()
        ABAssignment.tick()
        assertEquals(1, adsInits().size)
        assertEquals("pending_timeout", adsInits()[0].payload["outcome"])
        assertEquals("metica", adsInits()[0].payload["network"])

        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)
        ABAssignment.reportAdsInit(AdsInitStage.FAILED, "late", null, null)
        assertEquals(2, adsInits().size)
        assertEquals("success", adsInits()[1].payload["outcome"])
    }

    // Unity: EventTests.SessionEndingBeforeAnOutcomeSendsNoAdsInitEvent
    @Test
    fun `session ending before an outcome sends no ads init event`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(5000)
        ABAssignment.tick()
        startSessionCached(configA()) // the app was killed; next cold start
        clock.advance(40_000)
        ABAssignment.tick()
        assertEquals(0, adsInits().size)
    }

    // Unity: EventTests.LowMemorySkipWithoutStartedIsReported
    @Test
    fun `low memory skip without started is reported`() {
        setUserId(findUserId(EXPERIMENT_A, 5000, Group.BASELINE))
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.SKIPPED_LOW_MEMORY)
        val e = adsInits()[0]
        assertEquals("skipped_low_memory", e.payload["outcome"])
        assertEquals("applovin", e.payload["network"])
        assertEquals(0L, e.payload["elapsed_ms"])
    }

    // Unity: EventTests.SkippedLowMemoryThenStartedThenSucceededSendsBothOutcomes
    @Test
    fun `skipped low memory then started then succeeded sends both outcomes`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SKIPPED_LOW_MEMORY)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(1500)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)

        assertEquals("skipped_low_memory must not block the real outcome", 2, adsInits().size)
        assertEquals("skipped_low_memory", adsInits()[0].payload["outcome"])
        assertEquals("success", adsInits()[1].payload["outcome"])
        assertEquals("elapsed is measured from the second Started", 1500L, adsInits()[1].payload["elapsed_ms"])
    }

    // Unity: EventTests.PendingTimeoutWorksForTheAttemptAfterSkippedLowMemory
    @Test
    fun `pending timeout works for the attempt after skipped low memory`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SKIPPED_LOW_MEMORY)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(29_999)
        ABAssignment.tick()
        assertEquals(1, adsInits().size)
        clock.advance(1)
        ABAssignment.tick()
        ABAssignment.tick()
        assertEquals("the retry attempt can time out", 2, adsInits().size)
        assertEquals("pending_timeout", adsInits()[1].payload["outcome"])
        assertEquals("the timeout counts from the second Started", 30_000L, adsInits()[1].payload["elapsed_ms"])
    }

    // Unity: EventTests.RepeatedLowMemorySkipsAllowOnlyOneRetry
    @Test
    fun `repeated low memory skips allow only one retry`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SKIPPED_LOW_MEMORY)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SKIPPED_LOW_MEMORY)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)

        assertEquals("one retry after the first skip, then nothing more", 2, adsInits().size)
        assertEquals("skipped_low_memory", adsInits()[0].payload["outcome"])
        assertEquals("skipped_low_memory", adsInits()[1].payload["outcome"])
    }

    // Unity: EventTests.StartedTwiceWithoutSkipIgnoresTheSecond
    @Test
    fun `started twice without skip ignores the second`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(1000)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(500)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)

        assertEquals(1, adsInits().size)
        assertEquals("elapsed counts from the first Started", 1500L, adsInits()[0].payload["elapsed_ms"])
        assertTrue(warnings.any { it.contains("Started was reported twice") })
    }

    // Unity: EventTests.StartedAfterFailedIsIgnored
    @Test
    fun `started after failed is ignored`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.FAILED, "init threw")
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)

        assertEquals("only a skip allows a new attempt", 1, adsInits().size)
        assertEquals("failed", adsInits()[0].payload["outcome"])
    }

    // Unity: EventTests.SecondOutcomeIsIgnored
    @Test
    fun `second outcome is ignored`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)

        assertEquals(1, adsInits().size)
        assertEquals("success", adsInits()[0].payload["outcome"])
    }

    // Unity: EventTests.SkipWithoutStartedThenStartedAndSucceededSendsBothOutcomes
    @Test
    fun `skip without started then started and succeeded sends both outcomes`() {
        startSessionCached(configA())
        ABAssignment.reportAdsInit(AdsInitStage.SKIPPED_LOW_MEMORY)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(700)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)

        assertEquals(2, adsInits().size)
        assertEquals("skipped_low_memory", adsInits()[0].payload["outcome"])
        assertEquals("success", adsInits()[1].payload["outcome"])
        assertEquals(700L, adsInits()[1].payload["elapsed_ms"])
    }

    // Unity: EventTests.OffThreadCallIsLoggedAndIgnored
    @Test
    fun `off-thread call is logged and ignored`() {
        startSessionCached(configA())
        thread { ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED) }.join()
        assertEquals(0, adsInits().size)
        assertEquals(1, errors.size)
        assertTrue(errors[0].contains("main thread"))
        assertFalse(store.accessedFromOtherThread)

        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED)
        assertEquals(1, adsInits().size)
    }

    // Unity: EventTests.AssignedGroupIsOnAdsInitEventsUnderKillSwitch
    @Test
    fun `assigned group is on ads init events under kill switch`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.METICA)
        setUserId(user)
        startSessionCached(configA(false))
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED)
        assertEquals("metica", adsInits()[0].payload["group"])
        assertEquals("applovin", adsInits()[0].payload["network"])
        assertEquals(false, assignments()[0].payload["metica_route"])
    }
}
