package dev.oragent.app.ui

import java.net.URI

private fun parseSafeHttpUri(rawUrl: String): URI? {
    if (rawUrl.any { it.code < 0x20 || it.code == 0x7F }) return null
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme ?: return null
    if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) {
        return null
    }
    if (uri.host.isNullOrBlank()) return null
    if (uri.rawUserInfo != null) return null
    return uri
}

fun isSafeExternalUrl(rawUrl: String): Boolean = parseSafeHttpUri(rawUrl) != null

fun isSafeOAuthUrl(rawUrl: String): Boolean {
    val uri = parseSafeHttpUri(rawUrl) ?: return false
    return uri.scheme.equals("https", ignoreCase = true) &&
        uri.host.equals("accounts.google.com", ignoreCase = true)
}
