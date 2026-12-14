package com.metica.abassignment

/**
 * Sends queued events to Metica ingestion the way the Metica SDK sends custom events, so they land in the same tables:
 * POST {base}/ingest/v1/events with an X-API-KEY header and a {"events":[...]} body of at most 10 events. One request
 * at a time, oldest events first. An event leaves the queue on a 2xx answer, or on a 4xx other than 408 and 429
 * (ingestion rejected it; retrying cannot help). Anything else keeps it queued and retries with exponential backoff
 * capped at 5 minutes. On Metica production the relay host takes over when the main host is unreachable or stalls; a
 * custom domain has no relay. Main thread only.
 *
 * @param jitter returns a factor in [0.5, 1.0] applied to each backoff delay.
 * @param consentStatus the consent label to put in consent_status at send time.
 * @param logRequests whether each request body is logged (development builds; release builds log no player ids).
 */
internal class MeticaIngestEventSender(
    private val queue: EventQueue,
    private val clock: Clock,
    private val transport: IngestTransport,
    private val jitter: () -> Double,
    private val consentStatus: () -> String,
    private val logRequests: () -> Boolean,
) {
    private class Host(val id: String, val baseUrl: String)

    private var appId: String = ""
    private var apiKey: String = ""
    private var platform: String? = null
    private var hosts: List<Host>? = null
    private var hostIndex = 0
    private var unreachableSends = 0

    private var inFlight = false
    private var failedSends = 0
    private var nextAttemptMs = 0L

    val isConfigured: Boolean
        get() = hosts != null

    /** The base URL events go to first. */
    val baseUrl: String
        get() = hosts!![0].baseUrl

    /**
     * @param baseUrl Metica production, or the normalised custom domain.
     * @param platform "android"; null where events are logged and discarded instead of sent (tests only).
     */
    fun configure(options: ABAssignmentOptions, baseUrl: String, platform: String?) {
        appId = options.appId!!
        apiKey = options.apiKey!!
        this.platform = platform
        hosts = hostsFor(baseUrl)
        hostIndex = 0
        if (platform == null) {
            AssignmentLog.warning(
                "Events are not sent from this platform (only Android and iOS); they are logged and discarded."
            )
        }
    }

    /** Sends the next batch if one is waiting, nothing is in flight and the backoff has passed. */
    fun trySend() {
        val configuredHosts = hosts
        if (configuredHosts == null || inFlight || queue.count == 0 || clock.elapsedMilliseconds < nextAttemptMs) {
            return
        }
        val batch = queue.peekBatch(MAX_BATCH_SIZE)
        val ids = HashSet<String>()
        for (e in batch) {
            ids.add(e.eventId)
        }
        val body = buildBody(batch, appId, platform, consentStatus())
        val currentPlatform = platform
        if (currentPlatform == null) {
            // Release builds log no player ids, so not the body either.
            if (logRequests()) {
                AssignmentLog.info("Not sent on this platform: $body")
            } else {
                AssignmentLog.info("Not sent on this platform: ${batch.size} event(s).")
            }
            queue.remove(ids)
            trySend()
            return
        }
        val host = configuredHosts[hostIndex]
        val url = buildUrl(host, appId, batch[0].userId, currentPlatform)
        if (logRequests()) {
            AssignmentLog.info("POST $url $body")
        }
        inFlight = true
        try {
            transport.post(url, apiKey, body) { response -> onResponse(host, ids, batch.size, response) }
        } catch (e: Exception) {
            AssignmentLog.error("Could not start the ingestion request: $e")
            onResponse(host, ids, batch.size, IngestResponse(error = e.message ?: e.toString()))
        }
    }

    /** The app is going to the background: send now rather than after the backoff. */
    fun sendNow() {
        nextAttemptMs = 0
        trySend()
    }

    private fun onResponse(host: Host, ids: Set<String>, count: Int, response: IngestResponse) {
        inFlight = false
        if (response.status > 0) {
            onAnswered(host, response.status)
        } else if (response.timedOut) {
            // A timeout is not told apart from a stalled upload, so any timeout counts as a stall and moves to the next
            // host at once; the SDK moves only on a stall after connecting.
            switchHost(host, "stalled")
        } else {
            onUnreachable(host)
        }

        if (response.status in 200..299) {
            queue.remove(ids)
            failedSends = 0
            nextAttemptMs = 0
            AssignmentLog.info(
                "Sent $count event(s) to Metica (HTTP ${response.status}, route ${host.id})."
            )
            trySend()
            return
        }
        if (isPermanentFailure(response.status)) {
            queue.remove(ids)
            failedSends = 0
            nextAttemptMs = 0
            AssignmentLog.error(
                "Metica ingestion rejected $count event(s) with HTTP ${response.status}; they were dropped. " +
                    "Check the app id and API key."
            )
            trySend()
            return
        }
        failedSends++
        val delay = backoffMs(failedSends, jitter())
        nextAttemptMs = clock.elapsedMilliseconds + delay
        var reason = response.error ?: ""
        if (response.status > 0) {
            reason = "HTTP " + response.status
        }
        // Info, not Warning: offline players retry for a long time, and games may report warnings as errors.
        AssignmentLog.info("Sending $count event(s) failed ($reason); retrying in $delay ms.")
    }

    // Host choice, as in the SDK's IngestHostSelector: an answer from the main host resets the count; a 5xx from the
    // relay counts as unreachable because the relay answers 502 when its own call to the backend fails.
    private fun onAnswered(host: Host, status: Long) {
        if (hostIndex != 0 && status in 500..599) {
            onUnreachable(host)
            return
        }
        unreachableSends = 0
    }

    private fun onUnreachable(host: Host) {
        unreachableSends++
        if (unreachableSends >= UNREACHABLE_SENDS_BEFORE_SWITCH) {
            switchHost(host, "unreachable")
        }
    }

    private fun switchHost(from: Host, reason: String) {
        val configuredHosts = hosts!!
        if (configuredHosts.size == 1) {
            return
        }
        hostIndex = (hostIndex + 1) % configuredHosts.size
        unreachableSends = 0
        AssignmentLog.info(
            "Ingestion host ${from.id} $reason; switching to ${configuredHosts[hostIndex].id}."
        )
    }

    companion object {
        const val PRODUCTION_BASE_URL = "https://api-global-gateway.prod-eu.metica.com"
        const val RELAY_BASE_URL = "https://relay.prod-eu.metica.com"

        const val MAX_BATCH_SIZE = 10
        const val MAX_BACKOFF_MS = 300000L

        // Two, as in the SDK, so one bad request on a working path does not move the route.
        private const val UNREACHABLE_SENDS_BEFORE_SWITCH = 2

        /** 4xx except 408 and 429: ingestion rejected the request and a retry cannot help. */
        fun isPermanentFailure(status: Long): Boolean = status in 400..499 && status != 408L && status != 429L

        /** 2^failedSends seconds times the jitter factor, capped at 5 minutes. */
        fun backoffMs(failedSends: Int, jitter: Double): Long {
            val exponential = 1000.0 * Math.pow(2.0, minOf(failedSends, 30).toDouble())
            return (minOf(exponential, MAX_BACKOFF_MS.toDouble()) * jitter).toLong()
        }

        // As the SDK's IngestHostSelector.hostsFor: only Metica production gets the relay behind it. A custom domain is
        // a single host, unless it resolves to the production URL itself.
        private fun hostsFor(baseUrl: String): List<Host> {
            if (baseUrl == PRODUCTION_BASE_URL) {
                return listOf(Host("ga", PRODUCTION_BASE_URL), Host("relay", RELAY_BASE_URL))
            }
            return listOf(Host("primary", baseUrl))
        }

        private fun buildUrl(host: Host, appId: String, userId: String, platform: String): String =
            host.baseUrl + "/ingest/v1/events?appId=" + encode(appId) + "&userId=" + encode(userId) +
                "&platform=" + platform

        /**
         * The request body. Each event has only what the uplift analysis needs: eventType (the event name), eventId,
         * appId, eventTime (epoch ms), userId, platform, appVersion (left out when unknown) and customPayload (with
         * consent_status).
         */
        fun buildBody(batch: List<QueuedEvent>, appId: String, platform: String?, consentStatus: String): String {
            val events = ArrayList<Any?>(batch.size)
            for (e in batch) {
                val payload = LinkedHashMap<String, Any?>(e.payload)
                payload["consent_status"] = consentStatus
                val item = LinkedHashMap<String, Any?>()
                item["eventType"] = e.name
                item["eventId"] = e.eventId
                item["appId"] = appId
                item["eventTime"] = e.eventTimeMs
                item["userId"] = e.userId
                item["platform"] = platform
                if (e.appVersion != null) {
                    item["appVersion"] = e.appVersion
                }
                item["customPayload"] = payload
                events.add(item)
            }
            val root = LinkedHashMap<String, Any?>()
            root["events"] = events
            return IngestJson.write(root)
        }

        /** The SDK's query encoding: trimmed, RFC 3986 percent-encoding, safe set A-Z a-z 0-9 - _ . *. */
        fun encode(value: String?): String {
            val sb = StringBuilder()
            for (b in DotNetText.utf8(DotNetText.trim(value ?: ""))) {
                val c = (b.toInt() and 0xFF).toChar()
                if ((c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') ||
                    c == '-' || c == '_' || c == '.' || c == '*'
                ) {
                    sb.append(c)
                } else {
                    sb.append('%').append(String.format(java.util.Locale.ROOT, "%02X", b.toInt() and 0xFF))
                }
            }
            return sb.toString()
        }
    }
}
