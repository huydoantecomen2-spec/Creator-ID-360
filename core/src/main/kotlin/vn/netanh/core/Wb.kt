package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Cân bằng trắng tự động + sửa tông da (ảnh điện thoại ám vàng/đỏ), cổng của net_anh/wb.py bản PC.
 * 1. Ước lượng màu nguồn sáng ở không gian tuyến tính (gamma 2,2): trung bình hình học của "shades of gray" và
 *    "gray edge" (chuẩn Minkowski p = 6), bỏ điểm cháy sáng, điểm quá tối và vùng mặt (da vốn ấm).
 * 2. Gỡ một phần ám màu: hệ số kênh (trung tính / ước lượng)^wb, giới hạn 0,7–1,45, giữ độ sáng; áp bằng bảng tra.
 * 3. Sửa tông da trong vùng mặt: da đỏ hẳn (góc màu dưới 36°) hoặc quá vàng (trên 60°) kéo về dải, da quá đậm màu (chroma > 28) giảm bớt.
 * 4. Chỉnh độ bão hoà theo hãng.
 */
object Wb {
    const val GAMMA = 2.2
    /** Dải góc màu da tự nhiên (atan2(b, a), Lab), đo trên 34 mặt người châu Á: trung vị 50,5°, chroma trung vị 21. */
    const val SKIN_HUE_LO = 44.0
    const val SKIN_HUE_HI = 60.0
    const val SKIN_CHROMA = 28.0
    /** Da hồng hào (góc màu 36–44°) là sắc da đẹp người dùng muốn giữ: chỉ kéo da đỏ hẳn (dưới mức này) về dải. */
    const val SKIN_RED_LO = 36.0
    /**
     * Da là mốc thứ hai cho cân bằng trắng (PC 0.8.1): ước lượng nguồn sáng hay bị kéo lệch khi nền là mảng màu rực lớn
     * (phông xanh, áo đỏ cam). Cân bằng trắng chỉ được kéo góc màu da về phía [SKIN_CENTER] (vượt qua tối đa
     * [SKIN_CROSS] độ), không được đẩy ra xa; nếu mức đặt làm da đi sai hướng thì giảm mức.
     */
    const val SKIN_CENTER = 45.0
    const val SKIN_CROSS = 2.0

