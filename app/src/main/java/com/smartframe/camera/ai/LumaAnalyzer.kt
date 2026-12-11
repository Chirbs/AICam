package com.smartframe.camera.ai

import androidx.camera.core.ImageProxy
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

class LumaResult(val stats: LumaStats, val grid: LumaGrid, val lines: LineInfo, val sym: Symmetry)

/** Cheap classical image analysis on a 72x96 upright grid (luma, chroma, gradients, lines, symmetry). */
object LumaAnalyzer {
    const val GW = 72
    const val GH = 96

    private class Mapper(val w: Int, val h: Int, val rot: Int) {
        val uw = if (rot % 180 == 0) w else h
        val uh = if (rot % 180 == 0) h else w
        fun rx(u: Int, v: Int): Int = when (rot) { 90 -> v; 180 -> w - 1 - u; 270 -> w - 1 - v; else -> u }
        fun ry(u: Int, v: Int): Int = when (rot) { 90 -> h - 1 - u; 180 -> h - 1 - v; 270 -> u; else -> v }
    }

    fun analyze(img: ImageProxy, rot: Int): LumaResult {
        val w = img.width; val h = img.height
        val pY = img.planes[0]; val pU = img.planes[1]; val pV = img.planes[2]
        val yb = pY.buffer; val ub = pU.buffer; val vb = pV.buffer
        val m = Mapper(w, h, rot)
        val yg = FloatArray(GW * GH); val cb = FloatArray(GW * GH); val cr = FloatArray(GW * GH)
        for (gy in 0 until GH) {
            val v = ((gy + 0.5f) / GH * m.uh).toInt().coerceIn(0, m.uh - 1)
            for (gx in 0 until GW) {
                val u = ((gx + 0.5f) / GW * m.uw).toInt().coerceIn(0, m.uw - 1)
                val x = m.rx(u, v).coerceIn(0, w - 1); val y = m.ry(u, v).coerceIn(0, h - 1)
                val i = gy * GW + gx
                yg[i] = (yb.get(y * pY.rowStride + x * pY.pixelStride).toInt() and 0xFF).toFloat()
                cb[i] = (ub.get((y shr 1) * pU.rowStride + (x shr 1) * pU.pixelStride).toInt() and 0xFF) - 128f
                cr[i] = (vb.get((y shr 1) * pV.rowStride + (x shr 1) * pV.pixelStride).toInt() and 0xFF) - 128f
            }
        }

        // ---- exposure statistics
        var sum = 0.0; var sum2 = 0.0; var hi = 0; var lo = 0
        for (v in yg) { sum += v; sum2 += v * v; if (v >= 250f) hi++; if (v <= 5f) lo++ }
        val n = yg.size
        val mean = (sum / n).toFloat()
        val std = sqrt(max(0.0, sum2 / n - (sum / n) * (sum / n))).toFloat()

        // ---- gradients (Sobel)
        val gm = FloatArray(GW * GH); val vg = FloatArray(GW * GH); val gxA = FloatArray(GW * GH); val gyA = FloatArray(GW * GH)
        for (r in 1 until GH - 1) for (c in 1 until GW - 1) {
            fun p(rr: Int, cc: Int) = yg[rr * GW + cc]
            val gx = (p(r - 1, c + 1) + 2 * p(r, c + 1) + p(r + 1, c + 1)) - (p(r - 1, c - 1) + 2 * p(r, c - 1) + p(r + 1, c - 1))
            val gy = (p(r + 1, c - 1) + 2 * p(r + 1, c) + p(r + 1, c + 1)) - (p(r - 1, c - 1) + 2 * p(r - 1, c) + p(r - 1, c + 1))
            val i = r * GW + c
            gxA[i] = gx; gyA[i] = gy; gm[i] = sqrt(gx * gx + gy * gy) / 4f; vg[i] = abs(gx) / 4f
        }

        // ---- sharpness (Laplacian variance, centre patch, raw resolution)
        val half = minOf(80, minOf(w, h) / 2 - 2)
        var ls = 0.0; var ls2 = 0.0; var ln = 0
        fun px(x: Int, y: Int) = (yb.get(y * pY.rowStride + x * pY.pixelStride).toInt() and 0xFF)
        for (y in h / 2 - half until h / 2 + half) for (x in w / 2 - half until w / 2 + half) {
            val lap = 4 * px(x, y) - px(x - 1, y) - px(x + 1, y) - px(x, y - 1) - px(x, y + 1)
            ls += lap; ls2 += lap.toDouble() * lap; ln++
        }
        val sharp = (ls2 / ln - (ls / ln) * (ls / ln)).toFloat()

        // ---- centre vs edge brightness (backlight cue)
        var cs = 0f; var cn = 0; var es = 0f; var en = 0
        for (r in 0 until GH) for (c in 0 until GW) {
            val inside = c in (GW * 0.2f).toInt() until (GW * 0.8f).toInt() && r in (GH * 0.25f).toInt() until (GH * 0.75f).toInt()
            if (inside) { cs += yg[r * GW + c]; cn++ } else { es += yg[r * GW + c]; en++ }
        }
        val centerVsEdge = (cs / max(1, cn)) / max(1f, es / max(1, en))

        // ---- horizon (3 vertical strips must agree on the same brightness step)
        val strips = 3; val k = 6
        val rm = Array(strips) { FloatArray(GH) }
        for (y in 0 until GH) for (s in 0 until strips) {
            val x0 = s * GW / strips; val x1 = (s + 1) * GW / strips
            var a = 0f; for (x in x0 until x1) a += yg[y * GW + x]
            rm[s][y] = a / (x1 - x0)
        }
        var best = -1; var bestD = 0f
        for (r in 14 until GH - 14) {
            val ds = FloatArray(strips)
            for (s in 0 until strips) {
                var a = 0f; var b = 0f
                for (i in 1..k) { a += rm[s][r - i]; b += rm[s][r + i - 1] }
                ds[s] = (b - a) / k
            }
            val mean3 = (ds[0] + ds[1] + ds[2]) / 3f
            val ok = ds.all { it * mean3 > 0f && abs(it) > 0.4f * abs(mean3) }
            if (ok && abs(mean3) > bestD) { bestD = abs(mean3); best = r }
        }
        val hStrength = bestD / 255f
        val horizon = if (best >= 0 && hStrength > 0.10f) best.toFloat() / GH else null
        var skyRich = false
        if (best > 4) {
            var s = 0.0; var s2 = 0.0; val cnt = best * GW
            for (i in 0 until cnt) { val v = yg[i]; s += v; s2 += v * v }
            skyRich = sqrt(max(0.0, s2 / cnt - (s / cnt) * (s / cnt))) > 28.0
        }

        val stats = LumaStats(mean, std, hi.toFloat() / n, lo.toFloat() / n, sharp, horizon, hStrength, skyRich, centerVsEdge)
        val grid = LumaGrid(yg, cb, cr, gm, vg, GW, GH)
        return LumaResult(stats, grid, lines(gm, gxA, gyA), symmetry(yg, std, horizon, hStrength))
    }

