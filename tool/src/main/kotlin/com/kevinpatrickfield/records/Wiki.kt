package com.kevinpatrickfield.records

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder

@Serializable
private data class WikiSearchHit(val title: String = "")

@Serializable
private data class WikiSearchQuery(val search: List<WikiSearchHit> = emptyList())

@Serializable
private data class WikiSearch(val query: WikiSearchQuery? = null)

@Serializable
private data class WikiSummary(
    val type: String = "",
    val title: String = "",
    val description: String = "",
    val extract: String = "",
)

/**
 * A short write-up of an album: the opening paragraph of its English Wikipedia article
 * (free to show, with credit). Returns null when there is no article that is clearly this album.
 */
class Wiki {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private val http = HttpClient(OkHttp) { expectSuccess = false }
    private val cache = HashMap<String, String?>()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun simple(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("\\s*[(\\[].*?[)\\]]"), "")
        .replace(Regex("[^\\p{L}\\p{N} ]"), "")
        .lowercase().trim()

    private suspend fun getText(url: String): String? {
        val res = http.get(url) { header(HttpHeaders.UserAgent, "Vinyl/1.0 (Light Phone III tool; personal use)") }
        return if (res.status.isSuccess()) res.bodyAsText() else null
    }

    suspend fun about(album: String, artist: String): String? {
        val key = "$artist|$album"
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        val result = runCatching { look(album, artist) }.getOrNull()
        synchronized(cache) { cache[key] = result }
        return result
    }

    private suspend fun look(album: String, artist: String): String? {
        val name = simple(album)
        val who = simple(artist)
        if (name.isEmpty()) return null
        val searchText = getText(
            "https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=5&srsearch=" +
                enc("$album $artist album")
        ) ?: return null
        val titles = json.decodeFromString<WikiSearch>(searchText).query?.search.orEmpty().map { it.title }
        for (title in titles) {
            if (simple(title) != name) continue
            val summaryText = getText(
                "https://en.wikipedia.org/api/rest_v1/page/summary/" + enc(title.replace(' ', '_'))
            ) ?: continue
            val s = json.decodeFromString<WikiSummary>(summaryText)
            if (s.type == "disambiguation" || s.extract.isBlank()) continue
            val about = (s.description + " " + s.extract).lowercase()
            val isAlbum = "album" in about || " ep " in " $about "
            val byArtist = who.isEmpty() || simple(about).contains(who)
            if (isAlbum && byArtist) return s.extract.trim()
        }
        return null
    }

    fun close() = http.close()
}
