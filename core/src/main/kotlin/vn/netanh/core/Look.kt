package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Thông số một tông mẫu (net_anh/look.py bản PC 0.14.1). Đích màu theo Lab (L 0..100), độ mạnh từng phần 0..1. Ghi được
 * vào file preset .netanh.json (khoá "look" của bộ, cùng tên khoá với bản PC).
 */
data class Look(
    val name: String = "Trong sáng",
    val skin_L: Double = 75.0,
    val skin_a: Double = 11.5,
    val skin_b: Double = 14.0,
    val skin: Double = 0.8,
    val skin_light: Double = 0.8,
    val even: Double = 0.4,
    val clean: Double = 0.0,
    val tidy: Double = 0.0,
    val lips_a: Double = 33.0,
    val lips_b: Double = 15.0,
    val lips: Double = 0.7,
    val hair: Double = 0.5,
    val white: Double = 0.7,
    val cool: Double = 1.5,
    val contrast: Double = 0.6,
    val range_target: Double = 88.0,
    val bg_clean: Double = 0.9,
    val bg_lift: Double = 3.0,
) {
    fun values(): List<Double> = listOf(skin_L, skin_a, skin_b, skin, skin_light, even, clean, tidy, lips_a, lips_b, lips,
        hair, white, cool, contrast, range_target, bg_clean, bg_lift)

    fun toMap(): Map<String, Any?> = LinkedHashMap<String, Any?>().also { m ->
        m["name"] = name
        LookTone.KEYS.zip(values()).forEach { (k, v) -> m[k] = v }
    }

    /** Cùng thông số (bỏ qua tên): để nhận ra tông có sẵn trong file. */
    fun sameAs(o: Look): Boolean = values().zip(o.values()).all { (x, y) -> abs(x - y) < 1e-6 }
}

/** Mặt nạ 0..1 cỡ ảnh. core: da giữa mặt (đo màu); skin: da mặt, tai, cổ (áp màu); lips; hair. */
class LookMasks internal constructor(internal val core: Plane, internal val skin: Plane, internal val lips: Plane,
                                     internal val hair: Plane)

/**
 * Tông mẫu "Trong sáng" và "Da đẹp ảnh thẻ": đưa màu da, môi, tóc, vùng trắng, nền của ảnh chân dung về gần tông của bộ
 * ảnh thẻ mẫu huy gửi (2026-11-25). Cổng của look.apply bản PC 0.14.1 (kèm sửa loang màu: chỉ coi là da vùng sát mặt,
 * chỉ gỡ ám vùng trắng thật, chỉ làm phẳng nền khi phông thật sự trơn).
 *
 * Khác bản PC: điện thoại chưa có ParseNet nên mặt nạ vùng dựng từ 5 điểm mốc + màu ([masks]): da theo YCrCb trong elip
 * mặt, môi = elip quanh miệng chỉ lấy điểm đỏ hơn da, tóc = vùng tối ít màu quanh đầu (ngoài elip mặt).
 */
object LookTone {
    val KEYS = listOf("skin_L", "skin_a", "skin_b", "skin", "skin_light", "even", "clean", "tidy", "lips_a", "lips_b",
        "lips", "hair", "white", "cool", "contrast", "range_target", "bg_clean", "bg_lift")
    val RANGES = mapOf("skin_L" to (40.0 to 90.0), "skin_a" to (-5.0 to 30.0), "skin_b" to (-5.0 to 40.0),
        "skin" to (0.0 to 1.0), "skin_light" to (0.0 to 1.0), "even" to (0.0 to 1.0), "clean" to (0.0 to 1.0),
        "tidy" to (0.0 to 1.0), "lips_a" to (0.0 to 60.0), "lips_b" to (-10.0 to 40.0), "lips" to (0.0 to 1.0),
        "hair" to (0.0 to 1.0), "white" to (0.0 to 1.0), "cool" to (-5.0 to 5.0), "contrast" to (0.0 to 1.0),
        "range_target" to (50.0 to 100.0), "bg_clean" to (0.0 to 1.0), "bg_lift" to (-10.0 to 15.0))

