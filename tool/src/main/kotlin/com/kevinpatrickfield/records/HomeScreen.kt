package com.kevinpatrickfield.records

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightFileShare
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val CLIENT_ID = stringPreferencesKey("client_id")
private val REFRESH = stringPreferencesKey("refresh_token")
private val TARGET = stringPreferencesKey("target")

private const val LABEL = "Gondwana Records"
private val FALLBACK_ARTISTS = listOf(
    "GoGo Penguin", "Matthew Halsall", "Portico Quartet", "Mammal Hands", "Hania Rani",
    "Chip Wickham", "Svaneborg Kardyb", "Jasmine Myra", "Sunda Arc", "Allysha Joy",
    "Dwight Trible", "Caoilfhionn Rose", "Phil France", "Nat Birchall", "Ishmael Ensemble",
)

/** Whole discographies (full albums only) added alongside the label. */
private val EXTRA_ARTISTS = listOf("Goth Babe", "Jaguar Sun", "Ólafur Arnalds", "Blanco White")

private fun norm(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").lowercase().trim()

/** The name the laptop page uses as a Spotify speaker. */
private const val PAGE_DEVICE = "Records"

class HomeViewModel(
    private val dataStore: DataStore<Preferences>,
    private val fileShare: LightFileShare,
) : LightViewModel<Unit>() {

    val hasKey = MutableStateFlow<Boolean?>(null)
    val albums = MutableStateFlow<List<Album>>(emptyList())
    val loading = MutableStateFlow(false)
    val status = MutableStateFlow<String?>(null)
    val now = MutableStateFlow<PlayerState?>(null)
    /** "page" = the Records page on the laptop, "app" = the Spotify desktop app (lossless). */
    val target = MutableStateFlow("app")
    val cover = MutableStateFlow<ImageBitmap?>(null)
    /** The record pulled out to choose a side, its two sides (track URIs) and its cover. */
    val selected = MutableStateFlow<Album?>(null)
    val sides = MutableStateFlow<List<List<String>>?>(null)
    val selectedCover = MutableStateFlow<ImageBitmap?>(null)
    val bigCover = MutableStateFlow(false)
    private var coverUrl: String? = null
    private var pollJob: Job? = null

    private val spotify = Spotify(
        loadKey = {
            val p = dataStore.data.first()
            val id = p[CLIENT_ID]
            val rt = p[REFRESH]
            if (id != null && rt != null) KeyFile(id, rt) else null
        },
        saveRefreshToken = { rt -> dataStore.edit { it[REFRESH] = rt } },
    )

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch(Dispatchers.IO) {
            importKeyFile()
            val p = dataStore.data.first()
            target.value = p[TARGET] ?: "app"
            val ok = p[CLIENT_ID] != null && p[REFRESH] != null
            hasKey.value = ok
            if (!ok) return@launch
            if (albums.value.isEmpty()) loadAlbums()
            refreshNow()
        }
        pollJob?.cancel()
        pollJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(5000)
                if (hasKey.value == true) refreshNow()
            }
        }
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        super.onScreenHide(screen)
        pollJob?.cancel()
    }

    fun toggleBigCover() { bigCover.value = !bigCover.value }

    /** Picks up a key file dropped in through the Tool Manager, saves it, then deletes the file. */
    private suspend fun importKeyFile() {
        val files = runCatching { fileShare.list(KEY_DIR) }.getOrDefault(emptyList())
            .filter { it.isFile && !it.name.startsWith(".") }
        for (f in files) {
            val text = fileShare.read("$KEY_DIR/${f.name}") { it.readText() } ?: continue
            val key = runCatching { spotify.json.decodeFromString<KeyFile>(text.trim()) }.getOrNull()
            if (key != null) {
                dataStore.edit {
                    it[CLIENT_ID] = key.clientId.trim()
                    it[REFRESH] = key.refreshToken.trim()
                }
                spotify.forgetAccess()
                albums.value = emptyList()
                files.forEach { runCatching { fileShare.delete("$KEY_DIR/${it.name}") } }
                return
            }
        }
    }

    private suspend fun loadAlbums() {
        loading.value = true
        status.value = null
        val seen = HashSet<String>()
        val found = ArrayList<Album>()
        fun add(list: List<Album>) {
            for (a in list) {
                if (a.uri.isEmpty()) continue
                if (a.albumType == "single" && a.totalTracks < 4) continue
                if (seen.add((a.name + "|" + a.artistNames).lowercase())) found.add(a)
            }
            albums.value = found.sortedByDescending { it.releaseDate }
        }
        try {
            search("label:\"$LABEL\"", 1000, ::add)
            if (found.size < 8) {
                for (artist in FALLBACK_ARTISTS) search("artist:\"$artist\"", 20, ::add)
            }
            for (name in EXTRA_ARTISTS) {
                runCatching { addDiscography(name, ::add) }
            }
            albums.value = found.sortedByDescending { it.releaseDate }
            if (found.isEmpty()) status.value = "Spotify returned no records."
        } catch (e: Exception) {
            status.value = message(e)
        } finally {
            loading.value = false
        }
    }

    private suspend fun search(query: String, max: Int, add: (List<Album>) -> Unit) {
        var offset = 0
        var limit = 50
        while (offset < max) {
            val page = try {
                spotify.searchAlbums(query, limit, offset)
            } catch (e: SpotifyException) {
                if (e.status == 400 && limit > 10) { limit = 10; continue } else throw e
            }
            add(page.first)
            if (!page.second || page.first.isEmpty()) break
            offset += limit
        }
    }

    private suspend fun addDiscography(name: String, add: (List<Album>) -> Unit) {
        val artists = spotify.searchArtists(name)
        val artist = artists.firstOrNull { norm(it.name) == norm(name) } ?: artists.firstOrNull() ?: return
        var offset = 0
        var limit = 50
        while (offset < 500) {
            val page = try {
                spotify.artistAlbums(artist.id, limit, offset)
            } catch (e: SpotifyException) {
                if (e.status == 400 && limit > 10) { limit = 10; continue } else throw e
            }
            add(page.first.map { it.copy(albumType = "album") })
            if (!page.second || page.first.isEmpty()) break
            offset += limit
        }
    }

    fun open(album: Album) {
        selected.value = album
        sides.value = null
        selectedCover.value = null
        status.value = null
        viewModelScope.launch(Dispatchers.IO) {
            launch { selectedCover.value = loadImage(album.images.maxByOrNull { it.width ?: 0 }?.url) }
            try {
                val tracks = spotify.albumTracks(album.id)
                val half = (tracks.size + 1) / 2
                if (selected.value?.id == album.id) {
                    sides.value = if (tracks.size < 2) listOf(tracks) else listOf(tracks.take(half), tracks.drop(half))
                }
            } catch (e: Exception) {
                status.value = message(e)
            }
        }
    }

    override fun onBackPressed(): Boolean {
        if (bigCover.value) { bigCover.value = false; return true }
        if (selected.value != null) { selected.value = null; status.value = null; return true }
        return false
    }

    private suspend fun pickDevice(): Device? {
        val devices = spotify.devices().filter { it.id != null }
        return if (target.value == "app") {
            devices.firstOrNull { it.type.equals("Computer", true) && it.name != PAGE_DEVICE }
        } else {
            devices.firstOrNull { it.name == PAGE_DEVICE }
        } ?: devices.firstOrNull { it.isActive } ?: devices.firstOrNull()
    }

    fun playSide(index: Int) {
        val album = selected.value ?: return
        val tracks = sides.value?.getOrNull(index) ?: return
        val side = ('A' + index).toString()
        viewModelScope.launch(Dispatchers.IO) {
            status.value = "Putting on side $side…"
            try {
                val pick = pickDevice()
                if (pick == null) {
                    status.value = if (target.value == "app") "Open Spotify on the laptop first."
                    else "Open the Records page on the laptop first."
                    return@launch
                }
                spotify.playTracks(pick.id!!, tracks)
                status.value = "${album.name}, side $side"
                selected.value = null
                delay(1200)
                refreshNow()
            } catch (e: Exception) {
                status.value = message(e)
            }
        }
    }

    private suspend fun loadImage(url: String?): ImageBitmap? = url?.let { u ->
        runCatching {
            val b = spotify.imageBytes(u)
            BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap()
        }.getOrNull()
    }

    fun control(action: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (action) {
                    "toggle" -> if (now.value?.isPlaying == true) spotify.pause() else spotify.resume()
                }
                delay(700)
                refreshNow()
            } catch (e: Exception) {
                status.value = message(e)
            }
        }
    }

    fun toggleTarget() {
        val t = if (target.value == "page") "app" else "page"
        target.value = t
        viewModelScope.launch(Dispatchers.IO) { dataStore.edit { it[TARGET] = t } }
    }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            albums.value = emptyList()
            loadAlbums()
            refreshNow()
        }
    }

    private suspend fun refreshNow() {
        val st = runCatching { spotify.state() }.getOrNull()
        now.value = st
        val imgs = st?.item?.album?.images.orEmpty()
        val url = imgs.maxByOrNull { it.width ?: 0 }?.url
        if (url != coverUrl) {
            coverUrl = url
            cover.value = loadImage(url)
        }
    }

    private fun message(e: Exception): String = when {
        e is SpotifyException && e.status == 403 -> "Spotify needs Premium to play from here."
        e is SpotifyException && e.status == 404 -> "That speaker isn't reachable. Open it on the laptop."
        e is SpotifyException -> e.message ?: "Spotify error"
        else -> "No connection. Check Wi-Fi."
    }

    override fun onCleared() {
        super.onCleared()
        spotify.close()
    }
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, HomeViewModel>(sealedActivity) {

    override val viewModelClass: Class<HomeViewModel>
        get() = HomeViewModel::class.java

    override fun createViewModel() = HomeViewModel(lightContext.dataStore, lightContext.fileShare)

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val hasKey by viewModel.hasKey.collectAsState()
        val albums by viewModel.albums.collectAsState()
        val loading by viewModel.loading.collectAsState()
        val status by viewModel.status.collectAsState()
        val now by viewModel.now.collectAsState()
        val target by viewModel.target.collectAsState()
        val cover by viewModel.cover.collectAsState()
        val bigCover by viewModel.bigCover.collectAsState()
        val selected by viewModel.selected.collectAsState()
        val sides by viewModel.sides.collectAsState()
        val selectedCover by viewModel.selectedCover.collectAsState()

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background)
            ) {
                LightTopBar(center = LightTopBarCenter.Text("Records", onClick = { viewModel.refresh() }))

                if (hasKey == false) {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                        LightText("Needs a Spotify key.", LightTextVariant.Copy)
                        LightText(
                            "On the laptop, open the Records page and choose Phone key. " +
                                "Then open Settings, Developer, Tool Manager on this phone and upload " +
                                "the file to Records, Spotify key. Come back here after.",
                            LightTextVariant.Detail,
                            lighten = true,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                    return@Column
                }

                val sel = selected
                if (sel != null) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                        selectedCover?.let {
                            CoverArt(it, Modifier.fillMaxWidth(0.62f).aspectRatio(1f))
                        }
                        LightText(sel.name, LightTextVariant.Copy, modifier = Modifier.padding(top = 14.dp))
                        LightText(
                            listOf(sel.artistNames, sel.year).filter { it.isNotBlank() }.joinToString(" · "),
                            LightTextVariant.Detail,
                            lighten = true,
                        )
                        status?.let { LightText(it, LightTextVariant.Detail, lighten = true, modifier = Modifier.padding(top = 8.dp)) }
                        val sd = sides
                        if (sd == null) {
                            LightText("Loading…", LightTextVariant.Detail, lighten = true, modifier = Modifier.padding(top = 16.dp))
                        } else {
                            sd.forEachIndexed { i, tracks ->
                                LightText(
                                    "side ${'A' + i} · ${tracks.size} songs",
                                    LightTextVariant.Copy,
                                    underline = true,
                                    modifier = Modifier
                                        .padding(top = 16.dp)
                                        .lightClickable { viewModel.playSide(i) },
                                )
                            }
                        }
                    }
                    return@Column
                }

                val track = now?.item
                val art = cover
                if (track != null && bigCover && art != null) {
                    Column(Modifier.padding(horizontal = 24.dp)) {
                        CoverArt(art, Modifier.fillMaxWidth().aspectRatio(1f).lightClickable { viewModel.toggleBigCover() })
                        LightText(track.name, LightTextVariant.Copy, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
                        LightText(track.artists.joinToString(", ") { it.name }, LightTextVariant.Detail, lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.padding(top = 10.dp)) {
                            ControlText(if (now?.isPlaying == true) "pause" else "play") { viewModel.control("toggle") }
                        }
                    }
                    return@Column
                }
                if (track != null) {
                    Row(Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (art != null) {
                        CoverArt(art, Modifier.size(72.dp).lightClickable { viewModel.toggleBigCover() })
                    }
                    Column(Modifier.padding(start = if (art != null) 14.dp else 0.dp)) {
                        LightText(
                            track.name,
                            LightTextVariant.Copy,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        LightText(
                            listOfNotNull(track.artists.joinToString(", ") { it.name }, track.album?.name)
                                .joinToString(" · "),
                            LightTextVariant.Detail,
                            lighten = true,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(Modifier.padding(top = 8.dp)) {
                            ControlText(if (now?.isPlaying == true) "pause" else "play") { viewModel.control("toggle") }
                        }
                    }
                    }
                }

                status?.let {
                    LightText(
                        it,
                        LightTextVariant.Detail,
                        lighten = true,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }

                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    if (albums.isEmpty() && loading) {
                        item { LightText("Loading…", LightTextVariant.Detail, lighten = true) }
                    }
                    items(albums, key = { it.uri }) { album ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .lightClickable { viewModel.open(album) }
                                .padding(vertical = 10.dp)
                        ) {
                            LightText(album.name, LightTextVariant.Copy)
                            LightText(
                                listOf(album.artistNames, album.year).filter { it.isNotBlank() }.joinToString(" · "),
                                LightTextVariant.Detail,
                                lighten = true,
                            )
                        }
                    }
                    if (albums.isNotEmpty()) {
                        item {
                            LightText(
                                if (target == "app") "playing on: Spotify app (lossless)" else "playing on: Records page",
                                LightTextVariant.Detail,
                                underline = true,
                                lighten = true,
                                modifier = Modifier
                                    .padding(vertical = 24.dp)
                                    .lightClickable { viewModel.toggleTarget() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Covers are shown in greyscale, to sit right on the Light Phone's black-and-white screen. */
@Composable
private fun CoverArt(image: ImageBitmap, modifier: Modifier) {
    Image(
        bitmap = image,
        contentDescription = "Album cover",
        contentScale = ContentScale.Crop,
        colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }),
        modifier = modifier,
    )
}

@Composable
private fun ControlText(label: String, onClick: () -> Unit) {
    LightText(
        label,
        LightTextVariant.Copy,
        underline = true,
        modifier = Modifier
            .padding(end = 28.dp)
            .lightClickable(onClick = onClick),
    )
}
