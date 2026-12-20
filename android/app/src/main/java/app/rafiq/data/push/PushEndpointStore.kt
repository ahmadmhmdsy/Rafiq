package app.rafiq.data.push

import android.content.Context

/**
 * Last UnifiedPush endpoint and Web Push keys received from the distributor, bound to the server
 * whose VAPID key the subscription was created with. Not secret.
 */
data class StoredPushEndpoint(
    val endpoint: String,
    val p256dh: String?,
    val auth: String?,
    val serverId: String? = null,
)

class PushEndpointStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): StoredPushEndpoint? {
        val endpoint = prefs.getString(KEY_ENDPOINT, null)?.takeIf { it.isNotBlank() } ?: return null
        return StoredPushEndpoint(
            endpoint = endpoint,
            p256dh = prefs.getString(KEY_P256DH, null),
            auth = prefs.getString(KEY_AUTH, null),
            serverId = prefs.getString(KEY_SERVER_ID, null),
        )
    }

    fun save(endpoint: StoredPushEndpoint) {
        prefs.edit()
            .putString(KEY_ENDPOINT, endpoint.endpoint)
            .putString(KEY_P256DH, endpoint.p256dh)
            .putString(KEY_AUTH, endpoint.auth)
            .putString(KEY_SERVER_ID, endpoint.serverId)
            .apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val PREFS_NAME = "rafiq_push"
        const val KEY_ENDPOINT = "endpoint"
        const val KEY_P256DH = "p256dh"
        const val KEY_AUTH = "auth"
        const val KEY_SERVER_ID = "server_id"
    }
}
