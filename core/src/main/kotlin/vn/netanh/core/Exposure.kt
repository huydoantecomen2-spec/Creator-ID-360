package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.ln
import kotlin.math.min

/**
 * Sửa phơi sáng tự động, cổng của net_anh/exposure.py bản PC: ảnh quá tối, quá sáng, ngược sáng (mặt tối trên nền sáng).
 *
 * Máy chụp sai sáng là nhân cả ảnh tuyến tính với 2^EV, tức nhân giá trị điểm ảnh với 2^(EV/2,2). Nên sửa bằng một hệ
 * số nhân trên độ sáng Y, nhân R, G, B cùng tỉ lệ để giữ màu, thay vì Retinex kéo giãn cả dải (đo bản PC,
 * tools/exposure_bench.py: ảnh tối −2 EV, Retinex ΔL +40, SSIM 0,72 → 0,67; sửa phơi sáng ΔL ±6, SSIM 0,88).
 *  - Quá tối: L trung bình < 80 và phân vị 99 < 150. Đưa phân vị 99 của Y lên 0,9, trung vị không quá 0,5, tối đa 3 lần;
 *    vai mềm để vùng sáng không cháy. Có mặt thì không đẩy mặt quá 0,7.
 *  - Quá sáng: phân vị 95 của Y ≥ 0,97 và ≥ 2 % điểm cháy, hoặc mặt sáng quá 0,62 mà có điểm cháy; không phải hình đồ
 *    hoạ. Hạ để phân vị 75 về 0,62 (không mặt: cả trung vị về 0,42), mặt về 0,55, không làm mặt tối dưới 0,42. Hạ
 *    theo lớp sáng nền (guided filter): vùng phẳng như mặt hạ đều nên giữ vân, mảng trắng lớn vẫn trắng (đo bản PC:
 *    SSIM 0,894, IDS 0,969 so với 0,877 và 0,964 khi hạ bằng một đường cong cho cả ảnh).
 *  - Ngược sáng: mặt tối (Y < 0,4), nền quanh đầu sáng gấp ≥ 1,8 lần. Nâng mặt về 0,4 (tối đa 2 lần) theo vùng: hệ số
 *    từ lớp sáng nền giữ cạnh (guided filter) nên chỉ vùng tối được nâng; người được nâng đủ, vùng tối xa người 40 %.
 * Y = 0,299 R + 0,587 G + 0,114 B, 0..1. Kết quả khớp bản PC (ảnh mẫu do tools/make_exposure_fixtures.py tạo).
 */
object Exposure {
    const val DARK_L = 80.0
    const val DARK_HI = 150.0
    const val UNDER_TARGET = 0.90
    const val UNDER_MEDIAN = 0.50
    const val MAX_GAIN = 3.0
    const val FACE_MAX = 0.70
    const val OVER_P95 = 0.97
    const val OVER_CLIP = 0.02
    const val OVER_FACE = 0.62
    const val FACE_TARGET_OVER = 0.55
    const val FACE_MIN_OVER = 0.42
    const val OVER_P75 = 0.62
    const val OVER_MEDIAN = 0.42
    const val BACKLIT_FACE = 0.40
    const val BACKLIT_RATIO = 1.8
    const val BACKLIT_TARGET = 0.40
    const val MAX_LIFT = 2.0
    const val BACKLIT_FAR = 0.4
    const val SHOULDER = 0.80

    /** Kế hoạch sửa: [kind] "" (không sửa), "tối", "sáng" hoặc "ngược sáng". */
    data class Plan(
        val kind: String = "",
        val gain: Double = 1.0,
        val lift: Double = 1.0,
        val faceB: Double = 0.0,
        val note: String = "",
        val boxes: List<DoubleArray> = emptyList(),
    )

    /** Làm tròn như round() của Python (nửa về số chẵn), để kích thước, toạ độ khớp bản PC. */
    private fun pyRound(x: Double): Int = Math.rint(x).toInt()

    internal fun continuous(m: Mat): Mat = if (m.isContinuous) m else m.clone()

