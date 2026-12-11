package com.smartframe.camera.camera

import kotlin.math.pow

/**
 * Camera2 has no "aperture priority". When the user (or the AI) fixes the f-number we must turn auto-exposure off,
 * so this small controller keeps the picture correctly exposed by adjusting shutter + ISO from the preview luma.
 */
class ApertureController {
    var expMin = 100_000L; var expMax = 500_000_000L
    var isoMin = 50; var isoMax = 3200
    var exposureNs = 10_000_000L; private set
    var iso = 200; private set
    private var e = 2f                       // shutter[s] * ISO

    fun reset() { e = 2f; exposureNs = 10_000_000L; iso = 200 }

    fun update(meanLuma: Float, evBiasStops: Float) {
        val target = 118f * 2f.pow(evBiasStops * 0.5f)
        val ratio = (target / meanLuma.coerceAtLeast(3f)).coerceIn(0.2f, 5f)
        val lo = isoMin * expMin / 1e9f; val hi = isoMax * 0.066f
        e = (e * ratio.pow(0.6f)).coerceIn(lo, hi)
        var t = minOf(e / isoMin, 1f / 60f)
        var i = e / t
        if (i > 1600f) { t = minOf(e / 1600f, 1f / 15f); i = e / t }
        t = t.coerceIn(expMin / 1e9f, expMax / 1e9f)
        exposureNs = (t * 1e9f).toLong()
        iso = i.toInt().coerceIn(isoMin, isoMax)
    }
}
