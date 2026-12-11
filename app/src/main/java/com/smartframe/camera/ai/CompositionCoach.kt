package com.smartframe.camera.ai

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * The "photographer brain". Every Advice it emits carries the name of the composition / portrait / landscape /
 * light / pet rule that produced it, so the user always sees WHY something is suggested.
 */
class CompositionCoach {
    private val aspect = 0.75f                      // frame width / height (4:3 portrait)
    private var autoPose: PoseTemplate? = null
    private var autoSince = 0L
    private var prevC: Pair<Float, Float>? = null
    private var prevT = 0L
    private var vx = 0f
    private var vy = 0f
    private var sceneLeft = true

    // ------------------------------------------------------------------ output builder
    private class Out(val style: ShotStyle) {
        val adv = ArrayList<Advice>()
        var target: TargetFrame? = null; var kind: PoseKind? = null
        var pose: PoseTemplate? = null; var poseScore: Int? = null; var poseHint: String? = null
        var boneErr: Map<Bone, Float> = emptyMap(); var poseIdx = 0
        var hTarget: Float? = null; var hNow: Float? = null
        var gridPt: Pair<Float, Float>? = null; var gridName = ""
        var subject: NRect? = null; var conv: Pair<Float, Float>? = null; var symAxis: Float? = null
        var recZoom: Float? = null; var recAperture: Float? = null; var recEv = 0
        var recHdr = false; var recFlash = false; var flashOff = false; var burst = false
        var meter: Pair<Float, Float>? = null; var focus: Pair<Float, Float>? = null
        var pin: Pair<Float, Float>? = null; var subjectLabel = ""; var subjectKind = ""
        fun warn(rule: String, text: String, a: Arrow? = null) { adv.add(Advice(rule, text, Level.WARN, a)) }
        fun tip(rule: String, text: String, a: Arrow? = null) { adv.add(Advice(rule, text, Level.TIP, a)) }
        fun good(rule: String, text: String) { adv.add(Advice(rule, text, Level.GOOD)) }
    }

    private fun pc(x: Float) = "${(x * 100).roundToInt()}%"
    private fun d1(x: Float) = "%.1f".format(x)
    private fun panArrow(dx: Float) = if (dx > 0) Arrow.RIGHT else Arrow.LEFT      // subject too far right -> pan phone right
    private fun tiltArrow(dy: Float) = if (dy < 0) Arrow.UP else Arrow.DOWN         // subject too high -> tilt phone up

    // ------------------------------------------------------------------ entry point
    fun coach(style: ShotStyle, f: FrameFacts, tilt: Tilt, cam: CamState, nearest: Boolean, poseIdx: Int, now: Long, pin: Pair<Float, Float>? = null): Coaching {
        val o = Out(style)
        o.pin = pin
        o.recZoom = StylePresets.zoom(style, cam.zoomMin, cam.zoomMax)
        o.recAperture = StylePresets.aperture(style)
        common(style, f, tilt, o)
        if (style.isPerson) person(style, f, tilt, cam, o, nearest, poseIdx, now)
        else scene(style, f, tilt, cam, o, now)

        val warns = o.adv.filter { it.level == Level.WARN }
        val tips = o.adv.filter { it.level == Level.TIP }
        val goods = o.adv.filter { it.level == Level.GOOD }
        val ordered = warns + tips + goods
        val headline = warns.firstOrNull() ?: tips.firstOrNull()
            ?: Advice("All rules satisfied", "Perfect — take the shot!", Level.GOOD)
        var score = (100 - 18 * warns.size - 5 * tips.size).coerceIn(0, 100)
        val ps = o.poseScore
        if (ps != null) score = (score * 0.6f + ps * 0.4f).roundToInt()
        val ready = warns.isEmpty() && (ps == null || ps >= 70) && tilt.motion < 0.5f
        val sk = f.skeleton
        return Coaching(
            resolved = style, headline = headline, all = ordered, score = score, ready = ready,
            target = o.target, kind = o.kind, pose = o.pose, poseScore = o.poseScore, poseHint = o.poseHint,
            boneErr = o.boneErr, poseIndex = o.poseIdx, horizonTarget = o.hTarget, horizonNow = o.hNow,
            gridPoint = o.gridPt, gridName = o.gridName, subject = o.subject, skeleton = sk,
            faces = f.faces.map { it.box }, conv = o.conv, symAxis = o.symAxis,
            recZoom = o.recZoom, recAperture = o.recAperture, recEv = o.recEv, recHdr = o.recHdr,
            recFlash = o.recFlash, flashOff = o.flashOff, burst = o.burst, meterPoint = o.meter,
            focusPoint = o.focus, rollDeg = tilt.roll,
            idea = makeIdea(style, o, f), subjectLabel = o.subjectLabel, subjectKind = o.subjectKind
        )
    }

