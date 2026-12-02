package com.metica.abassignment

/**
 * Normalises and validates [ABAssignmentOptions.customDomain] with the Metica SDK's rules (Android CustomDomain.kt,
 * iOS CustomDomain.swift), so a domain the SDK accepts is accepted here and resolves to the same base URL. Accepted
 * input is a host, optionally with a scheme and a port: "api.example.com", "https://api.example.com",
 * "api.example.com:8443". Anything after the authority is rejected, because "/ingest/v1/events" is appended to the
 * result.
 */
internal object CustomDomainValidator {
    private const val SCHEME_SEPARATOR = "://"
    private const val HTTPS = "https"
    private const val HTTP = "http"

    private const val MIN_PORT = 1
    private const val MAX_PORT = 65535

    // Checked explicitly because .NET's Uri, Java's URI and Swift's URLComponents disagree on characters such as '_'.
    // Covers hostnames and IPv4 literals; excludes IPv6 literals.
    private const val ALLOWED_HOST_CHARACTERS = "abcdefghijklmnopqrstuvwxyz0123456789-."

    /**
     * The base URL for [raw]: the normalised custom domain, or [defaultBaseUrl] when it is null or blank (as the SDK's
     * Unity bridges drop blank values). An invalid value throws [IllegalArgumentException] instead of falling back as
     * the SDK does, so a wrong domain is noticed at once rather than sending events to Metica production.
     */
    fun resolveBaseUrl(raw: String?, defaultBaseUrl: String): String {
        if (DotNetText.isNullOrWhiteSpace(raw)) {
            return defaultBaseUrl
        }
        val normalized = normalize(raw!!)
        AssignmentLog.info("Using custom Metica domain: $normalized")
        if (normalized.startsWith(HTTP + SCHEME_SEPARATOR)) {
            AssignmentLog.warning(
                "customDomain uses cleartext http; the platform's network security settings may block it: $normalized"
            )
        }
        return normalized
    }

    /**
     * "scheme://host[:port]", lowercased and without a trailing slash, or an [IllegalArgumentException] if [raw] is
     * not a usable host. Normalising a normalised value returns it unchanged.
     */
    fun normalize(raw: String): String {
        val trimmed = DotNetText.trim(raw)

        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("customDomain must not be blank")
        }
        if (trimmed.any { DotNetText.isWhiteSpace(it) }) {
            throw IllegalArgumentException("customDomain must not contain whitespace: '$raw'")
        }
        // Checked on the raw input: Foundation maps some non-ASCII characters (U+3002 becomes '.') where Java rejects
        // them, so all platforms reject non-ASCII before parsing.
        if (trimmed.any { it.code > 0x7F }) {
            throw IllegalArgumentException("customDomain must be ASCII only: '$raw'")
        }

        // The scheme is optional. Detected by "://" because "api.example.com:8080" is itself a valid URI scheme
        // followed by "8080".
        var withScheme = trimmed
        if (!trimmed.contains(SCHEME_SEPARATOR)) {
            withScheme = HTTPS + SCHEME_SEPARATOR + trimmed
        }

        val uri = UnityUri.tryCreate(withScheme)
            ?: throw IllegalArgumentException("customDomain is not a valid host: '$raw'")

        val scheme = uri.scheme.lowercase(java.util.Locale.ROOT)
        if (scheme != HTTPS && scheme != HTTP) {
            throw IllegalArgumentException("customDomain scheme must be https or http, was '${uri.scheme}': '$raw'")
        }
        // Path, credentials and host are read from the text, not from the parsed URI, as in the Unity package.
        val split = authority(withScheme)
        val authority = split.first
        val rest = split.second
        if (authority.contains("@")) {
            throw IllegalArgumentException("customDomain must not contain credentials: '$raw'")
        }
        val hasExplicitPort = hasExplicitPort(authority)
        var hostText = authority
        val colon = authority.lastIndexOf(':')
        if (colon >= 0) {
            hostText = authority.substring(0, colon)
        }
        val host = hostText.lowercase(java.util.Locale.ROOT).trimEnd('.')
        if (host.isEmpty()) {
            throw IllegalArgumentException("customDomain has no valid host: '$raw'")
        }
        if (host.any { ALLOWED_HOST_CHARACTERS.indexOf(it) < 0 }) {
            throw IllegalArgumentException("customDomain host contains invalid characters: '$raw'")
        }
        if (host.startsWith(".")) {
            throw IllegalArgumentException("customDomain host must not start with a dot: '$raw'")
        }
        if (host.contains("..")) {
            throw IllegalArgumentException("customDomain host must not contain an empty label: '$raw'")
        }

        if (uri.userInfo.isNotEmpty()) {
            throw IllegalArgumentException("customDomain must not contain credentials: '$raw'")
        }
        if (uri.query.isNotEmpty()) {
            throw IllegalArgumentException("customDomain must not contain a query string: '$raw'")
        }
        if (uri.fragment.isNotEmpty()) {
            throw IllegalArgumentException("customDomain must not contain a fragment: '$raw'")
        }

        // "host" and "host/" mean the same thing; anything else is a path prefix, which is not supported.
        if (rest.isNotEmpty() && rest != "/") {
            throw IllegalArgumentException("customDomain must not contain a path, was '$rest': '$raw'")
        }