    /**
     * Màu nguồn sáng (B, G, R tuyến tính, tổng = 3); (1, 1, 1) = không ám. [exclude] (CV_32F 0..1, cỡ ảnh): vùng không dùng
     * để ước lượng, bị bỏ qua nếu bỏ đi thì còn dưới 5 % ảnh.
     */
    fun estimateIlluminant(img: Mat, p: Double = 6.0, maxSide: Int = 640, exclude: Mat? = null): DoubleArray {
        val h = img.rows(); val w = img.cols()
        val k = min(1.0, maxSide.toDouble() / max(h, w))
        val small = if (k < 1) Mat().also {
            Imgproc.resize(img, it, Size(max(8, (w * k).roundToInt()).toDouble(), max(8, (h * k).roundToInt()).toDouble()),
                0.0, 0.0, Imgproc.INTER_AREA)
        } else img
        val f = Mat(); small.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val n = f.rows() * f.cols()
        val px = FloatArray(n * 3); f.get(0, 0, px)
        val valid = BooleanArray(n)
        var cnt = 0
        for (i in 0 until n) {
            val m = max(px[3 * i], max(px[3 * i + 1], px[3 * i + 2]))
            if (m < 0.95f && m > 0.04f) { valid[i] = true; cnt++ }
        }
        if (exclude != null) {
            val ex = Mat(); Imgproc.resize(exclude, ex, f.size(), 0.0, 0.0, Imgproc.INTER_AREA)
            val e = FloatArray(n); ex.get(0, 0, e); ex.release()
            var kept = 0
            for (i in 0 until n) if (valid[i] && e[i] < 0.3f) kept++
            if (kept >= 0.05 * n) { for (i in 0 until n) if (e[i] >= 0.3f) valid[i] = false; cnt = kept }
        }
        if (small !== img) small.release()
        if (cnt < 0.05 * n) { f.release(); return doubleArrayOf(1.0, 1.0, 1.0) }
        val lin = Mat(); Core.pow(f, GAMMA, lin); f.release()
        Imgproc.GaussianBlur(lin, lin, Size(0.0, 0.0), 1.0)
        val ch = ArrayList<Mat>(3); Core.split(lin, ch); lin.release()
        fun pw(x: Double) = if (p == 6.0) { val x2 = x * x; x2 * x2 * x2 } else x.pow(p)
        val sog = DoubleArray(3); val edge = DoubleArray(3)
        val v = FloatArray(n); val gxa = FloatArray(n); val gya = FloatArray(n)
        val gx = Mat(); val gy = Mat()
        for (c in 0 until 3) {
            ch[c].get(0, 0, v)
            Imgproc.Sobel(ch[c], gx, CvType.CV_32F, 1, 0, 3)
            Imgproc.Sobel(ch[c], gy, CvType.CV_32F, 0, 1, 3)
            gx.get(0, 0, gxa); gy.get(0, 0, gya)
            var s1 = 0.0; var s2 = 0.0
            for (i in 0 until n) if (valid[i]) {
                s1 += pw(v[i].toDouble())
                s2 += pw(sqrt(gxa[i].toDouble() * gxa[i] + gya[i].toDouble() * gya[i]))
            }
            sog[c] = (s1 / cnt).pow(1 / p)
            edge[c] = (s2 / cnt + 1e-12).pow(1 / p)
        }
        ch.forEach { it.release() }; gx.release(); gy.release()
        val ss = sog.sum() / 3; val es = edge.sum() / 3
        val est = DoubleArray(3) { sqrt(sog[it] / ss * (edge[it] / es)) }
        val t = est.sum() / 3
        return DoubleArray(3) { est[it] / t }
    }

    /** Góc lệch giữa nguồn sáng ước lượng và trắng trung tính (độ). Dưới 2° coi như không ám. */
    fun castDegrees(est: DoubleArray): Double {
        val norm = sqrt(est.sumOf { it * it })
        return Math.toDegrees(acos(min(1.0, est.sum() / norm / sqrt(3.0))))
    }

    fun castName(est: DoubleArray): String {
        val b = est[0]; val g = est[1]; val r = est[2]
        val parts = LinkedHashSet<String>()
        if (r > b * 1.04) {
            parts += if (g > (r + b) / 2) "vàng" else "đỏ"
            if (r > g * 1.06 && g > b * 1.06 && "vàng" in parts) parts += "cam"
        } else if (b > r * 1.04) {
            parts += "xanh"
        }
        if (g > max(r, b) * 1.04) parts += "xanh lá" else if (g < min(r, b) * 0.96) parts += "tím hồng"
        return if (parts.isEmpty()) "nhẹ" else parts.joinToString("/")
    }

    /** Hệ số nhân kênh (tuyến tính) để gỡ [strength] phần ám màu, giữ độ sáng (trọng số Rec.709). */
    fun gainsFor(est: DoubleArray, strength: Double): DoubleArray {
        val s = strength.coerceIn(0.0, 1.0)
        val g = DoubleArray(3) { (1.0 / max(est[it], 1e-6)).pow(s).coerceIn(0.7, 1.45) }
        val lum = 0.0722 * g[0] + 0.7152 * g[1] + 0.2126 * g[2]
        return DoubleArray(3) { g[it] / lum }
    }

