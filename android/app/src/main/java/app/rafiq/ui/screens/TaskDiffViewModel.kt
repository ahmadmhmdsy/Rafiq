package app.rafiq.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.R
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.DiffFile
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.repository.TasksRepository
import app.rafiq.data.SyncRepository
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.toUiError
import app.rafiq.ui.diff.DiffLine
import app.rafiq.ui.diff.ParsedPatch
import app.rafiq.ui.diff.UnifiedDiffParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ParsedDiffFile(
    val fileIndex: Int,
    val fileKey: String,
    val file: DiffFile,
    val parsed: ParsedPatch,
    val startsCollapsed: Boolean,
    val lineNumberDigits: Int,
    val longestLineText: String,
)

sealed interface DiffListRow {
    val key: String

    data class Summary(
        val fileCount: Int,
        val totalAdditions: Int,
        val totalDeletions: Int,
    ) : DiffListRow {
        override val key: String = "diff_summary"
    }

    data object TruncatedWarning : DiffListRow {
        override val key: String = "diff_truncated_warning"
    }

    data class FileHeader(
        val entry: ParsedDiffFile,
        val isExpanded: Boolean,
    ) : DiffListRow {
        override val key: String = "file_header_${entry.fileKey}"
    }

    data class RenameNotice(
        override val key: String,
        val from: String,
        val to: String,
    ) : DiffListRow

    data class EmptyOrBinaryNotice(
        override val key: String,
        val fileKey: String,
        val isBinary: Boolean,
        val detail: String?,
    ) : DiffListRow

    data class HunkHeader(
        override val key: String,
        val fileKey: String,
        val header: String,
        val longestLineText: String,
    ) : DiffListRow

    data class CodeLine(
        override val key: String,
        val fileKey: String,
        val filePath: String,
        val line: DiffLine,
        val longestLineText: String,
        val lineNumberDigits: Int,
    ) : DiffListRow

    data class FileEndSpacer(
        override val key: String,
    ) : DiffListRow
}

data class TaskDiffUiState(
    val isLoading: Boolean = true,
    val errorMessage: UiError? = null,
    val truncated: Boolean = false,
    val files: List<ParsedDiffFile> = emptyList(),
    val expandedByFileKey: Map<String, Boolean> = emptyMap(),
    val rows: List<DiffListRow> = emptyList(),
    val isMarkingDone: Boolean = false,
    val actionError: UiError? = null,
) {
    val allFilesExpanded: Boolean
        get() = files.isNotEmpty() && files.all { expandedByFileKey[it.fileKey] == true }
}

