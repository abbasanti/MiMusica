package com.santi.mimusica

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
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
                    .addOption("-o", "${tmp.absolutePath}/audio.%(ext)s")
                YoutubeDL.getInstance().execute(request, "descarga") { progress, _, _ ->
                    if (progress >= 0) publish("Descargando… ${progress.toInt()}%")
                }

                val info = JSONObject(File(tmp, "audio.info.json").readText())
                val audio = tmp.listFiles()?.firstOrNull {
                    it.nameWithoutExtension == "audio" && it.extension != "part"
                } ?: error("No se encontró el audio descargado")

                main.post {
                    try {
                        Store.addSong(info.getString("id"), info.getString("title"),
                            info.optString("uploader"), audio)
                        publish(null)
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
