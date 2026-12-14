package com.kevinpatrickfield.records

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
private data class ClaudeBlock(val type: String = "", val text: String = "")

@Serializable
private data class ClaudeErrorDetail(val message: String = "")

@Serializable
private data class ClaudeError(val error: ClaudeErrorDetail? = null)

@Serializable
private data class ClaudeReply(val content: List<ClaudeBlock> = emptyList())

class ClaudeException(val status: Int, message: String, val retryAfterSeconds: Long? = null) : Exception(message)

/**
 * Writes a few sentences on how an album sounds, using the Claude API with the person's own key.
 * Called once per album; the result is saved on the phone.
 */
class Claude(private val apiKey: String) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private val http = HttpClient(OkHttp) { expectSuccess = false }

    suspend fun describeSound(album: String, artist: String, year: String, songs: List<String>, genres: List<String>, notes: String?, readReviews: Boolean = true): String {
        val prompt = buildString {
            appendLine("Album: $album")
            appendLine("Artist: $artist")
            if (year.isNotBlank()) appendLine("Year: $year")
            if (songs.isNotEmpty()) appendLine("Songs: " + songs.joinToString("; "))
            if (genres.isNotEmpty()) appendLine("Genres: " + genres.joinToString(", "))
            if (!notes.isNullOrBlank()) appendLine("Background notes (for your reference only, do not repeat): $notes")
            appendLine()
            if (readReviews) append(
                "First, search for a review of this album (Pitchfork, AllMusic, Bandcamp, The Quietus " +
                    "and the like) to learn how it actually sounds. Use them only as reference: write entirely in " +
                    "your own words and never quote or closely paraphrase a review. Then, "
            )
            append(
                "In three or four sentences, evoke how this album sounds and feels. Write like a poet with a " +
                    "good ear: vivid, sensory images (light, weather, places, time of day, textures you could touch), " +
                    "but every image should come from what is really in the music. " +
                    "Name the main instruments and sounds. Say plainly whether it is instrumental or has vocals; " +
                    "if it has vocals, say what kind (sung, spoken, wordless, choral) and how they sit in the mix, " +
                    "and the language if it isn't English. " +
                    "No biography, history, release details, chart or review talk, and no stock praise " +
                    "(\"masterpiece\", \"stunning\", \"haunting\"). Present tense, no title or heading. " +
                    "If you don't know this album well, stay general rather than inventing specifics."
            )
        }
        val body = buildJsonObject {
            put("model", "claude-haiku-5-5")
            put("max_tokens", 500)
            if (readReviews) put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("type", "web_search_20250305")
                    put("name", "web_search")
                    put("max_uses", 1)
                })
            })
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", JsonPrimitive(prompt))
                })
            })
        }
        val res = http.post("https://api.anthropic.com/v1/messages") {
            header("x-api-key", apiKey)
            header("anthropic-version", "2023-06-01")
            setBody(TextContent(body.toString(), ContentType.Application.Json))
        }
        val text = res.bodyAsText()
        if (!res.status.isSuccess()) {
            val why = runCatching { json.decodeFromString<ClaudeError>(text).error?.message }.getOrNull()
            val wait = res.headers["retry-after"]?.toLongOrNull()
            throw ClaudeException(res.status.value, why?.takeIf { it.isNotBlank() } ?: "Claude error ${res.status.value}", wait)
        }
        // Only the text written after the last search is the description.
        val blocks = json.decodeFromString<ClaudeReply>(text).content
        val afterSearch = blocks.indexOfLast { it.type == "web_search_tool_result" }
        return blocks.drop(afterSearch + 1)
            .filter { it.type == "text" }
            .joinToString("") { it.text }
            .trim()
    }

    fun close() = http.close()
}
