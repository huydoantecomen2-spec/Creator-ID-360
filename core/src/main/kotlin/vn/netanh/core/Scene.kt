package vn.netanh.core

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * Nâng màu sặc sỡ cho ảnh cũ chụp cảnh (nền không đồng màu, không phải đen trắng), cổng của restore.scene_vivid và
 * restore.scene_finish bản PC 0.14.1 (patch cảnh sặc sỡ 2026-11-26). Thay bước hồi màu phai khi được bật:
 * 1. gỡ ám vùng sáng theo từng kênh (kênh yếu của điểm trắng được nâng, càng sáng càng nhiều), bóng tối giữ nguyên;
 * 2. kéo giãn độ sáng rồi đưa tông giữa về ~0,32;
 * 3. lá cây, đất, đá (điểm ít màu ở vùng tối, tông giữa) ấm lên; độ rực kiểu vibrance, da giảm; ám vàng vùng sáng bớt.
 * Bước cuối [finish] chạy sau làm nét, tông: rõ nếp, nén vùng rất sáng, thêm rực màu áo ấm, kéo màu theo cạnh độ sáng.
 */
object Scene {
    const val PLAIN_BG_SPREAD = 6.0
    const val VIVID_WARM = 16.0
    const val VIVID_GAIN = 1.4
    const val VIVID_HI_CAST = 0.45
    /** Cạnh dài tối đa tính bước cuối trực tiếp; lớn hơn thì tính ở cỡ này rồi cộng phần thay đổi. */
    const val FINISH_MAX_SIDE = 2048

    /** "" nếu là ảnh cảnh có màu; ngược lại lý do bỏ qua. */
    fun check(img: Mat): String {
        if (Restore.isMono(img)) return "Ảnh đen trắng: không nâng màu cảnh"
        val bd = Backdrop.detect(img)
        if (bd != null && bd.spread < PLAIN_BG_SPREAD) return "Nền đồng màu (kiểu ảnh thẻ): không nâng màu cảnh"
        return ""
    }

    /** Hai mảng má theo 5 điểm mốc (đo, giữ màu da), như restore.cheek_mask. null nếu quá ít. */
    internal fun cheekMask(h: Int, w: Int, faces: List<Array<DoubleArray>>?): Plane? {
        if (faces.isNullOrEmpty()) return null
        val m = Mat.zeros(h, w, CvType.CV_8U)
        for (lm in faces) {
            val ed = hypot(lm[0][0] - lm[1][0], lm[0][1] - lm[1][1])
            if (ed < 8) continue
            for ((e, mo) in listOf(lm[0] to lm[3], lm[1] to lm[4])) {
                val cx = e[0] + 0.55 * (mo[0] - e[0]); val cy = e[1] + 0.55 * (mo[1] - e[1])
                Imgproc.circle(m, Point(cx.toInt().toDouble(), cy.toInt().toDouble()), max(2, (0.18 * ed).toInt()), Scalar(1.0), -1)
            }
        }
        val p = Plane.of(m).also { m.release() }
        return if (p.sum() >= 40) p else null
    }

    /** Khôi phục màu kiểu cảnh và nâng tông sặc sỡ. Trả (ảnh, ghi chú); ghi chú bắt đầu "Cảnh" khi đã làm. */
    fun vivid(img: Mat, amount: Double = 1.0, faces: List<Array<DoubleArray>>? = null): Pair<Mat, String> {
        val am = amount.coerceIn(0.0, 1.0)
        val why = check(img)
        if (am <= 1e-3 || why.isNotEmpty()) return img to why
        val h = img.rows(); val w = img.cols(); val n = h * w
        val f0 = Mat(); img.convertTo(f0, CvType.CV_32FC3, 1.0 / 255.0)
        val c = Planes.split3(f0); f0.release()
        val hi = DoubleArray(3) { Planes.percentile(c[it].v, 99.0) }
        val hmax = hi.max()
        val g = DoubleArray(3) { (hmax / max(hi[it], 1e-3)).coerceIn(1.0, 2.5) }
        for (i in 0 until n) {
            val y = 0.114 * c[0].v[i] + 0.587 * c[1].v[i] + 0.299 * c[2].v[i]
            val wt = ((y - 0.2) / 0.5).coerceIn(0.0, 1.0).pow(1.5) * am
            for (k in 0 until 3) c[k].v[i] = (c[k].v[i] * (1 + (g[k] - 1) * wt)).coerceIn(0.0, 1.0).toFloat()
        }
        val fm = Planes.merge3(c)
        val labM = Mat(); Imgproc.cvtColor(fm, labM, Imgproc.COLOR_BGR2Lab); fm.release()
        val lab = Planes.split3(labM); labM.release()
        val L = lab[0]
        val lo = Planes.percentile(L.v, 0.5); val hiL = Planes.percentile(L.v, 99.7)
        val span = max(hiL - lo, 20.0)
        val L2 = FloatArray(n) { ((L.v[it] - lo) / span).coerceIn(0.0, 1.0).toFloat() }
        val med = Planes.percentile(L2, 50.0)
        val gam = (ln(0.32) / ln(max(med, 1e-3))).coerceIn(0.5, 1.0)
        for (i in 0 until n) L.v[i] = (L.v[i] + (100 * L2[i].toDouble().pow(gam) - L.v[i]) * am).toFloat()
        val out8 = Planes.bgr(lab[0], lab[1], lab[2])
        // độ rực, ấm lên
        val skinM = Color.skinMask(out8)
        val skin = Plane.of(skinM).also { skinM.release() }
        cheekMask(h, w, faces)?.let { ch ->
            val b = ch.blur(3.0)
            for (i in 0 until n) skin.v[i] = max(skin.v[i], b.v[i])
        }
        val (L3, a, b) = Planes.lab(out8); out8.release()
        for (i in 0 until n) {
            val Lv = L3.v[i].toDouble(); val av = a.v[i].toDouble(); val bv = b.v[i].toDouble()
            val C = hypot(av, bv)
            val sk = skin.v[i].toDouble()
            val wm = (1 - C / 22).coerceIn(0.0, 1.0) * ((bv + 12) / 8).coerceIn(0.0, 1.0) *
                (1 - Lv / 70).coerceIn(0.0, 1.0).pow(0.7) * (1 - 0.7 * sk) * am
            var b2 = bv + VIVID_WARM * wm
            val a2 = av - 0.6 * VIVID_WARM * wm
            val hiM = ((Lv - 55) / 25).coerceIn(0.0, 1.0) * ((bv - 6) / 8).coerceIn(0.0, 1.0) * (1 - sk) * am
            b2 -= VIVID_HI_CAST * hiM * b2
            val k = 1 + VIVID_GAIN * am * (1 - hypot(a2, b2) / 55).coerceIn(0.0, 1.0) * (1 - 0.6 * sk)
            a.v[i] = (a2 * k).toFloat(); b.v[i] = (b2 * k).toFloat()
        }
        val out = Planes.bgr(L3, a, b)
        return out to "Cảnh: gỡ ám vùng sáng (kênh B/G/R ×${"%.2f".format(g[0])}/${"%.2f".format(g[1])}/${"%.2f".format(g[2])}), " +
            "tông giữa → 0,32, lá cây/đất ấm lên, độ rực ${Math.round(am * 100)} %"
    }

