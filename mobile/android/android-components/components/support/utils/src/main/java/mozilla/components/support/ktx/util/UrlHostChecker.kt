/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package mozilla.components.support.ktx.util

import mozilla.components.support.ktx.util.UrlStringUtils.SCHEME_SEPARATOR
import mozilla.components.support.ktx.util.UrlStringUtils.WWW
import mozilla.components.support.ktx.util.UrlStringUtils.authorityLength
import mozilla.components.support.ktx.util.UrlStringUtils.hasQueryOrFragmentAfterSlash
import mozilla.components.support.ktx.util.UrlStringUtils.ipv4Like

/** Decides from its host whether text that may be a URL is one, with the rules of the desktop address bar. */
internal object UrlHostChecker {
    private data class ParsedAuthority(
        val host: String,
        val hasPassword: Boolean,
        val hasScheme: Boolean,
        val userInfo: String? = null,
    )

    /** Whether the host of [text] means that [text] is not a URL. A null [hasKnownSuffix] knows every suffix. */
    fun isRejectedHost(text: String, hasKnownSuffix: ((String) -> Boolean)?): Boolean {
        val parsed = parseAuthority(text) ?: return hasBracketAfterHost(text)
        val host = parsed.host.trimEnd('.').lowercase()
        // Like the URL standard, a host that ends in a number must be a valid IPv4 address.
        return when {
            host.isEmpty() -> false
            isEmailWithKnownSuffix(text, parsed, hasKnownSuffix) -> true
            endsInNumber(host) -> !isValidIpv4(host) || (!parsed.hasScheme && isBareShortIpv4(text, host, parsed))
            parsed.hasScheme -> false
            else -> hasUnknownSuffix(text, parsed, host, hasKnownSuffix)
        }
    }

    private fun isEmailWithKnownSuffix(
        text: String,
        parsed: ParsedAuthority,
        hasKnownSuffix: ((String) -> Boolean)?,
    ): Boolean {
        if (parsed.hasPassword || !emailAddress.matches(text)) return false
        val domain = text.substringAfterLast('@').lowercase().trimEnd('.')
        return '.' in domain && !endsInNumber(domain) && hasKnownSuffix?.invoke(domain) != false
    }

    private fun hasUnknownSuffix(
        text: String,
        parsed: ParsedAuthority,
        host: String,
        hasKnownSuffix: ((String) -> Boolean)?,
    ): Boolean {
        val isExempt = '.' !in host || parsed.host.endsWith('.') || text.endsWith('/') || isWwwOnlyHost(host)
        return !isExempt && host.substringAfterLast('.') !in localSuffixes && hasKnownSuffix?.invoke(host) == false
    }

    private fun isWwwOnlyHost(host: String) =
        host.length > WWW.length && host.startsWith(WWW) && host.lastIndexOf('.') == WWW.length - 1

    /**
     * Whether a valid IPv4 host, if not written as 3 or 4 decimal groups, lacks a trailing slash, a query or a
     * password.
     */
    private fun isBareShortIpv4(text: String, host: String, parsed: ParsedAuthority) =
        !(ipv4Like.matchesAt(host, 0) || text.endsWith('/') || hasQueryOrFragmentAfterSlash(text) || parsed.hasPassword)

    /** Whether [text] is `localhost`, an IPv4 address or a host whose slash makes it a URL, with or without a port. */
    fun isLocalOrSlashHost(text: String): Boolean {
        val authority = text.substring(0, authorityLength(text))
        val hasNoTabsOrNewlines = text.none { it.isWhitespace() && it != ' ' }
        if (!hasNoTabsOrNewlines || ' ' in authority || authority.endsWith(':')) return false
        val parsed = parseAuthority(text)?.takeUnless { it.hasScheme } ?: return false
        val host = parsed.host.trimEnd('.').lowercase()
        return host == "localhost" ||
            (ipv4Like.matchesAt(host, 0) && isValidIpv4(host)) ||
            (hostBeforeSlash.matches(host) &&
                (text.endsWith('/') || ('.' !in host && hasQueryOrFragmentAfterSlash(text))))
    }

    /**
     * The text after the user name of [text] when its authority has no whitespace and a user name without a password
     * and no scheme, or a user name in front of an IPv6 host; otherwise null.
     */
    fun textAfterUserName(text: String): String? {
        val authority = text.substring(0, authorityLength(text))
        val parsed = parseAuthority(text)
        val hasPlainUserName =
            parsed != null &&
                !parsed.hasScheme &&
                parsed.userInfo != null &&
                !parsed.hasPassword &&
                authority.none { it.isWhitespace() }
        return if (hasPlainUserName || isUserNameBeforeIpv6Host(authority)) {
            text.substring(authority.indexOf('@') + 1)
        } else {
            null
        }
    }

    private fun isUserNameBeforeIpv6Host(authority: String): Boolean {
        val at = authority.indexOf('@')
        return at != -1 &&
            authority.getOrNull(at + 1) == '[' &&
            authority.take(at).none { it in "[]" || it.isWhitespace() }
    }

