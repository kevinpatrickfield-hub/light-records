package com.kevinpatrickfield.records

import android.graphics.BitmapFactory
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import com.thelightphone.sdk.ui.LightIcon
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val CLIENT_ID = stringPreferencesKey("client_id")
private val REFRESH = stringPreferencesKey("refresh_token")
private val TARGET = stringPreferencesKey("target")
private val SHELF = stringPreferencesKey("shelf")
private val PLAY_ON = stringPreferencesKey("play_on")
private val CLAUDE_KEY = stringPreferencesKey("claude_key")
/** Bumped when the description style changes, so every record gets rewritten once. */
private val CRACKLE = stringPreferencesKey("crackle")
private const val VIBES_FILE = "cache/vibes-v2.json"

private const val CRATE = "vinyl"
/** Any song in this playlist brings in every full album by its artist. */
private val ARTIST_CRATE = Regex("^vinyl\\s*[-–—·:|]?\\s*artists?$")

/** A playlist named like "Vinyl – Sunday morning" becomes a record of its own. */
private val PLAYLIST_RECORD = Regex("^\\s*vinyl\\s*[-–—·:|]\\s*(.+)$", RegexOption.IGNORE_CASE)

private fun norm(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").lowercase().trim()

/** The name the laptop page uses as a Spotify speaker. */
private const val PAGE_DEVICE = "Vinyl"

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
    val sides = MutableStateFlow<List<List<Song>>?>(null)
    val selectedCover = MutableStateFlow<ImageBitmap?>(null)
    /** A paragraph about the record pulled out (from Wikipedia), when there is one. */
    val about = MutableStateFlow<String?>(null)
    /** Hand-written tags (vocals, energy, sound, instruments, genre), by Tags.key. */
    val tags = MutableStateFlow<Map<String, Tag>>(emptyMap())
    val aboutFromWiki = MutableStateFlow(false)
    private val wiki = Wiki()
    val bigCover = MutableStateFlow(false)
    private var coverUrl: String? = null
    private var pollJob: Job? = null
    private var firstShow = true
    private var lastLoad = 0L
    /** What is on the turntable: the record (album or playlist) and the songs of the side playing. */
    private var currentRecord: Album? = null
    private var currentUris: Set<String> = emptySet()
    /** Both sides of the record on the turntable, for the back of the sleeve. */
    val currentSides = MutableStateFlow<List<List<Song>>?>(null)
    val flipped = MutableStateFlow(false)
    val currentSide = MutableStateFlow(0)
    /** True when a side has played to its end: time to flip the record. */
    val sideEnded = MutableStateFlow(false)
    private var derivedFor: String? = null
    val nowLine = MutableStateFlow("")
    /** How the shelf is shown: "crate", "grid" or "list". */
    val shelfMode = MutableStateFlow("grid")
    /** The record on the turntable, so the shelf can mark it. */
    val playingId = MutableStateFlow<String?>(null)
    /** In the list: the artist whose albums are showing, or null for the artist index. */
    val listArtist = MutableStateFlow<String?>(null)
    /** In the genres view: the genre whose covers are showing, or null for the genre list. */
    val listGenre = MutableStateFlow<String?>(null)
    /** Where the endless shelf was left; -1 means pick a random spot the next time it opens. */
    var shelfIndex = -1
    /** Spotify devices for "plays on", and the one chosen (by name; empty = the laptop's Spotify app). */
    val devices = MutableStateFlow<List<Device>?>(null)
    val playOn = MutableStateFlow("")
    /** Covers for the shelf, by album id; only the most recent ones are kept. */
    val covers = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    private val coverCache = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > 48
    }
    private val coverLoading = HashSet<String>()
    val nowAlbum = MutableStateFlow("")
    val nowArtist = MutableStateFlow("")
    @Volatile private var fading = false
    /** True during the needle drop: the crackle is playing, so the screen keeps showing the record. */
    @Volatile private var needling = false
    val notes = MutableStateFlow<String?>(null)
    val currentNotes = MutableStateFlow<String?>(null)
    val volume = MutableStateFlow<Int?>(null)
    private var volumeJob: Job? = null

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
            dataStore.edit { it.remove(CLAUDE_KEY) }
            runCatching { fileShare.delete("cache/vibes.json") }
            runCatching { fileShare.delete(VIBES_FILE) }
            launch { tags.value = Tags.load() }
            importKeyFile()
            val p = dataStore.data.first()
            target.value = p[TARGET] ?: "app"
            playOn.value = p[PLAY_ON] ?: ""
            shelfMode.value = (p[SHELF] ?: "grid").let { if (it in listOf("artists", "genres")) it else "grid" }
            val ok = p[CLIENT_ID] != null && p[REFRESH] != null
            hasKey.value = ok
            if (!ok) return@launch
            refreshNow()
            if (firstShow && now.value?.isPlaying == true) bigCover.value = true
            firstShow = false
            if (albums.value.isEmpty() || System.currentTimeMillis() - lastLoad > 10 * 60_000) loadAlbums()
        }
        pollJob?.cancel()
        pollJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                // Check what's playing often only while the record is on screen; otherwise rarely.
                delay(if (bigCover.value) 10_000 else 45_000)
                if (hasKey.value == true) refreshNow()
            }
        }
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        super.onScreenHide(screen)
        pollJob?.cancel()
    }

    fun showNow() { bigCover.value = true }

    fun showArtist(name: String?) { listArtist.value = name }
    fun showGenre(name: String?) { listGenre.value = name }

    /** One step back on the shelf: an artist's albums → artists, a genre's covers → genres, anything else → covers. */
    fun shelfBack(): Boolean {
        when {
            listArtist.value != null -> listArtist.value = null
            listGenre.value != null -> listGenre.value = null
            shelfMode.value != "grid" -> setShelfMode("grid")
            else -> return false
        }
        return true
    }

    /** From the back of the sleeve (when paused): put on a whole side from its first song. */
    fun playWholeSide(index: Int) {
        if (now.value?.isPlaying == true) return
        val all = currentSides.value ?: return
        val album = currentRecord ?: return
        sides.value = all
        selected.value = album
        playSide(index)
    }

    fun loadDevices() {
        devices.value = null
        viewModelScope.launch(Dispatchers.IO) {
            devices.value = runCatching { spotify.devices().filter { it.id != null && it.name != PAGE_DEVICE } }
                .getOrElse { status.value = message(it as? Exception ?: Exception()); emptyList() }
        }
    }

    fun choosePlayOn(name: String) {
        playOn.value = name
        viewModelScope.launch(Dispatchers.IO) { dataStore.edit { it[PLAY_ON] = name } }
    }

    fun setShelfMode(mode: String) {
        if (mode == "menu") loadDevices()
        listArtist.value = null
        listGenre.value = null
        shelfMode.value = mode
        viewModelScope.launch(Dispatchers.IO) { dataStore.edit { it[SHELF] = mode } }
    }

    /** Fetches a record's cover for the shelf, once. */
    fun needCover(album: Album) {
        val key = album.id
        synchronized(coverCache) {
            if (coverCache.containsKey(key) || !coverLoading.add(key)) return
        }
        val imgs = album.images
        val url = (imgs.filter { (it.width ?: 0) in 280..700 }.maxByOrNull { it.width ?: 0 } ?: imgs.firstOrNull())?.url
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = loadImage(url)
            synchronized(coverCache) {
                coverLoading.remove(key)
                if (bmp != null) {
                    coverCache[key] = bmp
                    covers.value = HashMap(coverCache)
                }
            }
        }
    }

    /** Put the record back without playing it. */
    fun closeRecord() { selected.value = null; status.value = null }

    /** Put the other side on, from the playing screen. */
    fun flipRecord() {
        val all = currentSides.value ?: return
        val album = currentRecord ?: return
        sides.value = all
        selected.value = album
        playSide((currentSide.value + 1) % all.size)
    }

    /** Leave the record playing and go back to the shelf. */
    fun toShelf() { flipped.value = false; bigCover.value = false }

    private val fadeSteps = 3
    private val fadeStepMs = 300L

    /** Turns the music down to silence over about two seconds; returns the volume to come back to. */
    private suspend fun fadeOut(): Int {
        val level = volume.value ?: now.value?.device?.volume ?: 60
        fading = true
        for (i in 1..fadeSteps) {
            runCatching { spotify.setVolume(level * (fadeSteps - i) / fadeSteps) }
            delay(fadeStepMs)
        }
        return level
    }

    private suspend fun fadeIn(level: Int) {
        for (i in 1..fadeSteps) {
            runCatching { spotify.setVolume(level * i / fadeSteps) }
            delay(fadeStepMs)
        }
        fading = false
        volume.value = level
    }

    /** Pause and play never cut: the song fades out, and fades back in. */
    private suspend fun gentleToggle() {
        if (now.value?.isPlaying == true) {
            val level = fadeOut()
            spotify.pause()
            delay(250)
            runCatching { spotify.setVolume(level) }
            fading = false
        } else {
            val level = volume.value ?: now.value?.device?.volume ?: 60
            fading = true
            runCatching { spotify.setVolume(0) }
            spotify.resume()
            fadeIn(level)
        }
    }

    /**
     * The needle drop: a soft crackle rises, dips, and the side fades up out of it.
     * The crackle is a short recording on Spotify, kept quiet (about a quarter of the listening level).
     */
    private suspend fun needleDrop(deviceId: String, uris: List<String>) {
        val p = dataStore.data.first()
        val crackle = p[CRACKLE] ?: spotify.findCrackle()?.also { c -> dataStore.edit { it[CRACKLE] = c } }
        if (crackle == null) { gentleSwitch(deviceId) { spotify.playTracks(deviceId, uris) }; return }
        val level = if (now.value?.isPlaying == true) fadeOut()
        else (volume.value ?: now.value?.device?.volume ?: 60).also { fading = true }
        needling = true
        try {
            runCatching { spotify.setVolume(0, deviceId) }
            spotify.playTracks(deviceId, listOf(crackle) + uris)
            val soft = (level * 0.25).toInt().coerceAtLeast(4)
            for (v in listOf(soft / 2, soft)) { runCatching { spotify.setVolume(v, deviceId) }; delay(400) }
            delay(1800)
            for (v in listOf(soft / 2, 0)) { runCatching { spotify.setVolume(v, deviceId) }; delay(300) }
            spotify.next(deviceId)
            delay(250)
        } finally {
            needling = false
        }
        fadeIn(level)
    }

    /** Fades out whatever is playing, starts the new music silent, then fades it in. */
    private suspend fun gentleSwitch(deviceId: String, start: suspend () -> Unit) {
        val level = if (now.value?.isPlaying == true) fadeOut()
        else (volume.value ?: now.value?.device?.volume ?: 60).also { fading = true }
        runCatching { spotify.setVolume(0, deviceId) }
        start()
        delay(300)
        fadeIn(level)
    }

    /** Tap the cover: flip to the back of the sleeve when we know the record's sides, otherwise pause. */
    fun tapCover() { flipped.value = !flipped.value }

    /** A song on the back of the sleeve: the playing one pauses or resumes; any other plays from there. */
    fun playSong(sideIndex: Int, song: Song) {
        if (now.value?.item?.uri == song.uri) { control("toggle"); return }
        val side = currentSides.value?.getOrNull(sideIndex) ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pick = pickDevice() ?: run { status.value = "Open Spotify on the laptop first."; return@launch }
                gentleSwitch(pick.id!!) { spotify.playTracks(pick.id!!, side.map { it.uri }, song.uri) }
                currentUris = side.map { it.uri }.toSet()
                currentSide.value = sideIndex
                sideEnded.value = false
                delay(900)
                refreshNow()
            } catch (e: Exception) {
                status.value = message(e)
            }
        }
    }

    fun nudgeVolume(delta: Int) {
        val v = ((volume.value ?: 50) + delta).coerceIn(0, 100)
        volume.value = v
        volumeJob?.cancel()
        volumeJob = viewModelScope.launch(Dispatchers.IO) {
            delay(250)
            try { spotify.setVolume(v) } catch (e: Exception) { status.value = message(e) }
            delay(1500)
        }
    }

    /** The phone's volume buttons turn the laptop's Spotify up and down. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (hasKey.value != true) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> { nudgeVolume(5); true }
            KeyEvent.KEYCODE_VOLUME_DOWN -> { nudgeVolume(-5); true }
            else -> false
        }
    }

    /** Picks up a key file dropped in through the Tool Manager, saves it, then deletes the file. */
    /** Picks up key files dropped in through the Tool Manager (Spotify or Claude), saves them, deletes the files. */
    private suspend fun importKeyFile() {
        val files = runCatching { fileShare.list(KEY_DIR) }.getOrDefault(emptyList())
            .filter { it.isFile && !it.name.startsWith(".") }
        for (f in files) {
            val text = (fileShare.read("$KEY_DIR/${f.name}") { it.readText() } ?: continue).trim()
            val claudeKey = Regex("sk-ant-[A-Za-z0-9_\\-]+").find(text)?.value
            if (claudeKey != null) {
                // Sound descriptions were removed: a Claude key is discarded, never stored or used.
                claude?.close()
                claude = null
                runCatching { fileShare.delete("$KEY_DIR/${f.name}") }
                continue
            }
            val key = runCatching { spotify.json.decodeFromString<KeyFile>(text) }.getOrNull() ?: continue
            dataStore.edit {
                it[CLIENT_ID] = key.clientId.trim()
                it[REFRESH] = key.refreshToken.trim()
            }
            spotify.forgetAccess()
            albums.value = emptyList()
            runCatching { fileShare.delete("$KEY_DIR/${f.name}") }
        }
    }

    // ---- The sound of each record: written once by Claude, kept on the phone. ----

    private var claude: Claude? = null
    private val vibes = HashMap<String, String>()
    private var vibesLoaded = false
    private var describing: Job? = null
    private var failuresInARow = 0
    /** Why descriptions aren't being written, when something went wrong. */
    val vibeNote = MutableStateFlow<String?>(null)
    val writingVibe = MutableStateFlow(false)
    val hasClaudeKey = MutableStateFlow(false)
    val vibeCount = MutableStateFlow(0)

    private fun loadVibes() {
        if (vibesLoaded) return
        vibesLoaded = true
        runCatching {
            fileShare.read(VIBES_FILE) { it.readText() }?.let { text ->
                vibes.putAll(spotify.json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), text))
            }
        }
    }

    private fun saveVibes() {
        runCatching {
            val text = spotify.json.encodeToString(MapSerializer(String.serializer(), String.serializer()), HashMap(vibes))
            fileShare.write(VIBES_FILE) { it.write(text) }
        }
    }

    /** Describes every record that doesn't have a description yet, one at a time, in the background. */
    private fun describeNewRecords(list: List<Album>) {
        if (describing?.isActive == true) return
        describing = viewModelScope.launch(Dispatchers.IO) {
            loadVibes()
            vibeCount.value = list.count { vibes.containsKey(it.id) }
            val key = dataStore.data.first()[CLAUDE_KEY]
            hasClaudeKey.value = key != null
            if (key == null) {
                vibeNote.value = "Descriptions: no Claude key on the phone yet. Upload it in the Tool Manager under Vinyl."
                return@launch
            }
            val c = claude ?: Claude(key).also { claude = it }
            loadVibes()
            for (a in list) {
                if (a.playlistId.isNotEmpty() || vibes.containsKey(a.id)) continue
                try {
                    writingVibe.value = true
                    val songs = runCatching { spotify.albumTracks(a.id).map { it.name } }.getOrDefault(emptyList())
                    val artist = a.artists.firstOrNull()?.name ?: a.artistNames
                    val notes = wiki.about(a.name, artist)
                    val genres = a.artists.firstOrNull()?.id?.takeIf { it.isNotBlank() }?.let { spotify.artistGenres(it) }.orEmpty()
                    // Keep within Claude's per-minute limits: if it says "too many", wait as long as it asks and try again.
                    suspend fun ask(reviews: Boolean): String {
                        var tries = 0
                        while (true) {
                            try {
                                return c.describeSound(a.name, a.artistNames, a.year, songs, genres, notes, readReviews = reviews)
                            } catch (e: ClaudeException) {
                                if (e.status != 429 || ++tries > 6) throw e
                                vibeNote.value = "Descriptions: pausing for Claude's rate limit…"
                                delay(((e.retryAfterSeconds ?: 60L).coerceIn(10L, 300L)) * 1000)
                            }
                        }
                    }
                    // Review searching made descriptions expensive and unreliable, so it stays off.
                    val text = ask(false)
                    if (text.isBlank()) throw ClaudeException(0, "Claude sent back an empty description.")
                    failuresInARow = 0
                    vibes[a.id] = text
                    saveVibes()
                    vibeCount.value = list.count { vibes.containsKey(it.id) }
                    vibeNote.value = null
                    if (selected.value?.id == a.id) { about.value = text; aboutFromWiki.value = false }
                } catch (e: ClaudeException) {
                    failuresInARow++
                    vibeNote.value = when (e.status) {
                        401, 403 -> "Descriptions: the Claude key wasn't accepted."
                        else -> "Descriptions: " + (e.message ?: "Claude said no.")
                    }
                    val fatal = e.status == 401 || e.status == 403 || e.status == 400 || e.status == 402
                    if (fatal || failuresInARow >= 3) {
                        if (!fatal) vibeNote.value = vibeNote.value + " Stopped for now; will try again next time Vinyl opens."
                        writingVibe.value = false
                        return@launch
                    }
                } catch (e: Exception) {
                    failuresInARow++
                    vibeNote.value = "Descriptions: couldn't reach Claude. Will try again next time Vinyl opens."
                    if (failuresInARow >= 3) { writingVibe.value = false; return@launch }
                } finally {
                    writingVibe.value = false
                }
                delay(4_000)
            }
        }
    }

    /** The collection: albums with a song in the playlist named "Vinyl". */
    private suspend fun loadAlbums() {
        loading.value = true
        try {
            val lists = spotify.myPlaylists()
            // If there are several playlists called Vinyl, use the fullest one.
            val crate = lists.filter { norm(it.name) == CRATE }.maxByOrNull { it.items?.total ?: it.tracks?.total ?: 0 }
            val crateCount = lists.count { norm(it.name) == CRATE }
            val asRecords = lists.mapNotNull { p ->
                if (ARTIST_CRATE.matches(norm(p.name))) return@mapNotNull null
                val m = PLAYLIST_RECORD.find(p.name) ?: return@mapNotNull null
                Album(
                    id = "playlist:" + p.id,
                    uri = p.uri,
                    name = m.groupValues[1].trim(),
                    artists = listOf(Artist("playlist")),
                    images = p.images.orEmpty(),
                    playlistId = p.id,
                )
            }
            val artistCrate = lists.firstOrNull { ARTIST_CRATE.matches(norm(it.name)) }
            if (crate == null && asRecords.isEmpty() && artistCrate == null) {
                albums.value = emptyList()
                status.value = "Make a playlist called Vinyl in Spotify and add one song from each album you want here."
                return
            }
            // Newest additions to the Vinyl playlist go at the front of the crate.
            val crateAlbums = crate?.let { spotify.playlistAlbums(it.id).reversed() } ?: emptyList()
            val artistAlbums = ArrayList<Album>()
            var artistNote: String? = null
            artistCrate?.let { ac ->
                val artists = spotify.playlistArtists(ac.id)
                var lastError: Exception? = null
                for (a in artists) {
                    try {
                        // Use the artist's id; if Spotify left it off the song, look the artist up by name.
                        val id = a.id.ifBlank {
                            spotify.searchArtists(a.name).firstOrNull { norm(it.name) == norm(a.name) }?.id.orEmpty()
                        }
                        if (id.isNotBlank()) artistAlbums.addAll(discography(id))
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
                if (artistAlbums.isEmpty()) {
                    artistNote = if (artists.isEmpty()) "Vinyl artists has no songs Vinyl can read yet."
                    else "Found ${artists.size} artists in Vinyl artists but couldn't load their albums" +
                        (lastError?.let { ": " + message(it) } ?: ".")
                }
            }
            // Each record once: the same album (or its deluxe twin) from two places shows up one time.
            val seenIds = HashSet<String>()
            val seenNames = HashSet<String>()
            val found = (crateAlbums + artistAlbums + asRecords).filter { a ->
                val nameKey = norm(a.artistNames) + "|" + norm(a.name).replace(Regex("\\s*[(\\[].*$"), "")
                a.id.isNotEmpty() && seenIds.add(a.id) && (a.playlistId.isNotEmpty() || seenNames.add(nameKey))
            }
            albums.value = found
            lastLoad = System.currentTimeMillis()
            status.value = when {
                artistNote != null -> artistNote
                found.isNotEmpty() -> null
                crate != null && (crate.items?.total ?: crate.tracks?.total ?: 0) > 0 ->
                    "Spotify says Vinyl has ${crate.items?.total ?: crate.tracks?.total} songs but won't let Vinyl read them. " +
                        "Make a new Phone key on the laptop page and upload it again."
                crateCount > 1 -> "You have $crateCount playlists called Vinyl and they're all empty."
                else -> "Your Vinyl playlist is empty."
            }
        } catch (e: Exception) {
            status.value = message(e)
        } finally {
            loading.value = false
        }
    }

    /** All full albums by one artist, newest first. */
    private suspend fun discography(artistId: String): List<Album> {
        val out = ArrayList<Album>()
        var offset = 0
        var limit = 50
        while (offset < 300) {
            val page = try {
                spotify.artistAlbums(artistId, limit, offset)
            } catch (e: SpotifyException) {
                if (e.status == 400 && limit > 10) { limit = 10; continue } else throw e
            }
            out.addAll(page.first)
            if (!page.second || page.first.isEmpty()) break
            offset += limit
        }
        return out.sortedByDescending { it.releaseDate }
    }

    fun open(album: Album) {
        selected.value = album
        sides.value = null
        selectedCover.value = null
        status.value = null
        viewModelScope.launch(Dispatchers.IO) {
            launch { selectedCover.value = loadImage(album.images.maxByOrNull { it.width ?: 0 }?.url) }
            // No paragraphs: just the tags line. (Wikipedia and the old AI text were removed.)
            about.value = null
            aboutFromWiki.value = false
            notes.value = null
            if (album.playlistId.isEmpty()) launch {
                val n = spotify.sleeveNotes(album.id)
                if (selected.value?.id == album.id) notes.value = n
            }
            try {
                val tracks = if (album.playlistId.isNotEmpty()) spotify.playlistTrackUris(album.playlistId)
                else spotify.albumTracks(album.id)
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
        // While a record plays you stay with it; pause first, then you can step away.
        if (bigCover.value) {
            if (now.value?.isPlaying == true) return true
            toShelf()
            return true
        }
        if (selected.value != null) { selected.value = null; status.value = null; return true }
        return shelfBack()
    }

    private suspend fun pickDevice(): Device? {
        val devices = spotify.devices().filter { it.id != null }
        val want = playOn.value
        if (want.isNotEmpty()) {
            devices.firstOrNull { it.name == want }?.let { return it }
            status.value = "$want isn't available right now."
        }
        return if (target.value == "app") {
            devices.firstOrNull { it.type.equals("Computer", true) && it.name != PAGE_DEVICE }
        } else {
            devices.firstOrNull { it.name == PAGE_DEVICE }
        } ?: devices.firstOrNull { it.isActive } ?: devices.firstOrNull()
    }

    fun playSide(index: Int) {
        val album = selected.value ?: return
        val allSides = sides.value ?: return
        val tracks = allSides.getOrNull(index) ?: return
        // Straight to the cover: the record is on the turntable before the music starts.
        currentRecord = album
        currentNotes.value = notes.value
        currentUris = tracks.map { it.uri }.toSet()
        currentSide.value = index
        sideEnded.value = false
        currentSides.value = allSides
        derivedFor = album.id
        flipped.value = false
        selectedCover.value?.let { cover.value = it }
        coverUrl = album.images.maxByOrNull { it.width ?: 0 }?.url
        nowAlbum.value = album.name
        nowArtist.value = album.artistNames
        selected.value = null
        status.value = null
        bigCover.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pick = pickDevice()
                if (pick == null) {
                    bigCover.value = false
                    status.value = if (target.value == "app") "Open Spotify on the laptop first."
                    else "Open the Vinyl page on the laptop first."
                    return@launch
                }
                // One side at a time, like vinyl: it stops at the end and asks to be flipped.
                needleDrop(pick.id!!, tracks.map { it.uri })
                delay(800)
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
                    "toggle" -> gentleToggle()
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
        if (needling) return
        val st = runCatching { spotify.state() }.getOrNull()
        now.value = st
        st?.device?.volume?.let { if (volumeJob?.isActive != true && !fading) volume.value = it }
        val item = st?.item
        val playingAlbum = item?.album
        if (item != null && item.uri !in currentUris && playingAlbum != null &&
            playingAlbum.id.isNotEmpty() && playingAlbum.id != derivedFor
        ) {
            derivedFor = playingAlbum.id
            runCatching { spotify.albumTracks(playingAlbum.id) }.getOrNull()?.let { songs ->
                val half = (songs.size + 1) / 2
                currentSides.value = if (songs.size < 2) listOf(songs) else listOf(songs.take(half), songs.drop(half))
                currentRecord = playingAlbum
                currentUris = songs.map { it.uri }.toSet()
                currentSide.value = if (songs.indexOfFirst { it.uri == item.uri } >= half) 1 else 0
            }
        }
        val rec = currentRecord?.takeIf { item != null && item.uri in currentUris }
        playingId.value = rec?.id
        val sideSongs = currentSides.value?.getOrNull(currentSide.value)
        sideEnded.value = st != null && !st.isPlaying && item != null && rec != null &&
            sideSongs?.lastOrNull()?.uri == item.uri &&
            (st.progressMs ?: 0L).let { p -> p == 0L || p >= item.durationMs - 3000 }
        nowAlbum.value = rec?.name ?: item?.album?.name.orEmpty()
        nowArtist.value = rec?.artistNames ?: item?.artists?.joinToString(", ") { it.name }.orEmpty()
        nowLine.value = when {
            rec != null -> listOf(rec.artistNames, rec.name).filter { it.isNotBlank() }.joinToString(" — ")
            item != null -> listOfNotNull(item.artists.joinToString(", ") { it.name }, item.album?.name).joinToString(" — ")
            else -> ""
        }
        val imgs = (rec?.images?.takeIf { it.isNotEmpty() } ?: item?.album?.images).orEmpty()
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
        wiki.close()
        claude?.close()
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
        val aboutText by viewModel.about.collectAsState()
        val aboutFromWiki by viewModel.aboutFromWiki.collectAsState()
        val notes by viewModel.notes.collectAsState()
        val currentNotes by viewModel.currentNotes.collectAsState()
        val tags by viewModel.tags.collectAsState()
        val vibeNote by viewModel.vibeNote.collectAsState()
        val writingVibe by viewModel.writingVibe.collectAsState()
        val nowLine by viewModel.nowLine.collectAsState()
        val nowAlbum by viewModel.nowAlbum.collectAsState()
        val nowArtist by viewModel.nowArtist.collectAsState()
        val volume by viewModel.volume.collectAsState()
        val flipped by viewModel.flipped.collectAsState()
        val sideEnded by viewModel.sideEnded.collectAsState()
        val currentSideIdx by viewModel.currentSide.collectAsState()
        val currentSides by viewModel.currentSides.collectAsState()

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background)
                    .padding(top = 24.dp)
            ) {
                if (hasKey == false) {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                        LightText("Needs a Spotify key.", LightTextVariant.Copy)
                        LightText(
                            "On the laptop, open the Vinyl page and choose Phone key. " +
                                "Then open Settings, Developer, Tool Manager on this phone and upload " +
                                "the file to Vinyl, Spotify key. Come back here after.",
                            LightTextVariant.Detail,
                            lighten = true,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                    return@Column
                }

                val track = now?.item
                val art = cover

                // Playing: only the cover and one small line. Tap the cover to pause; back for the shelf.
                val back = currentSides
                val playing = now?.isPlaying == true

                // The back of the sleeve.
                if (bigCover && flipped && (track != null || back != null)) {
                    // Album and band across the top. The back arrow only appears once the record is paused.
                    // The name stays put; an up arrow appears beside it once the record is paused.
                    Row(
                        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).lightClickable { viewModel.tapCover() }) {
                            LightText(nowAlbum, LightTextVariant.Subheading, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            LightText(nowArtist, LightTextVariant.Copy, lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                            if (!playing) {
                                LightIcon(
                                    icon = LightIcons.UP,
                                    modifier = Modifier.lightClickable { viewModel.toShelf() }.padding(10.dp),
                                )
                            }
                        }
                    }
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(bottom = 96.dp)) {
                            if (back == null) item { LightText("…", LightTextVariant.Copy, lighten = true, modifier = Modifier.padding(top = 12.dp)) }
                            back?.forEachIndexed { si, songs ->
                                item {
                                    // Paused: tap a side to put it on from the top.
                                    LightText(
                                        "Side ${'A' + si}  ${minutes(songs.sumOf { it.durationMs })}",
                                        LightTextVariant.Subheading,
                                        underline = !playing,
                                        modifier = Modifier
                                            .padding(top = if (si == 0) 8.dp else 24.dp, bottom = 6.dp)
                                            .then(if (!playing) Modifier.lightClickable { viewModel.playWholeSide(si) } else Modifier),
                                    )
                                }
                                items(songs, key = { "$si/${it.uri}" }) { song ->
                                    val isNow = song.uri == track?.uri
                                    LightText(
                                        song.name,
                                        LightTextVariant.Copy,
                                        lighten = !isNow,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .alpha(if (isNow) 1f else 0.45f)
                                            .lightClickable { viewModel.playSong(si, song) }
                                            .padding(vertical = 10.dp),
                                    )
                                }
                            }
                            currentNotes?.let { n ->
                                item { LightText(n, LightTextVariant.Fine, lighten = true, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp)) }
                            }
                        }
                        Row(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LightText("−", LightTextVariant.Title, modifier = Modifier.lightClickable { viewModel.nudgeVolume(-5) }.padding(end = 26.dp, top = 4.dp, bottom = 4.dp))
                            LightText(volume?.toString() ?: "–", LightTextVariant.Subheading, lighten = true)
                            LightText("+", LightTextVariant.Title, modifier = Modifier.lightClickable { viewModel.nudgeVolume(5) }.padding(start = 26.dp, top = 4.dp, bottom = 4.dp))
                        }
                    }
                    return@Column
                }

                if (bigCover && (track != null || art != null)) {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val paused = now?.isPlaying != true
                        if (art != null) {
                            CoverArt(
                                art,
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .alpha(if (paused) 0.45f else 1f)
                                    .lightClickable { viewModel.tapCover() },
                            )
                        }
                        val sideCount = currentSides?.size ?: 0
                        if (sideEnded && sideCount > 1) {
                            LightText(
                                "flip to side ${'A' + ((currentSideIdx + 1) % sideCount)}",
                                LightTextVariant.Copy,
                                underline = true,
                                modifier = Modifier
                                    .padding(top = 16.dp)
                                    .lightClickable { viewModel.flipRecord() }
                                    .padding(6.dp),
                            )
                        }
                    }
                    return@Column
                }

                // A record pulled out: a few words about it, then choose a side.
                val sel = selected
                if (sel != null) {
                    LightTopBar(
                        leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { viewModel.closeRecord() }),
                    )
                    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                        Row(verticalAlignment = Alignment.Top) {
                            Box(Modifier.size(150.dp).background(Color(0xFF1A1A1A))) {
                                selectedCover?.let { CoverArt(it, Modifier.fillMaxSize()) }
                            }
                            Column(Modifier.padding(start = 16.dp)) {
                                LightText(sel.name, LightTextVariant.Subheading, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                LightText(sel.artistNames, LightTextVariant.Copy, lighten = true, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                (notes ?: sel.year.takeIf { it.isNotBlank() })?.let { LightText(it, LightTextVariant.Detail, lighten = true) }
                                sides?.takeIf { it.size > 1 }?.let { sd ->
                                    LightText(
                                        sd.mapIndexed { i, songs -> "${'A' + i} " + minutes(songs.sumOf { it.durationMs }) }.joinToString("  "),
                                        LightTextVariant.Detail,
                                        lighten = true,
                                    )
                                }
                            }
                        }
                        Column(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(top = 16.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            tags[Tags.key(sel.artists.firstOrNull()?.name ?: sel.artistNames, sel.name)]?.let { t ->
                                listOf("Vocals" to t.vocals, "Energy" to t.energy, "Sound" to t.sound,
                                    "Instruments" to t.instruments, "Genre" to t.genre)
                                    .filter { it.second.isNotBlank() }
                                    .forEach { (label, value) ->
                                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                            LightText(label, LightTextVariant.Detail, lighten = true, modifier = Modifier.width(118.dp))
                                            LightText(value.replaceFirstChar { it.uppercase() }, LightTextVariant.Detail, modifier = Modifier.weight(1f))
                                        }
                                    }
                            }
                            aboutText?.let { text ->
                                LightText(text, LightTextVariant.Paragraph, lighten = true)
                                if (aboutFromWiki) LightText("from Wikipedia", LightTextVariant.Fine, lighten = true, modifier = Modifier.padding(top = 8.dp))
                            }
                            status?.let { LightText(it, LightTextVariant.Detail, lighten = true, modifier = Modifier.padding(top = 8.dp)) }
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                            val sd = sides
                            if (sd == null) {
                                LightText("…", LightTextVariant.Copy, lighten = true)
                            } else {
                                sd.forEachIndexed { i, _ ->
                                    LightText(
                                        "side ${'A' + i}",
                                        LightTextVariant.Subheading,
                                        underline = true,
                                        align = TextAlign.Center,
                                        modifier = Modifier
                                            .weight(1f)
                                            .lightClickable { viewModel.playSide(i) }
                                            .padding(vertical = 12.dp),
                                    )
                                }
                            }
                        }
                    }
                    return@Column
                }

                // The shelf: covers only. Hold anywhere for 5 seconds to switch between covers and names.
                val mode by viewModel.shelfMode.collectAsState()
                val covers by viewModel.covers.collectAsState()
                val playingId by viewModel.playingId.collectAsState()
                val holdToSwitch = Modifier.pointerInput(mode) {
                    awaitEachGesture {
                        // Only a finger held still for the whole 7 seconds counts; scrolling or lifting never does.
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var interrupted = false
                        val ended = withTimeoutOrNull(5000L) {
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val ch = ev.changes.firstOrNull { it.id == down.id }
                                if (ch == null || !ch.pressed ||
                                    (ch.position - down.position).getDistance() > viewConfiguration.touchSlop
                                ) { interrupted = true; break }
                            }
                            true
                        }
                        if (ended == null && !interrupted) viewModel.setShelfMode("menu")
                    }
                }
                status?.let {
                    LightText(it, LightTextVariant.Detail, lighten = true, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
                }
                if (albums.isEmpty()) {
                    if (loading) SleeveLoading()
                    return@Column
                }

                val artist by viewModel.listArtist.collectAsState()
                val genre by viewModel.listGenre.collectAsState()
                val tagOf = { a: Album -> tags[Tags.key(a.artists.firstOrNull()?.name ?: a.artistNames, a.name)] }

                // A back arrow on every shelf view except the covers themselves.
                if (mode != "grid") {
                    LightTopBar(leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { viewModel.shelfBack() }))
                }

                @Composable
                fun CoverGrid(list: List<Album>) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize().then(holdToSwitch),
                    ) {
                        gridItems(list, key = { it.uri }) { a ->
                            LaunchedEffect(a.id) { viewModel.needCover(a) }
                            val onTurntable = a.id == playingId
                            ShelfCover(
                                a,
                                covers[a.id],
                                Modifier.fillMaxWidth().then(
                                    if (onTurntable) Modifier.border(3.dp, LightThemeTokens.colors.content) else Modifier
                                ),
                            ) { if (onTurntable) viewModel.showNow() else viewModel.open(a) }
                        }
                    }
                }

                @Composable
                fun Choice(label: String, onClick: () -> Unit) {
                    LightText(
                        label,
                        LightTextVariant.Copy,
                        modifier = Modifier.fillMaxWidth().lightClickable(onClick = onClick).padding(vertical = 12.dp),
                    )
                }

                when (mode) {
                    "grid" -> if (albums.isEmpty()) CoverGrid(albums) else {
                        // The shelf never ends: the records repeat, and each visit starts somewhere new.
                        val n = albums.size
                        val loops = 2000
                        val start = remember(n) {
                            if (viewModel.shelfIndex < 0) {
                                (loops / 2) * n + (0 until n).random() / 2 * 2
                            } else viewModel.shelfIndex
                        }
                        val state = rememberLazyGridState(initialFirstVisibleItemIndex = start)
                        DisposableEffect(state) { onDispose { viewModel.shelfIndex = state.firstVisibleItemIndex } }
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            state = state,
                            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize().then(holdToSwitch),
                        ) {
                            items(n * loops) { i ->
                                val a = albums[i % n]
                                LaunchedEffect(a.id) { viewModel.needCover(a) }
                                val onTurntable = a.id == playingId
                                ShelfCover(
                                    a,
                                    covers[a.id],
                                    Modifier.fillMaxWidth().then(
                                        if (onTurntable) Modifier.border(3.dp, LightThemeTokens.colors.content) else Modifier
                                    ),
                                ) { if (onTurntable) viewModel.showNow() else viewModel.open(a) }
                            }
                        }
                    }

                    // Held for 7 seconds: choose how to browse.
                    "menu" -> Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                        Choice("covers") { viewModel.setShelfMode("grid") }
                        Choice("artists") { viewModel.setShelfMode("artists") }
                        Choice("genres") { viewModel.setShelfMode("genres") }
                        val devs by viewModel.devices.collectAsState()
                        val playOn by viewModel.playOn.collectAsState()
                        LightText("plays on", LightTextVariant.Detail, lighten = true, modifier = Modifier.padding(top = 24.dp))
                        LightText(
                            "laptop, Spotify app" + if (playOn.isEmpty()) " ·" else "",
                            LightTextVariant.Copy,
                            lighten = playOn.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().lightClickable { viewModel.choosePlayOn("") }.padding(vertical = 10.dp),
                        )
                        if (devs == null) LightText("…", LightTextVariant.Copy, lighten = true)
                        devs.orEmpty().forEach { d ->
                            LightText(
                                d.name + if (d.name == playOn) " ·" else "",
                                LightTextVariant.Copy,
                                lighten = d.name != playOn,
                                modifier = Modifier.fillMaxWidth().lightClickable { viewModel.choosePlayOn(d.name) }.padding(vertical = 10.dp),
                            )
                        }
                    }

                    "genres" -> {
                        val chosen = genre
                        val byGenre = albums.filter { it.playlistId.isEmpty() }
                            .groupBy { tagOf(it)?.genre?.takeIf { g -> g.isNotBlank() } ?: "not tagged yet" }
                        if (chosen == null) {
                            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                                val names = byGenre.keys.sortedWith(compareBy({ it == "not tagged yet" }, { it }))
                                items(names, key = { "genre/$it" }) { g ->
                                    Choice("$g  ${byGenre[g]?.size ?: 0}") { viewModel.showGenre(g) }
                                }
                            }
                        } else {
                            CoverGrid(byGenre[chosen].orEmpty())
                        }
                    }

                    else -> {
                        val byArtist = albums.groupBy { shelfArtist(it) }
                        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                            val chosen = artist
                            if (chosen == null) {
                                // Artists, A to Z ("The" ignored).
                                val names = byArtist.keys.sortedBy { norm(it).removePrefix("the ") }
                                items(names, key = { "artist/$it" }) { name -> Choice(name) { viewModel.showArtist(name) } }
                            } else {
                                item {
                                    LightText(chosen, LightTextVariant.Subheading, modifier = Modifier.padding(bottom = 8.dp))
                                }
                                items(byArtist[chosen].orEmpty(), key = { it.uri }) { album ->
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .lightClickable { if (album.id == playingId) viewModel.showNow() else viewModel.open(album) }
                                            .padding(vertical = 10.dp)
                                    ) {
                                        LightText(album.name, LightTextVariant.Copy, lighten = album.id != playingId && playingId != null)
                                        if (album.year.isNotBlank()) LightText(album.year, LightTextVariant.Detail, lighten = true)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A side's running time, like "21M". */
private fun minutes(ms: Long): String = "${(ms + 30_000) / 60_000}M"

/** Who a record is filed under in the list: its main artist, or "Playlists". */
private fun shelfArtist(a: Album): String =
    if (a.playlistId.isNotEmpty()) "Playlists" else a.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() } ?: a.artistNames

/** A record on the shelf: its cover, or its name while the cover loads. */
@Composable
private fun ShelfCover(album: Album, image: ImageBitmap?, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .aspectRatio(1f)
            .background(androidx.compose.ui.graphics.Color(0xFF1A1A1A))
            .lightClickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) CoverArt(image, Modifier.fillMaxSize())
    }
}

/** Album covers in full color: the Light Phone III's panel can show it, as its camera and photos do. */
@Composable
private fun CoverArt(image: ImageBitmap, modifier: Modifier) {
    Image(
        bitmap = image,
        contentDescription = "Album cover",
        contentScale = ContentScale.Crop,
        modifier = modifier,
    )
}


/** Loading: a record in its sleeve, in thin lines, centred on the screen. */
@Composable
private fun SleeveLoading() {
    val ink = LightThemeTokens.colors.content.copy(alpha = 0.5f)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(96.dp)) {
            val w = 1.5.dp.toPx()
            val u = size.minDimension / 100f
            drawRect(ink, topLeft = Offset(8 * u, 8 * u), size = Size(84 * u, 84 * u), style = Stroke(w))
            drawCircle(ink, radius = 34 * u, style = Stroke(w))
            drawCircle(ink, radius = 9 * u, style = Stroke(w))
        }
    }
}
