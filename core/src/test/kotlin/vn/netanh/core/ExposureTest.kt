package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.Imgproc
import java.io.File

/** Sửa phơi sáng: khớp net_anh/exposure.py (ảnh mẫu, kế hoạch do tools/make_exposure_fixtures.py bản PC tạo). */
class ExposureTest {
    companion object {
        @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally()

        private val ref: String by lazy { File(ExposureTest::class.java.getResource("/parity/expo_ref.json")!!.toURI()).readText() }

        /** Khối JSON của một ca, ví dụ "dark": { ... }. */
        private fun case(name: String): String = Regex("\"$name\": \\{([^}]*)}").find(ref)!!.groupValues[1]
        private fun num(name: String, key: String): Double? =
            Regex("\"$key\": ([-0-9.e]+|null)").find(case(name))!!.groupValues[1].toDoubleOrNull()
        private fun str(name: String, key: String): String = Regex("\"$key\": \"([^\"]*)\"").find(case(name))!!.groupValues[1]
        private fun bool(name: String, key: String): Boolean = Regex("\"$key\": (true|false)").find(case(name))!!.groupValues[1] == "true"

        private val boxes: List<DoubleArray> by lazy { WbTest.boxes() }
        private val sr by lazy { OrtSuperRes(File("../app/src/main/assets/models/realesr_compact_dn50.onnx").readBytes()) }
        private val det by lazy { FaceDetector(File("../app/src/main/assets/models/retinaface_mnet025.onnx").readBytes()) }
        private fun input(name: String): Mat = CoreTest.res(
            when (name) { "dark_noface" -> "input_dark.png"; "sharp" -> "sharp.png"; else -> "expo_$name.png" })
        private fun boxesFor(name: String) = if (name in listOf("dark", "bright", "backlit")) boxes else emptyList()
        private val CASES = listOf("dark", "bright", "backlit", "dark_noface", "sharp", "logo")
    }

    @Test fun planMatchesPython() {
        for (name in CASES) {
            val img = input(name)
            val p = Exposure.plan(img, boxesFor(name))
            println("$name: Kotlin ${p.kind} g ${p.gain} lift ${p.lift} mặt ${p.faceB}; Python ${str(name, "kind")} " +
                "g ${num(name, "gain")} lift ${num(name, "lift")}")
            assertEquals(name, str(name, "kind"), p.kind)
            assertEquals(name, num(name, "gain")!!, p.gain, 0.01)
            assertEquals(name, num(name, "lift")!!, p.lift, 0.01)
            assertEquals(name, num(name, "face_b")!!, p.faceB, 0.005)
            val y = Exposure.luma(img)
            val sorted = y.copyOf().also { it.sort() }
            assertEquals(name, num(name, "p99")!!, Exposure.pct(sorted, 99.0), 1e-4)
            assertEquals(name, num(name, "median")!!, Exposure.pct(sorted, 50.0), 1e-4)
            val (fy, bg) = Exposure.faceLuma(y, img.rows(), img.cols(), boxesFor(name))
            num(name, "face_y")?.let { assertEquals(name, it, fy, 1e-4) } ?: assertTrue(fy.isNaN())
            num(name, "bg_y")?.let { assertEquals(name, it, bg, 1e-4) } ?: assertTrue(bg.isNaN())
            assertEquals(name, bool(name, "graphic"), Exposure.isGraphic(img))
        }
    }

    @Test fun applyMatchesPython() {
        for (name in listOf("dark", "bright", "backlit", "dark_noface")) {
            val (out, p) = Exposure.correct(input(name), boxesFor(name))
            val ps = CoreTest.psnr(out, CoreTest.res("expected_expo_$name.png"))
            println("Sửa sáng $name (${p.kind}) khớp Python: $ps dB")
            assertTrue("$name PSNR $ps", ps > 40)
        }
    }

