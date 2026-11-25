package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Thang mức nét 1–6 dùng chung hai chế độ giao diện (0.9). */
class LevelsTest {
    private fun an(blurD: Double, faceW: Double? = 300.0, checked: Boolean = true, blur: Double = 400.0) = Analysis(
        width = 1000, height = 1250, blur = blur, noise = 2.0, brightness = 120.0, contrast = 50.0, saturation = 60.0,
        blurD = blurD, faces = listOfNotNull(faceW?.let { Face(doubleArrayOf(0.0, 0.0, it, it), emptyArray()) }),
        facesChecked = checked)

    @Test fun levelsMapModes() {
        val s = Settings(mode = Mode.PORTRAIT)
        assertEquals(Mode.QUICK, Levels.apply(s, 1).mode)
        assertEquals(Mode.UPSCALE, Levels.apply(s, 2).mode)
        assertEquals(Mode.PORTRAIT, Levels.apply(s, 4).mode)
        // đổi mức qua lại không làm mất ý định của loại ảnh
        val q = Levels.apply(s, 1)
        assertEquals(Mode.PORTRAIT, Levels.apply(q, 3, intended = Mode.PORTRAIT).mode)
        assertEquals(Mode.UPSCALE, Levels.apply(Settings(mode = Mode.UPSCALE), 5).mode)
        assertEquals(Mode.OLD, Levels.apply(Settings(mode = Mode.OLD), 5).mode)
        // AI tăng dần theo mức, mức 6 trên máy = mức 5
        assertTrue(Levels.apply(s, 3).faceAi < Levels.apply(s, 5).faceAi)
        assertEquals(Levels.apply(s, 5), Levels.apply(s, 6))
        // máy không chạy được AI: lùi về Cải thiện nhanh
        assertEquals(Mode.QUICK, Levels.apply(s, 4, aiOk = { false }).mode)
        assertEquals(Mode.UPSCALE, Levels.apply(s, 4, aiOk = { it == Mode.UPSCALE }).mode)
    }

    @Test fun autoLevel() {
        assertEquals(1, Levels.auto(an(1.0)))
        assertEquals(3, Levels.auto(an(1.0, faceW = 120.0)))      // mặt nhỏ
        assertEquals(3, Levels.auto(an(1.6, blur = 100.0)))       // có mặt, ảnh hơi mờ
        assertEquals(5, Levels.auto(an(3.2)))
        assertEquals(3, Levels.auto(an(3.2, faceW = null)))       // không có mặt
        assertEquals(2, Levels.auto(an(3.2, checked = false)))    // chưa dò được mặt
    }
}
