package com.santi.mimusica

import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerControlView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : AppCompatActivity() {
    private var showingLists = false
    private var openList: Playlist? = null
    private var future: ListenableFuture<MediaController>? = null
    private var player: MediaController? = null

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = showNowPlaying()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Store.load(this)

        findViewById<Button>(R.id.btnSongs).setOnClickListener { go(lists = false) }
        findViewById<Button>(R.id.btnLists).setOnClickListener { go(lists = true) }
        findViewById<Button>(R.id.btnAdd).setOnClickListener { add() }

        findViewById<View>(R.id.miniPlayer).setOnClickListener { showPlayer(true) }
        findViewById<View>(R.id.btnClose).setOnClickListener { showPlayer(false) }
        findViewById<View>(R.id.btnPlay).setOnClickListener {
            player?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        showPlayer(savedInstanceState?.getBoolean("playerOpen") == true)

        val list = findViewById<ListView>(R.id.list)
        list.setOnItemClickListener { _, _, position, _ ->
            if (showingLists && openList == null) {
                openList = Store.playlists[position]
                refresh()
            } else {
                play(visibleSongs(), position)
            }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            if (showingLists && openList == null) listMenu(Store.playlists[position])
            else songMenu(visibleSongs()[position], position)
            true
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (playerOpen()) {
                    showPlayer(false)
                } else if (openList != null) {
                    openList = null
                    refresh()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("playerOpen", playerOpen())
    }

    private fun playerOpen() = findViewById<View>(R.id.fullPlayer).visibility == View.VISIBLE

    private fun showPlayer(open: Boolean) {
        findViewById<View>(R.id.fullPlayer).visibility = if (open) View.VISIBLE else View.GONE
        findViewById<View>(R.id.library).visibility = if (open) View.GONE else View.VISIBLE
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onStart() {
        super.onStart()
        Downloader.listener = { refresh() }
        refresh()
        val token = SessionToken(this, ComponentName(this, PlayerService::class.java))
        val pending = MediaController.Builder(this, token).buildAsync()
        future = pending
        pending.addListener({
            if (!pending.isCancelled) {
                player = pending.get().also { it.addListener(playerListener) }
                findViewById<PlayerControlView>(R.id.controls).player = player
                showNowPlaying()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        Downloader.listener = null
        findViewById<PlayerControlView>(R.id.controls).player = null
        player?.removeListener(playerListener)
        player = null
        future?.let { MediaController.releaseFuture(it) }
        super.onStop()
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let { startDownload(it) }
    }

    private fun startDownload(text: String) {
        val url = Regex("""https?://\S+""").find(text)?.value
        val host = url?.let { Uri.parse(it).host } ?: ""
        val isYouTube = host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
        if (url != null && isYouTube) Downloader.download(this, url)
        else Toast.makeText(this, "Ese no es un link de YouTube", Toast.LENGTH_LONG).show()
    }

    private fun go(lists: Boolean) {
        showingLists = lists
        openList = null
        refresh()
    }

    private fun visibleSongs(): List<Song> = openList?.let { Store.songsOf(it) } ?: Store.songs.toList()

    private fun refresh() {
        val isListIndex = showingLists && openList == null
        findViewById<TextView>(R.id.title).text =
            openList?.name ?: if (showingLists) "Mis playlists" else "Mis canciones"
        findViewById<Button>(R.id.btnAdd).text = when {
            isListIndex -> "Nueva playlist"
            openList != null -> "Agregar canciones"
            else -> "Descargar desde YouTube"
        }
        val status = findViewById<TextView>(R.id.status)
        status.text = Downloader.status
        status.visibility = if (Downloader.status == null) View.GONE else View.VISIBLE

        val rows = if (isListIndex) {
            Store.playlists.map { it.name to "${Store.songsOf(it).size} canciones" }
        } else {
            visibleSongs().map { it.title to it.artist }
        }
        val list = findViewById<ListView>(R.id.list)
        val state = list.onSaveInstanceState()
        list.adapter = object : ArrayAdapter<Pair<String, String>>(
            this, android.R.layout.simple_list_item_2, android.R.id.text1, rows
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                view.findViewById<TextView>(android.R.id.text1).text = rows[position].first
                view.findViewById<TextView>(android.R.id.text2).text = rows[position].second
                return view
            }
        }
        state?.let { list.onRestoreInstanceState(it) }
    }

    private fun play(songs: List<Song>, start: Int) {
        val controller = player ?: return
        val items = songs.map {
            val uri = Uri.fromFile(Store.fileOf(it))
            MediaItem.Builder()
                .setMediaId(it.id)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                .setMediaMetadata(metadataOf(it))
                .build()
        }
        controller.setMediaItems(items, start, 0)
        controller.prepare()
        controller.play()
        showPlayer(true)
    }

    private fun metadataOf(song: Song): MediaMetadata {
        val builder = MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist)
        val cover = Store.coverOf(song)
        if (cover.exists()) builder.setArtworkUri(Uri.fromFile(cover))
        return builder.build()
    }

    private fun showNowPlaying() {
        val current = player?.currentMediaItem
        val metadata = player?.mediaMetadata
        findViewById<View>(R.id.miniPlayer).visibility = if (current == null) View.GONE else View.VISIBLE
        if (current == null) showPlayer(false)

        val title = metadata?.title ?: ""
        val artist = metadata?.artist ?: ""
        findViewById<TextView>(R.id.miniTitle).text = title
        findViewById<TextView>(R.id.miniArtist).text = artist
        findViewById<TextView>(R.id.fullTitle).text = title
        findViewById<TextView>(R.id.fullArtist).text = artist
        findViewById<ImageButton>(R.id.btnPlay).setImageResource(
            if (player?.isPlaying == true) android.R.drawable.ic_media_pause
            else android.R.drawable.ic_media_play
        )
        showCover(current?.mediaId)
    }

    private fun showCover(songId: String?) {
        val full = findViewById<ImageView>(R.id.fullCover)
        if (full.tag == songId && songId != null) return
        full.tag = songId
        val bitmap = Store.songs.find { it.id == songId }
            ?.let { BitmapFactory.decodeFile(Store.coverOf(it).absolutePath) }
        listOf(full, findViewById<ImageView>(R.id.miniCover)).forEach {
            if (bitmap != null) it.setImageBitmap(bitmap) else it.setImageResource(R.drawable.icono)
        }
    }

    private fun add() {
        val current = openList
        when {
            current != null -> pickSongs(current)
            showingLists -> askText("Nueva playlist", "") { Store.newPlaylist(it); refresh() }
            else -> askText("Pegá el link de YouTube", "") { startDownload(it) }
        }
    }

    private fun askText(title: String, initial: String, done: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setSingleLine()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Aceptar") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) done(text)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirm(title: String, done: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setPositiveButton("Borrar") { _, _ -> done() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun pickSongs(playlist: Playlist) {
        val available = Store.songs.filter { it.id !in playlist.songIds }
        if (available.isEmpty()) {
            Toast.makeText(this, "No hay canciones para agregar", Toast.LENGTH_SHORT).show()
            return
        }
        val checked = BooleanArray(available.size)
        MaterialAlertDialogBuilder(this)
            .setTitle("Agregar a ${playlist.name}")
            .setMultiChoiceItems(available.map { it.title }.toTypedArray(), checked) { _, i, on ->
                checked[i] = on
            }
            .setPositiveButton("Agregar") { _, _ ->
                available.filterIndexed { i, _ -> checked[i] }.forEach { playlist.songIds += it.id }
                Store.save()
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun listMenu(playlist: Playlist) {
        MaterialAlertDialogBuilder(this)
            .setTitle(playlist.name)
            .setItems(arrayOf("Cambiar nombre", "Borrar playlist")) { _, which ->
                if (which == 0) {
                    askText("Cambiar nombre", playlist.name) {
                        playlist.name = it
                        Store.save()
                        refresh()
                    }
                } else {
                    confirm("¿Borrar ${playlist.name}?") {
                        Store.playlists.remove(playlist)
                        Store.save()
                        refresh()
                    }
                }
            }
            .show()
    }

    private fun songMenu(song: Song, position: Int) {
        val current = openList
        val options = if (current != null) arrayOf("Subir", "Bajar", "Quitar de la playlist")
        else arrayOf("Agregar a playlist", "Cambiar nombre de la canción", "Cambiar artista", "Borrar canción")
        MaterialAlertDialogBuilder(this)
            .setTitle(song.title)
            .setItems(options) { _, which ->
                if (current != null) {
                    val ids = current.songIds
                    val index = ids.indexOf(song.id)
                    when (which) {
                        0 -> if (position > 0) ids.add(index - 1, ids.removeAt(index))
                        1 -> if (index < ids.lastIndex) ids.add(index + 1, ids.removeAt(index))
                        2 -> ids.removeAt(index)
                    }
                    Store.save()
                    refresh()
                } else {
                    when (which) {
                        0 -> addToPlaylist(song)
                        1 -> askText("Cambiar nombre", song.title) {
                            song.title = it
                            Store.save()
                            refresh()
                        }
                        2 -> askText("Cambiar artista", song.artist) {
                            song.artist = it
                            Store.save()
                            refresh()
                        }
                        3 -> confirm("¿Borrar ${song.title}?") {
                            Store.deleteSong(song)
                            refresh()
                        }
                    }
                }
            }
            .show()
    }

    private fun addToPlaylist(song: Song) {
        val names = Store.playlists.map { it.name } + "Nueva playlist…"
        MaterialAlertDialogBuilder(this)
            .setTitle("Agregar a playlist")
            .setItems(names.toTypedArray()) { _, which ->
                fun addTo(playlist: Playlist) {
                    if (song.id !in playlist.songIds) playlist.songIds += song.id
                    Store.save()
                    refresh()
                }
                if (which < Store.playlists.size) addTo(Store.playlists[which])
                else askText("Nueva playlist", "") { addTo(Store.newPlaylist(it)) }
            }
            .show()
    }
}
