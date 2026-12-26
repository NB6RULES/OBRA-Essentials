package com.nb6rules.obraessentials.gps

import kotlin.math.*

data class SpeedSample(
    val t: Double, var lat: Double, var lon: Double, var alt: Double, var speed: Double,
    var longAccel: Double, var latAccel: Double, var heading: Double, var distance: Double,
    var hAcc: Double, var fused: Boolean,
)

data class GPSFix(
    val t: Double, val lat: Double, val lon: Double, val alt: Double, val hAcc: Double, val vAcc: Double,
    val speed: Double, val speedAcc: Double, val course: Double, val courseAcc: Double,
) {
    val hasSpeed get() = speed >= 0 && speedAcc >= 0 && speedAcc < 3
    val hasCourse get() = course >= 0 && courseAcc >= 0 && courseAcc < 45
}

data class BaroSample(val t: Double, val rel: Double)

data class SpeedRun(
    val id: String, var name: String, val startMs: Long, var samples: List<SpeedSample>,
    val fixes: List<GPSFix>, val imuUsed: Boolean, var notes: String = "", val baro: List<BaroSample>? = null,
    var driver: String? = null, var runType: String? = null,
) {
    val notesText get() = notes.trim()
    val driverText get() = driver?.trim().orEmpty()
    val runTypeText get() = runType?.trim().orEmpty()
}

val RUN_TYPES = listOf("Acceleration", "Skidpad", "Autocross", "Trackdrive", "Endurance", "Brake test", "Shakedown", "Practice")

enum class SpeedUnit(val label: String, val factor: Double) {
    kmh("km/h", 3.6), mph("mph", 2.2369362921), ms("m/s", 1.0);
    fun convert(v: Double) = v * factor
}

object Geo {
    const val R = 6_371_008.8
    const val g = 9.80665
    fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * R * atan2(sqrt(a), sqrt(1 - a))
    }
    fun normDeg(d: Double): Double { val r = d % 360; return if (r < 0) r + 360 else r }
    /** Bearing from point 1 to point 2, degrees from true north. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2); val dl = Math.toRadians(lon2 - lon1)
        return normDeg(Math.toDegrees(atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl))))
    }
    /** Signed smallest difference b - a in degrees (-180, 180]. */
    fun angleDiff(a: Double, b: Double): Double {
        var d = (b - a) % 360
        if (d > 180) d -= 360
        if (d <= -180) d += 360
        return d
    }
    /** Local east/north metres around an origin. */
    class LocalFrame(private val lat0: Double, private val lon0: Double) {
        private val mLat = R * PI / 180
        private val mLon = mLat * cos(lat0 * PI / 180)
        fun x(lon: Double) = (lon - lon0) * mLon
        fun y(lat: Double) = (lat - lat0) * mLat
    }
}
