package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max

/**
 * Mảng số thực một kênh h×w (FloatArray) và vài phép giống numpy + cv2 của bản PC, để cổng các bước tính theo từng điểm
 * ảnh (khử bóng, tông mẫu, màu cảnh) sát từng dòng với mã Python. Làm mờ dùng GaussianBlur của OpenCV (cùng nhân, cùng
 * viền REFLECT_101 như cv2).
 */
class Plane(val w: Int, val h: Int, val v: FloatArray = FloatArray(w * h)) {
    val n: Int get() = v.size

    fun toMat(): Mat = Mat(h, w, CvType.CV_32F).also { it.put(0, 0, v) }

    fun copy() = Plane(w, h, v.copyOf())

    inline fun map(f: (Float) -> Float): Plane = Plane(w, h, FloatArray(n) { f(v[it]) })

    fun blur(sigma: Double): Plane {
        val m = toMat()
        Imgproc.GaussianBlur(m, m, Size(0.0, 0.0), sigma)
        return of(m).also { m.release() }
    }

    fun sum(): Double { var s = 0.0; for (x in v) s += x; return s }
    fun max(): Float { var m = Float.NEGATIVE_INFINITY; for (x in v) if (x > m) m = x; return m }

    companion object {
        fun of(m: Mat): Plane {
            val f = if (m.type() == CvType.CV_32F) m else Mat().also { m.convertTo(it, CvType.CV_32F) }
            val p = Plane(f.cols(), f.rows())
            if (f.isContinuous) f.get(0, 0, p.v) else { val c = f.clone(); c.get(0, 0, p.v); c.release() }
            if (f !== m) f.release()
            return p
        }
    }
}

internal object Planes {
    /** Ảnh BGR 8 bit → L (0..100), a, b của OpenCV trên số thực 0..1, như cv2.cvtColor(img/255, BGR2LAB). */
    fun lab(img: Mat): Array<Plane> {
        val f = Mat(); img.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val l = Mat(); Imgproc.cvtColor(f, l, Imgproc.COLOR_BGR2Lab); f.release()
        val ch = ArrayList<Mat>(3); Core.split(l, ch); l.release()
        return Array(3) { Plane.of(ch[it]).also { _ -> ch[it].release() } }
    }

    /** L, a, b → BGR 8 bit (kẹp 0..1, ×255, +0,5 rồi cắt, như mã PC). */
    fun bgr(L: Plane, a: Plane, b: Plane): Mat {
        val f = bgrF(L, a, b)
        return toU8(f).also { f.release() }
    }

    /** L, a, b → BGR số thực 0..1 (chưa kẹp), CV_32FC3. */
    fun bgrF(L: Plane, a: Plane, b: Plane): Mat {
        val ms = listOf(L.toMat(), a.toMat(), b.toMat())
        val lab = Mat(); Core.merge(ms, lab); ms.forEach { it.release() }
        val f = Mat(); Imgproc.cvtColor(lab, f, Imgproc.COLOR_Lab2BGR); lab.release()
        return f
    }

    /** Ảnh BGR số thực (CV_32FC3, 0..1) → BGR 8 bit như (clip(x,0,1)·255 + 0,5).astype(uint8). */
    fun toU8(f: Mat): Mat {
        val n = f.rows() * f.cols() * 3
        val v = FloatArray(n); f.get(0, 0, v)
        val b = ByteArray(n) { (v[it].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte() }
        return Mat(f.rows(), f.cols(), CvType.CV_8UC3).also { it.put(0, 0, b) }
    }

    /** Ảnh BGR số thực 0..1 → ba kênh. */
    fun split3(f: Mat): Array<Plane> {
        val ch = ArrayList<Mat>(3); Core.split(f, ch)
        return Array(3) { Plane.of(ch[it]).also { _ -> ch[it].release() } }
    }

    fun merge3(c: Array<Plane>): Mat {
        val ms = c.map { it.toMat() }
        val out = Mat(); Core.merge(ms, out); ms.forEach { it.release() }
        return out
    }

    /** Làm mờ có trọng số: Gauss(x·w) / max(Gauss(w), 1e-4). */
    fun nblur(x: Plane, w: Plane, sigma: Double): Plane {
        val xw = Plane(x.w, x.h, FloatArray(x.n) { x.v[it] * w.v[it] }).blur(sigma)
        val d = w.blur(sigma)
        for (i in 0 until x.n) xw.v[i] = xw.v[i] / max(d.v[i], 1e-4f)
        return xw
    }

    /** Phân vị kiểu np.percentile (nội suy tuyến tính) trên các phần tử được chọn. */
    fun percentile(values: FloatArray, q: Double): Double {
        if (values.isEmpty()) return Double.NaN
        val s = values.copyOf(); s.sort()
        val pos = q / 100.0 * (s.size - 1)
        val lo = pos.toInt(); val hi = kotlin.math.min(lo + 1, s.size - 1)
        return s[lo] + (pos - lo) * (s[hi] - s[lo])
    }

    fun select(x: Plane, m: Plane, thr: Float = 0.5f): FloatArray {
        var c = 0
        for (i in 0 until x.n) if (m.v[i] > thr) c++
        val out = FloatArray(c); var j = 0
        for (i in 0 until x.n) if (m.v[i] > thr) out[j++] = x.v[i]
        return out
    }

    /**
     * Chạy [f] trên ảnh thu nhỏ khi cạnh dài quá [maxSide], rồi cộng phần thay đổi (phóng lại) vào ảnh đủ cỡ: các bước
     * đổi màu theo vùng thay đổi chậm theo không gian, nên chạy ở cỡ nhỏ giữ được chi tiết thật của ảnh lớn mà tốn ít bộ
     * nhớ (điện thoại). Trả ảnh mới hoặc chính [img] nếu [f] không đổi gì.
     */
    fun viaDelta(img: Mat, maxSide: Int, f: (Mat) -> Mat): Mat {
        val side = max(img.cols(), img.rows())
        if (side <= maxSide) return f(img)
        val k = maxSide.toDouble() / side
        val small = Mat(); Imgproc.resize(img, small, Size(0.0, 0.0), k, k, Imgproc.INTER_AREA)
        val done = f(small)
        if (done === small) { small.release(); return img }
        val d = Mat(); val a = Mat(); val b = Mat()
        done.convertTo(a, CvType.CV_32FC3); small.convertTo(b, CvType.CV_32FC3)
        Core.subtract(a, b, d); a.release(); b.release(); done.release(); small.release()
        val big = Mat(); Imgproc.resize(d, big, img.size(), 0.0, 0.0, Imgproc.INTER_LINEAR); d.release()
        val o = Mat(); img.convertTo(o, CvType.CV_32FC3); Core.add(o, big, o); big.release()
        val out = Mat(); o.convertTo(out, CvType.CV_8UC3); o.release()
        return out
    }
}
