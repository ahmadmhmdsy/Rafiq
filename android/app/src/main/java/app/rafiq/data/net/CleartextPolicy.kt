package app.rafiq.data.net

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

object CleartextPolicy {

    fun isUrlAllowed(url: HttpUrl, isDebug: Boolean): Boolean {
        if (url.isHttps) return true
        return isCleartextHostAllowed(url.host, isDebug)
    }

    fun isCleartextHostAllowed(host: String, isDebug: Boolean): Boolean {
        if (!isDebug) return false
        val normalized = host.trim().lowercase()
        if (normalized == "localhost" || normalized == "10.0.2.2" || normalized == "127.0.0.1") {
            return true
        }
        return isPrivateIpv4(normalized)
    }

    fun isPrivateIpv4(host: String): Boolean {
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
}

class CleartextGuardInterceptor(
    private val isDebug: Boolean,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (!CleartextPolicy.isUrlAllowed(url, isDebug)) {
            throw IOException("Cleartext traffic is not allowed for host: ${url.host}")
        }
        return chain.proceed(request)
    }
}
