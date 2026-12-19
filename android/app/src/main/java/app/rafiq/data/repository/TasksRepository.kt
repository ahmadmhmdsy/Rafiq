package app.rafiq.data.repository

import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.local.TaskDao
import app.rafiq.data.local.toDomain
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class TasksRepository(private val taskDao: TaskDao) {
    fun observeTasks(state: TaskState? = null): Flow<List<Task>> {
        val source = if (state == null) {
            taskDao.observeAll()
        } else {
            taskDao.observeByState(state)
        }
        return source.map { entities -> entities.map { it.toDomain() } }
    }

    fun observeTask(taskId: String): Flow<Task?> =
        taskDao.observeById(taskId).map { it?.toDomain() }

    fun observeChildren(parentTaskId: String): Flow<List<Task>> =
        taskDao.observeChildren(parentTaskId).map { entities -> entities.map { it.toDomain() } }
}
