package com.nb6rules.obraessentials.cones

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.ar.core.*
import com.google.ar.core.exceptions.UnavailableException
import com.nb6rules.obraessentials.ObraTheme
import com.nb6rules.obraessentials.Share
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.hypot

/** ARCore side of [ArWorld]: anchors keep marks fixed to the ground as the map refines. */
private class CoreWorld : ArWorld {
    var session: Session? = null
    private val anchors = HashMap<String, Anchor>()
    override fun add(key: String, p: P3) {
        val s = session ?: return
        anchors[key] = s.createAnchor(Pose.makeTranslation(p.x, p.y, p.z))
    }
    override fun remove(key: String) { anchors.remove(key)?.detach() }
    override fun position(key: String) = anchors[key]?.pose?.let { P3(it.tx(), it.ty(), it.tz()) }

    fun planes() = session?.getAllTrackables(Plane::class.java)
        ?.filter { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null && it.type == Plane.Type.HORIZONTAL_UPWARD_FACING }
        ?: emptyList()

    override fun planeHeight(p: P2, guess: Float): Float? = planes()
        .filter { it.isPoseInPolygon(Pose.makeTranslation(p.x.toFloat(), it.centerPose.ty(), -p.y.toFloat())) }
        .minByOrNull { kotlin.math.abs(it.centerPose.ty() - guess) }?.centerPose?.ty()
}

class ArActivity : ComponentActivity(), GLSurfaceView.Renderer {
    companion object {
        fun start(ctx: Context, layout: Layout, resume: String? = null) {
            ctx.startActivity(Intent(ctx, ArActivity::class.java)
                .putExtra("layout", SessionStore.layoutJson(layout).toString())
                .putExtra("resume", resume))
        }
    }

    private lateinit var glView: GLSurfaceView
    private val renderer = ArRenderer()
    private val world = CoreWorld()
    private lateinit var engine: PlacementEngine
    private lateinit var sessionId: String
    private val actions = ConcurrentLinkedQueue<() -> Unit>()
    private var session: Session? = null
    private var installRequested = false
    private var askedCamera = false
    private var width = 1
    private var height = 1
    private var rotation = -1
    private var discard = false

    // Written from the GL thread; Compose snapshot state allows that.
    private val ui = ArUiState()

