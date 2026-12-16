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

        val scheme = MonoUri.scheme(withScheme)
            ?: throw IllegalArgumentException("customDomain is not a valid host: '$raw'")
        if (scheme != HTTPS && scheme != HTTP) {
            throw IllegalArgumentException("customDomain scheme must be https or http, was '$scheme': '$raw'")
        }
        // Path, credentials and host are read from the text, as in the Unity package.
        val split = authority(withScheme)
        val authority = split.first
        val rest = split.second
        if (authority.contains("@")) {
            throw IllegalArgumentException("customDomain must not contain credentials: '$raw'")
        }
        val colon = authority.lastIndexOf(':')
        var portText = ""
        var hostText = authority
        if (colon >= 0) {
            portText = authority.substring(colon + 1)
            hostText = authority.substring(0, colon)
        }
        // A bare trailing colon is an empty port, so "host:" gives "https://host" as in the SDK, not
        // "https://host:443".
        val hasExplicitPort = portText.isNotEmpty() && portText.all { it in '0'..'9' }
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

        val hash = rest.indexOf('#')
        var beforeFragment = rest
        if (hash >= 0) {
            beforeFragment = rest.substring(0, hash)
        }
        if (beforeFragment.contains("?")) {
            throw IllegalArgumentException("customDomain must not contain a query string: '$raw'")
        }
        if (hash >= 0) {
            throw IllegalArgumentException("customDomain must not contain a fragment: '$raw'")
        }

        // "host" and "host/" mean the same thing; anything else is a path prefix, which is not supported.
        if (rest.isNotEmpty() && rest != "/") {
            throw IllegalArgumentException("customDomain must not contain a path, was '$rest': '$raw'")
        }

        if (!hasExplicitPort) {
            return scheme + SCHEME_SEPARATOR + host
        }
        // MonoUri accepts at most 65535 here, so the number fits.
        val port = portText.toInt()
        if (port < MIN_PORT || port > MAX_PORT) {
            throw IllegalArgumentException(
                "customDomain port must be between $MIN_PORT and $MAX_PORT, was $port: '$raw'"
            )
        }
        return scheme + SCHEME_SEPARATOR + host + ":" + port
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
}

/**
 * When Mono's Uri.TryCreate (which CustomDomainValidator.cs calls) accepts an absolute URI, by text rules, for the
 * inputs the validator can see (ASCII, no whitespace, containing ":"). Returns the scheme as Uri.Scheme reports it
 * (lowercase; "file" for a one-letter scheme followed by '/', which Mono reads as a drive letter), or null when
 * Uri.TryCreate fails. Same model as the iOS library's DotNetURI, checked against the Unity editor in
 * spec/ios-parity-fixture.json.
 */
internal object MonoUri {
    // Mono's UncNameHelper limit. Strict domain names (every label at most 63 characters) are not limited to it.
    private const val MAX_UNC_NAME_LENGTH = 256

    // Mono rejects a URI string of 0xFFF0 (65,520) characters or more.
    private const val MAX_URI_LENGTH = 0xFFF0
    private val SCHEMES_THAT_NEED_A_HOST =
        setOf("http", "https", "ws", "wss", "ftp", "gopher", "telnet", "nntp", "net.tcp", "net.pipe")
    private val SCHEMES_WITHOUT_HOST_RULES = setOf("mailto", "news")

    fun scheme(text: String): String? {
        if (text.length >= MAX_URI_LENGTH) {
            return null
        }
        val colon = text.indexOf(':')
        if (colon <= 0 || !isAlpha(text[0]) || !text.substring(0, colon).all { isSchemeCharacter(it) }) {
            return null
        }
        val scheme = text.substring(0, colon).lowercase(java.util.Locale.ROOT)
        val afterColon = text.substring(colon + 1)
        if (colon == 1) {
            if (afterColon.startsWith("/")) {
                return "file"
            }
            return null
        }
        val needsHost = SCHEMES_THAT_NEED_A_HOST.contains(scheme)
        if (!afterColon.startsWith("//")) {
            if (needsHost) {
                return null
            }
            return scheme
        }
        val afterSlashes = afterColon.substring(2)
        val end = afterSlashes.indexOfAny(charArrayOf('/', '?', '#'))
        var authority = afterSlashes
        if (end >= 0) {
            authority = afterSlashes.substring(0, end)
        }
        if (authority.isEmpty()) {
            if (needsHost) {
                return null
            }
            return scheme
        }
        if (SCHEMES_WITHOUT_HOST_RULES.contains(scheme) || isValidAuthority(authority)) {
            return scheme
        }
        return null
    }

