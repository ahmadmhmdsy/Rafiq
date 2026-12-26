package app.rafiq.data.push

import kotlinx.coroutines.flow.StateFlow

/** One installed service that can carry RafiqSham's push messages. */
data class PushService(
    val id: String,
    /** App name for an external distributor; unused for the built-in Google service. */
    val label: String,
    val isGoogle: Boolean,
)

/** Which service carries push now, and which ones this phone could use. */
data class PushDelivery(
    val current: PushService? = null,
    val available: List<PushService> = emptyList(),
) {
    val alternatives: List<PushService> get() = available.filter { it.id != current?.id }
}

/**
 * Chooses the service behind [app.rafiq.core.contracts.PushMode.NTFY]: Google's push service
 * built into RafiqSham, or an external UnifiedPush app such as ntfy. The server treats both alike.
 */
interface PushDeliveryControl {
    val delivery: StateFlow<PushDelivery>

    /** Re-reads the installed services, e.g. after the user installed or removed ntfy. */
    suspend fun refreshDelivery()

    /** Moves push to [serviceId] and registers again. Throws when registration fails. */
    suspend fun useService(serviceId: String)
}
