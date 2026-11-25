package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File

/** Tông tươi sáng: khớp net_anh/tone.py (ảnh mẫu, hệ số do tools/make_tone_fixtures.py bản PC tạo). */
class ToneTest {
    companion object {
        @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally()

        private val ref: String by lazy { File(ToneTest::class.java.getResource("/parity/tone_ref.json")!!.toURI()).readText() }
        private fun case(name: String): String = Regex("\"$name\": \\{([^}]*)}").find(ref)!!.groupValues[1]
        private fun num(name: String, key: String): Double =
            Regex("\"$key\": ([-0-9.e]+)").find(case(name))!!.groupValues[1].toDouble()
        private fun bool(name: String, key: String): Boolean = Regex("\"$key\": (true|false)").find(case(name))!!.groupValues[1] == "true"

        private val boxes: List<DoubleArray> by lazy { WbTest.boxes() }
        private fun input(name: String): Mat = CoreTest.res(when (name) {
            "dark_noface" -> "input_dark.png"; "sharp" -> "sharp.png"; "logo" -> "expo_logo.png"; else -> "faces.png"
        })
        private fun boxesFor(name: String) = if (name == "faces" || name == "faces_full") boxes else emptyList()
        private val CASES = listOf("faces", "faces_full", "faces_nobox", "dark_noface", "sharp", "logo")

        /** Y trung bình 0..1. */
        fun meanY(m: Mat): Double = Exposure.luma(m).average()

        /** Độ tươi màu (Hasler & Süsstrunk), như tools/tone_bench.py bản PC. */
        fun colorfulness(m: Mat): Double {
            val n = m.rows() * m.cols()
            val px = ByteArray(n * 3); m.get(0, 0, px)
            var srg = 0.0; var syb = 0.0; var srg2 = 0.0; var syb2 = 0.0
            for (i in 0 until n) {
                val b = (px[3 * i].toInt() and 0xff).toDouble(); val g = (px[3 * i + 1].toInt() and 0xff).toDouble()
                val r = (px[3 * i + 2].toInt() and 0xff).toDouble()
                val rg = r - g; val yb = 0.5 * (r + g) - b
                srg += rg; syb += yb; srg2 += rg * rg; syb2 += yb * yb
            }
            val mrg = srg / n; val myb = syb / n
            val sd = Math.sqrt(srg2 / n - mrg * mrg + syb2 / n - myb * myb)
            return sd + 0.3 * Math.sqrt(mrg * mrg + myb * myb)
        }
    }

    @Test fun planMatchesPython() {
        for (name in CASES) {
            val (a, b0) = Tone.plan(input(name), boxesFor(name), num(name, "amount"))
            println("$name: Kotlin a $a b0 $b0; Python a ${num(name, "a")} b0 ${num(name, "b0")}")
            assertEquals(name, num(name, "a"), a, 1e-6)
            assertEquals(name, num(name, "b0"), b0, 1e-6)
        }
    }

    @Test fun applyMatchesPython() {
        for (name in CASES) {
            val img = input(name)
            val (out, note) = Tone.brightClear(img, num(name, "amount"), boxesFor(name))
            if (!bool(name, "changed")) {
                assertSame(name, img, out)
                assertEquals(name, "", note)
                continue
            }
            val ps = CoreTest.psnr(out, CoreTest.res("expected_tone_$name.png"))
            println("Tông tươi sáng $name khớp Python: $ps dB ($note)")
            assertTrue("$name PSNR $ps", ps > 40)
            assertTrue(note.startsWith("Tông tươi sáng"))
        }
    }

    @Test fun brighterMoreColorfulNoNewClipping() {
        val img = input("faces")
        val (out, _) = Tone.brightClear(img, 0.6, boxes)
        println("Y ${meanY(img)} → ${meanY(out)}, độ tươi màu ${colorfulness(img)} → ${colorfulness(out)}")
        assertTrue(meanY(out) > meanY(img) + 0.02)
        assertTrue(colorfulness(out) > colorfulness(img))
        fun clipped(m: Mat): Double {
            val ch = ArrayList<Mat>(); Core.split(m, ch)
            val mx = Mat(); Core.max(ch[0], ch[1], mx); Core.max(mx, ch[2], mx)
            val c = Mat(); Imgproc.threshold(mx, c, 253.0, 1.0, Imgproc.THRESH_BINARY)
            return Core.sumElems(c).`val`[0] / (m.rows() * m.cols())
        }
        assertTrue("cháy ${clipped(img)} → ${clipped(out)}", clipped(out) < clipped(img) + 0.01)
    }

    @Test fun offAndNightUntouched() {
        val img = input("faces")
        assertSame(img, Tone.brightClear(img, 0.0, boxes).first)
        // ảnh đêm, vũ trụ (trung vị Y dưới 0,06): không nâng tông giữa
        val night = Mat(); Core.multiply(img, org.opencv.core.Scalar(0.08, 0.08, 0.08), night)
        assertEquals(0.0, Tone.plan(night, emptyList(), 1.0).first, 1e-9)
    }

    @Test fun enhancerAppliesToneByDefault() {
        val img = input("sharp")
        val e = Enhancer()
        val (out, rep) = e.process(img, Settings(upscale = 1, phone = "off", exposure = 0.0))
        assertTrue(rep.notes.toString(), rep.notes.any { it.startsWith("Tông tươi sáng") })
        val (plain, rep0) = e.process(img, Settings(upscale = 1, phone = "off", exposure = 0.0, tone = 0.0))
        assertFalse(rep0.notes.any { it.startsWith("Tông tươi sáng") })
        assertTrue(meanY(out) > meanY(plain))
    }
}
