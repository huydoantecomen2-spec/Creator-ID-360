package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Làm mịn da, xoá mụn, nám, tàn nhang, sẹo, giảm quầng thâm mắt: cổng sát từng dòng của net_anh/skin.py bản PC 0.30.0
 * (tab "Da"). Chạy trên Lab, chỉ trong mặt nạ da; mỗi mục một mức 0..1, 0 = tắt. Không model, chỉ OpenCV.
 *
 * Nguồn thuật toán (xem NGHIEN_CUU.md): LoG đa thang của NessAiver 2013 để dò điểm (ở đây xấp xỉ bằng hiệu hai Gauss
 * có trọng số mặt nạ), tách tần số của nhiếp ảnh (làm mịn chỉ ở tầng giữa, giữ vân da), ngưỡng thích nghi theo MAD.
 *
 * Khác bản PC: điện thoại chưa có ParseNet nên mặt nạ da và mặt nạ mắt do nơi gọi dựng (xem [Deshine.skinMask512],
 * [eyeMask512]); phần còn lại cùng công thức.
 */
object Skin {
    val SLIDERS = listOf("smooth", "acne", "melasma", "freckle", "scar", "eyebag")
    /** Mặc định khi bật "Làm đẹp" (PC 0.29.0). */
    val DEFAULTS = mapOf("smooth" to 0.4, "acne" to 0.7, "melasma" to 0.6, "freckle" to 0.5, "scar" to 0.4, "eyebag" to 0.35)
    val LABELS = mapOf("smooth" to "Làm mịn da", "acne" to "Xoá mụn", "melasma" to "Giảm nám", "freckle" to "Giảm tàn nhang",
        "scar" to "Mờ sẹo, vết thâm", "eyebag" to "Giảm quầng thâm mắt")

    const val MAX_CROP = 1100
    private const val MOLE_LO = 5.0f
    private const val MOLE_HI = 8.0f
    private val SCALES_SMALL = doubleArrayOf(0.004, 0.0065, 0.010)
    private val SCALES_MID = doubleArrayOf(0.015, 0.022)
    private val SCALES_LARGE = doubleArrayOf(0.04, 0.06)

