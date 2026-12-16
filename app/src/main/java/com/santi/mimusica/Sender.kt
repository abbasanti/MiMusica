package com.santi.mimusica

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask

/** La biblioteca (Store) solo se toca desde el hilo principal; los servidores usan esto. */
object Ui {
    private val main = Handler(Looper.getMainLooper())

    fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(Callable { block() })
        main.post(task)
        return task.get()
    }
}

/** Qué se ofrece a otros dispositivos (iPod, otro Android, etc.). Solo desde el hilo principal. */
object Outbox {
    var all = false
    val songIds = LinkedHashSet<String>()
    val playlistIds = LinkedHashSet<String>()
    lateinit var code: String
        private set

    @Synchronized
    fun init(context: Context) {
        if (::code.isInitialized) return
        val prefs = context.applicationContext.getSharedPreferences("envio", Context.MODE_PRIVATE)
        val saved = prefs.getString("code", null)
        val value = saved ?: "%06d".format(java.security.SecureRandom().nextInt(1_000_000))
        if (saved == null) prefs.edit().putString("code", value).apply()
        code = value
    }

    fun clear() {
        all = false
        songIds.clear()
        playlistIds.clear()
    }
}

data class Item(
    val id: String,
    val title: String,
    val artist: String,
    val source: File,
    val cover: File?,
    /** true = ya está en m4a/jpg listo para el iPod (no hace falta convertir). */
    val ready: Boolean
)

object Sender {
    /** Canciones que se ofrecen: las elegidas de la biblioteca más las descargadas "de paso". */
    fun items(): List<Item> {
        val library = Store.songs.filter { (Outbox.all || it.id in Outbox.songIds) && Store.fileOf(it).isFile }.map {
            val cover = Store.coverOf(it)
            Item(it.id, it.title, it.artist, Store.fileOf(it), if (cover.exists()) cover else null, false)
        }
        val ids = library.map { it.id }.toSet()
        return library + Transit.items().filter { it.id !in ids }
    }

    fun playlistCount() = Store.playlists.count { Outbox.all || it.id in Outbox.playlistIds }

    fun songsJson(): String {
        val array = JSONArray()
        items().forEach {
            array.put(JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist))
        }
        return array.toString()
    }

    fun playlistsJson(): String {
        val visible = items().map { it.id }.toSet()
        val array = JSONArray()
        Store.playlists.filter { Outbox.all || it.id in Outbox.playlistIds }.forEach { playlist ->
            array.put(
                JSONObject().put("name", playlist.name)
                    .put("ids", JSONArray(playlist.songIds.filter { it in visible }))
            )
        }
        return array.toString()
    }
}
