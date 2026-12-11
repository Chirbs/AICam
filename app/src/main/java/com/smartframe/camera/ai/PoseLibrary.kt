package com.smartframe.camera.ai

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class PoseKind { UPPER, FULL }

enum class Bone(val a: Joint, val b: Joint, val label: String, val endpoint: String) {
    L_UPPER_ARM(Joint.L_SH, Joint.L_EL, "left upper arm", "left elbow"),
    L_FOREARM(Joint.L_EL, Joint.L_WR, "left forearm", "left hand"),
    R_UPPER_ARM(Joint.R_SH, Joint.R_EL, "right upper arm", "right elbow"),
    R_FOREARM(Joint.R_EL, Joint.R_WR, "right forearm", "right hand"),
    L_THIGH(Joint.L_HIP, Joint.L_KN, "left thigh", "left knee"),
    L_SHIN(Joint.L_KN, Joint.L_AN, "left shin", "left foot"),
    R_THIGH(Joint.R_HIP, Joint.R_KN, "right thigh", "right knee"),
    R_SHIN(Joint.R_KN, Joint.R_AN, "right shin", "right foot"),
    SHOULDERS(Joint.R_SH, Joint.L_SH, "shoulder line", "shoulder"),
    HEAD_L(Joint.L_SH, Joint.NOSE, "head lean (left)", "head"),
    HEAD_R(Joint.R_SH, Joint.NOSE, "head lean (right)", "head")
}

/** Template points are in "box-height units": x,y measured in fractions of the template height H, x centred on 0.5. */
class PoseTemplate(val name: String, val tip: String, val kind: PoseKind, val pts: Map<Joint, Pair<Float, Float>>) {
    fun mirrored(): PoseTemplate =
        PoseTemplate(name, tip, kind, pts.entries.associate { (j, p) -> j.opposite() to ((1f - p.first) to p.second) })
}

object PoseLibrary {
    private val order = Joint.values()
    private fun t(name: String, tip: String, kind: PoseKind, vararg v: Float): PoseTemplate {
        val m = LinkedHashMap<Joint, Pair<Float, Float>>()
        var i = 0; var j = 0
        while (i + 1 < v.size) { m[order[j]] = v[i] to v[i + 1]; i += 2; j++ }
        return PoseTemplate(name, tip, kind, m)
    }

    // Order: NOSE, L_SH, R_SH, L_EL, R_EL, L_WR, R_WR, [L_HIP, R_HIP, L_KN, R_KN, L_AN, R_AN]
    // UPPER box: head-top -> chest-level crop (allowed crop: chest). Hidden joints have y > 1.
    val upper = listOf(
        t("Straight & relaxed", "Drop the shoulders, chin slightly forward and down, soft smile.", PoseKind.UPPER,
            .5f, .31f, .86f, .62f, .14f, .62f, .9f, 1.12f, .1f, 1.12f, .9f, 1.6f, .1f, 1.6f),
        t("Hand to chin", "Rest fingertips lightly on the chin, palm NOT facing the lens.", PoseKind.UPPER,
            .5f, .31f, .86f, .62f, .14f, .62f, .95f, 1.0f, .1f, 1.12f, .62f, .55f, .1f, 1.6f),
        t("Hand in hair", "Elbow out, fingers sweep through the hair, relaxed wrist.", PoseKind.UPPER,
            .5f, .31f, .86f, .62f, .14f, .62f, 1.0f, .48f, .1f, 1.12f, .78f, .2f, .1f, 1.6f),
        t("Collar touch", "Fingers touch the collar or necklace, elbow low.", PoseKind.UPPER,
            .5f, .31f, .86f, .62f, .14f, .62f, 1.0f, .95f, .1f, 1.12f, .72f, .68f, .1f, 1.6f),
        t("Hands framing face", "Both hands near the cheeks, fingers relaxed.", PoseKind.UPPER,
            .5f, .31f, .86f, .62f, .14f, .62f, 1.0f, .85f, 0f, .85f, .82f, .42f, .18f, .42f),
        t("Shoulder drop (3/4 lean)", "Lower one shoulder, tilt the head slightly toward the higher one.", PoseKind.UPPER,
            .46f, .31f, .86f, .66f, .14f, .58f, .9f, 1.12f, .1f, 1.12f, .9f, 1.6f, .1f, 1.6f)
    )

