package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import java.io.File

/** Cân bằng trắng, sửa da, bộ lọc hãng: khớp net_anh/wb.py (ảnh mẫu do tools/make_wb_fixtures.py bản PC tạo). */
class WbTest {
    companion object {
        @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally()

        private val ref: String by lazy { File(WbTest::class.java.getResource("/parity/wb_ref.json")!!.toURI()).readText() }

        fun nums(key: String): DoubleArray = Regex("\"$key\": \\[([^\\]]*)]").find(ref)!!.groupValues[1]
            .split(",").map { it.trim().toDouble() }.toDoubleArray()

        fun num(key: String): Double = Regex("\"$key\": ([-0-9.e]+)").find(ref)!!.groupValues[1].toDouble()

        fun str(key: String): String = Regex("\"$key\": \"([^\"]*)\"").find(ref)!!.groupValues[1]

        fun strs(key: String): List<String> = Regex("\"$key\": \\[([^\\]]*)]").find(ref)!!.groupValues[1]
            .let { body -> Regex("\"([^\"]*)\"").findAll(body).map { it.groupValues[1] }.toList() }

        fun boxes(): List<DoubleArray> {
            val txt = File(WbTest::class.java.getResource("/parity/faces_ref.json")!!.toURI()).readText()
            return Regex("\\[([^\\[\\]]+)]").findAll(txt)
                .map { m -> m.groupValues[1].split(",").take(4).map { it.trim().toDouble() }.toDoubleArray() }.toList()
        }
    }

    @Test fun illuminantMatchesPython() {
        val warm = CoreTest.res("warm_faces.png")
        val est = Wb.estimateIlluminant(warm)
        val py = nums("est")
        println("Nguồn sáng ước lượng: Kotlin ${est.toList()}, Python ${py.toList()}")
        for (i in 0 until 3) assertEquals(py[i], est[i], 2e-3)
        val ex = Wb.faceRegionMask(warm.rows(), warm.cols(), boxes())
        val estEx = Wb.estimateIlluminant(warm, exclude = ex)
        val pyEx = nums("est_ex")
        for (i in 0 until 3) assertEquals(pyEx[i], estEx[i], 2e-3)
        assertEquals(num("deg"), Wb.castDegrees(est), 0.1)
        assertEquals(str("name"), Wb.castName(est))
        val g = Wb.gainsFor(est, 0.7)
        val pyG = nums("gains")
        for (i in 0 until 3) assertEquals(pyG[i], g[i], 2e-3)
    }

    @Test fun correctMatchesPython() {
        val pink = CoreTest.res("pink_faces.png")
        val (out, notes) = Wb.correct(pink, 0.7, 0.8, -0.05, boxes())
        val p = CoreTest.psnr(out, CoreTest.res("expected_wb.png"))
        println("Cân bằng trắng + sửa da + bão hoà khớp Python: $p dB; $notes")
        assertTrue("PSNR $p", p > 40)
        assertEquals(strs("notes"), notes)

        val (skin, why) = Wb.skinTone(pink, boxes(), 0.8)
        val ps = CoreTest.psnr(skin, CoreTest.res("expected_skin.png"))
        println("Chỉ sửa da khớp Python: $ps dB ($why)")
        assertTrue("PSNR $ps", ps > 40)
        assertEquals(str("skin_note"), why)

        val (nf, n2) = Wb.correct(CoreTest.res("warm_faces.png"), 0.6)
        val pn = CoreTest.psnr(nf, CoreTest.res("expected_wb_noface.png"))
        println("Cân bằng trắng không có mặt khớp Python: $pn dB")
        assertTrue("PSNR $pn", pn > 40)
        assertEquals(strs("notes_noface"), n2)
    }

    @Test fun neutralImageIsUntouched() {
        val gray = CoreTest.noisy(200, 150, 3.0)
        val (out, notes) = Wb.correct(gray, 0.7, 0.8, 0.0, emptyList())
        assertSame(gray, out)
        assertTrue(notes.isEmpty())
    }

    @Test fun phoneBrandFromExif() {
        val cases = listOf(
            "Apple" to "iPhone 13" to "apple", "OPPO" to "CPH2219" to "oppo", "realme" to "RMX3085" to "oppo",
            "Xiaomi" to "Redmi Note 12" to "xiaomi", "samsung" to "SM-A546E" to "samsung", "vivo" to "V2111" to "vivo",
            "HONOR" to "ANY-NX1" to "huawei", "Google" to "Pixel 7" to "google", "Canon" to "Canon EOS 80D" to "camera",
            "Sony" to "XQ-AT52" to "generic", "SONY" to "ILCE-7M3" to "camera", "" to "iPhone 12" to "apple",
            "" to "" to "generic", "Nokia" to "G21" to "generic",
        )
        for ((mm, want) in cases) assertEquals("${mm.first} ${mm.second}", want, Phone.brandOf(mm.first, mm.second))
        assertEquals("Canon EOS 80D", Phone.detect("Canon", "Canon EOS 80D").second)
        assertEquals("generic", Phone.detect(null, null).first)
        assertEquals(0.7, Phone.profile("oppo").wb, 1e-9)
        assertEquals("generic", Phone.profile("khong-co").key)
    }

    @Test fun enhancerAppliesPhoneProfile() {
        val warm = CoreTest.res("warm_faces.png")
        val (_, rep) = Enhancer().process(warm, Settings(upscale = 1, phone = "oppo"))
        assertTrue(rep.notes.toString(), rep.notes.any { "cân bằng trắng 70 %" in it })
        val (_, off) = Enhancer().process(warm, Settings(upscale = 1, phone = "off"))
        assertFalse(off.notes.toString(), off.notes.any { "cân bằng trắng" in it })
        val (_, manual) = Enhancer().process(warm, Settings(upscale = 1, phone = "oppo", wb = 0.3))
        assertTrue(manual.notes.toString(), manual.notes.any { "cân bằng trắng 30 %" in it })
    }

    @Test fun darkSuitIsNotDarkImage() {
        val x = Mat(300, 300, CvType.CV_8UC3, Scalar(20.0, 20.0, 20.0))
        x.submat(Rect(0, 0, 60, 300)).setTo(Scalar(235.0, 235.0, 235.0)) // tường sáng 20 % ảnh
        val a = analyze(x)
        assertTrue("L ${a.brightness}", a.brightness < Thresholds.DARK_L)
        assertFalse("highlight ${a.highlight}", a.dark)
        assertTrue(analyze(CoreTest.noisy(300, 200, 2.0, base = 35.0)).dark)
        assertEquals(num("highlight_faces"), analyze(CoreTest.res("faces.png")).highlight, 0.51)
        assertEquals(num("highlight_dark"), analyze(CoreTest.res("input_dark.png")).highlight, 0.51)
        val warm = analyze(CoreTest.res("warm_faces.png"))
        assertEquals(num("cast_warm"), warm.cast, 0.2)
        assertTrue(warm.summary(), "ám" in warm.summary())
    }
}