    /** Nhân hệ số tuyến tính g = nhân g^(1/2,2) ở giá trị điểm ảnh; làm bằng bảng tra 256 mức cho từng kênh. */
    fun applyGains(img: Mat, gains: DoubleArray): Mat {
        val ch = ArrayList<Mat>(3); Core.split(img, ch)
        val lut = Mat(1, 256, CvType.CV_8U); val tab = ByteArray(256)
        for (c in 0 until 3) {
            val k = gains[c].pow(1.0 / GAMMA).toFloat()
            for (i in 0 until 256) tab[i] = (i * k + 0.5f).coerceIn(0f, 255f).toInt().toByte()
            lut.put(0, 0, tab)
            Core.LUT(ch[c], lut, ch[c])
        }
        val out = Mat(); Core.merge(ch, out)
        ch.forEach { it.release() }; lut.release()
        return out
    }

    /** Vùng quanh mặt (elip nới 1,6× khung, gồm trán, cổ), viền mềm, CV_32F 0..1. Khung: (x1, y1, x2, y2). */
    fun faceRegionMask(rows: Int, cols: Int, boxes: List<DoubleArray>): Mat {
        val m = Mat.zeros(rows, cols, CvType.CV_32F)
        for (b in boxes) {
            val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2 + 0.15 * (b[3] - b[1])
            val bw = b[2] - b[0]; val bh = b[3] - b[1]
            Imgproc.ellipse(m, Point(cx.toInt().toDouble(), cy.toInt().toDouble()),
                Size((0.8 * bw).toInt().toDouble(), (0.95 * bh).toInt().toDouble()), 0.0, 0.0, 360.0, Scalar(1.0), -1)
        }
        if (Core.minMaxLoc(m).maxVal > 0) {
            Imgproc.GaussianBlur(m, m, Size(0.0, 0.0), max(2.0, 0.05 * sqrt(Core.sumElems(m).`val`[0])))
        }
        return m
    }

    private fun median(v: FloatArray, n: Int): Double {
        val s = v.copyOf(n); s.sort()
        return if (n % 2 == 1) s[n / 2].toDouble() else (s[n / 2 - 1].toDouble() + s[n / 2]) / 2.0
    }

    /** Kéo tông da trong vùng mặt về tự nhiên. Trả (ảnh, mô tả); mô tả rỗng và ảnh giữ nguyên nếu da đã ổn. */
    fun skinTone(img: Mat, boxes: List<DoubleArray>, strength: Double): Pair<Mat, String> {
        if (strength <= 1e-3 || boxes.isEmpty()) return img to ""
        val region = faceRegionMask(img.rows(), img.cols(), boxes)
        val skin = Color.skinMask(img); Core.multiply(skin, region, skin); region.release()
        val n = img.rows() * img.cols()
        val sk = FloatArray(n); skin.get(0, 0, sk)
        val f = Mat(); img.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val lab = Mat(); Imgproc.cvtColor(f, lab, Imgproc.COLOR_BGR2Lab); f.release()
        val ch = ArrayList<Mat>(3); Core.split(lab, ch); lab.release()
        val av = FloatArray(n); val bv = FloatArray(n); ch[1].get(0, 0, av); ch[2].get(0, 0, bv)
        val sa = FloatArray(n); val sb = FloatArray(n)
        var m = 0
        for (i in 0 until n) if (sk[i] > 0.5f) { sa[m] = av[i]; sb[m] = bv[i]; m++ }
        fun done(): Pair<Mat, String> { ch.forEach { it.release() }; skin.release(); return img to "" }
        if (m < 200) return done()
        val ma = median(sa, m); val mb = median(sb, m)
        val hue = Math.toDegrees(atan2(mb, ma))
        val chroma = hypot(ma, mb)
        val dHue = (hue.coerceIn(SKIN_RED_LO, SKIN_HUE_HI) - hue).coerceIn(-20.0, 20.0)
        if (abs(dHue) < 1 && chroma <= SKIN_CHROMA) return done()
        // xoay góc màu: mạnh ở giữa vùng da, mềm ở viền
        val rot = Mat(); Core.multiply(skin, Scalar(Math.toRadians(dHue * strength)), rot)
        val one = Mat.ones(rot.size(), CvType.CV_32F)
        val cos = Mat(); val sin = Mat(); Core.polarToCart(one, rot, cos, sin); one.release(); rot.release()
        val a = ch[1]; val b = ch[2]
        val a2 = Mat(); val b2 = Mat(); val t = Mat()
        Core.multiply(a, cos, a2); Core.multiply(b, sin, t); Core.subtract(a2, t, a2)
        Core.multiply(a, sin, b2); Core.multiply(b, cos, t); Core.add(b2, t, b2)
        t.release(); cos.release(); sin.release()
        if (chroma > SKIN_CHROMA) {
            val k = Mat(); Core.multiply(skin, Scalar(-strength * 0.6 * (chroma - SKIN_CHROMA) / chroma), k)
            Core.add(k, Scalar(1.0), k)
            Core.multiply(a2, k, a2); Core.multiply(b2, k, b2); k.release()
        }
        skin.release(); a.release(); b.release()
        val merged = Mat(); Core.merge(listOf(ch[0], a2, b2), merged); ch[0].release(); a2.release(); b2.release()
        val bgr = Mat(); Imgproc.cvtColor(merged, bgr, Imgproc.COLOR_Lab2BGR); merged.release()
        val out = Mat(); bgr.convertTo(out, CvType.CV_8UC3, 255.0); bgr.release()
        val kind = if (dHue > 0) "đỏ" else "vàng"
        val note = if (abs(dHue) >= 1) {
            "da $kind (góc màu ${hue.roundToInt()}°, da tự nhiên ${SKIN_HUE_LO.toInt()}–${SKIN_HUE_HI.toInt()}°)"
        } else {
            "da đậm màu (chroma ${chroma.roundToInt()})"
        }
        return out to note
    }

