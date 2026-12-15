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
        val out = File(cache(), "${item.id}.m4a")
        if (out.exists() && out.lastModified() >= item.source.lastModified()) return out

        FFmpeg.getInstance().init(app)
        val binary = File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val libs = File(app.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
        val codec = if (item.source.extension.lowercase() in setOf("m4a", "mp4")) listOf("-c:a", "copy")
        else listOf("-c:a", "aac", "-b:a", "160k")
        val tmp = File(cache(), "${item.id}.tmp.m4a")
        val builder = ProcessBuilder(
            listOf(binary.absolutePath, "-y", "-loglevel", "error", "-i", item.source.absolutePath, "-vn") +
                codec + listOf("-movflags", "+faststart", tmp.absolutePath)
        )
        builder.environment()["LD_LIBRARY_PATH"] =
            libs.absolutePath + ":" + app.applicationInfo.nativeLibraryDir
        builder.redirectErrorStream(true)
        val process = builder.start()
        val log = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "No se pudo convertir: ${log.trim().lines().lastOrNull()}" }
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