class TaskDiffViewModel(
    private val taskId: String,
    private val agentApi: AgentApi,
    private val syncRepository: SyncRepository? = null,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    tasksRepository: TasksRepository? = null,
) : ViewModel() {

    /** Decides which actions the page offers. Null until the task is known. */
    val taskState: StateFlow<TaskState?> =
        (tasksRepository?.observeTask(taskId)?.map { it?.state } ?: flowOf(null))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    private val _uiState = MutableStateFlow(TaskDiffUiState())
    val uiState: StateFlow<TaskDiffUiState> = _uiState.asStateFlow()

    init {
        loadDiff()
    }

    fun loadDiff() {
        _uiState.value = _uiState.value.copy(
            isLoading = true,
            errorMessage = null,
        )
        viewModelScope.launch {
            runCatching {
                val rawDiff = agentApi.diff(taskId)
                withContext(computeDispatcher) {
                    val parsedFiles = rawDiff.files.mapIndexed { index, file ->
                        val parsed = UnifiedDiffParser.parse(file.patch)
                        val changedCount = maxOf(
                            file.additions + file.deletions,
                            parsed.changedLineCount,
                        )
                        val startsCollapsed = changedCount > AUTO_COLLAPSE_CHANGED_LINES
                        val maxLineNum = parsed.hunks.maxOfOrNull { hunk ->
                            maxOf(
                                hunk.oldStart + hunk.oldCount,
                                hunk.newStart + hunk.newCount,
                            )
                        } ?: 1
                        val digits = maxLineNum.toString().length.coerceAtLeast(2)
                        val longestLine = findLongestLineText(parsed)
                        ParsedDiffFile(
                            fileIndex = index,
                            fileKey = "${index}_${file.path}",
                            file = file,
                            parsed = parsed,
                            startsCollapsed = startsCollapsed,
                            lineNumberDigits = digits,
                            longestLineText = longestLine,
                        )
                    }
                    val expandedMap = parsedFiles.associate { entry ->
                        entry.fileKey to !entry.startsCollapsed
                    }
                    val rows = buildRows(
                        files = parsedFiles,
                        truncated = rawDiff.truncated,
                        expandedByFileKey = expandedMap,
                    )
                    TaskDiffUiState(
                        isLoading = false,
                        truncated = rawDiff.truncated,
                        files = parsedFiles,
                        expandedByFileKey = expandedMap,
                        rows = rows,
                    )
                }
            }.onSuccess { loadedState ->
                _uiState.value = loadedState.copy(
                    isMarkingDone = _uiState.value.isMarkingDone,
                    actionError = _uiState.value.actionError,
                )
            }.onFailure { error ->
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    errorMessage = error.toUiError(R.string.task_diff_error),
                )
            }
        }
    }

    fun toggleFileExpanded(fileKey: String) {
        val current = _uiState.value
        val currentExpanded = current.expandedByFileKey[fileKey] ?: false
        val updatedMap = current.expandedByFileKey + (fileKey to !currentExpanded)
        val updatedRows = buildRows(
            files = current.files,
            truncated = current.truncated,
            expandedByFileKey = updatedMap,
        )
        _uiState.value = current.copy(
            expandedByFileKey = updatedMap,
            rows = updatedRows,
        )
    }

    fun setAllExpanded(expanded: Boolean) {
        val current = _uiState.value
        if (current.files.isEmpty()) return
        val updatedMap = current.files.associate { it.fileKey to expanded }
        val updatedRows = buildRows(
            files = current.files,
            truncated = current.truncated,
            expandedByFileKey = updatedMap,
        )
        _uiState.value = current.copy(
            expandedByFileKey = updatedMap,
            rows = updatedRows,
        )
    }

    fun markDone(onSuccess: () -> Unit) {
        if (_uiState.value.isMarkingDone) return
        _uiState.value = _uiState.value.copy(isMarkingDone = true, actionError = null)
        viewModelScope.launch {
            runCatching {
                agentApi.markDone(taskId)
                syncRepository?.refresh()
            }.onSuccess {
                _uiState.value = _uiState.value.copy(isMarkingDone = false)
                onSuccess()
            }.onFailure { error ->
                _uiState.value = _uiState.value.copy(
                    isMarkingDone = false,
                    actionError = error.toUiError(R.string.error_mark_done),
                )
            }
        }
    }

    private fun buildRows(
        files: List<ParsedDiffFile>,
        truncated: Boolean,
        expandedByFileKey: Map<String, Boolean>,
    ): List<DiffListRow> {
        if (files.isEmpty()) return emptyList()

        val rows = ArrayList<DiffListRow>(files.size * 8)
        rows.add(
            DiffListRow.Summary(
                fileCount = files.size,
                totalAdditions = files.sumOf { it.file.additions },
                totalDeletions = files.sumOf { it.file.deletions },
            ),
        )
        if (truncated) {
            rows.add(DiffListRow.TruncatedWarning)
        }

        for (entry in files) {
            val isExpanded = expandedByFileKey[entry.fileKey] ?: !entry.startsCollapsed
            rows.add(DiffListRow.FileHeader(entry = entry, isExpanded = isExpanded))

            if (isExpanded) {
                val parsed = entry.parsed
                val from = parsed.renameFrom
                val to = parsed.renameTo
                if (from != null && to != null) {
                    rows.add(
                        DiffListRow.RenameNotice(
                            key = "rename_${entry.fileKey}",
                            from = from,
                            to = to,
                        ),
                    )
                }

                when {
                    parsed.isBinary -> {
                        rows.add(
                            DiffListRow.EmptyOrBinaryNotice(
                                key = "binary_${entry.fileKey}",
                                fileKey = entry.fileKey,
                                isBinary = true,
                                detail = parsed.binaryNotice,
                            ),
                        )
                    }

                    parsed.hunks.isEmpty() -> {
                        if (from == null || to == null) {
                            rows.add(
                                DiffListRow.EmptyOrBinaryNotice(
                                    key = "empty_${entry.fileKey}",
                                    fileKey = entry.fileKey,
                                    isBinary = false,
                                    detail = null,
                                ),
                            )
                        }
                    }

                    else -> {
                        parsed.hunks.forEachIndexed { hunkIdx, hunk ->
                            rows.add(
                                DiffListRow.HunkHeader(
                                    key = "hunk_${entry.fileKey}_$hunkIdx",
                                    fileKey = entry.fileKey,
                                    header = hunk.header,
                                    longestLineText = entry.longestLineText,
                                ),
                            )
                            hunk.lines.forEachIndexed { lineIdx, diffLine ->
                                rows.add(
                                    DiffListRow.CodeLine(
                                        key = "line_${entry.fileKey}_${hunkIdx}_$lineIdx",
                                        fileKey = entry.fileKey,
                                        filePath = entry.file.path,
                                        line = diffLine,
                                        longestLineText = entry.longestLineText,
                                        lineNumberDigits = entry.lineNumberDigits,
                                    ),
                                )
                            }
                        }
                    }
                }
                rows.add(DiffListRow.FileEndSpacer(key = "spacer_${entry.fileKey}"))
            }
        }
        return rows
    }

    private fun findLongestLineText(parsed: ParsedPatch): String {
        var longest = ""
        for (hunk in parsed.hunks) {
            if (hunk.header.length > longest.length) {
                longest = hunk.header
            }
            for (line in hunk.lines) {
                val text = line.displayText
                if (text.length > longest.length) {
                    longest = text
                }
            }
        }
        return longest
    }

    companion object {
        const val AUTO_COLLAPSE_CHANGED_LINES = 400

        fun factory(
            taskId: String,
            agentApi: AgentApi,
            syncRepository: SyncRepository? = null,
            tasksRepository: TasksRepository? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TaskDiffViewModel(
                    taskId = taskId,
                    agentApi = agentApi,
                    syncRepository = syncRepository,
                    tasksRepository = tasksRepository,
                ) as T
        }
    }
}
