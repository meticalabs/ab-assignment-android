package com.metica.abassignment

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import kotlin.concurrent.thread

/** Android-only behaviour: SharedPreferences, the main looper, the lifecycle driver and the startup initializer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class AndroidIntegrationTest {
    private lateinit var context: Context
    private val errors = ArrayList<String>()
    private val infos = ArrayList<String>()
    private var previousHandler: ((LogLevel, String) -> Unit)? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(SharedPreferencesStore.FILE_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        previousHandler = AssignmentLog.handler
        AssignmentLog.handler = { level, message ->
            if (level == LogLevel.ERROR) {
                synchronized(errors) {
                    errors.add(message)
                }
            } else if (level == LogLevel.INFO) {
                synchronized(infos) {
                    infos.add(message)
                }
            }
        }
    }

    @After
    fun tearDown() {
        AssignmentLog.handler = previousHandler!!
        ABAssignment.resetForTests(FakeStore(), FakeClock(AssignmentTestBase.START), FakeTransport(), "android", "1.0.36")
    }

    private fun prefs() = context.getSharedPreferences(SharedPreferencesStore.FILE_NAME, Context.MODE_PRIVATE)

    private fun engine(transport: IngestTransport = FakeTransport(), clock: Clock = FakeClock(AssignmentTestBase.START)) =
        AssignmentEngine(SharedPreferencesStore { context }, clock, transport, "android", { "1.0.36" }, { 1.0 }, { true }, {})

    @Test
    fun `shared preferences keep the user id, cache, enrolment and queue across engine instances`() {
        val transport = FakeTransport()
        transport.autoStatus = 503
        val first = engine(transport)
        first.initialize(ABAssignmentOptions("testApp", "test-api-key"))
        first.reportRemoteConfig(RemoteConfigStatus.SUCCESS, AssignmentTestBase.configA(), null)
        val decided = first.ensureAssigned()!!
        first.setConsentStatus(ConsentStatus.GRANTED)
        first.addCustomUserId("login", "p-1")

        val stored = prefs().all
        assertEquals(decided.userId, stored[AssignmentEngine.USER_ID_KEY])
        assertTrue((stored[AssignmentEngine.CONFIG_KEY] as String).startsWith("{\"value\":\""))
        assertEquals(
            "[[\"${AssignmentTestBase.EXPERIMENT_A}\",\"2026-10-16T10:00:00Z\"]]",
            stored[AssignmentEngine.ENROLLMENT_KEY]
        )
        assertEquals("${AssignmentTestBase.EXPERIMENT_A}|2026-10-16", stored[AssignmentEngine.DAILY_KEY])
        assertEquals("granted", stored[AssignmentEngine.CONSENT_KEY])
        assertEquals("{\"login\":\"p-1\"}", stored[AssignmentEngine.CUSTOM_IDS_KEY])
        assertTrue((stored[EventQueue.STORE_KEY] as String).startsWith("[{\"name\":\"upliftConfigFetch\""))

        // A new process: a new store instance over the same file.
        val second = engine()
        val next = second.ensureAssigned()!!
        assertEquals(decided.userId, next.userId)
        assertEquals(AssignmentResult.SOURCE_CACHED_REMOTE, next.configSource)
        assertFalse(next.isNewAssignment)
        assertNotEquals(decided.sessionId, next.sessionId)
    }

    // API 21 is the minSdk. Up to API 25 SharedPreferences skips a commit that changes nothing when the file exists.
    @Test
    @Config(sdk = [21, 34])
    fun `a failed storage write is logged, the session keeps working and the next save writes it`() {
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val prefsFile = File(prefsDir, SharedPreferencesStore.FILE_NAME + ".xml")
        assertTrue("the file exists before the failed write", prefsFile.exists())
        val first = engine()
        val userId: String
        // A read-only directory stands in for a full or broken disk.
        assertTrue(prefsDir.setWritable(false))
        try {
            userId = first.userIdOrNull!!
            first.reportRemoteConfig(RemoteConfigStatus.SUCCESS, AssignmentTestBase.configA(enabled = false), null)
            val decided = first.ensureAssigned()!!
            assertEquals(userId, decided.userId)
            assertEquals(AssignmentResult.SOURCE_REMOTE_THIS_SESSION, decided.configSource)
            assertFalse("the kill switch applies in this session", decided.runMetica)
            assertFalse(prefsFile.exists() && prefsFile.readText().contains(userId))
        } finally {
            prefsDir.setWritable(true)
        }
        assertTrue(errors.isNotEmpty())
        assertTrue(errors.toString(), errors.all { it.contains("Could not write to storage") })

        errors.clear()
        first.setConsentStatus(ConsentStatus.GRANTED)
        assertTrue(errors.isEmpty())
        val onDisk = prefsFile.readText()
        assertTrue("the next save writes the earlier values", onDisk.contains(userId))
        assertTrue(onDisk.contains(AssignmentEngine.CONFIG_KEY))
        assertTrue(onDisk.contains(EventQueue.STORE_KEY))
    }

    @Test
    @Config(sdk = [21, 34])
    fun `a failed shared preferences save after the group is decided is not logged as cached`() {
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val prefsFile = File(prefsDir, SharedPreferencesStore.FILE_NAME + ".xml")
        val first = engine()
        first.reportRemoteConfig(RemoteConfigStatus.SUCCESS, AssignmentTestBase.configA(), null)
        val decided = first.ensureAssigned()!!
        val onDisk = prefsFile.readText()
        assertTrue(onDisk.contains(AssignmentEngine.CONFIG_KEY))
        errors.clear()
        infos.clear()
        // A read-only directory stands in for a full or broken disk.
        assertTrue(prefsDir.setWritable(false))
        try {
            first.reportRemoteConfig(RemoteConfigStatus.SUCCESS, AssignmentTestBase.configA(enabled = false), null)
        } finally {
            prefsDir.setWritable(true)
        }
        assertTrue(errors.toString(), errors.any { it.contains("Could not write to storage") })
        assertFalse("nothing was cached", infos.any { it.contains("Cached remote config") })
        assertEquals(onDisk, prefsFile.readText())
        assertEquals("the group stays fixed for the session", decided.runMetica, first.ensureAssigned()!!.runMetica)
    }

    @Test
    @Config(sdk = [21, 34])
    fun `a failed write is reported until a later change is written`() {
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val prefsFile = File(prefsDir, SharedPreferencesStore.FILE_NAME + ".xml")
        val store = SharedPreferencesStore { context }
        assertTrue(prefsDir.setWritable(false))
        try {
            store.setString("first", "1")
            assertFalse(store.save())
        } finally {
            prefsDir.setWritable(true)
        }
        assertEquals("the value is readable in this session", "1", store.getString("first"))

        store.setString("first", "1")
        assertFalse("writing the same value again writes nothing", store.save())
        assertFalse(prefsFile.readText().contains("first"))

        store.setString("second", "2")
        assertTrue(store.save())
        val onDisk = prefsFile.readText()
        assertTrue("the next change writes the earlier value", onDisk.contains("first"))
        assertTrue(onDisk.contains("second"))
    }

    @Test
    fun `calls off the main looper are logged and ignored by the production engine`() {
        ABAssignment.resetForProduction(context)
        assertNotNull(ABAssignment.userId)
        var tag: String? = null
        thread {
            ABAssignment.reportCustomId("player-42")
            tag = ABAssignment.tagPlacement("AdBreak")
        }.join()
        assertEquals("unassigned|AdBreak", tag)
        assertNull(ABAssignment.tryGetCurrent())
        assertEquals(2, errors.size)
        assertTrue(errors[0].contains("ReportCustomId must be called on the main thread"))
        assertTrue(errors[1].contains("first needed off the main thread"))
    }

    @Test
    fun `the production engine treats the main looper thread as the main thread from the start`() {
        ABAssignment.resetForProduction(context)
        // The first use is off the main thread: Unity records the main thread before any scene loads, so this is
        // rejected there too.
        var userId: String? = "not read"
        thread { userId = ABAssignment.userId }.join()
        assertNull(userId)
        assertEquals(1, errors.size)
        assertNotNull(ABAssignment.userId)
    }

    @Test
    fun `calls before the library has a context are logged and ignored`() {
        ABAssignment.resetForProduction(null)
        assertNull(ABAssignment.current)
        assertNull(ABAssignment.userId)
        assertEquals("unassigned|AdBreak", ABAssignment.tagPlacement("AdBreak"))
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        assertEquals(4, errors.size)
        assertTrue(errors.all { it.contains("before ABAssignment had a Context") })

        ABAssignment.initialize(context, ABAssignmentOptions("testApp", "test-api-key"))
        assertNotNull(ABAssignment.userId)
        assertNotNull(ABAssignment.current)
    }

    @Test
    fun `the startup initializer starts the session without deciding the group`() {
        ABAssignment.resetForProduction(null)
        ABAssignmentInitializer().create(context)
        val stored = prefs().getString(AssignmentEngine.USER_ID_KEY, null)
        assertNotNull(stored)
        assertEquals(32, stored!!.length)
        assertEquals(stored, ABAssignment.userId)
        assertNull(ABAssignment.tryGetCurrent())
    }

    @Test
    fun `the production engine stores the versionName of the app with each event`() {
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).versionName = "3.4.5"
        ABAssignment.resetForProduction(context)
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        val queue = prefs().getString(EventQueue.STORE_KEY, null)!!
        assertTrue(queue, queue.contains("\"app_version\":\"3.4.5\""))
    }

    @Test
    fun `seedUserId stores a carried-over id before the session starts and only then`() {
        ABAssignment.resetForProduction(null)
        assertTrue(ABAssignment.seedUserId(context, "6c0f2b0e9d6a4f7f8a0c1d2e3f405162"))
        assertEquals("6c0f2b0e9d6a4f7f8a0c1d2e3f405162", ABAssignment.userId)
        assertFalse(ABAssignment.seedUserId(context, "ffffffffffffffffffffffffffffffff"))
        assertEquals("6c0f2b0e9d6a4f7f8a0c1d2e3f405162", prefs().getString(AssignmentEngine.USER_ID_KEY, null))
    }

    @Test
    fun `the driver ticks on the main looper and follows pause and resume`() {
        val target = RecordingTarget()
        val owner = TestOwner()
        val driver = AssignmentDriver(Handler(Looper.getMainLooper()), target)
        owner.registry.currentState = Lifecycle.State.CREATED
        driver.attach(owner.registry)
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(Duration.ofSeconds(15))
        assertEquals("no ticks in a process that is not in the foreground (a push or a job)", 0, target.ticks)

        owner.registry.currentState = Lifecycle.State.RESUMED

        looper.idleFor(Duration.ofMillis(AssignmentDriver.TICK_INTERVAL_MS * 3))
        assertTrue("ticks while in the foreground", target.ticks >= 3)
        assertEquals(1, target.resumed)

        owner.registry.currentState = Lifecycle.State.STARTED
        assertEquals(1, target.paused)
        val ticksAtPause = target.ticks
        looper.idleFor(Duration.ofSeconds(5))
        assertEquals("no ticks while paused, as Unity stops Update", ticksAtPause, target.ticks)

        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(2, target.resumed)
        looper.idleFor(Duration.ofMillis(AssignmentDriver.TICK_INTERVAL_MS * 2))
        assertTrue(target.ticks > ticksAtPause)
    }

    @Test
    fun `the driver sends queued events on pause through the engine`() {
        val transport = FakeTransport()
        transport.autoStatus = 503
        val clock = FakeClock(AssignmentTestBase.START)
        ABAssignment.resetForTests(FakeStore(), clock, transport, "android", "1.0.36")
        ABAssignment.initialize(context, ABAssignmentOptions("testApp", "test-api-key"))
        ABAssignment.current
        assertEquals(1, transport.requests.size)
        transport.autoStatus = 202

        val owner = TestOwner()
        val driver = AssignmentDriver(Handler(Looper.getMainLooper()), FacadeForTest)
        driver.attach(owner.registry)
        owner.registry.currentState = Lifecycle.State.RESUMED
        owner.registry.currentState = Lifecycle.State.STARTED
        assertEquals("pause sends at once instead of waiting for the backoff", 2, transport.requests.size)
    }

    private fun assertNotEquals(unexpected: Any?, actual: Any?) {
        org.junit.Assert.assertNotEquals(unexpected, actual)
    }

    private class RecordingTarget : DriverTarget {
        var ticks = 0
        var resumed = 0
        var paused = 0

        override fun tick() {
            ticks++
        }

        override fun onApplicationResumed() {
            resumed++
        }

        override fun onApplicationPaused() {
            paused++
        }
    }

    private object FacadeForTest : DriverTarget {
        override fun tick() {
            ABAssignment.tick()
        }

        override fun onApplicationResumed() {
            ABAssignment.onApplicationResumed()
        }

        override fun onApplicationPaused() {
            ABAssignment.onApplicationPaused()
        }
    }

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)

        override val lifecycle: Lifecycle
            get() = registry
    }
}
