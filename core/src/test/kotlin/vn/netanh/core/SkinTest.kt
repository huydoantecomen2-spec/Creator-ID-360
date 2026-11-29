package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import vn.netanh.core.remote.MiniJson

/** Da (Skin.kt) so với net_anh/skin.py bản PC 0.30.0 trên cùng ảnh, mặt nạ da, mặt nạ mắt (ảnh a05 bộ ảnh chuẩn). */
class SkinTest {
    companion object {
        @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally()
        val ref: Map<*, *> by lazy { MiniJson.parse(Android08Test.file("skin_ref.json").readText()) as Map<*, *> }
    }

    private fun amounts(): Map<String, Double> =
        (ref["amounts"] as Map<*, *>).entries.associate { it.key as String to (it.value as Number).toDouble() }

    @Test fun skinMatchesPython() {
        val img = CoreTest.res("skin_in.png")
        val mask = Port010Test.gray("skin_mask.png")
        val eye = Port010Test.gray("skin_eye.png")
        val fp = (ref["face_px"] as Number).toDouble()
        val stats = HashMap<String, Double>()
        val out = Skin.retouch(img, mask, eye, amounts(), fp, stats)
        val exp = CoreTest.res("skin_expected.png")
        val p = CoreTest.psnr(out, exp)
        val change = Port010Test.diffMean(img, exp)
        println("Da: PSNR so với PC $p dB, PC đổi ${"%.3f".format(change)}, ta đổi ${"%.3f".format(Port010Test.diffMean(img, out))}, $stats")
        assertTrue(change > 0.2)
        assertTrue("PSNR $p", p > 40)
        val rs = ref["stats"] as Map<*, *>
        for (k in listOf("da_n_freckle", "da_n_scar")) assertEquals(k, (rs[k] as Number).toDouble(), stats[k]!!, 3.0)
    }

    @Test fun zeroAmountsKeepImage() {
        val img = CoreTest.res("skin_in.png")
        val out = Skin.retouch(img, Port010Test.gray("skin_mask.png"), null, emptyMap(), 400.0)
        assertTrue(out === img)
    }
}
