package app.rafiq.data.repository

import app.rafiq.core.contracts.Event
import app.rafiq.data.local.EventDao
import app.rafiq.data.local.toDomain
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

class TaskEventsRepository(
    private val eventDao: EventDao,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    fun observeEvents(taskId: String): Flow<List<Event>> =
        eventDao.observeForTask(taskId)
            .map { entities -> entities.map { it.toDomain() } }
            .flowOn(defaultDispatcher)
}
