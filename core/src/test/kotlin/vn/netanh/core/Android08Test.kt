package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import vn.netanh.core.remote.MiniJson
import java.io.File

/**
 * Tính năng đưa từ PC sang Android 0.8: preset theo đối tượng (kiểu mặt, file .netanh.json, đoán tuổi/giới tính), đổi màu
 * nền, khôi phục ảnh cũ bản nhẹ, cân bằng trắng lấy da làm mốc. Ảnh mẫu do tools/make_android_fixtures.py bản PC tạo.
 */
class Android08Test {
    companion object {
        lateinit var det: FaceDetector
        lateinit var ag: AgeGender

        @BeforeClass @JvmStatic fun load() {
            nu.pattern.OpenCV.loadLocally()
            det = FaceDetector(File("../app/src/main/assets/models/retinaface_mnet025.onnx").readBytes())
            ag = AgeGender(File("../app/src/main/assets/models/age_cydral.onnx").readBytes(),
                File("../app/src/main/assets/models/gender_cydral.onnx").readBytes())
        }

        @Suppress("UNCHECKED_CAST")
        val ref: Map<String, Any?> by lazy {
            MiniJson.obj(File(Android08Test::class.java.getResource("/parity/android08_ref.json")!!.toURI()).readText())
        }

        fun file(name: String) = File(Android08Test::class.java.getResource("/parity/$name")!!.toURI())

        fun landmarks(): List<Array<DoubleArray>> = Regex("\\[([^\\[\\]]+)]").findAll(file("faces_ref.json").readText()).map { m ->
            val v = m.groupValues[1].split(",").map { it.trim().toDouble() }
            Array(5) { j -> doubleArrayOf(v[5 + 2 * j], v[6 + 2 * j]) }
        }.toList()
    }

    @get:Rule val tmp = TemporaryFolder()

    private fun d(x: Any?) = (x as Number).toDouble()

    // ---------- kiểu mặt

    @Test fun styleApplyMatchesPython() {
        val face = CoreTest.res("style_face512.png")
        val s16 = Imgcodecs.imread(file("style_skin16.png").path, Imgcodecs.IMREAD_UNCHANGED)
        val skin = Mat(); s16.convertTo(skin, CvType.CV_32F, 1.0 / 65535)
        val woman = FaceStyles.DEFAULT_SET.style("woman")
        val p1 = CoreTest.psnr(FaceStyles.apply(face, woman, skin), CoreTest.res("expected_style_woman.png"))
        val p2 = CoreTest.psnr(FaceStyles.apply(face, FaceStyle(smooth = 1.0, glow = 1.0, bright = 1.0, warm = -1.0), skin),
            CoreTest.res("expected_style_max.png"))
        println("Kiểu mặt khớp Python: nữ $p1 dB, tối đa $p2 dB")
        assertTrue("nữ $p1", p1 > 40)
        assertTrue("tối đa $p2", p2 > 40)
        assertSame(face, FaceStyles.apply(face, FaceStyle(keep = 0.5, detail = 0.3), skin))
    }

    @Test fun weightsLikePc() {
        val st = FaceStyle(keep = 0.5, detail = 0.5)
        val (a, dd) = st.weights(0.6, 0.6)
        assertEquals(0.3, a, 1e-9)
        assertEquals(0.3 + 0.5 * 0.7, dd, 1e-9)
        assertEquals(0.15, FaceStyle(detail = -0.5).weights(0.3, 0.3).second, 1e-9)
    }

    @Test fun styleOnImageTouchesOnlyFaces() {
        val img = CoreTest.res("faces.png")
        val out = img.clone()
        val n = FaceStyles.applyToImage(out, landmarks(), listOf(FaceStyle(bright = 1.0, smooth = 0.6), null))
        assertEquals(1, n)
        val diff = Mat(); Core.absdiff(img, out, diff)
        val lm = landmarks()[0]
        val cx = ((lm[0][0] + lm[1][0]) / 2).toInt(); val cy = lm[2][1].toInt()
        val inFace = Core.mean(diff.submat(cy - 8, cy + 8, cx - 8, cx + 8)).`val`.take(3).average()
        val right = Core.mean(diff.colRange(300, img.cols())).`val`.take(3).average() // mặt thứ hai không có kiểu
        println("Áp kiểu: lệch trong mặt $inFace, mặt không áp $right")
        assertTrue(inFace > 1.0)
        assertTrue(right < 0.05)
    }