        // The parsed URI reports 443 or 80 when no port was written, so the text decides whether there is one.
        if (hasExplicitPort && (uri.port < MIN_PORT || uri.port > MAX_PORT)) {
            throw IllegalArgumentException(
                "customDomain port must be between $MIN_PORT and $MAX_PORT, was ${uri.port}: '$raw'"
            )
        }

        if (hasExplicitPort) {
            return scheme + SCHEME_SEPARATOR + host + ":" + uri.port
        }
        return scheme + SCHEME_SEPARATOR + host
    }

    // The text between "://" and the first '/', '?' or '#'; the second value is everything from that character on.
    private fun authority(withScheme: String): Pair<String, String> {
        val afterScheme = withScheme.substring(withScheme.indexOf(SCHEME_SEPARATOR) + SCHEME_SEPARATOR.length)
        val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
        if (authorityEnd < 0) {
            return Pair(afterScheme, "")
        }
        return Pair(afterScheme.substring(0, authorityEnd), afterScheme.substring(authorityEnd))
    }

    // A ":digits" at the end of the authority. A bare trailing colon is an empty port, so "host:" gives "https://host"
    // as in the SDK, not "https://host:443".
    private fun hasExplicitPort(authority: String): Boolean {
        val colon = authority.lastIndexOf(':')
        if (colon < 0 || colon == authority.length - 1) {
            return false
        }
        return authority.substring(colon + 1).all { it in '0'..'9' }
    }
}

/**
 * The parts of an absolute URI that CustomDomainValidator.cs reads from .NET's Uri.TryCreate, for the inputs it can
 * see (ASCII, no whitespace, containing "://"). It models when Uri.TryCreate fails, as checked against .NET 8 and the
 * Unity package's tests (spec/golden-vectors/custom-domain.json): an invalid scheme; a character in the authority
 * that RFC 3986 does not allow there; an empty host; a host (after the user info, which ends at the first '@') with a
 * character other than letters, digits, '-', '_' and '.', or that starts with a dot or has an empty label; or a port
 * that is not a number from 0 to 65535. Other inputs parse; the explicit checks after it then decide.
 */
internal class UnityUri private constructor(
    val scheme: String,
    val userInfo: String,
    val port: Int,
    val query: String,
    val fragment: String,
) {
    companion object {
        private val SCHEME_PATTERN = Regex("^[A-Za-z][A-Za-z0-9+.\\-]*$")

        // RFC 3986 authority: unreserved, sub-delims, ':', '@', '[', ']' and '%' (of a percent-encoding).
        private const val AUTHORITY_CHARACTERS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~!$&'()*+,;=:@[]%"

        private const val HOST_CHARACTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_."

        fun tryCreate(text: String): UnityUri? {
            val schemeEnd = text.indexOf(':')
            if (schemeEnd <= 0) {
                return null
            }
            val scheme = text.substring(0, schemeEnd)
            if (!SCHEME_PATTERN.matches(scheme)) {
                return null
            }
            val schemeLower = scheme.lowercase(java.util.Locale.ROOT)
            if (schemeLower != "http" && schemeLower != "https") {
                // Not an http(s) URI; the validator rejects the scheme whatever the rest is.
                return UnityUri(scheme, "", -1, "", "")
            }
            if (!text.startsWith("://", schemeEnd)) {
                return null
            }
            val afterScheme = text.substring(schemeEnd + 3)
            val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
            var authority = afterScheme
            var rest = ""
            if (authorityEnd >= 0) {
                authority = afterScheme.substring(0, authorityEnd)
                rest = afterScheme.substring(authorityEnd)
            }
            if (authority.any { AUTHORITY_CHARACTERS.indexOf(it) < 0 }) {
                return null
            }
            var userInfo = ""
            val at = authority.indexOf('@')
            if (at >= 0) {
                userInfo = authority.substring(0, at)
                authority = authority.substring(at + 1)
            }
            var host = authority
            var portText = ""
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close < 0) {
                    return null
                }
                host = authority.substring(0, close + 1)
                val after = authority.substring(close + 1)
                if (after.isNotEmpty()) {
                    if (!after.startsWith(":")) {
                        return null
                    }
                    portText = after.substring(1)
                }
            } else {
                val colon = authority.indexOf(':')
                if (colon >= 0) {
                    host = authority.substring(0, colon)
                    portText = authority.substring(colon + 1)
                }
            }
            if (host.isEmpty() || host.startsWith(".") || host.contains("..")) {
                return null
            }
            if (!host.startsWith("[") && host.any { HOST_CHARACTERS.indexOf(it) < 0 }) {
                return null
            }
            var port = defaultPort(schemeLower)
            if (portText.isNotEmpty()) {
                if (portText.any { it !in '0'..'9' }) {
                    return null
                }
                val value = portText.toLongOrNull()
                if (value == null || value > 65535) {
                    return null
                }
                port = value.toInt()
            }
            var query = ""
            var fragment = ""
            val hash = rest.indexOf('#')
            var beforeFragment = rest
            if (hash >= 0) {
                fragment = rest.substring(hash)
                beforeFragment = rest.substring(0, hash)
            }
            val question = beforeFragment.indexOf('?')
            if (question >= 0) {
                query = beforeFragment.substring(question)
            }
            return UnityUri(scheme, userInfo, port, query, fragment)
        }

        private fun defaultPort(scheme: String): Int {
            if (scheme == "https") {
                return 443
            }
            return 80
        }
    }
}
