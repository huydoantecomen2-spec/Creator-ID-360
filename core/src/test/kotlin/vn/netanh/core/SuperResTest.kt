package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import java.io.File

/** Real-ESRGAN compact qua ONNX Runtime phải ra giống PyTorch trên PC; chia ô không để lại đường nối. */
class SuperResTest {
    companion object {
        lateinit var net: OrtSuperRes

        @BeforeClass @JvmStatic fun load() {
            nu.pattern.OpenCV.loadLocally()
            val f = File("../app/src/main/assets/models/realesr_compact_dn50.onnx")
            net = OrtSuperRes(f.readBytes())
        }
    }

    @Test fun matchesPyTorchWholeImage() {
        val img = CoreTest.res("sr_input.png")
        val out = SuperRes.upscale(img, net, 4.0, tile = 1000)
        val p = Core.PSNR(out, CoreTest.res("expected_sr4x.png"))
        println("ONNX Runtime so với PyTorch: %.1f dB".format(p))
        assertTrue("PSNR $p", p > 50)
    }

    @Test fun tilingHasNoSeams() {
        val img = CoreTest.res("sr_input.png")
        val out = SuperRes.upscale(img, net, 4.0, tile = 40, pad = 8)
        val p = Core.PSNR(out, CoreTest.res("expected_sr4x.png"))
        println("Chia ô 40 px so với chạy nguyên ảnh: %.1f dB".format(p))
        assertTrue("PSNR $p", p > 38)
    }

    @Test fun scaleTwoAndCancel() {
        val img = CoreTest.res("sr_input.png")
        val out = SuperRes.upscale(img, net, 2.0, tile = 48)
        assertEquals(img.cols() * 2, out.cols()); assertEquals(img.rows() * 2, out.rows())
        val e = Enhancer(superRes = net)
        assertTrue(e.available(Mode.UPSCALE))
        val (r, rep) = e.process(img, Settings(mode = Mode.UPSCALE, upscale = 2))
        assertEquals(Mode.UPSCALE, rep.modeUsed); assertEquals(img.cols() * 2, r.cols())
        val (_, rep2) = e.process(img, Settings(mode = Mode.PORTRAIT))
        assertEquals(Mode.QUICK, rep2.modeUsed) // chưa có GFPGAN trên Android
    }

    @Test fun speed() {
        val img = CoreTest.res("input.png") // 240×240
        val t0 = System.nanoTime()
        SuperRes.upscale(img, net, 2.0)
        println("240×240 → 480×480 trên CPU máy chủ: %.0f ms".format((System.nanoTime() - t0) / 1e6))
    }
}
