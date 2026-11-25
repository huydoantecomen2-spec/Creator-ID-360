package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import java.io.File

class CoreTest {
    companion object {
        @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally()

        fun res(name: String): Mat {
            val f = File(CoreTest::class.java.getResource("/parity/$name")!!.toURI())
            return Imgcodecs.imread(f.path)
        }

        fun psnr(a: Mat, b: Mat): Double = Core.PSNR(a, b)

        fun mean(m: Mat): Double = Core.mean(m).`val`.take(3).average()

        fun noisy(w: Int, h: Int, sigma: Double, base: Double = 128.0, gray: Boolean = false): Mat {
            val m = Mat(h, w, CvType.CV_8UC3, Scalar(base, base, base))
            val n = Mat(h, w, if (gray) CvType.CV_32F else CvType.CV_32FC3)
            Core.randn(n, 0.0, sigma)
            if (gray) Core.merge(listOf(n, n, n), n)
            val f = Mat(); m.convertTo(f, CvType.CV_32FC3); Core.add(f, n, f); f.convertTo(m, CvType.CV_8UC3)
            return m
        }
    }

    // --- Khớp với bản PC: cùng ảnh vào, cùng thông số → gần như cùng ảnh ra ---

    @Test fun noiseEstimateMatchesPython() {
        assertEquals(4.0359, Classic.estimateNoise(res("input.png")), 0.01)
        assertEquals(1.2573, Classic.estimateNoise(res("input_dark.png")), 0.01)
    }

    @Test fun quickMatchesPython() {
        val out = Classic.quickEnhance(res("input.png"), upscale = 2.0)
        val p = psnr(out, res("expected_quick.png"))
        println("PSNR so với bản PC (quick): %.1f dB".format(p))
        assertTrue("PSNR $p", p > 40)
    }

    @Test fun contrastMatchesPython() {
        val out = Classic.quickEnhance(res("input.png"), 2.0, denoiseH = 6.0, claheClip = 2.0, sharpen = 1.2)
        val p = psnr(out, res("expected_contrast.png"))
        println("PSNR so với bản PC (contrast): %.1f dB".format(p))
        assertTrue("PSNR $p", p > 40)
    }

    @Test fun lowLightMatchesPython() {
        val out = Classic.quickEnhance(res("input_dark.png"), 1.0, lowLight = true, bright = 0.2, sharpen = 0.6)
        val p = psnr(out, res("expected_lowlight.png"))
        println("PSNR so với bản PC (low light): %.1f dB".format(p))
        assertTrue("PSNR $p", p > 32) // Retinex tính log ở ảnh nhỏ nên lệch chút ít
    }

    // --- Tính chất thuật toán ---

    @Test fun quickShapes() {
        val img = noisy(100, 60, 5.0)
        val out = Classic.quickEnhance(img, 2.0)
        assertEquals(200, out.cols()); assertEquals(120, out.rows()); assertEquals(CvType.CV_8UC3, out.type())
        val same = Classic.quickEnhance(img, 1.0)
        assertEquals(100, same.cols())
    }

    @Test fun noiseIsMonotonicAndDenoiseReduces() {
        val a = Classic.estimateNoise(noisy(200, 200, 3.0))
        val b = Classic.estimateNoise(noisy(200, 200, 10.0))
        assertTrue(b > a * 2)
        val img = noisy(200, 200, 10.0)
        assertTrue(Classic.estimateNoise(Classic.denoise(img, Classic.autoDenoiseH(img))) < Classic.estimateNoise(img) / 2)
    }

    @Test fun brightnessAndRetinexBrighten() {
        val dark = noisy(160, 120, 2.0, base = 40.0)
        assertTrue(mean(Classic.brightness(dark, 0.5)) > mean(dark) + 10)
        assertTrue(mean(Classic.brightness(dark, -0.5)) < mean(dark))
        assertTrue(mean(Classic.retinexL(dark)) > mean(dark) + 20)
    }

    @Test fun strengthZeroIsLanczos() {
        val img = noisy(80, 80, 8.0)
        val (out, _) = Enhancer().process(img, Settings(strength = 0.0, upscale = 2, tone = 0.0)) // tông tươi sáng không theo Cường độ
        val lanczos = Classic.resize(img, 2.0)
        assertTrue(psnr(out, lanczos) > 45)
    }

    @Test fun autoUpscaleBySize() {
        assertEquals(listOf(4, 4, 2, 2), listOf(autoUpscale(300, 200), autoUpscale(999, 600), autoUpscale(1000, 800), autoUpscale(4000, 3000)))
        assertEquals(0, Settings().upscale)
        val small = noisy(200, 150, 4.0) // rộng 200, cao 150
        val (out, rep) = Enhancer().process(small, Settings(phone = "off"))
        assertEquals(800, out.cols()); assertEquals(600, out.rows())
        assertTrue(rep.notes.toString(), rep.notes.any { it.startsWith("Ảnh nhỏ") })
        val (out2, rep2) = Enhancer().process(small, Settings(phone = "off", upscale = 2)) // chọn tay thì giữ nguyên
        assertEquals(400, out2.cols())
        assertTrue(rep2.notes.none { it.startsWith("Ảnh nhỏ") })
        assertTrue(analyze(small).warnings.any { "Ảnh rất nhỏ" in it })
        assertTrue(analyze(noisy(560, 420, 4.0)).warnings.none { "Ảnh rất nhỏ" in it })
    }

