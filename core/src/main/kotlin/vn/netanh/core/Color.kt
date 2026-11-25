package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min

/**
 * Tăng màu và độ bóng da (bước cuối, sau làm nét), cổng của net_anh/color.py bản PC.
 * - color 0..1: cân bằng trắng (chỉ ước lượng trên điểm gần trung tính) + giãn mức sáng + rõ khối + chữ S nhẹ + độ rực
 *   (màu nhạt tăng nhiều, màu da tăng ít).
 * - gloss 0..1: da mịn ở tầng tần số thấp nhưng giữ vân da/nếp nhăn (tách tần số), ánh bóng loang nhẹ ở vùng sáng, hơi ấm.
 * Dùng toàn phép Mat của OpenCV (bộ nhớ native) để chạy được trên ảnh tới 4096 px.
 */
object Color {
    fun skinMask(bgr: Mat): Mat {
        val ycc = Mat(); Imgproc.cvtColor(bgr, ycc, Imgproc.COLOR_BGR2YCrCb)
        val m8 = Mat(); Core.inRange(ycc, Scalar(50.0, 135.0, 85.0), Scalar(255.0, 180.0, 135.0), m8); ycc.release()
        val m = Mat(); m8.convertTo(m, CvType.CV_32F, 1.0 / 255.0); m8.release()
        val k = Mat.ones(3, 3, CvType.CV_8U)
        Imgproc.morphologyEx(m, m, Imgproc.MORPH_OPEN, k); k.release()
        val s = max(2.0, 0.004 * max(bgr.cols(), bgr.rows()))
        Imgproc.GaussianBlur(m, m, Size(0.0, 0.0), s)
        return m
    }

    fun enhance(img: Mat, color: Double, gloss: Double): Mat {
        val c = color.coerceIn(0.0, 1.0); val g = gloss.coerceIn(0.0, 1.0)
        if (c <= 1e-3 && g <= 1e-3) return img
        val size = max(img.cols(), img.rows())
        val f = Mat(); img.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val lab = Mat(); Imgproc.cvtColor(f, lab, Imgproc.COLOR_BGR2Lab); f.release()
        val ch = ArrayList<Mat>(3); Core.split(lab, ch); lab.release()
        var L = ch[0]; val a = ch[1]; val b = ch[2]
        val skin = skinMask(img)
        if (c > 1e-3) {
            whiteBalance(L, a, b, 0.6 * c)
            levels(L, 0.7 * c)
            clarity(L, 0.5 * c, size)
            sCurve(L, 0.25 * c)
            Core.min(L, Scalar(100.0), L); Core.max(L, Scalar(0.0), L)
            vibrance(a, b, 0.45 * c, skin)
        }
        if (g > 1e-3) glossSkin(L, b, g, skin, size)
        Core.min(L, Scalar(100.0), L); Core.max(L, Scalar(0.0), L)
        skin.release()
        val merged = Mat(); Core.merge(listOf(L, a, b), merged); ch.forEach { it.release() }
        val bgr = Mat(); Imgproc.cvtColor(merged, bgr, Imgproc.COLOR_Lab2BGR); merged.release()
        val out = Mat(); bgr.convertTo(out, CvType.CV_8UC3, 255.0); bgr.release() // convertTo kẹp 0..255 và làm tròn
        return out
    }

    private fun floats(m: Mat): FloatArray = FloatArray(m.rows() * m.cols()).also { m.get(0, 0, it) }

    /** Trung vị a, b của các điểm gần trung tính (L 25..95, sắc độ < 12); ít hơn 2 % điểm như vậy thì bỏ qua. */
    private fun whiteBalance(L: Mat, a: Mat, b: Mat, strength: Double) {
        val l = floats(L); val av = floats(a); val bv = floats(b)
        val na = ArrayList<Float>(); val nb = ArrayList<Float>()
        for (i in l.indices) {
            if (l[i] > 25f && l[i] < 95f && av[i] * av[i] + bv[i] * bv[i] < 144f) { na += av[i]; nb += bv[i] }
        }
        if (na.size < 0.02 * l.size) return
        val da = median(na).coerceIn(-8.0, 8.0)
        val db = (median(nb) - 2.0).coerceIn(-8.0, 8.0) // giữ chút ấm cho đẹp da
        Core.subtract(a, Scalar(strength * da), a)
        Core.subtract(b, Scalar(strength * db), b)
    }

