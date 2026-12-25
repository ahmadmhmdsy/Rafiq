package app.rafiq.data.ai

import app.rafiq.data.local.RafiqJson
import app.rafiq.domain.ai.AiException
import app.rafiq.domain.ai.AiModelInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Like runCatching, but a cancelled call stays cancelled instead of becoming an error message. */
internal inline fun <T> resultOf(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/** HTTP status and body. Pressing Stop ends the call at once instead of after its timeout. */
internal suspend fun OkHttpClient.fetchText(request: Request): Pair<Int, String> =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use { it.code to it.body?.string().orEmpty() } }
                    if (!continuation.isActive) return
                    result.fold(continuation::resume, continuation::resumeWithException)
                }
            },
        )
    }

/**
 * Reads the list that OpenAI, OpenRouter, OpenCode, Ollama and Anthropic all send: `data` with an
 * `id` for each model. The newest models come first when the provider gives their dates.
 */
internal fun parseModelList(rawBody: String): List<AiModelInfo> {
    val data = runCatching { RafiqJson.parseToJsonElement(rawBody).jsonObject["data"] as? JsonArray }.getOrNull()
        ?: throw AiException("invalid_response", "The provider did not send a model list")
    return data.mapNotNull { element ->
        val item = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
        fun text(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val id = text("id") ?: return@mapNotNull null
        val created = (item["created"] as? JsonPrimitive)?.longOrNull
            ?: text("created_at")?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() }
        AiModelInfo(id = id, name = text("display_name") ?: text("name") ?: id) to (created ?: 0L)
    }.sortedByDescending { it.second }.map { it.first }.distinctBy { it.id }
}
