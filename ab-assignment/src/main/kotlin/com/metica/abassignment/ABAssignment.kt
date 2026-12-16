package com.metica.abassignment

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Looper
import androidx.annotation.RestrictTo
import java.util.Random

/**
 * Entry point. Call [initialize] once at startup with the game's Metica app id and API key; the library then sends its
 * events to Metica ingestion itself. The session (user id, event queue) starts when the process starts (an
 * androidx.startup initializer), or else on the first call; the group is decided on first need (reading [current],
 * [tagPlacement] or [reportAdsInit]) from a Firebase value received earlier in the session, else the cached one. With
 * neither, the session is unassigned (the game runs its own ad code) and a later value applies from the next session.
 * In client-managed mode ([setAssignmentMode]) the game decides the group and reports it with
 * [reportClientAssignment] instead.
 *
 * Threading: every call that changes state is main-thread only; calls from other threads are logged as errors and
 * ignored. A decided [current] and [tagPlacement] are safe from any thread.
 */
public object ABAssignment {
    @Volatile
    private var engine: AssignmentEngine = createEngine()

    @Volatile
    private var applicationContext: Context? = null

    // False after resetForTests: the test engine's store needs no Context.
    @Volatile
    private var production = true

    /**
     * This session's assignment. The first read on the main thread decides the group, which then stays fixed for the
     * session. Read it only when the game needs the group (for example at ads init), so a Firebase value that arrives
     * in the meantime can still decide it. Never null on the main thread once the library has a Context. Null when
     * read off the main thread before the group is decided (logged as an error). In client-managed mode it never
     * decides: before [reportClientAssignment] it is unassigned with configSource "client_managed_pending" (not
     * stored, nothing sent).
     */
    @JvmStatic
    public val current: AssignmentResult?
        get() {
            val decided = engine.peek
            if (decided != null) {
                return decided
            }
            if (!hasContext("Current")) {
                return null
            }
            return engine.ensureAssigned()
        }

    /**
     * The generated user id (stable for the install). Available at once and does not decide the group, so pass it to
     * SDKs at startup. Main thread on first use; null if first read off the main thread.
     */
    @JvmStatic
    public val userId: String?
        get() {
            if (!hasContext("UserId")) {
                return null
            }
            return engine.userIdOrNull
        }

    /** The assignment if the group has already been decided this session; never decides it. */
    @JvmStatic
    public fun tryGetCurrent(): AssignmentResult? = engine.peek

    /**
     * Starts sending the library's events (upliftAssignment, upliftConfigFetch, upliftAdsInit, upliftCustomIdMapping)
     * to Metica ingestion. Call it once, as early as possible (Application.onCreate is best). Events logged before it
     * are kept in a persisted queue and sent once it is called. Main thread.
     *
     * @throws IllegalArgumentException [ABAssignmentOptions.customDomain] is set but invalid. Nothing is sent and, if
     * this was the first initialize, the library stays uninitialised, so initialize can be called again with a valid
     * value. After a successful initialize the first settings stay in use.
     */
    @JvmStatic
    public fun initialize(context: Context, options: ABAssignmentOptions?) {
        attachContext(context)
        engine.initialize(options)
    }

    /**
     * Optional: [listener] receives a read-only copy of every event when it is logged (event name and flat payload,
     * including consent_status as it is at that moment; Metica gets the value when the event is sent), for example to
     * forward it to the game's own analytics. Called on the main thread. It does not replace delivery to Metica: the
     * event is already queued for Metica, and a listener that throws is logged and skipped. Main thread.
     */
    @JvmStatic
    public fun addEventLoggedListener(listener: EventLoggedListener?) {
        engine.addListener(listener)
    }

    /** Removes a listener added with [addEventLoggedListener]. Main thread. */
    @JvmStatic
    public fun removeEventLoggedListener(listener: EventLoggedListener?) {
        engine.removeListener(listener)
    }

    /**
     * Sets the player's GDPR consent status from the game's own prompt (not the TCF ad consent). Persisted across
     * sessions; [ConsentStatus.UNKNOWN] until the game sets it. Every event carries the value at send time in
     * consent_status. It never changes what is sent or the group; the backend handles consent. Main thread; any time.
     */
    @JvmStatic
    public fun setConsentStatus(status: ConsentStatus) {
        if (!hasContext("SetConsentStatus")) {
            return
        }
        engine.setConsentStatus(status)
    }

    /**
     * "<label>|<placement>", e.g. "metica|MissionComplete". Null or empty placement gives "<label>|none". Already
     * tagged input is returned unchanged. The label is the assigned group; the first call on the main thread decides
     * it if needed. Safe from any thread once decided.
     */
    @JvmStatic
    public fun tagPlacement(gamePlacement: String?): String {
        var label = Labels.UNASSIGNED
        val decided = current
        if (decided != null) {
            label = decided.label
        }
        if (gamePlacement.isNullOrEmpty()) {
            return "$label|none"
        }
        if (isTagged(gamePlacement)) {
            return gamePlacement
        }
        return "$label|$gamePlacement"
    }

