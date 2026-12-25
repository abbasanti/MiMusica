package com.santi.mimusica

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.yausername.ffmpeg.FFmpeg
import java.io.File

/** Deja el audio en m4a (AAC) y la portada en JPG cuadrado: lo que iOS 6 sabe leer. */
object Converter {
    private lateinit var app: Context

    @Synchronized
    fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    private fun cache() = File(app.cacheDir, "envio").apply { mkdirs() }

    @Synchronized
    fun audio(item: Item): File {
        if (item.ready) return item.source
        // Las m4a (AAC) ya las lee el iPod: se mandan tal cual, sin pasar por ffmpeg.
        if (item.source.extension.lowercase() in setOf("m4a", "mp4")) return item.source
        val out = File(cache(), "${item.id}.m4a")
        if (out.exists() && out.lastModified() >= item.source.lastModified()) return out

        FFmpeg.getInstance().init(app)
        val binary = File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val libs = File(app.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
        val tmp = File(cache(), "${item.id}.tmp.m4a")
        val canCopy = item.source.extension.lowercase() in setOf("m4a", "mp4")
        // Si copiar el audio tal cual falla, se vuelve a intentar recodificándolo a AAC.
        val attempts = if (canCopy) listOf(listOf("-c:a", "copy"), listOf("-c:a", "aac", "-b:a", "160k"))
        else listOf(listOf("-c:a", "aac", "-b:a", "160k"))
        var lastError = ""
        var done = false
        for (codec in attempts) {
            tmp.delete()
            val builder = ProcessBuilder(
                listOf(binary.absolutePath, "-y", "-loglevel", "error", "-i", item.source.absolutePath, "-vn") +
                    codec + listOf("-movflags", "+faststart", tmp.absolutePath)
            )
            builder.environment()["LD_LIBRARY_PATH"] =
                libs.absolutePath + ":" + app.applicationInfo.nativeLibraryDir
            builder.redirectErrorStream(true)
            val process = builder.start()
            val log = process.inputStream.bufferedReader().readText()
            if (process.waitFor() == 0 && tmp.length() > 0) {
                done = true
                break
            }
            lastError = log.trim().lines().lastOrNull().orEmpty()
        }
        check(done) { "No se pudo convertir: $lastError" }
        out.delete()
        check(tmp.renameTo(out)) { "No se pudo guardar el audio convertido" }
        return out
    }

    @Synchronized
    fun cover(item: Item): File? {
        val source = item.cover ?: return null
        if (item.ready) return source
        val out = File(cache(), "${item.id}.jpg")
        if (!out.exists() || out.lastModified() < source.lastModified()) squareJpeg(source, out)
        return out.takeIf { it.exists() }
    }

    fun squareJpeg(source: File, target: File) {
        val image = BitmapFactory.decodeFile(source.absolutePath) ?: return
        val side = minOf(image.width, image.height)
        val square = Bitmap.createBitmap(image, (image.width - side) / 2, (image.height - side) / 2, side, side)
        target.outputStream().use {
            Bitmap.createScaledBitmap(square, 600, 600, true).compress(Bitmap.CompressFormat.JPEG, 85, it)
        }
    }
}