    // ------------------------------------------------------------------ rules that apply to every style
    private fun common(style: ShotStyle, f: FrameFacts, tilt: Tilt, o: Out) {
        val st = f.stats; val g = f.grid
        // Horizon tilt: 0° ± 0.5°, intentional Dutch angle (>15°) is respected
        val r = abs(tilt.roll)
        if (abs(tilt.pitch) < 60f) {
            val warnAt = if (style.isPerson) 2.5f else 1.5f
            when {
                r in 15f..75f -> o.good(Rules.HORIZON_TILT, "Dutch angle (${d1(r)}°) recognised — treated as intentional")
                r > warnAt -> o.warn(Rules.HORIZON_TILT, "Phone tilted ${d1(r)}° — level it to 0° (±0.5°)", Arrow.LEVEL)
                r > 0.5f -> o.tip(Rules.HORIZON_TILT, "Almost level: ${d1(r)}° off, aim for ±0.5°", Arrow.LEVEL)
                else -> o.good(Rules.HORIZON_TILT, "Level within ±0.5° ✓")
            }
        }
        if (tilt.motion > 0.6f) o.tip(Rules.STEADY, "Camera is moving — brace your elbows and exhale before shooting")

        // Dynamic range / clipping
        if (st.clipHi > 0.12f) {
            o.recEv = -1
            o.tip(Rules.CLIPPING, "${pc(st.clipHi)} of pixels are pure white — exposure −1 EV (tap the bright area to meter)")
        } else if (st.clipLo > 0.30f && st.mean < 70f) {
            o.recEv = 1
            o.tip(Rules.CLIPPING, "${pc(st.clipLo)} crushed black — exposure +1 EV or add light (ignore for an intentional silhouette)")
        }

        // Colour harmony from the chroma plane
        harmony(g)?.let { (lvl, txt) -> if (lvl == Level.GOOD) o.good(Rules.COLOR, txt) else o.tip(Rules.COLOR, txt) }

        // Natural frame: bright subject area surrounded by a clearly darker rim (arch / window / branches)
        if (st.centerVsEdge > 1.5f && st.mean < 140f) o.good(Rules.NATURAL_FRAME, "Subject is framed by a darker surround (arch/window/branches) ✓")

        if (!style.isPerson) {
            // Symmetry: axis must sit on the frame centre within 1–2 %
            val s = f.sym
            if (s.score < 12f && st.std > 25f) {
                o.symAxis = s.axis
                val off = s.axis - 0.5f
                if (abs(off) <= 0.02f) o.good(Rules.SYMMETRY, "Symmetry axis centred (${pc(s.axis)}) ✓")
                else o.tip(Rules.SYMMETRY, "Symmetrical scene: axis at ${pc(s.axis)} — centre it (within 2%)", if (off < 0) Arrow.LEFT else Arrow.RIGHT)
            }
            // Diagonals vs horizontals
            val ln = f.lines
            if (ln.diag > 0.35f) o.good(Rules.DIAGONAL, "Strong diagonals (${pc(ln.diag)}) → dynamic, energetic image")
            else if (ln.horz + ln.vert > 0.6f) o.good(Rules.DIAGONAL, "Mostly horizontals/verticals → calm, stable mood")
        }
    }

    private fun harmony(g: LumaGrid): Pair<Level, String>? {
        val bins = 12; val h = FloatArray(bins); var tot = 0f
        for (i in g.cb.indices) {
            val mag = hypot(g.cb[i], g.cr[i])
            if (mag < 14f) continue
            var a = Math.toDegrees(atan2(g.cr[i].toDouble(), g.cb[i].toDouble()))
            if (a < 0) a += 360.0
            h[((a / 30.0).toInt()) % bins] += mag; tot += mag
        }
        if (tot < 400f) return null
        fun name(b: Int): String = when ((b * 30 + 15) / 45 % 8) {
            0 -> "blue"; 1 -> "violet"; 2 -> "red"; 3 -> "orange"; 4 -> "yellow"; 5 -> "lime"; 6 -> "green"; else -> "cyan"
        }
        val t1 = h.indices.maxByOrNull { h[it] } ?: return null
        if (h[t1] / tot < 0.2f) return null
        fun dist(a: Int, b: Int): Int { val d = abs(a - b); return min(d, bins - d) }
        val t2 = h.indices.filter { dist(it, t1) >= 2 }.maxByOrNull { h[it] }
        val near = h[t1] + h[(t1 + 1) % bins] + h[(t1 + bins - 1) % bins]
        if (t2 != null && h[t2] / tot > 0.2f && dist(t1, t2) in 5..7)
            return Level.GOOD to "Complementary pair: ${name(t1)} ↔ ${name(t2)} ✓"
        if (near / tot > 0.75f) return Level.GOOD to "Analogous palette (${name(t1)} family) ✓"
        if (h.count { it / tot > 0.1f } >= 4) return Level.TIP to "Too many competing colours — crop or reframe to 2–3 hues"
        return null
    }

    // ------------------------------------------------------------------ figure-ground
    private fun separation(g: LumaGrid, box: NRect): Triple<Float, Float, Float> {
        val outer = box.expand(1.8f).clamp()
        val dL = abs(g.mean(g.y, box) - g.ring(g.y, box, outer)) / 60f
        val dC = hypot(g.mean(g.cb, box) - g.ring(g.cb, box, outer), g.mean(g.cr, box) - g.ring(g.cr, box, outer)) / 25f
        val inG = g.mean(g.gm, box); val outG = g.ring(g.gm, box, outer)
        val dS = abs(inG - outG) / max(6f, max(inG, outG))
        return Triple(dL, dC, dS)
    }

    private fun figureGround(g: LumaGrid, box: NRect, o: Out) {
        val (dl, dc, ds) = separation(g, box)
        val s = max(dl, max(dc, ds))
        if (s < 0.35f) o.tip(Rules.FIGURE_GROUND, "Subject blends into the background (light/colour/sharpness all similar) — move them away from the backdrop, change angle or open the aperture for bokeh")
        else {
            val how = if (ds >= dl && ds >= dc) "sharpness (bokeh)" else if (dc >= dl) "colour" else "brightness"
            o.good(Rules.FIGURE_GROUND, "Subject separates from background by $how ✓")
        }
        val clutter = g.ring(g.gm, box, NRect(0f, 0f, 1f, 1f))
        if (clutter > 12f) o.tip(Rules.DECLUTTER, "Busy background behind the subject — change angle, step sideways or use a wider aperture")
    }

    // ------------------------------------------------------------------ grids: thirds + golden ratio
    private fun gridPlacement(subject: NRect, o: Out, severeAt: Float = 0.14f) {
        val xs = floatArrayOf(1f / 3f, 2f / 3f, 0.382f, 0.618f)
        var best: Triple<Float, Float, Boolean>? = null; var bd = 9f
        for (xi in xs.indices) for (yi in xs.indices) {
            val thirds = xi < 2 && yi < 2
            val golden = xi >= 2 && yi >= 2
            if (!thirds && !golden) continue
            val d = hypot(subject.cx - xs[xi], subject.cy - xs[yi])
            if (d < bd) { bd = d; best = Triple(xs[xi], xs[yi], thirds) }
        }
        val b = best ?: return
        o.gridPt = Pair(b.first, b.second)
        val rule = if (b.third) Rules.THIRDS else Rules.GOLDEN
        o.gridName = rule
        val dx = subject.cx - b.first; val dy = subject.cy - b.second
        if (bd < 0.05f) o.good(rule, "Subject sits on a ${if (b.third) "third" else "golden"}-ratio power point ✓")
        else {
            val horizontal = abs(dx) >= abs(dy)
            val txt = "Centre of mass is ${pc(bd)} from the nearest ${if (b.third) "thirds" else "golden-ratio"} intersection"
            val arrow = if (horizontal) panArrow(dx) else tiltArrow(dy)
            if (bd > severeAt) o.warn(rule, txt, arrow) else o.tip(rule, txt, arrow)
        }
    }

