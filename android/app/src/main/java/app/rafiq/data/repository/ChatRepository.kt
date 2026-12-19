package app.rafiq.data.repository

import app.rafiq.core.contracts.ChatMessage
import app.rafiq.data.SyncRepository
import app.rafiq.data.local.ChatMessageDao
import app.rafiq.data.local.toDomain
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

data class ChatTimelineItem(
    val message: ChatMessage,
    val pending: Boolean,
)

class ChatRepository(
    private val chatMessageDao: ChatMessageDao,
    private val syncRepository: SyncRepository,
) {
    val streamingDeltas: StateFlow<Map<String, String>> = syncRepository.streamingDeltas

    fun observeMessages(): Flow<List<ChatTimelineItem>> =
        chatMessageDao.observeAll().map { entities ->
            entities.map { entity ->
                ChatTimelineItem(
                    message = entity.toDomain(),
                    pending = entity.pending,
                )
            }
        }

    suspend fun upsertHistory(messages: List<ChatMessage>) {
        syncRepository.upsertChatMessages(messages)
    }

    companion object {
        const val ROLE_BRIEF = SyncRepository.ROLE_BRIEF
    }
}
