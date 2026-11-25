package vn.netanh.core

import kotlin.math.max
import kotlin.math.min

/**
 * Thang mức nét 1–6 dùng chung cho chế độ Đơn giản và Chuyên sâu (giao diện 0.9, giống thang của bản PC):
 * 1 Nhẹ (không AI), 2 Vừa (AI nhẹ cả ảnh), 3 Rõ, 4 Rất rõ, 5 Tối đa (AI trên mặt tăng dần), 6 Cao nhất (gửi máy tính).
 * Trên điện thoại mức 6 xử lý như mức 5 khi máy tính không dùng được.
 */
object Levels {
    const val MAX_LOCAL = 5
    const val REMOTE = 6
    val NAMES = listOf("Nhẹ", "Vừa", "Rõ", "Rất rõ", "Tối đa", "Cao nhất")
    val HINTS = listOf(
        "Không dùng AI: khử nhiễu, làm nét nhẹ, giữ ảnh tự nhiên. Nhanh nhất.",
        "AI nhẹ khử mờ cả ảnh, mặt giữ phần lớn ảnh gốc. Nhanh.",
        "Làm rõ mặt bằng AI, giữ khoảng một nửa mặt gốc.",
        "Mặt rõ hơn, mắt và môi sắc hơn, làm nét mạnh.",
        "AI nhiều nhất trên mặt, phóng ít nhất 2×. Nét nhất trên máy, mặt có thể hơi khác.",
        "Gửi tới máy tính của bạn: model nặng (RestoreFormer++, DAT-2). Chậm, đẹp nhất.",
    )

    fun name(level: Int): String = NAMES[level.coerceIn(1, REMOTE) - 1]
    fun hint(level: Int): String = HINTS[level.coerceIn(1, REMOTE) - 1]

    private val FACE_AI = doubleArrayOf(0.0, 0.25, 0.5, 0.6, 0.75)
    private val FIDELITY = doubleArrayOf(0.8, 0.75, 0.7, 0.5, 0.3)

    /**
     * Áp mức [level] lên [s]. [intended] là chế độ do loại ảnh / preset chọn (trước khi áp mức), để đổi mức qua lại
     * không làm mất ý định: Phong cảnh (Phóng to AI) không thành Chân dung, Ảnh cũ (scan) và Tự chỉnh giữ nguyên chế độ.
     * [aiOk]: chế độ AI nào chạy được trên máy này; thiếu thì lùi về Cải thiện nhanh.
     */
    fun apply(s: Settings, level: Int, intended: Mode = s.mode, aiOk: (Mode) -> Boolean = { true }): Settings {
        val lv = level.coerceIn(1, REMOTE).let { if (it == REMOTE) MAX_LOCAL else it }
        val mode = when (intended) {
            Mode.OLD, Mode.MANUAL -> intended
            Mode.UPSCALE -> if (lv == 1) Mode.QUICK else Mode.UPSCALE
            Mode.QUICK, Mode.PORTRAIT -> when (lv) { 1 -> Mode.QUICK; 2 -> Mode.UPSCALE; else -> Mode.PORTRAIT }
        }.let { m -> if (m.needsAi && !aiOk(m)) (if (m == Mode.PORTRAIT && aiOk(Mode.UPSCALE)) Mode.UPSCALE else Mode.QUICK) else m }
        var out = s.copy(mode = mode, faceAi = FACE_AI[lv - 1], fidelity = FIDELITY[lv - 1])
        if (lv == MAX_LOCAL) out = out.copy(sharpness = max(out.sharpness, 0.8), color = max(out.color, 0.4))
        return out
    }

    /**
     * Mức tự động theo ảnh, như levels.auto_level bản PC: theo độ mờ (≥1,5 → 2, ≥2 → 3, ≥2,5 → 4, hơn nữa → 5);
     * mặt nhỏ (dưới 192 px) ít nhất mức 3; không có mặt tối đa mức 3; chưa dò được mặt tối đa mức 2.
     */
    fun auto(a: Analysis?): Int {
        if (a == null) return 3
        var lv = when {
            a.blurD >= 3.0 -> 5
            a.blurD >= 2.5 -> 4
            a.blurD >= 2.0 -> 3
            a.blurD >= 1.5 -> 2
            else -> 1
        }
        val good = a.goodFaces
        if (good.isNotEmpty() && good.minOf { it.width } < Thresholds.SMALL_FACE) lv = max(lv, 3)
        if (good.isNotEmpty() && a.blur < Thresholds.BLUR_MILD) lv = max(lv, 3)
        if (!a.facesChecked) lv = min(lv, 2)
        else if (good.isEmpty()) lv = min(lv, 3)
        return lv
    }
}
