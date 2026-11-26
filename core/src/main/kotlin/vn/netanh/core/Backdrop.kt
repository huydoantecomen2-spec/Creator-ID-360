package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Đổi màu nền cho ảnh có nền đồng màu (ảnh thẻ, phông xanh, trắng, đỏ…), không cần model AI. Cổng của net_anh/backdrop.py
 * bản PC 0.9.2:
 * 1. Dò nền từ viền ảnh (cạnh trên và hai bên phần trên): màu nền = trung bình nhóm điểm gần trung vị Lab; "đồng màu" khi
 *    ít nhất 60 % mẫu viền nằm trong ΔE 16 quanh màu đó.
 * 2. Tách: khoảng cách màu tới nền, chỉ lấy vùng nối liền với viền (áo cùng màu nằm trong người không bị coi là nền); khe
 *    nền kín nhỏ (≤ 0,4 % ảnh) cũng là nền; alpha mềm theo khoảng cách màu, lọc dẫn hướng theo ảnh xám ở dải viền.
 * 3. Gỡ ám nền ở viền (α theo phép chiếu, trừ phần nền cũ ước lượng tại chỗ), bỏ bụi nền α < 0,12.
 * 4. Ghép lên màu mới.
 */
object Backdrop {
    const val L_WEIGHT = 0.5
    const val UNIFORM_MIN = 0.60
    const val RING_FRAC = 0.04
    const val INLIER_DE = 16.0

    /** Màu có sẵn trong giao diện (tên, B, G, R): như backdrop.NAMED bản PC. */
    val COLORS = listOf("Trắng" to intArrayOf(255, 255, 255), "Xanh" to intArrayOf(219, 142, 67),
        "Xanh nhạt" to intArrayOf(235, 206, 135), "Đỏ" to intArrayOf(30, 30, 200), "Xám" to intArrayOf(200, 200, 200))

    /** "#RRGGBB" / "RRGGBB" → (B, G, R); null nếu sai. */
    fun parseHex(text: String): IntArray? {
        val t = text.trim().removePrefix("#").lowercase()
        if (t.length != 6 || t.any { it !in "0123456789abcdef" }) return null
        return intArrayOf(t.substring(4, 6).toInt(16), t.substring(2, 4).toInt(16), t.substring(0, 2).toInt(16))
    }

    fun toHex(bgr: IntArray): String = "%02X%02X%02X".format(bgr[2], bgr[1], bgr[0])

    class Info(val lab: FloatArray, val bgr: IntArray, val spread: Double, val uniform: Double)

    private fun lab(img: Mat): Mat {
        val f = Mat(); img.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val l = Mat(); Imgproc.cvtColor(f, l, Imgproc.COLOR_BGR2Lab); f.release()
        return l
    }

    private fun dist(px: FloatArray, i: Int, c: FloatArray): Double {
        val dl = L_WEIGHT * (px[3 * i] - c[0]); val da = (px[3 * i + 1] - c[1]).toDouble(); val db = (px[3 * i + 2] - c[2]).toDouble()
        return sqrt(dl * dl + da * da + db * db)
    }

    private fun ring(h: Int, w: Int): BooleanArray {
        val t = max(2, (RING_FRAC * min(h, w)).toInt())
        val m = BooleanArray(h * w)
        val h7 = (h * 0.7).toInt()
        for (y in 0 until h) for (x in 0 until w) {
            if (y < t || (y < h7 && (x < t || x >= w - t))) m[y * w + x] = true
        }
        return m
    }

    private fun median(v: FloatArray, n: Int): Float {
        val s = v.copyOf(n); s.sort()
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2f
    }

