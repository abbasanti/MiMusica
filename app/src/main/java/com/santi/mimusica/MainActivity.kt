package com.santi.mimusica

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.SeekBar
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.common.util.concurrent.ListenableFuture

private data class Row(val name: String, val detail: String, val song: Song?)

class MainActivity : AppCompatActivity() {
    companion object {
        const val OPEN_PLAYER = "openPlayer"
    }

    private var tab = R.id.tabHome
    private val tabs = listOf(R.id.tabHome, R.id.tabLists, R.id.tabDownload, R.id.tabSettings)
    private val covers = LruCache<String, Bitmap>(60)
    private var openList: Playlist? = null
    private var future: ListenableFuture<MediaController>? = null
    private var player: MediaController? = null

    private var dragging = false

    private val ticker = object : Runnable {
        override fun run() {
            updateProgress()
            findViewById<View>(R.id.seek).postDelayed(this, 500)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = showNowPlaying()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Store.load(this)

        tabs.forEach { id -> findViewById<View>(id).setOnClickListener { go(id) } }
        tab = savedInstanceState?.getInt("tab", R.id.tabHome) ?: R.id.tabHome
        listOf(R.id.miniCover, R.id.fullCover).forEach { findViewById<ImageView>(it).clipToOutline = true }

        val link = findViewById<EditText>(R.id.link)
        findViewById<Button>(R.id.btnDownload).setOnClickListener {
            if (startDownload(link.text.toString())) link.text.clear()
        }
        findViewById<Button>(R.id.btnPaste).setOnClickListener {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)
            if (text.isNullOrBlank()) {
                Toast.makeText(this, "No hay ningún link copiado", Toast.LENGTH_SHORT).show()
            } else {
                link.setText(text)
            }
        }
        findViewById<Button>(R.id.btnUpdate).setOnClickListener { Downloader.updateNow(this) }
        findViewById<Button>(R.id.btnIpod).setOnClickListener {
            startActivity(Intent(this, EnviarActivity::class.java))
        }
        findViewById<Button>(R.id.btnAdd).setOnClickListener { add() }

        findViewById<View>(R.id.miniPlayer).setOnClickListener { showPlayer(true) }
        findViewById<View>(R.id.btnClose).setOnClickListener { showPlayer(false) }
        findViewById<View>(R.id.btnPlay).setOnClickListener {
            player?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        showPlayer(savedInstanceState?.getBoolean("playerOpen") == true)
        setUpControls()

        val list = findViewById<ListView>(R.id.list)
        list.setOnItemClickListener { _, _, position, _ ->
            if (tab == R.id.tabLists && openList == null) {
                openList = Store.playlists[position]
                refresh()
            } else {
                play(visibleSongs(), position)
            }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            if (tab == R.id.tabLists && openList == null) listMenu(Store.playlists[position])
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
                } else if (tab != R.id.tabHome) {
                    go(R.id.tabHome)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("playerOpen", playerOpen())
        outState.putInt("tab", tab)
    }

    private fun playerOpen() = findViewById<View>(R.id.fullPlayer).visibility == View.VISIBLE

    private fun showPlayer(open: Boolean) {
        findViewById<View>(R.id.fullPlayer).visibility = if (open) View.VISIBLE else View.GONE
        findViewById<View>(R.id.library).visibility = if (open) View.GONE else View.VISIBLE
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        Downloader.listener = { refresh() }
        refresh()
        findViewById<View>(R.id.seek).post(ticker)
        val token = SessionToken(this, ComponentName(this, PlayerService::class.java))
        val pending = MediaController.Builder(this, token).buildAsync()
        future = pending
        pending.addListener({
            if (!pending.isCancelled) {
                player = pending.get().also { it.addListener(playerListener) }
                showNowPlaying()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        Downloader.listener = null
        findViewById<View>(R.id.seek).removeCallbacks(ticker)
        player?.removeListener(playerListener)
        player = null
        future?.let { MediaController.releaseFuture(it) }
        super.onStop()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(OPEN_PLAYER, false) == true) showPlayer(true)
        if (intent?.action != Intent.ACTION_SEND) return
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
            go(R.id.tabDownload)
            startDownload(it)
        }
    }

    private fun startDownload(text: String): Boolean {
        val url = Regex("""https?://\S+""").find(text)?.value
        val host = url?.let { Uri.parse(it).host } ?: ""
        val isYouTube = host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
        if (url != null && isYouTube) {
            Downloader.download(this, url)
            return true
        }
        Toast.makeText(this, "Ese no es un link de YouTube", Toast.LENGTH_LONG).show()
        return false
    }

    private fun go(id: Int) {
        tab = id
        openList = null
        refresh()
    }

    private fun visibleSongs(): List<Song> = openList?.let { Store.songsOf(it) } ?: Store.songs.toList()

    private fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun refresh() {
        tabs.forEach { findViewById<View>(it).isSelected = it == tab }
        val isListIndex = tab == R.id.tabLists && openList == null
        val showsList = tab == R.id.tabHome || tab == R.id.tabLists

        val title = findViewById<TextView>(R.id.title)
        title.text = when (tab) {
            R.id.tabLists -> openList?.name ?: "Playlists"
            R.id.tabDownload -> "Descargar"
            R.id.tabSettings -> "Configuración"
            else -> ""
        }
        show(R.id.title, tab != R.id.tabHome)
        findViewById<TextView>(R.id.status).text = Downloader.status
        show(R.id.status, Downloader.status != null)
        show(R.id.list, showsList)
        show(R.id.downloadPane, tab == R.id.tabDownload)
        show(R.id.settingsPane, tab == R.id.tabSettings)
        show(R.id.btnAdd, tab == R.id.tabLists)
        findViewById<Button>(R.id.btnAdd).text = if (isListIndex) "Nueva playlist" else "Agregar canciones"

        val songs = visibleSongs()
        val empty = findViewById<TextView>(R.id.empty)
        empty.text = when {
            isListIndex -> "Todavía no tenés playlists. Creá la primera."
            openList != null -> "Esta playlist está vacía. Agregá canciones."
            else -> "Todavía no tenés canciones. Tocá la flecha de abajo para descargar una."
        }
        show(R.id.empty, showsList && if (isListIndex) Store.playlists.isEmpty() else songs.isEmpty())

        if (tab == R.id.tabSettings) showSettings()
        if (!showsList) return

        val rows = if (isListIndex) {
            Store.playlists.map { list ->
                val inside = Store.songsOf(list)
                val count = if (inside.size == 1) "1 canción" else "${inside.size} canciones"
                Row(list.name, count, inside.firstOrNull())
            }
        } else {
            songs.map { Row(it.title, it.artist, it) }
        }
        val list = findViewById<ListView>(R.id.list)
        val state = list.onSaveInstanceState()
        list.adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: layoutInflater.inflate(R.layout.item, parent, false)
                val row = rows[position]
                view.findViewById<TextView>(R.id.name).text = row.name
                view.findViewById<TextView>(R.id.detail).text = row.detail
                val image = view.findViewById<ImageView>(R.id.cover)
                image.clipToOutline = true
                setCover(image, row.song)
                return view
            }
        }
        state?.let { list.onRestoreInstanceState(it) }
    }

    private fun setCover(image: ImageView, song: Song?) {
        val bitmap = song?.let { coverBitmap(it) }
        if (bitmap != null) {
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            image.setImageBitmap(bitmap)
        } else {
            image.scaleType = ImageView.ScaleType.CENTER_INSIDE
            image.setImageResource(R.drawable.ic_musica)
        }
    }

    /** Miniatura reducida y en memoria, para que la lista no se trabe. */
    private fun coverBitmap(song: Song): Bitmap? {
        val file = Store.coverOf(song)
        if (!file.exists()) return null
        val key = "${song.id}:${file.lastModified()}"
        covers.get(key)?.let { return it }
        val options = BitmapFactory.Options().apply { inSampleSize = 4 }
        return BitmapFactory.decodeFile(file.absolutePath, options)?.also { covers.put(key, it) }
    }

    private fun showSettings() {
        val bytes = Store.songs.sumOf { Store.fileOf(it).length() + Store.coverOf(it).length() }
        findViewById<TextView>(R.id.storage).text =
            "Canciones guardadas: ${Store.songs.size}\nEspacio usado: ${Formatter.formatFileSize(this, bytes)}"
        findViewById<TextView>(R.id.version).text =
            "Versión ${packageManager.getPackageInfo(packageName, 0).versionName}"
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
        val icon = if (player?.isPlaying == true) R.drawable.ic_pausa else R.drawable.ic_play
        findViewById<ImageButton>(R.id.btnPlay).setImageResource(icon)
        findViewById<ImageButton>(R.id.btnBigPlay).setImageResource(icon)
        showModes()
        updateProgress()
        showCover(current?.mediaId)
    }

    private fun setUpControls() {
        findViewById<View>(R.id.btnBigPlay).setOnClickListener {
            player?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        findViewById<View>(R.id.btnPrev).setOnClickListener { player?.seekToPrevious() }
        findViewById<View>(R.id.btnNext).setOnClickListener { player?.seekToNext() }
        findViewById<View>(R.id.btnShuffle).setOnClickListener {
            player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        }
        findViewById<View>(R.id.btnRepeat).setOnClickListener {
            player?.let {
                it.repeatMode = when (it.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
        }
        findViewById<SeekBar>(R.id.seek).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) findViewById<TextView>(R.id.elapsed).text = time(progress.toLong())
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                player?.seekTo(bar.progress.toLong())
            }
        })
    }