    /** Y 0..1 của ảnh BGR 8 bit, cùng phép tính float32 với bản PC. */
    fun luma(img: Mat): FloatArray {
        val c = continuous(img)
        val n = c.rows() * c.cols()
        val px = ByteArray(n * 3); c.get(0, 0, px)
        if (c !== img) c.release()
        return FloatArray(n) { i -> lumaAt(px, 3 * i) }
    }

    internal fun lumaAt(px: ByteArray, j: Int): Float {
        val b = (px[j].toInt() and 0xff) / 255f
        val g = (px[j + 1].toInt() and 0xff) / 255f
        val r = (px[j + 2].toInt() and 0xff) / 255f
        return r * 0.299f + g * 0.587f + b * 0.114f
    }

    /** Phân vị kiểu numpy (nội suy tuyến tính) của mảng đã sắp xếp. */
    internal fun pct(sorted: FloatArray, p: Double): Double {
        val n = sorted.size
        if (n == 0) return Double.NaN
        val pos = p / 100.0 * (n - 1)
        val lo = floor(pos).toInt(); val hi = min(lo + 1, n - 1)
        return sorted[lo] + (pos - lo) * (sorted[hi] - sorted[lo])
    }

    internal fun small(img: Mat, side: Int = 640): Pair<Mat, Double> {
        val h = img.rows(); val w = img.cols()
        val k = min(1.0, side.toDouble() / max(h, w))
        if (k >= 1) return img to 1.0
        val s = Mat()
        Imgproc.resize(img, s, Size(max(8, pyRound(w * k)).toDouble(), max(8, pyRound(h * k)).toDouble()), 0.0, 0.0,
            Imgproc.INTER_AREA)
        return s to k
    }

    /**
     * (Y trung vị giữa mặt, Y nền quanh đầu) của mặt lớn nhất; NaN nếu không có mặt. Nền quanh đầu: phân vị 75 của dải
     * bên cạnh và phía trên đầu (từ 1,2 khung sang ngang, 1,2 khung lên trên), bỏ phần đầu và người.
     */
    fun faceLuma(y: FloatArray, h: Int, w: Int, boxes: List<DoubleArray>, k: Double = 1.0): Pair<Double, Double> {
        var best = Double.NaN to Double.NaN
        var area = 0.0
        for (b in boxes) {
            val x1 = b[0] * k; val y1 = b[1] * k; val x2 = b[2] * k; val y2 = b[3] * k
            val fw = x2 - x1; val fh = y2 - y1
            if (fw < 8 || fh < 8 || fw * fh <= area) continue
            val r0 = max(0.0, y1 + fh * 0.25).toInt(); val r1 = min(h.toDouble(), y2 - fh * 0.2).toInt()
            val c0 = max(0.0, x1 + fw * 0.25).toInt(); val c1 = min(w.toDouble(), x2 - fw * 0.25).toInt()
            if (r1 <= r0 || c1 <= c0) continue
            val inner = FloatArray((r1 - r0) * (c1 - c0))
            var t = 0
            for (r in r0 until r1) for (c in c0 until c1) inner[t++] = y[r * w + c]
            inner.sort()
            val cx = (x1 + x2) / 2; val cy = (y1 + y2) / 2
            val ox0 = max(0.0, cx - 1.2 * fw).toInt(); val ox1 = min(w.toDouble(), cx + 1.2 * fw).toInt()
            val oy0 = max(0.0, cy - 1.2 * fh).toInt(); val oy1 = min(h.toDouble(), cy + 0.3 * fh).toInt()
            val ix0 = max(0, max(0.0, cx - 0.75 * fw).toInt() - ox0)
            val ix1 = max(0, min(w.toDouble(), cx + 0.75 * fw).toInt() - ox0)
            val iy0 = max(0, max(0.0, cy - 0.75 * fh).toInt() - oy0)
            val ring = ArrayList<Float>()
            for (r in oy0 until oy1) for (c in ox0 until ox1) {
                if (r - oy0 >= iy0 && c - ox0 >= ix0 && c - ox0 < ix1) continue
                ring += y[r * w + c]
            }
            val bg = if (ring.size > 16) pct(ring.toFloatArray().also { it.sort() }, 75.0) else Double.NaN
            best = pct(inner, 50.0) to bg
            area = fw * fh
        }
        return best
    }

