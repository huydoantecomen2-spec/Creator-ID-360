package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import vn.netanh.core.remote.MiniJson
import kotlin.math.max
import kotlin.math.min

/**
 * Android 0.10: khử bóng da (PC 0.13), tông mẫu Trong sáng / Da đẹp ảnh thẻ (PC 0.14.1), màu cảnh ảnh cũ (patch cảnh
 * sặc sỡ PC 0.14.1). Ảnh mẫu do tools/make_fixtures_0_10.py tạo từ chính mã Python bản PC.
 */
class Port010Test {
    companion object {
        @BeforeClass @JvmStatic fun load() = nu.pattern.OpenCV.loadLocally()

        val ref: Map<*, *> by lazy { MiniJson.parse(Android08Test.file("ref_0_10.json").readText()) as Map<*, *> }

        fun gray(name: String): Plane {
            val m = Imgcodecs.imread(Android08Test.file(name).path, Imgcodecs.IMREAD_GRAYSCALE)
            return Plane.of(m).also { m.release(); for (i in it.v.indices) it.v[i] /= 255f }
        }

        fun d(x: Any?): Double = (x as Number).toDouble()

        fun diffMean(a: Mat, b: Mat): Double { val x = Mat(); Core.absdiff(a, b, x); return CoreTest.mean(x).also { x.release() } }
    }

