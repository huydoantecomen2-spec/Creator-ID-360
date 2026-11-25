package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * Tông tươi sáng, trong trẻo (bước cuối, sau làm nét và tăng màu), cổng của net_anh/tone.py bản PC.
 *
 * huy thấy ảnh sau sửa "u ám". Đo bản PC (tools/tone_bench.py): Tự động giữ nguyên độ sáng ảnh gốc, cân bằng trắng làm
 * ảnh tông ấm nhạt màu đi tới 30 %, ảnh quá sáng sau khi hạ sáng mất 10–30 % độ tươi màu. Bước này:
 *  1. Nâng tông giữa Y' = Y + a·Y·(1 − Y): đen vẫn đen, trắng vẫn trắng. a theo tông giữa (trung vị Y; có mặt thì Y giữa
 *     mặt, mặt sáng trong cảnh tối thì trung bình mặt và cảnh): dưới 0,60 càng nhiều càng nâng. Ảnh tối có chủ ý (trung
 *     vị dưới 0,06: đêm, vũ trụ) không nâng.
 *  2. Làm trong: mức đen (phân vị 0,5 của Y, tối đa 0,08) kéo về 0. R, G, B nhân cùng tỉ lệ nên giữ màu. Kênh lớn nhất
 *     qua vai mềm từ [KNEE] (không dùng quá [HEAD] khoảng còn lại tới 255, không thấp hơn đường cong áp cho chính nó):
 *     màu rực sáng không bị dồn về 255 (ảnh tông ấm ở mức 1: cắt cứng làm điểm cháy từ 3,9 % lên 23 %, vai mềm 4,0 %).
 *  3. Rõ khối nhẹ, độ rực (màu nhạt tăng nhiều, da tăng ít) như [Color].
 *  4. Da trong vùng mặt sáng thêm, bớt vàng; vùng trắng gần trung tính được gỡ ám. Màu bị đẩy ra ngoài dải qua cùng vai
 *     mềm (nhân cả 3 kênh, giữ sắc màu) thay vì cắt riêng kênh đó ở 255.
 * Hình đồ hoạ giữ nguyên. Kết quả khớp bản PC (ảnh mẫu do tools/make_tone_fixtures.py tạo).
 */
object Tone {
    const val LIFT_MAX = 0.55
    const val KEY_TARGET = 0.60
    const val KEY_SPAN = 0.25
    const val LOW_KEY_0 = 0.06
    const val LOW_KEY_1 = 0.18
    const val HAZE = 0.6
    const val HAZE_MAX = 0.08
    const val KNEE = 0.85
    const val HEAD = 0.75
    const val CLARITY = 0.20
    const val VIBRANCE = 0.30
    const val SKIN_L = 4.0
    const val SKIN_B = 0.15
    const val WHITE_CLEAN = 0.5
    const val WHITE_L = 70.0
    const val WHITE_C = 20.0

    /** (a, b0): hệ số nâng tông giữa và mức đen được kéo về 0. [boxes]: khung mặt (x1, y1, x2, y2) theo toạ độ [img]. */
    fun plan(img: Mat, boxes: List<DoubleArray>, amount: Double): Pair<Double, Double> {
        if (amount <= 1e-3) return 0.0 to 0.0
        val (small, k) = Exposure.small(img, 256)
        val y = Exposure.luma(small)
        val h = small.rows(); val w = small.cols()
        if (small !== img) small.release()
        val sorted = y.copyOf().also { it.sort() }
        val med = Exposure.pct(sorted, 50.0)
        var key = med
        if (boxes.isNotEmpty()) {
            val fy = Exposure.faceLuma(y, h, w, boxes, k).first
            if (!fy.isNaN()) key = min(fy, 0.5 * (fy + med))
        }
        val low = ((med - LOW_KEY_0) / (LOW_KEY_1 - LOW_KEY_0)).coerceIn(0.0, 1.0)
        val a = amount * LIFT_MAX * ((KEY_TARGET - key) / KEY_SPAN).coerceIn(0.0, 1.0) * low
        val b0 = amount * HAZE * min(Exposure.pct(sorted, 0.5), HAZE_MAX)
        return a to b0
    }

