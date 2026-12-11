package com.smartframe.camera.ai

import kotlin.math.hypot

/** What the user actually sees: ONE instruction that stays on screen long enough to read. */
data class Shown(val key: String, val rule: String, val big: String, val reason: String, val arrow: Arrow?, val level: Level)

data class Display(
    val shown: Shown?, val perfect: Boolean, val more: Int, val steps: List<String>,
    val idea: ShotIdea?, val subject: NRect?, val subjectLabel: String, val subjectKind: String, val ready: Boolean
)

/** Turns the raw per-frame advice list into plain, calm, non-flickering instructions. */
object Plain {
    fun big(a: Advice): String {
        a.arrow?.let { ar ->
            when (a.rule) {
                Rules.EYE_LEVEL -> return "Crouch down to the animal's eye level"
                Rules.VERTICALS -> return "Tilt the phone DOWN until walls look straight"
                Rules.CROP_JOINT -> return if (ar == Arrow.BACK) "Step back" else "Tilt the phone DOWN to include more"
                Rules.HEADROOM, Rules.EYES -> return if (ar == Arrow.UP) "Tilt the phone UP" else "Tilt the phone DOWN"
            }
            return when (ar) {
                Arrow.LEFT -> "Turn the phone slightly LEFT"
                Arrow.RIGHT -> "Turn the phone slightly RIGHT"
                Arrow.UP -> "Tilt the phone UP"
                Arrow.DOWN -> "Tilt the phone DOWN"
                Arrow.CLOSER -> "Move closer to the subject"
                Arrow.BACK -> "Step back"
                Arrow.LEVEL -> "Hold the phone straight"
            }
        }
        return when (a.rule) {
            Rules.BACKLIGHT -> "Face is too dark: turn toward the light"
            Rules.FACE_LIGHT -> "Change the light on the face"
            Rules.GLARE -> "Tilt the head slightly: glare on glasses"
            Rules.CATCH -> "Face the light so the eyes sparkle"
            Rules.HANDS -> "Fix the hands: keep them in frame, palm sideways"
            Rules.LIMBS -> "Move the arms away from the body"
            Rules.PARASITE -> "Step sideways: a line grows out of the head"
            Rules.NOSE -> "Turn the face a little back toward the camera"
            Rules.CLIPPING -> "Fix the brightness (EV − / +)"
            Rules.COLOR -> "Simplify the colours in the frame"
            Rules.SKIN -> "Skin colour looks off: change the light or surroundings"
            Rules.FIGURE_GROUND -> "Make the subject stand out from the background"
            Rules.DECLUTTER -> "Find a simpler background"
            Rules.DEPTH -> "Add something in the foreground"
            Rules.SCALE -> "Add a person or object for scale"
            Rules.ODDS -> "Use 3 or 5 items, not 2 or 4"
            Rules.LEADING -> "Use the leading lines"
            Rules.FOCAL -> "Switch to the 3.5× lens and step back"
            Rules.MOTION -> "Fast subject: burst mode is on"
            Rules.FLASH -> "Flash switched off for the animal"
            Rules.MACRO_DOF -> "Keep the camera parallel to the subject"
            Rules.EYE_FOCUS -> "Tap the subject to focus"
            Rules.STEADY -> "Hold the phone steady"
            Rules.GROUP -> "Spread people out, all in one line"
            Rules.CHIN -> "Shoot from slightly above"
            Rules.THIRDS -> "Tap what you want to photograph"
            Rules.POSE -> a.text.substringAfter(": ", a.text)
            "Subject detection" -> "Point the camera at your subject"
            "Blink detection" -> "Wait: eyes are closed"
            else -> a.text.substringBefore(" — ").take(60)
        }
    }

    fun reason(a: Advice): String {
        val t = a.text
        return if (a.arrow != null) t.substringBefore(" — ").substringBefore(". ").take(80)
        else if (t.contains(" — ")) t.substringAfter(" — ").take(90) else t.take(90)
    }
}

class AdviceStabilizer {
    private var cur: Shown? = null
    private var curSince = 0L
    private var curSeen = 0L
    private var textT = 0L
    private var pendKey: String? = null
    private var pendSince = 0L
    private var perfectSince = 0L
    private var steps: List<String> = emptyList()
    private var stepsT = 0L
    private var idea: ShotIdea? = null
    private var ideaT = 0L
    private var sub: NRect? = null
    private var subLost = 0L

    private fun key(a: Advice) = "${a.rule}|${a.arrow}"
    private fun toShown(a: Advice) = Shown(key(a), a.rule, Plain.big(a), Plain.reason(a), a.arrow, a.level)

    fun update(c: Coaching, now: Long): Display {
        val cands = c.all.filter { it.level != Level.GOOD }
        val byKey = HashMap<String, Advice>()
        for (a in cands) byKey.putIfAbsent(key(a), a)

        val ck = cur?.key
        if (ck != null) {
            val live = byKey[ck]
            if (live != null) {
                curSeen = now
                cur = if (now - textT > 4000) { textT = now; toShown(live) } else cur?.copy(level = live.level)
            }
        }
        val gone = cur != null && now - curSeen > 800
        val moreUrgent = cur?.level == Level.TIP && cands.any { it.level == Level.WARN } && now - curSince > 2200
        val needNext = cur == null || (gone && now - curSince > 1200) || moreUrgent
        if (needNext) {
            val next = if (moreUrgent) cands.firstOrNull { it.level == Level.WARN } else cands.firstOrNull()
            if (next == null) {
                if (gone) cur = null
                pendKey = null
            } else {
                val k = key(next)
                if (k == pendKey) {
                    if (now - pendSince > 500) {
                        cur = toShown(next); curSince = now; curSeen = now; textT = now; pendKey = null
                    }
                } else { pendKey = k; pendSince = now }
            }
        }

        if (cands.isEmpty()) { if (perfectSince == 0L) perfectSince = now } else perfectSince = 0L
        val perfect = cur == null && cands.isEmpty() && perfectSince != 0L && now - perfectSince > 800

        if (now - stepsT > 2000 || steps.isEmpty()) {
            stepsT = now
            steps = cands.map { Plain.big(it) }.distinct().take(3)
        }
        if (idea == null || idea?.title != c.idea?.title || now - ideaT > 1500) { idea = c.idea; ideaT = now }

        // smooth the subject frame so it does not jitter
        val ns = c.subject
        if (ns == null) {
            if (now - subLost > 700) sub = null
        } else {
            subLost = now
            val s = sub
            sub = if (s == null || hypot(s.cx - ns.cx, s.cy - ns.cy) > 0.25f) ns
            else NRect(s.l + 0.3f * (ns.l - s.l), s.t + 0.3f * (ns.t - s.t), s.r + 0.3f * (ns.r - s.r), s.b + 0.3f * (ns.b - s.b))
        }
        val more = cands.map { key(it) }.distinct().count { it != cur?.key }
        return Display(cur, perfect, more, steps, idea, sub, c.subjectLabel, c.subjectKind, c.ready)
    }
}