    // ------------------------------------------------------------------ PERSON styles
    private class Fig(
        val top: Float, val bottom: Float, val hasLegs: Boolean, val cx: Float, val shoulderW: Float?,
        val eyeY: Float?, val headH: Float?, val minX: Float, val maxX: Float
    )

    private fun figure(sk: Skeleton?, face: FaceInfo?): Fig? {
        if (sk == null && face == null) return null
        val vis = sk?.filterValues { it.conf > 0.5f } ?: emptyMap()
        val nose = vis[Joint.NOSE]; val ls = vis[Joint.L_SH]; val rs = vis[Joint.R_SH]
        val shMidY = if (ls != null && rs != null) (ls.y + rs.y) / 2f else (ls?.y ?: rs?.y)
        val eyes = listOfNotNull(vis[Joint.L_EYE], vis[Joint.R_EYE])
        val eyeY = if (eyes.isNotEmpty()) eyes.map { it.y }.average().toFloat() else face?.let { it.box.t + 0.25f * it.box.h }
        val headH = if (face != null) face.box.h / 0.72f else if (nose != null && shMidY != null) (shMidY - nose.y) / 0.75f else null
        val headTop = when {
            face != null -> face.box.t - 0.28f * face.box.h
            nose != null && headH != null -> nose.y - 0.62f * headH
            else -> vis.values.minOfOrNull { it.y } ?: return null
        }
        val ankles = listOfNotNull(vis[Joint.L_AN], vis[Joint.R_AN])
        val hasLegs = ankles.isNotEmpty()
        val bottom = if (hasLegs) ankles.maxOf { it.y } + 0.03f else (vis.values.maxOfOrNull { it.y } ?: face!!.box.b)
        val xs = vis.values.map { it.x }.ifEmpty { listOf(face!!.box.l, face.box.r) }
        val torso = listOfNotNull(ls, rs, vis[Joint.L_HIP], vis[Joint.R_HIP]).map { it.x }
        val cx = if (torso.isNotEmpty()) torso.average().toFloat() else nose?.x ?: face!!.box.cx
        val sw = if (ls != null && rs != null) abs(ls.x - rs.x) * aspect else null
        return Fig(headTop, bottom, hasLegs, cx, sw, eyeY, headH, xs.min(), xs.max())
    }

