package com.smartframe.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import com.smartframe.camera.ai.Arrow
import com.smartframe.camera.ai.Bone
import com.smartframe.camera.ai.Coaching
import com.smartframe.camera.ai.Display
import com.smartframe.camera.ai.Joint
import com.smartframe.camera.ai.Level
import com.smartframe.camera.ai.NRect
import com.smartframe.camera.ai.PoseKind
import com.smartframe.camera.ai.PoseTemplate
import com.smartframe.camera.ai.Rules
import com.smartframe.camera.ai.ShotIdea
import com.smartframe.camera.ai.TargetFrame
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

private val GOOD = Color(0xFF66BB6A)
private val AMBER = Color(0xFFFFCA28)
private val RED = Color(0xFFEF5350)
private val AIM = Color(0xFFFFD54F)

/** Calm overlay: only what belongs to the ONE instruction currently shown. */
@Composable
fun Overlay(c: Coaching?, d: Display?, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val dash = PathEffect.dashPathEffect(floatArrayOf(22f, 14f))
        val g = Color.White.copy(alpha = 0.15f)
        for (i in 1..2) {
            drawLine(g, Offset(w * i / 3f, 0f), Offset(w * i / 3f, h), 1.5f)
            drawLine(g, Offset(0f, h * i / 3f), Offset(w, h * i / 3f), 1.5f)
        }
        if (c == null || d == null) return@Canvas
        val sh = d.shown
        val rule = sh?.rule

        // level line only while the "keep it straight" instruction is shown
        if (rule == Rules.HORIZON_TILT) {
            val r = abs(c.rollDeg)
            val lc = if (r < 0.5f) GOOD else if (r < 2.5f) AMBER else RED
            val len = w * 0.22f
            rotate(-c.rollDeg, pivot = Offset(w / 2, h / 2)) {
                drawLine(lc, Offset(w / 2 - len, h / 2), Offset(w / 2 + len, h / 2), 6f, StrokeCap.Round)
            }
            drawLine(Color.White.copy(alpha = 0.5f), Offset(w / 2 - len, h / 2), Offset(w / 2 + len, h / 2), 2f)
        }

        // person: target silhouette to step into
        val tf = c.target; val pose = c.pose
        if (tf != null && pose != null) drawGhost(pose, tf, Color(0xFFFFE082))
        if (rule == Rules.POSE) c.skeleton?.let { sk ->
            for (b in Bone.values()) {
                val a = sk[b.a]; val bb = sk[b.b]
                if (a == null || bb == null || a.conf < 0.5f || bb.conf < 0.5f) continue
                val e = c.boneErr[b]
                val col = when { e == null -> Color.White; e < 20f -> GOOD; e < 40f -> AMBER; else -> RED }
                drawLine(col, Offset(a.x * w, a.y * h), Offset(bb.x * w, bb.y * h), 7f, StrokeCap.Round)
            }
        }

        // object / scene: frame around what to aim at + dashed frame where it should end up
        val sub = d.subject
        if (sub != null && !c.resolved.isPerson) {
            val ideal = d.idea?.subject
            val close = ideal != null && hypot(sub.cx - ideal.cx, sub.cy - ideal.cy) < 0.05f
            brackets(sub, if (close) GOOD else AIM, w, h)
            if (ideal != null && !close) {
                drawRoundRect(GOOD, Offset(ideal.l * w, ideal.t * h), Size(ideal.w * w, ideal.h * h), CornerRadius(18f), style = Stroke(5f, pathEffect = dash))
                drawLine(GOOD.copy(alpha = 0.9f), Offset(sub.cx * w, sub.cy * h), Offset(ideal.cx * w, ideal.cy * h), 4f, StrokeCap.Round, pathEffect = dash)
                drawCircle(GOOD, 9f, Offset(ideal.cx * w, ideal.cy * h))
            }
        }

        // extra guides, one at a time
        when (rule) {
            Rules.HORIZON_POS -> {
                c.horizonNow?.let { drawLine(Color.White, Offset(0f, it * h), Offset(w, it * h), 3f) }
                c.horizonTarget?.let { drawLine(AMBER, Offset(0f, it * h), Offset(w, it * h), 6f, pathEffect = dash) }
            }
            Rules.SYMMETRY -> c.symAxis?.let { drawLine(Color(0xFF4FC3F7), Offset(it * w, 0f), Offset(it * w, h), 4f, pathEffect = dash) }
            Rules.LEADING -> c.conv?.let { (x, y) -> drawCircle(Color(0xFF4FC3F7), 22f, Offset(x.coerceIn(0f, 1f) * w, y.coerceIn(0f, 1f) * h), style = Stroke(5f)) }
            Rules.THIRDS, Rules.GOLDEN -> c.gridPoint?.let { (x, y) -> drawCircle(AMBER, 24f, Offset(x * w, y * h), style = Stroke(5f)) }
        }

        // the one big arrow
        sh?.arrow?.let { drawArrow(it, if (sh.level == Level.WARN) RED else AMBER) }
    }
}

private fun DrawScope.brackets(r: NRect, color: Color, w: Float, h: Float) {
    val l = r.l * w; val t = r.t * h; val rr = r.r * w; val b = r.b * h
    val k = min(rr - l, b - t) * 0.28f
    val sw = 8f
    fun ln(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color, Offset(x1, y1), Offset(x2, y2), sw, StrokeCap.Round)
    ln(l, t, l + k, t); ln(l, t, l, t + k)
    ln(rr, t, rr - k, t); ln(rr, t, rr, t + k)
    ln(l, b, l + k, b); ln(l, b, l, b - k)
    ln(rr, b, rr - k, b); ln(rr, b, rr, b - k)
}