    private fun median(v: ArrayList<Float>): Double {
        val s = v.toFloatArray(); s.sort()
        val n = s.size
        return if (n % 2 == 1) s[n / 2].toDouble() else (s[n / 2 - 1] + s[n / 2]) / 2.0
    }

    /** Phân vị kiểu numpy (nội suy tuyến tính). */
    internal fun percentile(sorted: FloatArray, p: Double): Double {
        val pos = p / 100.0 * (sorted.size - 1)
        val lo = pos.toInt(); val hi = min(lo + 1, sorted.size - 1)
        return sorted[lo] + (pos - lo) * (sorted[hi] - sorted[lo])
    }

    private fun levels(L: Mat, strength: Double) {
        val v = floats(L); v.sort()
        val lo = min(percentile(v, 0.5), 12.0); val hi = max(percentile(v, 99.5), 88.0)
        val st = Mat(); Core.subtract(L, Scalar(lo), st); Core.multiply(st, Scalar(100.0 / max(hi - lo, 1e-3)), st)
        Core.min(st, Scalar(100.0), st); Core.max(st, Scalar(0.0), st)
        Core.addWeighted(L, 1 - strength, st, strength, 0.0, L); st.release()
    }

    /** (đơn vị L 0..100)²: cạnh tương phản mạnh hơn ~12 L được giữ trong lớp nền nên không có quầng. */
    const val CLARITY_EPS = 144.0

    /** Lọc dẫn hướng tự dẫn (He 2010): làm mờ vân và mảng nhỏ nhưng giữ cạnh mạnh (tóc trên nền sáng). */
    internal fun guidedSmooth(L: Mat, radius: Int, eps: Double = CLARITY_EPS): Mat {
        val k = Size(2.0 * radius + 1, 2.0 * radius + 1)
        val mean = Mat(); Imgproc.boxFilter(L, mean, -1, k)
        val sq = Mat(); Core.multiply(L, L, sq)
        val var_ = Mat(); Imgproc.boxFilter(sq, var_, -1, k); sq.release()
        val m2 = Mat(); Core.multiply(mean, mean, m2); Core.subtract(var_, m2, var_); m2.release()
        val den = Mat(); Core.add(var_, Scalar(eps), den)
        val a = Mat(); Core.divide(var_, den, a); var_.release(); den.release()
        val b = Mat(); Core.multiply(a, mean, b); Core.subtract(mean, b, b); mean.release()
        Imgproc.boxFilter(a, a, -1, k); Imgproc.boxFilter(b, b, -1, k)
        val out = Mat(); Core.multiply(a, L, out); Core.add(out, b, out); a.release(); b.release()
        return out
    }

    /**
     * Rõ khối: tăng tương phản cục bộ quanh lớp nền. Từ PC 0.8.1 lớp nền lấy bằng lọc dẫn hướng giữ cạnh (trước là Gauss):
     * vẫn rõ khối ở vùng chuyển nhẹ mà không loé sáng quanh viền tóc (quầng giảm từ +12 L còn +2,5 L).
     */
    internal fun clarity(L: Mat, amount: Double, size: Int) {
        val base = guidedSmooth(L, max(4, (0.012 * size * 1.5).toInt()))
        val t = Mat(); Core.multiply(L, Scalar(1 / 50.0), t); Core.subtract(t, Scalar(1.0), t)
        Core.multiply(t, t, t) // |L/50 − 1|²
        val mid = Mat(); Core.multiply(t, Scalar(-1.0), mid); Core.add(mid, Scalar(1.0), mid); t.release()
        Core.max(mid, Scalar(0.0), mid)
        Core.subtract(L, base, base); Core.multiply(base, mid, base); mid.release()
        Core.scaleAdd(base, amount, L, L); base.release()
    }

