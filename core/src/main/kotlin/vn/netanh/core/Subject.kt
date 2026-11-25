package vn.netanh.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.hypot
import kotlin.math.min

/** Căn mặt theo 5 điểm mốc. */
object Align {
    /**
     * Phép đồng dạng (xoay, co giãn đều, dời) khớp [src] → [dst] theo bình phương tối thiểu, ma trận 2×3 (CV_64F). Với 2
     * chiều và không cho lật, nghiệm Umeyama có dạng đóng: a = Σ(x'x + y'y)/Σ|p|², b = Σ(y'x − x'y)/Σ|p|².
     */
    fun similarity(src: Array<DoubleArray>, dst: Array<DoubleArray>): Mat {
        val n = src.size
        val sx = src.sumOf { it[0] } / n; val sy = src.sumOf { it[1] } / n
        val dx = dst.sumOf { it[0] } / n; val dy = dst.sumOf { it[1] } / n
        var num1 = 0.0; var num2 = 0.0; var den = 0.0
        for (i in 0 until n) {
            val x = src[i][0] - sx; val y = src[i][1] - sy
            val u = dst[i][0] - dx; val v = dst[i][1] - dy
            num1 += u * x + v * y; num2 += v * x - u * y; den += x * x + y * y
        }
        val a = num1 / den; val b = num2 / den
        val m = Mat(2, 3, CvType.CV_64F)
        m.put(0, 0, a, -b, dx - (a * sx - b * sy), b, a, dy - (b * sx + a * sy))
        return m
    }
}

/** Tuổi, giới tính đoán được của một mặt (chỉ dùng để chọn preset, không lưu, không gửi đi đâu). */
data class FaceAttr(val age: Double, val pChild: Double, val pElder: Double, val pMale: Double, val subject: String,
                    val confidence: Double) {
    val label: String get() = "${FaceStyles.SUBJECTS[subject]} (~${Math.round(age)} tuổi)"
}

/**
 * Đoán tuổi và giới tính từng mặt, cổng của net_anh/subject.py bản PC: model ResNet của Cydral Technology
 * (dlib-models, CC0 1.0), bản ONNX của gói age-and-gender (mowshon, MIT): 64×64 cho tuổi (81 lớp 0–80), 32×32 cho giới
 * tính. Mặt căn như dlib get_face_chip_details (lề 0,2) từ 5 điểm RetinaFace, RGB trừ trung bình kênh rồi chia 256.
 */
class AgeGender(ageModel: ByteArray, genderModel: ByteArray,
                options: OrtSession.SessionOptions = OrtSession.SessionOptions()) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val age = env.createSession(ageModel, options)
    private val gender = env.createSession(genderModel, options)

    companion object {
        val AGE_BINS = DoubleArray(81) { if (it == 0) 0.25 else it.toDouble() }
        val MEANS_RGB = doubleArrayOf(122.781998, 117.000999, 104.297997)
        const val AGE_SIZE = 64
        const val GENDER_SIZE = 32
        const val PADDING = 0.2
        const val CHILD_MAX = 12
        const val ELDER_MIN = 60
        const val CHILD_P = 0.5
        const val ELDER_P = 0.5
        const val GENDER_SURE = 0.65
        /** Mặt chuẩn của dlib (0..1) cho 5 điểm RetinaFace: tâm hai mắt, chóp mũi, hai khoé miệng. */
        val TEMPLATE = arrayOf(doubleArrayOf(0.22733006, 0.22139585), doubleArrayOf(0.75281396, 0.22123280),
            doubleArrayOf(0.490127, 0.515625), doubleArrayOf(0.254149, 0.780233), doubleArrayOf(0.726104, 0.780233))

        fun classify(ageProb: FloatArray, pMale: Double): FaceAttr {
            val s = ageProb.sumOf { it.toDouble() }.coerceAtLeast(1e-9)
            val p = DoubleArray(ageProb.size) { ageProb[it] / s }
            val age = p.indices.sumOf { p[it] * AGE_BINS[it] }
            val pChild = (0..CHILD_MAX).sumOf { p[it] }
            val pElder = (ELDER_MIN until p.size).sumOf { p[it] }
            val (subj, conf) = when {
                pChild >= CHILD_P -> "child" to pChild
                pElder >= ELDER_P -> "elder" to pElder
                pMale >= GENDER_SURE -> "man" to pMale
                1 - pMale >= GENDER_SURE -> "woman" to 1 - pMale
                else -> "adult" to 1 - pChild - pElder
            }
            return FaceAttr(age, pChild, pElder, pMale, subj, conf)
        }

        /** Mặt căn size×size (RGB float, đã chuẩn hoá) như dlib: thu nhỏ dần theo kim tự tháp trước để khỏi răng cưa. */
        fun chip(img: Mat, lm5: Array<DoubleArray>, size: Int, out: FloatArray, offset: Int) {
            val dst = Array(5) { i -> DoubleArray(2) { j -> (PADDING + TEMPLATE[i][j]) / (2 * PADDING + 1) * size } }
            val m = Align.similarity(lm5, dst)
            val mv = DoubleArray(6); m.get(0, 0, mv)
            var src = img
            while (hypot(mv[0], mv[1]) < 0.5 && min(src.rows(), src.cols()) > 2 * size) {
                val d = Mat(); Imgproc.pyrDown(src, d)
                if (src !== img) src.release()
                src = d
                mv[0] *= 2; mv[1] *= 2; mv[3] *= 2; mv[4] *= 2
            }
            m.put(0, 0, *mv)
            val c = Mat(); Imgproc.warpAffine(src, c, m, Size(size.toDouble(), size.toDouble()), Imgproc.INTER_LINEAR,
                Core.BORDER_CONSTANT, Scalar(0.0, 0.0, 0.0))
            if (src !== img) src.release()
            m.release()
            val px = ByteArray(size * size * 3); c.get(0, 0, px); c.release()
            val n = size * size
            for (i in 0 until n) for (ch in 0 until 3) { // BGR → RGB, NCHW
                val v = px[i * 3 + (2 - ch)].toInt() and 0xff
                out[offset + ch * n + i] = ((v - MEANS_RGB[ch]) / 256.0).toFloat()
            }
        }
    }

    private fun run(s: OrtSession, img: Mat, faces: List<Array<DoubleArray>>, size: Int): FloatArray {
        val per = 3 * size * size
        val x = FloatArray(per * faces.size)
        faces.forEachIndexed { i, lm -> chip(img, lm, size, x, i * per) }
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(faces.size.toLong(), 3, size.toLong(), size.toLong())).use { t ->
            s.run(mapOf(s.inputNames.first() to t)).use { r ->
                (r[0] as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
            }
        }
    }

    /** Tuổi, giới tính cho từng mặt (5 điểm mốc theo toạ độ [img], ảnh BGR 8 bit). */
    fun classify(img: Mat, faces: List<Array<DoubleArray>>): List<FaceAttr> {
        if (faces.isEmpty()) return emptyList()
        val pa = run(age, img, faces, AGE_SIZE)
        val pg = run(gender, img, faces, GENDER_SIZE)
        val k = pa.size / faces.size
        return faces.indices.map { i -> classify(pa.copyOfRange(i * k, (i + 1) * k), pg[i * 2 + 1].toDouble()) }
    }

    override fun close() { age.close(); gender.close() }
}