/** Schematic of the photo we are aiming for (also used as the small preview). */
@Composable
fun IdeaCanvas(idea: ShotIdea, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val hz = idea.horizon
        if (hz != null) {
            drawRect(if (idea.sky) Color(0xFF90CAF9) else Color(0xFFB0BEC5), Offset(0f, 0f), Size(w, hz * h))
            drawRect(Color(0xFF6D8B5E), Offset(0f, hz * h), Size(w, h - hz * h))
        } else drawRect(Color(0xFF455A64))
        val g = Color.White.copy(alpha = 0.35f)
        for (i in 1..2) {
            drawLine(g, Offset(w * i / 3f, 0f), Offset(w * i / 3f, h), 1.5f)
            drawLine(g, Offset(0f, h * i / 3f), Offset(w, h * i / 3f), 1.5f)
        }
        val tf = idea.person; val pose = idea.pose
        if (tf != null && pose != null) drawGhost(pose, tf, Color.White, fillAlpha = 0.85f)
        idea.subject?.let { s ->
            drawRoundRect(AIM.copy(alpha = 0.9f), Offset(s.l * w, s.t * h), Size(s.w * w, s.h * h), CornerRadius(14f))
            drawRoundRect(Color.White, Offset(s.l * w, s.t * h), Size(s.w * w, s.h * h), CornerRadius(14f), style = Stroke(4f))
        }
    }
}

internal fun DrawScope.drawGhost(t: PoseTemplate, tf: TargetFrame, color: Color, fillAlpha: Float = 0.22f) {
    val W = size.width; val H = size.height
    fun pt(j: Joint): Offset? = t.pts[j]?.let { Offset(tf.cx * W + (it.first - 0.5f) * tf.h * H, (tf.top + it.second * tf.h) * H) }
    val upper = t.kind == PoseKind.UPPER
    val limb = tf.h * H * (if (upper) 0.11f else 0.06f)
    val fill = color.copy(alpha = fillAlpha)
    val nose = pt(Joint.NOSE); val ls = pt(Joint.L_SH); val rs = pt(Joint.R_SH)
    if (nose != null && ls != null && rs != null) {
        val headR = tf.h * H * (if (upper) 0.25f else 0.065f)
        val head = Offset(nose.x, nose.y - (if (upper) 0.05f else 0.004f) * tf.h * H)
        drawCircle(fill, headR, head)
        drawCircle(color.copy(alpha = 0.8f), headR, head, style = Stroke(3f))
        val path = Path()
        path.moveTo(ls.x, ls.y)
        path.lineTo(rs.x, rs.y)
        val lh = pt(Joint.L_HIP); val rh = pt(Joint.R_HIP)
        if (!upper && lh != null && rh != null) { path.lineTo(rh.x, rh.y); path.lineTo(lh.x, lh.y) }
        else { val by = (tf.top + tf.h) * H; path.lineTo(rs.x, by); path.lineTo(ls.x, by) }
        path.close()
        drawPath(path, fill)
        drawLine(fill, head, Offset((ls.x + rs.x) / 2, (ls.y + rs.y) / 2), limb * 0.7f, StrokeCap.Round)
    }
    for (b in Bone.values()) {
        if (b == Bone.HEAD_L || b == Bone.HEAD_R) continue
        val a = pt(b.a); val c = pt(b.b)
        if (a == null || c == null) continue
        if (b != Bone.SHOULDERS) drawLine(fill, a, c, limb, StrokeCap.Round)
        drawLine(color.copy(alpha = 0.9f), a, c, 4f, StrokeCap.Round)
    }
}

private fun DrawScope.drawArrow(a: Arrow, color: Color) {
    val w = size.width; val h = size.height
    val s = w * 0.07f
    val c = when (a) {
        Arrow.LEFT -> Offset(w * 0.10f, h * 0.5f); Arrow.RIGHT -> Offset(w * 0.90f, h * 0.5f)
        Arrow.UP -> Offset(w * 0.5f, h * 0.18f); Arrow.DOWN -> Offset(w * 0.5f, h * 0.82f)
        else -> return
    }
    val d = when (a) { Arrow.LEFT -> Offset(-1f, 0f); Arrow.RIGHT -> Offset(1f, 0f); Arrow.UP -> Offset(0f, -1f); else -> Offset(0f, 1f) }
    val n = Offset(-d.y, d.x)
    val tip = c + d * s; val back = c - d * s
    val col = color.copy(alpha = 0.9f)
    drawLine(col, back, tip, 12f, StrokeCap.Round)
    drawLine(col, tip, tip - d * s * 0.8f + n * s * 0.7f, 12f, StrokeCap.Round)
    drawLine(col, tip, tip - d * s * 0.8f - n * s * 0.7f, 12f, StrokeCap.Round)
}

fun arrowGlyph(a: Arrow?): String = when (a) {
    Arrow.LEFT -> "⬅"; Arrow.RIGHT -> "➡"; Arrow.UP -> "⬆"; Arrow.DOWN -> "⬇"
    Arrow.CLOSER -> "⊕"; Arrow.BACK -> "⊖"; Arrow.LEVEL -> "⟳"; null -> ""
}