    // ---------- file chia sẻ

    @Test fun readsPcFileAndRoundTrips() {
        val (sets, warn) = FaceStyles.loads(file("preset_pc.netanh.json").readBytes())
        assertTrue(warn.isEmpty())
        assertEquals("Bộ của PC", sets[0].name)
        // file PC 0.9 (định dạng 1) chưa có nút matte: đọc ra matte = 0
        assertEquals(FaceStyles.DEFAULT_SET.styles.mapValues { it.value.copy(matte = 0.0) }, sets[0].styles)
        val text = FaceStyles.dumps(sets, "Nét Ảnh Android")
        val (back, w2) = FaceStyles.loads(text)
        assertTrue(w2.isEmpty())
        assertEquals(sets[0].styles, back[0].styles)
        assertEquals(sets[0].id, back[0].id)
        assertTrue(text.startsWith("{\n  \"format\": \"net-anh-preset-set\""))
    }

    @Test fun badFileWarningsLikePc() {
        val (sets, warn) = FaceStyles.loads(file("preset_bad.netanh.json").readBytes())
        @Suppress("UNCHECKED_CAST")
        // file mẫu ghi định dạng 2: từ 0.10 (định dạng 3) không còn là "bản mới hơn"
        assertEquals((ref["bad_warn"] as List<String>).filterNot { it.startsWith("file tạo bằng bản") }, warn)
        assertEquals(ref["bad_name"], sets[0].name)
        @Suppress("UNCHECKED_CAST")
        val w = ref["bad_woman"] as Map<String, Any?>
        for (k in FaceStyles.KNOBS) if (w[k] != null) assertEquals(k, d(w[k]), sets[0].styles["woman"]!!.get(k), 1e-9)
        assertTrue(sets[0].id.matches(Regex("[0-9a-f]{12}")))
        for (bad in listOf("", "{", "[]", "{\"format\":\"khac\"}", "{\"format\":\"net-anh-preset-set\",\"version\":true,\"sets\":[]}",
            "{\"format\":\"net-anh-preset-set\",\"version\":1,\"sets\":[]}")) {
            try { FaceStyles.loads(bad); throw AssertionError("phải báo lỗi: $bad") } catch (_: PresetError) {}
        }
        try { FaceStyles.loads(ByteArray(FaceStyles.MAX_FILE_BYTES + 1)); throw AssertionError() } catch (_: PresetError) {}
    }

    @Test fun libraryImportExportActive() {
        val lib = PresetLibrary(tmp.newFolder("presets"))
        assertEquals(listOf("default", "trong-sang", "da-dep-the"), lib.sets().map { it.id })
        val bytes = file("preset_pc.netanh.json").readBytes()
        val (a, _) = lib.import(bytes)
        val (b, _) = lib.import(bytes) // nạp lại: mã mới, tên thêm (2)
        assertEquals("Bộ của PC (2)", b[0].name)
        assertTrue(a[0].id != b[0].id)
        assertEquals(5, lib.sets().size)
        lib.setActive(b[0].id)
        assertEquals("Bộ của PC (2)", lib.active().name)
        val edited = lib.save(lib.active().copy(styles = lib.active().styles + ("man" to FaceStyle(keep = 1.0))))
        assertEquals(1.0, lib.get(edited.id).styles["man"]!!.keep, 1e-9)
        val exported = lib.export(listOf(a[0].id, "default"))
        val (sets, _) = FaceStyles.loads(exported)
        assertEquals(2, sets.size)
        lib.delete(b[0].id)
        assertEquals("default", lib.activeId())
        try { lib.delete("default"); throw AssertionError() } catch (_: PresetError) {}
        try { lib.save(FaceStyles.DEFAULT_SET); throw AssertionError() } catch (_: PresetError) {}
        assertEquals("Bocua toi.netanh.json", FaceStyles.safeFilename("Bo/cua: toi"))
    }

    // ---------- tuổi, giới tính

