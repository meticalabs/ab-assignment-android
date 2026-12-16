package com.metica.abassignment

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Android only: release (non-debuggable) builds log no request line at all, and no build logs player ids. */
internal class LogPrivacyTest {
    private val lines = ArrayList<String>()
    private var previousHandler: ((LogLevel, String) -> Unit)? = null

    @Before
    fun setUp() {
        previousHandler = AssignmentLog.handler
        AssignmentLog.handler = { _, message -> lines.add(message) }
    }

    @After
    fun tearDown() {
        AssignmentLog.handler = previousHandler!!
    }

    private fun run(developmentBuild: Boolean): FakeTransport {
        val store = FakeStore()
        store.values[AssignmentEngine.USER_ID_KEY] = USER_ID
        val transport = FakeTransport()
        val engine = AssignmentEngine(
            store, FakeClock(AssignmentTestBase.START), transport, "android", { "1.0.36" }, { 1.0 },
            { developmentBuild }, {}
        )
        engine.initialize(ABAssignmentOptions(AssignmentTestBase.APP_ID, AssignmentTestBase.API_KEY))
        engine.reportCustomId(CUSTOM_ID, "login")
        engine.reportRemoteConfig(RemoteConfigStatus.SUCCESS, AssignmentTestBase.configA(), null)
        engine.ensureAssigned()
        return transport
    }

    @Test
    fun `release builds log no request line`() {
        val transport = run(false)
        assertEquals(3, transport.requests.size)
        assertFalse(lines.toString(), lines.any { it.contains("POST") })
        assertNoIds()
    }

    @Test
    fun `development builds log the host and event names only`() {
        run(true)
        assertTrue(
            lines.toString(),
            lines.contains(
                "[ABAssignment] POST https://api-global-gateway.prod-eu.metica.com/ingest/v1/events, " +
                    "1 event(s): upliftCustomIdMapping"
            )
        )
        assertNoIds()
    }

    private fun assertNoIds() {
        for (id in listOf(USER_ID, CUSTOM_ID, "userId=", "customPayload", AssignmentTestBase.API_KEY)) {
            assertFalse("$id must not be in any log line", lines.any { it.contains(id) })
        }
    }

    private companion object {
        const val USER_ID = "synthetic-user-1"
        const val CUSTOM_ID = "synthetic-custom-1"
    }
}
