package com.kevinpatrickfield.records

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder

@Serializable
data class KeyFile(
    @SerialName("client_id") val clientId: String,
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
internal data class TokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Int = 3600,
    @SerialName("refresh_token") val refreshToken: String? = null,
)

@Serializable
data class Artist(val name: String = "", val id: String = "")

@Serializable
data class CoverImage(val url: String = "", val width: Int? = null)

@Serializable
data class Album(
    val id: String = "",
    val uri: String = "",
    val name: String = "",
    @SerialName("album_type") val albumType: String = "",
    @SerialName("total_tracks") val totalTracks: Int = 0,
    @SerialName("release_date") val releaseDate: String = "",
    val artists: List<Artist> = emptyList(),
    val images: List<CoverImage> = emptyList(),
    /** Set when this "record" is really a playlist. */
    val playlistId: String = "",
) {
    val artistNames: String get() = artists.joinToString(", ") { it.name }
    val year: String get() = releaseDate.take(4)
}

@Serializable
internal data class AlbumPage(val items: List<Album?> = emptyList(), val next: String? = null)

@Serializable
data class ArtistItem(val id: String = "", val name: String = "")

@Serializable
internal data class ArtistPage(val items: List<ArtistItem?> = emptyList())

@Serializable
internal data class ArtistSearchResponse(val artists: ArtistPage? = null)

@Serializable
internal data class TrackRef(
    val uri: String = "",
    val name: String = "",
    @SerialName("duration_ms") val durationMs: Long = 0,
)

/** One song on a side: its Spotify URI, title and length. */
data class Song(val uri: String, val name: String, val durationMs: Long = 0)

@Serializable
internal data class TrackPage(val items: List<TrackRef?> = emptyList(), val next: String? = null)

@Serializable
data class Count(val total: Int = 0)

@Serializable
data class PlaylistRef(
    val tracks: Count? = null,
    val items: Count? = null,
    val id: String = "",
    val uri: String = "",
    val name: String = "",
    val images: List<CoverImage>? = null,
)

@Serializable
internal data class PlaylistPage(val items: List<PlaylistRef?> = emptyList(), val next: String? = null)

/** A playlist entry. Spotify has called the inner object both "track" and "item". */
@Serializable
internal data class PlaylistEntry(val track: Track? = null, val item: Track? = null)

@Serializable
internal data class PlaylistEntryPage(val items: List<PlaylistEntry?> = emptyList(), val next: String? = null)

@Serializable
internal data class SearchResponse(val albums: AlbumPage? = null)

@Serializable
data class Device(
    val id: String? = null,
    val name: String = "",
    val type: String = "",
    @SerialName("is_active") val isActive: Boolean = false,
    @SerialName("volume_percent") val volume: Int? = null,
)

@Serializable
internal data class DevicesResponse(val devices: List<Device> = emptyList())

@Serializable
data class Track(
    val uri: String = "",
    val name: String = "",
    @SerialName("duration_ms") val durationMs: Long = 0,
    val artists: List<Artist> = emptyList(),
    val album: Album? = null,
)

@Serializable
data class PlayerState(
    @SerialName("is_playing") val isPlaying: Boolean = false,
    @SerialName("progress_ms") val progressMs: Long? = 0,
    val item: Track? = null,
    val device: Device? = null,
)

@Serializable
internal data class ArtistGenres(val genres: List<String> = emptyList())

@Serializable
internal data class Copyright(val text: String = "", val type: String = "")

@Serializable
internal data class AlbumFull(
    val label: String? = null,
    val copyrights: List<Copyright> = emptyList(),
    @SerialName("release_date") val releaseDate: String = "",
    @SerialName("release_date_precision") val precision: String = "",
)

@Serializable
internal data class TrackSearchItem(val uri: String = "", val name: String = "", @SerialName("duration_ms") val durationMs: Long = 0)

@Serializable
internal data class TrackSearchPage(val items: List<TrackSearchItem?> = emptyList())

@Serializable
internal data class TrackSearchResponse(val tracks: TrackSearchPage? = null)

@Serializable
internal data class ErrorBody(val error: ErrorDetail? = null)

@Serializable
internal data class ErrorDetail(val message: String? = null)

class SpotifyException(val status: Int, message: String) : Exception(message)