    /** Dò nền đồng màu từ viền ảnh; null nếu viền không đồng màu. */
    fun detect(img: Mat): Info? {
        val h0 = img.rows(); val w0 = img.cols()
        val k = min(1.0, 400.0 / max(h0, w0))
        val small = if (k < 1) Mat().also { Imgproc.resize(img, it, Size(0.0, 0.0), k, k, Imgproc.INTER_AREA) } else img
        val l = lab(small)
        val h = l.rows(); val w = l.cols()
        if (small !== img) small.release()
        val px = FloatArray(h * w * 3); l.get(0, 0, px); l.release()
        val r = ring(h, w)
        val idx = r.indices.filter { r[it] }
        if (idx.size < 50) return null
        val c0 = FloatArray(3) { c -> val v = FloatArray(idx.size) { px[3 * idx[it] + c] }; median(v, v.size) }
        fun mean(sel: List<Int>) = FloatArray(3) { c -> (sel.sumOf { px[3 * it + c].toDouble() } / sel.size).toFloat() }
        var inl = idx.filter { dist(px, it, c0) < INLIER_DE }
        if (inl.size < UNIFORM_MIN * idx.size) return null
        val c = mean(inl)
        val d = idx.associateWith { dist(px, it, c) }
        inl = idx.filter { d[it]!! < INLIER_DE }
        if (inl.size < UNIFORM_MIN * idx.size) return null
        val one = Mat(1, 1, CvType.CV_32FC3); one.put(0, 0, c)
        val bgrM = Mat(); Imgproc.cvtColor(one, bgrM, Imgproc.COLOR_Lab2BGR); one.release()
        val b = FloatArray(3); bgrM.get(0, 0, b); bgrM.release()
        val bgr = IntArray(3) { ((b[it] * 255 + 0.5).toInt()).coerceIn(0, 255) }
        val dd = inl.map { d[it]!! }.sorted()
        return Info(c, bgr, Color.percentile(dd.map { it.toFloat() }.toFloatArray(), 95.0), inl.size.toDouble() / idx.size)
    }

    private fun box(src: Mat, r: Int): Mat = Mat().also { Imgproc.boxFilter(src, it, -1, Size(2.0 * r + 1, 2.0 * r + 1)) }

    internal fun guided(guide: Mat, src: Mat, r: Int, eps: Double): Mat {
        val mg = box(guide, r); val ms = box(src, r)
        val gs = Mat(); Core.multiply(guide, src, gs); val cov = box(gs, r); gs.release()
        val t = Mat(); Core.multiply(mg, ms, t); Core.subtract(cov, t, cov)
        val gg = Mat(); Core.multiply(guide, guide, gg); val vr = box(gg, r); gg.release()
        Core.multiply(mg, mg, t); Core.subtract(vr, t, vr); Core.add(vr, Scalar(eps), vr)
        val a = Mat(); Core.divide(cov, vr, a); cov.release(); vr.release()
        val b = Mat(); Core.multiply(a, mg, t); Core.subtract(ms, t, b); mg.release(); ms.release()
        val ba = box(a, r); val bb = box(b, r); a.release(); b.release()
        val out = Mat(); Core.multiply(ba, guide, out); Core.add(out, bb, out)
        listOf(ba, bb, t).forEach { it.release() }
        return out
    }

