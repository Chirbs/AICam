package com.smartframe.camera.ai

import kotlin.math.max
import kotlin.math.min

enum class ShotStyle(val label: String, val icon: String, val blurb: String) {
    AUTO("Auto", "✨", "AI picks the best style for what the camera sees"),
    PORTRAIT("Portrait", "🙂", "Head & shoulders, eyes on the upper third"),
    FULL_BODY("Full body", "🧍", "Whole person with pose guide"),
    SCENE_PERSON("Person + scene", "🏞️", "Person small in a beautiful place"),
    LANDSCAPE("Landscape", "🌄", "Horizon, depth layers, sharp everywhere"),
    OBJECT("Object", "📦", "Still life, product, architecture details"),
    MACRO("Macro", "🌸", "Very close-up details"),
    PET("Pets & animals", "🐕", "Eye level, lead room, fast shutter");

    val isPerson get() = this == PORTRAIT || this == FULL_BODY || this == SCENE_PERSON
}

/** Normalized rectangle (0..1 of frame width/height). */
data class NRect(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w: Float get() = r - l
    val h: Float get() = b - t
    val cx: Float get() = (l + r) / 2f
    val cy: Float get() = (t + b) / 2f
    val area: Float get() = max(0f, w) * max(0f, h)
    fun expand(k: Float): NRect = NRect(cx - w * k / 2, cy - h * k / 2, cx + w * k / 2, cy + h * k / 2)
    fun clamp(): NRect = NRect(l.coerceIn(0f, 1f), t.coerceIn(0f, 1f), r.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
    fun touchesEdge(m: Float): Boolean = l < m || t < m || r > 1f - m || b > 1f - m
    fun iou(o: NRect): Float {
        val iw = max(0f, min(r, o.r) - max(l, o.l)); val ih = max(0f, min(b, o.b) - max(t, o.t))
        val inter = iw * ih
        val u = area + o.area - inter
        return if (u <= 0f) 0f else inter / u
    }
}

enum class Joint {
    NOSE, L_SH, R_SH, L_EL, R_EL, L_WR, R_WR, L_HIP, R_HIP, L_KN, R_KN, L_AN, R_AN,
    L_EAR, R_EAR, L_EYE, R_EYE, L_IDX, R_IDX;

    fun opposite(): Joint = when (this) {
        L_SH -> R_SH; R_SH -> L_SH; L_EL -> R_EL; R_EL -> L_EL; L_WR -> R_WR; R_WR -> L_WR
        L_HIP -> R_HIP; R_HIP -> L_HIP; L_KN -> R_KN; R_KN -> L_KN; L_AN -> R_AN; R_AN -> L_AN
        L_EAR -> R_EAR; R_EAR -> L_EAR; L_EYE -> R_EYE; R_EYE -> L_EYE; L_IDX -> R_IDX; R_IDX -> L_IDX
        NOSE -> NOSE
    }
}

data class P(val x: Float, val y: Float, val conf: Float = 1f)
typealias Skeleton = Map<Joint, P>

data class FaceInfo(val box: NRect, val smile: Float?, val eyesOpen: Float?, val yaw: Float)
data class ObjInfo(val box: NRect, val label: String?)

/** Hough-lite line analysis. conv* = convergence point of the two strongest diagonals (normalized), if any. */
data class LineInfo(val convX: Float?, val convY: Float?, val diag: Float, val vert: Float, val horz: Float)
data class Symmetry(val axis: Float, val score: Float, val reflection: Boolean)
data class EyeStats(val count240: Int, val frac240: Float, val max: Int)

class LumaGrid(val y: FloatArray, val cb: FloatArray, val cr: FloatArray, val gm: FloatArray, val vg: FloatArray, val gw: Int, val gh: Int) {
    private fun range(b: NRect): IntArray {
        val x0 = (b.l * gw).toInt().coerceIn(0, gw - 1); val x1 = (b.r * gw).toInt().coerceIn(x0 + 1, gw)
        val y0 = (b.t * gh).toInt().coerceIn(0, gh - 1); val y1 = (b.b * gh).toInt().coerceIn(y0 + 1, gh)
        return intArrayOf(x0, x1, y0, y1)
    }
    fun mean(a: FloatArray, b: NRect): Float {
        val r = range(b); var s = 0f; var n = 0
        for (yy in r[2] until r[3]) for (xx in r[0] until r[1]) { s += a[yy * gw + xx]; n++ }
        return if (n > 0) s / n else 0f
    }
    /** fraction of cells in box satisfying predicate on luma */
    fun fracAbove(b: NRect, thr: Float): Float {
        val r = range(b); var c = 0; var n = 0
        for (yy in r[2] until r[3]) for (xx in r[0] until r[1]) { if (y[yy * gw + xx] >= thr) c++; n++ }
        return if (n > 0) c.toFloat() / n else 0f
    }
    /** mean of `a` in outer minus inner box (ring) */
    fun ring(a: FloatArray, inner: NRect, outer: NRect): Float {
        val ro = range(outer.clamp()); val ri = range(inner.clamp()); var s = 0f; var n = 0
        for (yy in ro[2] until ro[3]) for (xx in ro[0] until ro[1]) {
            val inside = xx >= ri[0] && xx < ri[1] && yy >= ri[2] && yy < ri[3]
            if (!inside) { s += a[yy * gw + xx]; n++ }
        }
        return if (n > 0) s / n else 0f
    }
    /** Most "interesting" region (edges + colour, slightly centre-weighted) – used when no object is detected. */
    fun salientBox(): NRect? {
        val win = 14; var best = 0f; var bx = -1; var by = -1
        var yy = 8
        while (yy + win < gh - 8) {
            var xx = 8
            while (xx + win < gw - 8) {
                var sc = 0f
                var j = 0
                while (j < win) { var i = 0
                    while (i < win) { val k = (yy + j) * gw + xx + i; sc += gm[k] + 0.6f * kotlin.math.hypot(cb[k], cr[k]); i += 2 }
                    j += 2 }
                val cx = (xx + win / 2f) / gw; val cy = (yy + win / 2f) / gh
                sc *= (1.2f - kotlin.math.hypot(cx - 0.5f, cy - 0.5f))
                if (sc > best) { best = sc; bx = xx; by = yy }
                xx += 3
            }
            yy += 3
        }
        if (bx < 0 || best < 49 * 10f) return null
        val cx = (bx + win / 2f) / gw; val cy = (by + win / 2f) / gh
        return NRect(cx - 0.15f, cy - 0.12f, cx + 0.15f, cy + 0.12f).clamp()
    }
    /** block (6x6 cells) with highest gradient energy inside box -> normalized center */
    fun sharpestSpot(b: NRect): Pair<Float, Float>? {
        val r = range(b); var best = 0f; var bx = -1; var by = -1
        var yy = r[2]
        while (yy + 5 < r[3]) {
            var xx = r[0]
            while (xx + 5 < r[1]) {
                var s = 0f
                for (j in 0 until 6) for (i in 0 until 6) s += gm[(yy + j) * gw + xx + i]
                if (s > best) { best = s; bx = xx + 3; by = yy + 3 }
                xx += 3
            }
            yy += 3
        }
        return if (bx < 0 || best < 6 * 6 * 6f) null else Pair(bx.toFloat() / gw, by.toFloat() / gh)
    }
}

data class LumaStats(
    val mean: Float, val std: Float, val clipHi: Float, val clipLo: Float, val sharp: Float,
    val horizonY: Float?, val horizonStrength: Float, val skyRich: Boolean, val centerVsEdge: Float
)

data class FrameFacts(
    val skeleton: Skeleton?, val faces: List<FaceInfo>, val objects: List<ObjInfo>, val labels: List<String>,
    val stats: LumaStats, val grid: LumaGrid, val lines: LineInfo, val sym: Symmetry,
    val eye: EyeStats?, val timeMs: Long
)

enum class Level { GOOD, TIP, WARN }
enum class Arrow { LEFT, RIGHT, UP, DOWN, CLOSER, BACK, LEVEL }

/** One piece of coaching, always tagged with the photography rule that triggered it. */
data class Advice(val rule: String, val text: String, val level: Level, val arrow: Arrow? = null)

/** Ideal placement of the subject: cx (fraction of width), top & h (fraction of frame height). */
data class TargetFrame(val cx: Float, val top: Float, val h: Float)

/** The photo we are aiming for, drawn as a little schematic. */
data class ShotIdea(
    val title: String, val caption: String, val person: TargetFrame?, val pose: PoseTemplate?,
    val subject: NRect?, val subjectLabel: String?, val horizon: Float?, val sky: Boolean
)

data class Tilt(val roll: Float, val pitch: Float, val motion: Float)
data class CamState(val focalEq: Float, val zoomAbs: Float, val zoomMin: Float, val zoomMax: Float, val flashOn: Boolean)

data class Coaching(
    val resolved: ShotStyle,
    val headline: Advice,
    val all: List<Advice>,
    val score: Int,
    val ready: Boolean,
    val target: TargetFrame? = null,
    val kind: PoseKind? = null,
    val pose: PoseTemplate? = null,
    val poseScore: Int? = null,
    val poseHint: String? = null,
    val boneErr: Map<Bone, Float> = emptyMap(),
    val poseIndex: Int = 0,
    val horizonTarget: Float? = null,
    val horizonNow: Float? = null,
    val gridPoint: Pair<Float, Float>? = null,
    val gridName: String = "",
    val subject: NRect? = null,
    val skeleton: Skeleton? = null,
    val faces: List<NRect> = emptyList(),
    val conv: Pair<Float, Float>? = null,
    val symAxis: Float? = null,
    val recZoom: Float? = null,
    val recAperture: Float? = null,
    val recEv: Int = 0,
    val recHdr: Boolean = false,
    val recFlash: Boolean = false,
    val flashOff: Boolean = false,
    val burst: Boolean = false,
    val meterPoint: Pair<Float, Float>? = null,
    val focusPoint: Pair<Float, Float>? = null,
    val rollDeg: Float = 0f,
    val idea: ShotIdea? = null,
    val subjectLabel: String = "",
    val subjectKind: String = ""
)

object Rules {
    const val THIRDS = "Rule of thirds"
    const val GOLDEN = "Golden ratio"
    const val HORIZON_TILT = "Horizon tilt 0°"
    const val VERTICALS = "Architectural verticals"
    const val LEADING = "Leading lines"
    const val LEAD_ROOM = "Negative space / lead room"
    const val EDGE = "Frame edge cleanliness"
    const val PARASITE = "Background intersections"
    const val NATURAL_FRAME = "Natural frame"
    const val SYMMETRY = "Symmetry & balance"
    const val CROP_JOINT = "Forbidden crop lines"
    const val HEADROOM = "Headroom 5–15%"
    const val EYES = "Eyes on upper third"
    const val PERSPECTIVE = "Perspective distortion"
    const val FOCAL = "Portrait focal length"
    const val PITCH = "Camera pitch"
    const val NOSE = "Nose-tip rule"
    const val HANDS = "Hand control"
    const val GROUP = "Group portrait"
    const val CHIN = "Chin & neck line"
    const val GLARE = "Eyeglass glare"
    const val CATCH = "Catchlights"
    const val LIMBS = "Limb & torso alignment"
    const val SIZE = "Subject size / distance"
    const val HORIZON_POS = "Horizon positioning"
    const val DEPTH = "Depth layering"
    const val SCALE = "Scale reference"
    const val CLIPPING = "Dynamic range / clipping"
    const val FACE_LIGHT = "Facial lighting pattern"
    const val BACKLIGHT = "Backlight handling"
    const val COLOR = "Color harmony"
    const val SKIN = "Skin colour cast"
    const val FIGURE_GROUND = "Figure-ground separation"
    const val EYE_LEVEL = "Eye-level shooting"
    const val EYE_FOCUS = "Focus on eyes"
    const val MOTION = "Motion vs freeze"
    const val FLASH = "Flash startle"
    const val ODDS = "Rule of odds"
    const val DIAGONAL = "Diagonals & tension"
    const val DECLUTTER = "Simpler background"
    const val MACRO_DOF = "Macro focal plane"
    const val POSE = "Pose guide"
    const val STEADY = "Camera steadiness"
}