    /** Tông có sẵn (khoá như look.LOOKS bản PC). */
    val LOOKS = linkedMapOf(
        "trong_sang" to Look(),
        "da_dep_the" to Look(name = "Da đẹp ảnh thẻ", skin_light = 0.9, even = 0.7, clean = 0.8, tidy = 0.6, lips = 0.6),
    )

    const val CLEAN_LO = 4.0; const val CLEAN_HI = 11.0
    const val CLEAN_A_LO = 2.5; const val CLEAN_A_HI = 8.0
    const val SKIN_LIGHT_MAX = 12.0
    const val LOW_T = 9.0; const val HIGH_T = 97.0
    const val GAIN_MAX = 1.35
    const val SKIN_REACH = 0.45
    const val SKIN_SIM = 8.0
    const val SKIN_SIM_L = 32.0
    const val BG_DEV_MEAN = 5.5; const val BG_DEV_P90 = 11.0
    const val BG_KEEP_LO = 6.0; const val BG_KEEP_HI = 14.0
    /** Cạnh dài tối đa tính tông mẫu trực tiếp; ảnh lớn hơn tính ở cỡ này rồi cộng phần thay đổi. */
    const val MAX_SIDE = 1600

    /** Đọc từ dict của file preset: khoá lạ bỏ qua, số ngoài khoảng kẹp lại (như Look.from_dict). */
    fun fromMap(d: Map<*, *>?, warn: MutableList<String>? = null): Look {
        var lk = Look()
        val vals = lk.values().toMutableList()
        for ((kAny, v) in d ?: emptyMap<Any, Any>()) {
            val k = kAny.toString()
            if (k == "name") {
                if (v is String) lk = lk.copy(name = v.trim().take(60).ifEmpty { lk.name })
                continue
            }
            val i = KEYS.indexOf(k)
            if (i < 0) { warn?.add("tông mẫu: bỏ qua khoá lạ “$k”"); continue }
            val x = when (v) { is Boolean -> null; is Long -> v.toDouble(); is Int -> v.toDouble(); is Double -> v.takeIf { it.isFinite() }; else -> null }
            if (x == null) { warn?.add("tông mẫu: “$k” không phải số"); continue }
            val r = RANGES.getValue(k)
            vals[i] = x.coerceIn(r.first, r.second)
        }
        return Look(lk.name, vals[0], vals[1], vals[2], vals[3], vals[4], vals[5], vals[6], vals[7], vals[8], vals[9],
            vals[10], vals[11], vals[12], vals[13], vals[14], vals[15], vals[16], vals[17])
    }

    private fun q(x: Plane, m: Plane, p: Double = 50.0): Double = Planes.percentile(Planes.select(x, m), p)