    private fun person(style: ShotStyle, f: FrameFacts, tilt: Tilt, cam: CamState, o: Out, nearest: Boolean, poseIdx: Int, now: Long) {
        val sk = f.skeleton; val st = f.stats; val g = f.grid
        val face = f.faces.maxByOrNull { it.box.area }
        val fig = figure(sk, face)
        if (fig != null) { if (fig.cx < 0.40f) sceneLeft = true else if (fig.cx > 0.60f) sceneLeft = false }
        val tf = when (style) {
            ShotStyle.PORTRAIT -> TargetFrame(0.5f, 0.10f, 0.90f)
            ShotStyle.FULL_BODY -> TargetFrame(0.5f, 0.08f, 0.84f)
            else -> TargetFrame(if (sceneLeft) 0.33f else 0.67f, 0.33f, 0.45f)
        }
        o.target = tf
        o.kind = if (style == ShotStyle.PORTRAIT) PoseKind.UPPER else PoseKind.FULL
        val groupShot = f.faces.size >= 2

        // ---- pose guide (suggested list or "match me" nearest pose)
        if (!groupShot) {
            val list = PoseLibrary.forStyle(style)
            var idx = poseIdx.mod(list.size)
            if (nearest && sk != null) {
                val scores = list.map { PoseMatcher.evaluate(sk, it, aspect)?.score ?: -1 }
                val bi = scores.indices.maxByOrNull { scores[it] } ?: 0
                val cur = list.indexOfFirst { it.name == autoPose?.name }
                if (cur < 0 || (bi != cur && scores[bi] > scores[cur] + 10 && now - autoSince > 1500)) {
                    autoPose = list[bi]; autoSince = now
                }
                idx = list.indexOfFirst { it.name == autoPose?.name }.coerceAtLeast(0)
            }
            o.poseIdx = idx
            val tpl = list[idx]
            val m = sk?.let { PoseMatcher.evaluate(it, tpl, aspect) }
            o.pose = m?.template ?: tpl; o.poseScore = m?.score; o.poseHint = m?.hint; o.boneErr = m?.boneErr ?: emptyMap()
            if (m != null && m.hint != null && m.score < 75) o.tip(Rules.POSE, "${tpl.name}: ${m.hint}")
            else if (m != null && m.score >= 85) o.good(Rules.POSE, "“${tpl.name}” matched (${m.score}%) ✓")
        }

        if (fig == null) { o.warn("Subject detection", "No person found — point the camera at your subject"); return }
        o.subject = NRect(fig.minX, fig.top, fig.maxX, fig.bottom).clamp()

        // ---- Forbidden crop lines (frame cutting through a joint)
        if (sk != null) {
            val tol = ((fig.shoulderW ?: 0.2f) * 0.35f).coerceIn(0.035f, 0.09f)
            val cands = ArrayList<Pair<String, Float>>()
            fun add(n: String, j: Joint, minConf: Float = 0.25f) { sk[j]?.let { if (it.conf > minConf) cands.add(n to it.y) } }
            add("ankles", Joint.L_AN); add("ankles", Joint.R_AN); add("knees", Joint.L_KN); add("knees", Joint.R_KN)
            add("hips", Joint.L_HIP); add("hips", Joint.R_HIP); add("elbows", Joint.L_EL); add("elbows", Joint.R_EL)
            add("wrists", Joint.L_WR); add("wrists", Joint.R_WR)
            val hipY = listOfNotNull(sk[Joint.L_HIP]?.y, sk[Joint.R_HIP]?.y).average().toFloat()
            val shY = listOfNotNull(sk[Joint.L_SH]?.y, sk[Joint.R_SH]?.y).average().toFloat()
            if (!hipY.isNaN() && !shY.isNaN()) cands.add("waist" to (hipY - 0.25f * (hipY - shY)))
            val noseY = sk[Joint.NOSE]?.y
            if (noseY != null && !shY.isNaN()) cands.add("neck" to (noseY + 0.62f * (shY - noseY)))
            val cut = cands.filter { abs(it.second - 1f) < tol }.maxByOrNull { it.second }
            if (cut != null) {
                o.warn(Rules.CROP_JOINT, "Frame edge cuts through the ${cut.first}. Crop mid-segment instead (chest, mid-thigh, mid-forearm): tilt down to include more, or step closer/zoom in to crop higher", Arrow.DOWN)
            } else if (style != ShotStyle.SCENE_PERSON) o.good(Rules.CROP_JOINT, "No joint is cut by the frame ✓")
            // hands cut at the sides
            val wristEdge = listOf(Joint.L_WR, Joint.R_WR).mapNotNull { sk[it] }.any { it.conf > 0.5f && (it.x < 0.025f || it.x > 0.975f || it.y > 0.965f) }
            if (wristEdge) o.tip(Rules.HANDS, "A hand is cut by the frame edge — bring hands inside or crop higher")
            // giant-hand (hand pointed at the lens)
            for ((e, w, i) in listOf(Triple(Joint.L_EL, Joint.L_WR, Joint.L_IDX), Triple(Joint.R_EL, Joint.R_WR, Joint.R_IDX))) {
                val pe = sk[e]; val pw = sk[w]; val pi = sk[i]
                if (pe != null && pw != null && pi != null && pe.conf > 0.5f && pw.conf > 0.5f && pi.conf > 0.5f) {
                    val fore = hypot((pe.x - pw.x) * aspect, pe.y - pw.y); val hand = hypot((pw.x - pi.x) * aspect, pw.y - pi.y)
                    if (fore > 0.04f && hand < 0.28f * fore) { o.warn(Rules.HANDS, "A hand points at the lens (giant-hand effect) — turn the palm sideways or lower it"); break }
                }
            }
            // limbs merging into the torso
            if (style != ShotStyle.PORTRAIT) {
                val ls = sk[Joint.L_SH]; val rs = sk[Joint.R_SH]
                if (ls != null && rs != null && ls.conf > 0.5f && rs.conf > 0.5f) {
                    val x0 = min(ls.x, rs.x); val x1 = max(ls.x, rs.x)
                    val hipYY = if (!hipY.isNaN()) hipY else ls.y + 0.3f
                    val merged = listOf(Joint.L_WR, Joint.R_WR).mapNotNull { sk[it] }
                        .count { it.conf > 0.5f && it.x in x0..x1 && it.y in ls.y..hipYY }
                    if (merged > 0) o.tip(Rules.LIMBS, "An arm is stacked over the torso and merges the silhouette — move it 10–15 cm away from the body")
                }
            }
        }

        // ---- Frame edge cleanliness for the main subject
        if (fig.minX < 0.01f || fig.maxX > 0.99f)
            o.warn(Rules.EDGE, "Person touches the side of the frame — leave air around the body", if (fig.minX < 0.01f) Arrow.LEFT else Arrow.RIGHT)

        // ---- Headroom 5–15 %
        if (style != ShotStyle.SCENE_PERSON) {
            val hr = fig.top
            when {
                hr < 0.05f -> o.warn(Rules.HEADROOM, "Headroom is only ${pc(max(hr, 0f))} (target 5–15%) — tilt the phone up", Arrow.UP)
                hr > 0.22f -> o.warn(Rules.HEADROOM, "Headroom ${pc(hr)} is far above 5–15% — tilt the phone down", Arrow.DOWN)
                hr > 0.15f -> o.tip(Rules.HEADROOM, "Headroom ${pc(hr)} (target 5–15%) — tilt down slightly", Arrow.DOWN)
                else -> o.good(Rules.HEADROOM, "Headroom ${pc(hr)} ✓")
            }
        }

        // ---- Eyes on the upper third line (portrait)
        if (style == ShotStyle.PORTRAIT && fig.eyeY != null) {
            val dy = fig.eyeY - 1f / 3f
            if (abs(dy) <= 0.04f) o.good(Rules.EYES, "Eye line on the upper third ✓")
            else {
                val txt = "Eyes at ${pc(fig.eyeY)} from the top — put the eye line on the upper third (33%)"
                if (abs(dy) > 0.08f) o.warn(Rules.EYES, txt, tiltArrow(dy)) else o.tip(Rules.EYES, txt, tiltArrow(dy))
            }
        }

        // ---- Subject size / distance + focal-length rules
        val mainEq = if (cam.zoomAbs > 0f) cam.focalEq / cam.zoomAbs else cam.focalEq
        val measure: Float?; val ideal: Float; val real: Float; val label: String
        if (style == ShotStyle.PORTRAIT) { measure = fig.headH; ideal = 0.45f; real = 0.23f; label = "Head" }
        else if (fig.hasLegs) { measure = fig.bottom - fig.top; ideal = tf.h; real = 1.7f; label = "Body" }
        else { measure = null; ideal = tf.h; real = 1.7f; label = "Body" }
        if (measure != null && measure > 0.02f) {
            val ratio = measure / ideal
            val dNow = cam.focalEq * real / (measure * 36f)
            val dIdeal = cam.focalEq * real / (ideal * 36f)
            val zAlt = (cam.zoomAbs / ratio).coerceIn(cam.zoomMin, cam.zoomMax)
            if (ratio < 0.8f) {
                val sev = ratio < 0.65f
                val t = "$label is ${pc(measure)} of frame height (ideal ${pc(ideal)}): step closer ≈ ${d1(max(0.1f, dNow - dIdeal))} m or zoom to ${d1(zAlt)}×"
                if (sev) o.warn(Rules.SIZE, t, Arrow.CLOSER) else o.tip(Rules.SIZE, t, Arrow.CLOSER)
            } else if (ratio > 1.25f) {
                val sev = ratio > 1.4f
                val t = "$label is ${pc(measure)} of frame height (ideal ${pc(ideal)}): step back ≈ ${d1(max(0.1f, dIdeal - dNow))} m or zoom to ${d1(zAlt)}×"
                if (sev) o.warn(Rules.SIZE, t, Arrow.BACK) else o.tip(Rules.SIZE, t, Arrow.BACK)
            } else o.good(Rules.SIZE, "Subject size is right (~${d1(dNow)} m away) ✓")
        }
        if (face != null) {
            val fa = face.box.area
            if (fa > 0.15f && cam.focalEq < 35f) {
                o.warn(Rules.PERSPECTIVE, "Face fills ${pc(fa)} of the frame at ${cam.focalEq.roundToInt()} mm eq. — nose/ear distortion. Switch to the 3.5× telephoto (≈80 mm) and step back", Arrow.BACK)
                o.recZoom = 3.5f.coerceIn(cam.zoomMin, cam.zoomMax)
            } else if (style == ShotStyle.PORTRAIT && cam.focalEq < 50f && cam.zoomMax >= 2f) {
                val dT = (mainEq * 3.5f) * 0.23f / (0.45f * 36f)
                o.tip(Rules.FOCAL, "Now ${cam.focalEq.roundToInt()} mm eq.; portraits look best at 50–135 mm → use 3.5× (≈80 mm) from about ${d1(dT)} m")
                o.recZoom = 3.5f.coerceIn(cam.zoomMin, cam.zoomMax)
            } else if (style == ShotStyle.PORTRAIT && cam.focalEq in 50f..135f) o.good(Rules.FOCAL, "${cam.focalEq.roundToInt()} mm eq. — flattering portrait range ✓")
        }

        // ---- Horizontal placement: lead room (gaze), symmetry/balance, thirds
        val ls = sk?.get(Joint.L_SH); val rs = sk?.get(Joint.R_SH); val nose = sk?.get(Joint.NOSE)
        var gaze = 0
        if (ls != null && rs != null && nose != null && ls.conf > 0.5f && rs.conf > 0.5f && nose.conf > 0.5f) {
            val off = (nose.x - (ls.x + rs.x) / 2f) / max(0.001f, abs(ls.x - rs.x))
            gaze = if (off > 0.15f) 1 else if (off < -0.15f) -1 else 0
        }
        val fb = face?.box ?: o.subject!!
        if (gaze != 0 && style != ShotStyle.FULL_BODY) {
            val space = if (gaze > 0) 1f - fb.r else fb.l
            val dir = if (gaze > 0) Arrow.RIGHT else Arrow.LEFT
            val opp = if (gaze > 0) Arrow.LEFT else Arrow.RIGHT
            when {
                space < 0.15f -> o.warn(Rules.LEAD_ROOM, "Only ${pc(max(space, 0f))} empty space in front of the gaze (target 15–30%) — pan toward where they look", dir)
                space > 0.30f -> o.tip(Rules.LEAD_ROOM, "${pc(space)} space in front of the gaze (target 15–30%) — pan slightly the other way", opp)
                else -> o.good(Rules.LEAD_ROOM, "Lead room in front of the gaze: ${pc(space)} ✓")
            }
        } else if (style == ShotStyle.SCENE_PERSON) {
            val dx = fig.cx - tf.cx
            if (abs(dx) > 0.06f) o.tip(Rules.THIRDS, "Put the person on the ${if (tf.cx < 0.5f) "left" else "right"} third line (${pc(abs(dx))} off)", panArrow(dx))
            else o.good(Rules.THIRDS, "Person on a third line ✓")
        } else {
            val dx = fig.cx - tf.cx
            if (abs(dx) > 0.07f) o.tip(Rules.SYMMETRY, "Frontal subject: centre them on the frame axis (${pc(abs(dx))} off)", panArrow(dx))
            else o.good(Rules.SYMMETRY, "Frontal subject centred ✓")
        }
        if (style == ShotStyle.FULL_BODY || style == ShotStyle.SCENE_PERSON) {
            val dy = fig.top - tf.top
            if (abs(dy) > 0.07f && style == ShotStyle.SCENE_PERSON) o.tip(Rules.THIRDS, "Lower/raise the person so the feet rest near the lower third", tiltArrow(dy))
        }
        if (style != ShotStyle.PORTRAIT && fig.hasLegs && fig.bottom > 0.985f)
            o.warn(Rules.CROP_JOINT, "Feet are cut off — step back or zoom out", Arrow.BACK)

        // ---- Camera pitch / chin line
        if (style == ShotStyle.PORTRAIT) {
            when {
                tilt.pitch < -3f -> { o.warn(Rules.PITCH, "Shooting upward (${d1(-tilt.pitch)}°) distorts jaw and neck — raise the phone to eye level or 5–10° above", Arrow.UP)
                    o.tip(Rules.CHIN, "Low angles exaggerate a double chin and neck creases — shoot from slightly above") }
                tilt.pitch > 14f -> o.tip(Rules.PITCH, "Looking down ${d1(tilt.pitch)}° — keep the lens within 5–10° above eye level")
                else -> o.good(Rules.PITCH, "Lens at eye level / slightly above ✓")
            }
        } else if (abs(tilt.pitch) > 10f) {
            o.tip(Rules.PITCH, "Phone tilted ${d1(abs(tilt.pitch))}° — hold it upright at chest height so legs don't shrink or lean")
        }

        // ---- Face: nose-tip rule, blink, light, glare, catchlights, skin colour
        if (face != null) {
            val yaw = abs(face.yaw)
            if (yaw > 50f) o.warn(Rules.NOSE, "Head turned ${yaw.roundToInt()}° — the nose tip passes the far cheek. Turn the face ~15° back toward the lens")
            else if (yaw in 15f..50f) o.good(Rules.NOSE, "Three-quarter view (${yaw.roundToInt()}°), profile intact ✓")
            val b = face.box
            val fm = g.mean(g.y, b); val ring = g.ring(g.y, b, b.expand(2.4f))
            if (ring > 120f && fm < 0.6f * ring) {
                o.warn(Rules.BACKLIGHT, "Backlit: face ${fm.roundToInt()} vs surroundings ${ring.roundToInt()} — enable HDR, fill flash, or meter on the face")
                o.recHdr = true; o.recFlash = true; o.meter = Pair(b.cx, b.cy)
            } else {
                val fore = NRect(b.l, b.t, b.r, b.t + 0.25f * b.h); val eyeB = NRect(b.l, b.t + 0.28f * b.h, b.r, b.t + 0.50f * b.h)
                val cheek = NRect(b.l, b.t + 0.55f * b.h, b.r, b.t + 0.85f * b.h)
                val eM = g.mean(g.y, eyeB); val cM = g.mean(g.y, cheek)
                val lM = g.mean(g.y, NRect(b.l, b.t, b.cx, b.b)); val rM = g.mean(g.y, NRect(b.cx, b.t, b.r, b.b))
                val side = abs(lM - rM) / (lM + rM + 1f)
                if (eM < 0.62f * cM && st.mean > 105f) o.warn(Rules.FACE_LIGHT, "Raccoon eyes: harsh overhead light darkens the eye sockets — move to shade, lift the chin a little or add fill")
                else if (g.fracAbove(fore, 245f) > 0.15f) o.tip(Rules.FACE_LIGHT, "Specular highlight on forehead/nose — step into softer light")
                else if (side > 0.55f) o.tip(Rules.FACE_LIGHT, "Very hard side light — turn toward the light or add fill to keep detail")
                else if (side in 0.2f..0.55f) o.good(Rules.FACE_LIGHT, "Side / Rembrandt-style lighting ✓")
                else if (side < 0.1f && g.mean(g.y, fore) > cM * 1.15f) o.good(Rules.FACE_LIGHT, "Butterfly (top-front) lighting ✓")
                else if (side < 0.08f) o.tip(Rules.FACE_LIGHT, "Flat frontal light — turn 30–45° toward the window for shape")
            }
            if (g.fracAbove(b, 250f) > 0.08f) { o.tip(Rules.CLIPPING, "Skin highlights are blown — lower exposure −1 EV or move into shade"); o.recEv = -1 }
            val mag = hypot(g.mean(g.cb, b), g.mean(g.cr, b))
            if (mag > 8f) {
                var a = Math.toDegrees(atan2(g.mean(g.cr, b).toDouble(), g.mean(g.cb, b).toDouble())); if (a < 0) a += 360.0
                when {
                    a in 150.0..200.0 -> o.tip(Rules.SKIN, "Yellow cast on skin (wall or warm lamp) — step away from the surface or set white balance")
                    a in 200.0..270.0 -> o.tip(Rules.SKIN, "Green cast on skin (foliage bounce) — move the person out of the green")
                    a < 95.0 || a > 300.0 -> o.tip(Rules.SKIN, "Magenta/blue cast on skin — check white balance and the light colour")
                }
            }
            val eye = f.eye
            if (eye != null) {
                if (eye.frac240 > 0.05f) o.tip(Rules.GLARE, "Bright reflection over the eyes (glasses?) — tilt the head slightly down or move the camera 10–15° sideways")
                else if (eye.max >= 235 && eye.count240 >= 3) o.good(Rules.CATCH, "Catchlights visible — eyes look alive ✓")
                else if (style == ShotStyle.PORTRAIT && b.h > 0.18f && fm > 60f) o.tip(Rules.CATCH, "No catchlights — face a window or the light source so the eyes sparkle")
            }
        }

        // ---- Group portrait
        if (groupShot) {
            val boxes = f.faces.map { it.box }
            var overlap = false
            for (i in boxes.indices) for (j in i + 1 until boxes.size) if (boxes[i].iou(boxes[j]) > 0.08f) overlap = true
            if (overlap) o.warn(Rules.GROUP, "Faces overlap — spread people out so every face is visible")
            val hs = boxes.map { it.h }
            if ((hs.maxOrNull() ?: 0f) / max(0.001f, hs.minOrNull() ?: 1f) > 1.45f) {
                o.tip(Rules.GROUP, "Faces are at different depths — line everyone up on one plane (use f/4 for safety)")
            }
            o.recAperture = 4.0f
            if (f.faces.any { (it.eyesOpen ?: 1f) < 0.3f }) o.warn("Blink detection", "Someone's eyes are closed — wait for the next frame")
        } else if (face != null && (face.eyesOpen ?: 1f) < 0.3f) {
            o.warn("Blink detection", "Eyes look closed — wait a moment")
        }

        // ---- Figure-ground, parasites, clutter (use head/body mask = bbox)
        o.subject?.let { figureGround(g, it, o) }
        val hb = face?.box
        if (hb != null) {
            val above = NRect(max(0f, hb.cx - 0.05f), max(0f, hb.t - 0.2f), min(1f, hb.cx + 0.05f), max(0.02f, hb.t))
            if (hb.t > 0.06f && g.mean(g.vg, above) > 22f) o.tip(Rules.PARASITE, "A strong vertical line (pole / tree / wall corner) seems to grow out of the head — step sideways or change angle")
        }
        if (style == ShotStyle.PORTRAIT || style == ShotStyle.FULL_BODY) { /* headroom/eyes already cover vertical placement */ }
    }