    /**
     * Hình đồ hoạ (logo, hình vẽ, ảnh chụp màn hình): rất ít màu khác nhau (lượng tử 6 bit/kênh trên mẫu 256×256: logo
     * vài trăm màu, ảnh chụp 3 000–12 000). Ảnh đen trắng luôn ít màu nên không tính. Giãn dải giá trị (phân vị 0,5–99,5)
     * trước khi đếm: ảnh chụp tối chỉ dùng vài chục mức nên chưa giãn thì bị đếm ít màu như hình đồ hoạ.
     */
    fun isGraphic(small: Mat): Boolean {
        val s = Mat(); Imgproc.resize(small, s, Size(256.0, 256.0), 0.0, 0.0, Imgproc.INTER_NEAREST)
        val n = 256 * 256
        val px = ByteArray(n * 3); s.get(0, 0, px); s.release()
        var d1 = 0L; var d2 = 0L
        for (i in 0 until n) {
            val b = px[3 * i].toInt() and 0xff; val g = px[3 * i + 1].toInt() and 0xff; val r = px[3 * i + 2].toInt() and 0xff
            d1 += abs(r - g); d2 += abs(g - b)
        }
        if (d1.toDouble() / n + d2.toDouble() / n < 3) return false
        // phân vị kiểu numpy của mọi giá trị kênh, đếm qua biểu đồ 256 mức
        val hist = LongArray(256)
        for (v in px) hist[v.toInt() and 0xff]++
        fun at(idx: Long): Int { var c = 0L; for (v in 0 until 256) { c += hist[v]; if (c > idx) return v }; return 255 }
        fun pctInt(p: Double): Double {
            val pos = p / 100.0 * (3L * n - 1)
            val lo = floor(pos).toLong(); val a = at(lo); val b = at(min(lo + 1, 3L * n - 1))
            return a + (pos - lo) * (b - a)
        }
        val lo = pctInt(0.5); val d = max(pctInt(99.5) - lo, 1.0)
        val lut = IntArray(256) { v -> ((v - lo) * 255.0 / d).coerceIn(0.0, 255.0).toInt() / 4 }
        val seen = BooleanArray(1 shl 18)
        var cnt = 0
        for (i in 0 until n) {
            val q = (lut[px[3 * i].toInt() and 0xff] shl 12) or (lut[px[3 * i + 1].toInt() and 0xff] shl 6) or
                lut[px[3 * i + 2].toInt() and 0xff]
            if (!seen[q]) { seen[q] = true; cnt++ }
        }
        return cnt < 800
    }

