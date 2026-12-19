package app.rafiq.data.repository

import app.rafiq.core.contracts.Approval
import app.rafiq.data.local.ApprovalDao
import app.rafiq.data.local.toDomain
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ApprovalsRepository(private val approvalDao: ApprovalDao) {
    fun observePending(): Flow<List<Approval>> =
        approvalDao.observePending().map { entities -> entities.map { it.toDomain() } }

    fun observeHistory(): Flow<List<Approval>> =
        approvalDao.observeHistory().map { entities -> entities.map { it.toDomain() } }

    fun observeForTask(taskId: String): Flow<List<Approval>> =
        approvalDao.observeForTask(taskId).map { entities -> entities.map { it.toDomain() } }
}