    // ---------------- Hough-lite: dominant diagonals + convergence point
    private fun lines(gm: FloatArray, gxA: FloatArray, gyA: FloatArray): LineInfo {
        val ab = 36; val rb = 50; val step = 240.0 / rb
        val acc = Array(ab) { FloatArray(rb) }
        var tot = 0f; var vert = 0f; var horz = 0f; var diag = 0f
        for (r in 1 until GH - 1) for (c in 1 until GW - 1) {
            val i = r * GW + c; val mg = gm[i]
            if (mg < 18f) continue
            var a = atan2(gyA[i].toDouble(), gxA[i].toDouble())
            if (a < 0) a += PI
            if (a >= PI) a -= PI
            val abin = (a / PI * ab).toInt().coerceIn(0, ab - 1)
            val rho = c * cos(a) + r * sin(a)
            val rbin = ((rho + 120.0) / step).toInt().coerceIn(0, rb - 1)
            acc[abin][rbin] += mg
            val deg = (a * 180.0 / PI + 90.0) % 180.0   // direction of the edge line, from horizontal
            tot += mg
            if (deg < 12 || deg > 168) horz += mg
            else if (abs(deg - 90) < 12) vert += mg
            else if (deg in 20.0..70.0 || deg in 110.0..160.0) diag += mg
        }
        if (tot < 1f) return LineInfo(null, null, 0f, 0f, 0f)
        data class Pk(val a: Int, val r: Int, val v: Float)
        val peaks = ArrayList<Pk>()
        for (a in 0 until ab) {
            val deg = (((a + 0.5) / ab * 180.0) + 90.0) % 180.0
            if (!(deg in 20.0..70.0 || deg in 110.0..160.0)) continue
            for (r in 0 until rb) if (acc[a][r] > 300f) peaks.add(Pk(a, r, acc[a][r]))
        }
        peaks.sortByDescending { it.v }
        var conv: Pair<Float, Float>? = null
        val p1 = peaks.firstOrNull()
        if (p1 != null) {
            val p2 = peaks.firstOrNull { val d = abs(it.a - p1.a); minOf(d, ab - d) >= 3 }
            if (p2 != null) {
                val a1 = (p1.a + 0.5) / ab * PI; val a2 = (p2.a + 0.5) / ab * PI
                val r1 = p1.r * step - 120.0 + step / 2; val r2 = p2.r * step - 120.0 + step / 2
                val det = sin(a2 - a1)
                if (abs(det) > 0.2) {
                    val x = (r1 * sin(a2) - r2 * sin(a1)) / det
                    val y = (cos(a1) * r2 - cos(a2) * r1) / det
                    val nx = (x / GW).toFloat(); val ny = (y / GH).toFloat()
                    if (nx in -0.15f..1.15f && ny in -0.15f..1.15f) conv = Pair(nx, ny)
                }
            }
        }
        return LineInfo(conv?.first, conv?.second, diag / tot, vert / tot, horz / tot)
    }

