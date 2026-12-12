package com.santi.mimusica

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Song(val id: String, var title: String, var artist: String, val file: String)
data class Playlist(val id: String, var name: String, val songIds: MutableList<String>)

/** Biblioteca guardada en el almacenamiento privado. Usar solo desde el hilo principal. */
object Store {
    val songs = mutableListOf<Song>()
    val playlists = mutableListOf<Playlist>()
    private lateinit var db: AtomicFile
    private lateinit var dir: File
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        dir = File(context.filesDir, "canciones").apply { mkdirs() }
        db = AtomicFile(File(context.filesDir, "biblioteca.json"))
        loaded = true
        if (!db.baseFile.exists()) return
        val root = JSONObject(String(db.readFully()))
        val s = root.getJSONArray("songs")
        for (i in 0 until s.length()) {
            val o = s.getJSONObject(i)
            songs += Song(o.getString("id"), o.getString("title"), o.getString("artist"), o.getString("file"))
        }
        val p = root.getJSONArray("playlists")
        for (i in 0 until p.length()) {
            val o = p.getJSONObject(i)
            val ids = o.getJSONArray("songs")
            playlists += Playlist(o.getString("id"), o.getString("name"),
                MutableList(ids.length()) { ids.getString(it) })
        }
    }

    fun save() {
        val s = JSONArray()
        songs.forEach {
            s.put(JSONObject().put("id", it.id).put("title", it.title)
                .put("artist", it.artist).put("file", it.file))
        }
        val p = JSONArray()
        playlists.forEach {
            p.put(JSONObject().put("id", it.id).put("name", it.name).put("songs", JSONArray(it.songIds)))
        }
        val out = db.startWrite()
        try {
            out.write(JSONObject().put("songs", s).put("playlists", p).toString().toByteArray())
            db.finishWrite(out)
        } catch (e: Exception) {
            db.failWrite(out)
            throw e
        }
    }

    fun fileOf(song: Song) = File(dir, song.file)

    fun coverOf(song: Song) = File(dir, "${song.id}.cover")

    fun songsOf(playlist: Playlist) = playlist.songIds.mapNotNull { id -> songs.find { it.id == id } }

    fun addSong(id: String, title: String, artist: String, downloaded: File, cover: File?) {
        val name = "$id.${downloaded.extension}"
        val target = File(dir, name)
        check(downloaded.renameTo(target)) { "No se pudo guardar la canción" }
        cover?.renameTo(File(dir, "$id.cover"))
        songs.removeAll { it.id == id }
        songs += Song(id, title, artist, name)
        save()
    }

    fun deleteSong(song: Song) {
        fileOf(song).delete()
        coverOf(song).delete()
        songs.remove(song)
        playlists.forEach { it.songIds.remove(song.id) }
        save()
    }

    fun newPlaylist(name: String): Playlist {
        val playlist = Playlist(UUID.randomUUID().toString(), name, mutableListOf())
        playlists += playlist
        save()
        return playlist
    }
}