    /** Quyết định sửa sáng cho ảnh BGR [img] với khung mặt [boxes] (x1, y1, x2, y2, toạ độ ảnh); [strength] 0..1. */
    fun plan(img: Mat, boxes: List<DoubleArray> = emptyList(), strength: Double = 1.0): Plan {
        if (strength <= 0) return Plan()
        val (sm, k) = small(img)
        try {
            val h = sm.rows(); val w = sm.cols()
            val y = luma(sm)
            val lab = Mat(); Imgproc.cvtColor(sm, lab, Imgproc.COLOR_BGR2Lab)
            val l = Mat(); Core.extractChannel(lab, l, 0); lab.release()
            val meanL = Core.mean(l).`val`[0]
            val p99L = percentileU8(l, 99.0); l.release()
            val sorted = y.copyOf().also { it.sort() }
            val p99 = pct(sorted, 99.0)
            val clip = y.count { it >= 0.98f }.toDouble() / y.size
            val (fy, bg) = faceLuma(y, h, w, boxes, k)
            val hasFace = !fy.isNaN()
            val med = pct(sorted, 50.0)
            // quá tối: cả vùng sáng nhất cũng tối
            if (meanL < DARK_L && p99L < DARK_HI) {
                var g = minOf(MAX_GAIN, UNDER_TARGET / max(p99, 1e-3), max(1.0, UNDER_MEDIAN / max(med, 1e-3)))
                if (hasFace) g = min(g, max(1.0, FACE_MAX / max(fy, 1e-3)))
                g = 1 + (g - 1) * strength
                return if (g > 1.05) Plan("tối", gain = g,
                    note = "Ảnh thiếu sáng: làm sáng ${"%.1f".format(g)} lần (giữ màu, không cháy vùng sáng)") else Plan()
            }
            // ngược sáng: mặt tối, nền quanh đầu sáng
            if (hasFace && fy < BACKLIT_FACE && !bg.isNaN() && bg >= max(0.5, BACKLIT_RATIO * fy)) {
                var lift = min(MAX_LIFT, BACKLIT_TARGET / max(fy, 1e-3))
                lift = 1 + (lift - 1) * strength
                return if (lift > 1.05) Plan("ngược sáng", lift = lift, faceB = fy, boxes = boxes,
                    note = "Ảnh ngược sáng: nâng sáng người ${"%.1f".format(lift)} lần, giữ nền sáng") else Plan()
            }
            // quá sáng: vùng sáng dồn sát trắng hoặc mặt sáng quá mà có điểm cháy; hình đồ hoạ thì bỏ qua
            val p75 = pct(sorted, 75.0); val p95 = pct(sorted, 95.0)
            val faceOver = hasFace && fy > OVER_FACE && (clip >= 0.01 || p99 >= 0.98)
            if ((faceOver || (p95 >= OVER_P95 && clip >= OVER_CLIP)) && !isGraphic(sm)) {
                var g = min(1.0, OVER_P75 / max(p75, 1e-3))
                // có mặt thì không dùng trung vị: áo tối, nền tối kéo trung vị xuống dù mặt đã sáng quá
                g = if (hasFace) maxOf(min(g, FACE_TARGET_OVER / fy), FACE_MIN_OVER / fy, 0.6)
                else max(min(g, OVER_MEDIAN / max(med, 1e-3)), 0.65)
                g = min(g, 1.0)
                g = 1 - (1 - g) * strength
                if (g < 0.95) return Plan("sáng", gain = g,
                    note = "Ảnh quá sáng: hạ sáng còn ${"%.0f".format(g * 100)} %, giữ vùng trắng")
            }
            return Plan()
        } finally {
            if (sm !== img) sm.release()
        }
    }

    /** Bảng tra 4096 mức cho hệ số g trên Y: g > 1 có vai mềm từ 0,8; g < 1 giữ trắng là trắng. */
    internal fun curve(g: Double): FloatArray = FloatArray(4096) { i ->
        val x = (i / 4095.0).toFloat().toDouble()
        if (g >= 1) {
            val v = (g * x).toFloat().toDouble()
            (if (v <= SHOULDER) v else SHOULDER + (1 - SHOULDER) * (1 - exp(-(v - SHOULDER) / (1 - SHOULDER)))).toFloat()
        } else {
            val t = ((x - SHOULDER) / (1 - SHOULDER)).coerceIn(0.0, 1.0)
            val w = t * t * (3 - 2 * t)
            (g * x * (1 - w) + x * w).toFloat()
        }
    }

    /** Nhân R, G, B của điểm ảnh tại [j] cùng tỉ lệ yNew / y (giữ màu), không để kênh nào vượt 255. */
    internal fun ratio(px: ByteArray, j: Int, y: Float, yNew: Float) {
        val b = px[j].toInt() and 0xff; val g = px[j + 1].toInt() and 0xff; val r = px[j + 2].toInt() and 0xff
        val mx = max(b, max(g, r)) / 255f
        var k = yNew / max(y, 1e-4f)
        k = min(k, 1f / max(mx, 1e-4f))
        if (y < 1e-4f) k = 1f
        px[j] = (b * k + 0.5f).coerceIn(0f, 255f).toInt().toByte()
        px[j + 1] = (g * k + 0.5f).coerceIn(0f, 255f).toInt().toByte()
        px[j + 2] = (r * k + 0.5f).coerceIn(0f, 255f).toInt().toByte()
    }