    /** Mặt nạ da trong vùng mặt (CV_32F 0..1), null nếu dưới 200 điểm da chắc chắn (> 0,5). */
    internal fun skinWeights(img: Mat, boxes: List<DoubleArray>): Mat? {
        val region = faceRegionMask(img.rows(), img.cols(), boxes)
        val skin = Color.skinMask(img); Core.multiply(skin, region, skin); region.release()
        val m8 = Mat(); Imgproc.threshold(skin, m8, 0.5, 1.0, Imgproc.THRESH_BINARY)
        val n = Core.countNonZero(m8); m8.release()
        if (n < 200) { skin.release(); return null }
        return skin
    }

    /** (góc màu, chroma) trung vị của da tại các điểm [sel] (CV_8U, khác 0 = da); null nếu không có điểm nào. */
    internal fun skinHue(img: Mat, sel: Mat): Pair<Double, Double>? {
        val n = img.rows() * img.cols()
        val s = ByteArray(n); sel.get(0, 0, s)
        val f = Mat(); img.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val lab = Mat(); Imgproc.cvtColor(f, lab, Imgproc.COLOR_BGR2Lab); f.release()
        val px = FloatArray(n * 3); lab.get(0, 0, px); lab.release()
        val sa = FloatArray(n); val sb = FloatArray(n)
        var m = 0
        for (i in 0 until n) if (s[i].toInt() != 0) { sa[m] = px[3 * i + 1]; sb[m] = px[3 * i + 2]; m++ }
        if (m == 0) return null
        val ma = median(sa, m); val mb = median(sb, m)
        return Math.toDegrees(atan2(mb, ma)) to hypot(ma, mb)
    }

