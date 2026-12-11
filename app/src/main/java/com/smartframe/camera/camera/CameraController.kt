package com.smartframe.camera.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.Camera
import androidx.camera.core.CameraFilter
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.smartframe.camera.ai.CamState
import com.smartframe.camera.ai.ShotStyle
import com.smartframe.camera.ai.StylePresets
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@OptIn(ExperimentalCamera2Interop::class)
class CameraController(private val ctx: Context) {
    private val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
    val lenses: List<LensInfo> = try { LensCatalog.discover(mgr) } catch (e: Exception) { emptyList() }
    private val mainLens: LensInfo? = lenses.firstOrNull { abs(it.rel - 1f) < 0.01f } ?: lenses.firstOrNull()
    private val mainEq: Float = mainLens?.focalEq ?: 24f

    val zoomAbs = MutableStateFlow(1f)
    val zoomMin = MutableStateFlow(lenses.minOfOrNull { it.rel * it.zoomLo } ?: 1f)
    val zoomMax = MutableStateFlow(lenses.maxOfOrNull { it.rel * it.zoomHi } ?: 5f)
    val apertureNow = MutableStateFlow<Float?>(null)     // null = automatic
    val apertureControllable = MutableStateFlow(false)
    val apertureList = MutableStateFlow<List<Float>>(emptyList())
    val evIndex = MutableStateFlow(0)
    val evRange = MutableStateFlow(Pair(0, 0))
    val flashOn = MutableStateFlow(false)
    val hasFlash = MutableStateFlow(false)
    val hdrOn = MutableStateFlow(false)
    val hdrSupported = MutableStateFlow(false)
    val burst = MutableStateFlow(false)
    val lensLabel = MutableStateFlow("")

    private var evStep = 0.33f
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var activeLens: LensInfo? = null
    private var owner: LifecycleOwner? = null
    private var previewView: PreviewView? = null
    private var analyzer: ImageAnalysis.Analyzer? = null
    private var exec: ExecutorService? = null
    private var macro = false
    private var frame = 0
    private val apCtl = ApertureController()

    fun start(owner: LifecycleOwner, pv: PreviewView, analyzer: ImageAnalysis.Analyzer, exec: ExecutorService) {
        this.owner = owner; previewView = pv; this.analyzer = analyzer; this.exec = exec
        val f = ProcessCameraProvider.getInstance(ctx)
        f.addListener({
            provider = f.get()
            bindLens(mainLens, 1f)
        }, ContextCompat.getMainExecutor(ctx))
    }

    fun release() { provider?.unbindAll() }

    // ---------------------------------------------------------------- binding
    private fun selectorFor(l: LensInfo?): CameraSelector {
        if (l == null) return CameraSelector.DEFAULT_BACK_CAMERA
        return CameraSelector.Builder().addCameraFilter(CameraFilter { infos ->
            infos.filter { Camera2CameraInfo.from(it).cameraId == l.id }
        }).build()
    }

    private fun bindLens(lens: LensInfo?, absZoom: Float?) {
        val p = provider ?: return; val own = owner ?: return; val pv = previewView ?: return
        val an = analyzer ?: return; val ex = exec ?: return
        p.unbindAll()
        val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build()).build()
            .also { it.setSurfaceProvider(pv.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            .also { it.setAnalyzer(ex, an) }
        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(97)
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE).build())
            .build()
        capture.flashMode = if (flashOn.value) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF

        var used = lens
        val cam: Camera = try {
            p.bindToLifecycle(own, selectorFor(lens), preview, analysis, capture)
        } catch (e: Exception) {
            Log.w(TAG, "Lens ${lens?.id} not bindable (${e.message}); falling back to default back camera")
            p.unbindAll(); used = null
            p.bindToLifecycle(own, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)
        }
        camera = cam; imageCapture = capture
        activeLens = used ?: mainLens
        val al = activeLens
        lensLabel.value = al?.let { "${it.label} ${"%.1f".format(it.rel)}×" } ?: "Camera"
        apertureNow.value = null
        apertureList.value = al?.apertures ?: emptyList()
        apertureControllable.value = (al?.apertures?.size ?: 0) > 1
        hdrSupported.value = al?.hdr == true
        if (al != null) { apCtl.expMin = al.expMin; apCtl.expMax = al.expMax; apCtl.isoMin = al.isoMin; apCtl.isoMax = al.isoMax }
        apCtl.reset()
        val es = cam.cameraInfo.exposureState
        evRange.value = Pair(es.exposureCompensationRange.lower, es.exposureCompensationRange.upper)
        evStep = es.exposureCompensationStep.toFloat().let { if (it > 0f) it else 0.33f }
        evIndex.value = 0
        hasFlash.value = cam.cameraInfo.hasFlashUnit()
        val zs = cam.cameraInfo.zoomState.value
        if (zs != null && lenses.size <= 1) { zoomMin.value = zs.minZoomRatio; zoomMax.value = minOf(zs.maxZoomRatio, 10f) }
        val z = (absZoom ?: zoomAbs.value).coerceIn(zoomMin.value, zoomMax.value)
        cam.cameraControl.setZoomRatio((z / (al?.rel ?: 1f)).coerceAtLeast(0.1f))
        zoomAbs.value = z
        applyC2()
    }

    // ---------------------------------------------------------------- zoom / lens
    fun setZoomAbs(target: Float) {
        val z = target.coerceIn(zoomMin.value, zoomMax.value)
        val best = lenses.filter { it.rel <= z * 1.02f }.maxByOrNull { it.rel }
        if (lenses.size > 1 && best != null && best.id != activeLens?.id) { bindLens(best, z); return }
        camera?.cameraControl?.setZoomRatio((z / (activeLens?.rel ?: 1f)).coerceAtLeast(0.1f))
        zoomAbs.value = z
    }

    // ---------------------------------------------------------------- aperture / exposure
    fun setAperture(f: Float?) {
        if (f != null && !apertureControllable.value) return
        apertureNow.value = f
        if (f != null) apCtl.reset()
        applyC2()
    }
    fun snapAperture(target: Float): Float? = apertureList.value.minByOrNull { abs(it - target) }
    fun cycleAperture() {
        val l = apertureList.value
        if (l.size < 2) return
        val cur = apertureNow.value
        val next = if (cur == null) l.first() else l.getOrNull(l.indexOfFirst { abs(it - cur) < 0.01f } + 1)
        setAperture(next)
    }
    fun setEv(i: Int) {
        val (lo, hi) = evRange.value
        evIndex.value = i.coerceIn(lo, hi)
        camera?.cameraControl?.setExposureCompensationIndex(evIndex.value)
    }
    fun evStops(): Float = evIndex.value * evStep
    fun evLabel(): String = "%+.1f".format(evStops())

    /** Called for every analysed frame: keeps manual-aperture exposure converged. */
    fun onLuma(mean: Float) {
        if (apertureNow.value == null) return
        frame++
        if (frame % 4 != 0) return
        apCtl.update(mean, evStops())
        applyC2()
    }

    fun setFlash(on: Boolean) {
        flashOn.value = on
        imageCapture?.flashMode = if (on) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
    }
    fun setHdr(on: Boolean) { hdrOn.value = on && hdrSupported.value; applyC2() }

    fun applyPreset(s: ShotStyle) {
        setZoomAbs(StylePresets.zoom(s, zoomMin.value, zoomMax.value))
        macro = s == ShotStyle.MACRO
        if (s == ShotStyle.PET) setFlash(false)
        applyC2()
    }

    /** Re-applies every Camera2 override (macro AF, HDR scene mode, manual aperture exposure) in one go. */
    private fun applyC2() {
        val cam = camera ?: return
        val l = activeLens
        val b = CaptureRequestOptions.Builder()
        if (macro && l?.macroAf == true)
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_MACRO)
        val ap = apertureNow.value
        if (ap != null && apertureControllable.value) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.LENS_APERTURE, ap)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, apCtl.exposureNs)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, apCtl.iso)
        } else if (hdrOn.value && hdrSupported.value) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
            b.setCaptureRequestOption(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_HDR)
        }
        try { Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(b.build()) }
        catch (e: Exception) { Log.w(TAG, "camera2 options rejected: ${e.message}") }
    }

    // ---------------------------------------------------------------- focus / metering
    fun focusAt(px: Float, py: Float) {
        val cam = camera ?: return; val pv = previewView ?: return
        val pt = pv.meteringPointFactory.createPoint(px, py)
        cam.cameraControl.startFocusAndMetering(
            FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                .setAutoCancelDuration(4, TimeUnit.SECONDS).build()
        )
    }
    fun focusNorm(nx: Float, ny: Float) {
        val pv = previewView ?: return
        focusAt(nx * pv.width, ny * pv.height)
    }

    fun camState() = CamState(mainEq * zoomAbs.value, zoomAbs.value, zoomMin.value, zoomMax.value, flashOn.value)

    // ---------------------------------------------------------------- capture
    fun takePhoto(onResult: (String) -> Unit) {
        val n = if (burst.value) 4 else 1
        shoot(n, n, onResult)
    }

    private fun shoot(left: Int, total: Int, cb: (String) -> Unit) {
        val ic = imageCapture ?: return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "SmartFrame_$stamp")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/SmartFrame")
        }
        val opts = ImageCapture.OutputFileOptions.Builder(ctx.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv).build()
        ic.takePicture(opts, ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                if (left > 1) shoot(left - 1, total, cb)
                else cb(if (total > 1) "Burst of $total saved ✓" else "Saved to Pictures/SmartFrame ✓")
            }
            override fun onError(e: ImageCaptureException) { cb("Capture error: ${e.message}") }
        })
    }

    // ---------------------------------------------------------------- diagnostics for the (i) dialog
    fun diagnostics(): String {
        val sb = StringBuilder()
        sb.appendLine("Rear cameras exposed to apps: ${lenses.size}")
        for (l in lenses) {
            sb.appendLine("• id ${l.id}: ${l.label}, ≈${l.focalEq.toInt()} mm eq (${"%.1f".format(l.rel)}×)")
            sb.appendLine("   apertures: ${if (l.apertures.isEmpty()) "none reported" else l.apertures.joinToString { "f/$it" }}")
            sb.appendLine("   zoom ${"%.1f".format(l.zoomLo)}–${"%.1f".format(l.zoomHi)}×, macro AF: ${l.macroAf}, HDR scene: ${l.hdr}")
            sb.appendLine("   ISO ${l.isoMin}–${l.isoMax}, physical ids: ${l.physical.ifEmpty { listOf("-") }.joinToString()}")
            try {
                val map: StreamConfigurationMap? = mgr.getCameraCharacteristics(l.id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val norm = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
                val hi = map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
                sb.appendLine("   max JPEG: ${norm?.let { "${it.width}×${it.height}" } ?: "?"}, high-res: ${hi?.let { "${it.width}×${it.height}" } ?: "none"}")
            } catch (e: Exception) { /* ignore */ }
        }
        sb.appendLine()
        sb.appendLine("Active: ${lensLabel.value}; aperture control: ${if (apertureControllable.value) "available" else "not exposed by system"}")
        sb.appendLine("HDR scene mode: ${hdrSupported.value}; flash: ${hasFlash.value}")
        return sb.toString()
    }

    companion object { private const val TAG = "CameraController" }
}