    /** y = x + amount·(½ − ½·cos(πx) − x), x = L/100. cos lấy qua polarToCart. */
    private fun sCurve(L: Mat, amount: Double) {
        val ang = Mat(); Core.multiply(L, Scalar(Math.PI / 100.0), ang)
        val mag = Mat.ones(L.size(), CvType.CV_32F)
        val cos = Mat(); val sin = Mat(); Core.polarToCart(mag, ang, cos, sin); listOf(ang, mag, sin).forEach { it.release() }
        // ½ − ½cos − x  (đơn vị L: ×100)
        val d = Mat(); Core.multiply(cos, Scalar(-50.0), d); Core.add(d, Scalar(50.0), d); Core.subtract(d, L, d); cos.release()
        Core.scaleAdd(d, amount, L, L); d.release()
        Core.min(L, Scalar(100.0), L); Core.max(L, Scalar(0.0), L)
    }

    internal fun vibrance(a: Mat, b: Mat, amount: Double, skin: Mat) {
        val chroma = Mat(); Core.magnitude(a, b, chroma)
        val w = Mat(); Core.multiply(chroma, Scalar(-1 / 60.0), w); Core.add(w, Scalar(1.0), w); chroma.release()
        Core.min(w, Scalar(1.0), w); Core.max(w, Scalar(0.0), w)
        val sk = Mat(); Core.multiply(skin, Scalar(-0.6), sk); Core.add(sk, Scalar(1.0), sk)
        Core.multiply(w, sk, w); sk.release()
        Core.multiply(w, Scalar(amount), w); Core.add(w, Scalar(1.0), w)
        Core.multiply(a, w, a); Core.multiply(b, w, b); w.release()
    }

    private fun glossSkin(L: Mat, b: Mat, amount: Double, skin: Mat, size: Int) {
        val s = max(3.0, 0.006 * size)
        val low = Mat(); Imgproc.bilateralFilter(L, low, 0, 8.0, s)
        Imgproc.GaussianBlur(low, low, Size(0.0, 0.0), s) // tầng thấp đã mịn
        val blurL = Mat(); Imgproc.GaussianBlur(L, blurL, Size(0.0, 0.0), s)
        val detail = Mat(); Core.subtract(L, blurL, detail); blurL.release() // vân da, nếp nhăn: giữ lại
        Core.add(low, detail, low); detail.release()
        Core.subtract(low, L, low); Core.multiply(low, skin, low)
        val L2 = Mat(); Core.scaleAdd(low, amount * 0.6, L, L2); low.release()
        // ánh bóng: vùng sáng của da loang nhẹ (screen)
        val hl = Mat(); Core.subtract(L2, Scalar(60.0), hl); Core.multiply(hl, Scalar(1 / 40.0), hl)
        Core.min(hl, Scalar(1.0), hl); Core.max(hl, Scalar(0.0), hl); Core.multiply(hl, skin, hl)
        Imgproc.GaussianBlur(hl, hl, Size(0.0, 0.0), 2.5 * s)
        Core.multiply(hl, Scalar(-amount * 0.35), hl); Core.add(hl, Scalar(1.0), hl) // 1 − k·bloom
        val inv = Mat(); Core.multiply(L2, Scalar(-1.0), inv); Core.add(inv, Scalar(100.0), inv) // 100 − L2
        Core.multiply(inv, hl, inv); hl.release()
        Core.multiply(inv, Scalar(-1.0), L2); Core.add(L2, Scalar(100.0), L2); inv.release()
        Core.scaleAdd(skin, amount * 2.0, L2, L2) // da sáng lên một chút
        L2.copyTo(L); L2.release()
        Core.scaleAdd(skin, amount * 1.5, b, b) // hơi ấm
    }
}
