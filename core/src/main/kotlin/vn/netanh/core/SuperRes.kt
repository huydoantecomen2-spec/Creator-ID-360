package vn.netanh.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** Một mạng phóng to 4×: vào RGB float CHW [0, 1] cỡ h×w, ra RGB float CHW cỡ 4h×4w. */
interface SuperResNet : Closeable {
    val name: String
    fun run4x(chw: FloatArray, h: Int, w: Int): FloatArray
}

/**
 * Real-ESRGAN compact (realesr-general-x4v3, BSD-3) chạy bằng ONNX Runtime. File .onnx xuất bằng
 * tools/export_onnx.py của bản PC, mức khử nhiễu đã trộn sẵn vào trọng số. Trên Android dùng onnxruntime-android
 * (cùng API ai.onnxruntime), có thể bật NNAPI/XNNPACK qua [options].
 */
class OrtSuperRes(model: ByteArray, override val name: String = "Real-ESRGAN compact",
                  options: OrtSession.SessionOptions = OrtSession.SessionOptions()) : SuperResNet {
    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(model, options)

    override fun run4x(chw: FloatArray, h: Int, w: Int): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1, 3, h.toLong(), w.toLong())).use { x ->
            session.run(mapOf("input" to x)).use { r ->
                val out = r[0] as OnnxTensor
                val buf = out.floatBuffer
                return FloatArray(buf.remaining()).also { buf.get(it) }
            }
        }
    }

    override fun close() = session.close()
}

/** Chạy mạng 4× theo ô có viền chồng, thu mỗi ô về đúng hệ số [scale] ngay sau khi chạy để đỡ tốn bộ nhớ. */
object SuperRes {
    fun upscale(img: Mat, net: SuperResNet, scale: Double, tile: Int = 192, pad: Int = 8,
                check: () -> Unit = {}, say: (String) -> Unit = {}, outSize: Size? = null): Mat {
        val w = img.cols()
        val h = img.rows()
        val outW = outSize?.width?.roundToInt() ?: (w * scale).roundToInt()
        val outH = outSize?.height?.roundToInt() ?: (h * scale).roundToInt()
        val sx = outW.toDouble() / w
        val sy = outH.toDouble() / h
        val out = Mat(outH, outW, CvType.CV_8UC3)
        val ny = ceil(h / tile.toDouble()).toInt()
        val nx = ceil(w / tile.toDouble()).toInt()
        for (iy in 0 until ny) {
            for (ix in 0 until nx) {
                check()
                val x0 = ix * tile; val y0 = iy * tile
                val x1 = min(x0 + tile, w); val y1 = min(y0 + tile, h)
                val px0 = maxOf(x0 - pad, 0); val py0 = maxOf(y0 - pad, 0)
                val px1 = min(x1 + pad, w); val py1 = min(y1 + pad, h)
                val tw = px1 - px0; val th = py1 - py0
                val roi = img.submat(Rect(px0, py0, tw, th))
                val up = matFromChw(net.run4x(chwFromMat(roi), th, tw), th * 4, tw * 4)
                roi.release()
                // phần lõi của ô (bỏ viền) ở toạ độ 4×, rồi thu về toạ độ đích
                val core = up.submat(Rect((x0 - px0) * 4, (y0 - py0) * 4, (x1 - x0) * 4, (y1 - y0) * 4))
                val dx0 = (x0 * sx).roundToInt(); val dy0 = (y0 * sy).roundToInt()
                val dx1 = (x1 * sx).roundToInt(); val dy1 = (y1 * sy).roundToInt()
                if (dx1 > dx0 && dy1 > dy0) {
                    val dst = out.submat(dy0, dy1, dx0, dx1)
                    if (dx1 - dx0 == core.cols() && dy1 - dy0 == core.rows()) core.copyTo(dst)
                    else Imgproc.resize(core, dst, Size((dx1 - dx0).toDouble(), (dy1 - dy0).toDouble()), 0.0, 0.0,
                        if (dx1 - dx0 < core.cols()) Imgproc.INTER_AREA else Imgproc.INTER_CUBIC)
                    dst.release()
                }
                core.release(); up.release()
            }
            say("${net.name}: ${100 * (iy + 1) / ny}%")
        }
        return out
    }

    /** BGR 8UC3 → RGB float CHW [0, 1]. */
    internal fun chwFromMat(bgr: Mat): FloatArray {
        val rgb = Mat()
        Imgproc.cvtColor(bgr, rgb, Imgproc.COLOR_BGR2RGB)
        rgb.convertTo(rgb, CvType.CV_32FC3, 1.0 / 255.0)
        val planes = ArrayList<Mat>(3)
        Core.split(rgb, planes)
        val n = bgr.rows() * bgr.cols()
        val out = FloatArray(3 * n)
        val tmp = FloatArray(n)
        for (c in 0 until 3) {
            planes[c].get(0, 0, tmp)
            System.arraycopy(tmp, 0, out, c * n, n)
            planes[c].release()
        }
        rgb.release()
        return out
    }

    /** RGB float CHW → BGR 8UC3, kẹp [0, 1] và làm tròn như bản PC. */
    internal fun matFromChw(chw: FloatArray, h: Int, w: Int): Mat {
        val n = h * w
        val planes = (2 downTo 0).map { c -> // B, G, R
            Mat(h, w, CvType.CV_32F).also { it.put(0, 0, chw.copyOfRange(c * n, (c + 1) * n)) }
        }
        val f = Mat()
        Core.merge(planes, f)
        planes.forEach { it.release() }
        val out = Mat()
        f.convertTo(out, CvType.CV_8UC3, 255.0) // convertTo tự kẹp 0..255 và làm tròn
        f.release()
        return out
    }
}