    @Test fun naturalImagesUntouched() {
        for (name in listOf("sharp", "logo")) {
            val img = input(name)
            val (out, p) = Exposure.correct(img)
            assertEquals("", p.kind)
            assertSame(img, out)
        }
    }

    @Test fun darkFixBringsImageCloseToOriginal() {
        val gt = CoreTest.res("faces.png")
        val (out, p) = Exposure.correct(input("dark"), boxes)
        val before = CoreTest.psnr(input("dark"), gt); val after = CoreTest.psnr(out, gt)
        println("Ảnh tối −2 EV so với ảnh gốc: $before → $after dB (${p.note})")
        assertTrue(after > before + 6)
    }

    @Test fun backlitLiftsFaceKeepsBackground() {
        val img = input("backlit")
        val (out, _) = Exposure.correct(img, boxes)
        val b = boxes.maxBy { (it[2] - it[0]) * (it[3] - it[1]) }
        val face = Rect(b[0].toInt() + 15, b[1].toInt() + 25, 30, 40)
        val sky = Rect(0, 0, 40, 30)
        fun mean(m: Mat, r: Rect) = Core.mean(m.submat(r)).`val`.take(3).average()
        println("Mặt ${mean(img, face)} → ${mean(out, face)}, nền ${mean(img, sky)} → ${mean(out, sky)}")
        assertTrue(mean(out, face) > 1.3 * mean(img, face))
        assertEquals(mean(img, sky), mean(out, sky), 2.0)
    }

    @Test fun enhancerAppliesExposureFirstAndCanBeTurnedOff() {
        val dark = input("dark_noface")
        val e = Enhancer()
        val (out, rep) = e.process(dark, Settings(upscale = 1, phone = "off"))
        assertTrue(rep.notes.toString(), rep.notes.any { "thiếu sáng" in it })
        assertTrue(Core.mean(out).`val`[1] > 1.5 * Core.mean(dark).`val`[1])
        for (s in listOf(Settings(upscale = 1, phone = "off", exposure = 0.0), Settings(upscale = 1, phone = "off", lowLight = true))) {
            assertFalse(e.process(dark, s).second.notes.any { "thiếu sáng" in it })
        }
    }

    @Test fun routerUsesExposureNotRetinex() {
        val a = analyze(input("dark_noface"))
        assertEquals("tối", a.expo)
        assertEquals("tối", a.lightLabel)
        val r = recommend(a)
        assertFalse(r.settings.lowLight)
        assertTrue(r.reasons.toString(), r.reasons.any { "thiếu sáng" in it })
        val b = analyze(input("bright"), faces = det.detect(input("bright")))
        assertEquals("sáng", b.expo)
        assertEquals("quá sáng", b.lightLabel)
    }

    @Test fun retinexFaceProtectionUsesBrightenedImage() {
        // bật Retinex + khử mờ AI: phần giữ mặt phải lấy từ ảnh đã làm sáng, không thì mặt tối hơn cả ảnh
        val img = input("dark")
        val blur = Mat(); Imgproc.GaussianBlur(img, blur, org.opencv.core.Size(0.0, 0.0), 2.0)
        val s = Settings(mode = Mode.UPSCALE, upscale = 1, phone = "off", lowLight = true, deblur = 2.0, subject = "off")
        val (out, rep) = Enhancer(superRes = sr, faceDetector = det).process(blur, s)
        assertTrue(rep.notes.toString(), rep.notes.any { "Giữ nét mặt" in it })
        val lit = Classic.retinexL(blur)
        val b = boxes.maxBy { (it[2] - it[0]) * (it[3] - it[1]) }
        val face = Rect(b[0].toInt() + 15, b[1].toInt() + 25, 30, 40)
        val lo = Core.mean(out.submat(face)).`val`.take(3).average()
        val ll = Core.mean(lit.submat(face)).`val`.take(3).average()
        println("Mặt sau Retinex $ll, sau xử lý $lo")
        assertEquals(ll, lo, 0.08 * ll)
    }
}
