package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.floor
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Khử bóng loáng da (da dầu: vệt sáng chói ở trán, sống mũi, gò má, cằm), cổng của net_anh/deshine.py bản PC 0.13.
 *
 * Ánh bóng dầu là phản xạ gương: vùng bóng sáng hơn da quanh nó và nhạt màu hơn. Trên Lab, chỉ trong vùng da: tách tầng
 * nền rộng (tính bỏ qua vệt bóng), tầng giữa và tầng mịn; bản đồ bóng = phần tầng giữa sáng hơn nền × mức mất màu × độ
 * sáng; kéo tầng giữa của vùng bóng về gần nền (giữ 25 % khối), trả màu da, xoá đốm bóng nhỏ, thêm vân ở chỗ cháy sáng.
 *
 * Khác bản PC: điện thoại chưa có ParseNet nên mặt nạ da lấy theo màu da YCrCb trên mặt căn 512, bỏ mắt, lông mày, miệng
 * theo vị trí chuẩn FFHQ, và chỉ trong elip mặt ([skinMask512]). Không model, vài trăm ms một mặt.
 */
object Deshine {
    /** Cạnh dài tối đa của vùng mặt xử lý trực tiếp; lớn hơn thì tính ở cỡ nhỏ rồi cộng phần thay đổi (bộ nhớ). */
    const val MAX_CROP = 1100