    // ---------------- left/right mirror symmetry + water-reflection test around the horizon
    private fun symmetry(y: FloatArray, std: Float, horizon: Float?, hStrength: Float): Symmetry {
        var bestA = GW / 2; var bestS = 999f
        if (std > 25f) {
            for (a in (GW * 0.38f).toInt()..(GW * 0.62f).toInt()) {
                val wd = minOf(a, GW - a); if (wd < GW * 0.3f) continue
                var s = 0f; var cnt = 0
                var r = 0
                while (r < GH) {
                    for (i in 0 until wd) { s += abs(y[r * GW + a - 1 - i] - y[r * GW + a + i]); cnt++ }
                    r += 2
                }
                val d = s / max(1, cnt)
                if (d < bestS) { bestS = d; bestA = a }
            }
        }
        var refl = false
        if (horizon != null && hStrength > 0.10f && std > 25f) {
            val hr = (horizon * GH).toInt(); val span = minOf(hr, GH - hr) - 2
            if (span > 10) {
                var s = 0f; var cnt = 0
                for (i in 1..span) for (c in 0 until GW step 2) { s += abs(y[(hr - i) * GW + c] - y[(hr + i) * GW + c]); cnt++ }
                refl = (s / cnt) < 22f
            }
        }
        return Symmetry(bestA.toFloat() / GW, bestS, refl)
    }

    /** Bright-pixel stats (specular glare / catchlights) inside a face-relative band, measured at full camera resolution. */
    fun bandStats(img: ImageProxy, rot: Int, box: NRect): EyeStats {
        val w = img.width; val h = img.height; val m = Mapper(w, h, rot)
        val p = img.planes[0]; val buf = p.buffer
        val u0 = (box.l * m.uw).toInt().coerceIn(0, m.uw - 1); val u1 = (box.r * m.uw).toInt().coerceIn(u0 + 1, m.uw)
        val v0 = (box.t * m.uh).toInt().coerceIn(0, m.uh - 1); val v1 = (box.b * m.uh).toInt().coerceIn(v0 + 1, m.uh)
        var c240 = 0; var total = 0; var mx = 0
        for (v in v0 until v1) for (u in u0 until u1) {
            val x = m.rx(u, v).coerceIn(0, w - 1); val y = m.ry(u, v).coerceIn(0, h - 1)
            val l = buf.get(y * p.rowStride + x * p.pixelStride).toInt() and 0xFF
            if (l >= 240) c240++
            if (l > mx) mx = l
            total++
        }
        return EyeStats(c240, if (total > 0) c240.toFloat() / total else 0f, mx)
    }
}