    @Test fun deshineMatchesPython() {
        val img = CoreTest.res("shine_faces.png")
        val mask = gray("shine_mask.png")
        val r = ref["deshine"] as Map<*, *>
        val fw = d(r["face_px"])
        // cắt đúng khung như remove_shine bản PC: quanh mặt nạ > 0,01, lề 0,25 bề rộng mặt
        var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1
        for (y in 0 until mask.h) for (x in 0 until mask.w) if (mask.v[y * mask.w + x] > 0.01f) {
            x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x); y1 = max(y1, y)
        }
        val pad = max(8, (0.25 * fw).toInt())
        val rx0 = max(0, x0 - pad); val ry0 = max(0, y0 - pad)
        val rx1 = min(img.cols(), x1 + pad + 1); val ry1 = min(img.rows(), y1 + pad + 1)
        val rect = Rect(rx0, ry0, rx1 - rx0, ry1 - ry0)
        val mc = Plane(rect.width, rect.height)
        for (y in 0 until rect.height) for (x in 0 until rect.width) mc.v[y * rect.width + x] = mask.v[(y + ry0) * mask.w + x + rx0]
        val crop = img.submat(rect)
        val (res, frac) = Deshine.removeShine(crop, mc, d(r["amount"]), fw)
        val out = img.clone(); res.copyTo(out.submat(rect))
        val exp = CoreTest.res("expected_deshine.png")
        val p = CoreTest.psnr(out, exp)
        val change = diffMean(img, exp)
        println("Khử bóng: PSNR so với PC $p dB, bóng ${"%.4f".format(frac)} (PC ${"%.4f".format(d(r["shine"]))}), PC đổi ${"%.3f".format(change)}")
        assertTrue(change > 0.03)
        assertTrue(p > 45)
        assertEquals(d(r["shine"]), frac, 0.002)
    }

    @Test fun deshineOnFacesTouchesOnlyFaces() {
        val img = CoreTest.res("shine_faces.png")
        val lms = Android08Test.landmarks().map { lm -> Array(5) { j -> doubleArrayOf(lm[j][0] * 2, lm[j][1] * 2) } }
        val out = img.clone()
        val (n, frac) = Deshine.applyToImage(out, lms, listOf(122.0, 124.0), listOf(0.8, 0.0))
        assertEquals(1, n)
        assertTrue(frac > 0.01)
        val d = Mat(); Core.absdiff(img, out, d)
        val face = CoreTest.mean(d.submat(Rect(180, 0, 180, 200)))
        val other = CoreTest.mean(d.submat(Rect(600, 0, 360, 564)))
        println("Khử bóng theo mặt: đổi trong mặt $face, mặt không bật $other")
        assertTrue(face > 0.3)
        assertEquals(0.0, other, 1e-9)
    }

    private fun masks(): LookMasks {
        val core = gray("look_mask_core.png"); for (i in core.v.indices) core.v[i] = if (core.v[i] > 0.5f) 1f else 0f
        return LookMasks(core, gray("look_mask_skin.png"), gray("look_mask_lips.png"), gray("look_mask_hair.png"))
    }

    @Test fun lookMatchesPython() {
        val src = CoreTest.res("faces.png").let { val m = Mat(); org.opencv.imgproc.Imgproc.resize(it, m, org.opencv.core.Size(0.0, 0.0), 2.0, 2.0, org.opencv.imgproc.Imgproc.INTER_CUBIC); m }
        for (key in listOf("trong_sang", "da_dep_the")) {
            val (out, info) = LookTone.apply(src, masks(), LookTone.LOOKS.getValue(key), 1.0)
            val exp = CoreTest.res("expected_look_$key.png")
            val p = CoreTest.psnr(out, exp)
            val r = ref["look_$key"] as Map<*, *>
            val after = (r["da_sau"] as List<*>).map { d(it) }
            println("Tông $key: PSNR so với PC $p dB, da sau ${info["da_sau"]!!.toList()} (PC $after), PC đổi ${diffMean(src, exp)}")
            assertTrue(p > 40)
            for (j in 0..2) assertEquals(after[j], info["da_sau"]!![j], 0.6)
        }
    }

    @Test fun lookFlattensPlainBackdropLikePython() {
        val bg = CoreTest.res("bg_portrait.png")
        val sk = gray("look_bg_skin.png"); val hr = gray("look_bg_hair.png")
        val core = run { val m = sk.toMat(); val k = Mat.ones(9, 9, CvType.CV_8U); org.opencv.imgproc.Imgproc.erode(m, m, k); Plane.of(m) }
        val mk = LookMasks(core, sk.blur(2.0), Plane(sk.w, sk.h), hr.blur(2.0))
        val (out, info) = LookTone.apply(bg, mk, LookTone.LOOKS.getValue("trong_sang"), 1.0)
        val exp = CoreTest.res("expected_look_bg.png")
        val p = CoreTest.psnr(out, exp)
        println("Tông + nền phẳng: PSNR so với PC $p dB, nền ${"nen" in info}")
        assertTrue("nen" in info)
        assertTrue(p > 40)
    }

    @Test fun lookLeavesBusyBackgroundAlone() {
        // 0.14.1: nền cây, trời, đá không phải phông trơn → không làm phẳng (lỗi loang xám bản 0.14.0)
        val sc = CoreTest.res("scene_in.png")
        val (out, done) = LookTone.cleanBackdrop(sc, 0.9, 3.0, null)
        assertFalse(done)
        assertSame(sc, out)
    }

    @Test fun lookOnPhoneMasksFromLandmarks() {
        val src = CoreTest.res("faces.png").let { val m = Mat(); org.opencv.imgproc.Imgproc.resize(it, m, org.opencv.core.Size(0.0, 0.0), 2.0, 2.0, org.opencv.imgproc.Imgproc.INTER_CUBIC); m }
        val lms = Android08Test.landmarks().map { lm -> Array(5) { j -> doubleArrayOf(lm[j][0] * 2, lm[j][1] * 2) } }
        val mk = LookTone.masks(src, lms)!!
        System.getenv("NETANH_DUMP")?.let { dir ->
            for ((n, p) in listOf("core" to mk.core, "skin" to mk.skin, "lips" to mk.lips, "hair" to mk.hair)) {
                val m = p.toMat(); val u = Mat(); m.convertTo(u, CvType.CV_8U, 255.0); Imgcodecs.imwrite("$dir/mask_$n.png", u)
            }
        }
        println("Mặt nạ trên điện thoại: lõi ${mk.core.sum()}, da ${mk.skin.sum()}, môi ${mk.lips.sum()}, tóc ${mk.hair.sum()}")
        assertTrue(mk.core.sum() > 500)
        assertTrue(mk.lips.sum() > 5)
        val (out, note) = LookTone.applyToImage(src, lms, LookTone.LOOKS.getValue("da_dep_the"), 1.0)
        println("Tông trên điện thoại: $note; tóc ${mk.hair.sum()}, môi ${mk.lips.sum()}")
        System.getenv("NETANH_DUMP")?.let { dir -> Imgcodecs.imwrite("$dir/look_phone.png", out) }
        assertTrue(note.startsWith("Tông mẫu Da đẹp ảnh thẻ"))
        // xa mặt (rèm, áo) gần như không đổi: không loang màu khắp ảnh
        val d = Mat(); Core.absdiff(src, out, d)
        val far = CoreTest.mean(d.submat(Rect(0, 400, 120, 164)))
        println("Đổi xa mặt: $far")
        assertTrue(far < 3.0)
        // ảnh lớn: tính ở cỡ nhỏ rồi cộng phần thay đổi, kết quả gần bản tính thẳng
        val big = Mat(); org.opencv.imgproc.Imgproc.resize(src, big, org.opencv.core.Size(0.0, 0.0), 2.0, 2.0, org.opencv.imgproc.Imgproc.INTER_CUBIC)
        val lms2 = lms.map { lm -> Array(5) { j -> doubleArrayOf(lm[j][0] * 2, lm[j][1] * 2) } }
        val (o2, _) = LookTone.applyToImage(big, lms2, LookTone.LOOKS.getValue("trong_sang"), 1.0)
        assertEquals(big.size(), o2.size())
    }

    @Test fun lookRoundTripsInPresetFile() {
        val text = FaceStyles.dumps(listOf(FaceStyles.TRONG_SANG_SET.copy(builtin = false)))
        assertTrue(text.contains("\"version\": 3"))
        val (sets, warn) = FaceStyles.loads(text)
        assertTrue(warn.isEmpty())
        assertTrue(sets[0].look!!.sameAs(LookTone.LOOKS.getValue("trong_sang")))
        assertEquals(0.2, sets[0].styles["woman"]!!.matte, 1e-9)
        val w = mutableListOf<String>()
        val lk = LookTone.fromMap(mapOf("name" to "X", "skin" to 5.0, "la" to 1.0), w)
        assertEquals(1.0, lk.skin, 1e-9)
        assertEquals(1, w.size)
    }

    @Test fun sceneVividMatchesPython() {
        val sc = CoreTest.res("scene_in.png")
        val (v, note) = Scene.vivid(sc, 1.0, null)
        System.getenv("NETANH_DUMP")?.let { dir -> Imgcodecs.imwrite("$dir/scene_phone.png", Scene.finish(v, 1.0)) }
        val exp = CoreTest.res("expected_scene_vivid.png")
        val p = CoreTest.psnr(v, exp)
        println("Màu cảnh: PSNR so với PC $p dB; $note")
        assertTrue(note.startsWith("Cảnh"))
        assertTrue(p > 42)
        val f = Scene.finishDirect(exp, 1.0)
        val p2 = CoreTest.psnr(f, CoreTest.res("expected_scene_finish.png"))
        println("Bước cuối màu cảnh: PSNR $p2 dB")
        assertTrue(p2 > 40)
    }

    @Test fun sceneSkipsPlainAndMono() {
        val bg = CoreTest.res("bg_portrait.png")
        val (o, why) = Scene.vivid(bg, 1.0)
        assertSame(bg, o)
        assertEquals((ref["scene"] as Map<*, *>)["skip_plain"], why)
        val sc = CoreTest.res("scene_in.png")
        val g = Mat(); org.opencv.imgproc.Imgproc.cvtColor(sc, g, org.opencv.imgproc.Imgproc.COLOR_BGR2GRAY)
        org.opencv.imgproc.Imgproc.cvtColor(g, g, org.opencv.imgproc.Imgproc.COLOR_GRAY2BGR)
        assertSame(g, Scene.vivid(g, 1.0).first)
        assertSame(sc, Scene.vivid(sc, 0.0).first)
    }

    @Test fun enhancerRunsNewSteps() {
        val sc = CoreTest.res("scene_in.png")
        val notes = mutableListOf<String>()
        val r = Restore.run(sc, 0.0, 1.0, false, null, notes, vivid = 1.0)
        assertTrue(notes.any { it.startsWith("Cảnh") })
        assertFalse(notes.any { it.startsWith("Màu phai") })
        r.release()
        val (out, rep) = Enhancer().process(sc, Settings(upscale = 1, sceneVivid = 1.0, fade = 1.0, deshine = 0.6,
            look = LookTone.LOOKS["trong_sang"]))
        assertEquals(sc.cols(), out.cols())
        assertTrue(rep.notes.any { it.startsWith("Cảnh") })
        val s = Settings(sceneVivid = 1.0)
        assertTrue(s.restoring)
        val m = vn.netanh.core.remote.RemoteClient.extraParams(Settings(deshine = 0.6), null)
        assertEquals("0.60", m["deshine"])
    }
}
