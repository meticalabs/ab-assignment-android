package com.metica.abassignment

/**
 * Settings for [ABAssignment.initialize]: the game's Metica app id and API key (the same values the game gives the
 * Metica SDK).
 */
public class ABAssignmentOptions @JvmOverloads constructor(
    /** The game's Metica app id, e.g. "myGame". */
    public val appId: String?,
    /** The game's Metica API key, sent as the X-API-KEY header. */
    public val apiKey: String?,
    /**
     * Optional: the domain of a dedicated Metica cluster, the same value the game gives the Metica SDK. A host with an
     * optional scheme (https when omitted) and port, e.g. "api.example.com" or "https://api.example.com:8443"; no
     * path, query or credentials. Null or blank sends to Metica production. An invalid value makes
     * [ABAssignment.initialize] throw [IllegalArgumentException].
     */
    public var customDomain: String? = null,
)
