package app.rafiq.core.contracts

data class Session(
    val baseUrl: String,
    val serverId: String,
    val serverName: String,
    val deviceId: String,
    val token: String,
)

interface SessionStore {
    suspend fun load(): Session?
    suspend fun save(session: Session)
    suspend fun clear()
}
