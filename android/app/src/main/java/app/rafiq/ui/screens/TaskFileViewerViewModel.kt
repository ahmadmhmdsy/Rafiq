package app.rafiq.ui.screens

import android.graphics.BitmapFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.rafiq.R
import app.rafiq.core.contracts.AgentApi
import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.ArtifactKind
import app.rafiq.domain.TaskFileUtils
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.toUiError
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class FileFallbackReason {
    SVG,
    BINARY,
    OVERSIZED,
}

sealed interface FileViewerContentState {
    data object Loading : FileViewerContentState

    data class Error(
        val message: String? = null,
        val invalidPath: Boolean = false,
    ) : FileViewerContentState

    data class Markdown(
        val content: String,
        val truncated: Boolean,
        val sizeBytes: Long,
        val mimeType: String,
        val showRaw: Boolean = false,
    ) : FileViewerContentState

    data class Code(
        val content: String,
        val lines: List<String>,
        val truncated: Boolean,
        val sizeBytes: Long,
        val mimeType: String,
    ) : FileViewerContentState

    data class Image(
        val bytes: ByteArray,
        val mimeType: String,
        val sizeBytes: Long,
        val widthPx: Int,
        val heightPx: Int,
    ) : FileViewerContentState {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Image) return false
            return mimeType == other.mimeType &&
                sizeBytes == other.sizeBytes &&
                widthPx == other.widthPx &&
                heightPx == other.heightPx &&
                bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + mimeType.hashCode()
            result = 31 * result + sizeBytes.hashCode()
            result = 31 * result + widthPx
            result = 31 * result + heightPx
            return result
        }
    }

    data class Fallback(
        val reason: FileFallbackReason,
        val sizeBytes: Long,
        val mimeType: String,
    ) : FileViewerContentState
}

data class TaskFileViewerUiState(
    val taskId: String,
    val rawPath: String,
    val safePath: String?,
    val fileName: String,
    val content: FileViewerContentState = FileViewerContentState.Loading,
)

