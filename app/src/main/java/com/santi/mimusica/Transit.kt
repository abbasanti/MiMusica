package com.santi.mimusica

import android.content.Context
import android.net.Uri
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Canciones que se bajan de YouTube solo para pasarlas a otro dispositivo.
 * No entran en la biblioteca del teléfono y se borran al dejar de enviar.
 */
object Transit {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var app: Context
    @Volatile private var list = listOf<Item>()
    private val jobs = ConcurrentHashMap<String, JSONObject>()
    private var counter = 0
    private var updated = false

    @Synchronized
    fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    fun isYouTube(url: String): Boolean {
        val uri = Uri.parse(url)
        val host = uri.host ?: return false
        return uri.scheme in listOf("http", "https") &&
            (host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com"))
    }

    fun items(): List<Item> = list

    fun clear() {
        list = emptyList()
        jobs.clear()
        if (::app.isInitialized) File(app.cacheDir, "transito").deleteRecursively()
    }

    fun job(id: String): String? = jobs[id]?.let { job -> synchronized(job) { job.toString() } }

    fun summary(): List<String> = jobs.values.map { job ->
        synchronized(job) {
            when (job.optString("state")) {
                "error" -> "Error: ${job.optString("message")}"
                "done" -> job.getJSONObject("song").let { "${it.getString("title")}  ·  ${it.getString("artist")}" }
                else -> "Descargando ${job.optInt("progress")}%"
            }
        }
    }

    @Synchronized
    fun add(url: String): String {
        val id = (++counter).toString()
        val job = JSONObject().put("state", "working").put("progress", 0).put("url", url)
        jobs[id] = job
        worker.execute {
            try {
                val item = download(url) { percent -> synchronized(job) { job.put("progress", percent) } }
                list = list.filter { it.id != item.id } + item
                synchronized(job) {
                    job.put("song", JSONObject().put("id", item.id).put("title", item.title).put("artist", item.artist))
                    job.put("progress", 100).put("state", "done")
                }
            } catch (e: Exception) {
                Log.e("MiMusica", "Falló la descarga para enviar", e)
                val last = e.message?.trim()?.lines()?.lastOrNull() ?: e.javaClass.simpleName
                synchronized(job) { job.put("message", last).put("state", "error") }
            }
        }
        return id
    }

    private fun download(url: String, progress: (Int) -> Unit): Item {
        YoutubeDL.getInstance().init(app)
        FFmpeg.getInstance().init(app)
        if (!updated) {
            try {
                YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
                updated = true
            } catch (e: Exception) {
                Log.w("MiMusica", "No se pudo actualizar yt-dlp", e)
            }
        }
        val dir = File(app.cacheDir, "transito").apply { mkdirs() }
        val tmp = File(dir, "tmp").apply {
            deleteRecursively()
            mkdirs()
        }
        // AAC en un m4a común, que iOS 6 sabe leer.
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .addOption("-f", "140/bestaudio[acodec^=mp4a.40.2]/bestaudio")
            .addOption("-x")
            .addOption("--audio-format", "m4a")
            .addOption("--fixup", "force")
            .addOption("--write-info-json")
            .addOption("--write-thumbnail")
            .addOption("-o", "${tmp.absolutePath}/audio.%(ext)s")
        YoutubeDL.getInstance().execute(request, "transito") { percent, _, _ ->
            if (percent >= 0) progress(percent.toInt())
        }

        val info = JSONObject(File(tmp, "audio.info.json").readText())
        val id = info.getString("id").filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(32)
        val audio = File(dir, "$id.m4a")
        check(File(tmp, "audio.m4a").renameTo(audio)) { "No se pudo guardar el audio" }
        val cover = File(dir, "$id.jpg")
        tmp.listFiles().orEmpty()
            .firstOrNull { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }
            ?.let { Converter.squareJpeg(it, cover) }
        tmp.deleteRecursively()
        val (title, artist) = Downloader.names(info)
        return Item(id, title, artist, audio, if (cover.exists()) cover else null, true)
    }
}