    // ------------------------------------------------------------------ NON-PERSON styles
    private fun scene(style: ShotStyle, f: FrameFacts, tilt: Tilt, cam: CamState, o: Out, now: Long) {
        val st = f.stats; val g = f.grid
        val pin = o.pin
        val main: ObjInfo? = if (pin != null)
            f.objects.minByOrNull { hypot(it.box.cx - pin.first, it.box.cy - pin.second) }
                ?.takeIf { hypot(it.cx() - pin.first, it.cy() - pin.second) < 0.25f }
        else f.objects.maxByOrNull { it.box.area * (1.3f - hypot(it.box.cx - 0.5f, it.box.cy - 0.5f)) }
        var kind = ""
        var subj: NRect? = main?.box
        if (subj != null) kind = if (pin != null) "Your choice" else "Aim here"
        if (subj == null && pin != null) { subj = NRect(pin.first - 0.14f, pin.second - 0.11f, pin.first + 0.14f, pin.second + 0.11f).clamp(); kind = "Your choice" }
        if (subj == null && style != ShotStyle.MACRO && style != ShotStyle.PET) { subj = f.grid.salientBox(); if (subj != null) kind = "Try this" }
        val subject: NRect? = subj
        o.subject = subject
        o.subjectLabel = main?.label ?: ""
        o.subjectKind = kind
        fun has(words: List<String>) = f.labels.any { l -> words.any { l.contains(it) } }

        // Odds
        f.objects.groupBy { it.label ?: "?" }.values.firstOrNull { it.size == 2 || it.size == 4 }?.let {
            o.tip(Rules.ODDS, "${it.size} similar objects — an odd count (3 or 5) looks more natural: add or remove one")
        }
        // Edge cleanliness for secondary objects
        f.objects.filter { it !== main && it.box.touchesEdge(0.012f) && it.box.area > 0.01f }.firstOrNull()?.let {
            o.tip(Rules.EDGE, "A secondary object (${it.label ?: "item"}) is half-cut at the edge — include it fully or move it out of frame",
                if (it.box.cx < 0.5f) Arrow.RIGHT else Arrow.LEFT)
        }
        // Leading lines
        val ln = f.lines
        if (ln.diag > 0.3f && ln.convX != null && ln.convY != null) {
            o.conv = Pair(ln.convX, ln.convY)
            if (subject != null) {
                val d = hypot(subject.cx - ln.convX, subject.cy - ln.convY)
                if (d > 0.12f) o.tip(Rules.LEADING, "Diagonals converge at (${pc(ln.convX)}, ${pc(ln.convY)}) — place the subject where the lines meet")
                else o.good(Rules.LEADING, "Leading lines point at the subject ✓")
            } else o.tip(Rules.LEADING, "Strong leading lines meet at (${pc(ln.convX)}, ${pc(ln.convY)}) — put your point of interest there")
        }
        // Architectural verticals
        val arch = has(listOf("building", "architecture", "skyscraper", "tower", "house", "facade", "cityscape")) || ln.vert > 0.3f
        if (arch) {
            if (tilt.pitch < -1.5f) o.warn(Rules.VERTICALS, "Phone tilted up ${d1(-tilt.pitch)}° — walls converge (keystone). Hold level (0°), step back, zoom in or crop the sky", Arrow.DOWN)
            else if (abs(tilt.pitch) <= 1.5f) o.good(Rules.VERTICALS, "Verticals stay parallel ✓")
        }

        when (style) {
            ShotStyle.LANDSCAPE -> {
                val hz = st.horizonY
                if (hz != null) {
                    o.hNow = hz
                    val refl = f.sym.reflection
                    val target = if (refl) 0.5f else if (st.skyRich) 2f / 3f else 1f / 3f
                    o.hTarget = target
                    val nearThird = min(abs(hz - 1f / 3f), abs(hz - 2f / 3f))
                    when {
                        refl && abs(hz - 0.5f) < 0.06f -> o.good(Rules.HORIZON_POS, "Mirror reflection detected — centred horizon is allowed ✓")
                        abs(hz - 0.5f) < 0.06f && !refl -> o.warn(Rules.HORIZON_POS,
                            "Horizon splits the frame 50/50 — " + if (st.skyRich) "interesting sky: tilt down to put it on the lower third" else "interesting foreground: tilt up to put it on the upper third",
                            if (st.skyRich) Arrow.DOWN else Arrow.UP)
                        nearThird < 0.05f -> o.good(Rules.HORIZON_POS, "Horizon on a third line ✓ (${if (hz > 0.5f) "lower third → big sky" else "upper third → big foreground"})")
                        else -> o.tip(Rules.HORIZON_POS, "Horizon at ${pc(hz)} — ${if (st.skyRich) "interesting sky: lower third (67%)" else "interesting foreground: upper third (33%)"}", if (hz > target) Arrow.DOWN else Arrow.UP)
                    }
                }
                // depth layers
                val fg = g.mean(g.gm, NRect(0f, 0.67f, 1f, 1f)); val mid = g.mean(g.gm, NRect(0f, 0.33f, 1f, 0.67f)); val bgE = g.mean(g.gm, NRect(0f, 0f, 1f, 0.33f))
                val fgOk = fg > 9f; val midOk = main != null || mid > 9f; val bgOk = hz != null || bgE > 6f
                val n = listOf(fgOk, midOk, bgOk).count { it }
                if (!fgOk) o.tip(Rules.DEPTH, "Depth layers $n/3 (foreground missing) — add rocks, flowers or a path in the bottom third")
                else if (n == 3) o.good(Rules.DEPTH, "Foreground + midground + background present ✓")
                // scale
                val scaleWords = listOf("boat", "ship", "car", "vehicle", "bicycle", "person")
                if ((hz != null || has(listOf("mountain", "sea", "lake", "valley", "field", "desert"))) && !has(scaleWords))
                    o.tip(Rules.SCALE, "Add a recognisable object (person, boat, car) to convey the real scale of the scene")
                if (subject != null && subject.area < 0.4f) gridPlacement(subject, o)
            }
            ShotStyle.OBJECT -> {
                if (subject == null) {
                    o.tip(Rules.THIRDS, "No clear subject found — tap it to focus and put it on a thirds/golden power point")
                } else {
                    if (subject.touchesEdge(0.012f)) o.warn(Rules.EDGE, "Main subject touches the frame edge — leave a margin or crop decisively", if (subject.cx < 0.5f) Arrow.RIGHT else Arrow.LEFT)
                    if (subject.area < 0.10f) o.tip(Rules.SIZE, "Subject fills only ${pc(subject.area)} of the frame — get closer or zoom to ${d1((cam.zoomAbs * 1.6f).coerceAtMost(cam.zoomMax))}×", Arrow.CLOSER)
                    gridPlacement(subject, o)
                    figureGround(g, subject, o)
                }
                if (st.sharp < 25f && tilt.motion < 0.4f) o.tip(Rules.EYE_FOCUS, "Centre looks soft — tap the subject to focus")
                if (subject != null) o.focus = Pair(subject.cx, subject.cy)
            }
            ShotStyle.MACRO -> {
                val sub = subject ?: NRect(0.25f, 0.3f, 0.75f, 0.7f)
                o.subject = sub
                if (sub.area < 0.25f) o.tip(Rules.SIZE, "Subject is small (${pc(sub.area)}) — move closer (aim ≥ 35% of the frame)", Arrow.CLOSER)
                o.recAperture = 2.8f
                o.tip(Rules.MACRO_DOF, "Depth of field is only millimetres here — keep the camera parallel to the subject; aperture f/2.8–4 suggested")
                g.sharpestSpot(sub)?.let { o.focus = it; o.good(Rules.MACRO_DOF, "Focus plane locked on the most detailed point (${pc(it.first)}, ${pc(it.second)}) ✓") }
                if (st.sharp < 25f && tilt.motion < 0.4f) o.warn(Rules.MACRO_DOF, "Not sharp — back off 2–3 cm (too close to focus) or tap on the key detail", Arrow.BACK)
                gridPlacement(sub, o)
                figureGround(g, sub, o)
            }
            ShotStyle.PET -> pet(f, tilt, cam, o, main, now)
            else -> {}
        }
        if (style != ShotStyle.PET && style != ShotStyle.MACRO && style != ShotStyle.OBJECT && subject != null) { /* handled above for landscape */ }
    }