    private fun ss(x: Float, lo: Float, hi: Float): Float {
        val t = ((x - lo) / max(hi - lo, 1e-6f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun ssP(x: Plane, lo: Float, hi: Float) = Plane(x.w, x.h, FloatArray(x.n) { ss(x.v[it], lo, hi) })

    private fun madSigma(x: Plane, m: Plane): Float {
        var c = 0
        for (i in 0 until x.n) if (m.v[i] > 0.5f) c++
        if (c < 50) return 0f
        val v = FloatArray(c); var j = 0
        for (i in 0 until x.n) if (m.v[i] > 0.5f) v[j++] = x.v[i]
        val med = median(v)
        for (i in v.indices) v[i] = abs(v[i] - med)
        return 1.4826f * median(v)
    }

    private fun median(a: FloatArray): Float {
        val s = a.copyOf(); s.sort()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else 0.5f * (s[n / 2 - 1] + s[n / 2])
    }

    private fun dog(x: Plane, w: Plane, sig: Double, ratio: Double = 2.0): Plane {
        val a = Planes.nblur(x, w, sig); val b = Planes.nblur(x, w, ratio * sig)
        for (i in 0 until a.n) a.v[i] -= b.v[i]
        return a
    }

    private fun zmax(bands: List<Plane>, base: Float, k: Float, mIn: Plane): Plane {
        var z: Plane? = null
        for (r in bands) {
            val d = max(base, k * madSigma(r, mIn))
            val zz = Plane(r.w, r.h, FloatArray(r.n) { r.v[it] / d })
            z = if (z == null) zz else Plane(r.w, r.h, FloatArray(r.n) { max(z!!.v[it], zz.v[it]) })
        }
        return z!!
    }

    private fun maxOf(list: List<Plane>): Plane {
        val o = list[0].copy()
        for (p in list.drop(1)) for (i in 0 until o.n) if (p.v[i] > o.v[i]) o.v[i] = p.v[i]
        return o
    }

    /** Đóng khung thành phần liên thông > 0,5: trả nhãn, thống kê (diện tích, hộp), số thành phần. */
    private class Comps(val n: Int, val lab: Mat, val stats: Mat, val cent: Mat) {
        fun area(i: Int) = stats.get(i, Imgproc.CC_STAT_AREA)[0]
        fun release() { lab.release(); stats.release(); cent.release() }
    }

    private fun comps(x: Plane): Comps {
        val bw = Mat(x.h, x.w, CvType.CV_8U)
        bw.put(0, 0, ByteArray(x.n) { if (x.v[it] > 0.5f) 1 else 0 })
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(bw, lab, st, cen, 8, CvType.CV_32S)
        bw.release()
        return Comps(n, lab, st, cen)
    }

    private fun labels(c: Comps, n: Int): IntArray { val a = IntArray(n); c.lab.get(0, 0, a); return a }

    /** Xoá các thành phần được đánh dấu [bad] cùng vùng giãn 5×5 quanh chúng. */
    private fun kill(x: Plane, lab: IntArray, bad: BooleanArray): Plane {
        val m = Mat(x.h, x.w, CvType.CV_8U)
        m.put(0, 0, ByteArray(x.n) { if (bad[lab[it]]) 1 else 0 })
        val d = Mat(); val k = Mat.ones(5, 5, CvType.CV_8U)
        Imgproc.dilate(m, d, k); m.release(); k.release()
        val db = ByteArray(x.n); d.get(0, 0, db); d.release()
        return Plane(x.w, x.h, FloatArray(x.n) { if (db[it].toInt() != 0) 0f else x.v[it] })
    }

    private fun shapeFilter(x: Plane, minRatio: Double = 0.4, minArea: Double = 3.0): Plane {
        val c = comps(x)
        if (c.n <= 1) { c.release(); return x }
        val lab = labels(c, x.n)
        val cnt = IntArray(c.n); val sx = DoubleArray(c.n); val sy = DoubleArray(c.n)
        val sxx = DoubleArray(c.n); val syy = DoubleArray(c.n); val sxy = DoubleArray(c.n)
        for (y in 0 until x.h) for (xx in 0 until x.w) {
            val l = lab[y * x.w + xx]; if (l == 0) continue
            cnt[l]++; sx[l] += xx; sy[l] += y; sxx[l] += xx.toDouble() * xx; syy[l] += y.toDouble() * y; sxy[l] += xx.toDouble() * y
        }
        val bad = BooleanArray(c.n); var any = false
        for (i in 1 until c.n) {
            if (c.area(i) < minArea) { bad[i] = true; any = true; continue }
            val n = cnt[i]; if (n < 6) continue
            val mx = sx[i] / n; val my = sy[i] / n
            val cxx = (sxx[i] - n * mx * mx) / (n - 1); val cyy = (syy[i] - n * my * my) / (n - 1)
            val cxy = (sxy[i] - n * mx * my) / (n - 1)
            val tr = cxx + cyy; val disc = sqrt(max((cxx - cyy) * (cxx - cyy) / 4 + cxy * cxy, 0.0))
            val e1 = tr / 2 - disc; val e2 = tr / 2 + disc
            if (e2 > 1e-6 && sqrt(max(e1, 0.0) / e2) < minRatio) { bad[i] = true; any = true }
        }
        val out = if (any) kill(x, lab, bad) else x
        c.release()
        return out
    }

    private fun limitBlobSize(x: Plane, maxArea: Double): Plane {
        val c = comps(x)
        if (c.n <= 1) { c.release(); return x }
        val bad = BooleanArray(c.n); var any = false
        for (i in 1 until c.n) if (c.area(i) > maxArea) { bad[i] = true; any = true }
        val out = if (any) kill(x, labels(c, x.n), bad) else x
        c.release()
        return out
    }

    private fun countBlobs(x: Plane): Int { val c = comps(x); val n = c.n - 1; c.release(); return n }

    class Spots(val acne: Plane, val freckle: Plane, val melasma: Plane, val scar: Plane, val stats: Map<String, Double>) {
        fun get(k: String) = when (k) { "acne" -> acne; "freckle" -> freckle; "melasma" -> melasma; else -> scar }
    }

    private fun erode3(m: Plane): Plane {
        val a = Mat(m.h, m.w, CvType.CV_8U); a.put(0, 0, ByteArray(m.n) { if (m.v[it] > 0.5f) 1 else 0 })
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))
        val e = Mat(); Imgproc.erode(a, e, k); a.release(); k.release()
        val b = ByteArray(m.n); e.get(0, 0, b); e.release()
        return Plane(m.w, m.h, FloatArray(m.n) { if (b[it].toInt() != 0) 1f else 0f })
    }

    /** Dò điểm: mụn (đỏ), tàn nhang (nâu nhỏ), nám (mảng nâu rộng), sẹo/vết thâm. [exclude]: vùng không dò (dưới mắt). */
    fun detectSpots(L: Plane, a: Plane, b: Plane, mask: Plane, facePx: Double, exclude: Plane? = null): Spots {
        val n = L.n
        val m = Plane(L.w, L.h, FloatArray(n) { mask.v[it] * (if (exclude != null) 1f - exclude.v[it].coerceIn(0f, 1f) else 1f) })
        val w = m.map { it + 1e-4f }
        val sg = { rel: Double -> max(0.8, rel * facePx) }
        val mIn = erode3(m)
        fun bands(ch: Plane, scales: DoubleArray, sign: Float = 1f, ratio: Double = 2.0) =
            scales.map { r -> dog(ch, w, sg(r), ratio).also { p -> if (sign != 1f) for (i in 0 until n) p.v[i] *= sign } }

        val rAll = bands(a, SCALES_SMALL + SCALES_MID)
        val dSmall = bands(L, SCALES_SMALL, -1f)
        val dMid = bands(L, SCALES_MID, -1f)
        val dLarge = bands(L, SCALES_LARGE, -1f, 4.0)
        val brLarge = bands(b, SCALES_LARGE, 1f, 4.0)
        val zR = zmax(rAll, 2.4f, 3.5f, mIn)
        val zDs = zmax(dSmall, 1.5f, 3.5f, mIn)
        val zDm = zmax(dSmall.drop(1) + dMid, 1.8f, 3.5f, mIn)
        val zBm = zmax((dSmall.drop(1) + dMid).map { p -> p.map { -it } }, 2.6f, 3.5f, mIn)
        val zDl = zmax(dLarge, 1.2f, 2.2f, mIn)
        val zBr = zmax(brLarge, 1.0f, 2.2f, mIn)
        val rRaw = maxOf(rAll)
        val dRaw = maxOf(dSmall + dMid)
        val dlRaw = maxOf(dLarge)

        val acne = Plane(L.w, L.h); val freckle = Plane(L.w, L.h); val scar = Plane(L.w, L.h); val melasma = Plane(L.w, L.h)
        for (i in 0 until n) {
            val rr = rRaw.v[i]; val dd = dRaw.v[i]
            val redRatio = (rr / max(dd + rr, 1e-3f)).coerceIn(0f, 1f)
            val notMole = 1f - ss(dd, MOLE_LO, MOLE_HI)
            acne.v[i] = ss(zR.v[i], 0.8f, 1.4f) * notMole
            freckle.v[i] = ss(zDs.v[i], 0.8f, 1.4f) * (1f - ss(redRatio, 0.55f, 0.85f)) * notMole
            val scarDark = ss(zDm.v[i], 0.8f, 1.4f) * (1f - ss(redRatio, 0.5f, 0.8f))
            val scarLight = ss(zBm.v[i], 0.8f, 1.4f)
            scar.v[i] = max(scarDark, scarLight) * notMole
            melasma.v[i] = ss(zBr.v[i], 1.0f, 2.0f) * max(ss(zDl.v[i], 0.3f, 1.0f), ss(dlRaw.v[i], 0.4f, 1.2f))
        }
        // nốt ruồi: vùng quanh điểm quá tối được loại khỏi mọi điểm
        val moleM = Mat(L.h, L.w, CvType.CV_8U); moleM.put(0, 0, ByteArray(n) { if (dRaw.v[it] > MOLE_HI) 1 else 0 })
        val kr = 2 * max(3, (0.02 * facePx).toInt()) + 1
        val ker = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kr.toDouble(), kr.toDouble()))
        val moleD = Mat(); Imgproc.dilate(moleM, moleD, ker); moleM.release(); ker.release()
        val mb = ByteArray(n); moleD.get(0, 0, mb); moleD.release()
        val keep = Plane(L.w, L.h, FloatArray(n) { if (mb[it].toInt() != 0) 1f else 0f }).blur(1.5)
        for (i in 0 until n) {
            val k = 1f - keep.v[i]
            acne.v[i] *= k; freckle.v[i] *= k; scar.v[i] *= k; melasma.v[i] *= k
        }