    @Test fun ageGenderMatchesOpenCvDnn() {
        val img = CoreTest.res("faces.png")
        val attrs = ag.classify(img, landmarks())
        @Suppress("UNCHECKED_CAST") val pm = (ref["p_male"] as List<Any?>).map { d(it) }
        @Suppress("UNCHECKED_CAST") val subj = ref["subjects"] as List<String>
        attrs.forEachIndexed { i, a ->
            println("Mặt $i: ${a.label}, nam ${"%.3f".format(a.pMale)} (PC ${"%.3f".format(pm[i])})")
            assertEquals(pm[i], a.pMale, 0.02)
            assertEquals(subj[i], a.subject)
        }
        @Suppress("UNCHECKED_CAST") val probs = (ref["age_probs"] as List<List<Any?>>)
        val p0 = probs[0].map { d(it) }
        val age = p0.indices.sumOf { p0[it] * AgeGender.AGE_BINS[it] } / p0.sum()
        assertEquals(age, attrs[0].age, 1.5)
    }

    @Test fun classifyThresholds() {
        val p = FloatArray(81); p[5] = 1f
        assertEquals("child", AgeGender.classify(p, 0.9).subject)
        val q = FloatArray(81); q[70] = 1f
        assertEquals("elder", AgeGender.classify(q, 0.1).subject)
        val r = FloatArray(81); r[30] = 1f
        assertEquals("man", AgeGender.classify(r, 0.7).subject)
        assertEquals("woman", AgeGender.classify(r, 0.3).subject)
        assertEquals("adult", AgeGender.classify(r, 0.5).subject)
    }

    @Test fun enhancerAppliesSubjectPresets() {
        val e = Enhancer(faceDetector = det, ageGender = ag)
        val img = CoreTest.res("faces.png")
        val base = Settings(upscale = 1, tone = 0.0, exposure = 0.0, phone = "off", sharpness = 0.0)
        val (off, _) = e.process(img, base.copy(subject = "off"))
        val (on, rep) = e.process(img, base)
        println(rep.notes)
        assertTrue(rep.notes.any { it.startsWith("Preset đối tượng: Nam") })
        assertTrue(Core.PSNR(off, on) < 60)
        val (forced, rep2) = e.process(img, base.copy(subject = "woman"))
        assertTrue(rep2.notes.any { it.contains("Nữ (chọn tay)") })
        assertTrue(Core.PSNR(on, forced) < 80)
        // không có model tuổi: dùng Người lớn
        val (_, rep3) = Enhancer(faceDetector = det).process(img, base)
        assertTrue(rep3.notes.any { it.contains("dùng preset Người lớn") })
    }

    @Test fun portraitKeepsLipsAndStyleWeights() {
        val sr = OrtSuperRes(File("../app/src/main/assets/models/realesr_compact_dn50.onnx").readBytes())
        val e = Enhancer(superRes = sr, faceDetector = det, ageGender = ag)
        val img = CoreTest.res("faces.png")
        val s = Preset.PORTRAIT.applyTo(Settings(upscale = 2, tone = 0.0, phone = "off"))
        val (a, rep) = e.process(img, s)
        val (b, _) = e.process(img, s.copy(keepLips = false))
        assertEquals(img.cols() * 2, a.cols())
        val lm = landmarks()[0]
        val mx = ((lm[3][0] + lm[4][0])).toInt(); val my = ((lm[3][1] + lm[4][1])).toInt() // ×2 / 2
        val dl = Mat(); Core.absdiff(a.submat(my - 6, my + 6, mx - 10, mx + 10), b.submat(my - 6, my + 6, mx - 10, mx + 10), dl)
        val far = Mat(); Core.absdiff(a.rowRange(a.rows() - 40, a.rows()), b.rowRange(b.rows() - 40, b.rows()), far)
        println("Giữ môi: lệch ở miệng ${CoreTest.mean(dl)}, xa mặt ${CoreTest.mean(far)}; ${rep.notes}")
        assertTrue(CoreTest.mean(dl) > 0.3)
        assertEquals(0.0, CoreTest.mean(far), 1e-9)
    }

    // ---------- đổi nền

