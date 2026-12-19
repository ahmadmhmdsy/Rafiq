package app.rafiq.ui.components

import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Decision
import app.rafiq.data.SyncRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

sealed interface ApprovalOutcome {
    data class Resolved(val approval: Approval) : ApprovalOutcome
    data class ConflictResolved(val approval: Approval) : ApprovalOutcome
    data class Expired(val approval: Approval) : ApprovalOutcome
    data object CancelledAuth : ApprovalOutcome
    data class Failed(val message: String) : ApprovalOutcome
}

class ApprovalDecisionCoordinator(
    private val agentApi: AgentApi,
    private val syncRepository: SyncRepository,
    private val clientDecisionIdGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private val _inFlightIds = MutableStateFlow<Set<String>>(emptySet())
    val inFlightIds: StateFlow<Set<String>> = _inFlightIds.asStateFlow()

    private val _errorsById = MutableStateFlow<Map<String, String>>(emptyMap())
    val errorsById: StateFlow<Map<String, String>> = _errorsById.asStateFlow()

    suspend fun submitDecision(
        approval: Approval,
        decision: Decision,
        confirmBeforeApprove: Boolean,
        verifyDeviceLock: suspend () -> DeviceAuthResult,
    ): ApprovalOutcome? {
        if (approval.state != ApprovalState.PENDING) return null

        var acquired = false
        _inFlightIds.update { current ->
            if (approval.id in current) {
                current
            } else {
                acquired = true
                current + approval.id
            }
        }
        if (!acquired) return null

        _errorsById.update { it - approval.id }

        try {
            if (decision == Decision.APPROVE && confirmBeforeApprove) {
                when (val auth = verifyDeviceLock()) {
                    DeviceAuthResult.Authenticated -> Unit
                    DeviceAuthResult.Cancelled -> return ApprovalOutcome.CancelledAuth
                    is DeviceAuthResult.Error -> {
                        _errorsById.update { it + (approval.id to auth.message) }
                        return ApprovalOutcome.Failed(auth.message)
                    }
                }
            }

            val clientDecisionId = clientDecisionIdGenerator()
            val resolved = agentApi.decide(
                approvalId = approval.id,
                decision = decision,
                clientDecisionId = clientDecisionId,
            )
            syncRepository.upsertApproval(resolved)
            runCatching { syncRepository.refresh() }
            return ApprovalOutcome.Resolved(resolved)
        } catch (c: CancellationException) {
            throw c
        } catch (apiError: ApiException) {
            return handleApiException(approval, apiError)
        } catch (t: Throwable) {
            val message = t.message?.takeIf { it.isNotBlank() } ?: "Decision failed"
            _errorsById.update { it + (approval.id to message) }
            return ApprovalOutcome.Failed(message)
        } finally {
            _inFlightIds.update { it - approval.id }
        }
    }

    private suspend fun handleApiException(
        approval: Approval,
        apiError: ApiException,
    ): ApprovalOutcome {
        val code = apiError.code.lowercase()
        val msgLower = apiError.message.lowercase()
        val isExpired = code == "expired" ||
            code == "approval_expired" ||
            apiError.httpStatus == 410 ||
            ((code == "conflict" || apiError.httpStatus == 409) && msgLower.contains("expired"))

        if (isExpired) {
            val latest = runCatching {
                agentApi.approvals(pendingOnly = false).firstOrNull { it.id == approval.id }
            }.getOrNull()
            val expired = (latest ?: approval).copy(state = ApprovalState.EXPIRED)
            syncRepository.upsertApproval(expired)
            runCatching { syncRepository.refresh() }
            return ApprovalOutcome.Expired(expired)
        }

        val isConflict = code == "conflict" || apiError.httpStatus == 409
        if (isConflict) {
            val serverApproval = runCatching {
                agentApi.approvals(pendingOnly = false).firstOrNull { it.id == approval.id }
            }.getOrNull()
            if (serverApproval != null) {
                syncRepository.upsertApproval(serverApproval)
                runCatching { syncRepository.refresh() }
                return if (serverApproval.state == ApprovalState.EXPIRED) {
                    ApprovalOutcome.Expired(serverApproval)
                } else if (serverApproval.state != ApprovalState.PENDING) {
                    ApprovalOutcome.ConflictResolved(serverApproval)
                } else {
                    _errorsById.update { it + (approval.id to apiError.message) }
                    ApprovalOutcome.Failed(apiError.message)
                }
            }
        }

        val message = apiError.message.ifBlank { "Request failed (${apiError.httpStatus})" }
        _errorsById.update { it + (approval.id to message) }
        return ApprovalOutcome.Failed(message)
    }

    fun clearError(approvalId: String) {
        _errorsById.update { it - approvalId }
    }
}
