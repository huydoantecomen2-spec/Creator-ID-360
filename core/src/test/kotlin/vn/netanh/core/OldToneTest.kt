package vn.netanh.core

import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/** Đen trắng, sepia, chỉnh tông (OldTone.kt) so với restore_tab.py bản PC 0.35.0 trên cùng ảnh. */
class OldToneTest {
    companion object { @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally() }

    private fun check(name: String, out: org.opencv.core.Mat, expected: String) {
        val p = CoreTest.psnr(out, CoreTest.res(expected))
        println("$name: PSNR so với PC $p dB")
        assertTrue("$name $p", p > 45)
    }

    @Test fun matchesPython() {
        val img = CoreTest.res("skin_in.png")
        check("đen trắng", OldTone.monoTone(img, "bw", 0.8), "oldtone_bw.png")
        check("sepia", OldTone.monoTone(img, "sepia", 1.0), "oldtone_sepia.png")
        check("tông", OldTone.toneAdjust(img, 0.7), "oldtone_tone.png")
    }

    @Test fun zeroKeepsImage() {
        val img = CoreTest.res("skin_in.png")
        assertTrue(OldTone.apply(img, "keep", 1.0, 0.0) === img)
        assertTrue(OldTone.apply(img, "bw", 0.0, 0.0) === img)
    }

    @Test fun bwRemovesColour() {
        val img = CoreTest.res("skin_in.png")
        val out = OldTone.monoTone(img, "bw", 1.0)
        assertTrue(Restore.monoSpread(out) < Restore.MONO_SURE)
    }
}
