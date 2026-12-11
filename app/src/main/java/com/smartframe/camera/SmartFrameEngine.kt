package com.smartframe.camera

import android.content.Context
import android.os.SystemClock
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.smartframe.camera.ai.AdviceStabilizer
import com.smartframe.camera.ai.CompositionCoach
import com.smartframe.camera.ai.Display
import com.smartframe.camera.ai.Coaching
import com.smartframe.camera.ai.FrameAnalyzer
import com.smartframe.camera.ai.FrameFacts
import com.smartframe.camera.ai.ShotStyle
import com.smartframe.camera.ai.StyleResolver
import com.smartframe.camera.camera.CameraController
import com.smartframe.camera.camera.LevelSensor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

/** Glues camera + sensors + on-device analysis + coaching, and executes the automatic actions the rules ask for. */
class SmartFrameEngine(app: Context) {
    val camera = CameraController(app)
    private val sensors = LevelSensor(app)
    private val resolver = StyleResolver()
    private val coach = CompositionCoach()
    private val stabilizer = AdviceStabilizer()
    @Volatile private var pin: Pair<Float, Float>? = null
    private val exec = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val analyzer = FrameAnalyzer { onFacts(it) }

    val style = MutableStateFlow(ShotStyle.AUTO)
    val coaching = MutableStateFlow<Coaching?>(null)
    val display = MutableStateFlow<Display?>(null)
    val poseNearest = MutableStateFlow(false)
    val poseIndex = MutableStateFlow(0)
    val smartShutter = MutableStateFlow(false)
    val timerSec = MutableStateFlow(0)
    val countdown = MutableStateFlow(0)
    val toast = MutableStateFlow<String?>(null)

    private var lastResolved: ShotStyle? = null
    private var readySince = 0L
    private var lastShot = 0L
    private var lastAutoAction = 0L
    private var lastFocus: Pair<Float, Float>? = null
    private var lastFocusT = 0L

    fun attach(owner: LifecycleOwner, pv: PreviewView) {
        owner.lifecycle.addObserver(LifecycleEventObserver { _, e ->
            when (e) { Lifecycle.Event.ON_RESUME -> sensors.start(); Lifecycle.Event.ON_PAUSE -> sensors.stop(); else -> {} }
        })
        camera.start(owner, pv, analyzer, exec)
    }

    fun release() { sensors.stop(); camera.release(); analyzer.close(); exec.shutdown() }

    /** Tap = choose what to photograph (and focus there). Tapping the chosen frame again clears it. */
    fun onTap(nx: Float, ny: Float) {
        val b = display.value?.subject
        if (pin != null && b != null && nx in b.l..b.r && ny in b.t..b.b) pin = null else pin = Pair(nx, ny)
        camera.focusNorm(nx, ny)
    }

    fun nextPose(d: Int) { poseNearest.value = false; poseIndex.value = poseIndex.value + d }

    private fun onFacts(f: FrameFacts) {
        val now = SystemClock.elapsedRealtime()
        val sel = style.value
        val resolved = if (sel == ShotStyle.AUTO) resolver.resolve(f, now) else sel
        if (resolved != lastResolved) {
            lastResolved = resolved
            scope.launch { camera.applyPreset(resolved); poseIndex.value = 0 }
        }
        val c = coach.coach(resolved, f, sensors.tilt(), camera.camState(), poseNearest.value, poseIndex.value, now, pin)
        coaching.value = c
        display.value = stabilizer.update(c, now)
        if (pin != null) c.subject?.let { pin = Pair(it.cx, it.cy) }   // pinned subject follows the object
        camera.onLuma(f.stats.mean)

        // ---- automatic actions requested by rules (only in AUTO, or when the rule is a safety rule)
        val auto = sel == ShotStyle.AUTO
        if (c.flashOff && camera.flashOn.value) scope.launch { camera.setFlash(false) }                      // Flash startle rule
        if (c.burst != camera.burst.value && resolved == ShotStyle.PET) camera.burst.value = c.burst         // Motion vs freeze rule
        if (auto && now - lastAutoAction > 2500) {
            val rz = c.recZoom
            if (rz != null && c.resolved.isPerson && abs(rz - camera.zoomAbs.value) > 0.3f &&
                c.all.any { it.rule == com.smartframe.camera.ai.Rules.PERSPECTIVE }) {
                lastAutoAction = now; scope.launch { camera.setZoomAbs(rz) }                                    // Perspective distortion rule
            }
            if (c.recHdr && camera.hdrSupported.value && !camera.hdrOn.value) { lastAutoAction = now; scope.launch { camera.setHdr(true) } }   // Backlight rule
        }
        c.meterPoint?.let { m -> if (now - lastFocusT > 2500) { lastFocusT = now; scope.launch { camera.focusNorm(m.first, m.second) } } }
        c.focusPoint?.let { p ->
            val lf = lastFocus
            if (now - lastFocusT > 2500 && (lf == null || hypot(p.first - lf.first, p.second - lf.second) > 0.08f)) {
                lastFocus = p; lastFocusT = now; scope.launch { camera.focusNorm(p.first, p.second) }          // Eye focus / macro plane
            }
        }

        // ---- smart shutter: fire when every blocking rule has been satisfied for ~0.9 s
        if (smartShutter.value && c.ready) {
            if (readySince == 0L) readySince = now
            if (now - readySince > 900 && now - lastShot > 3500) { lastShot = now; readySince = 0L; scope.launch { shoot() } }
        } else readySince = 0L
    }

    private fun shoot() { camera.takePhoto { toast.value = it } }

    fun onShutter() {
        val t = timerSec.value
        if (t > 0 && countdown.value == 0) {
            scope.launch {
                for (i in t downTo 1) { countdown.value = i; delay(1000) }
                countdown.value = 0; shoot()
            }
        } else shoot()
    }
}
