package com.shimeji.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.Toast
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_START = "com.shimeji.overlay.ACTION_START"
        const val ACTION_STOP = "com.shimeji.overlay.ACTION_STOP"
        const val EXTRA_PACK = "pack"     // "2D" | "3D"
        const val EXTRA_SCALE = "scale"   // texto, p. ej. "1.5" (así es fácil de enviar desde Python)
        private const val CHANNEL = "shimeji_overlay"
        private const val NOTIF_ID = 1
        private const val TICK_MS = 40L
        private const val FGS_TYPE_SPECIAL_USE = 0x40000000 // ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE (API 34)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var img: ImageView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var brain: ShimejiBrain? = null
    private var cache: LruCache<String, Bitmap>? = null
    private var sizePx = 0
    private var tickN = 0L
    private var paused = false
    private var lastPath: String? = null
    private var receiverRegistered = false
    private val dm = DisplayMetrics()

    // arrastre
    private val hist = ArrayList<Triple<Long, Float, Float>>()
    private var downX = 0f
    private var downY = 0f
    private var moved = false

    private val ticker = object : Runnable {
        override fun run() {
            step()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            paused = intent.action == Intent.ACTION_SCREEN_OFF
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        showNotification() // hay que llamar a startForeground enseguida

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Falta el permiso «Mostrar sobre otras apps». Ábrelo desde Shimeji Overlay.", Toast.LENGTH_LONG).show()
            stopOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        val prefs = getSharedPreferences("shimeji", MODE_PRIVATE)
        val pack = intent?.getStringExtra(EXTRA_PACK) ?: prefs.getString(EXTRA_PACK, "2D") ?: "2D"
        val scale = intent?.getStringExtra(EXTRA_SCALE)?.toFloatOrNull() ?: prefs.getFloat(EXTRA_SCALE, 1f)

        stopOverlay() // si ya estaba activo, lo reinicia con la nueva configuración
        if (!startOverlay(pack, scale.coerceIn(0.5f, 4f))) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopOverlay()
        super.onDestroy()
    }

    // ---------- notificación (obligatoria para un servicio en primer plano) ----------
    private fun showNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Shimeji", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        @Suppress("DEPRECATION")
        val n = builder
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Shimeji activo")
            .setContentText("Toca para abrir. «Detener» lo quita de la pantalla.")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Detener", stop).build()
            )
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, FGS_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    // ---------- overlay ----------
    @SuppressLint("ClickableViewAccessibility")
    private fun startOverlay(pack: String, scale: Float): Boolean {
        val anims = Packs.build(assets, pack)
        if (anims.isEmpty()) {
            Toast.makeText(this, "No se encontraron los sprites de $pack", Toast.LENGTH_LONG).show()
            return false
        }
        val manager = getSystemService(WINDOW_SERVICE) as WindowManager
        wm = manager

        val density = resources.displayMetrics.density
        sizePx = (96f * density * scale).toInt().coerceAtLeast(48)
        val b = ShimejiBrain(anims, sizePx / 128f)
        updateScreen(b, manager)
        b.reset()
        brain = b

        cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }

        val view = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY }
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            sizePx, sizePx, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        lp = params
        img = view
        lastPath = null

        val slop = ViewConfiguration.get(this).scaledTouchSlop * 1.5f
        view.setOnTouchListener { _, e -> onTouch(e, slop) }

        manager.addView(view, params)
        render(b)

        if (!receiverRegistered) {
            registerReceiver(screenReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            })
            receiverRegistered = true
        }
        paused = false
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, TICK_MS)
        return true
    }

    private fun stopOverlay() {
        handler.removeCallbacks(ticker)
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        val v = img
        if (v != null) {
            try {
                wm?.removeView(v)
            } catch (_: Exception) {
            }
        }
        img = null
        lp = null
        brain = null
        cache?.evictAll()
        cache = null
    }

    @Suppress("DEPRECATION")
    private fun updateScreen(b: ShimejiBrain, manager: WindowManager) {
        manager.defaultDisplay.getRealMetrics(dm)
        b.setScreen(dm.widthPixels.toFloat(), dm.heightPixels.toFloat())
    }

    private fun step() {
        if (paused) return
        val b = brain ?: return
        val manager = wm ?: return
        updateScreen(b, manager)
        b.tick()
        tickN++
        render(b)
    }

    private fun render(b: ShimejiBrain) {
        val view = img ?: return
        val params = lp ?: return
        val p = b.pose()
        if (p.path != lastPath) {
            view.setImageBitmap(bitmap(p.path))
            lastPath = p.path
        }
        val sx = if (b.flip()) -1f else 1f
        if (view.scaleX != sx) view.scaleX = sx
        params.x = b.left(p).toInt()
        params.y = b.top(p).toInt()
        try {
            wm?.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }

    private fun bitmap(path: String): Bitmap? {
        cache?.get(path)?.let { return it }
        return try {
            val raw = assets.open(path).use { BitmapFactory.decodeStream(it) } ?: return null
            val bm = if (raw.width == sizePx && raw.height == sizePx) {
                raw
            } else {
                Bitmap.createScaledBitmap(raw, sizePx, sizePx, false) // sin suavizado, como Filter=nearest
            }
            if (bm !== raw) raw.recycle()
            cache?.put(path, bm)
            bm
        } catch (e: Exception) {
            null
        }
    }

    // ---------- toque: tocar = acariciar, mantener y arrastrar = levantar y lanzar ----------
    private fun onTouch(e: MotionEvent, slop: Float): Boolean {
        val b = brain ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                moved = false
                hist.clear()
                hist.add(Triple(tickN, e.rawX, e.rawY))
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && abs(e.rawX - downX) + abs(e.rawY - downY) > slop) {
                    moved = true
                    b.beginDrag()
                }
                if (moved) {
                    b.dragTo(e.rawX, e.rawY)
                    hist.add(Triple(tickN, e.rawX, e.rawY))
                    while (hist.size > 6) hist.removeAt(0)
                    render(b)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (moved) {
                    var nvx = 0f
                    var nvy = 0f
                    if (hist.size >= 2) {
                        val a = hist.first()
                        val z = hist.last()
                        val dt = maxOf(1L, z.first - a.first).toFloat()
                        val lim = 30f * (sizePx / 128f)
                        nvx = ((z.second - a.second) / dt * 0.7f).coerceIn(-lim, lim)
                        nvy = ((z.third - a.third) / dt * 0.7f).coerceIn(-lim, lim)
                    }
                    b.endDrag(nvx, nvy)
                } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                    b.tap()
                }
                moved = false
            }
        }
        return true
    }
}
