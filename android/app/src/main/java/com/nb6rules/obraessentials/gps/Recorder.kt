package com.nb6rules.obraessentials.gps

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.*
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import androidx.compose.runtime.mutableStateOf
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.max

/** Live recording state, shared by the service and the GPS tab. */
object Recorder {
    val recording = mutableStateOf(false)
    val speed = mutableStateOf(0.0)
    val top = mutableStateOf(0.0)
    val distance = mutableStateOf(0.0)
    val elapsed = mutableStateOf(0.0)
    val accuracy = mutableStateOf<Double?>(null)
    val longG = mutableStateOf(0.0)
    val latG = mutableStateOf(0.0)
    val trail = mutableStateOf<List<Pair<Double, Double>>>(emptyList())

    internal var startMs = 0L
    internal var startNanos = 0L
    internal val fixes = ArrayList<GPSFix>()
    internal val baro = ArrayList<BaroSample>()
    internal var baro0: Float? = null

    private var preview: LocationListener? = null

    @SuppressLint("MissingPermission")
    fun beginPreview(ctx: Context) {
        if (preview != null) return
        val lm = ctx.getSystemService(LocationManager::class.java)
        val l = LocationListener { loc -> if (!recording.value) { accuracy.value = loc.accuracy.toDouble(); speed.value = loc.speed.toDouble() } }
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, l, Looper.getMainLooper()); preview = l }
    }

    fun endPreview(ctx: Context) {
        preview?.let { ctx.getSystemService(LocationManager::class.java).removeUpdates(it) }
        preview = null
    }

    fun start(ctx: Context) {
        ctx.startForegroundService(Intent(ctx, RecordService::class.java))
    }

    fun stop(ctx: Context, save: Boolean): SpeedRun? {
        ctx.stopService(Intent(ctx, RecordService::class.java))
        recording.value = false
        if (!save || fixes.size < 2) return null
        val samples = fixes.map { f ->
            SpeedSample(f.t, f.lat, f.lon, f.alt, max(f.speed, 0.0), 0.0, 0.0, max(f.course, 0.0), 0.0, f.hAcc, false)
        }
        val processed = PostProcessor.process(samples, fixes)
        if (baro.size > 1) {
            val off = fixes.map { it.alt - PostProcessor.interp(baro.map { b -> b.t }.toDoubleArray(), baro.map { b -> b.rel }.toDoubleArray(), it.t) }.sorted()[fixes.size / 2]
            processed.forEach { it.alt = off + PostProcessor.interp(baro.map { b -> b.t }.toDoubleArray(), baro.map { b -> b.rel }.toDoubleArray(), it.t) }
        }
        val name = "Run · " + SimpleDateFormat("d MMM HH:mm", Locale.UK).format(Date(startMs))
        val run = SpeedRun(UUID.randomUUID().toString().uppercase(), name, startMs, processed, fixes.toList(), false,
            baro = baro.toList().ifEmpty { null })
        RunStore.save(run)
        return run
    }
}

/** Foreground service so recording keeps going with the screen off. */
class RecordService : Service(), LocationListener, SensorEventListener {
    private var wake: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            Recorder.elapsed.value = (System.currentTimeMillis() - Recorder.startMs) / 1000.0
            handler.postDelayed(this, 200)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rec", "Recording", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "rec").setContentTitle("OBRA Essentials").setContentText("Recording a GPS run")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(1, n)

        Recorder.apply {
            fixes.clear(); baro.clear(); baro0 = null
            startMs = System.currentTimeMillis(); startNanos = SystemClock.elapsedRealtimeNanos()
            top.value = 0.0; distance.value = 0.0; trail.value = emptyList(); recording.value = true
        }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "obra:rec").apply { acquire(6 * 3600_000L) }
        getSystemService(LocationManager::class.java).requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, this, Looper.getMainLooper())
        val sm = getSystemService(SensorManager::class.java)
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        handler.post(tick)
        return START_NOT_STICKY
    }

    override fun onLocationChanged(loc: Location) {
        val r = Recorder
        val t = (loc.elapsedRealtimeNanos - r.startNanos) / 1e9
        if (t < -0.5 || (r.fixes.isNotEmpty() && t <= r.fixes.last().t)) return
        val f = GPSFix(t, loc.latitude, loc.longitude, loc.altitude, loc.accuracy.toDouble(),
            if (Build.VERSION.SDK_INT >= 26 && loc.hasVerticalAccuracy()) loc.verticalAccuracyMeters.toDouble() else -1.0,
            if (loc.hasSpeed()) loc.speed.toDouble() else -1.0,
            if (Build.VERSION.SDK_INT >= 26 && loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else if (loc.hasSpeed()) 0.5 else -1.0,
            if (loc.hasBearing()) loc.bearing.toDouble() else -1.0,
            if (Build.VERSION.SDK_INT >= 26 && loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees.toDouble() else if (loc.hasBearing()) 10.0 else -1.0)
        r.fixes.lastOrNull()?.let { p -> r.distance.value += Geo.haversine(p.lat, p.lon, f.lat, f.lon).takeIf { loc.speed > 0.5 } ?: 0.0 }
        r.fixes += f
        r.accuracy.value = f.hAcc
        r.speed.value = max(0.0, f.speed)
        r.top.value = max(r.top.value, r.speed.value)
        r.trail.value = r.trail.value + (f.lat to f.lon)
    }

    override fun onSensorChanged(e: SensorEvent) {
        val r = Recorder
        when (e.sensor.type) {
            Sensor.TYPE_PRESSURE -> {
                val alt = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, e.values[0])
                val b0 = r.baro0 ?: alt.also { r.baro0 = it }
                val t = (e.timestamp - r.startNanos) / 1e9
                if (r.baro.isEmpty() || t > r.baro.last().t) r.baro += BaroSample(t, (alt - b0).toDouble())
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                // Live g readout only (horizontal magnitude in the phone's frame).
                r.longG.value = r.longG.value * 0.9 + e.values[1] / Geo.g * 0.1
                r.latG.value = r.latG.value * 0.9 + e.values[0] / Geo.g * 0.1
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        getSystemService(LocationManager::class.java).removeUpdates(this)
        getSystemService(SensorManager::class.java).unregisterListener(this)
        wake?.release()
        super.onDestroy()
    }
}
