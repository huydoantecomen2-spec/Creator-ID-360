package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

class ColorTest {
    companion object {
        @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally()
    }

    @Test fun offIsIdentity() {
        val m = CoreTest.res("faces.png")
        assertSame(m, Color.enhance(m, 0.0, 0.0))
    }

    @Test fun matchesPython() {
        val m = CoreTest.res("faces.png")
        val p1 = CoreTest.psnr(Color.enhance(m, 0.6, 0.5), CoreTest.res("expected_color.png"))
        val p2 = CoreTest.psnr(Color.enhance(m, 1.0, 0.0), CoreTest.res("expected_color_only.png"))
        println("Màu+bóng khớp Python: $p1 dB, chỉ màu: $p2 dB")
        assertTrue("màu+bóng $p1 dB", p1 > 38)
        assertTrue("chỉ màu $p2 dB", p2 > 38)
    }

    @Test fun skinMaskAndVibrance() {
        val skin = Mat(40, 40, CvType.CV_8UC3, Scalar(120.0, 150.0, 200.0))
        assertTrue(Core.mean(Color.skinMask(skin)).`val`[0] > 0.9)
        val hsv = Mat(40, 40, CvType.CV_8UC3, Scalar(100.0, 110.0, 150.0))
        val dull = Mat(); Imgproc.cvtColor(hsv, dull, Imgproc.COLOR_HSV2BGR)
        fun sat(x: Mat): Double { val h = Mat(); Imgproc.cvtColor(x, h, Imgproc.COLOR_BGR2HSV); return Core.mean(h).`val`[1] }
        assertTrue(sat(Color.enhance(dull, 1.0, 0.0)) > sat(dull) + 5)
    }

    @Test fun maxPresetAndDefaults() {
        val s = Preset.MAX.applyTo(Settings())
        assertEquals(Mode.PORTRAIT, s.mode)
        assertTrue(s.color > 0 && s.gloss > 0 && s.upscale == 0) // tự động: ít nhất 2×, ảnh nhỏ 4×
        assertEquals(0.25, Settings().faceAi, 1e-9)
        assertEquals(0.7, Settings().fidelity, 1e-9)
        val (out, _) = Enhancer().process(CoreTest.res("faces.png"), s)
        assertEquals(282 * 4, out.rows()) // faces.png 480 px: ảnh nhỏ nên phóng 4×
    }
}