    private fun soft(d: Float, lo: Double, hi: Double): Float = (1.0 - (d - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat()

    /** Trọng số áp màu da: vùng da, cộng chỗ cùng màu da giữa mặt nhưng chỉ sát vùng da đã tách (cổ, vai, tay gần mặt). */
    internal fun skinWeight(L: Plane, a: Plane, b: Plane, mk: LookMasks, ca: Double, cb: Double, cL: Double, facePx: Double): Plane {
        val n = L.n
        val reach = max(3.0, SKIN_REACH * facePx)
        val sk8 = Mat(mk.skin.h, mk.skin.w, CvType.CV_8U)
        sk8.put(0, 0, ByteArray(n) { if (mk.skin.v[it] > 0.3f) 1 else 0 })
        val ker = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(2.0 * reach.toInt() + 1, 2.0 * reach.toInt() + 1))
        Imgproc.dilate(sk8, sk8, ker); ker.release()
        val near = Plane.of(sk8).also { sk8.release() }.blur(reach / 3.0)
        val w = Plane(L.w, L.h)
        for (i in 0 until n) {
            val da = a.v[i] - ca; val db = b.v[i] - cb
            var sim = exp(-(da * da + db * db) / (2 * SKIN_SIM * SKIN_SIM)) *
                (1 - (abs(L.v[i] - cL) - SKIN_SIM_L) / 10).coerceIn(0.0, 1.0)
            sim *= (sqrt((a.v[i] * a.v[i] + b.v[i] * b.v[i]).toDouble()) / 6.0).coerceIn(0.0, 1.0)
            sim *= near.v[i]
            w.v[i] = (max(mk.skin.v[i].toDouble(), sim) * (1 - mk.lips.v[i]) * (1 - mk.hair.v[i])).toFloat()
        }
        return w.blur(1.5)
    }

    /** Làm sạch da (tách tần số, chỉ trong vùng [w]): như look.clean_skin bản PC. Sửa L, a, b tại chỗ. */
    internal fun cleanSkin(L: Plane, a: Plane, b: Plane, w: Plane, facePx: Double, clean: Double, tidy: Double) {
        val n = L.n
        val wf = w.map { it + 1e-4f }
        val sMid = max(1.2, 0.009 * facePx); val sBase = max(5.0, 0.07 * facePx)
        val Lm = Planes.nblur(L, wf, sMid); val am = Planes.nblur(a, wf, sMid); val bm = Planes.nblur(b, wf, sMid)
        val Lb = Planes.nblur(Lm, wf, sBase); val ab = Planes.nblur(am, wf, sBase); val bb = Planes.nblur(bm, wf, sBase)
        val c = clean.toFloat()
        if (clean > 1e-3) {
            val w2 = Plane(L.w, L.h)
            for (i in 0 until n) {
                val spot = ((Lb.v[i] - Lm.v[i] - 1.5f) / 3f).coerceIn(0f, 1f)
                w2.v[i] = wf.v[i] * (1 - spot) * (1 - spot) + 1e-4f
            }
            val Lb2 = Planes.nblur(Lm, w2, sBase)
            for (i in 0 until n) {
                val dark = max(Lb2.v[i] - Lm.v[i], 0f)
                L.v[i] += c * w.v[i] * dark * soft(dark, CLEAN_LO, CLEAN_HI)
                val red = max(am.v[i] - ab.v[i], 0f)
                a.v[i] -= c * w.v[i] * red * soft(red, CLEAN_A_LO, CLEAN_A_HI) * 0.9f
                val brown = max(bm.v[i] - bb.v[i], 0f)
                b.v[i] -= c * w.v[i] * brown * soft(brown, CLEAN_A_LO, CLEAN_A_HI) * 0.5f
            }
        }
        if (tidy > 1e-3) {
            val Lw = Planes.nblur(Lm, wf, max(10.0, 0.18 * facePx))
            for (i in 0 until n) L.v[i] += (tidy * w.v[i] * max(Lw.v[i] - Lb.v[i], 0f) * 0.6).toFloat()
        }
    }

    /** Áp tông mẫu [lk] lên ảnh BGR 8 bit với mặt nạ [mk] cùng cỡ. Trả (ảnh mới, ghi chú). */
    fun apply(img: Mat, mk: LookMasks, lk: Look, amount: Double = 1.0): Pair<Mat, Map<String, DoubleArray>> {
        val am = amount.coerceIn(0.0, 1.0)
        val info = LinkedHashMap<String, DoubleArray>()
        if (am <= 1e-3 || mk.core.sum() < 50) return img to info
        val (L, a, b) = Planes.lab(img)
        val n = L.n; val w = img.cols(); val h = img.rows()
        val core = mk.core
        val cL = q(L, core); val ca = q(a, core); val cb = q(b, core)
        info["da_truoc"] = doubleArrayOf(cL, ca, cb)
        val facePx = sqrt(core.sum())
        // 1. da
        val ws = skinWeight(L, a, b, mk, ca, cb, cL, facePx)
        for (i in 0 until n) ws.v[i] = (ws.v[i] * am).toFloat()
        val da = lk.skin * (lk.skin_a - ca); val db = lk.skin * (lk.skin_b - cb)
        if (lk.even > 1e-3) {
            val s = max(3.0, 0.06 * facePx)
            val aS = a.blur(s); val bS = b.blur(s)
            for (i in 0 until n) {
                a.v[i] -= (lk.even * ws.v[i] * max(a.v[i] - aS.v[i], 0f)).toFloat()
                b.v[i] -= (lk.even * ws.v[i] * 0.5 * max(b.v[i] - bS.v[i], 0f)).toFloat()
            }
        }
        if (lk.clean > 1e-3 || lk.tidy > 1e-3) {
            val w01 = ws.map { (it / am).toFloat().coerceIn(0f, 1f) }
            cleanSkin(L, a, b, w01, facePx, lk.clean * am, lk.tidy * am)
        }
        for (i in 0 until n) { a.v[i] += (ws.v[i] * da).toFloat(); b.v[i] += (ws.v[i] * db).toFloat() }
        val dL = (lk.skin_light * (lk.skin_L - cL)).coerceIn(0.0, SKIN_LIGHT_MAX)
        if (dL > 0.05) {
            val k = (100 - (cL + dL)) / max(100 - cL, 1e-3)
            for (i in 0 until n) L.v[i] += (ws.v[i] * ((100 - (100 - L.v[i]) * k) - L.v[i])).toFloat()
        }
        // 2. môi
        if (lk.lips > 1e-3 && mk.lips.sum() > 20) {
            val la = q(a, mk.lips); val lb = q(b, mk.lips)
            for (i in 0 until n) {
                val wl = mk.lips.v[i] * am * lk.lips
                a.v[i] += (wl * (lk.lips_a - la)).toFloat(); b.v[i] += (wl * (lk.lips_b - lb)).toFloat()
            }
            info["moi_truoc"] = doubleArrayOf(la, lb)
        }
        // 3. tóc
        if (lk.hair > 1e-3 && mk.hair.sum() > 20) {
            for (i in 0 until n) {
                val wh = (mk.hair.v[i] * am * lk.hair).toFloat()
                a.v[i] *= (1 - wh); b.v[i] *= (1 - wh)
                L.v[i] -= wh * 0.25f * max(L.v[i] - 15f, 0f)
            }
        }
        // 4. vùng trắng thật (sắc độ < 4 đủ, hết ở 10) → trắng hơi lạnh
        if (lk.white > 1e-3) {
            for (i in 0 until n) {
                val C = sqrt(a.v[i] * a.v[i] + b.v[i] * b.v[i])
                val ww = (((L.v[i] - 78.0) / 12.0).coerceIn(0.0, 1.0) * (1 - (C - 4.0) / 6.0).coerceIn(0.0, 1.0) *
                    (1 - ws.v[i]) * am * lk.white).toFloat()
                a.v[i] *= (1 - ww)
                b.v[i] += ww * (-lk.cool.toFloat() - b.v[i])
            }
        }
        // 5. dải sáng tối
        if (lk.contrast > 1e-3) {
            val sm = Mat(); val lm = L.toMat()
            Imgproc.resize(lm, sm, Size(max(1, w / 4).toDouble(), max(1, h / 4).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            lm.release()
            val sv = Plane.of(sm).v; sm.release()
            val p5 = Planes.percentile(sv, 5.0); val p95 = Planes.percentile(sv, 95.0)
            val piv = q(L, core)
            val rng = p95 - p5
            val t = am * lk.contrast * ((lk.range_target - rng) / 25.0).coerceIn(0.0, 1.0)
            val loT = piv - (piv - p5) - t * max(p5 - LOW_T, 0.0)
            val hiT = p95 + t * max(HIGH_T - p95, 0.0)
            val gLo = ((piv - loT) / max(piv - p5, 1.0)).coerceIn(1.0, GAIN_MAX)
            val gHi = ((hiT - piv) / max(p95 - piv, 1.0)).coerceIn(1.0, GAIN_MAX)
            if (gLo > 1.005 || gHi > 1.005) {
                for (i in 0 until n) {
                    val d = L.v[i] - piv
                    var x = piv + if (d < 0) d * gLo else d * gHi
                    if (x > 94) x = 94 + 6 * tanh((x - 94) / 6)
                    if (x < 4) x = 4 * exp((x - 4) / 4)
                    L.v[i] = x.toFloat()
                }
            }
            info["dai_sang"] = doubleArrayOf(rng, gLo, gHi)
        }
        for (i in 0 until n) L.v[i] = L.v[i].coerceIn(0f, 100f)
        var out = Planes.bgr(L, a, b)
        info["da_sau"] = doubleArrayOf(q(L, core), q(a, core), q(b, core))
        // 6. nền phẳng
        if (lk.bg_clean > 1e-3) {
            val prot = Plane(w, h, FloatArray(n) { max(mk.hair.v[it], mk.skin.v[it]) })
            val (o2, done) = cleanBackdrop(out, am * lk.bg_clean, lk.bg_lift * am, prot)
            if (o2 !== out) { out.release(); out = o2 }
            if (done) info["nen"] = doubleArrayOf(1.0)
        }
        return out to info
    }

    /**
     * Nền đồng màu (dò từ viền): vùng nền chắc chắn (cách người, tóc, da một khoảng) thay bằng màu nền trơn, sáng thêm
     * [lift]. Chỉ làm khi phông thật sự trơn (độ lệch so với phông phẳng nhỏ); cây, trời, tường hoa văn giữ nguyên.
     */
    internal fun cleanBackdrop(img: Mat, amount: Double, lift: Double, protect: Plane?): Pair<Mat, Boolean> {
        val bd = Backdrop.detect(img) ?: return img to false
        if (amount <= 1e-3) return img to false
        val h = img.rows(); val w = img.cols(); val n = h * w
        val alphaM = Backdrop.alphaMatte(img, bd)
        val alpha = Plane.of(alphaM).also { alphaM.release() }
        if (alpha.sum() / n > 0.97) return img to false
        val r = max(3, (0.012 * max(h, w)).toInt())
        val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, ByteArray(n) { if (alpha.v[it] < 0.02f) 1 else 0 })
        if (protect != null) {
            val p8 = Mat(h, w, CvType.CV_8U); p8.put(0, 0, ByteArray(n) { if (protect.v[it] > 0.05f) 1 else 0 })
            val box = Mat.ones(2 * r + 1, 2 * r + 1, CvType.CV_8U)
            Imgproc.dilate(p8, p8, box); box.release()
            val pv = ByteArray(n); p8.get(0, 0, pv); p8.release()
            val mv = ByteArray(n); m.get(0, 0, mv)
            for (i in 0 until n) if (pv[i].toInt() != 0) mv[i] = 0
            m.put(0, 0, mv)
        }
        val ker = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(2.0 * r + 1, 2.0 * r + 1))
        Imgproc.erode(m, m, ker); ker.release()
        val mf = Plane.of(m).also { m.release() }
        if (mf.sum() < 0.02 * n) return img to false
        val (L, a, b) = Planes.lab(img)
        val s = max(8.0, 0.08 * max(h, w))
        val den = mf.blur(s)
        val flat = Array(3) { c ->
            val ch = arrayOf(L, a, b)[c]
            val num = Plane(w, h, FloatArray(n) { ch.v[it] * mf.v[it] }).blur(s)
            Plane(w, h, FloatArray(n) { i ->
                val sm = if (den.v[i] > 1e-3f) num.v[i] / max(den.v[i], 1e-3f) else bd.lab[c]
                0.5f * sm + 0.5f * bd.lab[c]
            })
        }
        for (i in 0 until n) flat[0].v[i] = (flat[0].v[i] + lift.toFloat()).coerceIn(0f, 100f)
        // độ lệch so với phông phẳng trong vùng nền
        val dev = FloatArray(n) { i ->
            val dl = L.v[i] - flat[0].v[i]; val d1 = a.v[i] - flat[1].v[i]; val d2 = b.v[i] - flat[2].v[i]
            sqrt(dl * dl + d1 * d1 + d2 * d2)
        }
        val inside = Planes.select(Plane(w, h, dev), mf)
        if (inside.isEmpty()) return img to false
        if (inside.average() > BG_DEV_MEAN || Planes.percentile(inside, 90.0) > BG_DEV_P90) return img to false
        val wg = mf.blur(r / 2.0)
        val nf = Planes.bgrF(flat[0], flat[1], flat[2])
        val nw = Planes.split3(nf); nf.release()
        val src = Mat(); img.convertTo(src, CvType.CV_32FC3)
        val sc = Planes.split3(src); src.release()
        val bytes = ByteArray(n * 3)
        for (i in 0 until n) {
            val keep = (1.0 - (dev[i] - BG_KEEP_LO) / (BG_KEEP_HI - BG_KEEP_LO)).coerceIn(0.0, 1.0)
            val g = (wg.v[i] * amount * keep).toFloat()
            for (c in 0 until 3) {
                val o = sc[c].v[i] * (1 - g) + nw[c].v[i] * 255f * g
                bytes[3 * i + c] = (o + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        return Mat(h, w, CvType.CV_8UC3).also { it.put(0, 0, bytes) } to true
    }

    // ------------------------------------------------------------- mặt nạ trên điện thoại (không ParseNet)

    /**
     * Mặt nạ vùng cho tông mẫu từ 5 điểm mốc các mặt của [img]: căn từng mặt về 512 (FFHQ), dựng mặt nạ ở đó rồi đưa về
     * ảnh, lấy lớn nhất giữa các mặt. null nếu không có mặt nào.
     */
    fun masks(img: Mat, faces: List<Array<DoubleArray>>): LookMasks? {
        if (faces.isEmpty()) return null
        val w = img.cols(); val h = img.rows()
        val acc = Array(4) { Plane(w, h) }
        var any = false
        for (lm in faces) {
            val m = Align.similarity(lm, FaceStyles.FFHQ_512)
            val face = Mat(); Imgproc.warpAffine(img, face, m, Size(512.0, 512.0), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT_101)
            val parts = masks512(face); face.release()
            val inv = Mat(); Imgproc.invertAffineTransform(m, inv); m.release()
            val rect = Deshine.warpBox(inv, 512, w, h)
            if (rect == null) { inv.release(); continue }
            inv.put(0, 2, inv.get(0, 2)[0] - rect.x); inv.put(1, 2, inv.get(1, 2)[0] - rect.y)
            for (k in 0 until 4) {
                val src = parts[k].toMat(); val dst = Mat()
                Imgproc.warpAffine(src, dst, inv, Size(rect.width.toDouble(), rect.height.toDouble()), Imgproc.INTER_LINEAR,
                    Core.BORDER_CONSTANT, Scalar(0.0)); src.release()
                val p = Plane.of(dst).also { dst.release() }
                val A = acc[k]
                for (yy in 0 until rect.height) for (xx in 0 until rect.width) {
                    val i = (rect.y + yy) * w + rect.x + xx
                    val v = p.v[yy * rect.width + xx].coerceIn(0f, 1f)
                    if (v > A.v[i]) A.v[i] = v
                }
            }
            inv.release()
            any = true
        }
        if (!any) return null
        for (i in 0 until acc[0].n) acc[0].v[i] = if (acc[0].v[i] > 0.5f) 1f else 0f
        return LookMasks(acc[0], acc[1], acc[2], acc[3])
    }

    /** Bốn mặt nạ (core, skin, lips, hair) trên mặt căn 512. */
    internal fun masks512(face: Mat): Array<Plane> {
        val S = 512
        val ycc = Mat(); Imgproc.cvtColor(face, ycc, Imgproc.COLOR_BGR2YCrCb)
        val sk8 = Mat(); Core.inRange(ycc, Scalar(50.0, 135.0, 85.0), Scalar(255.0, 180.0, 135.0), sk8); ycc.release()
        val feat = Mat.zeros(S, S, CvType.CV_8U)
        for (cx in doubleArrayOf(193.0, 319.0)) Imgproc.ellipse(feat, Point(cx, 222.0), Size(48.0, 40.0), 0.0, 0.0, 360.0, Scalar(255.0), -1)
        Imgproc.ellipse(feat, Point(257.0, 372.0), Size(62.0, 28.0), 0.0, 0.0, 360.0, Scalar(255.0), -1)
        val skin0 = Plane.of(sk8).also { sk8.release() }
        val fe = Plane.of(feat).also { feat.release() }
        val (L, a, b) = Planes.lab(face)
        val core = Plane(S, S); val skin = Plane(S, S); val lips = Plane(S, S); val hair = Plane(S, S)
        for (y in 0 until S) for (x in 0 until S) {
            val i = y * S + x
            val isSkin = skin0.v[i] > 0 && fe.v[i] == 0f
            val r = sqrt(((x - 256) / 150.0).let { it * it } + ((y - 292) / 182.0).let { it * it })
            // core: giữa mặt (hai má, mũi, trán dưới), da theo màu
            if (isSkin && sqrt(((x - 256) / 105.0).let { it * it } + ((y - 300) / 120.0).let { it * it }) < 1.0) core.v[i] = 1f
            // skin: mặt tới chân tóc, tai, cằm; cổ ngay dưới cằm
            val rs = sqrt(((x - 256) / 175.0).let { it * it } + ((y - 300) / 215.0).let { it * it })
            if (isSkin && rs < 1.0) skin.v[i] = 1f
        }
        // da: chỉ điểm cùng màu da giữa mặt (rèm, tường vàng be sát mặt cũng lọt khoảng YCrCb)
        val ca = Planes.percentile(Planes.select(a, core), 50.0)
        val cb = Planes.percentile(Planes.select(b, core), 50.0)
        val cL = Planes.percentile(Planes.select(L, core), 50.0)
        if (!ca.isNaN()) for (i in 0 until S * S) if (skin.v[i] > 0) {
            val da = a.v[i] - ca; val db = b.v[i] - cb
            if (da * da + db * db > 14.0 * 14.0 || abs(L.v[i] - cL) > 35) skin.v[i] = 0f
        }
        // môi: elip quanh miệng, chỉ điểm đỏ hơn màu da giữa mặt
        val lipE = Mat.zeros(S, S, CvType.CV_8U)
        Imgproc.ellipse(lipE, Point(257.0, 372.0), Size(52.0, 24.0), 0.0, 0.0, 360.0, Scalar(255.0), -1)
        val le = Plane.of(lipE).also { lipE.release() }
        for (i in 0 until S * S) {
            if (le.v[i] > 0 && !ca.isNaN()) lips.v[i] = ((a.v[i] - ca - 1.5) / 5.0).coerceIn(0.0, 1.0).toFloat()
        }
        // tóc: quanh đầu, ngoài elip mặt, tối và ít màu (tóc đen, nâu); nền xanh đậm, áo màu không bị tính
        for (y in 0 until S) for (x in 0 until S) {
            val i = y * S + x
            val rf = sqrt(((x - 256) / 150.0).let { it * it } + ((y - 292) / 182.0).let { it * it })
            val rh = sqrt(((x - 256) / 230.0).let { it * it } + ((y - 250) / 245.0).let { it * it })
            if (rh < 1.0 && rf > 0.92 && y < 420 && skin0.v[i] == 0f) {
                val C = sqrt(a.v[i] * a.v[i] + b.v[i] * b.v[i])
                if (L.v[i] < 38f && C < 20f) hair.v[i] = 1f
            }
        }
        fun soft(p: Plane, er: Int, blur: Double): Plane {
            var q = p
            if (er > 0) {
                val m = p.toMat(); val k = Mat.ones(er, er, CvType.CV_8U); Imgproc.erode(m, m, k); k.release()
                q = Plane.of(m); m.release()
            }
            return q.blur(blur)
        }
        val c = soft(core, 9, 0.1)
        val t = 10
        for (y in 0 until S) for (x in 0 until S) if (y < t || y >= S - t || x < t || x >= S - t) c.v[y * S + x] = 0f
        return arrayOf(c, soft(skin, 3, 2.0), lips.blur(1.5), soft(hair, 3, 2.0))
    }

    /**
     * Tông mẫu cho cả ảnh: dựng mặt nạ từ các mặt, tính ở cỡ ≤ [MAX_SIDE] rồi cộng phần thay đổi về ảnh lớn. Trả (ảnh,
     * ghi chú; rỗng nếu không làm gì).
     */
    fun applyToImage(img: Mat, faces: List<Array<DoubleArray>>, lk: Look, amount: Double): Pair<Mat, String> {
        if (faces.isEmpty()) return img to "Tông mẫu: không thấy khuôn mặt, giữ tông ảnh"
        var note = ""
        val out = Planes.viaDelta(img, MAX_SIDE) { work ->
            val k = work.cols().toDouble() / img.cols()
            val lms = faces.map { lm -> Array(5) { j -> doubleArrayOf(lm[j][0] * k, lm[j][1] * k) } }
            val mk = masks(work, lms) ?: return@viaDelta work
            val (o, info) = apply(work, mk, lk, amount)
            val d0 = info["da_truoc"]; val d1 = info["da_sau"]
            if (d0 != null && d1 != null) {
                note = "Tông mẫu ${lk.name}: da L ${Math.round(d0[0])}→${Math.round(d1[0])}, đỏ ${Math.round(d0[1])}→" +
                    "${Math.round(d1[1])}, vàng ${Math.round(d0[2])}→${Math.round(d1[2])}" + if ("nen" in info) ", làm phẳng nền" else ""
            }
            o
        }
        return out to note
    }

}