    /** Duyệt ảnh theo dải hàng (đỡ tốn bộ nhớ với ảnh 12 MP): [f] (hàng đầu, số hàng, điểm ảnh BGR) sửa tại chỗ. */
    internal inline fun bands(img: Mat, out: Mat, band: Int = 64, f: (Int, Int, ByteArray) -> Unit) {
        val w = img.cols()
        val buf = ByteArray(band * w * 3)
        var r0 = 0
        while (r0 < img.rows()) {
            val n = min(band, img.rows() - r0)
            val sub = img.submat(r0, r0 + n, 0, w)
            val c = continuous(sub)
            c.get(0, 0, buf)
            if (c !== sub) c.release()
            sub.release()
            f(r0, n, buf)
            val o = out.submat(r0, r0 + n, 0, w)
            if (o.isContinuous) o.put(0, 0, buf.copyOf(n * w * 3)) else {
                val t = Mat(n, w, CvType.CV_8UC3); t.put(0, 0, buf.copyOf(n * w * 3)); t.copyTo(o); t.release()
            }
            o.release()
            r0 += n
        }
    }

    /** Toạ độ nội suy tuyến tính như cv2.resize INTER_LINEAR (tâm điểm ảnh): (chỉ số trái, phải, trọng số). */
    private class Lin(dst: Int, src: Int) {
        val i0 = IntArray(dst); val i1 = IntArray(dst); val f = FloatArray(dst)
        init {
            val scale = src.toDouble() / dst
            for (d in 0 until dst) {
                var fx = ((d + 0.5) * scale - 0.5).toFloat().toDouble()
                var sx = floor(fx).toInt(); fx -= sx
                if (sx < 0) { fx = 0.0; sx = 0 }
                if (sx >= src - 1) { fx = 0.0; sx = src - 1 }
                i0[d] = sx; i1[d] = min(sx + 1, src - 1); f[d] = fx.toFloat()
            }
        }
    }

    /** Một hàng [r] của ảnh [m] (hs×ws) phóng tuyến tính lên cỡ (h, w), ghi vào [row]. */
    private class Up(val m: FloatArray, val hs: Int, val ws: Int, h: Int, w: Int) {
        private val ys = Lin(h, hs); private val xs = Lin(w, ws)
        private val same = hs == h && ws == w
        fun row(r: Int, row: FloatArray) {
            if (same) { System.arraycopy(m, r * ws, row, 0, ws); return }
            val a = ys.i0[r] * ws; val b = ys.i1[r] * ws; val fy = ys.f[r]
            for (c in row.indices) {
                val x0 = xs.i0[c]; val x1 = xs.i1[c]; val fx = xs.f[c]
                val top = m[a + x0] * (1 - fx) + m[a + x1] * fx
                val bot = m[b + x0] * (1 - fx) + m[b + x1] * fx
                row[c] = top * (1 - fy) + bot * fy
            }
        }
    }

    private fun toArray(m: Mat): FloatArray { val a = FloatArray(m.rows() * m.cols()); m.get(0, 0, a); return a }