    @Test fun backdropMatchesPython() {
        val img = CoreTest.res("bg_portrait.png")
        @Suppress("UNCHECKED_CAST") val r = ref["bg"] as Map<String, Any?>
        val bd = Backdrop.detect(img)!!
        @Suppress("UNCHECKED_CAST") val lab = (r["lab"] as List<Any?>).map { d(it) }
        for (i in 0 until 3) assertEquals(lab[i], bd.lab[i].toDouble(), 1e-3)
        assertEquals(d(r["spread"]), bd.spread, 1e-3)
        assertEquals(d(r["uniform"]), bd.uniform, 1e-9)
        val alpha = Backdrop.alphaMatte(img, bd)
        val a8 = Mat(); alpha.convertTo(a8, CvType.CV_8U, 255.0)
        val pa = Core.PSNR(a8, Imgcodecs.imread(file("expected_bg_alpha.png").path, Imgcodecs.IMREAD_GRAYSCALE))
        val (out, note) = Backdrop.replace(img, intArrayOf(255, 255, 255), bd)
        val p = CoreTest.psnr(out, CoreTest.res("expected_bg_white.png"))
        println("Đổi nền khớp Python: alpha $pa dB, ảnh $p dB ($note)")
        assertTrue("alpha $pa", pa > 40)
        assertTrue("ảnh $p", p > 40)
        assertEquals(r["note"], note)
        // ảnh không có phông trơn: giữ nguyên, nói rõ lý do
        assertEquals(r["faces_detect"], Backdrop.detect(CoreTest.res("faces.png")) != null)
        val faces = CoreTest.res("faces.png")
        val (same, why) = Backdrop.replace(faces, intArrayOf(255, 255, 255))
        assertSame(faces, same)
        assertTrue(why.startsWith("Không đổi nền"))
        assertEquals("4386DB", Backdrop.toHex(Backdrop.parseHex("#4386db")!!))
        assertEquals(null, Backdrop.parseHex("xanh"))
    }

    @Test fun enhancerChangesBackground() {
        val img = CoreTest.res("bg_portrait.png")
        val (out, rep) = Enhancer().process(img, Settings(upscale = 1, tone = 0.0, bgColor = listOf(255, 255, 255)))
        assertTrue(rep.notes.any { it.startsWith("Đã đổi màu nền") })
        val corner = Core.mean(out.submat(0, 20, 0, 20)).`val`
        assertTrue(corner.take(3).all { it > 250 })
    }

    // ---------- khôi phục ảnh cũ

    @Test fun restoreSpecksAndFadeMatchPython() {
        val old = CoreTest.res("old_photo.png")
        @Suppress("UNCHECKED_CAST") val r = ref["restore"] as Map<String, Any?>
        val m = Restore.speckMask(old)
        val py = Imgcodecs.imread(file("expected_speck.png").path, Imgcodecs.IMREAD_GRAYSCALE)
        val m255 = Mat(); Core.multiply(m, org.opencv.core.Scalar(255.0), m255)
        val inter = Mat(); Core.bitwise_and(m255, py, inter)
        val uni = Mat(); Core.bitwise_or(m255, py, uni)
        val iou = Core.countNonZero(inter).toDouble() / Core.countNonZero(uni)
        println("Đốm bụi: IoU với Python $iou, Kotlin ${Core.countNonZero(m)} điểm")
        assertTrue("IoU $iou", iou > 0.97)
        val (f, note) = Restore.fade(old)
        val p = CoreTest.psnr(f, CoreTest.res("expected_fade.png"))
        val (g, noteG) = Restore.fade(CoreTest.res("old_gray.png"))
        val pg = CoreTest.psnr(g, CoreTest.res("expected_fade_gray.png"))
        println("Màu phai khớp Python: $p dB ($note); đen trắng $pg dB")
        assertTrue("màu $p", p > 45)
        assertTrue("đen trắng $pg", pg > 45)
        assertEquals(r["fade_note"], note)
        assertEquals(r["fade_gray_note"], noteG)
        assertEquals(r["mono_old"], Restore.isMono(old))
        assertEquals(r["mono_gray"], Restore.isMono(CoreTest.res("old_gray.png")))
    }

    /** Ảnh màu nhạt (chụp thiếu sáng, tường xám, da nhợt) trước đây bị coi là đen trắng và ép thành xám hoàn toàn. */
    private fun desaturate(img: Mat, k: Double): Mat {
        val hsv = Mat(); org.opencv.imgproc.Imgproc.cvtColor(img, hsv, org.opencv.imgproc.Imgproc.COLOR_BGR2HSV)
        val ch = ArrayList<Mat>(); Core.split(hsv, ch); hsv.release()
        ch[1].convertTo(ch[1], org.opencv.core.CvType.CV_8U, k)
        val m = Mat(); Core.merge(ch, m); ch.forEach { it.release() }
        val out = Mat(); org.opencv.imgproc.Imgproc.cvtColor(m, out, org.opencv.imgproc.Imgproc.COLOR_HSV2BGR); m.release()
        return out
    }

