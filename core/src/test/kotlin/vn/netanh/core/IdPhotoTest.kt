package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/** Cắt ảnh thẻ và xếp tờ in (IdPhoto.kt) so với net_anh/idphoto.py bản PC 0.35.0, cùng khung mặt và điểm mốc giả lập. */
class IdPhotoTest {
    companion object { @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally() }

    private fun face(w: Int, h: Int) = Face(
        doubleArrayOf(w * 0.30, h * 0.28, w * 0.70, h * 0.70, 0.99),
        arrayOf(doubleArrayOf(w * 0.38, h * 0.40), doubleArrayOf(w * 0.62, h * 0.43), doubleArrayOf(w * 0.50, h * 0.52),
            doubleArrayOf(w * 0.42, h * 0.62), doubleArrayOf(w * 0.58, h * 0.63)))

    @Test fun cropAndSheetMatchPython() {
        val img = CoreTest.res("skin_in.png")
        val size = IdPhoto.SIZES.first { it.key == "3x4" }
        val c = IdPhoto.crop(img, face(img.cols(), img.rows()), size)
        assertEquals(354, c.img.cols()); assertEquals(472, c.img.rows())
        val p = CoreTest.psnr(c.img, CoreTest.res("idphoto_crop.png"))
        println("cắt ảnh thẻ: PSNR $p dB")
        assertTrue("crop $p", p > 45)
        val (sheet, n) = IdPhoto.makeSheet(c.img, "10x15")
        assertEquals(8, n)
        assertEquals(1772, sheet.cols()); assertEquals(1181, sheet.rows())
        val q = CoreTest.psnr(sheet, CoreTest.res("idphoto_sheet.png"))
        println("tờ in: PSNR $q dB")
        assertTrue("sheet $q", q > 45)
    }

    @Test fun eyesLandOnEyeLine() {
        val img = CoreTest.res("skin_in.png")
        val size = IdPhoto.SIZES.first { it.key == "4x6" }
        val f = face(img.cols(), img.rows())
        val c = IdPhoto.crop(img, f, size)
        val ex = (f.landmarks[0][0] + f.landmarks[1][0]) / 2; val ey = (f.landmarks[0][1] + f.landmarks[1][1]) / 2
        val m = c.m
        val x = m[0] * ex + m[1] * ey + m[2]; val y = m[3] * ex + m[4] * ey + m[5]
        assertEquals(size.px.first / 2.0, x, 0.5); assertEquals(size.eye * size.px.second, y, 0.5)
    }
}
