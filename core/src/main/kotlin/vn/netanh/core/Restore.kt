package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Khôi phục ảnh cũ bản nhẹ chạy trên điện thoại, cổng một phần của net_anh/restore.py bản PC 0.10:
 *  1. xoay thẳng ảnh nằm ngang/ngược (dò mặt ở 4 hướng bằng RetinaFace)
 *  2. dò đốm bụi, đốm vàng, mảnh vụn (top-hat theo độ sáng và màu vàng, chỉ giữ hạt tròn), giống hệt bản PC
 *  3. vá bằng OpenCV (Telea). Bản PC còn dò vết xước, nếp gãy bằng U-Net (75 MB) và vá bằng LaMa (200 MB): quá nặng cho
 *     điện thoại, nên muốn vá xước thì bật Chất lượng cao nhất để gửi lên máy tính.
 *  4. phục hồi màu phai: kéo giãn kênh theo phân vị vùng giữa ảnh, cân bằng trắng mềm, tăng độ rực; ảnh đen trắng chỉ chuẩn
 *     mức sáng (không tô màu giả). Giống hệt bản PC.
 */
object Restore {
    /** Trả (ảnh đã xoay, số độ xoay theo chiều kim đồng hồ). Chỉ xoay khi hướng khác có điểm mặt hơn hẳn hướng hiện tại. */
    fun autoRotate(img: Mat, det: FaceDetector): Pair<Mat, Int> {
        val s = 640.0 / max(img.rows(), img.cols())
        val small = if (s < 1) Mat().also { Imgproc.resize(img, it, Size(0.0, 0.0), s, s, Imgproc.INTER_AREA) } else img
        val codes = mapOf(0 to -1, 90 to Core.ROTATE_90_CLOCKWISE, 180 to Core.ROTATE_180, 270 to Core.ROTATE_90_COUNTERCLOCKWISE)
        val score = HashMap<Int, Double>()
        try {
            for ((deg, code) in codes) {
                val x = if (code < 0) small else Mat().also { Core.rotate(small, it, code) }
                score[deg] = try { det.detect(x).sumOf { it.box[4] } } catch (e: Exception) { return img to 0 }
                    finally { if (x !== small) x.release() }
            }
        } finally {
            if (small !== img) small.release()
        }
        val best = score.maxByOrNull { it.value }!!.key
        val s0 = score[0]!!
        if (best != 0 && score[best]!! >= 1.0 && score[best]!! >= 2.0 * s0 + 0.5) {
            return Mat().also { Core.rotate(img, it, codes[best]!!) } to best
        }
        return img to 0
    }

    /**
     * Đốm sáng/vàng nhỏ (bụi, mảnh vụn, đốm ố), CV_8U 0/1 cùng cỡ ảnh. Top-hat chỉ bắt vật nhỏ hơn cửa sổ nên không dính
     * cạnh, vân vải, nếp áo; cần đủ sáng hơn quanh VÀ ngả vàng, hoặc rất sáng; chỉ giữ hạt tròn.
     */
    fun speckMask(img: Mat, strength: Double = 1.0): Mat {
        val h = img.rows(); val w = img.cols()
        val s = min(1.0, 1400.0 / max(h, w))
        val x = if (s < 1) Mat().also {
            Imgproc.resize(img, it, Size((w * s).roundToInt().toDouble(), (h * s).roundToInt().toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        } else img
        val lab8 = Mat(); Imgproc.cvtColor(x, lab8, Imgproc.COLOR_BGR2Lab)
        val xh = x.rows(); val xw = x.cols(); val n = xh * xw
        if (x !== img) x.release()
        val ch = ArrayList<Mat>(3); Core.split(lab8, ch); lab8.release()
        val r = max(3, (max(xh, xw) * 0.006).toInt())
        val se = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(2.0 * r + 1, 2.0 * r + 1))
        fun f32(m: Mat) = FloatArray(n).also { v -> val t = Mat(); m.convertTo(t, CvType.CV_32F); t.get(0, 0, v); t.release() }
        fun opened(m: Mat): FloatArray { val t = Mat(); m.convertTo(t, CvType.CV_32F); Imgproc.morphologyEx(t, t, Imgproc.MORPH_OPEN, se)
            return FloatArray(n).also { t.get(0, 0, it); t.release() } }
        val L = f32(ch[0]); val A = f32(ch[1]); val B = f32(ch[2])
        val oL = opened(ch[0]); val oB = opened(ch[2])
        val kk = (5 * r + 1) or 1
        val mb = Mat(); Imgproc.medianBlur(ch[2], mb, kk); val medB = f32(mb); mb.release()
        val ma = Mat(); Imgproc.medianBlur(ch[1], ma, kk); val medA = f32(ma); ma.release()
        ch.forEach { it.release() }; se.release()
        val t = 1.0 / max(strength, 0.2)
        val m = ByteArray(n)
        for (i in 0 until n) {
            val thL = L[i] - oL[i]; val thB = B[i] - oB[i]
            val spot = (thL > 30 * t && thB > 8 * t) || thL > 55 * t
            val gold = (B[i] - medB[i]) > 7 * t && hypot((A[i] - medA[i]).toDouble(), (B[i] - medB[i]).toDouble()) > 10 * t
            if (spot || gold) m[i] = 1
        }
        val mm = Mat(xh, xw, CvType.CV_8U); mm.put(0, 0, m)
        val lbl = Mat(); val st = Mat(); val cen = Mat()
        val num = Imgproc.connectedComponentsWithStats(mm, lbl, st, cen, 8, CvType.CV_32S); cen.release()
        val keep = BooleanArray(num)
        for (j in 1 until num) {
            val bw = st.get(j, Imgproc.CC_STAT_WIDTH)[0]; val bh = st.get(j, Imgproc.CC_STAT_HEIGHT)[0]
            val ar = st.get(j, Imgproc.CC_STAT_AREA)[0]
            // đốm bụi là hạt tròn: bỏ vật dài/mảnh (cạnh áo, ngón tay) và vật quá đặc (mảng màu thật)
            val roundish = max(bw, bh) <= 2.5 * max(min(bw, bh), 1.0) && ar >= 0.4 * bw * bh
            keep[j] = ar <= 0.0035 * n && ar >= 2 && roundish
        }
        st.release()
        val l = IntArray(n); lbl.get(0, 0, l); lbl.release()
        for (i in 0 until n) m[i] = if (keep[l[i]]) 1 else 0
        mm.put(0, 0, m)
        val k7 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(7.0, 7.0))
        Imgproc.dilate(mm, mm, k7); k7.release()
        if (xh != h || xw != w) Imgproc.resize(mm, mm, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_NEAREST)
        return mm
    }

