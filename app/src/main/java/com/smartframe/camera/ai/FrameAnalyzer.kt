package com.smartframe.camera.ai

import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions

/** Runs the on-device models (all bundled in the APK) + classical analysis on every camera frame. */
@OptIn(ExperimentalGetImage::class)
class FrameAnalyzer(private val sink: (FrameFacts) -> Unit) : ImageAnalysis.Analyzer {

    private val pose = PoseDetection.getClient(
        PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.STREAM_MODE).build()
    )
    private val faces = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.06f).build()
    )
    private val objects = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects().enableClassification().build()
    )
    private val labeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder().setConfidenceThreshold(0.6f).build()
    )

    private var frame = 0
    private var lastObjects: List<ObjInfo> = emptyList()
    private var lastLabels: List<String> = emptyList()
    private var lastLabelT = 0L

    override fun analyze(image: ImageProxy) {
        try {
            val media = image.image ?: return
            val rot = image.imageInfo.rotationDegrees
            val input = InputImage.fromMediaImage(media, rot)
            val uw = (if (rot % 180 == 0) image.width else image.height).toFloat()
            val uh = (if (rot % 180 == 0) image.height else image.width).toFloat()
            frame++

            val luma = LumaAnalyzer.analyze(image, rot)
            val sk = skeleton(Tasks.await(pose.process(input)), uw, uh)
            val faceList = Tasks.await(faces.process(input)).map { f ->
                val b = f.boundingBox
                val eyes = listOfNotNull(f.leftEyeOpenProbability, f.rightEyeOpenProbability).minOrNull()
                FaceInfo(NRect(b.left / uw, b.top / uh, b.right / uw, b.bottom / uh).clamp(), f.smilingProbability, eyes, f.headEulerAngleY)
            }
            if (frame % 3 == 0) {
                lastObjects = Tasks.await(objects.process(input)).map { o ->
                    val b = o.boundingBox
                    ObjInfo(NRect(b.left / uw, b.top / uh, b.right / uw, b.bottom / uh).clamp(), o.labels.firstOrNull()?.text)
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastLabelT > 1500) {
                lastLabelT = now
                lastLabels = Tasks.await(labeler.process(input)).map { it.text.lowercase() }
            }
            // Eye band of the biggest face: glare / catchlight measurement at full resolution
            val main = faceList.maxByOrNull { it.box.area }
            val eye = main?.let {
                val b = it.box
                LumaAnalyzer.bandStats(image, rot, NRect(b.l, b.t + b.h * 0.18f, b.r, b.t + b.h * 0.50f))
            }
            sink(FrameFacts(sk, faceList, lastObjects, lastLabels, luma.stats, luma.grid, luma.lines, luma.sym, eye, now))
        } catch (t: Throwable) {
            Log.w("FrameAnalyzer", "analysis failed: ${t.message}")
        } finally {
            image.close()
        }
    }

    private fun skeleton(p: Pose, w: Float, h: Float): Skeleton? {
        val map = HashMap<Joint, P>()
        fun put(j: Joint, type: Int) {
            p.getPoseLandmark(type)?.let { map[j] = P(it.position.x / w, it.position.y / h, it.inFrameLikelihood) }
        }
        put(Joint.NOSE, PoseLandmark.NOSE)
        put(Joint.L_SH, PoseLandmark.LEFT_SHOULDER); put(Joint.R_SH, PoseLandmark.RIGHT_SHOULDER)
        put(Joint.L_EL, PoseLandmark.LEFT_ELBOW); put(Joint.R_EL, PoseLandmark.RIGHT_ELBOW)
        put(Joint.L_WR, PoseLandmark.LEFT_WRIST); put(Joint.R_WR, PoseLandmark.RIGHT_WRIST)
        put(Joint.L_HIP, PoseLandmark.LEFT_HIP); put(Joint.R_HIP, PoseLandmark.RIGHT_HIP)
        put(Joint.L_KN, PoseLandmark.LEFT_KNEE); put(Joint.R_KN, PoseLandmark.RIGHT_KNEE)
        put(Joint.L_AN, PoseLandmark.LEFT_ANKLE); put(Joint.R_AN, PoseLandmark.RIGHT_ANKLE)
        put(Joint.L_EAR, PoseLandmark.LEFT_EAR); put(Joint.R_EAR, PoseLandmark.RIGHT_EAR)
        put(Joint.L_EYE, PoseLandmark.LEFT_EYE); put(Joint.R_EYE, PoseLandmark.RIGHT_EYE)
        put(Joint.L_IDX, PoseLandmark.LEFT_INDEX); put(Joint.R_IDX, PoseLandmark.RIGHT_INDEX)
        val good = map.values.count { it.conf > 0.5f }
        return if (good >= 5) map else null
    }

    fun close() { pose.close(); faces.close(); objects.close(); labeler.close() }
}