/**
 * Talks to Spotify's Web API. The phone never signs in itself (LightOS has no browser):
 * it uses a refresh token made on the laptop and delivered as a key file through the
 * Tool Manager. Spotify may hand back a new refresh token on each refresh, so it is saved.
 */
class Spotify(
    private val loadKey: suspend () -> KeyFile?,
    private val saveRefreshToken: suspend (String) -> Unit,
) {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private val http = HttpClient(OkHttp) { expectSuccess = false }
    private var access: String? = null
    private var expiresAt = 0L

    /** When Spotify says "too many requests", Vinyl stays quiet until this time instead of asking again. */
    @Volatile private var quietUntil = 0L

    private suspend fun token(): String {
        val cached = access
        if (cached != null && System.currentTimeMillis() < expiresAt - 60_000) return cached
        val key = loadKey() ?: throw SpotifyException(0, "No Spotify key yet.")
        val res = http.submitForm(
            url = "https://accounts.spotify.com/api/token",
            formParameters = parameters {
                append("grant_type", "refresh_token")
                append("refresh_token", key.refreshToken)
                append("client_id", key.clientId)
            },
        )
        if (!res.status.isSuccess()) {
            throw SpotifyException(res.status.value, "Spotify key expired. Send a new one from the laptop.")
        }
        val t = json.decodeFromString<TokenResponse>(res.bodyAsText())
        access = t.accessToken
        expiresAt = System.currentTimeMillis() + t.expiresIn * 1000L
        t.refreshToken?.let { saveRefreshToken(it) }
        return t.accessToken
    }

    fun forgetAccess() {
        access = null
        expiresAt = 0
    }

    private suspend fun call(method: HttpMethod, path: String, body: String? = null, retry: Boolean = true): String {
        val wait = quietUntil - System.currentTimeMillis()
        if (wait > 0) throw SpotifyException(429, "Spotify asked Vinyl to slow down. Try again in ${(wait / 60_000) + 1} min.")
        val tk = token()
        val res = http.request("https://api.spotify.com/v1$path") {
            this.method = method
            header(HttpHeaders.Authorization, "Bearer $tk")
            if (body != null) setBody(TextContent(body, ContentType.Application.Json))
        }
        if (res.status.value == 401 && retry) {
            forgetAccess()
            return call(method, path, body, false)
        }
        if (res.status.value == 429) {
            val seconds = res.headers["Retry-After"]?.toLongOrNull() ?: 60L
            quietUntil = System.currentTimeMillis() + seconds.coerceAtLeast(5) * 1000
            throw SpotifyException(429, "Spotify asked Vinyl to slow down. Try again in ${(seconds / 60) + 1} min.")
        }
        val text = res.bodyAsText()
        if (!res.status.isSuccess()) {
            val msg = runCatching { json.decodeFromString<ErrorBody>(text).error?.message }.getOrNull()
            throw SpotifyException(res.status.value, msg ?: "Spotify error ${res.status.value}")
        }
        return text
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    suspend fun searchAlbums(query: String, limit: Int, offset: Int): Pair<List<Album>, Boolean> {
        val text = call(HttpMethod.Get, "/search?type=album&limit=$limit&offset=$offset&q=${enc(query)}")
        val page = json.decodeFromString<SearchResponse>(text).albums
        return (page?.items?.filterNotNull() ?: emptyList()) to (page?.next != null)
    }

    suspend fun searchArtists(name: String): List<ArtistItem> {
        val text = call(HttpMethod.Get, "/search?type=artist&limit=5&q=${enc(name)}")
        return json.decodeFromString<ArtistSearchResponse>(text).artists?.items?.filterNotNull() ?: emptyList()
    }

    /** Full studio albums only (no singles, EPs, compilations or guest spots). */
    suspend fun artistAlbums(artistId: String, limit: Int, offset: Int): Pair<List<Album>, Boolean> {
        val text = call(HttpMethod.Get, "/artists/${enc(artistId)}/albums?include_groups=album&limit=$limit&offset=$offset")
        val page = json.decodeFromString<AlbumPage>(text)
        return page.items.filterNotNull() to (page.next != null)
    }

    /** Follows Spotify's "next" links, dropping to 10 per page if 50 is refused. */
    private suspend fun allPages(first: String, max: Int = 2000, each: (String) -> String?) {
        var url: String? = first
        var count = 0
        while (url != null && count < max) {
            val text = try {
                call(HttpMethod.Get, url)
            } catch (e: SpotifyException) {
                if (e.status == 400 && url.contains("limit=50")) { url = url.replace("limit=50", "limit=10"); continue } else throw e
            }
            count++
            url = each(text)?.removePrefix("https://api.spotify.com/v1")
        }
    }

    suspend fun myPlaylists(): List<PlaylistRef> {
        val out = ArrayList<PlaylistRef>()
        allPages("/me/playlists?limit=50", max = 20) { text ->
            val page = json.decodeFromString<PlaylistPage>(text)
            out.addAll(page.items.filterNotNull())
            page.next
        }
        return out
    }

    /** Every song in a playlist, in order. */
    suspend fun playlistTrackUris(playlistId: String): List<Song> {
        val out = ArrayList<Song>()
        val collect: (String) -> String? = { text ->
            val page = json.decodeFromString<PlaylistEntryPage>(text)
            page.items.filterNotNull().mapNotNull { it.item ?: it.track }
                .filter { it.uri.startsWith("spotify:track:") }
                .forEach { out.add(Song(it.uri, it.name, it.durationMs)) }
            page.next
        }
        try {
            allPages("/playlists/${enc(playlistId)}/items?limit=50", max = 10, each = collect)
        } catch (e: SpotifyException) {
            if (e.status == 404 || e.status == 403) allPages("/playlists/${enc(playlistId)}/tracks?limit=50", max = 10, each = collect)
            else throw e
        }
        return out
    }

    /** The main artist of every song in a playlist, each once, in playlist order. */
    suspend fun playlistArtists(playlistId: String): List<Artist> {
        val out = LinkedHashMap<String, Artist>()
        val collect: (String) -> String? = { text ->
            val page = json.decodeFromString<PlaylistEntryPage>(text)
            page.items.filterNotNull().mapNotNull { it.item ?: it.track }
                .mapNotNull { t -> t.artists.firstOrNull()?.takeIf { it.name.isNotBlank() || it.id.isNotBlank() } }
                .forEach { a -> out.putIfAbsent(a.id.ifBlank { a.name.lowercase() }, a) }
            page.next
        }
        try {
            allPages("/playlists/${enc(playlistId)}/items?limit=50", max = 10, each = collect)
        } catch (e: SpotifyException) {
            if (e.status == 404 || e.status == 403) allPages("/playlists/${enc(playlistId)}/tracks?limit=50", max = 10, each = collect)
            else throw e
        }
        return out.values.toList()
    }

    /** Genre labels Spotify keeps for an artist (often empty). */
    suspend fun artistGenres(artistId: String): List<String> =
        runCatching { json.decodeFromString<ArtistGenres>(call(HttpMethod.Get, "/artists/${enc(artistId)}")).genres }
            .getOrDefault(emptyList())

    suspend fun setVolume(percent: Int, deviceId: String? = null) {
        val dev = deviceId?.let { "&device_id=${enc(it)}" } ?: ""
        call(HttpMethod.Put, "/me/player/volume?volume_percent=${percent.coerceIn(0, 100)}$dev")
    }

    /** The albums of every song in a playlist, in playlist order, each once. */
    suspend fun playlistAlbums(playlistId: String): List<Album> {
        val out = LinkedHashMap<String, Album>()
        val collect: (String) -> String? = { text ->
            val page = json.decodeFromString<PlaylistEntryPage>(text)
            page.items.filterNotNull().mapNotNull { (it.item ?: it.track)?.album }
                .filter { it.id.isNotEmpty() }
                .forEach { out.putIfAbsent(it.id, it) }
            page.next
        }
        try {
            allPages("/playlists/${enc(playlistId)}/items?limit=50", each = collect)
        } catch (e: SpotifyException) {
            if (e.status == 404 || e.status == 403) allPages("/playlists/${enc(playlistId)}/tracks?limit=50", each = collect)
            else throw e
        }
        return out.values.toList()
    }

    suspend fun devices(): List<Device> =
        json.decodeFromString<DevicesResponse>(call(HttpMethod.Get, "/me/player/devices")).devices

    suspend fun playAlbum(deviceId: String, albumUri: String) {
        runCatching { call(HttpMethod.Put, "/me/player/shuffle?state=false&device_id=${enc(deviceId)}") }
        call(
            HttpMethod.Put,
            "/me/player/play?device_id=${enc(deviceId)}",
            """{"context_uri":"$albumUri","offset":{"position":0},"position_ms":0}""",
        )
    }

    /** Every song on an album, in order. */
    suspend fun albumTracks(albumId: String): List<Song> {
        val out = ArrayList<Song>()
        var limit = 50
        while (out.size < 400) {
            val page = try {
                json.decodeFromString<TrackPage>(
                    call(HttpMethod.Get, "/albums/${enc(albumId)}/tracks?limit=$limit&offset=${out.size}")
                )
            } catch (e: SpotifyException) {
                if (e.status == 400 && limit > 10) { limit = 10; continue } else throw e
            }
            val songs = page.items.filterNotNull().filter { it.uri.isNotEmpty() }.map { Song(it.uri, it.name, it.durationMs) }
            out.addAll(songs)
            if (page.next == null || songs.isEmpty()) break
        }
        return out
    }

    /** Plays exactly these tracks in order, then stops, like one side of a record. */
    suspend fun playTracks(deviceId: String, uris: List<String>, startUri: String? = null) {
        runCatching { call(HttpMethod.Put, "/me/player/shuffle?state=false&device_id=${enc(deviceId)}") }
        val list = uris.joinToString(",", "[", "]") { "\"" + it + "\"" }
        val offset = if (startUri != null) ""","offset":{"uri":"$startUri"}""" else ""
        call(HttpMethod.Put, "/me/player/play?device_id=${enc(deviceId)}", """{"uris":$list$offset,"position_ms":0}""")
    }

    suspend fun state(): PlayerState? {
        val text = call(HttpMethod.Get, "/me/player")
        if (text.isBlank()) return null
        return json.decodeFromString<PlayerState>(text)
    }

    suspend fun pause() { call(HttpMethod.Put, "/me/player/pause") }
    suspend fun resume() { call(HttpMethod.Put, "/me/player/play") }
    suspend fun next(deviceId: String? = null) {
        call(HttpMethod.Post, "/me/player/next" + (deviceId?.let { "?device_id=${enc(it)}" } ?: ""))
    }

    /** Sleeve notes: "Released March 4, 2016 · Gondwana Records". Null if Spotify gives nothing useful. */
    suspend fun sleeveNotes(albumId: String): String? = runCatching {
        val a = json.decodeFromString<AlbumFull>(call(HttpMethod.Get, "/albums/${enc(albumId)}"))
        val months = listOf("January", "February", "March", "April", "May", "June", "July", "August",
            "September", "October", "November", "December")
        val p = a.releaseDate.split("-")
        val date = when {
            a.precision == "day" && p.size == 3 -> "${months[p[1].toInt() - 1]} ${p[2].toInt()}, ${p[0]}"
            a.precision == "month" && p.size >= 2 -> "${months[p[1].toInt() - 1]} ${p[0]}"
            else -> p.firstOrNull().orEmpty()
        }
        val label = a.label?.takeIf { it.isNotBlank() }
            ?: a.copyrights.firstOrNull { it.type == "P" }?.text?.replace(Regex("^(℗|©|\\(P\\)|\\(C\\)|\\s|\\d)+"), "")?.trim()
        listOfNotNull(date.takeIf { it.isNotBlank() }?.let { "Released $it" }, label?.takeIf { it.isNotBlank() })
            .joinToString(" · ").ifBlank { null }
    }.getOrNull()

    /** A short vinyl-crackle recording on Spotify, for the needle drop. */
    suspend fun findCrackle(): String? = runCatching {
        val text = call(HttpMethod.Get, "/search?type=track&limit=10&q=${enc("vinyl crackle")}")
        json.decodeFromString<TrackSearchResponse>(text).tracks?.items.orEmpty().filterNotNull()
            .filter { it.durationMs in 8_000..600_000 && it.name.contains("crackl", ignoreCase = true) }
            .minByOrNull { it.durationMs }?.uri
    }.getOrNull()
    suspend fun previous() { call(HttpMethod.Post, "/me/player/previous") }

    /** Spotify's cover images are public, so no sign-in header. */
    suspend fun imageBytes(url: String): ByteArray = http.get(url).readRawBytes()

    fun close() = http.close()
}
