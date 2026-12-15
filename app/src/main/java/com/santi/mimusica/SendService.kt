package com.santi.mimusica

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.io.BufferedInputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** Servidor local: el iPod u otro Android pide acá las canciones por wifi. */
class SendService : Service() {
    private var server: ServerSocket? = null
    private var lock: PowerManager.WakeLock? = null
    private val clients = Executors.newFixedThreadPool(4)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Outbox.init(this)
        Transit.init(this)
        Converter.init(this)
        startForeground(2, notification())
        if (server == null) {
            try {
                val socket = ServerSocket(PORT)
                server = socket
                Thread { accept(socket) }.start()
                lock = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mimusica:envio")
                    .apply { acquire(60 * 60 * 1000L) }
            } catch (e: Exception) {
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("envio", "Envío a otros dispositivos", NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, "envio")
        } else {
            Notification.Builder(this)
        }
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, EnviarActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return builder
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Mi Música")
            .setContentText("Enviando a otros dispositivos")
            .setContentIntent(open)
            .build()
    }

    private fun accept(socket: ServerSocket) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                clients.execute {
                    try {
                        client.use { handle(it) }
                    } catch (_: Exception) {
                        // El otro dispositivo cortó la conexión: no hay nada que responder.
                    }
                }
            } catch (_: Exception) {
                return
            }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 15000
        val input = BufferedInputStream(client.getInputStream())
        fun line(): String {
            val text = StringBuilder()
            while (text.length < 4000) {
                val c = input.read()
                if (c == -1 || c == '\n'.code) break
                if (c != '\r'.code) text.append(c.toChar())
            }
            return text.toString()
        }
        val request = line().split(" ")
        if (request.size < 2) return
        var length = 0
        for (i in 0 until 50) {
            val header = line()
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                length = header.substringAfter(":").trim().toIntOrNull() ?: 0
            }
        }

        fun head(status: Int, size: Long, type: String) {
            client.getOutputStream().write(
                ("HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\nContent-Type: $type\r\n" +
                    "Content-Length: $size\r\nConnection: close\r\n\r\n").toByteArray()
            )
        }
        fun json(status: Int, text: String) {
            val body = text.toByteArray()
            head(status, body.size.toLong(), "application/json")
            client.getOutputStream().write(body)
            client.getOutputStream().flush()
        }
        fun stream(file: File, type: String) {
            head(200, file.length(), type)
            file.inputStream().use { it.copyTo(client.getOutputStream()) }
            client.getOutputStream().flush()
        }

        val uri = Uri.parse("http://dispositivo${request[1]}")
        if (uri.getQueryParameter("code") != Outbox.code) {
            Thread.sleep(1000)
            return json(403, "{}")
        }
        val path = uri.pathSegments
        if (request[0] == "POST" && path == listOf("download")) {
            val body = ByteArray(length.coerceIn(0, 2000))
            var read = 0
            while (read < body.size) {
                val n = input.read(body, read, body.size - read)
                if (n < 0) break
                read += n
            }
            val url = String(body, 0, read).trim()
            return if (Transit.isYouTube(url)) json(200, "{\"job\":\"${Transit.add(url)}\"}") else json(400, "{}")
        }
        if (path == listOf("songs")) return json(200, Ui.onMain { Sender.songsJson() })
        if (path == listOf("playlists")) return json(200, Ui.onMain { Sender.playlistsJson() })
        if (path == listOf("job")) {
            return json(200, Transit.job(uri.getQueryParameter("id") ?: "") ?: return json(404, "{}"))
        }
        if (path.size == 2 && path[0] in listOf("audio", "cover") && path[1].matches(Regex("[A-Za-z0-9_-]{1,32}"))) {
            val id = path[1]
            val item = Ui.onMain { Sender.items().find { it.id == id } } ?: return json(404, "{}")
            val audio = path[0] == "audio"
            val file = try {
                if (audio) Converter.audio(item) else Converter.cover(item)
            } catch (e: Exception) {
                return json(500, "{}")
            }
            if (file != null && file.isFile) return stream(file, if (audio) "audio/mp4" else "image/jpeg")
        }
        json(404, "{}")
    }

    override fun onDestroy() {
        server?.close()
        server = null
        lock?.let { if (it.isHeld) it.release() }
        Transit.clear()
        super.onDestroy()
    }

    companion object {
        const val PORT = 8765

        fun start(context: Context) {
            val intent = Intent(context, SendService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }
    }
}
