package com.metica.abassignment

/**
 * One event waiting for Metica ingestion. The id, time and user are fixed when the event is logged, so a retry sends
 * the same event.
 */
internal class QueuedEvent(
    val name: String,
    /** Flat; consent_status is added at send time. */
    var payload: MutableMap<String, Any?>,
) {
    /** Lowercase UUID v4. */
    var eventId: String = ""

    /** Unix epoch milliseconds when the event was logged. */
    var eventTimeMs: Long = 0

    var userId: String = ""

    /** The app version when the event was logged; null when unknown, and then not sent. */
    var appVersion: String? = null
}

/**
 * Persisted, bounded FIFO of events waiting for Metica ingestion. An event leaves it only when ingestion accepted it or
 * rejected it for good. Main thread only.
 */
internal class EventQueue(private val store: KeyValueStore) {
    private val events = ArrayList<QueuedEvent>()

    // Reading the stored queue threw this session. Nothing is written then, so the events stored by earlier sessions
    // are not overwritten and load in the next session.
    private var readFailed = false

    val count: Int
        get() = events.size

    /**
     * Loads events left over from earlier sessions. [completeOldEvent] fills in the id, time and user of an event
     * stored by Unity 0.1.0, which kept only the name and payload. The device fields stored by Unity 1.0.0 ("env") are
     * ignored, so those events are sent without them. An event that is unreadable or cannot be sent is dropped with a
     * warning, and the stored queue is written again at once without it.
     */
    fun load(completeOldEvent: (QueuedEvent) -> Unit) {
        events.clear()
        val stored: String?
        try {
            stored = store.getString(STORE_KEY)
        } catch (e: Exception) {
            readFailed = true
            throw e
        }
        if (stored.isNullOrEmpty()) {
            return
        }
        val parsed = Json.tryParse(stored)
        val items = parsed.value as? List<*>
        if (!parsed.success || items == null) {
            AssignmentLog.warning("Stored event queue is unreadable and was cleared: " + (parsed.error ?: ""))
            store.deleteKey(STORE_KEY)
            return
        }
        var changed = false
        for (item in items) {
            val entry = item as? Map<*, *>
            val eventName = entry?.get(NAME_FIELD) as? String
            val fields = entry?.get(PAYLOAD_FIELD) as? Map<*, *>
            if (entry == null || eventName == null || fields == null) {
                AssignmentLog.warning("Dropped an unreadable stored event.")
                changed = true
                continue
            }
            if (!canBeSent(fields)) {
                AssignmentLog.warning("Dropped a stored event that cannot be sent: " + eventName + ".")
                changed = true
                continue
            }
            val e = QueuedEvent(eventName, toValues(fields))
            val eventId = entry[ID_FIELD] as? String
            val eventTimeMs = (entry[TIME_FIELD] as? JsonNumber)?.toLongOrDouble() as? Long
            val userId = entry[USER_FIELD] as? String
            if (eventId != null && eventTimeMs != null && userId != null) {
                e.eventId = eventId
                e.eventTimeMs = eventTimeMs
                e.userId = userId
            } else {
                completeOldEvent(e)
                changed = true
            }
            val appVersion = entry[APP_VERSION_FIELD] as? String
            if (appVersion != null) {
                e.appVersion = appVersion
            }
            events.add(e)
        }
        if (changed) {
            persist()
        }
    }

    fun enqueue(e: QueuedEvent) {
        // Round-trip through JSON so values have the same types whether the event is sent now or after a restart.
        e.payload = roundTrip(e.payload)
        events.add(e)
        while (events.size > CAPACITY) {
            AssignmentLog.warning("Event queue is full; dropped the oldest event " + events[0].name + ".")
            events.removeAt(0)
        }
        persist()
    }

    /**
     * Up to [max] events from the front of the queue, in order, with the same user id (the user id is also a query
     * parameter of the request).
     */
    fun peekBatch(max: Int): List<QueuedEvent> {
        val batch = ArrayList<QueuedEvent>()
        for (e in events) {
            if (batch.size == max || (batch.isNotEmpty() && e.userId != batch[0].userId)) {
                break
            }
            batch.add(e)
        }
        return batch
    }

    /** Removes the events with these ids; ids no longer queued are ignored. */
    fun remove(eventIds: Collection<String>) {
        val removed = events.removeAll { eventIds.contains(it.eventId) }
        if (removed) {
            persist()
        }
    }

    private fun persist() {
        if (readFailed) {
            return
        }
        val items = ArrayList<Any?>(events.size)
        for (e in events) {
            val item = LinkedHashMap<String, Any?>()
            item[NAME_FIELD] = e.name
            item[PAYLOAD_FIELD] = e.payload
            item[ID_FIELD] = e.eventId
            item[TIME_FIELD] = e.eventTimeMs
            item[USER_FIELD] = e.userId
            item[APP_VERSION_FIELD] = e.appVersion
            items.add(item)
        }
        store.setString(STORE_KEY, Json.write(items))
        store.save()
    }

    companion object {
        const val CAPACITY = 100
        const val STORE_KEY = "metica_assignment_queue_v1"

        private const val NAME_FIELD = "name"
        private const val PAYLOAD_FIELD = "payload"

        // Absent in queues stored by Unity 0.1.0; such events get them on load.
        private const val ID_FIELD = "id"
        private const val TIME_FIELD = "time"
        private const val USER_FIELD = "user"

        // Absent in queues stored by Unity 2.2.1 and earlier; such events are sent without an app version.
        private const val APP_VERSION_FIELD = "app_version"

        private fun roundTrip(values: Map<String, Any?>): MutableMap<String, Any?> {
            val copy = Json.tryParse(Json.write(values)).value as Map<*, *>
            return toValues(copy)
        }

        // The library stores flat payloads of numbers in the double range. A number nested in an object or array, or
        // one outside the double range, comes from edited or damaged storage: it cannot be sent as stored, and Mono's
        // double.Parse would throw on every session start in Unity.
        private fun canBeSent(parsed: Map<*, *>): Boolean {
            for (value in parsed.values) {
                if (value is JsonNumber) {
                    if (value.toLongOrDouble() == null) {
                        return false
                    }
                } else if (containsNumber(value)) {
                    return false
                }
            }
            return true
        }

        private fun containsNumber(value: Any?): Boolean {
            if (value is JsonNumber) {
                return true
            }
            if (value is Map<*, *>) {
                for (item in value.values) {
                    if (containsNumber(item)) {
                        return true
                    }
                }
            }
            if (value is List<*>) {
                for (item in value) {
                    if (containsNumber(item)) {
                        return true
                    }
                }
            }
            return false
        }

        private fun toValues(parsed: Map<*, *>): MutableMap<String, Any?> {
            val values = LinkedHashMap<String, Any?>(parsed.size)
            for ((key, value) in parsed) {
                if (value is JsonNumber) {
                    values[key as String] = value.toLongOrDouble()
                } else {
                    values[key as String] = value
                }
            }
            return values
        }
    }
}
