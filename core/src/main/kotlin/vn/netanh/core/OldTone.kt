package vn.netanh.core

import org.opencv.core.Mat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Bước màu và tông của tab "Khôi phục ảnh cũ" bản PC 0.35.0 (restore_tab.mono_tone, tone_adjust), cổng sát từng dòng: đưa ảnh về
 * đen trắng hoặc sepia, chỉnh tông nhẹ. Chỉ OpenCV, không model. Mức 0 = không đổi ảnh (trả chính ảnh vào).
 */
object OldTone {
    /** a*, b* của tông sepia (đo từ ảnh mẫu của PC: a* ≈ +3..5, b* ≈ +12..20 ở vùng giữa). */
    private const val SEPIA_A = 4.0f
    private const val SEPIA_B = 16.0f

    /** [mode] "bw" bỏ hết màu; "sepia" nâu đồng nhất tính từ độ sáng (tối nhạt hơn, sáng ấm hơn). [amount] 0..1 pha với ảnh vào. */
    fun monoTone(img: Mat, mode: String, amount: Double): Mat {
        val am = amount.coerceIn(0.0, 1.0).toFloat()
        if ((mode != "bw" && mode != "sepia") || am <= 1e-3f) return img
        val (L, a, b) = Planes.lab(img)
        for (i in 0 until L.n) {
            val ta: Float; val tb: Float
            if (mode == "bw") { ta = 0f; tb = 0f } else {
                val k = (0.35f + L.v[i] / 100f * 0.9f).coerceIn(0.35f, 1.0f)
                ta = SEPIA_A * k; tb = SEPIA_B * k
            }
            a.v[i] = a.v[i] * (1 - am) + ta * am
            b.v[i] = b.v[i] * (1 - am) + tb * am
        }
        return Planes.bgr(L, a, b)
    }

    /** Chỉnh tông: đường cong chữ S nhẹ trên L, vùng rất sáng (cổ áo, khăn trắng) giữ nguyên; không đổi a, b. */
    fun toneAdjust(img: Mat, amount: Double): Mat {
        val am = amount.coerceIn(0.0, 1.0).toFloat()
        if (am <= 1e-3f) return img
        val (L, a, b) = Planes.lab(img)
        for (i in 0 until L.n) {
            val x = (L.v[i] / 100f).coerceIn(0f, 1f)
            var s = x + 0.5f * am * (x - 0.5f) * (1 - abs(2 * x - 1)) * 2 * 0.5f
            val hi = ((x - 0.88f) / 0.12f).coerceIn(0f, 1f)
            s = s * (1 - hi) + x * hi
            L.v[i] = s.coerceIn(0f, 1f) * 100f
        }
        return Planes.bgr(L, a, b)
    }

    /** Cả hai bước theo thứ tự của PC (màu rồi tông). Trả ảnh mới, hoặc chính [img] nếu cả hai bằng 0. */
    fun apply(img: Mat, mode: String, color: Double, tone: Double): Mat {
        val c = monoTone(img, mode, color)
        val t = toneAdjust(c, tone)
        if (c !== img && t !== c) c.release()
        return t
    }
}
