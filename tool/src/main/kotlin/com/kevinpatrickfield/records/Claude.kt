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
private data class ClaudeReply(val content: List<ClaudeBlock> = emptyList())

class ClaudeException(val status: Int, message: String) : Exception(message)

/**
 * Writes a few sentences on how an album sounds, using the Claude API with the person's own key.
 * Called once per album; the result is saved on the phone.
 */
class Claude(private val apiKey: String) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private val http = HttpClient(OkHttp) { expectSuccess = false }

    suspend fun describeSound(album: String, artist: String, year: String, songs: List<String>, notes: String?): String {
        val prompt = buildString {
            appendLine("Album: $album")
            appendLine("Artist: $artist")
            if (year.isNotBlank()) appendLine("Year: $year")
            if (songs.isNotEmpty()) appendLine("Songs: " + songs.joinToString("; "))
            if (!notes.isNullOrBlank()) appendLine("Background notes (for your reference only, do not repeat): $notes")
            appendLine()
            append(
                "In two or three sentences, describe what this album sounds and feels like to listen to: " +
                    "textures, instruments, tempo, space, mood, the kind of moment it suits. " +
                    "No biography, history, release details, chart or review talk, and no praise words like " +
                    "\"masterpiece\" or \"stunning\". Write plainly, present tense, no title or heading. " +
                    "If you don't know this album well, stay general and grounded in the details above " +
                    "rather than inventing specifics."
            )
        }
        val body = buildJsonObject {
            put("model", "claude-haiku-5-5")
            put("max_tokens", 300)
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
            throw ClaudeException(res.status.value, "Claude error ${res.status.value}")
        }
        return json.decodeFromString<ClaudeReply>(text).content
            .filter { it.type == "text" }
            .joinToString("") { it.text }
            .trim()
    }

    fun close() = http.close()
}
