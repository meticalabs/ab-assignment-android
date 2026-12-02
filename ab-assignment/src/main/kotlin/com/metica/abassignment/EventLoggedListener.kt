package com.metica.abassignment

/**
 * Receives a read-only copy of every event when it is logged ([ABAssignment.addEventLoggedListener]).
 */
public fun interface EventLoggedListener {
    /**
     * [payload] is flat (String, Boolean, Long, Double or null values) and includes consent_status as it is at that
     * moment. Called on the main thread.
     */
    public fun onEventLogged(eventName: String, payload: Map<String, Any?>)
}