    /**
     * Links a game-provided id (for example a login id) to the generated user id. Main thread; any time. Never changes
     * the group, the bucket or the generated id. A new or changed pair sends one extra upliftAssignment; every daily
     * upliftAssignment carries all pairs. The pairs are persisted and sent only once the group is decided. To send a
     * mapping at once, without deciding the group, use [reportCustomId].
     */
    @JvmStatic
    public fun addCustomUserId(source: String?, id: String?) {
        if (!hasContext("AddCustomUserId")) {
            return
        }
        engine.addCustomUserId(source, id)
    }

    /**
     * Sends one upliftCustomIdMapping event that maps [customId] (for example a studio player id) to the generated
     * [userId], which the event carries in assignment_user_id. Main thread; any time, before or after [initialize]
     * (events wait in the queue) and before or after the group is decided. Never decides or changes the group or the
     * generated id. [customId] must be non-blank and at most 200 characters; [source] is an optional label (null =
     * none, otherwise the same rules). An invalid call is logged as an error and ignored. The same pair is sent once
     * per session; a different pair sends another event.
     */
    @JvmStatic
    @JvmOverloads
    public fun reportCustomId(customId: String?, source: String? = null) {
        if (!hasContext("ReportCustomId")) {
            return
        }
        engine.reportCustomId(customId, source)
    }

    /**
     * Chooses who decides the group this session: [AssignmentMode.AUTOMATIC] (default) or
     * [AssignmentMode.CLIENT_MANAGED]. Call it at startup on every launch (it is not persisted), before anything reads
     * [current], [tagPlacement] or calls [reportAdsInit]. After the group is decided, a change is logged as an error
     * and ignored. Main thread.
     */
    @JvmStatic
    public fun setAssignmentMode(mode: AssignmentMode) {
        engine.setAssignmentMode(mode)
    }

    /**
     * Client-managed mode only: reports the group the game chose ([Group.METICA] or [Group.BASELINE]) and
     * [providerUserId], the user id the game's ad stack actually uses for this player (for example the Metica SDK's
     * init response user id, or the id passed to MAX), or null while it is not known yet. The first valid report fixes
     * the group for the session and sends upliftAssignment; [current] then returns it. The library's [userId] is not
     * replaced; the event carries both ids in separate fields (provider_user_id is left out while null).
     * [experimentId] is the game's own optional experiment label. Repeating the report, or repeating it with a null
     * provider id, sends nothing; the same group with a new provider id sends one more upliftAssignment; another group
     * or experiment is logged as an error and ignored. Ids given must be non-blank and at most 200 characters. Main
     * thread.
     */
    @JvmStatic
    @JvmOverloads
    public fun reportClientAssignment(group: Group, providerUserId: String?, experimentId: String? = null) {
        if (!hasContext("ReportClientAssignment")) {
            return
        }
        engine.reportClientAssignment(group, providerUserId, experimentId)
    }

    /**
     * Reports the Remote Config fetch outcome. For [RemoteConfigStatus.SUCCESS] pass the metica_assignment value when
     * its source is remote (not an in-app default), otherwise null: null or empty is reported as "missing". A valid
     * value is cached; it decides this session's group if the group has not been needed yet, otherwise it applies from
     * the next session. Main thread.
     */
    @JvmStatic
    public fun reportRemoteConfig(status: RemoteConfigStatus, valueOrNull: String?, errorOrNull: String?) {
        if (!hasContext("ReportRemoteConfig")) {
            return
        }
        engine.reportRemoteConfig(status, valueOrNull, errorOrNull)
    }

    /**
     * Reports the init of the primary ad network this session routes to (Metica when [AssignmentResult.runMetica],
     * otherwise the game's own MAX code). Report [AdsInitStage.STARTED] just before starting it, then exactly one
     * outcome. After [AdsInitStage.SKIPPED_LOW_MEMORY] one later STARTED plus one outcome is still reported as a new
     * attempt, once per session. [meticaInternalGroup] and [forcedHoldout] are recorded only for
     * [AdsInitStage.SUCCEEDED], [errorOrNull] only for [AdsInitStage.FAILED]. Decides the group if it has not been
     * decided yet. Client-managed mode never decides it: before [reportClientAssignment] only STARTED is accepted.
     * Main thread.
     */
    @JvmStatic
    @JvmOverloads
    public fun reportAdsInit(
        stage: AdsInitStage,
        errorOrNull: String? = null,
        meticaInternalGroup: String? = null,
        forcedHoldout: Boolean? = null,
    ) {
        if (!hasContext("ReportAdsInit")) {
            return
        }
        engine.reportAdsInit(stage, errorOrNull, meticaInternalGroup, forcedHoldout)
    }

