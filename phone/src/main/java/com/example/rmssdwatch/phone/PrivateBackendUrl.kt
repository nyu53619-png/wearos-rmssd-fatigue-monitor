package com.example.rmssdwatch.phone

import java.net.URI

/** Pure validation for the optional PC backend; DNS names and public addresses are rejected. */
internal object PrivateBackendUrl {
    fun isAllowed(value: String): Boolean = runCatching {
        val uri = URI(value)
        if (uri.scheme != "http" || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) {
            return@runCatching false
        }
        if (uri.rawPath?.let { it.isNotEmpty() && it != "/" } == true) return@runCatching false
        val host = uri.host ?: return@runCatching false
        if (!host.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))) return@runCatching false
        val octets = host.split('.').map { it.toIntOrNull() ?: return@runCatching false }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return@runCatching false
        octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168)
    }.getOrDefault(false)
}
