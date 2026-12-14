package com.kevinpatrickfield.records

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Hand-written labels for a record: kept in tags.json in the light-records repo. */
@Serializable
data class Tag(
    val vocals: String = "",       // "instrumental" or "vocal"
    val energy: String = "",       // "calm", "steady" or "lively"
    val sound: String = "",        // "acoustic", "electronic" or "mixed"
    val instruments: String = "",
    val genre: String = "",
)

object Tags {
    private const val URL = "https://kevinpatrickfield-hub.github.io/light-records/tags.json"
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    /** "artist|album", simplified, so small spelling differences and "(Deluxe)" still match. */
    fun key(artist: String, album: String): String {
        fun simple(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("\\s*[(\\[].*$"), "")
            .replace(Regex("[^\\p{L}\\p{N} ]"), "")
            .lowercase().trim()
        return simple(artist) + "|" + simple(album)
    }

    suspend fun load(): Map<String, Tag> {
        val http = HttpClient(OkHttp) { expectSuccess = false }
        return try {
            val res = http.get(URL)
            if (!res.status.isSuccess()) emptyMap()
            else json.decodeFromString(MapSerializer(String.serializer(), Tag.serializer()), res.bodyAsText())
                .mapKeys { (k, _) -> k.split("|").let { p -> key(p.getOrElse(0) { "" }, p.getOrElse(1) { "" }) } }
        } catch (e: Exception) {
            emptyMap()
        } finally {
            http.close()
        }
    }
}