    /** Bước cuối cho ảnh đã qua [vivid] (sau làm nét, tông). Ảnh lớn tính ở cỡ ≤ [FINISH_MAX_SIDE]. */
    fun finish(img: Mat, amount: Double = 1.0): Mat {
        val am = amount.coerceIn(0.0, 1.0)
        if (am <= 1e-3) return img
        return Planes.viaDelta(img, FINISH_MAX_SIDE) { finishDirect(it, am) }
    }

    internal fun finishDirect(img: Mat, am: Double): Mat {
        val h = img.rows(); val w = img.cols(); val n = h * w
        val size = max(h, w)
        val (L, a, b) = Planes.lab(img)
        val L0m = L.toMat()
        val baseM = Color.guidedSmooth(L0m, max(4, (0.018 * size).toInt())); L0m.release()
        val base = Plane.of(baseM).also { baseM.release() }
        for (i in 0 until n) {
            val L0 = L.v[i].toDouble()
            val mid = (1 - abs(L0 / 55 - 1).pow(2)).coerceIn(0.35, 1.0)
            var x = L0 + 0.9 * am * mid * (L0 - base.v[i])
            if (x > 78) x = 78 + (x - 78) * (1 - 0.45 * am)
            L.v[i] = x.coerceIn(0.0, 100.0).toFloat()
        }
        val skM = Color.skinMask(img)
        val skin = Plane.of(skM).also { skM.release() }
        for (i in 0 until n) if (L.v[i] <= 38f) skin.v[i] = 0f
        for (i in 0 until n) { // vibrance 0,3·amount
            val C = hypot(a.v[i].toDouble(), b.v[i].toDouble())
            val k = 1 + 0.3 * am * (1 - C / 60).coerceIn(0.0, 1.0) * (1 - 0.6 * skin.v[i])
            a.v[i] = (a.v[i] * k).toFloat(); b.v[i] = (b.v[i] * k).toFloat()
        }
        for (i in 0 until n) { // quần áo màu ấm
            val av = a.v[i].toDouble(); val bv = b.v[i].toDouble()
            val C = hypot(av, bv)
            val warm = ((av - 6) / 10).coerceIn(0.0, 1.0) + ((bv - 14) / 8).coerceIn(0.0, 1.0) * (if (L.v[i] > 50f) 1.0 else 0.0)
            val k = 1 + 1.0 * am * warm.coerceIn(0.0, 1.0) * (1 - C / 70).coerceIn(0.0, 1.0) * (1 - skin.v[i])
            a.v[i] = (av * k).toFloat(); b.v[i] = (bv * k).toFloat()
        }
        val r = max(4, (0.0045 * size).toInt())
        val g = L.map { it / 100f }.toMat()
        for (ch in listOf(a, b)) {
            val src = ch.map { it / 128f }.toMat()
            val fM = Backdrop.guided(g, src, r, 2e-3); src.release()
            val f = Plane.of(fM).also { fM.release() }
            for (i in 0 until n) ch.v[i] += ((f.v[i] * 128f - ch.v[i]) * 0.6 * am).toFloat()
        }
        g.release()
        return Planes.bgr(L, a, b)
    }
}