class TaskFileViewerViewModel(
    private val taskId: String,
    private val rawPath: String,
    private val agentApi: AgentApi,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val validatedPath = TaskFileUtils.validateSafeRelativePath(rawPath)
    private val displayName = TaskFileUtils.fileName(validatedPath ?: rawPath)

    private val _uiState = MutableStateFlow(
        TaskFileViewerUiState(
            taskId = taskId,
            rawPath = rawPath,
            safePath = validatedPath,
            fileName = displayName,
            content = if (validatedPath == null) {
                FileViewerContentState.Error(invalidPath = true)
            } else {
                FileViewerContentState.Loading
            },
        ),
    )
    val uiState: StateFlow<TaskFileViewerUiState> = _uiState.asStateFlow()

    init {
        if (validatedPath != null) {
            loadFile(validatedPath)
        }
    }

    fun retry() {
        val safePath = validatedPath ?: return
        loadFile(safePath)
    }

    fun setShowRaw(showRaw: Boolean) {
        val current = _uiState.value.content
        if (current is FileViewerContentState.Markdown && current.showRaw != showRaw) {
            _uiState.value = _uiState.value.copy(content = current.copy(showRaw = showRaw))
        }
    }

    fun copyableText(): String? = when (val current = _uiState.value.content) {
        is FileViewerContentState.Markdown -> current.content
        is FileViewerContentState.Code -> current.content
        else -> null
    }

    private fun loadFile(safePath: String) {
        _uiState.value = _uiState.value.copy(content = FileViewerContentState.Loading)
        viewModelScope.launch {
            val inferredKind = TaskFileUtils.inferKind(safePath)
            val inferredMime = TaskFileUtils.inferMimeType(safePath)
            val nextState = try {
                if (inferredKind == ArtifactKind.IMAGE) {
                    loadImage(safePath, inferredMime)
                } else {
                    loadTextOrFallback(safePath, inferredKind, inferredMime)
                }
            } catch (e: ApiException) {
                if (e.code == "file_too_large") {
                    FileViewerContentState.Fallback(
                        reason = FileFallbackReason.OVERSIZED,
                        sizeBytes = 0L,
                        mimeType = inferredMime,
                    )
                } else {
                    FileViewerContentState.Error(message = e.toUiError(R.string.file_viewer_error))
                }
            } catch (e: Exception) {
                FileViewerContentState.Error(message = e.toUiError(R.string.file_viewer_error))
            }
            _uiState.value = _uiState.value.copy(content = nextState)
        }
    }

    private suspend fun loadTextOrFallback(
        safePath: String,
        inferredKind: ArtifactKind,
        inferredMime: String,
    ): FileViewerContentState {
        val file = withContext(ioDispatcher) {
            agentApi.taskFile(taskId, safePath)
        }
        val effectiveMime = file.mimeType?.takeIf { it.isNotBlank() } ?: inferredMime
        val effectiveKind = when {
            file.kind == ArtifactKind.IMAGE -> ArtifactKind.IMAGE
            file.kind == ArtifactKind.MARKDOWN || inferredKind == ArtifactKind.MARKDOWN -> ArtifactKind.MARKDOWN
            file.kind == ArtifactKind.BINARY || inferredKind == ArtifactKind.BINARY -> ArtifactKind.BINARY
            else -> ArtifactKind.CODE
        }

        if (effectiveKind == ArtifactKind.IMAGE) {
            return loadImage(safePath, effectiveMime)
        }

        val text = file.content
        if (effectiveKind == ArtifactKind.BINARY || text == null) {
            return FileViewerContentState.Fallback(
                reason = FileFallbackReason.BINARY,
                sizeBytes = file.sizeBytes,
                mimeType = effectiveMime,
            )
        }

        val sizeBytes = if (file.sizeBytes > 0L) file.sizeBytes else text.toByteArray(Charsets.UTF_8).size.toLong()
        return if (effectiveKind == ArtifactKind.MARKDOWN) {
            FileViewerContentState.Markdown(
                content = text,
                truncated = file.truncated,
                sizeBytes = sizeBytes,
                mimeType = effectiveMime,
                showRaw = false,
            )
        } else {
            val lines = withContext(computeDispatcher) {
                if (text.isEmpty()) listOf("") else text.split('\n')
            }
            FileViewerContentState.Code(
                content = text,
                lines = lines,
                truncated = file.truncated,
                sizeBytes = sizeBytes,
                mimeType = effectiveMime,
            )
        }
    }

    private suspend fun loadImage(
        safePath: String,
        mimeType: String,
    ): FileViewerContentState {
        if (!TaskFileUtils.isRenderableRasterImage(safePath, mimeType)) {
            return FileViewerContentState.Fallback(
                reason = FileFallbackReason.SVG,
                sizeBytes = 0L,
                mimeType = mimeType,
            )
        }

        val bytes = withContext(ioDispatcher) {
            agentApi.taskFileBytes(taskId, safePath)
        }
        val sizeBytes = bytes.size.toLong()
        if (sizeBytes > TaskFileUtils.MAX_IMAGE_PREVIEW_BYTES) {
            return FileViewerContentState.Fallback(
                reason = FileFallbackReason.OVERSIZED,
                sizeBytes = sizeBytes,
                mimeType = mimeType,
            )
        }

        val (widthPx, heightPx) = withContext(computeDispatcher) {
            readImageBounds(bytes)
        }
        return FileViewerContentState.Image(
            bytes = bytes,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            widthPx = widthPx,
            heightPx = heightPx,
        )
    }

    private fun readImageBounds(bytes: ByteArray): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            options.outWidth.coerceAtLeast(0) to options.outHeight.coerceAtLeast(0)
        } catch (_: Throwable) {
            0 to 0
        }
    }

    companion object {
        fun factory(
            taskId: String,
            path: String,
            agentApi: AgentApi,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TaskFileViewerViewModel(
                    taskId = taskId,
                    rawPath = path,
                    agentApi = agentApi,
                ) as T
        }
    }
}
