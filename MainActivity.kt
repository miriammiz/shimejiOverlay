package com.shimeji.overlay

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        }

        val prefs = getSharedPreferences("shimeji", MODE_PRIVATE)
        var pack = prefs.getString(OverlayService.EXTRA_PACK, "2D") ?: "2D"
        var scale = prefs.getFloat(OverlayService.EXTRA_SCALE, 1f)

        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun label(text: String, size: Float = 16f) = TextView(this).apply {
            this.text = text
            textSize = size
            setPadding(0, pad / 2, 0, pad / 4)
        }

        root.addView(label("Shimeji Overlay", 24f))
        root.addView(label("Monika como shimeji sobre la pantalla de tu teléfono, incluso fuera del juego."))

        status = label("")
        root.addView(status)
        root.addView(Button(this).apply {
            text = "1. Permitir «Mostrar sobre otras apps»"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        })

        root.addView(label("2. Versión"))
        val packGroup = RadioGroup(this)
        val r2d = RadioButton(this).apply { text = "2D (ligero)"; id = View.generateViewId() }
        val r3d = RadioButton(this).apply { text = "3D (más animaciones)"; id = View.generateViewId() }
        packGroup.addView(r2d)
        packGroup.addView(r3d)
        packGroup.check(if (pack == "3D") r3d.id else r2d.id)
        packGroup.setOnCheckedChangeListener { _, id ->
            pack = if (id == r3d.id) "3D" else "2D"
            prefs.edit().putString(OverlayService.EXTRA_PACK, pack).apply()
        }
        root.addView(packGroup)

        root.addView(label("3. Tamaño"))
        val sizeGroup = RadioGroup(this)
        val sizes = listOf("Normal (x1)" to 1f, "Grande (x1.5)" to 1.5f, "Enorme (x2)" to 2f)
        val sizeIds = sizes.map { (t, v) ->
            val rb = RadioButton(this).apply { text = t; id = View.generateViewId() }
            sizeGroup.addView(rb)
            v to rb.id
        }
        sizeGroup.check((sizeIds.firstOrNull { it.first == scale } ?: sizeIds.first()).second)
        sizeGroup.setOnCheckedChangeListener { _, id ->
            scale = sizeIds.first { it.second == id }.first
            prefs.edit().putFloat(OverlayService.EXTRA_SCALE, scale).apply()
        }
        root.addView(sizeGroup)

        root.addView(Button(this).apply {
            text = "Iniciar"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Primero concede el permiso del paso 1.", Toast.LENGTH_LONG).show()
                } else {
                    val i = Intent(this@MainActivity, OverlayService::class.java)
                        .setAction(OverlayService.ACTION_START)
                        .putExtra(OverlayService.EXTRA_PACK, pack)
                        .putExtra(OverlayService.EXTRA_SCALE, scale.toString())
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                }
            }
        })
        root.addView(Button(this).apply {
            text = "Detener"
            setOnClickListener {
                startService(
                    Intent(this@MainActivity, OverlayService::class.java).setAction(OverlayService.ACTION_STOP)
                )
            }
        })
        root.addView(label("Toca al shimeji para acariciarlo. Mantén y arrastra para levantarlo y lanzarlo.", 14f))

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        status.text = if (Settings.canDrawOverlays(this)) {
            "Permiso de superposición: concedido ✓"
        } else {
            "Permiso de superposición: falta ✗"
        }
    }
}

/**
 * Puerta de entrada sin pantalla para el juego (Monika After Story):
 *   shimejioverlay://start?pack=2D&scale=1.5   -> inicia el shimeji
 *   shimejioverlay://stop                      -> lo detiene
 * Se abre con renpy.open_url(...) y se cierra al instante, así el juego no pierde el foco.
 */
class LaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        val i = Intent(this, OverlayService::class.java)
        if (uri?.host == "stop") {
            i.action = OverlayService.ACTION_STOP
            startService(i)
        } else if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Falta el permiso «Mostrar sobre otras apps» en Shimeji Overlay.", Toast.LENGTH_LONG).show()
        } else {
            i.action = OverlayService.ACTION_START
            uri?.getQueryParameter("pack")?.let { i.putExtra(OverlayService.EXTRA_PACK, it) }
            uri?.getQueryParameter("scale")?.let { i.putExtra(OverlayService.EXTRA_SCALE, it) }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        }
        finish()
    }
}