    private val camera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) fail("Camera access is needed for AR placement")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = intent.getStringExtra("resume")?.let { SessionStore.load(this, it) }
        val layout = saved?.layout ?: SessionStore.layoutFrom(JSONObject(intent.getStringExtra("layout")!!))
        sessionId = saved?.id ?: UUID.randomUUID().toString()
        engine = PlacementEngine(layout, world, saved?.progress ?: emptyMap(), saved?.settings ?: Settings(),
            say = { ui.say(it) }, buzz = { vibrate(it) })
        ui.settings = engine.settings
        ui.hud = Hud(statuses = layout.cones.indices.map { saved?.progress?.get(it)?.status ?: Status.pending }, done = engine.doneCount)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        glView = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@ArActivity)
        }
        val overlay = ComposeView(this).apply {
            setContent {
                ObraTheme {
                    var confirmExit by remember { mutableStateOf(false) }
                    BackHandler { confirmExit = true }
                    ArOverlay(engine.layout, engine.baseline, ui, object : ArCommands {
                        override fun run(block: PlacementEngine.() -> Unit) { actions.add { engine.block() } }
                        override fun settings(s: Settings) { ui.settings = s; actions.add { engine.settings = s } }
                        override fun save() { actions.add { saveSession(); ui.say("Saved") } }
                        override fun export() {
                            actions.add {
                                val text = engine.csv()
                                runOnUiThread { Share.file(this@ArActivity, "Cones_${engine.layout.name.replace('/', '-').replace(' ', '_')}.csv", text.toByteArray(), "text/csv") }
                            }
                        }
                        override fun exit() { confirmExit = true }
                    })
                    if (confirmExit) ExitDialog(
                        save = { actions.add { saveSession(); discard = true; runOnUiThread { finish() } } },
                        drop = { discard = true; finish() },
                        stay = { confirmExit = false })
                }
            }
        }
        setContentView(FrameLayout(this).apply { addView(glView); addView(overlay) })
    }

    private fun saveSession() {
        val progress = engine.saved()
        if (progress.isEmpty()) return
        SessionStore.save(this, SavedSession(sessionId, System.currentTimeMillis(), engine.layout, progress, engine.settings))
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun vibrate(b: Buzz) {
        val v = getSystemService(Vibrator::class.java) ?: return
        val effect = when (b) {
            Buzz.tick -> VibrationEffect.createOneShot(12, 80)
            Buzz.tap -> VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE)
            Buzz.success -> VibrationEffect.createWaveform(longArrayOf(0, 30, 60, 60), -1)
            Buzz.warning -> VibrationEffect.createWaveform(longArrayOf(0, 90, 80, 90), -1)
            Buzz.error -> VibrationEffect.createWaveform(longArrayOf(0, 60, 50, 60, 50, 60), -1)
        }
        runCatching { v.vibrate(effect) }
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!askedCamera) { askedCamera = true; camera.launch(Manifest.permission.CAMERA) }
            return
        }
        try {
            if (session == null) {
                if (ArCoreApk.getInstance().requestInstall(this, !installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true
                    return
                }
                session = Session(this).also { s ->
                    s.configure(s.config.apply {
                        planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
                        updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                        focusMode = Config.FocusMode.AUTO
                        lightEstimationMode = Config.LightEstimationMode.DISABLED
                        if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) depthMode = Config.DepthMode.AUTOMATIC
                    })
                    world.session = s
                    rotation = -1
                }
            }
            session?.resume()
        } catch (e: UnavailableException) {
            fail("This phone can't run ARCore (Google Play Services for AR)")
            return
        } catch (e: Exception) {
            fail("AR couldn't start: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        glView.onResume()
    }

    override fun onPause() {
        super.onPause()
        // Blocks until the GL thread is idle, so the engine can be used from here.
        glView.onPause()
        if (!discard) runCatching { saveSession() }
        session?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        world.session = null
        session?.close()
        session = null
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) { renderer.create() }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h; rotation = -1
        GLES20.glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        try {
            while (true) (actions.poll() ?: break).invoke()
            @Suppress("DEPRECATION")
            val r = windowManager.defaultDisplay.rotation
            if (r != rotation) { rotation = r; s.setDisplayGeometry(r, width, height) }
            s.setCameraTextureName(renderer.cameraTexture)
            val frame = s.update()
            renderer.background(frame)
            val cam = frame.camera
            ui.hasDone = engine.doneCount
            if (cam.trackingState != TrackingState.TRACKING) {
                ui.tracking = when (cam.trackingFailureReason) {
                    TrackingFailureReason.EXCESSIVE_MOTION -> "Move slower"
                    TrackingFailureReason.INSUFFICIENT_FEATURES -> "Low detail"
                    TrackingFailureReason.INSUFFICIENT_LIGHT -> "Too dark"
                    TrackingFailureReason.CAMERA_UNAVAILABLE -> "Camera busy"
                    TrackingFailureReason.BAD_STATE -> "No tracking"
                    else -> "Starting up"
                }
                ui.good = false
                ui.hud = ui.hud.copy(phase = engine.phase, target = engine.target, done = engine.doneCount, crosshairHit = false, total = null, distance = null, within = false)
                return
            }
            ui.tracking = "Tracking"
            ui.good = true
            val pose = cam.pose
            val z = pose.zAxis
            val position = P3(pose.tx(), pose.ty(), pose.tz())
            val forward = P3(-z[0], -z[1], -z[2])
            val planes = world.planes()
            val (hud, markers) = engine.update(position, forward, groundHit(frame, position, forward, planes))
            ui.hud = hud

            val view = FloatArray(16); val projection = FloatArray(16); val vp = FloatArray(16)
            cam.getViewMatrix(view, 0)
            cam.getProjectionMatrix(projection, 0, 0.05f, 200f)
            Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
            renderer.draw(vp, markers, engine.settings.toleranceCm / 100f, if (engine.settings.showGround) planes else emptyList())
        } catch (e: Exception) {
            ui.tracking = "AR error: ${e.message ?: e.javaClass.simpleName}"
            ui.good = false
        }
    }

    /** Where the crosshair meets the ground: a detected plane, else its extension, else the depth map. */
    private fun groundHit(frame: Frame, camera: P3, forward: P3, planes: List<Plane>): P3? {
        val hits = frame.hitTest(width / 2f, height / 2f)
        fun at(pose: Pose) = P3(pose.tx(), pose.ty(), pose.tz())
        hits.firstOrNull { h ->
            val t = h.trackable
            t is Plane && t.type == Plane.Type.HORIZONTAL_UPWARD_FACING && t.isPoseInPolygon(h.hitPose)
        }?.let { return at(it.hitPose) }
        if (forward.y < -0.05f) {
            // Outside the mapped polygons, extend the nearest ground plane below the camera.
            val ground = planes.filter { it.centerPose.ty() < camera.y - 0.3f }
                .minByOrNull { hypot(it.centerPose.tx() - camera.x, it.centerPose.tz() - camera.z) }
            if (ground != null) {
                val t = (ground.centerPose.ty() - camera.y) / forward.y
                if (t > 0.05f && t < 30f) return P3(camera.x + forward.x * t, ground.centerPose.ty(), camera.z + forward.z * t)
            }
        }
        return hits.firstOrNull { it.trackable is DepthPoint && it.hitPose.ty() < camera.y - 0.3f }?.let { at(it.hitPose) }
    }
}
