package com.smartframe.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import kotlin.math.abs
import kotlin.math.hypot

data class LensInfo(
    val id: String, val focalEq: Float, val rel: Float, val label: String,
    val apertures: List<Float>, val expMin: Long, val expMax: Long, val isoMin: Int, val isoMax: Int,
    val zoomLo: Float, val zoomHi: Float, val macroAf: Boolean, val hdr: Boolean, val physical: List<String>
)

/** Looks at every rear camera id the system exposes and derives a 35 mm-equivalent focal length + capabilities. */
object LensCatalog {
    fun discover(mgr: CameraManager): List<LensInfo> {
        class Raw(val id: String, val c: CameraCharacteristics, val eq: Float)
        val raws = ArrayList<Raw>()
        for (id in mgr.cameraIdList) {
            val c = try { mgr.getCameraCharacteristics(id) } catch (e: Exception) { continue }
            if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            if (!caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) continue
            val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
            val sz = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val diag = if (sz != null) hypot(sz.width, sz.height) else 0f
            var eq = if (f > 0f && diag > 0f) f * 43.27f / diag else 24f
            if (!eq.isFinite() || eq < 10f || eq > 400f) eq = 24f
            raws.add(Raw(id, c, eq))
        }
        if (raws.isEmpty()) return emptyList()
        val mainEq = raws.minByOrNull { abs(it.eq - 24f) }!!.eq
        return raws.sortedBy { it.eq }.map { r ->
            val c = r.c
            val rel = r.eq / mainEq
            val label = when { rel < 0.8f -> "Ultra-wide"; rel < 1.6f -> "Main"; else -> "Tele" }
            val exp = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            var zLo = 1f; var zHi = (c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f).coerceAtMost(10f)
            if (Build.VERSION.SDK_INT >= 30) {
                c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { zLo = it.lower; zHi = it.upper.coerceAtMost(10f) }
            }
            val phys = if (Build.VERSION.SDK_INT >= 28) c.physicalCameraIds.toList() else emptyList()
            LensInfo(
                id = r.id, focalEq = r.eq, rel = rel, label = label,
                apertures = (c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList() ?: emptyList()).distinct().sorted(),
                expMin = exp?.lower ?: 100_000L, expMax = exp?.upper ?: 500_000_000L,
                isoMin = iso?.lower ?: 50, isoMax = iso?.upper ?: 3200,
                zoomLo = zLo, zoomHi = zHi,
                macroAf = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CameraMetadata.CONTROL_AF_MODE_MACRO) == true,
                hdr = c.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)?.contains(CameraMetadata.CONTROL_SCENE_MODE_HDR) == true,
                physical = phys
            )
        }
    }
}
