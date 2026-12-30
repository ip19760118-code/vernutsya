package com.vernutsya

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Служба записи трека: работает при выключенном экране,
 * показывает расстояние до цели в уведомлении, поддерживает ЭКО-режим.
 */
class TrackerService : Service(), LocationListener {

    companion object {
        private const val CHANNEL_ID = "vernutsya_track"
        private const val NOTIF_ID = 1001

        private const val ACTION_START = "com.vernutsya.START"
        private const val ACTION_STOP = "com.vernutsya.STOP"
        private const val ACTION_RESUME = "com.vernutsya.RESUME"
        private const val ACTION_REFRESH = "com.vernutsya.REFRESH"
        private const val ACTION_ECO = "com.vernutsya.ECO"

        private const val EXTRA_LAT = "lat"
        private const val EXTRA_LON = "lon"
        private const val EXTRA_SAVE = "save"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_ECO = "eco"

        fun start(context: Context, lat: Double, lon: Double) {
            val i = Intent(context, TrackerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_LAT, lat); putExtra(EXTRA_LON, lon)
            }
            ContextCompat.startForegroundService(context, i)
        }

        /** walkName — своё название маршрута; пустое = автоматическое. */
        fun stop(context: Context, save: Boolean, walkName: String = "") {
            val i = Intent(context, TrackerService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_SAVE, save); putExtra(EXTRA_NAME, walkName)
            }
            runCatching { context.startService(i) }
        }

        fun resume(context: Context) {
            val i = Intent(context, TrackerService::class.java).apply { action = ACTION_RESUME }
            ContextCompat.startForegroundService(context, i)
        }

        fun refresh(context: Context) {
            val i = Intent(context, TrackerService::class.java).apply { action = ACTION_REFRESH }
            runCatching { context.startService(i) }
        }

        fun setEco(context: Context, eco: Boolean) {
            val i = Intent(context, TrackerService::class.java).apply {
                action = ACTION_ECO; putExtra(EXTRA_ECO, eco)
            }
            runCatching { context.startService(i) }
        }

        fun formatDistance(m: Float): String = when {
            m < 1000f -> "${m.roundToInt()} м"
            m < 10000f -> String.format(Locale.US, "%.2f км", m / 1000f)
            else -> String.format(Locale.US, "%.1f км", m / 1000f)
        }
    }

    private lateinit var lm: LocationManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var registered = false
    private var lastNotifAt = 0L
    private var lastBatteryCheck = 0L

    override fun onCreate() {
        super.onCreate()
        TrackStore.init(this)
        AppSettings.init(this)
        lm = getSystemService(LocationManager::class.java)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val lat = intent.getDoubleExtra(EXTRA_LAT, 0.0)
                val lon = intent.getDoubleExtra(EXTRA_LON, 0.0)
                TrackStore.beginTracking(lat, lon)
                goForeground()
                registerUpdates()
            }
            ACTION_RESUME -> {
                if (TrackStore.restore()) { goForeground(); registerUpdates() }
                else stopSelf()
            }
            ACTION_REFRESH -> {
                if (TrackStore.state.value.tracking) { updateNotification(force = true) }
            }
            ACTION_ECO -> {
                registerUpdates()
                updateNotification(force = true)
            }
            ACTION_STOP -> {
                val save = intent.getBooleanExtra(EXTRA_SAVE, true)
                val name = intent.getStringExtra(EXTRA_NAME) ?: ""
                finishTrack(save, name)
            }
            else -> {
                if (TrackStore.state.value.tracking) { goForeground(); registerUpdates() }
                else stopSelf()
            }
        }
        return START_STICKY
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "Запись маршрута", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Показывает расстояние до точки возврата во время прогулки"
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    private fun goForeground() {
        startForeground(NOTIF_ID, buildNotification())
        acquireWake()
    }

    private fun acquireWake() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vernutsya:track").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
    }

    private fun releaseWake() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun registerUpdates() {
        val eco = TrackStore.state.value.ecoMode
        val interval = if (eco) 5000L else 1000L
        val minDist = if (eco) 5f else 0f
        runCatching {
            if (registered) lm.removeUpdates(this)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, interval, minDist, this, Looper.getMainLooper())
            registered = true
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { TrackStore.onNewLocation(it) }
        }
        updateNotification(force = true)
    }

    private fun unregisterUpdates() {
        runCatching { if (registered) lm.removeUpdates(this) }
        registered = false
    }

    private fun buildNotification(): Notification {
        val s = TrackStore.state.value
        val target = s.target
        val loc = s.location
        var dist: Float? = null
        if (loc != null && target != null) {
            val r = FloatArray(1)
            Location.distanceBetween(loc.latitude, loc.longitude, target.lat, target.lon, r)
            dist = r[0]
        }
        val title = if (dist != null) "До «${target?.name}»: ${formatDistance(dist)}" else "Запись маршрута"
        val elapsed = if (s.startedAt > 0) System.currentTimeMillis() - s.startedAt else 0L
        val mins = elapsed / 60000L
        val text = "Пройдено ${formatDistance(s.walkedMeters)} · ${mins / 60}ч ${mins % 60}м" +
                (if (s.ecoMode) " · ЭКО" else "")

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, TrackerService::class.java).apply {
                action = ACTION_STOP; putExtra(EXTRA_SAVE, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Завершить", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifAt < 5000L) return
        lastNotifAt = now
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        }
    }

    private fun checkBattery() {
        val now = System.currentTimeMillis()
        if (now - lastBatteryCheck < 60000L) return
        lastBatteryCheck = now
        if (!AppSettings.state.value.autoEco) return
        if (TrackStore.state.value.ecoMode) return
        runCatching {
            val bat = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level >= 0 && scale > 0 && level * 100 / scale < 15) {
                TrackStore.setEco(true)
                registerUpdates()
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        TrackStore.onNewLocation(location)
        updateNotification()
        checkBattery()
    }

    override fun onProviderEnabled(provider: String) { updateNotification(force = true) }
    override fun onProviderDisabled(provider: String) { updateNotification(force = true) }

    private fun finishTrack(save: Boolean, walkName: String) {
        unregisterUpdates()
        var savedName: String? = null
        if (save) {
            val w = TrackStore.saveCurrentWalk(walkName)
            savedName = w?.name
        }
        TrackStore.clearAll()
        releaseWake()
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        }
        val msg = when {
            savedName != null -> "Маршрут сохранён: $savedName"
            save -> "Трек пуст — сохранять нечего"
            else -> "Прогулка завершена"
        }
        runCatching { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        stopSelf()
    }

    override fun onDestroy() {
        unregisterUpdates()
        releaseWake()
        super.onDestroy()
    }
}