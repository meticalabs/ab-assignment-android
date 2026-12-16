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

// Port of the Unity package's Tests/Editor/AssignmentTests.cs.
internal class AssignmentTest : AssignmentTestBase() {

    // ---- user id ----

    // Unity: AssignmentTests.FirstRunGeneratesAndPersistsUserId
    @Test
    fun `first run generates and persists user id`() {
        val first = startSession(configA())
        assertEquals(32, first.userId.length)
        assertEquals(first.userId, store.values[AssignmentEngine.USER_ID_KEY])

        val second = startSession()
        assertEquals(first.userId, second.userId)
        assertNotEquals(first.sessionId, second.sessionId)
    }

    // Unity: AssignmentTests.UserIdIsAvailableWithoutDecidingTheGroup
    @Test
    fun `user id is available without deciding the group`() {
        newProcess()
        val userId = ABAssignment.userId!!
        assertEquals(32, userId.length)
        assertNull(ABAssignment.tryGetCurrent())
        assertEquals(0, assignments().size)

        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        val result = ABAssignment.current!!
        assertEquals(userId, result.userId)
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, result.configSource)
    }

    // Unity: AssignmentTests.NewInstallGetsNewUserIdAndIndependentDraw
    @Test
    fun `new install gets new user id and independent draw`() {
        val first = startSession(configA())
        store = FakeStore() // reinstall clears the stored values
        val reinstalled = startSession(configA())
        assertNotEquals(first.userId, reinstalled.userId)
        assertEquals(Bucketing.bucket(EXPERIMENT_A, reinstalled.userId), reinstalled.bucket)
    }

    // ---- when the group is decided ----

    // Unity: AssignmentTests.FirstSessionIsAssignedFromAValueThatArrivesBeforeTheGroupIsNeeded
    @Test
    fun `first session is assigned from a value that arrives before the group is needed`() {
        val result = startSession(configA())
        assertEquals(EXPERIMENT_A, result.experimentId)
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, result.configSource)
        assertEquals(5000, result.meticaPercentageBasisPoints)
        assertTrue(result.enabled)
        assertTrue(result.isNewAssignment)

        val next = startSession()
        assertEquals(AssignmentResult.SOURCE_CACHED_REMOTE, next.configSource)
        assertEquals(result.group, next.group)
        assertFalse(next.isNewAssignment)
    }

    // Unity: AssignmentTests.FirstSessionIsUnassignedWhenTheGroupIsNeededBeforeAnyValue
    @Test
    fun `first session is unassigned when the group is needed before any value`() {
        val result = startSession()
        assertEquals(Group.UNASSIGNED, result.group)
        assertEquals("unassigned", result.label)
        assertEquals(AssignmentResult.SOURCE_UNASSIGNED_WAITING, result.configSource)
        assertFalse(result.runMetica)
        assertEquals("", result.experimentId)
        assertEquals(-1, result.bucket)
        assertEquals(32, result.userId.length)
        assertEquals("unassigned|AdBreak", ABAssignment.tagPlacement("AdBreak"))

        // The value arrives later in the same session: the group stays fixed; it applies next session.
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        assertSame(result, ABAssignment.current)
        assertEquals(Group.UNASSIGNED, ABAssignment.current!!.group)

        val next = startSession()
        assertEquals(EXPERIMENT_A, next.experimentId)
        assertEquals(AssignmentResult.SOURCE_CACHED_REMOTE, next.configSource)
    }

    // Unity: AssignmentTests.OfflineInstallStaysUnassignedUntilAValueArrivesInTime
    @Test
    fun `offline install stays unassigned until a value arrives in time`() {
        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(AssignmentResult.SOURCE_UNASSIGNED_WAITING, ABAssignment.current!!.configSource)

        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(Group.UNASSIGNED, ABAssignment.current!!.group)

        val online = startSession(configA())
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, online.configSource)
        assertEquals(EXPERIMENT_A, online.experimentId)
    }

    // Unity: AssignmentTests.AFreshValueBeforeTheGroupIsNeededWinsOverTheCache
    @Test
    fun `a fresh value before the group is needed wins over the cache`() {
        startSession(configA())
        val result = startSession(configB())
        assertEquals(EXPERIMENT_B, result.experimentId)
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, result.configSource)
    }

    // Unity: AssignmentTests.ReportingTheFetchDoesNotDecideTheGroup
    @Test
    fun `reporting the fetch does not decide the group`() {
        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(0, assignments().size)
        assertEquals(1, configFetches().size)
        assertNull(ABAssignment.tryGetCurrent())

        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        val decided = ABAssignment.tryGetCurrent()
        assertNotNull(decided)
        assertEquals(AssignmentResult.SOURCE_UNASSIGNED_WAITING, decided!!.configSource)
        assertEquals(1, assignments().size)
    }

    // Unity: AssignmentTests.TagPlacementDecidesTheGroupOnFirstUse
    @Test
    fun `tag placement decides the group on first use`() {
        setUserId(findUserId(EXPERIMENT_A, 5000, Group.METICA))
        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        assertEquals("metica|MissionComplete", ABAssignment.tagPlacement("MissionComplete"))
        assertNotNull(ABAssignment.tryGetCurrent())
    }

    // Unity: AssignmentTests.EveryReadReturnsTheSameSession
    @Test
    fun `every read returns the same session`() {
        val first = startSession(configA())
        assertSame(first, ABAssignment.current)
        assertEquals(1, assignments().size)
    }

    // Unity: AssignmentTests.StorageFailureIsUnassignedWithAnError
    @Test
    fun `storage failure is unassigned with an error`() {
        store.throwOnKey = AssignmentEngine.USER_ID_KEY
        val result = startSession(configA())
        assertEquals(Group.UNASSIGNED, result.group)
        assertEquals(AssignmentResult.SOURCE_UNASSIGNED_ERROR, result.configSource)
        assertTrue(errors.isNotEmpty())
    }

    // ---- determinism, cache and experiments ----

    // Unity: AssignmentTests.GroupIsAPureFunctionOfUserAndExperiment
    @Test
    fun `group is a pure function of user and experiment`() {
        setUserId("user-1")
        val first = startSession(configA())
        assertEquals(Bucketing.bucket(EXPERIMENT_A, "user-1"), first.bucket)
        assertEquals(Bucketing.groupFor(first.bucket, 5000), first.group)
        assertEquals(first.group == Group.METICA, first.runMetica)

        store.values.remove(AssignmentEngine.ENROLLMENT_KEY)
        val again = startSession(configA())
        assertEquals(first.group, again.group)
        assertEquals(first.bucket, again.bucket)
        assertTrue(again.isNewAssignment)
    }

    // Unity: AssignmentTests.ValueReceivedAfterTheGroupIsDecidedAppliesFromTheNextSession
    @Test
    fun `value received after the group is decided applies from the next session`() {
        startSession(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(), null)
        assertEquals("no change mid-session", EXPERIMENT_A, ABAssignment.current!!.experimentId)

        val next = startSession()
        assertEquals(EXPERIMENT_B, next.experimentId)
        assertEquals(AssignmentResult.SOURCE_CACHED_REMOTE, next.configSource)
        assertEquals(9000, next.meticaPercentageBasisPoints)
        assertTrue(next.isNewAssignment)
    }

    // Unity: AssignmentTests.MissingFailedOrInvalidBeforeTheGroupIsNeededUsesTheCache
    @Test
    fun `missing, failed or invalid before the group is needed uses the cache`() {
        val cases = listOf(
            RemoteConfigStatus.SUCCESS to null,
            RemoteConfigStatus.FETCH_FAILED to null,
            RemoteConfigStatus.ACTIVATION_FAILED to null,
            RemoteConfigStatus.SUCCESS to
                "{\"experiment_id\":\"studio_mygame-20261021-10\",\"metica_percentage\":20,\"enabled\":true}",
            RemoteConfigStatus.SUCCESS to "not json",
        )
        for ((status, value) in cases) {
            tearDownBase()
            setUpBase()
            cacheConfig(configB())
            newProcess()
            ABAssignment.reportRemoteConfig(status, value, "error")
            val result = ABAssignment.current!!
            assertEquals("$status $value", EXPERIMENT_B, result.experimentId)
            assertEquals(AssignmentResult.SOURCE_CACHED_REMOTE, result.configSource)
            assertEquals("the cache is unchanged", EXPERIMENT_B, startSession().experimentId)
        }
    }

    // Unity: AssignmentTests.InvalidValueWithoutCacheLeavesTheSessionUnassigned
    @Test
    fun `invalid value without cache leaves the session unassigned`() {
        val result = startSession("{\"experiment_id\":\"bad\"}")
        assertEquals(Group.UNASSIGNED, result.group)
        assertEquals(AssignmentResult.SOURCE_UNASSIGNED_WAITING, result.configSource)
        assertEquals("invalid", configFetches()[0].payload["fetch_status"])
        assertTrue(warnings.isNotEmpty())
    }

    // Unity: AssignmentTests.UnreadableCacheIsIgnored
    @Test
    fun `unreadable cache is ignored`() {
        store.values[AssignmentEngine.CONFIG_KEY] = "{garbage"
        assertEquals(AssignmentResult.SOURCE_UNASSIGNED_WAITING, startSession().configSource)
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, startSession(configA()).configSource)
    }

    // Unity: AssignmentTests.CachedValueAppliesNextSessionEvenOffline
    @Test
    fun `cached value applies next session even offline`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.METICA)
        setUserId(user)
        val one = startSession(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(false), null)

        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        val two = ABAssignment.current!!
        assertEquals(EXPERIMENT_B, two.experimentId)
        assertEquals(Bucketing.groupFor(Bucketing.bucket(EXPERIMENT_B, user), 9000), two.group)
        assertTrue(one.runMetica)
        assertFalse("kill switch in B", two.runMetica)
        assertEquals(false, assignments()[1].payload["metica_route"])
    }

    // Unity: AssignmentTests.RampKeepsTheBucketAndMovesOnlyBaselineBelowTheNewShare
    @Test
    fun `ramp keeps the bucket and moves only baseline below the new share`() {
        val cases = listOf(
            Group.METICA to Group.METICA,
            Group.BASELINE to Group.METICA,
            Group.BASELINE to Group.BASELINE,
        )
        for ((before, after) in cases) {
            tearDownBase()
            setUpBase()
            val user = findRampUserId(before, after)
            setUserId(user)
            val a = startSession(configA())
            ABAssignment.reportRemoteConfig(
                RemoteConfigStatus.SUCCESS, rampConfig(EXPERIMENT_B, "90", EXPERIMENT_A), null
            )
            val b = startSession()

            assertEquals("$before to $after", before, a.group)
            assertEquals("$before to $after", after, b.group)
            assertEquals(EXPERIMENT_B, b.experimentId)
            assertEquals(9000, b.meticaPercentageBasisPoints)
            assertEquals(a.bucket, b.bucket)
            assertTrue(b.isNewAssignment)
            assertEquals(EXPERIMENT_B, assignments()[1].payload["experiment_id"])
            assertEquals("cached_remote", assignments()[1].payload["config_source"])
            assertEquals(EXPERIMENT_A, assignments()[1].payload["bucketing_experiment_id"])
            assertEquals(Bucketing.bucket(EXPERIMENT_A, user).toLong(), assignments()[1].payload["bucket"])
        }
    }

    // Unity: AssignmentTests.RampWithTheKillSwitchKeepsTheBucketAndGroupButRoutesNoDevice
    @Test
    fun `ramp with the kill switch keeps the bucket and group but routes no device`() {
        val user = findRampUserId(Group.BASELINE, Group.METICA)
        setUserId(user)
        val a = startSession(configA())
        assertEquals(Group.BASELINE, a.group)
        ABAssignment.reportRemoteConfig(
            RemoteConfigStatus.SUCCESS, rampConfig(EXPERIMENT_B, "90", EXPERIMENT_A, enabled = false), null
        )

        val disabled = startSession()
        assertEquals("the ramp moved the device", Group.METICA, disabled.group)
        assertEquals(a.bucket, disabled.bucket)
        assertFalse(disabled.enabled)
        assertFalse("the kill switch routes no device to Metica", disabled.runMetica)
        val disabledEvent = assignments()[assignments().size - 1]
        assertEquals("metica", disabledEvent.payload["group"])
        assertEquals(false, disabledEvent.payload["metica_route"])
        assertEquals(EXPERIMENT_A, disabledEvent.payload["bucketing_experiment_id"])
        assertEquals(a.bucket.toLong(), disabledEvent.payload["bucket"])
        ABAssignment.reportRemoteConfig(
            RemoteConfigStatus.SUCCESS, rampConfig(EXPERIMENT_B, "90", EXPERIMENT_A), null
        )

        val enabled = startSession()
        assertEquals(Group.METICA, enabled.group)
        assertEquals(a.bucket, enabled.bucket)
        assertTrue(enabled.runMetica)
    }

    // Unity: AssignmentTests.RampWithTheDebugOverrideKeepsTheRampedGroupAndChangesOnlyTheRoute
    @Test
    fun `ramp with the debug override keeps the ramped group and changes only the route`() {
        data class Case(val before: Group, val after: Group, val label: String, val forced: Group, val runMetica: Boolean)
        val cases = listOf(
            Case(Group.BASELINE, Group.METICA, "metica", Group.BASELINE, false),
            Case(Group.BASELINE, Group.BASELINE, "baseline", Group.METICA, true),
        )
        for (c in cases) {
            tearDownBase()
            setUpBase()
            val user = findRampUserId(c.before, c.after)
            setUserId(user)
            val a = startSession(configA())
            assertEquals(c.toString(), c.before, a.group)
            ABAssignment.setDebugOverride(c.forced)
            ABAssignment.reportRemoteConfig(
                RemoteConfigStatus.SUCCESS, rampConfig(EXPERIMENT_B, "90", EXPERIMENT_A), null
            )

            val b = startSession()
            assertEquals("the group comes from the kept bucket: $c", c.after, b.group)
            assertEquals(c.toString(), a.bucket, b.bucket)
            assertEquals("the override decides the route: $c", c.runMetica, b.runMetica)
            val assignment = assignments()[assignments().size - 1]
            assertEquals(c.toString(), c.label, b.label)
            assertEquals(c.toString(), c.label, assignment.payload["group"])
            assertEquals(c.toString(), c.runMetica, assignment.payload["metica_route"])
            assertEquals(c.toString(), EXPERIMENT_A, assignment.payload["bucketing_experiment_id"])
        }
    }

    // Unity: AssignmentTests.RampNeverMovesAMeticaDeviceToBaseline
    @Test
    fun `ramp never moves a metica device to baseline`() {
        for (i in 0 until 10000) {
            val bucket = Bucketing.bucket(EXPERIMENT_A, "user-$i")
            if (Bucketing.groupFor(bucket, 5000) == Group.METICA) {
                assertEquals(Group.METICA, Bucketing.groupFor(bucket, 9000))
            }
        }
    }

    // Unity: AssignmentTests.AToBToARestoresTheOriginalGroup
    @Test
    fun `A to B to A restores the original group`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.BASELINE)
        setUserId(user)
        val a1 = startSession(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(), null)
        val b = startSession()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        val a2 = startSession()

        assertEquals(Group.BASELINE, a1.group)
        assertEquals(Bucketing.groupFor(Bucketing.bucket(EXPERIMENT_B, user), 9000), b.group)
        assertEquals(a1.group, a2.group)
        assertEquals(a1.bucket, a2.bucket)
        assertFalse(a2.isNewAssignment)
    }

    // Unity: AssignmentTests.TwoDevicesWithDifferentCachesReportTheirOwnExperiment
    @Test
    fun `two devices with different caches report their own experiment`() {
        startSession(configA())
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configB(), null)
        val one = startSession()

        store = FakeStore()
        val two = startSession(configA())

        assertEquals(EXPERIMENT_B, one.experimentId)
        assertEquals(Bucketing.groupFor(Bucketing.bucket(EXPERIMENT_B, one.userId), 9000), one.group)
        assertEquals(EXPERIMENT_A, two.experimentId)
        assertEquals(Bucketing.groupFor(Bucketing.bucket(EXPERIMENT_A, two.userId), 5000), two.group)
    }

    // ---- kill switch ----

    // Unity: AssignmentTests.KillSwitchEnableDisableEnableKeepsGroupAndLabel
    @Test
    fun `kill switch enable, disable, enable keeps group and label`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.METICA)
        setUserId(user)

        val enabled = startSession(configA())
        assertTrue(enabled.runMetica)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(false), null)
        assertTrue("not mid-session", ABAssignment.current!!.runMetica)

        val disabled = startSession()
        assertEquals(Group.METICA, disabled.group)
        assertEquals("metica", disabled.label)
        assertFalse(disabled.enabled)
        assertFalse(disabled.runMetica)
        assertEquals("metica|MissionComplete", ABAssignment.tagPlacement("MissionComplete"))
        val ping = assignments()[assignments().size - 1]
        assertEquals("metica", ping.payload["group"])
        assertEquals(false, ping.payload["metica_route"])
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(true), null)

        val reenabled = startSession()
        assertEquals(Group.METICA, reenabled.group)
        assertTrue(reenabled.runMetica)
        assertEquals(enabled.bucket, reenabled.bucket)
        assertEquals(true, assignments()[assignments().size - 1].payload["metica_route"])
    }

    // Unity: AssignmentTests.KillSwitchReceivedBeforeTheGroupIsNeededAppliesInTheSameSession
    @Test
    fun `kill switch received before the group is needed applies in the same session`() {
        setUserId(findUserId(EXPERIMENT_A, 5000, Group.METICA))
        startSession(configA())
        val result = startSession(configA(false))
        assertEquals(Group.METICA, result.group)
        assertFalse(result.runMetica)
    }

    // Unity: AssignmentTests.KillSwitchAppliesInTheSameSessionWhenSavingTheConfigFails
    @Test
    fun `kill switch applies in the same session when saving the config fails`() {
        setUserId(findUserId(EXPERIMENT_A, 5000, Group.METICA))
        cacheConfig(configA())
        store.throwOnWriteKey = AssignmentEngine.CONFIG_KEY
        val result = startSession(configA(false))
        assertEquals(Group.METICA, result.group)
        assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, result.configSource)
        assertFalse("the kill switch received this session applies", result.runMetica)
        assertTrue(errors.any { it.contains("Saving the remote config failed") })
        assertEquals(1, configFetches().size)
        assertEquals("success", configFetches()[0].payload["fetch_status"])
    }

    // Unity: AssignmentTests.AFailedSaveAfterTheGroupIsDecidedIsNotLoggedAsCached
    @Test
    fun `a failed save after the group is decided is not logged as cached`() {
        val first = startSessionCached(configA())
        val stored = store.values[AssignmentEngine.CONFIG_KEY]
        store.throwOnWriteKey = AssignmentEngine.CONFIG_KEY
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(false), null)
        assertTrue(errors.any { it.contains("Saving the remote config failed") })
        assertFalse("nothing was cached", infos.any { it.contains("Cached remote config") })
        assertEquals(stored, store.values[AssignmentEngine.CONFIG_KEY])
        assertEquals("the group stays fixed for the session", first.runMetica, ABAssignment.current!!.runMetica)
    }

    // Unity: AssignmentTests.KillSwitchWinsOverTheDebugOverride
    @Test
    fun `kill switch wins over the debug override`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.BASELINE)
        setUserId(user)
        startSession(configA())
        ABAssignment.setDebugOverride(Group.METICA)

        val disabled = startSession(configA(false))
        assertFalse(disabled.enabled)
        assertFalse("the kill switch wins over the debug override", disabled.runMetica)
        assertEquals(false, assignments()[assignments().size - 1].payload["metica_route"])

        val enabled = startSession(configA())
        assertTrue("the override still applies when enabled is true", enabled.runMetica)
    }

    // Unity: AssignmentTests.KillSwitchOverDebugOverrideIsLogged
    @Test
    fun `kill switch over debug override is logged`() {
        startSession(configA())
        ABAssignment.setDebugOverride(Group.METICA)
        warnings.clear()

        startSession(configA(false))
        assertTrue(
            "QA can see why the override did nothing",
            warnings.any { it.contains("Debug override ignored") && it.contains("kill switch") }
        )
    }

    // ---- debug override, placement tags, threading, custom ids ----

    // Unity: AssignmentTests.DebugOverrideChangesRouteFromNextSessionButNotGroupOrLabel
    @Test
    fun `debug override changes route from next session but not group or label`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.BASELINE)
        setUserId(user)
        startSession(configA())
        ABAssignment.setDebugOverride(Group.METICA)
        assertFalse("not mid-session", ABAssignment.current!!.runMetica)

        val overridden = startSession()
        assertTrue(overridden.runMetica)
        assertEquals(Group.BASELINE, overridden.group)
        assertEquals("baseline|AdBreak", ABAssignment.tagPlacement("AdBreak"))

        ABAssignment.setDebugOverride(null)
        assertFalse(startSession().runMetica)
    }

    // Unity: AssignmentTests.TagPlacementFormats
    @Test
    fun `tag placement formats`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.METICA)
        setUserId(user)
        startSession(configA())
        assertEquals("metica|none", ABAssignment.tagPlacement(null))
        assertEquals("metica|none", ABAssignment.tagPlacement(""))
        assertEquals("metica|UnlockTruckOnMissionComplete", ABAssignment.tagPlacement("UnlockTruckOnMissionComplete"))
        assertEquals("metica|banner", ABAssignment.tagPlacement("metica|banner"))
        assertEquals("baseline|banner", ABAssignment.tagPlacement("baseline|banner"))
        assertEquals("unassigned|x", ABAssignment.tagPlacement("unassigned|x"))
    }

    // Unity: AssignmentTests.TagPlacementAndCurrentAreSafeOffTheMainThreadOnceDecided
    @Test
    fun `tag placement and current are safe off the main thread once decided`() {
        val user = findUserId(EXPERIMENT_A, 5000, Group.METICA)
        setUserId(user)
        startSession(configA())
        var tag: String? = null
        var userId: String? = null
        thread {
            tag = ABAssignment.tagPlacement("2XCoins")
            userId = ABAssignment.current!!.userId
        }.join()
        assertEquals("metica|2XCoins", tag)
        assertEquals(user, userId)
        assertFalse(store.accessedFromOtherThread)
    }

    // Unity: AssignmentTests.OffThreadUseBeforeTheGroupIsDecidedDoesNotDecideIt
    @Test
    fun `off-thread use before the group is decided does not decide it`() {
        newProcess()
        assertNotNull(ABAssignment.userId) // records the main thread
        var tag: String? = null
        thread { tag = ABAssignment.tagPlacement("2XCoins") }.join()
        assertEquals("unassigned|2XCoins", tag)
        assertNull(ABAssignment.tryGetCurrent())
        assertFalse(store.accessedFromOtherThread)
        assertEquals(1, errors.size)
        assertTrue("the group was not decided", errors[0].contains("not decided yet"))
        assertTrue("the error says what to do", errors[0].contains("Read Current"))
        assertTrue(errors[0].contains("main thread"))
    }

    // Unity: AssignmentTests.CustomIdsNeverChangeGroupBucketOrUserId
    @Test
    fun `custom ids never change group, bucket or user id`() {
        newProcess()
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, configA(), null)
        ABAssignment.addCustomUserId("device_unique_identifier", "before-decision")
        val before = ABAssignment.current!!
        ABAssignment.addCustomUserId("player", "p-1")
        val next = startSession()
        assertEquals(before.userId, next.userId)
        assertEquals(before.group, next.group)
        assertEquals(before.bucket, next.bucket)
    }

    // Unity: AssignmentTests.DatesUseUtc
    @Test
    fun `dates use utc`() {
        clock.utcNowMs = utc(16, 23, 59)
        startSession(configA())
        assertEquals("2026-10-16", assignments()[0].payload["activity_date_utc"])
    }
}