    /**
     * Debuggable builds only: forces the route (not the group or label) the next time the group is decided: from the
     * next launch, or in this session if the group is not decided yet. Null clears it, with the same timing. Ignored in
     * release builds.
     */
    @JvmStatic
    public fun setDebugOverride(group: Group?) {
        if (!hasContext("SetDebugOverride")) {
            return
        }
        engine.setDebugOverride(group)
    }

    /**
     * Validates a metica_assignment config value with the same rules the library applies at runtime. Use it to check a
     * value before publishing it.
     */
    @JvmStatic
    public fun isValidConfig(json: String?): ConfigValidation {
        val result = AssignmentConfig.tryParse(json)
        return ConfigValidation(result.config != null, result.error)
    }

    /**
     * For a wrapper that carries over a user id stored elsewhere, for example the Unity package's PlayerPrefs value of
     * metica_assignment_user_id_v1: stores [userId] as the generated user id if none is stored yet. Works only before
     * the session starts, so the wrapper must remove the ABAssignmentInitializer meta-data (not the whole
     * androidx.startup InitializationProvider) from the merged manifest and call this before any other call. Returns true if the id was stored. Main thread.
     */
    @JvmStatic
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public fun seedUserId(context: Context, userId: String): Boolean {
        attachContext(context)
        return engine.seedUserId(userId)
    }

    /** Sends queued events if nothing is in flight and no backoff is pending. The driver also does this every tick. */
    @JvmStatic
    internal fun flushEvents() {
        engine.flushEvents()
    }

    /** Called on every driver tick: deadlines, UTC date, queued events. */
    internal fun tick() {
        engine.tick()
    }

    /** Called by the driver when the app returns to the foreground. */
    internal fun onApplicationResumed() {
        engine.onApplicationResumed()
    }

    /** Called by the driver when the app goes to the background. */
    internal fun onApplicationPaused() {
        engine.onApplicationPaused()
    }

    /**
     * Called by [ABAssignmentInitializer] at process start, on the main thread: starts the session, so the user id
     * exists before any game code starts an SDK. The group is not decided here.
     */
    internal fun onProcessStart(context: Context) {
        attachContext(context)
        engine.ensureSession()
    }

    /**
     * Starts a new process-like state over the given storage, clock, transport, platform and app version, with no
     * backoff jitter, the debug override enabled and no driver. Tests only.
     */
    internal fun resetForTests(
        store: KeyValueStore,
        clock: Clock,
        transport: IngestTransport,
        platform: String?,
        appVersion: String?,
    ) {
        production = false
        engine = AssignmentEngine(store, clock, transport, platform, { appVersion }, { 1.0 }, { true }, {})
    }

    /** Back to a production engine over SharedPreferences. Tests only. */
    internal fun resetForProduction(context: Context?) {
        production = true
        applicationContext = context?.applicationContext
        engine = createEngine()
    }

    private fun attachContext(context: Context) {
        if (applicationContext == null) {
            applicationContext = context.applicationContext ?: context
        }
    }

    private fun hasContext(api: String): Boolean {
        if (!production || engine.isStoreReady) {
            return true
        }
        AssignmentLog.error(
            "$api was called before ABAssignment had a Context; call ignored. Call ABAssignment.initialize first, " +
                "or keep the androidx.startup initializer enabled."
        )
        return false
    }

    private fun isDebuggable(): Boolean {
        val context = applicationContext ?: return false
        return (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    /** versionName from the manifest, as the Metica SDK reads it (Unity: Application.version). */
    private fun readAppVersion(): String? {
        val context = applicationContext ?: return null
        @Suppress("DEPRECATION")
        return context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }

    private fun createEngine(): AssignmentEngine {
        val random = Random()
        val created = AssignmentEngine(
            SharedPreferencesStore { applicationContext },
            DeviceClock(),
            HttpUrlConnectionTransport(),
            PLATFORM,
            ::readAppVersion,
            { 0.5 + 0.5 * random.nextDouble() },
            ::isDebuggable,
            { AssignmentDriver.start() },
        )
        // Looper is a stub (null) in plain JVM tests.
        val mainLooper: Looper? = Looper.getMainLooper()
        if (mainLooper != null) {
            created.setMainThread(mainLooper.thread.id)
        }
        return created
    }

    // Events are sent from Android only in this port.
    private const val PLATFORM = "android"

    private fun isTagged(placement: String): Boolean =
        placement.startsWith(Labels.METICA + "|") ||
            placement.startsWith(Labels.BASELINE + "|") ||
            placement.startsWith(Labels.UNASSIGNED + "|")
}