    /**
     * Mặt nạ da 0..1 trên mặt căn 512 (FFHQ). Không nhạt dần về mép như [FaceStyles.skinMask] (trán sát chân tóc hay bóng
     * nhất): elip mặt đủ tới chân tóc, rồi mới nhạt; co vào một chút, làm mềm σ 3, bỏ viền 10 px như bản PC.
     */
    fun skinMask512(face: Mat): Plane {
        val size = face.rows()
        val k = size / 512.0
        val ycc = Mat(); Imgproc.cvtColor(face, ycc, Imgproc.COLOR_BGR2YCrCb)
        val m8 = Mat(); Core.inRange(ycc, Scalar(50.0, 135.0, 85.0), Scalar(255.0, 180.0, 135.0), m8); ycc.release()
        for (cx in doubleArrayOf(193.0, 319.0)) { // mắt + lông mày
            Imgproc.ellipse(m8, Point(cx * k, 222 * k), Size(48 * k, 40 * k), 0.0, 0.0, 360.0, Scalar(0.0), -1)
        }
        Imgproc.ellipse(m8, Point(257 * k, 372 * k), Size(62 * k, 28 * k), 0.0, 0.0, 360.0, Scalar(0.0), -1) // miệng
        val ker = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(7.0, 7.0))
        Imgproc.erode(m8, m8, ker); ker.release()
        val m = Plane.of(m8).also { m8.release() }
        for (i in 0 until m.n) m.v[i] /= 255f
        val out = m.blur(3.0)
        // elip mặt: 1 trong vùng mặt (tới chân tóc, cằm), nhạt về 0 ở ngoài: nền, áo cùng màu da không bị đụng
        for (y in 0 until size) for (x in 0 until size) {
            val r = sqrt(((x / k - 256) / 150.0).let { it * it } + ((y / k - 292) / 182.0).let { it * it })
            val win = ((1.18 - r) / 0.2).coerceIn(0.0, 1.0).toFloat()
            out.v[y * size + x] *= win
        }
        val t = (10 * k).toInt()
        for (y in 0 until size) for (x in 0 until size) {
            if (y < t || y >= size - t || x < t || x >= size - t) out.v[y * size + x] = 0f
        }
        return out
    }

    class Shine(val S: Plane, val Lm: Plane, val am: Plane, val bm: Plane, val ab: Plane, val bb: Plane,
                val excess: Plane, val sMid: Double)

    /** Bản đồ bóng 0..1 trên Lab. [facePx]: bề rộng mặt (px) để chọn thang đo. */
    internal fun shineMap(L: Plane, a: Plane, b: Plane, mask: Plane, facePx: Double): Shine {
        val n = L.n
        val sMid = max(1.2, 0.012 * facePx)
        val sBase = max(6.0, 0.10 * facePx)
        val w = mask.map { it + 1e-4f }
        val Lm = Planes.nblur(L, w, sMid); val am = Planes.nblur(a, w, sMid); val bm = Planes.nblur(b, w, sMid)
        var Lb = Planes.nblur(Lm, w, sBase)
        val w2 = Plane(L.w, L.h)
        for (i in 0 until n) {
            val s0 = ((Lm.v[i] - Lb.v[i] - 2f) / 6f).coerceIn(0f, 1f)
            w2.v[i] = mask.v[i] * (1f - s0) * (1f - s0) + 1e-4f
        }
        Lb = Planes.nblur(Lm, w2, sBase)
        val ab = Planes.nblur(am, w2, sBase); val bb = Planes.nblur(bm, w2, sBase)
        val excess = Plane(L.w, L.h)
        val S = Plane(L.w, L.h)
        for (i in 0 until n) {
            val Cm = sqrt(am.v[i] * am.v[i] + bm.v[i] * bm.v[i])
            val Cb = sqrt(ab.v[i] * ab.v[i] + bb.v[i] * bb.v[i])
            val ex = Lm.v[i] - Lb.v[i]
            excess.v[i] = ex
            val desat = ((Cb - Cm) / max(Cb, 6f)).coerceIn(0f, 1f)
            val bright = ((ex - 2f) / 10f).coerceIn(0f, 1f)
            val spec = (0.30f + 1.6f * desat).coerceIn(0f, 1f)
            val absl = ((Lm.v[i] - 50f) / 15f).coerceIn(0f, 1f)
            S.v[i] = bright * spec * absl * mask.v[i]
        }
        val Sb = S.blur(max(1.0, 0.5 * sMid))
        for (i in 0 until n) Sb.v[i] = Sb.v[i].coerceIn(0f, 1f)
        return Shine(Sb, Lm, am, bm, ab, bb, excess, sMid)
    }

    /** Khử bóng trên ba kênh Lab (sửa tại chỗ). */
    internal fun removeShineLab(L: Plane, a: Plane, b: Plane, mask: Plane, amount: Double, facePx: Double) {
        val am0 = amount.coerceIn(0.0, 1.0).toFloat()
        if (am0 <= 1e-3f || mask.max() <= 1e-3f) return
        val p = shineMap(L, a, b, mask, facePx)
        val n = L.n
        val L0 = L.copy(); val a0 = a.copy(); val b0 = b.copy()
        val L2 = FloatArray(n); val a2 = FloatArray(n); val b2 = FloatArray(n)
        val fine = FloatArray(n)
        for (i in 0 until n) {
            val k = am0 * p.S.v[i]
            val ex = max(p.excess.v[i], 0f)
            fine[i] = L0.v[i] - p.Lm.v[i]
            L2[i] = L0.v[i] - 0.75f * k * ex - 0.25f * k * fine[i]
            a2[i] = a0.v[i] + 0.8f * k * (p.ab.v[i] - p.am.v[i])
            b2[i] = b0.v[i] + 0.8f * k * (p.bb.v[i] - p.bm.v[i])
        }
        // đốm bóng nhỏ: sáng hơn da ngay quanh và nhạt màu hơn
        val ring = Planes.nblur(L0, mask.map { it + 1e-4f }, 3.0 * p.sMid)
        val spot = Plane(L.w, L.h)
        val bump = FloatArray(n)
        for (i in 0 until n) {
            val fpos = max(fine[i], 0f)
            val Cp = sqrt(a0.v[i] * a0.v[i] + b0.v[i] * b0.v[i])
            val Cmid = sqrt(p.am.v[i] * p.am.v[i] + p.bm.v[i] * p.bm.v[i])
            val desatP = ((Cmid - Cp) / max(Cmid, 6f)).coerceIn(0f, 1f)
            bump[i] = max(p.Lm.v[i] - ring.v[i], 0f)
            spot.v[i] = ((fpos + bump[i] - 3f) / 4f).coerceIn(0f, 1f) * (0.5f + 2f * desatP).coerceIn(0f, 1f) *
                ((L0.v[i] - 55f) / 15f).coerceIn(0f, 1f) * mask.v[i]
        }
        val sp = spot.blur(0.8)
        for (i in 0 until n) {
            val s = sp.v[i] * am0
            val k = am0 * p.S.v[i]
            val fpos = max(fine[i], 0f)
            L2[i] -= 0.85f * s * (fpos + 0.7f * bump[i] * (1f - 0.75f * k))
            a2[i] += 0.8f * s * (p.am.v[i] - a0.v[i])
            b2[i] += 0.8f * s * (p.bm.v[i] - b0.v[i])
        }
        // chỗ cháy sáng mất vân: mượn biên độ vân da quanh đó (nhiễu cố định theo hạt giống)
        var burntMax = 0f
        val burnt = FloatArray(n) { i -> (((p.Lm.v[i] - 92f) / 6f).coerceIn(0f, 1f) * am0 * p.S.v[i]).also { if (it > burntMax) burntMax = it } }
        if (burntMax > 0.05f) {
            val f2 = Plane(L.w, L.h, FloatArray(n) { fine[it] * fine[it] })
            val wt = Plane(L.w, L.h, FloatArray(n) { mask.v[it] * (1f - p.S.v[it]) + 1e-4f })
            val amp = Planes.nblur(f2, wt, 6 * p.sMid)
            val rng = java.util.Random(7)
            val nz = Plane(L.w, L.h, FloatArray(n) { rng.nextGaussian().toFloat() }).blur(max(0.6, 0.35 * p.sMid))
            var m = 0.0; var s2 = 0.0
            for (x in nz.v) { m += x; s2 += x.toDouble() * x }
            val sd = sqrt(max(s2 / n - (m / n) * (m / n), 0.0)).toFloat().coerceAtLeast(1e-6f)
            for (i in 0 until n) L2[i] += burnt[i] * 0.6f * sqrt(amp.v[i]) * nz.v[i] / sd
        }
        for (i in 0 until n) { L.v[i] = L2[i].coerceIn(0f, 100f); a.v[i] = a2[i]; b.v[i] = b2[i] }
    }

    /**
     * Khử bóng trên ảnh BGR 8 bit trong vùng [mask] (0..1, cỡ ảnh). Ngoài da giữ nguyên tuyệt đối. Trả (ảnh mới, tỉ lệ da
     * bị bóng trước khi khử).
     */
    fun removeShine(img: Mat, mask: Plane, amount: Double, facePx: Double): Pair<Mat, Double> {
        if (amount <= 1e-3) return img to 0.0
        val (L, a, b) = Planes.lab(img)
        val S0 = shineMap(L, a, b, mask, facePx).S
        var num = 0.0; var den = 0.0
        for (i in 0 until mask.n) { num += S0.v[i] * mask.v[i]; den += mask.v[i] }
        val frac = num / max(den, 1.0)
        removeShineLab(L, a, b, mask, amount, facePx)
        val res = Planes.bgrF(L, a, b)
        val crop = Mat(); img.convertTo(crop, CvType.CV_32FC3, 1.0 / 255.0)
        val c = Planes.split3(crop); val r = Planes.split3(res); crop.release(); res.release()
        for (ch in 0 until 3) for (i in 0 until mask.n) {
            c[ch].v[i] = c[ch].v[i] + mask.v[i] * (r[ch].v[i] - c[ch].v[i])
        }
        val f = Planes.merge3(c)
        return Planes.toU8(f).also { f.release() } to frac
    }

    /**
     * Khử bóng từng mặt của [img] (CV_8UC3, sửa tại chỗ), như Enhancer._deshine bản PC: căn mặt về 512 để dựng mặt nạ da,
     * đưa mặt nạ về khung quanh mặt trên ảnh rồi khử bóng ngay trên điểm ảnh thật. [faces]: 5 điểm mốc theo toạ độ [img],
     * [widths]: bề rộng khung mặt (px), [amounts]: cường độ từng mặt (0..1). Trả (số mặt đã khử, tỉ lệ bóng lớn nhất).
     */
    fun applyToImage(img: Mat, faces: List<Array<DoubleArray>>, widths: List<Double>, amounts: List<Double>,
                     check: () -> Unit = {}): Pair<Int, Double> {
        var done = 0; var worst = 0.0
        for (j in faces.indices) {
            val lm = faces[j]; val amount = amounts[j]; val fw = widths[j]
            if (amount <= 1e-3) continue
            check()
            val m = Align.similarity(lm, FaceStyles.FFHQ_512)
            val face = Mat(); Imgproc.warpAffine(img, face, m, Size(512.0, 512.0), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT_101)
            val m512 = skinMask512(face); face.release()
            val inv = Mat(); Imgproc.invertAffineTransform(m, inv); m.release()
            val rect = warpBox(inv, 512, img.cols(), img.rows())
            if (rect == null) { inv.release(); continue }
            val crop = img.submat(rect)
            val side = max(rect.width, rect.height)
            val q = if (side > MAX_CROP) MAX_CROP.toDouble() / side else 1.0
            val sh = inv.clone()
            sh.put(0, 2, inv.get(0, 2)[0] - rect.x); sh.put(1, 2, inv.get(1, 2)[0] - rect.y)
            inv.release()
            var frac = 0.0
            val out = Planes.viaDelta(crop, MAX_CROP) { work ->
                val k = work.cols().toDouble() / rect.width
                val shk = Mat(); Core.multiply(sh, Scalar(k), shk)
                val mm = Mat(); Imgproc.warpAffine(m512.toMat(), mm, shk, work.size(), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0))
                shk.release()
                val mask = Plane.of(mm).also { mm.release() }
                for (i in 0 until mask.n) mask.v[i] = mask.v[i].coerceIn(0f, 1f)
                val (r, f) = removeShine(work, mask, amount, fw * q)
                frac = f
                r
            }
            sh.release()
            if (out !== crop) { out.copyTo(crop); out.release() }
            crop.release()
            worst = max(worst, frac); done++
        }
        return done to worst
    }

    /** Khung bao (trên ảnh w×h) của hình vuông [size] của mặt căn qua phép [inv]; null nếu nằm ngoài. */
    internal fun warpBox(inv: Mat, size: Int, w: Int, h: Int): Rect? {
        val m = DoubleArray(6); for (r in 0..1) for (c in 0..2) m[3 * r + c] = inv.get(r, c)[0]
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for ((x, y) in listOf(0.0 to 0.0, size.toDouble() to 0.0, 0.0 to size.toDouble(), size.toDouble() to size.toDouble())) {
            val u = m[0] * x + m[1] * y + m[2]; val v = m[3] * x + m[4] * y + m[5]
            x0 = min(x0, u); y0 = min(y0, v); x1 = max(x1, u); y1 = max(y1, v)
        }
        val a = max(0, floor(x0).toInt()); val b = max(0, floor(y0).toInt())
        val c = min(w, ceil(x1).toInt() + 1); val d = min(h, ceil(y1).toInt() + 1)
        return if (c - a < 4 || d - b < 4) null else Rect(a, b, c - a, d - b)
    }
}
