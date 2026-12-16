package com.metica.abassignment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

// Port of the Unity package's Tests/Editor/ClientIdTests.cs.
internal class ClientIdTest : AssignmentTestBase() {

    private fun mappings(): List<SentEvent> = sink.named(AssignmentEngine.CUSTOM_ID_MAPPING_EVENT)

    private fun sentNamed(eventName: String): List<Map<String, Any?>> =
        transport.allEvents().filter { it["eventType"] == eventName }

    /** A new initialized process in client-managed mode; nothing decided yet. */
    private fun newClientManagedProcess() {
        newProcess()
        ABAssignment.setAssignmentMode(AssignmentMode.CLIENT_MANAGED)
    }

    // ---- log lines ----

    // Unity: ClientIdTests.LogsNeverContainPlayerIdsOrRequestContents
    @Test
    fun `logs never contain player ids or request contents`() {
        setUserId("stable-user-7")
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.METICA, null)
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        ABAssignment.reportCustomId("custom-id-9", "login")
        startSessionCached(configA())
        ABAssignment.addCustomUserId("device", "linked-id-3")
        platform = null
        startSession()

        assertTrue(
            infos.contains(
                "[ABAssignment] Client-managed group metica, experiment \"\", provider user id not known yet"
            )
        )
        assertTrue(infos.contains("[ABAssignment] Provider user id reported; sending upliftAssignment with it."))
        val bucket = ABAssignment.current!!.bucket
        assertTrue(infos.any { it.startsWith("[ABAssignment] Group ") && it.endsWith("bucket $bucket") })
        val postPrefix =
            "[ABAssignment] POST https://api-global-gateway.prod-eu.metica.com/ingest/v1/events, 1 event(s): "
        assertTrue(infos.any { it.startsWith(postPrefix) })
        assertTrue(infos.contains("[ABAssignment] Not sent on this platform: 1 event(s): upliftAssignment"))
        val all = infos + warnings + errors
        for (id in listOf("stable-user-7", PROVIDER_ID, "custom-id-9", "linked-id-3", "userId=", "customPayload")) {
            assertFalse("$id must not be in any log line", all.any { it.contains(id) })
        }
    }

    // ---- reportCustomId: upliftCustomIdMapping ----

    // Unity: ClientIdTests.CustomIdSendsOneMappingEventWithDocumentedFieldsAndEnvelope
    @Test
    fun `custom id sends one mapping event with documented fields and envelope`() {
        newProcess()
        val userId = ABAssignment.userId!!
        ABAssignment.reportCustomId("player-42", "login")

        assertEquals(1, sink.sent.size)
        val e = mappings()[0]
        assertEquals(userId, e.payload["assignment_user_id"])
        assertEquals("player-42", e.payload["custom_id"])
        assertEquals("login", e.payload["custom_id_source"])
        assertEquals(32, (e.payload["session_id"] as String).length)
        assertNotEquals(userId, e.payload["session_id"])
        assertEquals("2026-10-16", e.payload["activity_date_utc"])
        assertEquals("unknown", e.payload["consent_status"])
        assertEquals("no group, experiment or other fields", 6, e.payload.size)

        val sent = sentNamed("upliftCustomIdMapping")[0]
        assertEquals("the event user is the generated id, not the custom id", userId, sent.str("userId"))
        assertEquals(36, sent.str("eventId")!!.length)
        assertEquals(1792144800000L, sent.long("eventTime"))
        assertEquals("player-42", sent.obj("customPayload").str("custom_id"))
        assertEquals(userId, sent.obj("customPayload").str("assignment_user_id"))
        assertTrue(transport.last.url.contains("userId=$userId"))
    }

    // Unity: ClientIdTests.CustomIdDoesNotDecideTheGroupAndALaterFirebaseValueStillApplies
    @Test
    fun `custom id does not decide the group and a later firebase value still applies`() {
        newProcess()
        ABAssignment.reportCustomId("player-42")
        assertNull(ABAssignment.tryGetCurrent())
        assertEquals(0, assignments().size)
        assertFalse(mappings()[0].payload.containsKey("custom_id_source"))

        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, ABAssignment.current!!.configSource)
        assertEquals(1, assignments().size)
        assertFalse("not stored like addCustomUserId", assignments()[0].payload.containsKey("custom_user_ids"))
    }

    // Unity: ClientIdTests.CustomIdBeforeInitializeIsQueuedAndSentOnInitialize
    @Test
    fun `custom id before initialize is queued and sent on initialize`() {
        newBareProcess()
        ABAssignment.addEventLoggedListener(sink)
        ABAssignment.reportCustomId("player-42", "login")
        assertEquals(1, mappings().size)
        assertEquals(0, transport.requests.size)

        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY))
        val sent = sentNamed("upliftCustomIdMapping")[0]
        assertEquals(ABAssignment.userId, sent.str("userId"))
        assertEquals(ABAssignment.userId, sent.obj("customPayload").str("assignment_user_id"))
    }

    // Unity: ClientIdTests.LateCustomIdCarriesTheSameStableUserIdInEverySession
    @Test
    fun `late custom id carries the same stable user id in every session`() {
        val first = startSessionCached(configA())
        clock.advance(20 * MINUTE)
        ABAssignment.reportCustomId("player-42", "login")
        assertEquals(first.userId, mappings()[0].payload["assignment_user_id"])
        assertEquals(first.sessionId, mappings()[0].payload["session_id"])
        assertEquals("no extra upliftAssignment", 1, assignments().size)

        val second = startSession()
        ABAssignment.reportCustomId("player-42", "login")
        assertEquals("the same pair is sent again in a new session", 2, mappings().size)
        assertEquals(first.userId, mappings()[1].payload["assignment_user_id"])
        assertEquals(second.sessionId, mappings()[1].payload["session_id"])
    }

    // Unity: ClientIdTests.SamePairIsSentOncePerSessionAndADifferentPairAgain
    @Test
    fun `same pair is sent once per session and a different pair again`() {
        newProcess()
        ABAssignment.reportCustomId("player-42", "login")
        ABAssignment.reportCustomId("player-42", "login")
        assertEquals(1, mappings().size)
        ABAssignment.reportCustomId("player-43", "login")
        ABAssignment.reportCustomId("player-43", "game_center")
        ABAssignment.reportCustomId("player-43")
        assertEquals(4, mappings().size)
        assertEquals(0, errors.size)
    }

    // Unity: ClientIdTests.BlankCustomIdOrSourceIsRejected
    @Test
    fun `blank custom id or source is rejected`() {
        val cases = listOf<Pair<String?, String?>>(
            null to null,
            "" to null,
            "   " to null,
            "player-42" to "",
            "player-42" to " ",
        )
        for ((customId, source) in cases) {
            tearDownBase()
            setUpBase()
            newProcess()
            ABAssignment.reportCustomId(customId, source)
            assertEquals("$customId/$source", 0, sink.sent.size)
            assertEquals("$customId/$source", 1, errors.size)
            assertNull(ABAssignment.tryGetCurrent())
        }
    }

    // Unity: ClientIdTests.CustomIdLongerThanTheStringCapIsRejectedNotCut
    @Test
    fun `custom id longer than the string cap is rejected not cut`() {
        newProcess()
        ABAssignment.reportCustomId("a".repeat(201))
        ABAssignment.reportCustomId("player-42", "s".repeat(201))
        assertEquals(0, sink.sent.size)
        assertEquals(2, errors.size)
        ABAssignment.reportCustomId("a".repeat(200))
        assertEquals("a".repeat(200), mappings()[0].payload["custom_id"])
    }

    // Unity: ClientIdTests.OffThreadCustomIdIsLoggedAndIgnored
    @Test
    fun `off-thread custom id is logged and ignored`() {
        newProcess()
        assertNotNull(ABAssignment.userId)
        thread { ABAssignment.reportCustomId("player-42") }.join()
        assertEquals(0, sink.sent.size)
        assertEquals(1, errors.size)
        assertFalse(store.accessedFromOtherThread)
    }

    // Unity: ClientIdTests.CustomIdIsRejectedWhenTheGeneratedIdIsMissing
    @Test
    fun `custom id is rejected when the generated id is missing`() {
        store.throwOnKey = AssignmentEngine.USER_ID_KEY
        newProcess()
        errors.clear()
        ABAssignment.reportCustomId("player-42")
        assertEquals(0, mappings().size)
        assertEquals(1, errors.size)
    }

    // ---- client-managed mode ----

    // Unity: ClientIdTests.ClientReportSendsOneAssignmentWithBothIdsInSeparateFields
    @Test
    fun `client report sends one assignment with both ids in separate fields`() {
        newClientManagedProcess()
        val userId = ABAssignment.userId!!
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID, "studio_test_1")

        assertEquals(1, sink.sent.size)
        val e = assignments()[0]
        assertEquals("studio_test_1", e.payload["experiment_id"])
        assertEquals("metica", e.payload["group"])
        assertEquals(true, e.payload["metica_route"])
        assertEquals("client_managed", e.payload["config_source"])
        assertEquals(PROVIDER_ID, e.payload["provider_user_id"])
        assertEquals(userId, e.payload["assignment_user_id"])
        assertEquals("2026-10-16", e.payload["activity_date_utc"])
        assertFalse(e.payload.containsKey("metica_percentage"))
        assertFalse(e.payload.containsKey("bucketing_experiment_id"))
        assertFalse(e.payload.containsKey("bucket"))
        assertFalse(e.payload.containsKey("error"))

        val sent = sentNamed("upliftAssignment")[0]
        assertEquals("the provider id never replaces the event user", userId, sent.str("userId"))
        assertEquals(PROVIDER_ID, sent.obj("customPayload").str("provider_user_id"))

        val current = ABAssignment.current!!
        assertEquals(Group.METICA, current.group)
        assertTrue(current.runMetica)
        assertEquals(AssignmentResult.SOURCE_CLIENT_MANAGED, current.configSource)
        assertEquals(userId, current.userId)
        assertEquals(e.payload["session_id"], current.sessionId)
        assertEquals("metica|LevelEnd", ABAssignment.tagPlacement("LevelEnd"))
    }

    // Unity: ClientIdTests.ClientReportWithoutExperimentSendsAnEmptyExperimentId
    @Test
    fun `client report without experiment sends an empty experiment id`() {
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.BASELINE, PROVIDER_ID)
        assertEquals("", assignments()[0].payload["experiment_id"])
        assertEquals("baseline", assignments()[0].payload["group"])
        assertEquals(false, assignments()[0].payload["metica_route"])
        assertFalse(ABAssignment.current!!.runMetica)
    }

    // Unity: ClientIdTests.BeforeTheReportNothingDecidesOrSendsTheGroup
    @Test
    fun `before the report nothing decides or sends the group`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.METICA)
        setUserId(user)
        cacheConfig(configA())
        val cached = store.values[AssignmentEngine.CONFIG_KEY]
        newClientManagedProcess()

        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(), null)
        val pending = ABAssignment.current!!
        assertEquals(Group.UNASSIGNED, pending.group)
        assertEquals(AssignmentResult.SOURCE_CLIENT_MANAGED_PENDING, pending.configSource)
        assertEquals(user, pending.userId)
        assertEquals("unassigned|LevelEnd", ABAssignment.tagPlacement("LevelEnd"))
        assertNull(ABAssignment.tryGetCurrent())
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(40_000)
        ABAssignment.tick()
        clock.advance(DAY)
        ABAssignment.tick()
        ABAssignment.onApplicationResumed()

        assertEquals("no assignment, fetch timeout or ads-init event", 0, sink.sent.size)
        assertEquals("the Firebase value is not cached", cached, store.values[AssignmentEngine.CONFIG_KEY])
        assertFalse(store.values.containsKey(AssignmentEngine.ENROLLMENT_KEY))
        assertEquals(0, errors.size)

        // The cache would put this user in Metica; the game's choice is reported as given.
        ABAssignment.reportClientAssignment(Group.BASELINE, PROVIDER_ID)
        assertEquals(1, assignments().size)
        assertEquals("baseline", assignments()[0].payload["group"])
        assertEquals(Group.BASELINE, ABAssignment.current!!.group)
    }

    // Unity: ClientIdTests.OutcomeBeforeAnyReportIsRejectedAndAcceptedAfterIt
    @Test
    fun `outcome before any report is rejected and accepted after it`() {
        newClientManagedProcess()
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(2500)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)
        assertEquals("an outcome cannot be sent without a group", 0, sink.sent.size)
        assertEquals(1, errors.size)

        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)
        assertEquals(1, adsInits().size)
        assertEquals(2500L, adsInits()[0].payload["elapsed_ms"])
    }

    // Unity: ClientIdTests.MeticaRouteReportsTheGroupFirstAndTheIdWhenInitReturnsIt
    @Test
    fun `metica route reports the group first and the id when init returns it`() {
        newClientManagedProcess()
        // The Metica SDK user id is known only in the init response: report the group without it.
        ABAssignment.reportClientAssignment(Group.METICA, null)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(2500)
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)

        assertEquals(2, assignments().size)
        assertFalse("never a placeholder id", assignments()[0].payload.containsKey("provider_user_id"))
        assertEquals(ABAssignment.userId, assignments()[0].payload["assignment_user_id"])
        assertEquals(PROVIDER_ID, assignments()[1].payload["provider_user_id"])
        assertEquals(assignments()[0].payload["session_id"], assignments()[1].payload["session_id"])
        assertEquals(1, adsInits().size)
        val e = adsInits()[0]
        assertEquals("metica", e.payload["group"])
        assertEquals("metica", e.payload["network"])
        assertEquals("success", e.payload["outcome"])
        assertEquals(2500L, e.payload["elapsed_ms"])
        assertEquals("TRIAL", e.payload["metica_internal_group"])
        assertEquals(0, errors.size)
    }

    // Unity: ClientIdTests.MeticaInitThatNeverAnswersStillSendsTheGroupAndTheTimeout
    @Test
    fun `metica init that never answers still sends the group and the timeout`() {
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.METICA, null)
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(31_000)
        ABAssignment.tick()
        assertEquals(1, assignments().size)
        assertFalse(assignments()[0].payload.containsKey("provider_user_id"))
        assertEquals("pending_timeout", adsInits()[0].payload["outcome"])
        assertEquals("metica", adsInits()[0].payload["group"])
    }

    // Unity: ClientIdTests.BaselineRouteReportsBeforeInitAndTheAutomaticFlowIsNotUsed
    @Test
    fun `baseline route reports before init and the automatic flow is not used`() {
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.BASELINE, "max-user-1")
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        ABAssignment.reportAdsInit(AdsInitStage.FAILED, "MAX failed")
        assertEquals(1, assignments().size)
        assertEquals("applovin", adsInits()[0].payload["network"])
        assertEquals("failed", adsInits()[0].payload["outcome"])
        assertEquals(0, configFetches().size)
    }

    // Unity: ClientIdTests.AdsInitTimeoutWaitsForTheReport
    @Test
    fun `ads init timeout waits for the report`() {
        newClientManagedProcess()
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        clock.advance(31_000)
        ABAssignment.tick()
        assertEquals(0, sink.sent.size)

        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        ABAssignment.tick()
        assertEquals(1, adsInits().size)
        assertEquals("pending_timeout", adsInits()[0].payload["outcome"])
        assertEquals("metica", adsInits()[0].payload["group"])
    }

    // Unity: ClientIdTests.RepeatedReportsAndIdentityChanges
    @Test
    fun `repeated reports and identity changes`() {
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID, "studio_test_1")
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID, "studio_test_1")
        assertEquals("a retried report sends nothing", 1, assignments().size)

        ABAssignment.reportClientAssignment(Group.METICA, "metica-sdk-user-2", "studio_test_1")
        assertEquals("a new provider id sends one more", 2, assignments().size)
        assertEquals("metica-sdk-user-2", assignments()[1].payload["provider_user_id"])
        assertEquals(assignments()[0].payload["assignment_user_id"], assignments()[1].payload["assignment_user_id"])
        ABAssignment.reportClientAssignment(Group.METICA, null, "studio_test_1")
        assertEquals("null never clears a known id", 2, assignments().size)
        assertEquals("metica-sdk-user-2", assignments()[1].payload["provider_user_id"])
        assertEquals(0, errors.size)

        ABAssignment.reportClientAssignment(Group.BASELINE, "metica-sdk-user-2", "studio_test_1")
        ABAssignment.reportClientAssignment(Group.METICA, "metica-sdk-user-2", "studio_test_2")
        ABAssignment.reportClientAssignment(Group.METICA, "metica-sdk-user-2")
        assertEquals(2, assignments().size)
        assertEquals(3, errors.size)
        assertEquals("never overwritten", Group.METICA, ABAssignment.current!!.group)
        assertEquals("studio_test_1", ABAssignment.current!!.experimentId)
    }

    // Unity: ClientIdTests.DayChangeResendsTheReportedGroupWithTheLatestProviderId
    @Test
    fun `day change resends the reported group with the latest provider id`() {
        clock.utcNowMs = utc(16, 23, 50)
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.BASELINE, PROVIDER_ID)
        ABAssignment.reportClientAssignment(Group.BASELINE, "max-user-2")
        clock.advance(20 * MINUTE)
        ABAssignment.tick()
        ABAssignment.tick()
        assertEquals(3, assignments().size)
        val nextDay = assignments()[2]
        assertEquals("2026-10-17", nextDay.payload["activity_date_utc"])
        assertEquals("client_managed", nextDay.payload["config_source"])
        assertEquals("max-user-2", nextDay.payload["provider_user_id"])
        assertEquals(assignments()[0].payload["session_id"], nextDay.payload["session_id"])
    }

    // Unity: ClientIdTests.DayChangeBeforeTheProviderIdIsKnownSendsNoProviderId
    @Test
    fun `day change before the provider id is known sends no provider id`() {
        clock.utcNowMs = utc(16, 23, 50)
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.METICA, null)
        clock.advance(20 * MINUTE)
        ABAssignment.tick()
        assertEquals(2, assignments().size)
        assertEquals("2026-10-17", assignments()[1].payload["activity_date_utc"])
        assertFalse(assignments()[1].payload.containsKey("provider_user_id"))
        assertEquals(ABAssignment.userId, assignments()[1].payload["assignment_user_id"])
    }

    // Unity: ClientIdTests.ModeIsPerSessionAndANewSessionNeedsANewReport
    @Test
    fun `mode is per session and a new session needs a new report`() {
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)

        cacheConfig(configA())
        val automatic = startSession()
        assertEquals("not persisted", AssignmentResult.SOURCE_CACHED_REMOTE, automatic.configSource)

        newClientManagedProcess()
        assertEquals(AssignmentResult.SOURCE_CLIENT_MANAGED_PENDING, ABAssignment.current!!.configSource)
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        assertEquals(3, assignments().size)
        assertEquals(automatic.userId, assignments()[2].payload["assignment_user_id"])
    }

    // Unity: ClientIdTests.ClientReportBeforeInitializeIsQueuedAndSentOnInitialize
    @Test
    fun `client report before initialize is queued and sent on initialize`() {
        newBareProcess()
        ABAssignment.setAssignmentMode(AssignmentMode.CLIENT_MANAGED)
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        assertEquals(0, transport.requests.size)
        assertEquals("initialize not called yet", 1, warnings.size)

        ABAssignment.initialize(NO_CONTEXT, ABAssignmentOptions(APP_ID, API_KEY))
        val sent = sentNamed("upliftAssignment")[0]
        assertEquals(ABAssignment.userId, sent.str("userId"))
        assertEquals(PROVIDER_ID, sent.obj("customPayload").str("provider_user_id"))
    }

    // Unity: ClientIdTests.ModeChangeAfterTheGroupIsDecidedIsRejected
    @Test
    fun `mode change after the group is decided is rejected`() {
        cacheConfig(configA())
        val automatic = startSession()
        ABAssignment.setAssignmentMode(AssignmentMode.CLIENT_MANAGED)
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        assertEquals(2, errors.size)
        assertSame(automatic, ABAssignment.current)
        assertEquals(1, assignments().size)

        ABAssignment.setAssignmentMode(AssignmentMode.AUTOMATIC)
        assertEquals("setting the mode in effect is not an error", 2, errors.size)
    }

    // Unity: ClientIdTests.ClientModeCanBeSwitchedBackBeforeAnyReport
    @Test
    fun `client mode can be switched back before any report`() {
        newClientManagedProcess()
        ABAssignment.setAssignmentMode(AssignmentMode.AUTOMATIC)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, ABAssignment.current!!.configSource)
        assertEquals(1, configFetches().size)
    }

    // Unity: ClientIdTests.ReportWithoutClientManagedModeIsRejected
    @Test
    fun `report without client-managed mode is rejected`() {
        newProcess()
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        assertEquals(1, errors.size)
        assertEquals(0, sink.sent.size)
        assertNull(ABAssignment.tryGetCurrent())
    }

    // Unity: ClientIdTests.UnknownModeIsRejected is not ported: AssignmentMode is a Kotlin enum, so a value outside it
    // cannot be passed.

    // Unity: ClientIdTests.InvalidReportIsRejectedAndALaterValidOneWorks (without the (Group)7 case, which a Kotlin
    // enum cannot hold)
    @Test
    fun `invalid report is rejected and a later valid one works`() {
        val cases = listOf<Triple<Group, String?, String?>>(
            Triple(Group.UNASSIGNED, PROVIDER_ID, null),
            Triple(Group.METICA, "", null),
            Triple(Group.METICA, "  ", null),
            Triple(Group.METICA, PROVIDER_ID, ""),
            Triple(Group.METICA, PROVIDER_ID, " "),
        )
        for ((group, providerUserId, experimentId) in cases) {
            tearDownBase()
            setUpBase()
            newClientManagedProcess()
            ABAssignment.reportClientAssignment(group, providerUserId, experimentId)
            assertEquals("$group/$providerUserId/$experimentId", 0, sink.sent.size)
            assertEquals(1, errors.size)
            assertNull(ABAssignment.tryGetCurrent())

            ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
            assertEquals(1, assignments().size)
        }
    }

    // Unity: ClientIdTests.ProviderIdLongerThanTheStringCapIsRejected
    @Test
    fun `provider id longer than the string cap is rejected`() {
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.METICA, "p".repeat(201))
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID, "e".repeat(201))
        assertEquals(0, sink.sent.size)
        assertEquals(2, errors.size)
    }

    // Unity: ClientIdTests.OffThreadClientCallsAreLoggedAndIgnored
    @Test
    fun `off-thread client calls are logged and ignored`() {
        newProcess()
        assertNotNull(ABAssignment.userId)
        thread {
            ABAssignment.setAssignmentMode(AssignmentMode.CLIENT_MANAGED)
            ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        }.join()
        assertEquals(2, errors.size)
        assertEquals(0, sink.sent.size)
        assertFalse(store.accessedFromOtherThread)
    }

    // Unity: ClientIdTests.DebugOverrideDoesNotChangeTheClientRoute
    @Test
    fun `debug override does not change the client route`() {
        ABAssignment.setDebugOverride(Group.METICA)
        newClientManagedProcess()
        ABAssignment.reportClientAssignment(Group.BASELINE, PROVIDER_ID)
        assertFalse(ABAssignment.current!!.runMetica)
    }

    // Unity: ClientIdTests.CustomIdsWorkTheSameInClientManagedMode
    @Test
    fun `custom ids work the same in client-managed mode`() {
        newClientManagedProcess()
        ABAssignment.reportCustomId("player-42", "login")
        ABAssignment.addCustomUserId("login", "player-42")
        assertEquals("addCustomUserId waits for the group", 1, sink.sent.size)
        ABAssignment.reportClientAssignment(Group.METICA, PROVIDER_ID)
        assertEquals("login=player-42", assignments()[0].payload["custom_user_ids"])
        assertEquals(mappings()[0].payload["assignment_user_id"], assignments()[0].payload["assignment_user_id"])
    }

    // ---- automatic mode is unchanged ----

    // Unity: ClientIdTests.AutomaticAssignmentHasNoClientFields
    @Test
    fun `automatic assignment has no client fields`() {
        startSessionCached(configA())
        ABAssignment.reportCustomId("player-42")
        assertEquals(1, assignments().size)
        assertFalse(assignments()[0].payload.containsKey("provider_user_id"))
        assertFalse(assignments()[0].payload.containsKey("assignment_user_id"))
        assertTrue(assignments()[0].payload.containsKey("metica_percentage"))
    }

    private companion object {
        const val PROVIDER_ID = "metica-sdk-user-1"
    }
}
