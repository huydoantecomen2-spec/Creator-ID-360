package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Xử lý cổ điển, cổng 1:1 từ bản PC (net_anh/classic.py, bản 0.2).
 * Ảnh vào/ra luôn là Mat BGR 8UC3. Hàm không đổi ảnh vào; ảnh ra là Mat mới (hoặc chính ảnh vào khi bỏ qua bước).
 */
object Classic {

    private fun lab(img: Mat): Mat = Mat().also { Imgproc.cvtColor(img, it, Imgproc.COLOR_BGR2Lab) }

    private fun fromLab(lab: Mat): Mat = Mat().also { Imgproc.cvtColor(lab, it, Imgproc.COLOR_Lab2BGR) }

    /** Thay kênh L của ảnh bằng kết quả [f], giữ nguyên a, b nên không lệch màu. */
    private inline fun mapL(img: Mat, f: (Mat) -> Mat): Mat {
        val lab = lab(img)
        val ch = ArrayList<Mat>(3)
        Core.split(lab, ch)
        val newL = f(ch[0])
        ch[0].release()
        ch[0] = newL
        Core.merge(ch, lab)
        ch.forEach { it.release() }
        return fromLab(lab).also { lab.release() }
    }

    /** CLAHE trên kênh L. clip ≤ 0 thì bỏ qua. */
    fun claheL(img: Mat, clip: Double, tile: Int = 8): Mat {
        if (clip <= 0) return img
        val clahe = Imgproc.createCLAHE(clip, Size(tile.toDouble(), tile.toDouble()))
        return mapL(img) { l -> Mat().also { clahe.apply(l, it) } }
    }

