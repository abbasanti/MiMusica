package com.santi.mimusica

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Descarga de a una canción por vez, aunque la pantalla se cierre. */
object Downloader {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var updated = false

    var status: String? = null
        private set
    var listener: (() -> Unit)? = null

    private fun publish(text: String?) = main.post {
        status = text
        listener?.invoke()
    }

    fun download(context: Context, url: String) {
        val app = context.applicationContext
        publish("En cola…")
        executor.execute {
            val tmp = File(app.cacheDir, "descarga")
            try {
                publish("Preparando…")
                YoutubeDL.getInstance().init(app)
                if (!updated) update(app)

                tmp.deleteRecursively()
                tmp.mkdirs()
                val request = YoutubeDLRequest(url)
                    .addOption("--no-playlist")
                    .addOption("-f", "bestaudio[ext=m4a]/bestaudio")
                    .addOption("--write-info-json")
                    .addOption("--write-thumbnail")
                    .addOption("-o", "${tmp.absolutePath}/audio.%(ext)s")
                YoutubeDL.getInstance().execute(request, "descarga") { progress, _, _ ->
                    if (progress >= 0) publish("Descargando… ${progress.toInt()}%")
                }

                val info = JSONObject(File(tmp, "audio.info.json").readText())
                val images = setOf("jpg", "jpeg", "png", "webp")
                val files = tmp.listFiles().orEmpty().filter { it.nameWithoutExtension == "audio" }
                val cover = files.firstOrNull { it.extension in images }
                val audio = files.firstOrNull { it.extension !in images && it.extension != "part" }
                    ?: error("No se encontró el audio descargado")
                val (title, artist) = names(info)

                main.post {
                    try {
                        Store.addSong(info.getString("id"), title, artist, audio, cover)
                        publish(null)
                        Toast.makeText(app, "Guardada: $title", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        publish("Error: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e("MiMusica", "Falló la descarga", e)
                val last = e.message?.trim()?.lines()?.lastOrNull() ?: e.javaClass.simpleName
                publish("Error: $last")
            }
        }
    }

    /** Actualización manual, desde Configuración. */
    fun updateNow(context: Context) {
        val app = context.applicationContext
        publish("En cola…")
        executor.execute {
            try {
                YoutubeDL.getInstance().init(app)
                publish("Actualizando el descargador…")
                YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
                updated = true
                publish("El descargador está al día")
            } catch (e: Exception) {
                Log.w("MiMusica", "No se pudo actualizar yt-dlp", e)
                publish("No se pudo actualizar. Revisá tu conexión.")
            }
        }
    }

    /** Usa los datos musicales de YouTube; si no hay, los deduce de "Artista - Canción". */
    private fun names(info: JSONObject): Pair<String, String> {
        fun field(key: String) = if (info.isNull(key)) "" else info.optString(key).trim()
        val videoTitle = field("title")
        val track = field("track")
        val artist = field("artist")
        if (track.isNotEmpty() && artist.isNotEmpty()) return track to artist
        val parts = videoTitle.split(" - ", " – ", limit = 2)
        if (parts.size == 2) return parts[1].trim() to parts[0].trim()
        val channel = field("uploader").removeSuffix(" - Topic")
        return videoTitle to artist.ifEmpty { channel }
    }

    /** YouTube cambia seguido: se actualiza yt-dlp una vez por sesión. */
    private fun update(context: Context) {
        try {
            publish("Actualizando el descargador…")
            YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
            updated = true
        } catch (e: Exception) {
            Log.w("MiMusica", "No se pudo actualizar yt-dlp", e)
        }
    }
}