    /**
     * Hệ số a, b của guided filter (He 2010) trên Y, tính ở ảnh nhỏ (cạnh ≤ [side]): lớp sáng nền = a·Y + b, a và b phóng
     * tuyến tính lên cỡ ảnh (fast guided filter). Giữ cạnh rõ giữa người và nền sáng nên không quầng.
     */
    private fun guidedCoeffs(img: Mat, yFull: FloatArray?, radiusFrac: Double = 0.03, eps: Double = 0.02,
                             side: Int = 512): Triple<FloatArray, Int, Int> {
        val h = img.rows(); val w = img.cols()
        val k = min(1.0, side.toDouble() / max(h, w))
        val ys = Mat()
        if (k < 1) {
            // Y 8 bit của ảnh to thu nhỏ (đỡ một ảnh float cỡ gốc); lệch tối đa 0,5/255 so với Y float, không đáng kể
            val gray = Mat(); Imgproc.cvtColor(img, gray, Imgproc.COLOR_BGR2GRAY)
            val g = Mat()
            Imgproc.resize(gray, g, Size(max(8, pyRound(w * k)).toDouble(), max(8, pyRound(h * k)).toDouble()), 0.0, 0.0,
                Imgproc.INTER_AREA)
            gray.release(); g.convertTo(ys, CvType.CV_32F, 1.0 / 255); g.release()
        } else {
            ys.create(h, w, CvType.CV_32F); ys.put(0, 0, yFull ?: luma(img))
        }
        val r = max(2, pyRound(radiusFrac * max(ys.rows(), ys.cols())))
        val ks = Size(2.0 * r + 1, 2.0 * r + 1)
        fun box(x: Mat): Mat = Mat().also { Imgproc.boxFilter(x, it, -1, ks, Point(-1.0, -1.0), true, Core.BORDER_REFLECT) }
        val m = box(ys)
        val yy = Mat(); Core.multiply(ys, ys, yy)
        val m2 = box(yy); yy.release()
        val mm = Mat(); Core.multiply(m, m, mm)
        val v = Mat(); Core.subtract(m2, mm, v); m2.release(); mm.release()
        val den = Mat(); Core.add(v, Scalar(eps), den)
        val a = Mat(); Core.divide(v, den, a); v.release(); den.release()
        val am = Mat(); Core.multiply(a, m, am)
        val b = Mat(); Core.subtract(m, am, b); am.release(); m.release()
        val a2 = box(a); val b2 = box(b); a.release(); b.release()
        val n = ys.rows() * ys.cols()
        val out = FloatArray(2 * n)
        System.arraycopy(toArray(a2), 0, out, 0, n); System.arraycopy(toArray(b2), 0, out, n, n)
        val dims = Triple(out, ys.rows(), ys.cols())
        a2.release(); b2.release(); ys.release()
        return dims
    }

    /**
     * Vùng người ước lượng từ khung mặt: đầu (elip) và thân bên dưới (hình thang loe dần tới đáy ảnh), viền rất mềm.
     * Tính ở ảnh nhỏ (cạnh ≤ [side]); trả (mảng, số hàng, số cột) ở cỡ nhỏ đó.
     */
    internal fun personPrior(h: Int, w: Int, boxes: List<DoubleArray>, side: Int = 256): Triple<FloatArray, Int, Int> {
        val k = min(1.0, side.toDouble() / max(h, w))
        val hs = max(8, pyRound(h * k)); val ws = max(8, pyRound(w * k))
        val m = Mat.zeros(hs, ws, CvType.CV_32F)
        var sig = 2.0
        for (b in boxes) {
            val x1 = b[0] * k; val y1 = b[1] * k; val x2 = b[2] * k; val y2 = b[3] * k
            val fw = x2 - x1; val fh = y2 - y1
            val cx = (x1 + x2) / 2; val cy = (y1 + y2) / 2
            Imgproc.ellipse(m, Point(pyRound(cx).toDouble(), pyRound(cy - 0.1 * fh).toDouble()),
                Size(max(1, pyRound(0.9 * fw)).toDouble(), max(1, pyRound(1.1 * fh)).toDouble()), 0.0, 0.0, 360.0,
                Scalar(1.0), -1)
            val pts = listOf(cx - fw to cy + 0.6 * fh, cx + fw to cy + 0.6 * fh, cx + 2.2 * fw to cy + 2.0 * fh,
                cx + 2.4 * fw to hs.toDouble(), cx - 2.4 * fw to hs.toDouble(), cx - 2.2 * fw to cy + 2.0 * fh)
                .map { (x, y) -> Point(pyRound(x).toDouble(), pyRound(y).toDouble()) }
            val poly = MatOfPoint(*pts.toTypedArray())
            Imgproc.fillPoly(m, listOf(poly), Scalar(1.0)); poly.release()
            sig = max(sig, 0.5 * fw)
        }
        Imgproc.GaussianBlur(m, m, Size(0.0, 0.0), sig)
        val a = toArray(m); m.release()
        return Triple(a, hs, ws)
    }

