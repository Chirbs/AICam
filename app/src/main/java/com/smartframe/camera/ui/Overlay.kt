package com.smartframe.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
import com.smartframe.camera.ai.Joint
import com.smartframe.camera.ai.PoseKind
import com.smartframe.camera.ai.PoseTemplate
import com.smartframe.camera.ai.TargetFrame
import kotlin.math.abs

private val GOOD = Color(0xFF66BB6A)
private val AMBER = Color(0xFFFFCA28)
private val RED = Color(0xFFEF5350)

@androidx.compose.runtime.Composable
fun Overlay(c: Coaching?, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val g = Color.White.copy(alpha = 0.28f)
        for (i in 1..2) {
            drawLine(g, Offset(w * i / 3f, 0f), Offset(w * i / 3f, h), 1.5f)
            drawLine(g, Offset(0f, h * i / 3f), Offset(w, h * i / 3f), 1.5f)
        }
        if (c == null) return@Canvas

        // level indicator (Horizon tilt rule)
        val r = abs(c.rollDeg)
        val lc = if (r < 0.5f) GOOD else if (r < 2.5f) AMBER else RED
        val len = w * 0.18f
        rotate(-c.rollDeg, pivot = Offset(w / 2, h / 2)) {
            drawLine(lc, Offset(w / 2 - len, h / 2), Offset(w / 2 - len * 0.25f, h / 2), 5f, StrokeCap.Round)
            drawLine(lc, Offset(w / 2 + len * 0.25f, h / 2), Offset(w / 2 + len, h / 2), 5f, StrokeCap.Round)
        }

        // target silhouette + ghost pose (person styles)
        val tf = c.target; val pose = c.pose
        if (tf != null && pose != null) drawGhost(pose, tf, Color(0xFFFFE082))

        // live skeleton coloured by bone error
        c.skeleton?.let { sk ->
            for (b in Bone.values()) {
                val a = sk[b.a]; val bb = sk[b.b]
                if (a == null || bb == null || a.conf < 0.5f || bb.conf < 0.5f) continue
                val e = c.boneErr[b]
                val col = when { e == null -> Color.White.copy(alpha = 0.8f); e < 20f -> GOOD; e < 40f -> AMBER; else -> RED }
                drawLine(col, Offset(a.x * w, a.y * h), Offset(bb.x * w, bb.y * h), 6f, StrokeCap.Round)
            }
            for ((_, p) in sk) if (p.conf > 0.5f) drawCircle(Color.White, 5f, Offset(p.x * w, p.y * h))
        }

        // faces
        for (f in c.faces) drawRect(Color.White.copy(alpha = 0.35f), Offset(f.l * w, f.t * h),
            androidx.compose.ui.geometry.Size(f.w * w, f.h * h), style = Stroke(2f))

        // horizon (detected = solid, target = dashed)
        val dash = PathEffect.dashPathEffect(floatArrayOf(22f, 14f))
        c.horizonNow?.let { drawLine(Color.White.copy(alpha = 0.9f), Offset(0f, it * h), Offset(w, it * h), 3f) }
        c.horizonTarget?.let { drawLine(AMBER, Offset(0f, it * h), Offset(w, it * h), 4f, pathEffect = dash) }

        // symmetry axis
        c.symAxis?.let { drawLine(Color(0xFF4FC3F7).copy(alpha = 0.8f), Offset(it * w, 0f), Offset(it * w, h), 3f, pathEffect = dash) }

        // main subject box + nearest thirds/golden power point
        c.subject?.let { if (!c.resolved.isPerson) drawRect(Color.White.copy(alpha = 0.5f), Offset(it.l * w, it.t * h),
            androidx.compose.ui.geometry.Size(it.w * w, it.h * h), style = Stroke(3f, pathEffect = dash)) }
        c.gridPoint?.let { (x, y) ->
            drawCircle(AMBER, 26f, Offset(x * w, y * h), style = Stroke(5f))
            drawCircle(AMBER, 5f, Offset(x * w, y * h))
        }
        // convergence of leading lines
        c.conv?.let { (x, y) ->
            val o = Offset(x.coerceIn(0f, 1f) * w, y.coerceIn(0f, 1f) * h)
            drawCircle(Color(0xFF4FC3F7), 18f, o, style = Stroke(4f))
        }
        // focus aim (eyes / macro plane)
        c.focusPoint?.let { (x, y) ->
            val o = Offset(x * w, y * h); val s = 22f
            drawLine(GOOD, o + Offset(-s, 0f), o + Offset(s, 0f), 3f); drawLine(GOOD, o + Offset(0f, -s), o + Offset(0f, s), 3f)
        }

        // big direction arrow of the headline advice
        c.headline.arrow?.let { drawArrow(it, if (c.headline.level == com.smartframe.camera.ai.Level.WARN) RED else AMBER) }
    }
}

private fun DrawScope.drawGhost(t: PoseTemplate, tf: TargetFrame, color: Color) {
    val W = size.width; val H = size.height
    fun pt(j: Joint): Offset? = t.pts[j]?.let { Offset(tf.cx * W + (it.first - 0.5f) * tf.h * H, (tf.top + it.second * tf.h) * H) }
    val upper = t.kind == PoseKind.UPPER
    val limb = tf.h * H * (if (upper) 0.11f else 0.06f)
    val fill = color.copy(alpha = 0.22f)
    val nose = pt(Joint.NOSE); val ls = pt(Joint.L_SH); val rs = pt(Joint.R_SH)
    if (nose != null && ls != null && rs != null) {
        val headR = tf.h * H * (if (upper) 0.25f else 0.065f)
        val head = Offset(nose.x, nose.y - (if (upper) 0.05f else 0.004f) * tf.h * H)
        drawCircle(fill, headR, head)
        drawCircle(color.copy(alpha = 0.7f), headR, head, style = Stroke(3f))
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
    for (j in Joint.values()) pt(j)?.let { drawCircle(color, 6f, it) }
}

private fun DrawScope.drawArrow(a: Arrow, color: Color) {
    val w = size.width; val h = size.height
    val s = w * 0.07f
    val c = when (a) {
        Arrow.LEFT -> Offset(w * 0.10f, h * 0.5f); Arrow.RIGHT -> Offset(w * 0.90f, h * 0.5f)
        Arrow.UP -> Offset(w * 0.5f, h * 0.10f); Arrow.DOWN -> Offset(w * 0.5f, h * 0.90f)
        else -> return
    }
    val d = when (a) { Arrow.LEFT -> Offset(-1f, 0f); Arrow.RIGHT -> Offset(1f, 0f); Arrow.UP -> Offset(0f, -1f); else -> Offset(0f, 1f) }
    val n = Offset(-d.y, d.x)
    val tip = c + d * s; val back = c - d * s
    val col = color.copy(alpha = 0.85f)
    drawLine(col, back, tip, 10f, StrokeCap.Round)
    drawLine(col, tip, tip - d * s * 0.8f + n * s * 0.7f, 10f, StrokeCap.Round)
    drawLine(col, tip, tip - d * s * 0.8f - n * s * 0.7f, 10f, StrokeCap.Round)
}

fun arrowGlyph(a: Arrow?): String = when (a) {
    Arrow.LEFT -> "⬅"; Arrow.RIGHT -> "➡"; Arrow.UP -> "⬆"; Arrow.DOWN -> "⬇"
    Arrow.CLOSER -> "⊕"; Arrow.BACK -> "⊖"; Arrow.LEVEL -> "⟳"; null -> ""
}