        val sigS = sg(SCALES_SMALL[0])
        fun finish(name: String, x0: Plane, grow: Double): Plane {
            var x = Plane(L.w, L.h, FloatArray(n) { x0.v[it] * mIn.v[it] })
            if (name != "melasma") {
                x = shapeFilter(x)
                val dil = Mat(); val xm = x.toMat(); val k3 = Mat.ones(3, 3, CvType.CV_8U)
                Imgproc.dilate(xm, dil, k3); xm.release(); k3.release()
                val dp = Plane.of(dil); dil.release()
                for (i in 0 until n) x.v[i] = max(x.v[i], dp.v[i] * 0.8f)
                x = x.blur(grow * max(sigS, 0.9))
            } else {
                x = x.blur(max(2.0, 0.02 * facePx))
            }
            return x.map { it.coerceIn(0f, 1f) }
        }
        var fAcne = finish("acne", acne, 0.9)
        var fFreckle = finish("freckle", freckle, 0.8)
        var fScar = finish("scar", scar, 0.9)
        val fMel = finish("melasma", melasma, 0.0)
        fFreckle = limitBlobSize(fFreckle, (0.04 * facePx) * (0.04 * facePx))
        fAcne = limitBlobSize(fAcne, (0.07 * facePx) * (0.07 * facePx))
        fScar = limitBlobSize(fScar, (0.09 * facePx) * (0.09 * facePx))
        val area = max(mIn.sum(), 1.0)
        fun frac(p: Plane): Double { var c = 0; for (v in p.v) if (v > 0.5f) c++; return c / area }
        val stats = mapOf("acne" to frac(fAcne), "freckle" to frac(fFreckle), "scar" to frac(fScar), "melasma" to frac(fMel),
            "n_acne" to countBlobs(fAcne).toDouble(), "n_freckle" to countBlobs(fFreckle).toDouble(), "n_scar" to countBlobs(fScar).toDouble())
        return Spots(fAcne, fFreckle, fMel, fScar, stats)
    }

    /** Vùng dưới mắt 0..1 dựng từ mặt nạ mắt (elip dưới mỗi mắt), giao với da. Không có mắt thì rỗng. */
    fun underEyeRegion(eye: Plane, skin: Plane, facePx: Double): Plane {
        val reg = Mat.zeros(eye.h, eye.w, CvType.CV_32F)
        val c = comps(eye)
        val order = (1 until c.n).sortedByDescending { c.area(it) }.take(2)
        for (i in order) {
            val bw = c.stats.get(i, Imgproc.CC_STAT_WIDTH)[0]; val bh = c.stats.get(i, Imgproc.CC_STAT_HEIGHT)[0]
            val y = c.stats.get(i, Imgproc.CC_STAT_TOP)[0]; val area = c.area(i)
            if (area < 6 || bw < 4) continue
            val cx = c.cent.get(i, 0)[0]; val bottom = y + bh
            val ax = 0.78 * bw; val ay = 0.42 * bw
            Imgproc.ellipse(reg, Point(Math.rint(cx), Math.rint(bottom + 0.30 * bw)), Size(ax.toInt().toDouble(), ay.toInt().toDouble()),
                0.0, 0.0, 360.0, Scalar(1.0), -1)
        }
        c.release()
        val rp = Plane.of(reg); reg.release()
        if (rp.max() <= 0f) return rp
        val bl = rp.blur(max(1.0, 0.012 * facePx))
        for (i in 0 until bl.n) bl.v[i] = (bl.v[i] * (if (skin.v[i] > 0.3f) 1f else 0f)).coerceIn(0f, 1f)
        return bl
    }

    /** Làm mịn: tầng mịn (vân da) giữ, tầng giữa làm mịn có giữ biên (bilateral trên bản thu nhỏ). */
    private fun smooth(lab: Array<Plane>, m: Plane, k: Float, facePx: Double): Array<Plane> {
        val sF = max(0.8, 0.006 * facePx)
        val g = Array(3) { lab[it].blur(sF) }
        val d = max(1.0, facePx / 360.0)
        val w = lab[0].w; val h = lab[0].h
        var small = Planes.merge3(g)
        val needScale = d > 1.0
        if (needScale) {
            val s = Mat(); Imgproc.resize(small, s, Size(max(8.0, Math.rint(w / d)), max(8.0, Math.rint(h / d))), 0.0, 0.0, Imgproc.INTER_AREA)
            small.release(); small = s
        }
        val sp = max(2.0, 0.02 * facePx / d)
        val diam = min(15.0, 2 * Math.rint(sp) + 1).toInt()
        for (r in 0 until 2) {
            val o = Mat(); Imgproc.bilateralFilter(small, o, diam, 9.0, sp); small.release(); small = o
        }
        if (needScale) {
            val s = Mat(); Imgproc.resize(small, s, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
            small.release(); small = s
        }
        val bp = Planes.split3(small); small.release()
        val c = floatArrayOf(0.2f, 0.6f, 0.6f)
        return Array(3) { ch ->
            Plane(w, h, FloatArray(w * h) { i ->
                val kk = k * m.v[i]
                val fine = lab[ch].v[i] - g[ch].v[i]
                lab[ch].v[i] + kk * (bp[ch].v[i] - g[ch].v[i]) - kk * c[ch] * fine
            })
        }
    }

    /** Vá cục bộ: chỗ có điểm, tầng thấp lấy từ da sạch quanh đó, giữ 60 % vân da; nám thì làm đều sắc tố. */
    private fun spotPatch(lab: Array<Plane>, m: Plane, spots: Spots, am: Map<String, Float>, facePx: Double): Array<Plane> {
        val n = m.n
        val small = Plane(m.w, m.h)
        for (name in listOf("acne", "freckle", "scar")) {
            val a = am.getValue(name)
            if (a > 1e-3f) { val sp = spots.get(name); for (i in 0 until n) small.v[i] = max(small.v[i], sp.v[i] * a) }
        }
        var out = Array(3) { lab[it].copy() }
        val sPore = max(0.7, 0.004 * facePx)
        if (small.max() > 1e-3f) {
            val wc = Plane(m.w, m.h, FloatArray(n) { i ->
                val allsp = max(spots.acne.v[i], max(spots.freckle.v[i], spots.scar.v[i]))
                val t = 1f - (allsp * 1.5f).coerceIn(0f, 1f)
                m.v[i] * t * t + 1e-4f
            })
            val sFill = max(2.0, 0.028 * facePx)
            val ref = Array(3) { Planes.nblur(lab[it], wc, sFill) }
            val wcm = wc.map { if (it > 0.5f) 1f else 0f }
            val hf = Array(3) { ch ->
                val bl = lab[ch].blur(sPore)
                val h = Plane(m.w, m.h, FloatArray(n) { lab[ch].v[it] - bl.v[it] })
                val cap = 2.5f * max(madSigma(h, wcm), 0.2f)
                for (i in 0 until n) h.v[i] = h.v[i].coerceIn(-cap, cap)
                h
            }
            for (ch in 0 until 3) for (i in 0 until n) {
                val target = ref[ch].v[i] + 0.6f * hf[ch].v[i]
                out[ch].v[i] += small.v[i] * (target - out[ch].v[i])
            }
        }
        val mel = am.getValue("melasma")
        if (mel > 1e-3f) out = pigmentEven(out, m, mel, facePx, spots.melasma)
        return out
    }

    /** Làm đều sắc tố (nám, mảng nâu, thâm): chỉ chỉnh nơi da NÂU hơn nền (b* lên), tầng cao (vân da) giữ nguyên. */
    private fun pigmentEven(lab: Array<Plane>, m: Plane, k: Float, facePx: Double, hint: Plane?): Array<Plane> {
        if (k <= 1e-3f) return lab
        val n = m.n
        val sLo = max(1.5, 0.02 * facePx); val sBig = max(5.0, 0.14 * facePx)
        val w0 = m.map { it + 1e-4f }
        val low = Array(3) { Planes.nblur(lab[it], w0, sLo) }
        val big0 = Planes.nblur(lab[2], w0, sBig)
        var brown = Plane(m.w, m.h, FloatArray(n) { ss(low[2].v[it] - big0.v[it], 0.8f, 3.0f) })
        if (hint != null) for (i in 0 until n) brown.v[i] = max(brown.v[i], 0.5f * hint.v[i].coerceIn(0f, 1f))
        var big: Array<Plane> = arrayOf(big0, big0, big0)
        for (r in 0 until 2) {
            val bc = brown
            val wc = Plane(m.w, m.h, FloatArray(n) { m.v[it] * (1f - bc.v[it]) * (1f - bc.v[it]) + 1e-4f })
            big = Array(3) { Planes.nblur(lab[it], wc, sBig) }
            brown = Plane(m.w, m.h, FloatArray(n) { max(ss(low[2].v[it] - big[2].v[it], 0.8f, 3.0f), 0.5f * bc.v[it]) })
        }
        val p0 = Plane(m.w, m.h, FloatArray(n) { ss(low[2].v[it] - big[2].v[it], 0.5f, 2.5f) * k * m.v[it] })
        val p = p0.blur(max(1.0, 0.008 * facePx))
        for (i in 0 until n) p.v[i] *= m.v[i]
        val out = Array(3) { lab[it].copy() }
        for (i in 0 until n) {
            out[0].v[i] = lab[0].v[i] + p.v[i] * 0.85f * (big[0].v[i] - low[0].v[i]).coerceIn(0f, 8f)
            out[1].v[i] = lab[1].v[i] + p.v[i] * 0.7f * (big[1].v[i] - low[1].v[i]).coerceIn(-8f, 0f)
            out[2].v[i] = lab[2].v[i] + p.v[i] * (big[2].v[i] - low[2].v[i]).coerceIn(-10f, 0f)
        }
        return out
    }

    /** Giảm quầng thâm: chỉ sáng thêm, kéo màu về phía má, giữ túi mắt thật. */
    private fun eyebag(lab: Array<Plane>, m: Plane, region: Plane, k: Float, facePx: Double): Array<Plane> {
        if (k <= 1e-3f || region.max() <= 1e-3f) return lab
        val n = m.n
        val wref = Plane(m.w, m.h, FloatArray(n) { m.v[it] * (1f - (region.v[it] * 2f).coerceIn(0f, 1f)) + 1e-4f })
        val sg = max(4.0, 0.10 * facePx)
        val Lr = Planes.nblur(lab[0], wref, sg); val ar = Planes.nblur(lab[1], wref, sg); val br = Planes.nblur(lab[2], wref, sg)
        val s = max(1.5, 0.03 * facePx)
        val wm = m.map { it + 1e-4f }
        val Ls = Planes.nblur(lab[0], wm, s); val aS = Planes.nblur(lab[1], wm, s); val bS = Planes.nblur(lab[2], wm, s)
        val out = Array(3) { lab[it].copy() }
        for (i in 0 until n) {
            val gap = (Lr.v[i] - Ls.v[i]).coerceIn(0f, 14f)
            val kk = k * region.v[i]
            out[0].v[i] = lab[0].v[i] + 0.85f * kk * gap
            out[1].v[i] = lab[1].v[i] + 0.6f * kk * (ar.v[i] - aS.v[i]).coerceIn(-6f, 6f)
            out[2].v[i] = lab[2].v[i] + 0.7f * kk * (br.v[i] - bS.v[i]).coerceIn(-6f, 8f)
        }
        return out
    }

    /** Trên ba kênh Lab; [amounts] khoá theo [SLIDERS]. Trả Lab mới (hoặc chính [lab] nếu không làm gì). */
    fun retouchLab(lab: Array<Plane>, mask: Plane, eye: Plane?, amounts: Map<String, Double>, facePx: Double,
                   stats: MutableMap<String, Double>? = null): Array<Plane> {
        val m = mask.map { it.coerceIn(0f, 1f) }
        val am = SLIDERS.associateWith { (amounts[it] ?: 0.0).coerceIn(0.0, 1.0).toFloat() }
        if (m.max() <= 1e-3f || am.values.none { it > 1e-3f }) return lab
        val region = if (eye != null) underEyeRegion(eye, m, facePx) else Plane(m.w, m.h)
        var out = lab
        if (listOf("acne", "freckle", "scar", "melasma").any { am.getValue(it) > 1e-3f }) {
            val spots = detectSpots(lab[0], lab[1], lab[2], m, facePx, region)
            stats?.let { s -> spots.stats.forEach { (k, v) -> s["da_$k"] = v } }
            out = spotPatch(out, m, spots, am, facePx)
        }
        if (am.getValue("eyebag") > 1e-3f) out = eyebag(out, m, region, am.getValue("eyebag"), facePx)
        if (am.getValue("smooth") > 1e-3f) out = smooth(out, m, 0.9f * am.getValue("smooth"), facePx)
        return out
    }

    /**
     * Áp lên ảnh BGR 8 bit trong vùng [mask] (0..1, cỡ ảnh); ngoài mặt nạ giữ nguyên tuyệt đối. Chỉ xử lý khung quanh mặt nạ
     * (lề 0,25 bề rộng mặt). Trả ảnh mới, hoặc chính [img] nếu không làm gì.
     */
    fun retouch(img: Mat, mask: Plane, eye: Plane?, amounts: Map<String, Double>, facePx: Double,
                stats: MutableMap<String, Double>? = null): Mat {
        if (SLIDERS.none { (amounts[it] ?: 0.0) > 1e-3 }) return img
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1
        for (y in 0 until mask.h) for (x in 0 until mask.w) if (mask.v[y * mask.w + x] > 0.01f) {
            if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
        }
        if (x1 < 0) return img
        val pad = max(8, (0.25 * facePx).toInt())
        val rx0 = max(0, x0 - pad); val ry0 = max(0, y0 - pad)
        val rx1 = min(img.cols(), x1 + pad + 1); val ry1 = min(img.rows(), y1 + pad + 1)
        val rect = org.opencv.core.Rect(rx0, ry0, rx1 - rx0, ry1 - ry0)
        fun cut(p: Plane): Plane {
            val o = Plane(rect.width, rect.height)
            for (y in 0 until rect.height) System.arraycopy(p.v, (y + ry0) * p.w + rx0, o.v, y * rect.width, rect.width)
            return o
        }
        val crop = img.submat(rect)
        val m = cut(mask); val em = eye?.let { cut(it) }
        val lab = Planes.lab(crop)
        val lab2 = retouchLab(lab, m, em, amounts, facePx, stats)
        val res = Planes.bgrF(lab2[0], lab2[1], lab2[2])
        val cf = Mat(); crop.convertTo(cf, CvType.CV_32FC3, 1.0 / 255.0)
        val c = Planes.split3(cf); val r = Planes.split3(res); cf.release(); res.release()
        for (ch in 0 until 3) for (i in 0 until m.n) {
            c[ch].v[i] = c[ch].v[i] + m.v[i].coerceIn(0f, 1f) * (r[ch].v[i] - c[ch].v[i])
        }
        val f = Planes.merge3(c); val u8 = Planes.toU8(f); f.release()
        val out = img.clone(); u8.copyTo(out.submat(rect)); u8.release(); crop.release()
        return out
    }

    /** Mặt nạ mắt 0..1 trên mặt căn 512 (FFHQ): hai elip quanh tâm mắt chuẩn. */
    fun eyeMask512(size: Int = 512): Plane {
        val k = size / 512.0
        val m = Mat.zeros(size, size, CvType.CV_32F)
        for (cx in doubleArrayOf(192.98, 318.90)) {
            Imgproc.ellipse(m, Point(cx * k, 240.0 * k), Size(28 * k, 11 * k), 0.0, 0.0, 360.0, Scalar(1.0), -1)
        }
        return Plane.of(m).also { m.release() }
    }

    /**
     * Làm đẹp da từng mặt của [img] (sửa tại chỗ, CV_8UC3), như [Deshine.applyToImage]: căn mặt về 512 dựng mặt nạ da
     * và mắt, đưa về khung ảnh rồi xử lý ngay trên điểm ảnh thật. [amounts]: mức từng mặt (khoá theo [SLIDERS]).
     * Trả số mặt đã xử lý.
     */
    fun applyToImage(img: Mat, faces: List<Array<DoubleArray>>, widths: List<Double>, amounts: List<Map<String, Double>>,
                     check: () -> Unit = {}): Int {
        var done = 0
        for (j in faces.indices) {
            val am = amounts[j]
            if (SLIDERS.none { (am[it] ?: 0.0) > 1e-3 }) continue
            check()
            val m = Align.similarity(faces[j], FaceStyles.FFHQ_512)
            val face = Mat(); Imgproc.warpAffine(img, face, m, Size(512.0, 512.0), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT_101)
            val skin512 = Deshine.skinMask512(face); face.release()
            val eye512 = eyeMask512()
            val inv = Mat(); Imgproc.invertAffineTransform(m, inv); m.release()
            val rect = Deshine.warpBox(inv, 512, img.cols(), img.rows())
            if (rect == null) { inv.release(); continue }
            val crop = img.submat(rect)
            val q = max(rect.width, rect.height).let { if (it > MAX_CROP) MAX_CROP.toDouble() / it else 1.0 }
            val sh = inv.clone()
            sh.put(0, 2, inv.get(0, 2)[0] - rect.x); sh.put(1, 2, inv.get(1, 2)[0] - rect.y)
            inv.release()
            val out = Planes.viaDelta(crop, MAX_CROP) { work ->
                val k = work.cols().toDouble() / rect.width
                val shk = Mat(); Core.multiply(sh, Scalar(k), shk)
                fun warp(p: Plane): Plane {
                    val src = p.toMat(); val mm = Mat()
                    Imgproc.warpAffine(src, mm, shk, work.size(), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0))
                    src.release()
                    return Plane.of(mm).also { mm.release(); for (i in 0 until it.n) it.v[i] = it.v[i].coerceIn(0f, 1f) }
                }
                val mask = warp(skin512); val eye = warp(eye512)
                shk.release()
                retouch(work, mask, eye, am, widths[j] * q)
            }
            sh.release()
            if (out !== crop) { out.copyTo(crop); out.release() }
            crop.release()
            done++
        }
        return done
    }
}
