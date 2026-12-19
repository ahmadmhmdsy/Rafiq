package app.rafiq.data.push

import app.rafiq.core.contracts.PushPayload
import app.rafiq.data.local.RafiqJson

/** Decodes the ids-only push payload defined in docs/blueprint/contracts.md section 6. */
object PushPayloadCodec {
    fun decode(bytes: ByteArray): PushPayload? = decode(bytes.toString(Charsets.UTF_8))

    fun decode(raw: String): PushPayload? = try {
        RafiqJson.decodeFromString<PushPayload>(raw).takeIf { payload ->
            payload.v == SUPPORTED_VERSION && payload.seq >= 0L && payload.kind.isNotBlank()
        }
    } catch (_: Throwable) {
        null
    }

    private const val SUPPORTED_VERSION = 1
}