    /** Mức cân bằng trắng dùng được mà không đẩy góc màu da ra xa [SKIN_CENTER] (chia đôi 6 lần như bản PC). */
    internal fun protectSkin(img: Mat, faces: List<DoubleArray>, est: DoubleArray, wb: Double): Double {
        if (faces.isEmpty()) return wb
        val w = skinWeights(img, faces) ?: return wb
        val sel = Mat(); Imgproc.threshold(w, sel, 0.5, 255.0, Imgproc.THRESH_BINARY); w.release()
        val sel8 = Mat(); sel.convertTo(sel8, CvType.CV_8U); sel.release()
        try {
            val h0 = skinHue(img, sel8)
            if (h0 == null || h0.second < 6) return wb // da gần như không màu (ảnh đen trắng, quá tối): không làm mốc
            val lo = min(h0.first, SKIN_CENTER - SKIN_CROSS); val hi = max(h0.first, SKIN_CENTER + SKIN_CROSS)
            val big = max(img.rows(), img.cols()) > 1200
            val smallImg = if (big) Mat().also { Imgproc.resize(img, it, Size(0.0, 0.0), 0.5, 0.5, Imgproc.INTER_AREA) } else img
            val smallSel = if (big) Mat().also { Imgproc.resize(sel8, it, smallImg.size(), 0.0, 0.0, Imgproc.INTER_NEAREST) } else sel8
            fun ok(k: Double): Boolean {
                val g = applyGains(smallImg, gainsFor(est, k))
                val h1 = skinHue(g, smallSel); g.release()
                return h1 == null || (h1.first >= lo - 0.5 && h1.first <= hi + 0.5)
            }
            try {
                if (ok(wb)) return wb
                var a = 0.0; var b = wb
                repeat(6) { val mid = (a + b) / 2; if (ok(mid)) a = mid else b = mid }
                return a
            } finally {
                if (big) { smallImg.release(); smallSel.release() }
            }
        } finally {
            sel8.release()
        }
    }

    fun saturation(img: Mat, delta: Double): Mat {
        if (abs(delta) < 1e-3) return img
        val f = Mat(); img.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val lab = Mat(); Imgproc.cvtColor(f, lab, Imgproc.COLOR_BGR2Lab); f.release()
        Core.multiply(lab, Scalar(1.0, 1.0 + delta, 1.0 + delta), lab)
        val bgr = Mat(); Imgproc.cvtColor(lab, bgr, Imgproc.COLOR_Lab2BGR); lab.release()
        val out = Mat(); bgr.convertTo(out, CvType.CV_8UC3, 255.0); bgr.release()
        return out
    }

    /**
     * Cân bằng trắng + sửa tông da + bão hoà. [faces]: khung mặt (x1, y1, x2, y2), bỏ khỏi ước lượng ám và là nơi sửa da.
     * Trả (ảnh, ghi chú); ảnh là [img] nếu không phải sửa gì.
     */
    fun correct(img: Mat, wb: Double, skin: Double = 0.0, sat: Double = 0.0, faces: List<DoubleArray> = emptyList(),
                minCast: Double = 2.0): Pair<Mat, List<String>> {
        val notes = mutableListOf<String>()
        var out = img
        fun swap(next: Mat) { if (next !== out && out !== img) out.release(); out = next }
        if (wb > 1e-3) {
            val ex = if (faces.isNotEmpty()) faceRegionMask(img.rows(), img.cols(), faces) else null
            val est = estimateIlluminant(img, exclude = ex)
            ex?.release()
            val deg = castDegrees(est)
            if (deg >= minCast) {
                val used = protectSkin(img, faces, est, wb)
                if (used >= 0.15) {
                    swap(applyGains(out, gainsFor(est, used)))
                    notes += "Ảnh ám ${castName(est)} (~${deg.roundToInt()}°): đã cân bằng trắng ${(used * 100).roundToInt()} %" +
                        if (used < wb - 0.01) " (giảm để giữ màu da gốc)" else ""
                } else {
                    notes += "Ước lượng ám ${castName(est)} (~${deg.roundToInt()}°) nhưng da trong ảnh vẫn tự nhiên: " +
                        "không cân bằng trắng (nền nhiều màu rực làm lệch ước lượng)"
                }
            }
        }
        if (skin > 1e-3 && faces.isNotEmpty()) {
            val (o, why) = skinTone(out, faces, skin)
            swap(o)
            if (why.isNotEmpty()) notes += "Sửa tông da: $why"
        }
        swap(saturation(out, sat))
        return out to notes
    }
}
