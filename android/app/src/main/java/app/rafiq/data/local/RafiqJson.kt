package app.rafiq.data.local

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

@OptIn(ExperimentalSerializationApi::class)
val RafiqJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}
