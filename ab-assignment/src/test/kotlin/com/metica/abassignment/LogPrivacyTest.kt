package com.metica.abassignment

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Android only: release builds keep user ids out of the log. */
internal class LogPrivacyTest {
    private val infos = ArrayList<String>()
    private var previousHandler: ((LogLevel, String) -> Unit)? = null

    @Before
    fun setUp() {
        previousHandler = AssignmentLog.handler
        AssignmentLog.handler = { level, message ->
            if (level == LogLevel.INFO) {
                infos.add(message)
            }
        }
    }

    @After
    fun tearDown() {
        AssignmentLog.handler = previousHandler!!
    }

    private fun engine(store: FakeStore, developmentBuild: Boolean): AssignmentEngine = AssignmentEngine(
        store, FakeClock(AssignmentTestBase.START), FakeTransport(), "android", { "1.0.36" }, { 1.0 },
        { developmentBuild }, {}
    )

    private fun storeWithUser(): FakeStore {
        val store = FakeStore()
        store.values[AssignmentEngine.USER_ID_KEY] = USER_ID
        return store
    }

    private fun logIds(developmentBuild: Boolean): String {
        val automatic = engine(storeWithUser(), developmentBuild)
        automatic.reportRemoteConfig(RemoteConfigStatus.SUCCESS, AssignmentTestBase.configA(), null)
        automatic.ensureAssigned()

        val clientManaged = engine(storeWithUser(), developmentBuild)
        clientManaged.setAssignmentMode(AssignmentMode.CLIENT_MANAGED)
        clientManaged.reportClientAssignment(Group.METICA, PROVIDER_ID, null)
        clientManaged.reportClientAssignment(Group.METICA, PROVIDER_ID_LATER, null)
        return infos.joinToString("\n")
    }

    @Test
    fun `release builds log no user or provider ids`() {
        val log = logIds(false)

        assertFalse(log, log.contains(USER_ID))
        assertFalse(log, log.contains(PROVIDER_ID))
        assertFalse(log, log.contains(PROVIDER_ID_LATER))
        assertTrue(log, log.contains(", source \"remote_this_session\", bucket "))
        assertTrue(log, log.contains(", user <hidden>"))
        assertTrue(log, log.contains("provider user <hidden>, user <hidden>"))
        assertTrue(log, log.contains("Provider user id <hidden> reported"))
    }

    @Test
    fun `development builds log the ids as unity does`() {
        val log = logIds(true)

        assertTrue(log, log.contains(", user $USER_ID"))
        assertTrue(log, log.contains("provider user $PROVIDER_ID, user $USER_ID"))
        assertTrue(log, log.contains("Provider user id $PROVIDER_ID_LATER reported"))
        assertFalse(log, log.contains("<hidden>"))
    }

    private companion object {
        const val USER_ID = "synthetic-user-1"
        const val PROVIDER_ID = "synthetic-provider-1"
        const val PROVIDER_ID_LATER = "synthetic-provider-2"
    }
}
