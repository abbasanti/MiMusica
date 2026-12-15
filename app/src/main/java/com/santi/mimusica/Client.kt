package com.santi.mimusica

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import org.json.JSONArray

/** Trae canciones y playlists de otro dispositivo (otro Android, o la app de la compu). */
object Client {
    private class SyncError(message: String) : Exception(message)
    private class NotFound : Exception()

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile var status: String? = null
        private set
    @Volatile private var busy = false

    fun sync(context: Context, address: String, code: String) {
        if (busy) return
        busy = true
        status = "Conectando…"
        val app = context.applicationContext
        executor.execute {
            val tmp = File(app.cacheDir, "traer")
            try {
                if (!Regex("[A-Za-z0-9.-]{1,100}").matches(address.trim())) throw SyncError("La dirección no es válida")
                tmp.deleteRecursively()
                tmp.mkdirs()
                val songs = try {
                    JSONArray(String(get(address, code, "songs"), Charsets.UTF_8))
                } catch (e: NotFound) {
                    throw SyncError("Ese dispositivo no responde como se esperaba")
                }
                val missing = Ui.onMain {
                    (0 until songs.length()).map { songs.getJSONObject(it) }
                        .filter { s -> Store.songs.none { it.id == s.getString("id") } }
                }
                var done = 0
                for (song in missing) {
                    val id = song.getString("id")
                    if (!Regex("[A-Za-z0-9_-]{1,32}").matches(id)) continue
                    status = "Trayendo ${done + 1} de ${missing.size}: ${song.optString("title")}"
                    val audio = File(tmp, "$id.m4a")
                    try {
                        save(address, code, "audio/$id", audio)
                    } catch (e: NotFound) {
                        continue
                    }
                    val cover = File(tmp, "$id.cover")
                    val hasCover = try {
                        save(address, code, "cover/$id", cover)
                        true
                    } catch (e: NotFound) {
                        false
                    }
                    Ui.onMain {
                        Store.addSong(id, song.optString("title"), song.optString("artist"), audio,
                            if (hasCover) cover else null)
                    }
                    done++
                }
                status = "Pasando playlists…"
                val lists = try {
                    JSONArray(String(get(address, code, "playlists"), Charsets.UTF_8))
                } catch (e: NotFound) {
                    JSONArray()
                }
                val created = Ui.onMain { mergePlaylists(lists) }
                status = when {
                    done == 0 && created == 0 -> "Ya tenés todo lo que tiene ese dispositivo"
                    else -> "Listo: $done canciones nuevas y $created playlists nuevas"
                }
            } catch (e: SyncError) {
                status = "Error: ${e.message}"
            } catch (e: IOException) {
                status = "No se pudo conectar. ¿Están en la misma red y la otra app está abierta?"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                tmp.deleteRecursively()
                busy = false
            }
        }
    }

    /** Las playlists se unen por nombre: si ya existe, solo se le agregan las canciones que faltan. */
    private fun mergePlaylists(lists: JSONArray): Int {
        var created = 0
        for (i in 0 until lists.length()) {
            val item = lists.getJSONObject(i)
            val name = item.optString("name")
            if (name.isEmpty()) continue
            val playlist = Store.playlists.find { it.name == name } ?: Store.newPlaylist(name).also { created++ }
            val ids = item.getJSONArray("ids")
            for (j in 0 until ids.length()) {
                val id = ids.getString(j)
                if (Store.songs.any { it.id == id } && id !in playlist.songIds) playlist.songIds += id
            }
        }
        Store.save()
        return created
    }

    private fun open(address: String, code: String, path: String): HttpURLConnection {
        val url = URL("http://${address.trim()}:8765/$path?code=${URLEncoder.encode(code.trim(), "UTF-8")}")
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 60000
        return when (connection.responseCode) {
            200 -> connection
            403 -> throw SyncError("El código no es correcto")
            404 -> throw NotFound()
            else -> throw SyncError("El otro dispositivo respondió con error ${connection.responseCode}")
        }
    }

    private fun get(address: String, code: String, path: String): ByteArray =
        open(address, code, path).inputStream.use { it.readBytes() }

    private fun save(address: String, code: String, path: String, file: File) {
        open(address, code, path).inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
    }
}
