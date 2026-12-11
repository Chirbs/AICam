package com.smartframe.camera.ai

/** Per-style camera presets (zoom is in "x" relative to the main camera, aperture in f-number). */
object StylePresets {
    fun zoom(s: ShotStyle, zMin: Float, zMax: Float): Float {
        val z = when (s) {
            ShotStyle.PORTRAIT -> if (zMax >= 3.3f) 3.5f else 2f   // 80 mm eq: flattering perspective
            ShotStyle.OBJECT, ShotStyle.PET -> 2f
            else -> 1f
        }
        return z.coerceIn(zMin, zMax)
    }
    fun aperture(s: ShotStyle): Float = when (s) {
        ShotStyle.PORTRAIT -> 1.4f
        ShotStyle.FULL_BODY, ShotStyle.OBJECT, ShotStyle.PET -> 2.0f
        ShotStyle.MACRO -> 2.8f
        else -> 4.0f
    }
}

/** AUTO mode: decides the style from what the camera sees, with ~1 s hysteresis to avoid flicker. */
class StyleResolver {
    private var cur = ShotStyle.OBJECT
    private var cand = cur
    private var since = 0L

    private val macroWords = listOf("flower", "petal", "insect", "bee", "butterfly", "plant", "leaf", "food", "fruit", "dish",
        "cuisine", "cake", "dessert", "coffee", "bud", "blossom", "succulent", "vegetable", "mushroom", "jewellery", "macro")
    private val landWords = listOf("sky", "mountain", "sea", "beach", "ocean", "cloud", "lake", "river", "forest", "field",
        "grassland", "horizon", "sunset", "sunrise", "hill", "valley", "coast", "snow", "desert", "landscape", "waterfall",
        "cityscape", "skyline", "building", "architecture", "tower", "skyscraper")
    val animalWords = listOf("dog", "cat", "pet", "animal", "bird", "horse", "mammal", "puppy", "kitten", "rabbit",
        "whiskers", "snout", "carnivore", "canidae", "felidae", "fur", "hamster", "parrot")

    fun resolve(f: FrameFacts, now: Long): ShotStyle {
        val c = candidate(f)
        if (c != cand) { cand = c; since = now }
        if (cand != cur && now - since > 900) cur = cand
        return cur
    }

    private fun candidate(f: FrameFacts): ShotStyle {
        val sk = f.skeleton
        val face = f.faces.maxByOrNull { it.box.area }
        if (sk != null || face != null) {
            val legs = sk != null && listOf(Joint.L_AN, Joint.R_AN, Joint.L_KN, Joint.R_KN).any { (sk[it]?.conf ?: 0f) > 0.5f }
            if (legs) {
                val ys = sk!!.values.filter { it.conf > 0.5f }.map { it.y }
                val span = (ys.maxOrNull() ?: 0f) - (ys.minOrNull() ?: 0f)
                return if (span > 0.45f) ShotStyle.FULL_BODY else ShotStyle.SCENE_PERSON
            }
            val fh = face?.box?.h ?: 0f
            return if (fh >= 0.07f) ShotStyle.PORTRAIT else ShotStyle.SCENE_PERSON
        }
        val main = f.objects.maxByOrNull { it.box.area }
        val area = main?.box?.area ?: 0f
        fun has(words: List<String>) = f.labels.any { l -> words.any { l.contains(it) } }
        if (has(animalWords)) return ShotStyle.PET
        if (has(macroWords) && area > 0.2f) return ShotStyle.MACRO
        if ((f.stats.horizonStrength > 0.14f || has(landWords)) && area < 0.35f) return ShotStyle.LANDSCAPE
        return ShotStyle.OBJECT
    }
}