    /** Vá vùng [mask] (CV_8U, khác 0 = vá) bằng OpenCV Telea, mép vá làm mềm như bản PC. */
    fun inpaint(img: Mat, mask: Mat): Mat {
        val m8 = Mat(); Imgproc.threshold(mask, m8, 0.0, 255.0, Imgproc.THRESH_BINARY)
        val r = max(3, (max(img.rows(), img.cols()) * 0.002).toInt())
        val out = Mat(); Photo.inpaint(img, m8, out, r.toDouble(), Photo.INPAINT_TELEA)
        val soft = Mat(); m8.convertTo(soft, CvType.CV_32F, 1.0 / 255.0); m8.release()
        Imgproc.GaussianBlur(soft, soft, Size(0.0, 0.0), 1.2)
        val s3 = Mat(); Core.merge(listOf(soft, soft, soft), s3); soft.release()
        val a = Mat(); img.convertTo(a, CvType.CV_32FC3); val b = Mat(); out.convertTo(b, CvType.CV_32FC3); out.release()
        Core.subtract(b, a, b); Core.multiply(b, s3, b); Core.add(a, b, a); s3.release(); b.release()
        val res = Mat(); a.convertTo(res, CvType.CV_8UC3); a.release()
        return res
    }

    private fun pct(sorted: FloatArray, p: Double): Double = Color.percentile(sorted, p)

    /** Phân vị kiểu numpy của các giá trị k/255 đếm bằng lược đồ (nhanh, không cần sắp xếp hàng triệu số). */
    private fun pctHist(hist: LongArray, total: Long, p: Double): Double {
        val pos = p / 100.0 * (total - 1)
        val lo = pos.toLong(); val hi = min(lo + 1, total - 1)
        fun at(idx: Long): Int { var c = 0L; for (v in 0 until 256) { c += hist[v]; if (c > idx) return v }; return 255 }
        val a = at(lo) / 255.0; val b = at(hi) / 255.0
        return a + (pos - lo) * (b - a)
    }