    @Test fun outputSideIsCapped() {
        val img = Mat(1500, 3000, CvType.CV_8UC3, Scalar(120.0, 120.0, 120.0))
        val (out, rep) = Enhancer(maxOutputSide = 4096).process(img, Settings(upscale = 2, denoise = 0.0))
        assertTrue(out.cols() <= 4096)
        assertTrue(rep.notes.any { "Giảm hệ số phóng" in it })
    }

    @Test fun aiModeFallsBackToQuick() {
        val (_, rep) = Enhancer().process(noisy(60, 60, 4.0), Settings(mode = Mode.PORTRAIT))
        assertEquals(Mode.QUICK, rep.modeUsed)
        assertTrue(rep.notes.any { "bản sau" in it })
    }

    @Test(expected = CancelledException::class) fun cancelStops() {
        val t = CancelToken().apply { cancel() }
        Enhancer().process(noisy(60, 60, 4.0), Settings(), t)
    }

    @Test fun sourceIsNotModified() {
        val img = noisy(64, 64, 6.0)
        val copy = img.clone()
        Enhancer().process(img, Settings(mode = Mode.OLD, contrast = 0.5, lowLight = true, brightness = 0.3))
        assertTrue(Core.norm(img, copy) == 0.0)
    }

    // --- Phân tích và router ---

    @Test fun checkFaceRules() {
        val lm = arrayOf(doubleArrayOf(30.0, 40.0), doubleArrayOf(70.0, 40.0), doubleArrayOf(50.0, 60.0),
            doubleArrayOf(35.0, 80.0), doubleArrayOf(65.0, 80.0))
        assertTrue(checkFace(doubleArrayOf(0.0, 0.0, 100.0, 100.0), lm).first)
        assertFalse(checkFace(doubleArrayOf(0.0, 0.0, 15.0, 15.0), lm).first)
        val turned = lm.copyOf().also { it[2] = doubleArrayOf(75.0, 60.0) }
        assertFalse(checkFace(doubleArrayOf(0.0, 0.0, 100.0, 100.0), turned).first)
    }

    @Test fun routerDarkUsesExposure() {
        // ảnh tối: sửa phơi sáng (nhân sáng giữ màu) thay cho Retinex, như bản PC
        val a = analyze(noisy(300, 200, 2.0, base = 35.0))
        assertTrue(a.dark)
        assertEquals("tối", a.expo)
        val r = recommend(a)
        assertFalse(r.settings.lowLight)
        assertTrue(r.reasons.toString(), r.reasons.any { "thiếu sáng" in it })
    }

    @Test fun routerGrayNoisyToOldPhoto() {
        val a = analyze(noisy(300, 200, 14.0, base = 130.0, gray = true))
        assertTrue(a.saturation < Thresholds.GRAY_SAT)
        assertEquals(Preset.OLD_PHOTO, recommend(a).preset)
        assertEquals(Mode.OLD, recommend(a).settings.mode)
    }

    @Test fun routerNeverPicksAiOffline() {
        val face = Face(doubleArrayOf(0.0, 0.0, 120.0, 120.0), arrayOf(doubleArrayOf(40.0, 50.0), doubleArrayOf(80.0, 50.0),
            doubleArrayOf(60.0, 70.0), doubleArrayOf(45.0, 95.0), doubleArrayOf(75.0, 95.0)))
        val a = analyze(res("input.png"), faces = listOf(face))
        val r = recommend(a, aiModes = emptySet())
        assertEquals(AUTO_PORTRAIT_PRESET, r.preset)
        assertFalse(r.settings.mode.needsAi)
        assertEquals(Mode.PORTRAIT, recommend(a, aiModes = setOf(Mode.PORTRAIT, Mode.UPSCALE)).settings.mode)
    }

    @Test fun analysisMatchesPython() {
        val a = analyze(res("input.png"))
        val py = File(CoreTest::class.java.getResource("/parity/meta.json")!!.toURI()).readText()
        println("Kotlin: ${a.summary()} blur=%.1f L=%.1f std=%.1f sat=%.1f".format(a.blur, a.brightness, a.contrast, a.saturation))
        println("Python: $py")
        Regex("\"blur\": ([0-9.]+)").find(py)?.let { assertEquals(it.groupValues[1].toDouble(), a.blur, a.blur * 0.02) }
        Regex("\"bright\": ([0-9.]+)").find(py)?.let { assertEquals(it.groupValues[1].toDouble(), a.brightness, 0.5) }
        Regex("\"sat\": ([0-9.]+)").find(py)?.let { assertEquals(it.groupValues[1].toDouble(), a.saturation, 0.5) }
    }

    @Test fun presetsApply() {
        assertEquals(Mode.OLD, Preset.OLD_PHOTO.applyTo(Settings()).mode)
        assertTrue(Preset.LOW_LIGHT.applyTo(Settings()).lowLight)
        assertEquals(Settings(), Preset.CUSTOM.applyTo(Settings()))
        assertEquals(null, Settings().nlmH)
        assertEquals(6.0, Settings(denoise = 5.0).nlmH!!, 1e-9)
    }

}
