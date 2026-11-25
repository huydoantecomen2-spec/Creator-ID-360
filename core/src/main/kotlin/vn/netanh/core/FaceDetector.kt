package vn.netanh.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dò mặt + 5 điểm mốc bằng RetinaFace MobileNet-0.25 (facexlib, MIT, 1,7 MB) qua ONNX Runtime.
 * Giải mã giống facexlib: PriorBox min_sizes [[16,32],[64,128],[256,512]], steps [8,16,32], variance [0,1; 0,2],
 * ngưỡng tin cậy 0,8, NMS 0,4. Ảnh lớn được thu về cạnh dài [maxSide] trước khi dò.
 */
class FaceDetector(model: ByteArray, options: OrtSession.SessionOptions = OrtSession.SessionOptions(),
                   private val maxSide: Int = 640) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(model, options)

    fun detect(img: Mat, confThreshold: Float = 0.8f, nmsThreshold: Float = 0.4f): List<Face> {
        val k = min(1.0, maxSide.toDouble() / max(img.cols(), img.rows()))
        val src = if (k < 1) Mat().also {
            Imgproc.resize(img, it, Size((img.cols() * k).roundToInt().toDouble(), (img.rows() * k).roundToInt().toDouble()),
                0.0, 0.0, Imgproc.INTER_AREA)
        } else img
        val h = src.rows(); val w = src.cols()
        val f = Mat(); src.convertTo(f, CvType.CV_32FC3)
        if (src !== img) src.release()
        val planes = ArrayList<Mat>(3); Core.split(f, planes); f.release()
        val n = h * w
        val chw = FloatArray(3 * n)
        val tmp = FloatArray(n)
        for (c in 0 until 3) { planes[c].get(0, 0, tmp); System.arraycopy(tmp, 0, chw, c * n, n); planes[c].release() }

        val (loc, conf, landm) = OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1, 3, h.toLong(), w.toLong())).use { x ->
            session.run(mapOf("input" to x)).use { r ->
                fun arr(i: Int) = (r[i] as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                Triple(arr(0), arr(1), arr(2))
            }
        }
        val priors = priors(h, w)
        val cand = ArrayList<Face>()
        val sx = w / k; val sy = h / k // toạ độ chuẩn hoá → điểm ảnh của ảnh gốc
        for (i in 0 until priors.size / 4) {
            val score = conf[i * 2 + 1]
            if (score <= confThreshold) continue
            val pcx = priors[i * 4]; val pcy = priors[i * 4 + 1]; val pw = priors[i * 4 + 2]; val ph = priors[i * 4 + 3]
            val cx = pcx + loc[i * 4] * 0.1 * pw
            val cy = pcy + loc[i * 4 + 1] * 0.1 * ph
            val bw = pw * exp(loc[i * 4 + 2] * 0.2)
            val bh = ph * exp(loc[i * 4 + 3] * 0.2)
            val box = doubleArrayOf((cx - bw / 2) * sx, (cy - bh / 2) * sy, (cx + bw / 2) * sx, (cy + bh / 2) * sy, score.toDouble())
            val lm = Array(5) { j ->
                doubleArrayOf((pcx + landm[i * 10 + 2 * j] * 0.1 * pw) * sx, (pcy + landm[i * 10 + 2 * j + 1] * 0.1 * ph) * sy)
            }
            cand += Face(box, lm)
        }
        cand.sortByDescending { it.box[4] }
        val keep = ArrayList<Face>()
        for (c in cand) if (keep.none { iou(it.box, c.box) > nmsThreshold }) keep += c
        return keep
    }

    private fun priors(h: Int, w: Int): FloatArray {
        val out = ArrayList<Float>()
        val minSizes = arrayOf(intArrayOf(16, 32), intArrayOf(64, 128), intArrayOf(256, 512))
        val steps = intArrayOf(8, 16, 32)
        for (k in 0 until 3) {
            val fh = ceil(h / steps[k].toDouble()).toInt(); val fw = ceil(w / steps[k].toDouble()).toInt()
            for (i in 0 until fh) for (j in 0 until fw) for (ms in minSizes[k]) {
                out += ((j + 0.5f) * steps[k] / w); out += ((i + 0.5f) * steps[k] / h)
                out += (ms.toFloat() / w); out += (ms.toFloat() / h)
            }
        }
        return out.toFloatArray()
    }

    /** IoU kiểu py_cpu_nms của facexlib (cộng 1 vào cạnh). */
    private fun iou(a: DoubleArray, b: DoubleArray): Double {
        val xx1 = max(a[0], b[0]); val yy1 = max(a[1], b[1]); val xx2 = min(a[2], b[2]); val yy2 = min(a[3], b[3])
        val inter = max(0.0, xx2 - xx1 + 1) * max(0.0, yy2 - yy1 + 1)
        val area = { r: DoubleArray -> (r[2] - r[0] + 1) * (r[3] - r[1] + 1) }
        return inter / (area(a) + area(b) - inter)
    }

    override fun close() = session.close()
}
