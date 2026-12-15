package com.santi.mimusica

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.net.Inet4Address
import java.net.NetworkInterface

/** Enviar al iPod / otro Android, y traer canciones de otro dispositivo. */
class EnviarActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var address: TextView
    private lateinit var summary: TextView
    private lateinit var transit: TextView
    private lateinit var pulled: TextView
    private lateinit var everything: Button

    private val refresh = object : Runnable {
        override fun run() {
            show()
            main.postDelayed(this, 1000)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun heading(value: String) = TextView(this).apply {
        text = value
        textSize = 18f
        setPadding(0, dp(20), 0, dp(6))
    }

    private fun body(size: Float = 15f) = TextView(this).apply {
        textSize = size
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun field(label: String) = EditText(this).apply {
        hint = label
        setSingleLine()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.load(this)
        Outbox.init(this)
        Transit.init(this)
        Converter.init(this)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(24))
        }
        address = body(20f)
        summary = body()
        transit = body()
        pulled = body()
        everything = button("") {
            Outbox.all = !Outbox.all
            show()
        }
        val link = field("Pegá el link de YouTube")
        val otherAddress = field("Dirección del otro dispositivo")
        val otherCode = field("Código del otro dispositivo")
        val saved = getSharedPreferences("sync", MODE_PRIVATE)
        otherAddress.setText(saved.getString("address", ""))
        otherCode.setText(saved.getString("code", ""))

        val views = listOf(
            TextView(this).apply { text = "Enviar y sincronizar"; textSize = 24f },
            heading("Enviar desde este teléfono"),
            body().apply { text = "Escribí estos datos en Ajustes del iPod (o del otro Android):" },
            address,
            everything,
            summary,
            button("Vaciar lo que se va a enviar") {
                Outbox.clear()
                Transit.clear()
                show()
            },
            heading("Descargar para enviar, sin guardar acá"),
            link,
            button("Descargar para el otro dispositivo") {
                val url = Regex("""https?://\S+""").find(link.text.toString())?.value
                if (url != null && Transit.isYouTube(url)) {
                    Transit.add(url)
                    link.text.clear()
                } else {
                    Toast.makeText(this, "Ese no es un link de YouTube", Toast.LENGTH_LONG).show()
                }
            },
            transit,
            heading("Traer de otro dispositivo"),
            otherAddress,
            otherCode,
            button("Traer canciones y playlists") {
                val a = otherAddress.text.toString().trim()
                val c = otherCode.text.toString().trim()
                saved.edit().putString("address", a).putString("code", c).apply()
                Client.sync(this, a, c)
            },
            pulled,
            heading(""),
            button("Dejar de enviar") {
                stopService(Intent(this, SendService::class.java))
                finish()
            }
        )
        views.forEach {
            column.addView(it, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        })
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        SendService.start(this)
        main.post(refresh)
    }

    override fun onPause() {
        main.removeCallbacks(refresh)
        super.onPause()
    }

    private fun addresses(): List<String> = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filter { it is Inet4Address && it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }

    private fun show() {
        address.text = "Dirección: ${addresses().joinToString(" o ").ifEmpty { "sin wifi" }}\nCódigo: ${Outbox.code}"
        everything.text = if (Outbox.all) "✓ Enviando toda la biblioteca (tocá para quitar)"
        else "Enviar toda mi biblioteca (canciones y playlists)"
        summary.text = "Listo para enviar: ${Sender.items().size} canciones y ${Sender.playlistCount()} playlists.\n" +
            "En el otro dispositivo tocá «Traer canciones». Para enviar solo una canción o una playlist, " +
            "mantenela apretada en la lista."
        transit.text = Transit.summary().joinToString("\n")
        pulled.text = Client.status ?: ""
    }
}