    private fun pet(f: FrameFacts, tilt: Tilt, cam: CamState, o: Out, main: ObjInfo?, now: Long) {
        val sub = main?.box ?: o.subject ?: NRect(0.25f, 0.25f, 0.75f, 0.75f)
        o.subject = sub
        val c = Pair(sub.cx, sub.cy)
        val p = prevC
        if (p != null && main != null) {
            val dt = (now - prevT) / 1000f
            if (dt in 0.03f..1f) {
                vx = 0.6f * vx + 0.4f * (c.first - p.first) / dt
                vy = 0.6f * vy + 0.4f * (c.second - p.second) / dt
            }
        } else { vx *= 0.8f; vy *= 0.8f }
        prevC = c; prevT = now
        val speed = hypot(vx, vy)

        if (tilt.pitch > 20f) o.warn(Rules.EYE_LEVEL, "Shooting down on the animal (${d1(tilt.pitch)}°) — crouch to its eye level", Arrow.DOWN)
        else o.good(Rules.EYE_LEVEL, "Camera at the animal's eye level ✓")

        val dirSign = if (speed > 0.08f) sign(vx) else 0f
        val hx = sub.cx + dirSign * 0.25f * sub.w
        o.focus = Pair(hx.coerceIn(0.05f, 0.95f), (sub.t + 0.22f * sub.h).coerceIn(0.05f, 0.95f))
        o.good(Rules.EYE_FOCUS, "Autofocus aimed at the head/eyes — keep the eye sharp even at wide apertures")

        if (dirSign != 0f && abs(vx) > 0.06f) {
            val space = if (dirSign > 0) 1f - sub.r else sub.l
            val dir = if (dirSign > 0) Arrow.RIGHT else Arrow.LEFT
            when {
                space < 0.15f -> o.warn(Rules.LEAD_ROOM, "Only ${pc(max(space, 0f))} room ahead of the animal (target 15–30%) — pan with its movement", dir)
                space > 0.30f -> o.tip(Rules.LEAD_ROOM, "${pc(space)} room ahead — a little less would feel tighter", if (dirSign > 0) Arrow.LEFT else Arrow.RIGHT)
                else -> o.good(Rules.LEAD_ROOM, "Lead room ahead of the movement: ${pc(space)} ✓")
            }
        } else gridPlacement(sub, o)

        if (sub.touchesEdge(0.01f)) o.warn(Rules.EDGE, "Ears, tail or paws touch the frame edge — give them room or crop on purpose", if (sub.cx < 0.5f) Arrow.RIGHT else Arrow.LEFT)
        when {
            speed > 0.25f -> { o.burst = true; o.tip(Rules.MOTION, "Fast movement — burst mode ON; to freeze use a ≥1/1000 s shutter (bright light), or pan along with it for deliberate motion blur") }
            speed > 0.08f -> { o.burst = true; o.tip(Rules.MOTION, "Moving subject — burst enabled; keep tracking it smoothly") }
            else -> o.good(Rules.MOTION, "Subject is still — a single shot will be sharp ✓")
        }
        if (cam.flashOn) { o.flashOff = true; o.warn(Rules.FLASH, "Direct flash startles animals and burns the eyes — flash switched off, use ambient light or a wider aperture") }
        figureGround(f.grid, sub, o)
    }