    private fun ellipse(d: Int) = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(d.toDouble(), d.toDouble()))

    private fun dilate(m: BooleanArray, h: Int, w: Int, ker: Mat): BooleanArray {
        val a = Mat(h, w, CvType.CV_8U); a.put(0, 0, ByteArray(h * w) { if (m[it]) 1 else 0 })
        Imgproc.dilate(a, a, ker)
        val b = ByteArray(h * w); a.get(0, 0, b); a.release()
        return BooleanArray(h * w) { b[it].toInt() != 0 }
    }

    /** Nhãn vùng liên thông 8 hướng của [m]: (số nhãn kể cả 0, nhãn, diện tích theo nhãn). */
    private fun components(m: BooleanArray, h: Int, w: Int): Triple<Int, IntArray, IntArray> {
        val a = Mat(h, w, CvType.CV_8U); a.put(0, 0, ByteArray(h * w) { if (m[it]) 1 else 0 })
        val lbl = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(a, lbl, st, cen, 8, CvType.CV_32S); a.release(); cen.release()
        val l = IntArray(h * w); lbl.get(0, 0, l); lbl.release()
        val area = IntArray(n) { st.get(it, Imgproc.CC_STAT_AREA)[0].toInt() }; st.release()
        return Triple(n, l, area)
    }

    /** Mặt nạ người 0..1 (1 = người, 0 = nền), CV_32F, như alpha_matte bản PC. */
    fun alphaMatte(img: Mat, bd: Info): Mat {
        val h = img.rows(); val w = img.cols(); val n = h * w
        val l = lab(img)
        val px = FloatArray(n * 3); l.get(0, 0, px); l.release()
        val d = DoubleArray(n) { dist(px, it, bd.lab) }
        val tLo = (3.0 * bd.spread).coerceIn(10.0, 16.0)
        val tHi = tLo + 14.0
        val cand = BooleanArray(n) { d[it] < tHi }
        val rg = ring(h, w)
        val (nc, lbl, _) = components(cand, h, w)
        val keep = BooleanArray(nc)
        for (i in 0 until n) if (rg[i] && cand[i] && lbl[i] > 0) keep[lbl[i]] = true
        val bg = BooleanArray(n) { lbl[it] > 0 && keep[lbl[it]] }
        // khe nền kín (trong lọn tóc, giữa tay và thân): mảng nhỏ đúng màu nền cũng là nền
        val tight = BooleanArray(n) { d[it] < tLo && !bg[it] }
        if (tight.any { it }) {
            val (n2, l2, a2) = components(tight, h, w)
            val pocket = BooleanArray(n2) { it > 0 && a2[it] <= 0.004 * n && a2[it] >= 6 }
            if (pocket.any { it }) {
                val grow = dilate(BooleanArray(n) { pocket[l2[it]] }, h, w, Mat.ones(5, 5, CvType.CV_8U))
                for (i in 0 until n) if (grow[i] && d[i] < tHi + 10.0) bg[i] = true
            }
        }
        val r = max(2, (0.004 * max(h, w)).toInt())
        val near = dilate(bg, h, w, ellipse(2 * r + 1))
        val alpha = FloatArray(n) { i ->
            when {
                bg[i] && d[i] < tLo -> 0f
                near[i] -> ((d[i] - tLo) / (tHi - tLo)).coerceIn(0.0, 1.0).toFloat()
                else -> 1f
            }
        }
        // viền bám cạnh thật: lọc dẫn hướng theo ảnh xám, chỉ trong dải chuyển (0 < alpha < 1)
        val g8 = Mat(); Imgproc.cvtColor(img, g8, Imgproc.COLOR_BGR2GRAY)
        val gray = Mat(); g8.convertTo(gray, CvType.CV_32F, 1.0 / 255.0); g8.release()
        val am = Mat(h, w, CvType.CV_32F); am.put(0, 0, alpha)
        val band = dilate(BooleanArray(n) { alpha[it] > 0f && alpha[it] < 1f }, h, w, Mat.ones(3, 3, CvType.CV_8U))
        val ref = guided(gray, am, max(2, r), 1e-4); gray.release(); am.release()
        val rv = FloatArray(n); ref.get(0, 0, rv); ref.release()
        for (i in 0 until n) if (band[i]) alpha[i] = rv[i].coerceIn(0f, 1f)
        // tàn dư cùng sắc với nền (sáng hơn nên vượt ngưỡng ΔE) sát mép nền: coi là nền
        val ba = bd.lab[1]; val bb = bd.lab[2]
        val bc = hypot(ba.toDouble(), bb.toDouble())
        if (bc > 20.0) {
            val kk = 2 * max(3, (0.008 * max(h, w)).toInt()) + 1
            val zone = dilate(BooleanArray(n) { alpha[it] < 0.05f }, h, w, ellipse(kk))
            for (i in 0 until n) {
                val a = px[3 * i + 1]; val b = px[3 * i + 2]
                val c = hypot(a.toDouble(), b.toDouble())
                val cos = (a * ba + b * bb) / (c * bc + 1e-6)
                if (cos > 0.93 && c > 0.5 * bc && zone[i]) alpha[i] = 0f
            }
        }
        // vết bẩn, bóng, bụi trên phông: bỏ các mảng nhỏ rời khỏi khối người lớn nhất
        val (nf, lf, af) = components(BooleanArray(n) { alpha[it] > 0.02f }, h, w)
        if (nf > 2) {
            val amax = (1 until nf).maxOf { af[it] }
            val small = BooleanArray(nf) { it > 0 && af[it] < 0.05 * amax }
            if (small.any { it }) {
                val rm = dilate(BooleanArray(n) { small[lf[it]] }, h, w, ellipse(2 * r + 3))
                for (i in 0 until n) if (rm[i]) alpha[i] = 0f
            }
        }
        return Mat(h, w, CvType.CV_32F).also { it.put(0, 0, alpha) }
    }

    /** Làm mờ chuẩn hoá: trung bình có trọng số [m] của [img] quanh mỗi điểm (σ [s]); chỗ không có điểm nào thì [fb]. */
    private fun normBlur(img: Mat, m: Mat, s: Double, fb: (Int) -> FloatArray): FloatArray {
        val h = img.rows(); val w = img.cols(); val n = h * w
        val m3 = Mat(); Core.merge(listOf(m, m, m), m3)
        val num = Mat(); Core.multiply(img, m3, num); m3.release()
        Imgproc.GaussianBlur(num, num, Size(0.0, 0.0), s)
        val den = Mat(); Imgproc.GaussianBlur(m, den, Size(0.0, 0.0), s)
        val nv = FloatArray(n * 3); num.get(0, 0, nv); num.release()
        val dv = FloatArray(n); den.get(0, 0, dv); den.release()
        for (i in 0 until n) {
            if (dv[i] > 1e-3f) { for (c in 0 until 3) nv[3 * i + c] /= max(dv[i], 1e-3f) }
            else { val f = fb(i); for (c in 0 until 3) nv[3 * i + c] = f[c] }
        }
        return nv
    }

    /** Đổi nền đồng màu của ảnh sang [bgr]. Trả (ảnh, ghi chú); không dò được nền thì (ảnh gốc, lý do). */
    fun replace(img: Mat, bgr: IntArray, info: Info? = null): Pair<Mat, String> {
        val bd = info ?: detect(img) ?: return img to ("Không đổi nền: viền ảnh không đồng màu (nền có vật thể, nhiều màu " +
            "hoặc chuyển màu mạnh). Đổi nền chỉ dùng cho ảnh thẻ, phông trơn")
        val am = alphaMatte(img, bd)
        val h = img.rows(); val w = img.cols(); val n = h * w
        val alpha = FloatArray(n); am.get(0, 0, alpha)
        val fg = alpha.sumOf { it.toDouble() } / n
        if (fg > 0.97) { am.release(); return img to "Không đổi nền: không tách được vùng nền khỏi người" }
        val f = Mat(); img.convertTo(f, CvType.CV_32FC3)
        val iv = FloatArray(n * 3); f.get(0, 0, iv)
        val fb = FloatArray(3) { bd.bgr[it].toFloat() }
        // màu nền tại chỗ (có bóng đổ) dưới cả vùng người
        val mBg = Mat(h, w, CvType.CV_32F); mBg.put(0, 0, FloatArray(n) { if (alpha[it] < 0.02f) 1f else 0f })
        val bOld = normBlur(f, mBg, max(6.0, 0.03 * max(h, w))) { fb }; mBg.release()
        val r = max(2, (0.004 * max(h, w)).toInt())
        // màu người ở vùng đặc (đã xói r px vào trong), lan ra viền bằng làm mờ chuẩn hoá
        val s8 = Mat(h, w, CvType.CV_8U); s8.put(0, 0, ByteArray(n) { if (alpha[it] > 0.97f) 1 else 0 })
        Imgproc.erode(s8, s8, ellipse(2 * r + 1))
        val solid = Mat(); s8.convertTo(solid, CvType.CV_32F); s8.release()
        val sv = FloatArray(n); solid.get(0, 0, sv)
        val fProp = normBlur(f, solid, max(3.0, 0.006 * max(h, w))) { i -> FloatArray(3) { iv[3 * i + it] } }
        solid.release(); f.release(); am.release()
        // alpha theo phép chiếu ở dải viền: điểm = α·người + (1−α)·nền
        val band = BooleanArray(n) { alpha[it] > 0f && sv[it] < 0.5f }
        val proj = FloatArray(n); val den2 = FloatArray(n)
        for (i in 0 until n) {
            var num = 0.0; var den = 0.0
            for (c in 0 until 3) {
                val dfb = fProp[3 * i + c] - bOld[3 * i + c]
                num += (iv[3 * i + c] - bOld[3 * i + c]) * dfb; den += dfb * dfb
            }
            den2[i] = den.toFloat()
            proj[i] = (num / max(den, 1.0)).coerceIn(0.0, 1.0).toFloat()
        }
        val pm = Mat(h, w, CvType.CV_32F); pm.put(0, 0, proj)
        Imgproc.GaussianBlur(pm, pm, Size(0.0, 0.0), 0.8); pm.get(0, 0, proj); pm.release()
        for (i in 0 until n) {
            if (band[i] && den2[i] > 900f) alpha[i] = min(proj[i], 1f)
            // sợi rất mờ (α < 0,12) là bụi nền: bỏ để không còn màng mờ quanh đầu; kéo giãn phần còn lại
            if (band[i]) alpha[i] = ((alpha[i] - 0.12f) / 0.76f).coerceIn(0f, 1f)
        }
        val out = ByteArray(n * 3)
        for (i in 0 until n) {
            val a = alpha[i]
            val t = ((a - 0.15f) / 0.35f).coerceIn(0f, 1f)
            val keepOrig = a > 0.985f && sv[i] > 0.5f
            for (c in 0 until 3) {
                val v = iv[3 * i + c]
                val fc = if (keepOrig) v else {
                    val formula = ((v - (1f - a) * bOld[3 * i + c]) / max(a, 0.05f)).coerceIn(0f, 255f)
                    t * formula + (1f - t) * fProp[3 * i + c]
                }
                out[3 * i + c] = (a * fc + (1f - a) * bgr[c] + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        val res = Mat(h, w, CvType.CV_8UC3); res.put(0, 0, out)
        return res to "Đã đổi màu nền (${Math.round(100 * (1 - fg))} % diện tích ảnh)"
    }
}
