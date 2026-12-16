package com.metica.abassignment

import java.util.Collections
import java.util.UUID

/**
 * State and logic behind [ABAssignment]. One instance per process. A port of the Unity package's AssignmentEngine.cs.
 *
 * @param platform "android"; null in tests that check that events are discarded instead of sent.
 * @param readAppVersion returns the app version; called once, on the main thread, at session start.
 * @param jitter backoff jitter factor in [0.5, 1.0].
 * @param isDevelopmentBuild true in debuggable builds (Unity: the editor and development builds), where the debug
 * override works and requests are logged.
 * @param startDriver starts the main-looper tick and the lifecycle observer (Unity: AssignmentDriver.Create).
 */
internal class AssignmentEngine(
    private val store: KeyValueStore,
    private val clock: Clock,
    transport: IngestTransport,
    private val platform: String?,
    private val readAppVersion: () -> String?,
    jitter: () -> Double,
    private val isDevelopmentBuild: () -> Boolean,
    private val startDriver: () -> Unit,
) {
    private val queue = EventQueue(store)
    private val sender = MeticaIngestEventSender(
        queue, clock, transport, jitter, { Labels.forConsent(consentStatus) }, isDevelopmentBuild
    )
    private val listeners = ArrayList<EventLoggedListener>()

    @Volatile
    private var mainThreadId = -1L

    // Passed on in consent_status on every event; never changes what is sent.
    private var consentStatus = ConsentStatus.UNKNOWN

    // Session: started on first use or at process start. The group is not decided yet.
    private var sessionStarted = false
    private var userId = ""
    private var sessionId = ""
    private var sessionError: String? = null

    // Read once at session start; null when unknown.
    private var appVersion: String? = null

    // Start of the 10 s fetch window: session start, then again at the first foreground.
    private var initMs = 0L
    private var foregroundSeen = false

    // A valid Firebase value received in this session before the group was decided.
    private var remoteThisSession: AssignmentConfig? = null

    // Who decides the group this session. Can change only while the group is not decided.
    private var mode = AssignmentMode.AUTOMATIC

    // Client-managed: the provider user id of the latest report.
    private var providerUserId: String? = null

    // reportCustomId pairs already sent this session.
    private val reportedCustomIds = HashSet<Pair<String?, String>>()

    // The group, decided once on first need and fixed for the rest of the session.
    @Volatile
    private var current: AssignmentResult? = null
    private var lastSeenUtcDay = Long.MIN_VALUE

    private var configFetchSent = false
    private var configFetchTimedOut = false
    private var configFetchLateSent = false

    private var adsInitStarted = false
    private var adsInitStartMs = 0L
    private var adsInitTimeoutSent = false
    private var adsInitOutcomeSent = false

    // skipped_low_memory was reported: one later Started plus one terminal outcome are still reported, once per session.
    private var adsInitSkippedRetryAllowed = false
    private var adsInitRetried = false

    /** The main thread. Unknown (-1) in tests until the first use. */
    fun setMainThread(threadId: Long) {
        mainThreadId = threadId
    }

    /** False while the store cannot be used yet (no Context). */
    val isStoreReady: Boolean
        get() = store.isReady

    /** The generated user id. Starts the session if needed, but never decides the group. */
    val userIdOrNull: String?
        get() {
            if (!ensureSession()) {
                return null
            }
            return userId
        }

    /** The decided assignment, or null while the group has not been needed yet. Never decides it. */
    val peek: AssignmentResult?
        get() = current

    /**
     * Starts the session once: user id, event queue, fetch timer, driver. Returns false only when the first use happens
     * off the main thread (storage is main-thread only).
     */
    fun ensureSession(): Boolean {
        if (sessionStarted) {
            return true
        }
        if (mainThreadId != -1L && Thread.currentThread().id != mainThreadId) {
            AssignmentLog.error("The assignment was first used off the main thread; it is not available yet.")
            return false
        }
        mainThreadId = Thread.currentThread().id
        sessionStarted = true
        initMs = clock.elapsedMilliseconds
        sessionId = newId()
        try {
            consentStatus = loadConsentStatus()
            userId = loadOrCreateUserId()
        } catch (e: Exception) {
            AssignmentLog.error("Starting the session failed; the device will be unassigned this session: $e")
            sessionError = truncate(e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
        try {
            appVersion = normalizeAppVersion(readAppVersion())
        } catch (e: Exception) {
            AssignmentLog.error("Could not read the app version; events are sent without it: $e")
        }
        // Separate, so a failure above does not leave earlier sessions' events unloaded (and then overwritten).
        try {
            queue.load(::completeOldEvent)
        } catch (e: Exception) {
            AssignmentLog.error(
                "Loading the stored event queue failed; it is kept for the next session, and " +
                    "this session's events are sent but not stored: $e"
            )
        }
        try {
            startDriver()
        } catch (e: Exception) {
            AssignmentLog.error("Could not create the driver object; deadlines and day changes are not checked: $e")
        }
        return true
    }

    /**
     * Decides the group on first need and returns it; later calls return the same result. Uses a valid Firebase value
     * received earlier in this session, otherwise the cached one; with neither, the session is unassigned.
     * Client-managed mode never decides: until the game reports a group it returns a new "client_managed_pending"
     * unassigned result that is neither stored nor sent.
     * Returns null only when called off the main thread before the group exists.
     */
    fun ensureAssigned(): AssignmentResult? {
        val decided = current
        if (decided != null) {
            return decided
        }
        if (mainThreadId != -1L && Thread.currentThread().id != mainThreadId) {
            AssignmentLog.error(
                "The group was first needed off the main thread; it is not decided yet. " +
                    "Read Current once on the main thread before any ad call."
            )
            return null
        }
        if (!ensureSession()) {
            return null
        }
        if (mode == AssignmentMode.CLIENT_MANAGED) {
            return AssignmentResult.createUnassigned(
                userId, sessionId, AssignmentResult.SOURCE_CLIENT_MANAGED_PENDING, "client-managed group not reported yet"
            )
        }
        val result: AssignmentResult = try {
            decide()
        } catch (e: Exception) {
            AssignmentLog.error("Deciding the group failed; the device is unassigned this session: $e")
            AssignmentResult.createUnassigned(
                userId, sessionId, AssignmentResult.SOURCE_UNASSIGNED_ERROR,
                truncate(e.javaClass.simpleName + ": " + (e.message ?: ""))
            )
        }
        current = result
        lastSeenUtcDay = UtcTime.dayNumber(clock.utcNowMs)
        // No user id in log lines, in any build: device logs can end up in bug reports and crash tools.
        AssignmentLog.info(
            "Group " + result.label + ", route " + routeText(result.runMetica) +
                ", experiment \"" + result.experimentId + "\", source \"" + result.configSource +
                "\", bucket " + result.bucket
        )
        if (!sender.isConfigured) {
            AssignmentLog.warning("ABAssignment.Initialize has not been called yet; events are queued until it is.")
        }
        try {
            emitAssignment()
        } catch (e: Exception) {
            AssignmentLog.error("Could not emit $ASSIGNMENT_EVENT: $e")
        }
        return result
    }

    fun initialize(options: ABAssignmentOptions?) {
        if (!checkMainThread("Initialize")) {
            return
        }
        if (options == null || DotNetText.isNullOrWhiteSpace(options.appId) ||
            DotNetText.isNullOrWhiteSpace(options.apiKey)
        ) {
            AssignmentLog.error(
                "Initialize needs options with a non-empty AppId and ApiKey; call ignored. Events stay queued."
            )
            return
        }
        // Throws on an invalid custom domain before anything changes, so a corrected call can follow.
        val baseUrl = CustomDomainValidator.resolveBaseUrl(
            options.customDomain, MeticaIngestEventSender.PRODUCTION_BASE_URL
        )
        if (sender.isConfigured) {
            AssignmentLog.warning("Initialize was called more than once; the second call is ignored.")
            return
        }
        if (!ensureSession()) {
            return
        }
        sender.configure(options, baseUrl, platform)
        AssignmentLog.info("Events go to Metica ingestion at " + sender.baseUrl + " for app " + options.appId + ".")
        sender.trySend()
    }

    fun addListener(listener: EventLoggedListener?) {
        if (listener == null || !checkMainThread("EventLogged")) {
            return
        }
        listeners.add(listener)
    }

    fun removeListener(listener: EventLoggedListener?) {
        if (listener == null || !checkMainThread("EventLogged")) {
            return
        }
        listeners.remove(listener)
    }

    fun setConsentStatus(status: ConsentStatus) {
        if (!checkMainThread("SetConsentStatus") || !ensureSession()) {
            return
        }
        consentStatus = status
        if (status == ConsentStatus.UNKNOWN) {
            store.deleteKey(CONSENT_KEY)
        } else {
            store.setString(CONSENT_KEY, Labels.forConsent(status))
        }
        store.save()
        AssignmentLog.info("Consent status " + Labels.forConsent(status) + "; it is sent with every event from now on.")
    }

    fun addCustomUserId(source: String?, id: String?) {
        if (source.isNullOrEmpty() || id.isNullOrEmpty()) {
            AssignmentLog.error("AddCustomUserId needs a non-empty source and id; call ignored.")
            return
        }
        if (!checkMainThread("AddCustomUserId") || !ensureSession()) {
            return
        }
        val changed = storeCustomUserId(source, id)
        // Before the group is decided the pair is only stored; the first upliftAssignment carries it.
        if (changed && current != null) {
            emitAssignment()
        }
    }

    fun reportCustomId(customId: String?, source: String?) {
        if (!checkMainThread(REPORT_CUSTOM_ID) || !ensureSession()) {
            return
        }
        if (!checkId(REPORT_CUSTOM_ID, "customId", customId) ||
            (source != null && !checkId(REPORT_CUSTOM_ID, "source", source)) ||
            !checkUserId(REPORT_CUSTOM_ID)
        ) {
            return
        }
        if (!reportedCustomIds.add(Pair(source, customId!!))) {
            AssignmentLog.info("Custom id already sent this session; $CUSTOM_ID_MAPPING_EVENT not sent again.")
            return
        }
        val payload = LinkedHashMap<String, Any?>()
        payload["assignment_user_id"] = userId
        payload["custom_id"] = customId
        if (source != null) {
            payload["custom_id_source"] = source
        }
        payload["session_id"] = sessionId
        payload["activity_date_utc"] = UtcTime.formatDate(clock.utcNowMs)
        emit(CUSTOM_ID_MAPPING_EVENT, payload)
    }

    fun setAssignmentMode(mode: AssignmentMode) {
        if (!checkMainThread("SetAssignmentMode")) {
            return
        }
        if (mode == this.mode) {
            return
        }
        val decided = current
        if (decided != null) {
            AssignmentLog.error(
                "SetAssignmentMode(" + mode.logName + ") was called after the group was decided this session " +
                    "(group " + decided.label + ", source " + decided.configSource + "); call ignored. Set the mode " +
                    "before anything reads Current, TagPlacement or ReportAdsInit."
            )
            return
        }
        this.mode = mode
        AssignmentLog.info("Assignment mode " + mode.logName + " for this session.")
    }

    fun reportClientAssignment(group: Group, providerUserId: String?, experimentId: String?) {
        val api = "ReportClientAssignment"
        if (!checkMainThread(api) || !ensureSession()) {
            return
        }
        if (mode != AssignmentMode.CLIENT_MANAGED) {
            AssignmentLog.error("$api needs SetAssignmentMode(AssignmentMode.ClientManaged) first; call ignored.")
            return
        }
        if (group != Group.METICA && group != Group.BASELINE) {
            AssignmentLog.error("$api needs Group.Metica or Group.Baseline, was ${group.logName}; call ignored.")
            return
        }
        // A null provider id means "not known yet" (the Metica SDK id arrives only with its init response).
        if ((providerUserId != null && !checkId(api, "providerUserId", providerUserId)) ||
            (experimentId != null && !checkId(api, "experimentId", experimentId)) ||
            !checkUserId(api)
        ) {
            return
        }
        var experiment = ""
        if (experimentId != null) {
            experiment = experimentId
        }
        val decided = current
        if (decided != null) {
            if (decided.group != group || decided.experimentId != experiment) {
                AssignmentLog.error(
                    api + "(" + Labels.forGroup(group) + ", experiment \"" + experiment + "\") differs from the " +
                        "group already reported this session (" + decided.label + ", experiment \"" +
                        decided.experimentId + "\"); the group is fixed for the session; call ignored."
                )
                return
            }
            if (providerUserId == null || providerUserId == this.providerUserId) {
                AssignmentLog.info("The same client assignment was already reported this session; nothing sent.")
                return
            }
            this.providerUserId = providerUserId
            AssignmentLog.info("Provider user id reported; sending $ASSIGNMENT_EVENT with it.")
            emitAssignment()
            return
        }
        this.providerUserId = providerUserId
        val reported = AssignmentResult(
            group, group == Group.METICA, true, experiment, "", 0, -1, userId, sessionId,
            AssignmentResult.SOURCE_CLIENT_MANAGED, false, null
        )
        current = reported
        lastSeenUtcDay = UtcTime.dayNumber(clock.utcNowMs)
        var message = "Client-managed group " + reported.label + ", experiment \"" + experiment + "\""
        if (providerUserId == null) {
            message += ", provider user id not known yet"
        }
        AssignmentLog.info(message)
        if (!sender.isConfigured) {
            AssignmentLog.warning("ABAssignment.Initialize has not been called yet; events are queued until it is.")
        }
        emitAssignment()
    }

    fun reportRemoteConfig(status: RemoteConfigStatus, valueOrNull: String?, errorOrNull: String?) {
        if (!checkMainThread("ReportRemoteConfig") || !ensureSession()) {
            return
        }
        if (mode == AssignmentMode.CLIENT_MANAGED) {
            AssignmentLog.warning(
                "ReportRemoteConfig is ignored in client-managed mode: the value is not cached and " +
                    "$CONFIG_FETCH_EVENT is not sent."
            )
            return
        }
        val fetchStatus: String
        var error = errorOrNull
        when (status) {
            RemoteConfigStatus.SUCCESS -> {
                if (valueOrNull.isNullOrEmpty()) {
                    fetchStatus = "missing"
                } else {
                    val parsed = AssignmentConfig.tryParse(valueOrNull)
                    val config = parsed.config
                    if (config != null) {
                        // A failed save must not stop the value from deciding this session, so a kill switch received
                        // before the group is needed still applies.
                        var cached: Boolean
                        try {
                            cached = cacheConfig(valueOrNull)
                        } catch (e: Exception) {
                            cached = false
                            AssignmentLog.error(
                                "Saving the remote config failed; it is not cached for later sessions: $e"
                            )
                        }
                        fetchStatus = "success"
                        if (current == null) {
                            remoteThisSession = config
                            AssignmentLog.info(
                                "Remote config \"" + config.experimentId +
                                    "\" received before the group was needed; it applies to this session."
                            )
                        } else if (cached) {
                            AssignmentLog.info(
                                "Cached remote config \"" + config.experimentId +
                                    "\"; the group is already decided, so it applies from the next session."
                            )
                        }
                    } else {
                        fetchStatus = "invalid"
                        error = parsed.error
                        AssignmentLog.warning("Remote config value is invalid and was ignored: " + parsed.error)
                    }
                }
            }
            RemoteConfigStatus.FETCH_FAILED -> fetchStatus = "fetch_failed"
            RemoteConfigStatus.ACTIVATION_FAILED -> fetchStatus = "activation_failed"
        }

        if (configFetchSent) {
            if (!configFetchTimedOut || configFetchLateSent) {
                AssignmentLog.info(
                    "Fetch result $fetchStatus was not sent: $CONFIG_FETCH_EVENT was already sent this session."
                )
                return
            }
            configFetchLateSent = true
        }
        configFetchSent = true
        emitConfigFetch(fetchStatus, error)
    }

    fun reportAdsInit(stage: AdsInitStage, errorOrNull: String?, meticaInternalGroup: String?, forcedHoldout: Boolean?) {
        if (!checkMainThread("ReportAdsInit")) {
            return
        }
        if (mode == AssignmentMode.CLIENT_MANAGED && current == null) {
            // Never decides the group. Started only records the time; an outcome needs the reported group.
            if (!ensureSession()) {
                return
            }
            if (stage != AdsInitStage.STARTED) {
                AssignmentLog.error(
                    "Ads init outcome " + stage.logName + " was ignored: call ReportClientAssignment before " +
                        "reporting the outcome in client-managed mode."
                )
                return
            }
        } else if (ensureAssigned() == null) {
            return
        }
        if (stage == AdsInitStage.STARTED) {
            if (adsInitStarted && !adsInitSkippedRetryAllowed) {
                AssignmentLog.warning("Ads init Started was reported twice; the second report is ignored.")
                return
            }
            // A Started after skipped_low_memory opens a new attempt: its outcome and 30 s timeout count from here.
            adsInitRetried = adsInitRetried || adsInitSkippedRetryAllowed
            adsInitSkippedRetryAllowed = false
            adsInitOutcomeSent = false
            adsInitTimeoutSent = false
            adsInitStarted = true
            adsInitStartMs = clock.elapsedMilliseconds
            return
        }
        if (adsInitOutcomeSent) {
            AssignmentLog.warning(
                "Ads init outcome " + stage.logName + " was ignored: an outcome was already reported this session."
            )
            return
        }
        val outcome = when (stage) {
            AdsInitStage.SUCCEEDED -> "success"
            AdsInitStage.FAILED -> "failed"
            AdsInitStage.SKIPPED_LOW_MEMORY -> "skipped_low_memory"
            AdsInitStage.STARTED -> return
        }
        val payload = adsInitPayload(outcome)
        if (stage == AdsInitStage.SUCCEEDED) {
            if (meticaInternalGroup != null) {
                payload["metica_internal_group"] = meticaInternalGroup
            }
            if (forcedHoldout != null) {
                payload["forced_holdout"] = forcedHoldout
            }
        }
        if (stage == AdsInitStage.FAILED && !errorOrNull.isNullOrEmpty()) {
            payload["error"] = truncate(errorOrNull)
        }
        adsInitOutcomeSent = true
        // skipped_low_memory is provisional: one later Started plus one outcome may still be reported.
        adsInitSkippedRetryAllowed = stage == AdsInitStage.SKIPPED_LOW_MEMORY && !adsInitRetried
        emit(ADS_INIT_EVENT, payload)
    }

    fun flushEvents() {
        if (!checkMainThread("FlushEvents")) {
            return
        }
        sender.trySend()
    }

    fun tick() {
        if (!sessionStarted || !checkMainThread("Tick")) {
            return
        }
        val now = clock.elapsedMilliseconds
        // No fetch deadline in client-managed mode: the game does not report the Firebase fetch.
        if (mode == AssignmentMode.AUTOMATIC && !configFetchSent && now - initMs >= CONFIG_FETCH_TIMEOUT_MS) {
            configFetchSent = true
            configFetchTimedOut = true
            emitConfigFetch("timeout", null)
        }
        // Client-managed: Started may come before the group is reported; the timeout waits for the report.
        if (adsInitStarted && current != null && !adsInitOutcomeSent && !adsInitTimeoutSent &&
            now - adsInitStartMs >= ADS_INIT_TIMEOUT_MS
        ) {
            adsInitTimeoutSent = true
            emit(ADS_INIT_EVENT, adsInitPayload("pending_timeout"))
        }
        if (current != null) {
            checkDayChange()
        }
        sender.trySend()
    }

    fun onApplicationResumed() {
        if (!sessionStarted || !checkMainThread("OnApplicationResumed")) {
            return
        }
        if (!foregroundSeen) {
            foregroundSeen = true
            // A process started in the background (a push, a job) starts the session but not the fetch window, so the
            // game gets the full 10 s once it is opened. Unity starts its session only in a foreground player.
            initMs = clock.elapsedMilliseconds
        }
        if (current != null) {
            checkDayChange()
        }
        sender.trySend()
    }

    /** The app is going to the background: send what is queued now. */
    fun onApplicationPaused() {
        if (!sessionStarted || !checkMainThread("OnApplicationPaused")) {
            return
        }
        sender.sendNow()
    }

    fun setDebugOverride(group: Group?) {
        if (!checkMainThread("SetDebugOverride")) {
            return
        }
        if (!isDevelopmentBuild()) {
            AssignmentLog.warning("SetDebugOverride is ignored outside development builds.")
            return
        }
        if (group != null) {
            store.setString(DEBUG_KEY, Labels.forGroup(group))
            AssignmentLog.info(
                "Debug override set to " + Labels.forGroup(group) + "; it applies the next time the group is decided."
            )
        } else {
            store.deleteKey(DEBUG_KEY)
            AssignmentLog.info("Debug override cleared; this applies the next time the group is decided.")
        }
        store.save()
    }

    /**
     * Stores [userId] as the generated user id if none is stored yet and the session has not started. For a wrapper
     * that carries over an id stored elsewhere (for example the Unity package's PlayerPrefs).
     */
    fun seedUserId(userId: String): Boolean {
        if (!checkMainThread("SeedUserId")) {
            return false
        }
        if (sessionStarted) {
            AssignmentLog.error("SeedUserId was called after the session started; call ignored.")
            return false
        }
        if (userId.isEmpty() || !store.getString(USER_ID_KEY).isNullOrEmpty()) {
            return false
        }
        store.setString(USER_ID_KEY, userId)
        store.save()
        return true
    }

    private fun decide(): AssignmentResult {
        val failure = sessionError
        if (failure != null) {
            return AssignmentResult.createUnassigned(
                userId, sessionId, AssignmentResult.SOURCE_UNASSIGNED_ERROR, failure
            )
        }
        val config: AssignmentConfig
        val source: String
        val fresh = remoteThisSession
        val cached = fresh ?: tryLoadCachedConfig()
        if (fresh != null) {
            config = fresh
            source = AssignmentResult.SOURCE_REMOTE_THIS_SESSION
        } else if (cached != null) {
            config = cached
            source = AssignmentResult.SOURCE_CACHED_REMOTE
        } else {
            return AssignmentResult.createUnassigned(
                userId, sessionId, AssignmentResult.SOURCE_UNASSIGNED_WAITING,
                "no Firebase config received before the group was needed"
            )
        }

        val bucket = Bucketing.bucket(config.bucketingExperimentId, userId)
        val group = Bucketing.groupFor(bucket, config.meticaPercentageBasisPoints)
        val runMetica: Boolean
        if (config.enabled) {
            runMetica = applyDebugOverride(group == Group.METICA)
        } else {
            runMetica = false
            warnIfDebugOverrideIgnored()
        }
        val isNew = recordEnrollment(config.experimentId)
        return AssignmentResult(
            group, runMetica, config.enabled, config.experimentId, config.bucketingExperimentId,
            config.meticaPercentageBasisPoints, bucket, userId, sessionId, source, isNew, null
        )
    }

    private fun warnIfDebugOverrideIgnored() {
        if (isDevelopmentBuild() && !store.getString(DEBUG_KEY).isNullOrEmpty()) {
            AssignmentLog.warning("Debug override ignored: the kill switch is on (\"enabled\": false).")
        }
    }

    private fun applyDebugOverride(runMetica: Boolean): Boolean {
        if (isDevelopmentBuild()) {
            val value = store.getString(DEBUG_KEY)
            if (value == Labels.METICA) {
                AssignmentLog.warning("Debug override active: routing to Metica.")
                return true
            }
            if (value == Labels.BASELINE || value == Labels.UNASSIGNED) {
                AssignmentLog.warning("Debug override active: not routing to Metica.")
                return false
            }
        }
        return runMetica
    }

    private fun loadConsentStatus(): ConsentStatus {
        val stored = store.getString(CONSENT_KEY)
        if (stored == Labels.CONSENT_GRANTED) {
            return ConsentStatus.GRANTED
        }
        if (stored == Labels.CONSENT_DENIED) {
            return ConsentStatus.DENIED
        }
        return ConsentStatus.UNKNOWN
    }

    private fun loadOrCreateUserId(): String {
        val stored = store.getString(USER_ID_KEY)
        if (!stored.isNullOrEmpty()) {
            return stored
        }
        val created = newId()
        store.setString(USER_ID_KEY, created)
        store.save()
        return created
    }

    private fun tryLoadCachedConfig(): AssignmentConfig? {
        val stored = store.getString(CONFIG_KEY)
        if (stored.isNullOrEmpty()) {
            return null
        }
        val parsed = Json.tryParse(stored)
        val json = (parsed.value as? Map<*, *>)?.get("value") as? String
        if (!parsed.success || json == null) {
            AssignmentLog.warning("Cached remote config is unreadable and was ignored.")
            return null
        }
        val config = AssignmentConfig.tryParse(json)
        if (config.config == null) {
            AssignmentLog.warning("Cached remote config is invalid (" + config.error + ") and was ignored.")
            return null
        }
        return config.config
    }

    /** Returns false if the store reported that the value was not saved. */
    private fun cacheConfig(json: String): Boolean {
        val stored = LinkedHashMap<String, Any?>()
        stored["value"] = json
        stored["received_at_utc"] = UtcTime.formatDateTime(clock.utcNowMs)
        store.setString(CONFIG_KEY, Json.write(stored))
        return store.save()
    }

    /** Returns true if this is the first session of the device under the experiment. */
    private fun recordEnrollment(experimentId: String): Boolean {
        var records = ArrayList<Any?>()
        val stored = store.getString(ENROLLMENT_KEY)
        if (!stored.isNullOrEmpty()) {
            val parsed = Json.tryParse(stored)
            val list = parsed.value
            if (parsed.success && list is ArrayList<*>) {
                @Suppress("UNCHECKED_CAST")
                records = list as ArrayList<Any?>
            } else {
                AssignmentLog.warning("Stored enrolment records are unreadable and were reset.")
            }
        }
        for (record in records) {
            if (record is List<*> && record.size == 2 && record[0] is String && record[0] == experimentId) {
                return false
            }
        }
        records.add(arrayListOf(experimentId, UtcTime.formatDateTime(clock.utcNowMs)))
        while (records.size > MAX_ENROLLMENTS) {
            records.removeAt(0)
        }
        store.setString(ENROLLMENT_KEY, Json.write(records))
        store.save()
        return true
    }

    /** Stores the pair; returns false if it was already stored with the same id. */
    private fun storeCustomUserId(source: String, id: String): Boolean {
        val ids = loadCustomIds()
        if (ids[source] == id) {
            return false
        }
        ids[source] = id
        store.setString(CUSTOM_IDS_KEY, Json.write(LinkedHashMap<String, Any?>(ids)))
        store.save()
        return true
    }

    private fun loadCustomIds(): LinkedHashMap<String, String> {
        val ids = LinkedHashMap<String, String>()
        val stored = store.getString(CUSTOM_IDS_KEY)
        if (stored.isNullOrEmpty()) {
            return ids
        }
        val parsed = Json.tryParse(stored)
        val fields = parsed.value as? Map<*, *>
        if (!parsed.success || fields == null) {
            AssignmentLog.warning("Stored custom user ids are unreadable and were ignored.")
            return ids
        }
        for ((key, value) in fields) {
            if (value is String) {
                ids[key as String] = value
            }
        }
        return ids
    }

    private fun checkDayChange() {
        val today = UtcTime.dayNumber(clock.utcNowMs)
        if (today == lastSeenUtcDay) {
            return
        }
        lastSeenUtcDay = today
        if (store.getString(DAILY_KEY) == dailyMarker(current!!.experimentId, UtcTime.formatDate(clock.utcNowMs))) {
            return
        }
        emitAssignment()
    }

    private fun emitAssignment() {
        val r = current!!
        val date = UtcTime.formatDate(clock.utcNowMs)
        val payload = LinkedHashMap<String, Any?>()
        payload["experiment_id"] = r.experimentId
        payload["group"] = r.label
        payload["metica_route"] = r.runMetica
        if (r.configSource == AssignmentResult.SOURCE_CLIENT_MANAGED) {
            // Two different ids: the one the game's ad stack uses (left out until known), and the library's own (also
            // the event userId).
            val provider = providerUserId
            if (provider != null) {
                payload["provider_user_id"] = provider
            }
            payload["assignment_user_id"] = r.userId
        } else if (r.group != Group.UNASSIGNED) {
            payload["metica_percentage"] = percentageValue(r.meticaPercentageBasisPoints)
            payload["bucketing_experiment_id"] = r.bucketingExperimentId
            payload["bucket"] = r.bucket.toLong()
        }
        // remote_this_session / cached_remote when assigned; unassigned_waiting / unassigned_error when not;
        // client_managed when the game reported the group.
        payload["config_source"] = r.configSource
        payload["session_id"] = r.sessionId
        payload["activity_date_utc"] = date
        val omittedSources = ArrayList<String>()
        val customIds = encodeCustomIds(loadCustomIds(), omittedSources)
        // One line per source, with the same text as the Unity and iOS libraries.
        for (source in omittedSources) {
            AssignmentLog.error(
                "Custom user id \"" + source + "\" was left out of custom_user_ids: it does not fit in " +
                    EventValidation.MAX_STRING_LENGTH + " characters with the other ids."
            )
        }
        if (customIds.isNotEmpty()) {
            payload["custom_user_ids"] = customIds
        }
        if (r.error != null) {
            payload["error"] = r.error
        }
        store.setString(DAILY_KEY, dailyMarker(r.experimentId, date))
        emit(ASSIGNMENT_EVENT, payload)
    }

    private fun emitConfigFetch(fetchStatus: String, error: String?) {
        val payload = LinkedHashMap<String, Any?>()
        payload["rc_received"] = fetchStatus == "success"
        payload["fetch_status"] = fetchStatus
        payload["fetch_latency_ms"] = clock.elapsedMilliseconds - initMs
        payload["session_id"] = sessionId
        payload["activity_date_utc"] = UtcTime.formatDate(clock.utcNowMs)
        if (!error.isNullOrEmpty()) {
            payload["error"] = truncate(error)
        }
        emit(CONFIG_FETCH_EVENT, payload)
    }

    /** network = the primary network this session's route starts: metica when routing to Metica, else applovin. */
    private fun adsInitPayload(outcome: String): LinkedHashMap<String, Any?> {
        val r = current!!
        var network = "applovin"
        if (r.runMetica) {
            network = "metica"
        }
        var elapsed = 0L
        if (adsInitStarted) {
            elapsed = clock.elapsedMilliseconds - adsInitStartMs
        }
        val payload = LinkedHashMap<String, Any?>()
        payload["session_id"] = r.sessionId
        payload["experiment_id"] = r.experimentId
        payload["group"] = r.label
        payload["network"] = network
        payload["outcome"] = outcome
        payload["elapsed_ms"] = elapsed
        payload["activity_date_utc"] = UtcTime.formatDate(clock.utcNowMs)
        return payload
    }

    /**
     * Queues the event for Metica, then gives a copy to the listeners. A listener can neither change nor stop delivery
     * to Metica.
     */
    private fun emit(eventName: String, payload: LinkedHashMap<String, Any?>) {
        // consent_status is added at send time, so it counts towards the key limit here.
        val validation = EventValidation.tryValidate(eventName, payload, 1)
        if (!validation.isValid) {
            AssignmentLog.error("Event $eventName is invalid and was dropped: " + validation.error)
            return
        }
        EventValidation.capStrings(payload)
        val e = QueuedEvent(eventName, payload)
        e.eventId = UUID.randomUUID().toString()
        e.eventTimeMs = clock.utcNowMs
        e.userId = userId
        e.appVersion = appVersion
        queue.enqueue(e)
        notifyListeners(eventName, e.payload)
        sender.trySend()
    }

    /**
     * Each listener gets a read-only copy with consent_status as it is now. A listener that throws is logged and
     * skipped; the others and the Metica queue are not affected.
     */
    private fun notifyListeners(eventName: String, payload: Map<String, Any?>) {
        if (listeners.isEmpty()) {
            return
        }
        val values = LinkedHashMap<String, Any?>(payload)
        values["consent_status"] = Labels.forConsent(consentStatus)
        val copy: Map<String, Any?> = Collections.unmodifiableMap(values)
        // A listener may add or remove listeners; iterate over a snapshot.
        for (listener in listeners.toTypedArray()) {
            try {
                listener.onEventLogged(eventName, copy)
            } catch (ex: Throwable) {
                // Throwable, not Exception: a Kotlin listener's TODO() or failed check() must not break delivery,
                // as any listener exception cannot in the Unity package.
                AssignmentLog.error(
                    "An EventLogged listener threw for $eventName; Metica delivery is not affected: $ex"
                )
            }
        }
    }

    /**
     * An event stored by Unity 0.1.0 has only a name and payload. It gets a new id, the current time and the user.
     */
    private fun completeOldEvent(e: QueuedEvent) {
        e.eventId = UUID.randomUUID().toString()
        e.eventTimeMs = clock.utcNowMs
        e.userId = userId
        // Unity 0.1.0 cut errors at 256 characters; ingestion would accept a longer string and drop it later.
        EventValidation.capStrings(e.payload)
    }

    /**
     * State changes and storage access are main-thread only. In tests the main thread is not known until the first
     * use.
     */
    private fun checkMainThread(api: String): Boolean {
        if (mainThreadId == -1L || Thread.currentThread().id == mainThreadId) {
            return true
        }
        AssignmentLog.error("$api must be called on the main thread; call ignored.")
        return false
    }

    /** Without the generated user id (storage failure) an event could not be tied to the player. */
    private fun checkUserId(api: String): Boolean {
        if (userId.isEmpty()) {
            AssignmentLog.error("$api: the generated user id could not be loaded this session; call ignored.")
            return false
        }
        return true
    }

    companion object {
        const val USER_ID_KEY = "metica_assignment_user_id_v1"
        const val CONFIG_KEY = "metica_assignment_config_v1"
        const val ENROLLMENT_KEY = "metica_assignment_v1"
        const val DAILY_KEY = "metica_assignment_daily_v1"
        const val CUSTOM_IDS_KEY = "metica_assignment_custom_ids_v1"
        const val DEBUG_KEY = "metica_assignment_debug_v1"
        const val CONSENT_KEY = "metica_assignment_consent_v1"

        const val ASSIGNMENT_EVENT = "upliftAssignment"
        const val CONFIG_FETCH_EVENT = "upliftConfigFetch"
        const val ADS_INIT_EVENT = "upliftAdsInit"
        const val CUSTOM_ID_MAPPING_EVENT = "upliftCustomIdMapping"

        const val CONFIG_FETCH_TIMEOUT_MS = 10000L
        const val ADS_INIT_TIMEOUT_MS = 30000L

        private const val MAX_ENROLLMENTS = 8
        private const val MAX_ERROR_LENGTH = 256

        private const val REPORT_CUSTOM_ID = "ReportCustomId"

        /**
         * source=id pairs, URL-encoded, sorted by source, comma separated. Empty when none. At most 200 characters (the
         * payload string limit): a pair that does not fit is left out whole and its source is added to
         * [omittedSources], so no id is ever cut.
         */
        fun encodeCustomIds(ids: Map<String, String>, omittedSources: MutableList<String>): String {
            val sources = ids.keys.sorted()
            val sb = StringBuilder()
            for (source in sources) {
                val pair = DotNetText.escapeDataString(source) + "=" + DotNetText.escapeDataString(ids.getValue(source))
                var length = pair.length
                if (sb.isNotEmpty()) {
                    length++
                }
                if (sb.length + length > EventValidation.MAX_STRING_LENGTH) {
                    omittedSources.add(source)
                    continue
                }
                if (sb.isNotEmpty()) {
                    sb.append(',')
                }
                sb.append(pair)
            }
            return sb.toString()
        }

        /** Null or empty means unknown (null); a longer value is capped like a payload string. */
        fun normalizeAppVersion(appVersion: String?): String? {
            if (appVersion.isNullOrEmpty()) {
                return null
            }
            return EventValidation.cap(appVersion)
        }

        /** Guid.NewGuid().ToString("N"): 32 lowercase hex digits. */
        private fun newId(): String = UUID.randomUUID().toString().replace("-", "")

        /**
         * An id is sent as given, so it must be non-blank and short enough not to be cut at 200 characters.
         */
        private fun checkId(api: String, name: String, value: String?): Boolean {
            if (DotNetText.isNullOrWhiteSpace(value)) {
                AssignmentLog.error("$api needs a non-blank $name; call ignored.")
                return false
            }
            if (value!!.length > EventValidation.MAX_STRING_LENGTH) {
                AssignmentLog.error(
                    "$api: $name is longer than ${EventValidation.MAX_STRING_LENGTH} characters; call ignored."
                )
                return false
            }
            return true
        }

        /** Always a double (50 is sent as 50.0), so the event field always has one type. */
        private fun percentageValue(basisPoints: Int): Double = basisPoints / 100.0

        private fun dailyMarker(experimentId: String, date: String): String = "$experimentId|$date"

        private fun routeText(runMetica: Boolean): String {
            if (runMetica) {
                return "metica"
            }
            return "own"
        }

        private fun truncate(text: String?): String? {
            if (text == null || text.length <= MAX_ERROR_LENGTH) {
                return text
            }
            return text.substring(0, MAX_ERROR_LENGTH)
        }
    }
}