    private fun updateProgress() {
        val controller = player ?: return
        val total = controller.duration.coerceAtLeast(0)
        val position = controller.currentPosition.coerceIn(0, total)
        val seek = findViewById<SeekBar>(R.id.seek)
        seek.max = total.toInt()
        findViewById<TextView>(R.id.duration).text = time(total)
        if (!dragging) {
            seek.progress = position.toInt()
            findViewById<TextView>(R.id.elapsed).text = time(position)
        }
    }

    private fun time(millis: Long): String {
        val seconds = millis / 1000
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    private fun showModes() {
        val controller = player ?: return
        findViewById<View>(R.id.btnShuffle).alpha = if (controller.shuffleModeEnabled) 1f else 0.4f
        val repeat = findViewById<ImageButton>(R.id.btnRepeat)
        repeat.alpha = if (controller.repeatMode == Player.REPEAT_MODE_OFF) 0.4f else 1f
        repeat.setImageResource(
            if (controller.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repetir_una
            else R.drawable.ic_repetir
        )
    }

    private fun showCover(songId: String?) {
        val full = findViewById<ImageView>(R.id.fullCover)
        if (full.tag == songId && songId != null) return
        full.tag = songId
        val bitmap = Store.songs.find { it.id == songId }
            ?.let { BitmapFactory.decodeFile(Store.coverOf(it).absolutePath) }
        val margin = if (bitmap == null) (64 * resources.displayMetrics.density).toInt() else 0
        full.setPadding(margin, margin, margin, margin)
        full.scaleType = if (bitmap == null) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        listOf(full, findViewById<ImageView>(R.id.miniCover)).forEach {
            if (bitmap != null) it.setImageBitmap(bitmap) else it.setImageResource(R.drawable.ic_musica)
        }
    }

    private fun add() {
        val current = openList
        if (current != null) pickSongs(current)
        else askText("Nueva playlist", "") { Store.newPlaylist(it); refresh() }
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
            .setItems(arrayOf("Cambiar nombre", "Enviar a iPod u otro dispositivo", "Borrar playlist")) { _, which ->
                when (which) {
                    0 -> askText("Cambiar nombre", playlist.name) {
                        playlist.name = it
                        Store.save()
                        refresh()
                    }
                    1 -> sendPlaylist(playlist)
                    else -> confirm("¿Borrar ${playlist.name}?") {
                        Store.playlists.remove(playlist)
                        Store.save()
                        refresh()
                    }
                }
            }
            .show()
    }

    /** Deja la playlist (con sus canciones) lista para que otro dispositivo la traiga. */
    private fun sendPlaylist(playlist: Playlist) {
        Outbox.playlistIds += playlist.id
        Outbox.songIds.addAll(playlist.songIds)
        openSend("Playlist «${playlist.name}» lista para enviar")
    }

    private fun sendSong(song: Song) {
        Outbox.songIds += song.id
        openSend("«${song.title}» lista para enviar")
    }

    private fun openSend(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, EnviarActivity::class.java))
    }

    private fun songMenu(song: Song, position: Int) {
        val current = openList
        val options = if (current != null) arrayOf("Subir", "Bajar", "Quitar de la playlist")
        else arrayOf("Agregar a playlist", "Cambiar nombre de la canción", "Cambiar artista", "Enviar a iPod u otro dispositivo", "Borrar canción")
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
                        3 -> sendSong(song)
                        4 -> confirm("¿Borrar ${song.title}?") {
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
