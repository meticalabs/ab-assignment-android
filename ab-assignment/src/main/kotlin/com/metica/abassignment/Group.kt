package com.metica.abassignment

/**
 * The assigned group of a device for the experiment in effect.
 */
public enum class Group(internal val logName: String) {
    /**
     * No group this session: no Firebase config had arrived when the group was needed, or deciding failed. The game
     * runs its own ad code. In client-managed mode: the game has not reported a group yet.
     */
    UNASSIGNED("Unassigned"),

    /** Assigned Metica on. */
    METICA("Metica"),

    /** Assigned Metica off: the game runs its own ad code. */
    BASELINE("Baseline"),
}

/**
 * Who decides the group this session ([ABAssignment.setAssignmentMode]). Not persisted.
 */
public enum class AssignmentMode(internal val logName: String) {
    /** Default: the library decides the group from the Firebase value (or cache) on first need. */
    AUTOMATIC("Automatic"),

    /**
     * The game decides the group itself and reports it with [ABAssignment.reportClientAssignment]; the library never
     * decides or changes it.
     */
    CLIENT_MANAGED("ClientManaged"),
}

/**
 * Outcome of a Remote Config fetch, as reported by the game.
 */
public enum class RemoteConfigStatus {
    /**
     * Fetch and activation succeeded. Pass the metica_assignment value if its source is remote, otherwise null
     * (reported as "missing"). A valid value decides this session's group if the group has not been needed yet.
     */
    SUCCESS,

    /** The fetch failed (offline, throttled, error). */
    FETCH_FAILED,

    /** The fetch succeeded but activation failed. */
    ACTIVATION_FAILED,
}

/**
 * Stage of the primary ad network init, as reported by the game.
 */
public enum class AdsInitStage(internal val logName: String) {
    STARTED("Started"),
    SUCCEEDED("Succeeded"),
    FAILED("Failed"),
    SKIPPED_LOW_MEMORY("SkippedLowMemory"),
}

/**
 * The player's GDPR consent from the game's own prompt (not the TCF ad consent). The library only passes it on in the
 * consent_status field of its events; it never changes what is sent or the group.
 */
public enum class ConsentStatus {
    /** The game has not set a status. Never treated as given. */
    UNKNOWN,
    GRANTED,
    DENIED,
}

internal object Labels {
    const val METICA = "metica"
    const val BASELINE = "baseline"
    const val UNASSIGNED = "unassigned"

    const val CONSENT_UNKNOWN = "unknown"
    const val CONSENT_GRANTED = "granted"
    const val CONSENT_DENIED = "denied"

    fun forGroup(group: Group): String = when (group) {
        Group.METICA -> METICA
        Group.BASELINE -> BASELINE
        Group.UNASSIGNED -> UNASSIGNED
    }

    fun forConsent(status: ConsentStatus): String = when (status) {
        ConsentStatus.GRANTED -> CONSENT_GRANTED
        ConsentStatus.DENIED -> CONSENT_DENIED
        ConsentStatus.UNKNOWN -> CONSENT_UNKNOWN
    }
}