    private fun isValidAuthority(authority: String): Boolean {
        val firstAt = authority.indexOf('@')
        if (authority.startsWith("[")) {
            if (firstAt < 0) {
                return isBracketedHost(authority)
            }
            val host = authority.substring(firstAt + 1)
            return host.isEmpty() || isHostAndPort(host)
        }
        if (authority.contains('\\')) {
            return false
        }
        if (firstAt < 0) {
            return isHostAndPort(authority)
        }
        return isHostAndPort(authority.substring(firstAt + 1))
    }

    private fun isHostAndPort(hostAndPort: String): Boolean {
        if (hostAndPort.startsWith("[")) {
            return isBracketedHost(hostAndPort)
        }
        if (hostAndPort.contains('@') || hostAndPort.contains('\\')) {
            return false
        }
        val colon = hostAndPort.indexOf(':')
        if (colon < 0) {
            return isDnsName(hostAndPort)
        }
        return isDnsName(hostAndPort.substring(0, colon)) && isPort(hostAndPort.substring(colon + 1))
    }

    private fun isBracketedHost(hostAndPort: String): Boolean {
        val close = hostAndPort.indexOf(']')
        if (close < 0 || !isIpv6Literal(hostAndPort.substring(1, close))) {
            return false
        }
        val afterLiteral = hostAndPort.substring(close + 1)
        if (afterLiteral.startsWith(":")) {
            return isPort(afterLiteral.substring(1))
        }
        return !afterLiteral.startsWith("\\")
    }

    private fun isDnsName(host: String): Boolean =
        isStrictDomainName(host) || (host.length <= MAX_UNC_NAME_LENGTH && isUncName(host))

    private fun isStrictDomainName(host: String): Boolean {
        val labels = host.split('.').toMutableList()
        if (labels.size > 1 && labels.last().isEmpty()) {
            labels.removeAt(labels.size - 1)
        }
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 && (isAlpha(label[0]) || isDigit(label[0])) &&
                label.all { isAlpha(it) || isDigit(it) || it == '-' || it == '_' }
        }
    }

    // UncNameHelper.IsValid: the first segment may start with '-' or '_' but must not be all digits.
    private fun isUncName(host: String): Boolean {
        var index = 0
        var isValidShortName = false
        while (index < host.length) {
            val character = host[index]
            index++
            if (character == '.') {
                break
            }
            if (isAlpha(character) || character == '-' || character == '_') {
                isValidShortName = true
            } else if (!isDigit(character)) {
                return false
            }
        }
        if (!isValidShortName) {
            return false
        }
        while (index < host.length) {
            val character = host[index]
            if (character == '.') {
                if (!isValidShortName || host[index - 1] == '.') {
                    return false
                }
                isValidShortName = false
            } else if (character == '-' || character == '_') {
                if (!isValidShortName) {
                    return false
                }
            } else if (isAlpha(character) || isDigit(character)) {
                isValidShortName = true
            } else {
                return false
            }
            index++
        }
        return isValidShortName || host.endsWith(".")
    }

    private fun isPort(text: String): Boolean {
        if (!text.all { isDigit(it) }) {
            return false
        }
        val significant = text.trimStart('0')
        if (significant.length > 5) {
            return false
        }
        return significant.isEmpty() || significant.toInt() <= 65535
    }

    private fun isIpv6Literal(literal: String): Boolean {
        val percent = literal.indexOf('%')
        var address = literal
        if (percent >= 0) {
            if (percent == literal.length - 1) {
                return false
            }
            address = literal.substring(0, percent)
        }
        val halves = address.split("::")
        if (halves.size > 2) {
            return false
        }
        var groupCount = 0
        for ((halfIndex, half) in halves.withIndex()) {
            if (half.isEmpty()) {
                continue
            }
            val pieces = half.split(':')
            for ((pieceIndex, piece) in pieces.withIndex()) {
                val isLastPiece = halfIndex == halves.size - 1 && pieceIndex == pieces.size - 1
                if (isLastPiece && piece.contains('.')) {
                    if (!isIpv4DottedQuad(piece)) {
                        return false
                    }
                    groupCount += 2
                } else {
                    if (piece.length !in 1..4 || !piece.all { isHexDigit(it) }) {
                        return false
                    }
                    groupCount++
                }
            }
        }
        if (halves.size == 2) {
            return groupCount <= 7
        }
        return groupCount == 8
    }

    private fun isIpv4DottedQuad(text: String): Boolean {
        val octets = text.split('.')
        return octets.size == 4 && octets.all { octet ->
            octet.length in 1..3 && octet.all { isDigit(it) } && octet.toInt() <= 255
        }
    }

    private fun isSchemeCharacter(c: Char): Boolean = isAlpha(c) || isDigit(c) || c == '+' || c == '-' || c == '.'

    private fun isAlpha(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'

    private fun isDigit(c: Char): Boolean = c in '0'..'9'

    private fun isHexDigit(c: Char): Boolean = isDigit(c) || c in 'a'..'f' || c in 'A'..'F'
}