    /**
     * Chặn quầng sáng/tối sau khi làm nét: mỗi điểm không được sáng hơn điểm sáng nhất, tối hơn điểm tối nhất quanh nó
     * (cửa sổ [radius]) trên ảnh trước khi làm nét, cộng thêm [slack] mức xám. Hết viền trắng quanh tóc, râu lún phún
     * không thành chấm đen, mà cạnh vẫn dốc hơn (đo trên ảnh mẫu điện thoại 0.7.2).
     */
    fun limitOvershoot(sharp: Mat, ref: Mat, radius: Int = 1, slack: Double = 2.0): Mat {
        if (sharp === ref) return sharp
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(2.0 * radius + 1, 2.0 * radius + 1))
        val hi = Mat(); val lo = Mat()
        Imgproc.dilate(ref, hi, k); Imgproc.erode(ref, lo, k)
        if (slack > 0) { Core.add(hi, Scalar.all(slack), hi); Core.subtract(lo, Scalar.all(slack), lo) }
        val out = Mat()
        Core.min(sharp, hi, out); Core.max(out, lo, out)
        hi.release(); lo.release(); k.release()
        return out
    }

    /** Unsharp mask có ngưỡng: chỉ làm nét vùng có cạnh, tránh halo và tăng hạt ở vùng phẳng. */
    fun unsharp(img: Mat, amount: Double = 0.9, sigma: Double = 1.2, threshold: Double = 3.0): Mat {
        if (amount <= 0) return img
        val blur = Mat()
        Imgproc.GaussianBlur(img, blur, Size(0.0, 0.0), sigma)
        val mask = Mat()
        Core.absdiff(img, blur, mask)
        Imgproc.cvtColor(mask, mask, Imgproc.COLOR_BGR2GRAY)
        Imgproc.threshold(mask, mask, threshold, 255.0, Imgproc.THRESH_BINARY)
        Imgproc.GaussianBlur(mask, mask, Size(0.0, 0.0), 2.0)
        val m = Mat()
        mask.convertTo(m, CvType.CV_32F, 1.0 / 255.0)
        mask.release()
        val m3 = Mat()
        Core.merge(listOf(m, m, m), m3)
        m.release()

        val sharp = Mat()
        Core.addWeighted(img, 1 + amount, blur, -amount, 0.0, sharp) // bão hoà 0..255 như cv2 trên uint8
        blur.release()
        val base = Mat()
        img.convertTo(base, CvType.CV_32F)
        sharp.convertTo(sharp, CvType.CV_32F)
        Core.subtract(sharp, base, sharp)
        Core.multiply(sharp, m3, sharp)
        Core.add(base, sharp, base)
        sharp.release(); m3.release()
        val out = Mat()
        base.convertTo(out, CvType.CV_8U)
        base.release()
        return out
    }

    /** Độ lệch chuẩn nhiễu Gauss, phương pháp Immerkær (1996), trên ảnh xám. */
    fun estimateNoise(img: Mat): Double {
        val w = img.cols()
        val h = img.rows()
        if (w < 3 || h < 3) return 0.0
        val g = Mat()
        Imgproc.cvtColor(img, g, Imgproc.COLOR_BGR2GRAY)
        g.convertTo(g, CvType.CV_64F)
        val k = Mat(3, 3, CvType.CV_64F)
        k.put(0, 0, 1.0, -2.0, 1.0, -2.0, 4.0, -2.0, 1.0, -2.0, 1.0)
        val conv = Mat()
        Imgproc.filter2D(g, conv, -1, k)
        g.release(); k.release()
        val inner = conv.submat(1, h - 1, 1, w - 1)
        val a = Mat()
        Core.absdiff(inner, Scalar(0.0), a)
        val sum = Core.sumElems(a).`val`[0]
        a.release(); inner.release(); conv.release()
        return sqrt(PI / 2) * sum / (6.0 * (w - 2) * (h - 2))
    }

    /**
     * Ước lượng độ mờ như bản PC (classic.blur_factor): thu nhỏ d lần rồi phóng lại bicubic; ảnh mờ gần như không mất gì.
     * d lớn nhất còn sai số < [thresh] mức xám → trả 0,9·d làm tròn 0,5 trong [1,5; 4], hoặc 1 khi ảnh nét.
     */
    fun blurFactor(img: Mat, thresh: Double = 1.2, scale: Double = 0.9, crop: Int = 1024): Double {
        val w = img.cols(); val h = img.rows()
        val x0 = max(0, (w - crop) / 2); val y0 = max(0, (h - crop) / 2)
        val roi = img.submat(y0, min(h, y0 + crop), x0, min(w, x0 + crop))
        val g8 = Mat()
        Imgproc.cvtColor(roi, g8, Imgproc.COLOR_BGR2GRAY)
        roi.release()
        if (min(g8.cols(), g8.rows()) < 32) { g8.release(); return 1.0 }
        Photo.fastNlMeansDenoising(g8, g8, 6f, 7, 21)
        val g = Mat(); g8.convertTo(g, CvType.CV_32F); g8.release()
        val gw = g.cols(); val gh = g.rows()
        var found = 1.0
        val small = Mat(); val back = Mat()
        for (d in doubleArrayOf(1.5, 2.0, 2.5, 3.0, 4.0)) {
            Imgproc.resize(g, small, Size(max(1, (gw / d).roundToInt()).toDouble(), max(1, (gh / d).roundToInt()).toDouble()),
                0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.resize(small, back, Size(gw.toDouble(), gh.toDouble()), 0.0, 0.0, Imgproc.INTER_CUBIC)
            Core.subtract(g, back, back)
            val rms = sqrt(Core.norm(back, Core.NORM_L2).let { it * it } / (gw.toDouble() * gh))
            if (rms < thresh) found = d
        }
        g.release(); small.release(); back.release()
        return if (found == 1.0) 1.0 else (Math.round(found * scale * 2) / 2.0).coerceIn(1.5, 4.0)
    }

    /** Non-Local Means giữ cạnh. h ≤ 0.5 thì bỏ qua. */
    fun denoise(img: Mat, h: Double): Mat {
        if (h <= 0.5) return img
        return Mat().also { Photo.fastNlMeansDenoisingColored(img, it, h.toFloat(), h.toFloat(), 7, 21) }
    }

    /** Độ mạnh NLM theo mức nhiễu ước lượng: h = clamp(0.9·σ, 2, 12). */
    fun autoDenoiseH(img: Mat): Double = (0.9 * estimateNoise(img)).coerceIn(2.0, 12.0)

    /** value −1..1: chỉnh gamma kênh L (dương = sáng hơn), không làm cháy vùng sáng. */
    fun brightness(img: Mat, value: Double): Mat {
        if (abs(value) < 1e-3) return img
        val gamma = (1.0 - 0.6 * value).coerceIn(0.4, 1.8)
        val lut = Mat(1, 256, CvType.CV_8U)
        lut.put(0, 0, ByteArray(256) { i -> ((i / 255.0).pow(gamma) * 255.0).toInt().coerceIn(0, 255).toByte() })
        return mapL(img) { l -> Mat().also { Core.LUT(l, lut, it); lut.release() } }
    }

    /**
     * Multi-Scale Retinex trên kênh L: R = log L − mean_i log(G_σi * L), kéo giãn theo phân vị 1–99 %,
     * rồi trộn với L gốc theo [amount]. Ánh sáng tính ở ảnh thu nhỏ (cạnh dài 512) và phóng lên một lần
     * (khác bản PC chút ít: log trước rồi mới phóng, đỡ 2 ảnh float cỡ gốc trên điện thoại).
     */
    fun retinexL(img: Mat, sigmas: DoubleArray = doubleArrayOf(15.0, 80.0, 250.0), amount: Double = 0.7): Mat =
        mapL(img) { l8 ->
            val w = l8.cols()
            val h = l8.rows()
            val l = Mat()
            l8.convertTo(l, CvType.CV_32F, 1.0, 1.0)
            val k = min(1.0, 512.0 / max(w, h))
            val small = Mat()
            Imgproc.resize(l, small, Size(max(1, (w * k).roundToInt()).toDouble(), max(1, (h * k).roundToInt()).toDouble()),
                0.0, 0.0, Imgproc.INTER_AREA)
            val logIllum = Mat.zeros(small.size(), CvType.CV_32F)
            val tmp = Mat()
            for (s in sigmas) {
                Imgproc.GaussianBlur(small, tmp, Size(0.0, 0.0), max(s * k, 1.0))
                Core.log(tmp, tmp)
                Core.add(logIllum, tmp, logIllum)
            }
            Core.multiply(logIllum, Scalar(1.0 / sigmas.size), logIllum)
            small.release()
            Imgproc.resize(logIllum, tmp, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
            logIllum.release()
            val r = Mat()
            Core.log(l, r)
            Core.subtract(r, tmp, r)
            tmp.release()

            val (lo, hi) = percentiles(r, 0.01, 0.99)
            val scale = 255.0 / max(hi - lo, 1e-6)
            r.convertTo(r, -1, scale, -lo * scale)
            Core.min(r, Scalar(255.0), r)
            Core.max(r, Scalar(0.0), r)
            val out = Mat()
            Core.addWeighted(l, 1 - amount, r, amount, -(1 - amount), out) // (1−a)(L+1−1) + a·R
            l.release(); r.release()
            out.convertTo(out, CvType.CV_8U)
            out
        }

    /** Phân vị của Mat float 1 kênh, lấy mẫu đều tối đa ~250 nghìn điểm. */
    internal fun percentiles(m: Mat, pLo: Double, pHi: Double): Pair<Double, Double> {
        val total = m.total().toInt()
        val step = max(1, total / 250_000)
        val cont = if (m.isContinuous) m else m.clone()
        val all = FloatArray(total)
        cont.get(0, 0, all)
        if (cont !== m) cont.release()
        val sample = FloatArray((total + step - 1) / step) { all[it * step] }
        sample.sort()
        fun at(p: Double): Double {
            val pos = p * (sample.size - 1)
            val i = pos.toInt()
            val f = pos - i
            return if (i + 1 < sample.size) sample[i] * (1 - f) + sample[i + 1] * f else sample[i].toDouble()
        }
        return at(pLo) to at(pHi)
    }

    fun resize(img: Mat, scale: Double, interpolation: Int = Imgproc.INTER_LANCZOS4): Mat {
        if (abs(scale - 1.0) < 1e-6) return img
        val size = Size((img.cols() * scale).roundToInt().toDouble(), (img.rows() * scale).roundToInt().toDouble())
        return Mat().also { Imgproc.resize(img, it, size, 0.0, 0.0, interpolation) }
    }

    /**
     * Quick Enhance bản 0.2: khử nhiễu (ở kích thước gốc) → Retinex / độ sáng → phóng Lanczos → CLAHE → unsharp.
     * [check] được gọi giữa các bước để huỷ giữa chừng.
     */
    fun quickEnhance(
        img: Mat,
        upscale: Double = 2.0,
        denoiseH: Double? = null,
        claheClip: Double = 0.0,
        sharpen: Double = 0.9,
        bright: Double = 0.0,
        lowLight: Boolean = false,
        check: () -> Unit = {},
        say: (String) -> Unit = {},
        /** Chặn quầng ([limitOvershoot]); tắt khi so khớp ảnh với bản PC. */
        haloLimit: Boolean = false,
    ): Mat {
        fun step(next: Mat, prev: Mat): Mat {
            if (next !== prev && prev !== img) prev.release()
            check()
            return next
        }
        val noise = estimateNoise(img)
        say("Đang khử nhiễu…")
        var x = step(denoise(img, denoiseH ?: autoDenoiseH(img)), img)
        if (lowLight) { say("Đang làm sáng ảnh tối…"); x = step(retinexL(x), x) }
        x = step(brightness(x, bright), x)
        say("Đang phóng to và làm nét…")
        x = step(resize(x, upscale), x)
        x = step(claheL(x, claheClip), x)
        val amount = sharpen * (1.0 - noise / 20.0).coerceIn(0.5, 1.0)
        if (haloLimit) {
            // ảnh điện thoại đã được máy làm nét sẵn: bán kính nhỏ, bỏ qua hạt nhỏ (râu, lỗ chân lông), chặn quầng
            val sharp = unsharp(x, amount, 0.6 * max(upscale, 1.0), 3.0 + noise)
            val lim = limitOvershoot(sharp, x, radius = ceil(max(upscale, 1.0)).toInt())
            if (sharp !== x) sharp.release()
            x = step(lim, x)
        } else {
            x = step(unsharp(x, amount, 0.8 * max(upscale, 1.0), 3.0), x)
        }
        return if (x === img) img.clone() else x
    }

    /** Trộn kết quả với ảnh gốc phóng Lanczos theo cường độ chung 0..1. */
    fun blendStrength(src: Mat, out: Mat, strength: Double): Mat {
        val s = strength.coerceIn(0.0, 1.0)
        if (s >= 0.999) return out
        val base = Mat()
        Imgproc.resize(src, base, out.size(), 0.0, 0.0, Imgproc.INTER_LANCZOS4)
        val res = Mat()
        Core.addWeighted(out, s, base, 1 - s, 0.0, res)
        base.release()
        return res
    }
}
