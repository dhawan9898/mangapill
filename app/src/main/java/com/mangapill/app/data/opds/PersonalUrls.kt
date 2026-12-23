package com.mangapill.app.data.opds

import java.security.MessageDigest

/**
 * Addresses of the reader's own servers, made fit to leave the phone. Some servers put a private key
 * in the path (Kavita: /api/opds/<key>/series/3), and titles and chapters of a personal server are
 * identified by their address, so a key would travel with synced history and error reports.
 *
 * [conceal] drops the host and replaces keys by a fingerprint. It depends on the text alone, so every
 * device turns the same address into the same text. [reveal] needs the server's own address to turn
 * it back, which only devices that have the server know.
 */
object PersonalUrls {
    const val SERVER = "{server}"

    private val URL = Regex("""(https?)://([^\s/?#"'<>]+)([^\s"'<>]*)""", RegexOption.IGNORE_CASE)
    private val KEY = Regex("""\{#([0-9a-f]{12})\}""")
    private val SECRET_NAME = Regex("api[-_]?key|token|secret|pass|pwd|auth|session|signature|^(key|sig|user|username|login)$", RegexOption.IGNORE_CASE)
    private val VERSION = Regex("""v\d+(\.\d+)*""", RegexOption.IGNORE_CASE)
    private val UUID = Regex("""[0-9a-f]{8}-([0-9a-f]{4}-){3}[0-9a-f]{12}""", RegexOption.IGNORE_CASE)

    /** True for the id of a title ("opds-1:s:http...") or chapter ("m|opds-1|p:20:http...") of a personal server. */
    fun isPersonal(id: String): Boolean = id.startsWith(OpdsServer.SOURCE_PREFIX) || id.startsWith("m|" + OpdsServer.SOURCE_PREFIX)

    /** Every address in [text] without its host and keys. Text that was concealed before stays the same. */
    fun conceal(text: String): String = URL.replace(text) { SERVER + withoutKeys(it.groupValues[3]) { key -> "{#${fingerprint(key)}}" } }

    /** A server's address as a backup keeps it: keys concealed, and no query at all. */
    fun concealedRoot(url: String): String = conceal(url).substringBefore('?').trimEnd('/')

    /**
     * Undoes [conceal] with the address of the server ([root]). Null when it holds a key that is not
     * in that address.
     */
    fun reveal(text: String, root: String): String? {
        if (SERVER !in text) return text
        val address = URL.find(root) ?: return null
        val rest = address.groupValues[3]
        val keys = (rest.substringBefore('?').split('/') + rest.substringAfter('?', "").split('&').map { it.substringAfter('=', "") })
            .filter { it.isNotEmpty() }.associateBy { fingerprint(it) }
        val out = KEY.replace(text) { keys[it.groupValues[1]] ?: it.value }
        if (KEY.containsMatchIn(out)) return null
        return out.replace(SERVER, "${address.groupValues[1]}://${address.groupValues[2]}")
    }

    /**
     * [text] for an error report: addresses lose their query, sign-in and keys, and an address on a
     * private network or on one of the reader's [servers] is cut down to its host.
     */
    fun forReport(text: String, servers: Set<String>): String = URL.replace(text) { m ->
        val authority = m.groupValues[2].substringAfterLast('@')
        val host = hostOf(authority)
        if (host in servers || isPrivateHost(host)) "${m.groupValues[1]}://$host"
        else "${m.groupValues[1]}://$authority" + withoutKeys(m.groupValues[3].substringBefore('?').substringBefore('#')) { "[removed]" }
    }

    /** The host of an address, lower case and without its port; empty when [url] is not one. */
    fun host(url: String): String = URL.find(url)?.let { hostOf(it.groupValues[2].substringAfterLast('@')) }.orEmpty()

    private fun hostOf(authority: String): String =
        (if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':')).lowercase()

    private fun isPrivateHost(host: String): Boolean =
        '.' !in host || host.startsWith("[") || host.all { it.isDigit() || it == '.' } ||
            PRIVATE_SUFFIXES.any { host.endsWith(it) }

    private val PRIVATE_SUFFIXES = listOf(".local", ".lan", ".home", ".internal", ".intranet", ".home.arpa", ".ts.net")

    private fun withoutKeys(rest: String, replacement: (String) -> String): String {
        val path = rest.substringBefore('?')
        val segments = path.split('/')
        val opds = segments.indexOfFirst { it.equals("opds", ignoreCase = true) }
        val cleanPath = segments.mapIndexed { i, s ->
            val kavitaKey = opds >= 1 && i == opds + 1 && segments[opds - 1].equals("api", true) && s.isNotEmpty() && !VERSION.matches(s)
            // Before and right after "opds" is where servers put a key; further on, long ids are titles and books.
            val nearRoot = opds >= 0 && i <= opds + 1 && s.length >= 8 && (s.length >= 20 || s.any { it.isDigit() })
            val long = s.length >= 32 && s.any { it.isDigit() } && s.any { it.isLetter() } && !UUID.matches(s) && s.all { it.isLetterOrDigit() || it in "-_" }
            if ('{' !in s && (kavitaKey || nearRoot || long)) replacement(s) else s
        }.joinToString("/")
        if ('?' !in rest) return cleanPath
        val query = rest.substringAfter('?').split('&').joinToString("&") { part ->
            val name = part.substringBefore('=')
            val value = part.substringAfter('=', "")
            if (value.isNotEmpty() && '{' !in value && SECRET_NAME.containsMatchIn(name)) "$name=${replacement(value)}" else part
        }
        return "$cleanPath?$query"
    }

    private fun fingerprint(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
}