    /** Độ lệch hướng màu (Lab a/b, phân vị 5–95 %) vùng giữa ảnh: ~0 với ảnh đen trắng thật, 15–25 với ảnh màu nhạt, 40+ với ảnh màu. */
    fun monoSpread(img: Mat): Double {
        val h = img.rows(); val w = img.cols()
        val core = img.submat((h * .2).toInt(), (h * .8).toInt(), (w * .2).toInt(), (w * .8).toInt())
        val s = Mat(); Imgproc.resize(core, s, Size(160.0, 160.0), 0.0, 0.0, Imgproc.INTER_AREA)
        val lab = Mat(); Imgproc.cvtColor(s, lab, Imgproc.COLOR_BGR2Lab); s.release()
        val px = ByteArray(160 * 160 * 3); lab.get(0, 0, px); lab.release()
        val a = FloatArray(160 * 160) { (px[3 * it + 1].toInt() and 0xff) - 128f }.also { it.sort() }
        val b = FloatArray(160 * 160) { (px[3 * it + 2].toInt() and 0xff) - 128f }.also { it.sort() }
        return hypot(pct(a, 95.0) - pct(a, 5.0), pct(b, 95.0) - pct(b, 5.0))
    }

    const val MONO_SPREAD = 22.0
    /** Từ mức này trở xuống là đen trắng thật (gồm ảnh nâu đỏ một màu): bỏ hết màu. */
    const val MONO_SURE = 5.0
    /** Từ mức này trở lên fade() xử lý như ảnh màu (kéo giãn, cân trắng, tăng rực) chứ không bỏ màu; giữa hai mức giảm mượt. */
    const val MONO_COLOUR = 12.0

    /** Ảnh đen trắng (hoặc nâu đỏ một màu): vùng giữa ảnh gần như không có màu thật. */
    fun isMono(img: Mat): Boolean = monoSpread(img) < MONO_SPREAD

    /**
     * Mức "bỏ màu" 0..1 của nhánh đen trắng: 1 với ảnh đen trắng thật, giảm mượt về 0 khi ảnh có chút màu. Ảnh màu nhạt (chụp
     * thiếu sáng, tường xám, da nhợt) trước đây bị coi là đen trắng và bị ép thành xám hoàn toàn.
     */
    fun monoWeight(spread: Double): Double {
        val t = ((spread - MONO_SURE) / (MONO_COLOUR - MONO_SURE)).coerceIn(0.0, 1.0)
        return 1.0 - t * t * (3 - 2 * t)
    }

    /** Phục hồi ảnh phai/ám màu. [amount] 0..1, [sat]: tăng độ rực (ảnh màu). Trả (ảnh, ghi chú). */
    fun fade(img: Mat, amount: Double = 1.0, sat: Double = 0.4): Pair<Mat, String> {
        val am = amount.coerceIn(0.0, 1.0)
        if (am <= 0) return img to ""
        val h = img.rows(); val w = img.cols(); val n = h * w
        val my = (h * 0.15).toInt(); val mx = (w * 0.15).toInt()
        val px = ByteArray(n * 3); img.get(0, 0, px)
        fun v(i: Int, c: Int) = (px[3 * i + c].toInt() and 0xff) / 255f
        val out = FloatArray(n * 3)
        val spread = monoSpread(img)
        if (spread < MONO_COLOUR) {
            val gw = monoWeight(spread) * am // ảnh màu nhạt giữ lại phần màu của nó
            val g = FloatArray(n) { 0.114f * v(it, 0) + 0.587f * v(it, 1) + 0.299f * v(it, 2) }
            val core = FloatArray((h - 2 * my) * (w - 2 * mx))
            var j = 0
            for (y in my until h - my) for (x in mx until w - mx) core[j++] = g[y * w + x]
            core.sort()
            val lo = pct(core, 0.5); val hi = max(pct(core, 99.5), lo + 0.25)
            for (i in 0 until n) {
                val y = ((g[i] - lo * 0.9) / (hi - lo * 0.9)).coerceIn(0.0, 1.0)
                for (c in 0 until 3) out[3 * i + c] = (v(i, c) * (1 - gw) + y * gw).toFloat()
            }
            return toU8(out, h, w) to "ảnh đen trắng: chuẩn mức sáng, gỡ ám màu giấy"
        }
        val gains = DoubleArray(3)
        val lo = DoubleArray(3); val hi = DoubleArray(3)
        for (c in 0 until 3) {
            val hist = LongArray(256); var tot = 0L
            for (y in my until h - my) for (x in mx until w - mx) { hist[px[3 * (y * w + x) + c].toInt() and 0xff]++; tot++ }
            val l0 = pctHist(hist, tot, 0.5); val h0 = pctHist(hist, tot, 99.5)
            lo[c] = l0 * 0.9; hi[c] = max(h0, l0 * 0.9 + 0.3)
            gains[c] = 1.0 / (hi[c] - lo[c])
        }
        for (i in 0 until n) for (c in 0 until 3) {
            val f = v(i, c)
            val st = ((f - lo[c]) / (hi[c] - lo[c])).coerceIn(0.0, 1.0)
            out[3 * i + c] = (f + (st - f) * am).toFloat()
        }
        // cân bằng trắng mềm (gray-world trên điểm không quá sáng/tối)
        val mean = DoubleArray(3); var cnt = 0
        for (i in 0 until n) {
            val l = (out[3 * i] + out[3 * i + 1] + out[3 * i + 2]) / 3f
            if (l > 0.15f && l < 0.85f) { for (c in 0 until 3) mean[c] += out[3 * i + c].toDouble(); cnt++ }
        }
        if (cnt == 0) { for (i in 0 until n) for (c in 0 until 3) mean[c] += out[3 * i + c].toDouble(); cnt = n }
        for (c in 0 until 3) mean[c] /= cnt
        val mm = mean.average()
        val gw = DoubleArray(3) { (mm / max(mean[it], 1e-3)).coerceIn(0.8, 1.25) }
        for (i in 0 until n) for (c in 0 until 3) {
            out[3 * i + c] = (out[3 * i + c] * (1 + (gw[c] - 1) * 0.5 * am)).coerceIn(0.0, 1.0).toFloat()
        }
        val u8 = toU8(out, h, w)
        val hsv = Mat(); Imgproc.cvtColor(u8, hsv, Imgproc.COLOR_BGR2HSV); u8.release()
        val hp = ByteArray(n * 3); hsv.get(0, 0, hp)
        val k = 1 + sat * am
        for (i in 0 until n) { // như numpy: nhân, kẹp 0..255, cắt phần thập phân
            hp[3 * i + 1] = ((hp[3 * i + 1].toInt() and 0xff) * k).coerceIn(0.0, 255.0).toInt().toByte()
        }
        hsv.put(0, 0, hp)
        val res = Mat(); Imgproc.cvtColor(hsv, res, Imgproc.COLOR_HSV2BGR); hsv.release()
        return res to "màu phai: kéo giãn kênh B/G/R ×${"%.2f".format(gains[0])}/${"%.2f".format(gains[1])}/" +
            "${"%.2f".format(gains[2])}, độ rực +${Math.round(sat * am * 100)} %"
    }

