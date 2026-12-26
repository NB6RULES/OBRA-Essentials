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
    val imu = mutableStateOf<ImuState>(ImuState.Off)

    internal var startMs = 0L
    internal var startNanos = 0L
    internal var engine: FusionEngine? = null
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

    fun useImu(ctx: Context) = ctx.getSharedPreferences("gps", 0).getBoolean("useImu", true)

    fun stop(ctx: Context, save: Boolean): SpeedRun? {
        ctx.stopService(Intent(ctx, RecordService::class.java))
        recording.value = false
        val e = engine ?: return null
        engine = null
        imu.value = ImuState.Off
        if (!save) return null
        val samples = e.finalizeRun()
        if (samples.size < 2) return null
        val name = "Run · " + SimpleDateFormat("d MMM HH:mm", Locale.UK).format(Date(startMs))
        val run = SpeedRun(UUID.randomUUID().toString().uppercase(), name, startMs, samples, e.fixes.toList(), e.useIMU,
            baro = e.baro.toList().ifEmpty { null })
        RunStore.save(run)
        return run
    }
}

/** Foreground service so recording keeps going with the screen off. */
class RecordService : Service(), LocationListener, SensorEventListener {
    private var wake: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private var gravity: V3? = null
    private var rotation = V3(0.0, 0.0, 0.0)
    private val tick = object : Runnable {
        override fun run() {
            val r = Recorder
            r.elapsed.value = (System.currentTimeMillis() - r.startMs) / 1000.0
            r.engine?.let { e ->
                r.speed.value = e.liveSpeed; r.top.value = e.topSpeed; r.distance.value = e.liveDistance
                r.longG.value = e.liveLongAccel / Geo.g; r.latG.value = e.liveLatAccel / Geo.g
                r.imu.value = e.state
            }
            handler.postDelayed(this, 100)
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

        val sm = getSystemService(SensorManager::class.java)
        val motion = listOf(Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_GRAVITY, Sensor.TYPE_GYROSCOPE).map { sm.getDefaultSensor(it) }
        val fuse = Recorder.useImu(this) && motion.all { it != null }
        Recorder.apply {
            engine = FusionEngine(fuse); baro0 = null; imu.value = engine!!.state
            startMs = System.currentTimeMillis(); startNanos = SystemClock.elapsedRealtimeNanos()
            top.value = 0.0; distance.value = 0.0; trail.value = emptyList(); recording.value = true
        }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "obra:rec").apply { acquire(6 * 3600_000L) }
        getSystemService(LocationManager::class.java).requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, this, Looper.getMainLooper())
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        if (fuse) motion.forEach { sm.registerListener(this, it, 10_000) }   // 100 Hz
        handler.post(tick)
        return START_NOT_STICKY
    }

    override fun onLocationChanged(loc: Location) {
        val r = Recorder
        val t = (loc.elapsedRealtimeNanos - r.startNanos) / 1e9
        val e = r.engine ?: return
        if (t < -0.5) return
        val f = GPSFix(t, loc.latitude, loc.longitude, loc.altitude, loc.accuracy.toDouble(),
            if (Build.VERSION.SDK_INT >= 26 && loc.hasVerticalAccuracy()) loc.verticalAccuracyMeters.toDouble() else -1.0,
            if (loc.hasSpeed()) loc.speed.toDouble() else -1.0,
            if (Build.VERSION.SDK_INT >= 26 && loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else if (loc.hasSpeed()) 0.5 else -1.0,
            if (loc.hasBearing()) loc.bearing.toDouble() else -1.0,
            if (Build.VERSION.SDK_INT >= 26 && loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees.toDouble() else if (loc.hasBearing()) 10.0 else -1.0)
        r.accuracy.value = f.hAcc
        val before = e.fixes.size
        e.addFix(f)
        if (e.fixes.size > before) r.trail.value = r.trail.value + (f.lat to f.lon)
    }

    override fun onSensorChanged(e: SensorEvent) {
        val r = Recorder
        val engine = r.engine ?: return
        val t = (e.timestamp - r.startNanos) / 1e9
        fun v3() = V3(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
        when (e.sensor.type) {
            Sensor.TYPE_PRESSURE -> {
                val alt = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, e.values[0])
                val b0 = r.baro0 ?: alt.also { r.baro0 = it }
                engine.addBaro(t, (alt - b0).toDouble())
            }
            // Android's gravity vector points up; the engine wants it pointing down, in g.
            Sensor.TYPE_GRAVITY -> gravity = v3() * (-1 / Geo.g)
            Sensor.TYPE_GYROSCOPE -> rotation = v3()
            Sensor.TYPE_LINEAR_ACCELERATION -> gravity?.let { engine.addMotion(t, it, v3() * (1 / Geo.g), rotation) }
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
