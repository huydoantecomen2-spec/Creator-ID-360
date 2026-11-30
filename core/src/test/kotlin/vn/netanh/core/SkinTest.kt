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

    @Test fun applyToImageTouchesOnlyChosenFace() {
        val img = CoreTest.res("shine_faces.png")
        val lms = Android08Test.landmarks().map { lm -> Array(5) { j -> doubleArrayOf(lm[j][0] * 2, lm[j][1] * 2) } }
        val out = img.clone()
        val am = Skin.DEFAULTS
        val n = Skin.applyToImage(out, lms, listOf(122.0, 124.0), listOf(am, emptyMap()))
        assertEquals(1, n)
        val d = org.opencv.core.Mat(); org.opencv.core.Core.absdiff(img, out, d)
        val other = CoreTest.mean(d.submat(org.opencv.core.Rect(600, 0, 360, 564)))
        val face = CoreTest.mean(d.submat(org.opencv.core.Rect(180, 0, 180, 200)))
        println("Da theo mặt: đổi trong mặt $face, mặt không bật $other")
        assertEquals(0.0, other, 1e-9)
        assertTrue(face > 0.0)
    }
}