    private val KF = KNEE.toFloat()
    private val K1 = (1 - KNEE).toFloat()
    private val HF = HEAD.toFloat()

    /**
     * Kênh lớn nhất mới (0..1) khi muốn đưa kênh lớn nhất từ [base] lên [m]: qua vai mềm từ [KNEE] tới 1 (tanh, độ dốc
     * liền), không dùng quá phần [HEAD] của khoảng còn lại từ [base] tới 1, nhưng không thấp hơn min(m, floor).
     */
    internal fun shoulder(m: Float, base: Float, floor: Float): Float {
        var soft = min(m, KF) + K1 * tanh(max(m - KF, 0f) / K1)
        soft = min(soft, base + HF * (1f - base))
        return max(soft, min(m, floor))
    }

    /** Hình đồ hoạ (logo, hình vẽ): xét trên ảnh vào, trước khi phóng to (ảnh sau AI có thêm màu trung gian). */
    fun isGraphic(img: Mat): Boolean {
        val (s640, _) = Exposure.small(img)
        val g = Exposure.isGraphic(s640)
        if (s640 !== img) s640.release()
        return g
    }

    /**
     * Tông tươi sáng mức [amount] 0..1. Trả (ảnh, ghi chú); ảnh giữ nguyên (cùng đối tượng) khi tắt hoặc là hình đồ hoạ.
     * [graphic]: ảnh vào là hình đồ hoạ (Enhancer xét trên ảnh gốc); null thì xét trên [img].
     */
    fun brightClear(img: Mat, amount: Double, boxes: List<DoubleArray> = emptyList(), graphic: Boolean? = null): Pair<Mat, String> {
        val amt = amount.coerceIn(0.0, 1.0)
        if (amt <= 1e-3) return img to ""
        if (graphic ?: isGraphic(img)) return img to ""
        val (a, b0) = plan(img, boxes, amt)

        // 1–2. nâng tông giữa và kéo mức đen, nhân R, G, B cùng tỉ lệ (như Exposure), kênh lớn nhất qua vai mềm
        val lifted = Mat(img.rows(), img.cols(), CvType.CV_8UC3)
        val af = a.toFloat(); val b0f = b0.toFloat(); val den = (1 - b0).toFloat()
        fun curve(v: Float): Float { val v1 = ((v - b0f) / den).coerceIn(0f, 1f); return v1 + af * v1 * (1f - v1) }
        Exposure.bands(img, lifted) { _, n, px ->
            for (i in 0 until n * img.cols()) {
                val j = 3 * i
                val b = px[j].toInt() and 0xff; val g = px[j + 1].toInt() and 0xff; val r = px[j + 2].toInt() and 0xff
                val y = Exposure.lumaAt(px, j)
                val mx = max(b, max(g, r)) / 255f
                val m1 = mx * curve(y) / max(y, 1e-4f)
                val m2 = shoulder(m1, mx, curve(mx))
                val k = if (y < 1e-4f || mx < 1e-4f) 1f else m2 / max(mx, 1e-4f)
                px[j] = (b * k + 0.5f).coerceIn(0f, 255f).toInt().toByte()
                px[j + 1] = (g * k + 0.5f).coerceIn(0f, 255f).toInt().toByte()
                px[j + 2] = (r * k + 0.5f).coerceIn(0f, 255f).toInt().toByte()
            }
        }

        // 3–4. Lab: rõ khối, độ rực, da, vùng trắng
        val f = Mat(); lifted.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val lab = Mat(); Imgproc.cvtColor(f, lab, Imgproc.COLOR_BGR2Lab); f.release()
        val ch = ArrayList<Mat>(3); Core.split(lab, ch); lab.release()
        val L = ch[0]; val A = ch[1]; val B = ch[2]
        val skin = Color.skinMask(img)
        Color.clarity(L, amt * CLARITY, max(img.cols(), img.rows()))
        Core.min(L, Scalar(100.0), L); Core.max(L, Scalar(0.0), L)
        Color.vibrance(A, B, amt * VIBRANCE, skin)
        if (boxes.isNotEmpty()) {
            val sf = Wb.faceRegionMask(img.rows(), img.cols(), boxes)
            Core.multiply(sf, skin, sf)
            Core.scaleAdd(sf, amt * SKIN_L, L, L)
            val pos = Mat(); Core.max(B, Scalar(0.0), pos)
            Core.multiply(pos, sf, pos)
            Core.scaleAdd(pos, -amt * SKIN_B, B, B)
            pos.release(); sf.release()
        }
        skin.release()
        // w = kẹp((L − 70)/20) · kẹp(1 − sắc độ/20) · amount·WHITE_CLEAN; a, b nhân (1 − w)
        val wl = Mat(); Core.subtract(L, Scalar(WHITE_L), wl); Core.multiply(wl, Scalar(1 / 20.0), wl)
        Core.min(wl, Scalar(1.0), wl); Core.max(wl, Scalar(0.0), wl)
        val wc = Mat(); Core.magnitude(A, B, wc); Core.multiply(wc, Scalar(-1 / WHITE_C), wc); Core.add(wc, Scalar(1.0), wc)
        Core.min(wc, Scalar(1.0), wc); Core.max(wc, Scalar(0.0), wc)
        Core.multiply(wl, wc, wl); wc.release()
        Core.multiply(wl, Scalar(-amt * WHITE_CLEAN), wl); Core.add(wl, Scalar(1.0), wl)
        Core.multiply(A, wl, A); Core.multiply(B, wl, B); wl.release()
        Core.min(L, Scalar(100.0), L); Core.max(L, Scalar(0.0), L)
        val merged = Mat(); Core.merge(listOf(L, A, B), merged); ch.forEach { it.release() }
        val bgr = Mat(); Imgproc.cvtColor(merged, bgr, Imgproc.COLOR_Lab2BGR); merged.release()
        val out = Mat(img.rows(), img.cols(), CvType.CV_8UC3)
        finish(bgr, lifted, out); bgr.release(); lifted.release()
        val mid = a / 2
        val note = if (mid >= 0.02) "Tông tươi sáng: tông giữa sáng thêm ${(100 * mid + 0.5).toInt()} %, làm trong, tăng độ rực nhẹ"
        else "Tông tươi sáng: làm trong, tăng độ rực nhẹ"
        return out to note
    }