    private fun ObjInfo.cx() = box.cx
    private fun ObjInfo.cy() = box.cy

    /** Builds the "photo idea" schematic that matches the current style and scene. */
    private fun makeIdea(style: ShotStyle, o: Out, f: FrameFacts): ShotIdea? {
        val st = f.stats
        if (style.isPerson) {
            val t = o.target ?: return null
            val cap = when (style) {
                ShotStyle.PORTRAIT -> "Chest-up portrait: eyes on the top line, a small gap above the head."
                ShotStyle.FULL_BODY -> "Whole person, a small gap above the head and below the feet."
                else -> "Person on a side line, with the scenery around them."
            } + (o.pose?.let { " Pose: ${it.name}." } ?: "")
            val hz = if (style == ShotStyle.SCENE_PERSON) st.horizonY else null
            return ShotIdea(style.label, cap, t, o.pose, null, null, hz, st.skyRich)
        }
        val base = o.subject
        val sub: NRect? = when (style) {
            ShotStyle.PET -> base?.let { b ->
                val w = b.w.coerceIn(0.25f, 0.5f); val h = b.h.coerceIn(0.2f, 0.45f)
                val cx = if (b.cx < 0.5f) 0.38f else 0.62f
                NRect(cx - w / 2, 0.55f - h / 2, cx + w / 2, 0.55f + h / 2)
            }
            else -> base?.let { b ->
                val minW = if (style == ShotStyle.MACRO) 0.4f else 0.18f
                val w = b.w.coerceIn(minW, 0.55f); val h = b.h.coerceIn(minW * 0.8f, 0.5f)
                val c = o.gridPt ?: Pair(0.33f, 0.40f)
                NRect(c.first - w / 2, c.second - h / 2, c.first + w / 2, c.second + h / 2).clamp()
            }
        }
        val hz = if (style == ShotStyle.LANDSCAPE) (o.hTarget ?: if (st.skyRich) 2f / 3f else 1f / 3f) else null
        val cap = when (style) {
            ShotStyle.LANDSCAPE -> "Horizon on the ${if ((hz ?: 0.5f) > 0.5f) "lower" else "upper"} third line, one point of interest where two lines cross."
            ShotStyle.OBJECT -> "Subject where two grid lines cross, plain background, a little breathing room around it."
            ShotStyle.MACRO -> "Get close: the sharpest detail where two lines cross, background soft."
            else -> "Camera at the animal's eye level, empty space in front of where it looks or goes."
        }
        return ShotIdea(style.label, cap, null, null, sub, o.subjectLabel.ifEmpty { null }, hz, st.skyRich)
    }
}
