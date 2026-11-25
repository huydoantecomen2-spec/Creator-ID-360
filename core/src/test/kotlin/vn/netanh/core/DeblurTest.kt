package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.imgproc.Imgproc
import java.io.File

/** Ước lượng độ mờ, khử mờ AI và dò mặt phải khớp bản PC. */
class DeblurTest {
    companion object {
        lateinit var sr: OrtSuperRes
        lateinit var det: FaceDetector
        fun json(name: String) = File(DeblurTest::class.java.getResource("/parity/$name")!!.toURI()).readText()

        @BeforeClass @JvmStatic fun load() {
            nu.pattern.OpenCV.loadLocally()
            sr = OrtSuperRes(File("../app/src/main/assets/models/realesr_compact_dn50.onnx").readBytes())
            det = FaceDetector(File("../app/src/main/assets/models/retinaface_mnet025.onnx").readBytes())
        }
    }

    @Test fun blurFactorMatchesPython() {
        val ref = json("blur_ref.json")
        for (k in listOf("sharp", "gauss", "defocus", "motion")) {
            val py = Regex("\"$k\": ([0-9.]+)").find(ref)!!.groupValues[1].toDouble()
            val kt = Classic.blurFactor(CoreTest.res(if (k == "sharp") "sharp.png" else "blur_$k.png"))
            println("độ mờ $k: Kotlin $kt, Python $py")
            assertEquals(py, kt, 0.51) // cho phép lệch một nấc 0,5 do khác bản OpenCV
        }
        assertEquals(1.0, Classic.blurFactor(CoreTest.res("sharp.png")), 0.0)
    }

    @Test fun veryBlurryImageWarns() {
        val sharp = CoreTest.res("sharp.png")
        val heavy = org.opencv.core.Mat(); Imgproc.GaussianBlur(sharp, heavy, org.opencv.core.Size(0.0, 0.0), 6.0)
        val a = analyze(heavy)
        assertTrue("blurD ${a.blurD}", a.blurD >= Thresholds.VERY_BLURRY)
        assertTrue(a.warnings.toString(), a.warnings.any { "mờ rất nặng" in it })
        assertTrue(analyze(sharp).warnings.none { "mờ rất nặng" in it })
    }

    @Test fun deblurImprovesSsimProxy() {
        val gt = CoreTest.res("sharp.png")
        val lq = CoreTest.res("blur_defocus.png")
        val e = Enhancer(superRes = sr)
        // đo riêng khử mờ: tắt sửa màu và tông tươi sáng
        val (on, rep) = e.process(lq, Settings(mode = Mode.UPSCALE, upscale = 1, phone = "off", tone = 0.0))
        val (off, _) = e.process(lq, Settings(mode = Mode.UPSCALE, upscale = 1, deblur = 1.0, phone = "off", tone = 0.0))
        assertEquals(gt.cols(), on.cols())
        val pOn = Core.PSNR(on, gt); val pOff = Core.PSNR(off, gt); val pIn = Core.PSNR(lq, gt)
        println("PSNR so với ảnh nét: vào $pIn, AI không khử mờ $pOff, AI khử mờ $pOn; ${rep.notes}")
        assertTrue(rep.notes.any { "khử mờ" in it })
        assertTrue(pOn > pIn && pOn > pOff)
    }

    @Test fun faceDetectorMatchesFacexlib() {
        val faces = det.detect(CoreTest.res("faces.png"))
        val ref = Regex("\\[([^\\[\\]]+)]").findAll(json("faces_ref.json")).map { m -> m.groupValues[1].split(",").map { it.trim().toDouble() } }.toList()
        assertEquals(ref.size, faces.size)
        for ((f, r) in faces.sortedBy { it.box[0] }.zip(ref.sortedBy { it[0] })) {
            for (i in 0 until 4) assertEquals(r[i], f.box[i], 1.0)
            for (j in 0 until 5) { assertEquals(r[5 + 2 * j], f.landmarks[j][0], 1.0); assertEquals(r[6 + 2 * j], f.landmarks[j][1], 1.0) }
        }
        println("Dò mặt: ${faces.size} mặt, khớp facexlib trong 1 px")
    }

    @Test fun routerUsesAiDeblurWithFaceProtection() {
        val lq = CoreTest.res("faces.png").let { val o = org.opencv.core.Mat(); Imgproc.GaussianBlur(it, o, org.opencv.core.Size(0.0, 0.0), 2.5); o }
        val a = analyze(lq, faces = det.detect(lq))
        assertTrue("blurD ${a.blurD}", a.blurD > 1)
        val r = recommend(a, aiModes = setOf(Mode.UPSCALE))
        assertEquals(Mode.UPSCALE, r.settings.mode)
        val (_, rep) = Enhancer(superRes = sr, faceDetector = det).process(lq, r.settings)
        assertTrue(rep.notes.toString(), rep.notes.any { "Giữ nét mặt" in it })
    }
}
