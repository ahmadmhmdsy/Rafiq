package app.rafiq.domain

import app.rafiq.BuildConfig
import app.rafiq.core.contracts.PairingLink
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

sealed interface PairingParseResult {
    data class Valid(val link: PairingLink) : PairingParseResult
    data class Invalid(val reason: Reason) : PairingParseResult

    enum class Reason {
        MALFORMED_URI,
        INVALID_SCHEME,
        INVALID_HOST,
        UNSUPPORTED_VERSION,
        MISSING_PARAMETERS,
        INSECURE_BASE_URL,
        INVALID_BASE_URL,
    }
}

class PairingLinkParser(
    private val isDebug: Boolean = BuildConfig.DEBUG,
) {
    fun parseResult(raw: String): PairingParseResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return PairingParseResult.Invalid(PairingParseResult.Reason.MALFORMED_URI)
        }

        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return PairingParseResult.Invalid(PairingParseResult.Reason.MALFORMED_URI)
        }

        if (!uri.scheme.equals("rafiq", ignoreCase = true)) {
            return PairingParseResult.Invalid(PairingParseResult.Reason.INVALID_SCHEME)
        }
        if (!uri.host.equals("pair", ignoreCase = true)) {
            return PairingParseResult.Invalid(PairingParseResult.Reason.INVALID_HOST)
        }

        val rawQuery = uri.rawQuery
        if (rawQuery.isNullOrBlank()) {
            return PairingParseResult.Invalid(PairingParseResult.Reason.MISSING_PARAMETERS)
        }

        val params = parseQueryParams(rawQuery)
        val version = params["v"]
        val rawBaseUrl = params["u"]
        val code = params["c"]
        val serverId = params["s"]

        if (version.isNullOrBlank()) {
            return PairingParseResult.Invalid(PairingParseResult.Reason.MISSING_PARAMETERS)
        }
        if (version != SUPPORTED_VERSION) {
            return PairingParseResult.Invalid(PairingParseResult.Reason.UNSUPPORTED_VERSION)
        }
        if (rawBaseUrl.isNullOrBlank() || code.isNullOrBlank() || serverId.isNullOrBlank()) {
            return PairingParseResult.Invalid(PairingParseResult.Reason.MISSING_PARAMETERS)
        }

        val normalizedBaseUrl = validateAndNormalizeBaseUrl(rawBaseUrl)
            ?: return PairingParseResult.Invalid(baseUrlFailureReason(rawBaseUrl))

        return PairingParseResult.Valid(
            PairingLink(
                baseUrl = normalizedBaseUrl,
                code = code.trim(),
                serverId = serverId.trim(),
            ),
        )
    }

    fun parseOrNull(raw: String): PairingLink? =
        (parseResult(raw) as? PairingParseResult.Valid)?.link

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eqIndex = pair.indexOf('=')
            if (eqIndex <= 0) continue
            val rawKey = pair.substring(0, eqIndex)
            val rawValue = pair.substring(eqIndex + 1)
            val key = decodeParam(rawKey) ?: continue
            val value = decodeParam(rawValue) ?: continue
            result[key] = value
        }
        return result
    }

    private fun decodeParam(value: String): String? = try {
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
    } catch (_: Exception) {
        null
    }

    private fun validateAndNormalizeBaseUrl(rawBaseUrl: String): String? {
        val trimmed = rawBaseUrl.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }

        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        if (uri.userInfo != null || uri.fragment != null) return null

        val allowed = when (scheme) {
            "https" -> true
            "http" -> isDebug && isAllowedDebugHttpHost(host)
            else -> false
        }
        if (!allowed) return null

        return trimmed.trimEnd('/')
    }

    private fun baseUrlFailureReason(rawBaseUrl: String): PairingParseResult.Reason {
        val uri = try {
            URI(rawBaseUrl.trim())
        } catch (_: Exception) {
            return PairingParseResult.Reason.INVALID_BASE_URL
        }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        return if ((scheme == "http" || (scheme != "https" && !scheme.isNullOrBlank())) && !host.isNullOrBlank()) {
            PairingParseResult.Reason.INSECURE_BASE_URL
        } else {
            PairingParseResult.Reason.INVALID_BASE_URL
        }
    }

    private fun isAllowedDebugHttpHost(host: String): Boolean {
        val normalized = host.lowercase()
        if (normalized == "localhost" || normalized == "10.0.2.2" || normalized == "127.0.0.1") {
            return true
        }
        return isPrivateIpv4(normalized)
    }

    private fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.any { !it.isDigit() }) return false
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255) return false
            octets[i] = value
        }
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 10 -> true
            a == 172 && b in 16..31 -> true
            a == 192 && b == 168 -> true
            else -> false
        }
    }

    companion object {
        const val SUPPORTED_VERSION = "1"
    }
}