    /**
     * BGR số thực (sau Lab) ra 8 bit: điểm có kênh lớn nhất vượt mức sau bước 2 ([lifted]) thì nhân cả 3 kênh để kênh
     * lớn nhất qua vai mềm (giữ sắc màu, chi tiết), thay vì cắt riêng kênh đó ở 255. Duyệt theo dải hàng.
     */
    private fun finish(bgr: Mat, lifted: Mat, out: Mat, band: Int = 64) {
        val w = bgr.cols()
        val fb = FloatArray(band * w * 3); val rb = ByteArray(band * w * 3); val ob = ByteArray(band * w * 3)
        var r0 = 0
        while (r0 < bgr.rows()) {
            val n = min(band, bgr.rows() - r0)
            val sf = bgr.submat(r0, r0 + n, 0, w); val cf = Exposure.continuous(sf); cf.get(0, 0, fb)
            if (cf !== sf) cf.release(); sf.release()
            val sl = lifted.submat(r0, r0 + n, 0, w); val cl = Exposure.continuous(sl); cl.get(0, 0, rb)
            if (cl !== sl) cl.release(); sl.release()
            for (i in 0 until n * w) {
                val j = 3 * i
                val ref = max(rb[j].toInt() and 0xff, max(rb[j + 1].toInt() and 0xff, rb[j + 2].toInt() and 0xff)) / 255f
                val m = max(fb[j], max(fb[j + 1], fb[j + 2]))
                val k = shoulder(m, ref, ref) / max(m, 1e-6f)
                for (c in 0..2) ob[j + c] = ((fb[j + c] * k).coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
            }
            val o = out.submat(r0, r0 + n, 0, w)
            if (o.isContinuous) o.put(0, 0, ob.copyOf(n * w * 3)) else {
                val t = Mat(n, w, CvType.CV_8UC3); t.put(0, 0, ob.copyOf(n * w * 3)); t.copyTo(o); t.release()
            }
            o.release()
            r0 += n
        }
    }
}