    private fun toU8(v: FloatArray, h: Int, w: Int): Mat {
        val b = ByteArray(v.size) { Math.rint(v[it] * 255.0).coerceIn(0.0, 255.0).toInt().toByte() } // làm tròn như numpy
        return Mat(h, w, CvType.CV_8UC3).also { it.put(0, 0, b) }
    }

    /** Cả chuỗi bản nhẹ: xoay → vá đốm → màu phai (hoặc màu cảnh khi [vivid] > 0). Ghi các bước vào [notes]. */
    fun run(img: Mat, repair: Double, fade: Double, rotate: Boolean, det: FaceDetector?, notes: MutableList<String>,
            check: () -> Unit = {}, say: (String) -> Unit = {}, vivid: Double = 0.0, onScene: () -> Unit = {}): Mat {
        var cur = img
        fun swap(next: Mat) { if (next !== cur && cur !== img) cur.release(); cur = next }
        if (rotate && det != null) {
            say("Đang kiểm tra hướng ảnh…")
            val (r, deg) = autoRotate(cur, det)
            swap(r)
            if (deg != 0) notes += "Đã xoay ảnh $deg° cho thẳng đứng"
        }
        check()
        if (repair > 0) {
            say("Đang dò bụi, vết ố…")
            val m = speckMask(cur, repair)
            val frac = Core.countNonZero(m).toDouble() / (m.rows() * m.cols())
            check()
            if (frac > 0) {
                say("Đang vá vết hỏng…")
                swap(inpaint(cur, m))
                notes += "Vá đốm bụi, vết ố (OpenCV, ${"%.1f".format(frac * 100)} % ảnh). Vết xước, nếp gãy: bật Chất lượng " +
                    "cao nhất để vá bằng AI trên máy tính"
            } else {
                notes += "Không thấy bụi hay vết ố đáng kể"
            }
            m.release()
        }
        check()
        var done = false
        if (vivid > 0) { // ảnh cảnh: khôi phục màu kiểu cảnh thay cho hồi màu phai (Scene.vivid)
            say("Đang phục hồi màu cảnh…")
            val faces = runCatching { det?.detect(cur) }.getOrNull()?.map { it.landmarks }
            val (f, note) = Scene.vivid(cur, vivid, faces)
            if (note.startsWith("Cảnh")) { swap(f); done = true; onScene() }
            if (note.isNotEmpty()) notes += note
        }
        if (fade > 0 && !done) {
            say("Đang phục hồi màu phai…")
            val (f, note) = Restore.fade(cur, fade)
            swap(f)
            if (note.isNotEmpty()) notes += note.replaceFirstChar { it.uppercase() }
        }
        return cur
    }
}