    private fun chroma(img: Mat): Double = Restore.monoSpread(img)

    @Test fun fadeKeepsColourOfPaleColourPhoto() {
        val src = CoreTest.res("faces.png")
        var tested = 0
        for (k in doubleArrayOf(0.4, 0.3, 0.25, 0.2)) {
            val pale = desaturate(src, k)
            val before = chroma(pale)
            if (before !in 7.0..21.0) continue // chỉ xét ảnh màu nhạt nằm trong vùng từng bị ép xám
            val (out, _) = Restore.fade(pale)
            val after = chroma(out)
            println("Màu nhạt k=$k: độ lệch màu trước ${"%.1f".format(before)}, sau phục hồi ${"%.1f".format(after)}")
            assertTrue("ảnh màu nhạt bị mất màu: $before → $after", after > 0.5 * before)
            tested++
        }
        assertTrue("không dựng được ảnh màu nhạt để thử", tested > 0)
    }

    @Test fun fadeStillFlattensTrueBlackAndWhite() {
        val g = CoreTest.res("old_gray.png")
        val (out, note) = Restore.fade(g)
        assertTrue(note, note.startsWith("ảnh đen trắng"))
        assertTrue(chroma(out) < Restore.MONO_SURE)
    }

    @Test fun restoreRotatesAndCleans() {
        val img = CoreTest.res("faces.png")
        val rot = Mat(); Core.rotate(img, rot, Core.ROTATE_90_COUNTERCLOCKWISE)
        val (back, deg) = Restore.autoRotate(rot, det)
        assertEquals(90, deg)
        assertEquals(img.cols(), back.cols())
        assertSame(img, Restore.autoRotate(img, det).first)
        val old = CoreTest.res("old_photo.png")
        val notes = mutableListOf<String>()
        val out = Restore.run(old, 1.0, 1.0, true, det, notes)
        assertNotSame(old, out)
        println(notes)
        assertTrue(notes.any { it.startsWith("Vá đốm bụi") })
        assertTrue(notes.any { it.startsWith("Màu phai") })
        assertFalse(notes.any { it.startsWith("Đã xoay") })
        // vá xong thì gần như không còn đốm
        val left = Core.countNonZero(Restore.speckMask(Restore.inpaint(old, Restore.speckMask(old))))
        assertTrue("còn $left", left < 0.4 * Core.countNonZero(Restore.speckMask(old)))
        val s = Preset.RESTORE.applyTo(Settings())
        assertTrue(s.restoring && s.mode == Mode.PORTRAIT && s.wb == 0.0)
    }

    // ---------- cân bằng trắng lấy da làm mốc

    @Test fun whiteBalanceProtectsSkin() {
        @Suppress("UNCHECKED_CAST") val r = ref["skinref"] as Map<String, Map<String, Any?>>
        val boxes = WbTest.boxes()
        for (name in listOf("blue", "purple")) {
            val x = CoreTest.res("${name}_faces.png")
            val (out, notes) = Wb.correct(x, 0.8, 0.0, 0.0, boxes)
            val p = CoreTest.psnr(out, CoreTest.res("expected_wb_$name.png"))
            println("Cân bằng trắng giữ da ($name): $p dB; $notes")
            assertEquals(r[name]!!["notes"], notes)
            assertTrue("$name $p", p > 40)
        }
    }

    // ---------- gửi tuỳ chọn mới lên máy chủ

    @Test fun remoteExtraParams() {
        val e = vn.netanh.core.remote.RemoteClient.extraParams(
            Preset.RESTORE.applyTo(Settings(bgColor = listOf(219, 134, 67), subject = "woman")), "{\"woman\":{}}")
        assertEquals(mapOf("restore" to "1", "bg" to "4386DB", "subject" to "woman", "styles" to "{\"woman\":{}}"), e)
        assertEquals(mapOf("subject" to "off"), vn.netanh.core.remote.RemoteClient.extraParams(Settings(subject = "off"), "{}"))
        val js = FaceStyles.stylesJson(FaceStyles.DEFAULT_SET)
        assertTrue(js.startsWith("{\"child\":{\"keep\":0.3,"))
    }
}