    /** Áp kế hoạch [p] lên ảnh BGR 8 bit; trả ảnh mới (hoặc chính [img] nếu không sửa). */
    fun apply(img: Mat, p: Plan): Mat {
        if (p.kind.isEmpty()) return img
        val out = Mat(img.rows(), img.cols(), CvType.CV_8UC3)
        val w = img.cols()
        if (p.kind == "tối") {
            val lut = curve(p.gain)
            bands(img, out) { _, n, px ->
                for (i in 0 until n * w) {
                    val y = lumaAt(px, 3 * i)
                    val yNew = lut[(y * 4095f + 0.5f).toInt().coerceIn(0, 4095)]
                    ratio(px, 3 * i, y, yNew)
                }
            }
            return out
        }
        // quá sáng, ngược sáng: hệ số theo lớp sáng nền (a·Y + b của guided filter)
        val h = img.rows()
        val yFull = if (max(h, w) <= 512) luma(img) else null
        val (ab, gh, gw) = guidedCoeffs(img, yFull)
        val gn = gh * gw
        val upA = Up(ab.copyOfRange(0, gn), gh, gw, h, w)
        val upB = Up(ab.copyOfRange(gn, 2 * gn), gh, gw, h, w)
        val ra = FloatArray(w); val rb = FloatArray(w)
        if (p.kind == "sáng") { // cả vùng phẳng hạ đều một hệ số (giữ vân), mảng trắng lớn có nền ≈ 1 nên giữ trắng
            val lut = curve(p.gain)
            bands(img, out) { r0, n, px ->
                for (rr in 0 until n) {
                    upA.row(r0 + rr, ra); upB.row(r0 + rr, rb)
                    for (c in 0 until w) {
                        val j = 3 * (rr * w + c)
                        val y = lumaAt(px, j)
                        val base = (ra[c] * y + rb[c]).coerceIn(1e-3f, 1f)
                        val f = lut[(base * 4095f + 0.5f).toInt().coerceIn(0, 4095)] / base
                        ratio(px, j, y, (y * f).coerceIn(0f, 1f))
                    }
                }
            }
            return out
        }
        // ngược sáng: đủ ở vùng tối như mặt, giảm dần về 1 ở vùng sáng; xa người nâng ít hơn
        val prior = if (p.boxes.isNotEmpty()) personPrior(h, w, p.boxes).let { (m, ph, pw) -> Up(m, ph, pw, h, w) } else null
        val hi = max(p.faceB * 1.8, min(0.65, p.faceB + 0.25))
        val span = max(hi - p.faceB, 1e-3).toFloat()
        val fb = p.faceB.toFloat()
        val lnLift = ln(p.lift.toFloat())
        val rp = FloatArray(w)
        val k = SHOULDER.toFloat()
        bands(img, out) { r0, n, px ->
            for (rr in 0 until n) {
                val r = r0 + rr
                upA.row(r, ra); upB.row(r, rb)
                if (prior != null) prior.row(r, rp)
                for (c in 0 until w) {
                    val j = 3 * (rr * w + c)
                    val y = lumaAt(px, j)
                    val base = ra[c] * y + rb[c]
                    val t = ((base - fb) / span).coerceIn(0f, 1f)
                    var s = 1 - t * t * (3 - 2 * t)
                    if (prior != null) s *= (BACKLIT_FAR + (1 - BACKLIT_FAR) * rp[c].coerceIn(0f, 1f)).toFloat()
                    val v = y * exp(lnLift * s)
                    var yNew = if (v <= k) v else k + (1 - k) * (1 - exp(-(v - k) / (1 - k)))
                    yNew = max(yNew, y) // chỉ nâng, không làm tối vùng nào
                    ratio(px, j, y, yNew)
                }
            }
        }
        return out
    }

    /** Lên kế hoạch và áp: trả (ảnh, kế hoạch). Ảnh trả về là chính [img] nếu không cần sửa. */
    fun correct(img: Mat, boxes: List<DoubleArray> = emptyList(), strength: Double = 1.0): Pair<Mat, Plan> {
        val p = plan(img, boxes, strength)
        return apply(img, p) to p
    }
}