    fun hasDotlessHost(text: String) = parseAuthority(text)?.host?.contains('.') == false

    private fun parseAuthority(text: String): ParsedAuthority? {
        val authority = text.substring(0, authorityLength(text))
        val schemeEnd = authority.indexOf(SCHEME_SEPARATOR)
        return if (schemeEnd >= 0) {
            parseAuthorityWithScheme(authority, schemeEnd)
        } else {
            parseAuthorityWithoutScheme(authority)
        }
    }

    private fun parseAuthorityWithScheme(authority: String, schemeEnd: Int): ParsedAuthority? {
        if (authority.substring(0, schemeEnd).lowercase() !in hostCheckedSchemes) return null
        val match = authorityParts.matchEntire(authority.substring(schemeEnd + SCHEME_SEPARATOR.length))
        return match?.let { ParsedAuthority(it.groupValues[2], hasPassword = false, hasScheme = true) }
    }

    private fun parseAuthorityWithoutScheme(authority: String): ParsedAuthority? {
        val match = authorityParts.matchEntire(authority) ?: return null
        val userInfo = match.groups[1]?.value
        // Desktop searches text with whitespace before the "@", like "contact john@gmail.com".
        if (userInfo != null && userInfo.any { it.isWhitespace() }) return null
        val hasPassword = userInfo?.contains(':') == true
        if (hasPassword && userInfo.orEmpty().substringBefore(':').lowercase() in schemesBeforeUserInfo) return null
        return ParsedAuthority(match.groupValues[2], hasPassword, hasScheme = false, userInfo = userInfo)
    }

    /**
     * Whether the host of [text] is followed by a bracket, as in `console.log[0]`, which only an IPv6 host may have.
     */
    private fun hasBracketAfterHost(text: String) = bracketAfterHost.matches(text.substring(0, authorityLength(text)))

    private fun endsInNumber(host: String) = lastPartIsNumber.matches(host.substringAfterLast('.'))

    private fun isValidIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size > IPV4_MAX_PARTS || parts.last().equals("0x", ignoreCase = true)) return false
        val numbers = parts.map { parseIpv4Part(it) ?: return false }
        val lastPartLimit = 1L shl (BYTE_BITS * (IPV4_MAX_PARTS + 1 - numbers.size))
        return numbers.dropLast(1).all { it <= IPV4_MAX_PART } && numbers.last() < lastPartLimit
    }

    private fun parseIpv4Part(part: String): Long? {
        val (digits, radix) =
            when {
                part.startsWith("0x", ignoreCase = true) -> part.substring(2) to HEX_RADIX
                part.length > 1 && part[0] == '0' -> part.substring(1) to OCTAL_RADIX
                else -> part to DECIMAL_RADIX
            }
        val isValid = digits.all { it.code < ASCII_LIMIT && Character.digit(it, radix) >= 0 }
        return when {
            part.isEmpty() || !isValid -> null
            digits.isEmpty() -> 0L
            else -> digits.toLongOrNull(radix)
        }
    }

    // User name and password, host, port.
    private val authorityParts by lazy { Regex("(?:([^@\\[\\]]*)@)?([^:@\\[\\]]*)(?::[0-9]*)?") }
    private val bracketAfterHost by lazy {
        Regex("(?:https?://)?(?:[^:@\\[\\]]*@)?[^:@\\[\\]]+[\\[\\]].*", RegexOption.IGNORE_CASE)
    }
    private val lastPartIsNumber by lazy { Regex("[0-9]+|0[xX][0-9a-fA-F]*") }
    private val hostBeforeSlash by lazy { Regex("[\\p{L}\\p{N}_.-]+") }
    // Mirrors REGEXP_COMMON_EMAIL in browser/components/urlbar/content/UrlbarShared.mjs.
    private val emailAddress by lazy {
        Regex("^[A-Za-z0-9_!#$%&'*+/=?^`{|}~.-]+@[\\[\\]A-Za-z0-9.-]+$")
    }

    private const val OCTAL_RADIX = 8
    private const val DECIMAL_RADIX = 10
    private const val HEX_RADIX = 16
    private const val ASCII_LIMIT = 128
    private const val IPV4_MAX_PARTS = 4
    private const val IPV4_MAX_PART = 255L
    private const val BYTE_BITS = 8

    private val hostCheckedSchemes = setOf("http", "https", "ftp", "ws", "wss")

    private val localSuffixes = setOf("local", "localhost", "internal", "test", "example", "invalid")

    private val schemesBeforeUserInfo =
        setOf(
            "mailto",
            "sip",
            "sips",
            "xmpp",
            "tel",
            "sms",
            "smsto",
            "mms",
            "mmsto",
            "geo",
            "intent",
            "market",
            "about",
            "data",
            "javascript",
            "blob",
            "view-source",
            "file",
            "chrome",
            "resource",
            "moz-extension",
            "jar",
            "ws",
            "wss",
            "ftp",
            "http",
            "https",
        )
}