    val full = listOf(
        t("Relaxed stand", "Weight on one leg, shoulders loose, arms slightly away from the body.", PoseKind.FULL,
            .5f, .07f, .61f, .20f, .39f, .20f, .64f, .37f, .36f, .37f, .63f, .53f, .37f, .53f,
            .56f, .53f, .44f, .53f, .57f, .75f, .43f, .75f, .57f, .97f, .43f, .97f),
        t("Hand in pocket", "Thumb out of the pocket, elbow slightly open.", PoseKind.FULL,
            .5f, .07f, .61f, .20f, .39f, .20f, .67f, .37f, .36f, .37f, .58f, .52f, .37f, .53f,
            .56f, .53f, .44f, .53f, .57f, .75f, .43f, .75f, .57f, .97f, .43f, .97f),
        t("Hands on hips", "Thumbs back, elbows out to open the silhouette.", PoseKind.FULL,
            .5f, .07f, .61f, .20f, .39f, .20f, .70f, .37f, .30f, .37f, .59f, .52f, .41f, .52f,
            .56f, .53f, .44f, .53f, .57f, .75f, .43f, .75f, .57f, .97f, .43f, .97f),
        t("Walking stride", "Mid-step, look slightly away, arms swinging naturally.", PoseKind.FULL,
            .5f, .07f, .61f, .20f, .39f, .20f, .66f, .36f, .35f, .38f, .68f, .50f, .34f, .52f,
            .56f, .53f, .44f, .53f, .62f, .74f, .42f, .74f, .70f, .96f, .38f, .95f),
        t("Weight on one leg", "Shift the weight, relax the free knee and point the foot outward.", PoseKind.FULL,
            .5f, .07f, .61f, .20f, .39f, .20f, .64f, .37f, .36f, .37f, .63f, .53f, .37f, .53f,
            .57f, .53f, .43f, .52f, .58f, .75f, .44f, .75f, .58f, .97f, .36f, .96f),
        t("Arms crossed", "Relaxed cross, shoulders down, chin up a touch.", PoseKind.FULL,
            .5f, .07f, .61f, .20f, .39f, .20f, .60f, .37f, .40f, .37f, .42f, .30f, .58f, .30f,
            .56f, .53f, .44f, .53f, .57f, .75f, .43f, .75f, .57f, .97f, .43f, .97f)
    )

    fun forStyle(s: ShotStyle): List<PoseTemplate> = when (s) {
        ShotStyle.PORTRAIT -> upper
        ShotStyle.SCENE_PERSON -> listOf(full[3], full[0], full[4], full[2], full[1], full[5])
        else -> full
    }
}

object PoseMatcher {
    data class Match(val score: Int, val template: PoseTemplate, val boneErr: Map<Bone, Float>, val hint: String?)

    private fun wrap(a: Double): Double {
        var x = a
        while (x > PI) x -= 2 * PI
        while (x < -PI) x += 2 * PI
        return x
    }

    fun evaluate(sk: Skeleton, t: PoseTemplate, aspect: Float): Match? {
        val a = score(sk, t, aspect)
        val b = score(sk, t.mirrored(), aspect)
        if (a == null) return b
        if (b == null) return a
        return if (b.score > a.score + 8) b else a
    }

    private fun score(sk: Skeleton, t: PoseTemplate, aspect: Float): Match? {
        val errs = LinkedHashMap<Bone, Float>()
        for (bone in Bone.values()) {
            val da = sk[bone.a]; val db = sk[bone.b]
            val ta = t.pts[bone.a]; val tb = t.pts[bone.b]
            if (da == null || db == null || ta == null || tb == null) continue
            if (da.conf < 0.5f || db.conf < 0.5f) continue
            val ang1 = atan2((db.y - da.y).toDouble(), ((db.x - da.x) * aspect).toDouble())
            val ang2 = atan2((tb.second - ta.second).toDouble(), (tb.first - ta.first).toDouble())
            errs[bone] = (abs(wrap(ang1 - ang2)) * 180.0 / PI).toFloat()
        }
        if (errs.size < 3) return null
        val s = errs.values.map { (1f - (it - 12f) / 43f).coerceIn(0f, 1f) }.average().toFloat()
        val worst = errs.maxByOrNull { it.value }
        val hint = if (worst != null && worst.value > 25f) hintFor(worst.key, sk, t, aspect) else null
        return Match((s * 100).toInt(), t, errs, hint)
    }

    private fun hintFor(b: Bone, sk: Skeleton, t: PoseTemplate, aspect: Float): String? {
        if (b == Bone.SHOULDERS) return "Level your shoulders / drop the higher one"
        if (b == Bone.HEAD_L || b == Bone.HEAD_R) return "Adjust your head tilt toward the ghost pose"
        val s = sk[b.a] ?: return null; val e = sk[b.b] ?: return null
        val ta = t.pts[b.a] ?: return null; val tb = t.pts[b.b] ?: return null
        val tAng = atan2((tb.second - ta.second).toDouble(), (tb.first - ta.first).toDouble())
        val lenPx = hypot(((e.x - s.x) * aspect).toDouble(), (e.y - s.y).toDouble())
        val tx = s.x + (cos(tAng) * lenPx / aspect).toFloat(); val ty = s.y + (sin(tAng) * lenPx).toFloat()
        val dx = (tx - e.x) * aspect; val dy = ty - e.y
        val cxs = ((sk[Joint.L_SH]?.x ?: e.x) + (sk[Joint.R_SH]?.x ?: e.x)) / 2f
        val outward = if (e.x - cxs >= 0f) 1f else -1f
        return if (abs(dy) >= abs(dx)) {
            if (dy < 0) "Raise your ${b.endpoint}" else "Lower your ${b.endpoint}"
        } else {
            if (dx * outward > 0) "Move your ${b.endpoint} away from the body" else "Bring your ${b.endpoint} closer to the body"
        }
    }
}
