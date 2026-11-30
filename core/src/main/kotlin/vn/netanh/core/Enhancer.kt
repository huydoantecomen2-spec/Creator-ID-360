package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

class CancelledException : RuntimeException("Đã huỷ")

/** Cờ huỷ dùng chung giữa luồng giao diện và luồng xử lý. */
class CancelToken {
    @Volatile var cancelled = false
        private set

    fun cancel() { cancelled = true }
    fun check() { if (cancelled) throw CancelledException() }
}

data class Report(
    val modeUsed: Mode,
    val scale: Double,
    val width: Int,
    val height: Int,
    val millis: Long,
    val notes: List<String>,
) {
    fun summary(): String = buildString {
        append("${modeUsed.label} · ${width}×$height · ${"%.1f".format(millis / 1000.0)} giây")
        if (notes.isNotEmpty()) append(" · ").append(notes.joinToString("; "))
    }
}

/**
 * Bộ xử lý chạy hoàn toàn trên máy: cổ điển, và phóng to AI khi có [superRes]. Giới hạn cho điện thoại:
 * ảnh vào lớn hơn [maxInputSide] được thu nhỏ; hệ số phóng được giảm để cạnh dài kết quả không quá [maxOutputSide].
 */
/** Cạnh dài tối đa của ảnh đưa vào mạng AI ở chế độ Chân dung AI trên điện thoại (tốc độ). */
const val PORTRAIT_SR_SIDE = 1600

class Enhancer(
    private val maxInputSide: Int = Thresholds.MAX_SIDE,
    private val maxOutputSide: Int = 4096,
    /** Mạng phóng to AI (Real-ESRGAN compact). null = chỉ có xử lý cổ điển. */
    var superRes: SuperResNet? = null,
    /** Bản khử nhiễu mạnh (trộn trọng số 100 %), dùng cho Ảnh cũ; null thì dùng [superRes]. */
    var superResStrong: SuperResNet? = null,
    /** Dò mặt để giữ nét mặt khi khử mờ AI (chưa có GFPGAN). null = không bảo vệ mặt. */
    var faceDetector: FaceDetector? = null,
    /** Đoán tuổi, giới tính để tự chọn preset đối tượng. null = mọi mặt dùng kiểu "Người lớn". */
    var ageGender: AgeGender? = null,
) {
    /** Chế độ dùng được với các model đang có. Chân dung AI trên Android = Real-ESRGAN compact + giữ nét mặt (chưa có GFPGAN). */
    fun available(m: Mode): Boolean = !m.needsAi || (m == Mode.UPSCALE && superRes != null) ||
        (m == Mode.PORTRAIT && superRes != null && faceDetector != null)

    fun process(
        input: Mat,
        settings: Settings,
        cancel: CancelToken = CancelToken(),
        say: (String) -> Unit = {},
    ): Pair<Mat, Report> {
        val t0 = System.currentTimeMillis()
        val notes = mutableListOf<String>()
        var img = input
        val side = max(img.cols(), img.rows())
        if (side > maxInputSide) {
            img = Classic.resize(img, maxInputSide.toDouble() / side, Imgproc.INTER_AREA)
            notes += "Ảnh lớn hơn $maxInputSide px nên đã thu nhỏ trước khi xử lý"
        }
        cancel.check()
        var sceneDone = false
        if (settings.restoring) {
            val r = try { Restore.run(img, settings.repair, settings.fade, settings.autoRotate, faceDetector, notes,
                cancel::check, say, settings.sceneVivid) { sceneDone = true } } catch (e: Throwable) { if (img !== input) img.release(); throw e }
            if (r !== img && img !== input) img.release()
            img = r
        }
        cancel.check()
        // hình đồ hoạ xét trên ảnh vào: ảnh sau phóng to AI có thêm màu trung gian nên logo không còn bị nhận ra
        val graphic = if (settings.tone > 0) Tone.isGraphic(img) else null
        // sửa phơi sáng + bộ lọc theo hãng (ám màu, tông da) trước mọi bước khác (làm nét, AI thấy sáng, màu đã đúng)
        val (fixed, s, faces) = try { fixColor(img, settings, notes, say) } catch (e: Throwable) { if (img !== input) img.release(); throw e }
        if (fixed !== img && img !== input) img.release()
        img = fixed
        val baseCols = img.cols() // mặt dò ở cỡ này, trước khi phóng
        // preset theo đối tượng: kiểu mặt cho từng mặt (đoán tuổi, giới tính trên ảnh đã sửa màu, cỡ gốc)
        val styled = try { faceStylesFor(img, s, faces, notes) } catch (e: Throwable) { if (img !== input) img.release(); throw e }
        val curSide = max(img.cols(), img.rows())
        val want = if (s.upscale <= 0) autoUpscale(img.cols(), img.rows()) else s.upscale
        if (s.upscale <= 0 && want == 4) notes += "Ảnh nhỏ (${img.cols()}×${img.rows()} px): phóng 4× để ảnh ra đủ lớn"
        var scale = want.toDouble().coerceAtLeast(1.0)
        if (curSide * scale > maxOutputSide) {
            scale = max(1.0, min(scale, maxOutputSide.toDouble() / curSide))
            notes += "Giảm hệ số phóng còn ${"%.2f".format(scale)}× để ảnh ra không quá $maxOutputSide px"
        }

        var mode = s.mode
        if (!available(mode)) {
            notes += "${mode.label} cần AI, có ở bản sau: đã dùng Cải thiện nhanh"
            mode = Mode.QUICK
        }
        cancel.check()
        val sr = superRes

        val out = try {
            when {
                mode == Mode.UPSCALE && sr != null -> aiUpscale(img, s, scale, sr, cancel, say, notes, styled = styled)
                mode == Mode.PORTRAIT && sr != null -> aiUpscale(img, s, scale, sr, cancel, say, notes, portrait = true,
                    styled = styled)
                mode == Mode.OLD && sr != null -> {
                    // như bản PC: làm sạch ảnh cũ ở kích thước gốc rồi mới phóng bằng AI
                    say("Đang làm sạch ảnh cũ…")
                    val h = s.nlmH ?: (Classic.autoDenoiseH(img) + 2)
                    val clean = Classic.quickEnhance(img, 1.0, h, max(s.claheClip, 1.5), 0.0, s.brightness, s.lowLight,
                        cancel::check, say, haloLimit = true)
                    try { aiUpscale(clean, s.copy(lowLight = false, brightness = 0.0), scale, superResStrong ?: sr, cancel, say, notes) }
                    finally { if (clean !== img) clean.release() }
                }
                mode == Mode.OLD -> {
                    // ảnh cũ: khử nhiễu mạnh hơn mức ước lượng, luôn có tương phản cục bộ
                    val h = s.nlmH ?: (Classic.autoDenoiseH(img) + 2)
                    Classic.quickEnhance(img, scale, h, max(s.claheClip, 1.5), s.unsharpAmount, s.brightness,
                        s.lowLight, cancel::check, say, haloLimit = true)
                }
                else -> Classic.quickEnhance(img, scale, s.nlmH, s.claheClip, s.unsharpAmount, s.brightness,
                    s.lowLight, cancel::check, say, haloLimit = true)
            }
        } catch (e: Throwable) {
            if (img !== input) img.release()
            throw e
        }
        try { cancel.check() } catch (e: Throwable) { out.release(); if (img !== input) img.release(); throw e }
        // phần da, màu của kiểu mặt (mịn, bóng, sáng, hồng hào) trên ảnh ra, như _style_only bản PC
        if (styled.isNotEmpty()) {
            val k = out.cols().toDouble() / baseCols
            val lms = styled.map { (f, _) -> Array(5) { j -> doubleArrayOf(f.landmarks[j][0] * k, f.landmarks[j][1] * k) } }
            if (styled.any { it.second?.touchesSkin == true }) say("Đang áp preset đối tượng…")
            try { FaceStyles.applyToImage(out, lms, styled.map { it.second }, cancel::check) }
            catch (e: Throwable) { out.release(); if (img !== input) img.release(); throw e }
        }
        // trộn với ảnh đã sửa màu (như bản PC): Cường độ chung chỉ giảm phần làm nét, không giảm phần sửa màu
        var res = Classic.blendStrength(img, out, s.strength)
        if (res !== out) out.release()
        if (img !== input && img !== res) img.release()
        if (s.color > 0 || s.gloss > 0) {
            say("Đang tăng màu và độ bóng…")
            val c = Color.enhance(res, s.color, s.gloss)
            if (c !== res) res.release()
            res = c
        }
        if (s.tone > 0) {
            say("Đang chỉnh tông tươi sáng…")
            val k = res.cols().toDouble() / baseCols
            val boxes = faces.map { f -> val b = f.box; doubleArrayOf(b[0] * k, b[1] * k, b[2] * k, b[3] * k) }
            val (t, note) = Tone.brightClear(res, s.tone, boxes, graphic)
            if (t !== res) res.release()
            res = t
            if (note.isNotEmpty()) notes += note
        }
        // khử bóng da, tông mẫu (sau tông tươi sáng, đo màu da trên ảnh đã sáng), bước cuối màu cảnh; trước đổi nền
        if (s.deshine > 0 || (s.look != null && s.lookAmount > 0)) {
            val k = res.cols().toDouble() / baseCols
            val sel = selectFaces(faces.map { it.copy() }, s.maxFaces).filter { it.ok && it.width >= Thresholds.MIN_FACE_PX }
            val lms = sel.map { f -> Array(5) { j -> doubleArrayOf(f.landmarks[j][0] * k, f.landmarks[j][1] * k) } }
            if (s.deshine > 0 && sel.isNotEmpty()) {
                cancel.check()
                say("Đang khử bóng da…")
                val amounts = sel.map { f ->
                    val st = styled.minByOrNull { (g, _) -> dist2(g.box, f.box) }?.takeIf { (g, _) ->
                        dist2(g.box, f.box) < (0.5 * f.width).let { it * it } }?.second
                    (s.deshine + (st?.matte ?: 0.0)).coerceIn(0.0, 1.0)
                }
                try {
                    val (n, frac) = Deshine.applyToImage(res, lms, sel.map { it.width * k }, amounts, cancel::check)
                    if (n > 0) notes += "Khử bóng da $n khuôn mặt (vùng bóng ~${Math.round(frac * 100)} % da mặt)"
                } catch (e: CancelledException) { res.release(); throw e } catch (e: Exception) {
                    notes += "Không khử bóng được (${e.javaClass.simpleName})"
                }
            }
            val lk = s.look
            if (lk != null && s.lookAmount > 0) {
                cancel.check()
                say("Đang áp tông mẫu…")
                try {
                    val (t, note) = LookTone.applyToImage(res, lms, lk, s.lookAmount)
                    if (t !== res) res.release()
                    res = t
                    if (note.isNotEmpty()) notes += note
                } catch (e: Exception) { // không để lỗi tông mẫu làm mất cả kết quả
                    notes += "Không áp được tông mẫu (${e.javaClass.simpleName})"
                }
            }
        }
        if (sceneDone && s.sceneVivid > 0) {
            cancel.check()
            say("Đang hoàn thiện màu cảnh…")
            val f = Scene.finish(res, s.sceneVivid)
            if (f !== res) res.release()
            res = f
        }
        s.bgColor?.let { c ->
            cancel.check()
            say("Đang đổi màu nền…")
            val (b, note) = try { Backdrop.replace(res, c.toIntArray()) } catch (e: Exception) {
                res to "Không đổi được nền (${e.javaClass.simpleName})"
            }
            if (b !== res) res.release()
            res = b
            notes += note
        }
        return res to Report(mode, scale, res.cols(), res.rows(), System.currentTimeMillis() - t0, notes)
    }

    /**
     * Tông mẫu trên ảnh đã xong (ảnh máy tính trả về: máy chủ PC chưa nhận tông mẫu): dò mặt trên [img] rồi áp
     * [Settings.look]. Trả ảnh mới hoặc chính [img].
     */
    fun localLook(img: Mat, s: Settings, notes: MutableList<String>): Mat {
        val lk = s.look ?: return img
        if (s.lookAmount <= 0) return img
        val faces = runCatching { faceDetector?.detect(img) }.getOrNull().orEmpty()
        val sel = selectFaces(faces, s.maxFaces).filter { it.ok && it.width >= Thresholds.MIN_FACE_PX }
        val (t, note) = LookTone.applyToImage(img, sel.map { it.landmarks }, lk, s.lookAmount)
        if (note.isNotEmpty()) notes += "$note (trên điện thoại)"
        return t
    }

    /**
     * Làm đẹp da ([Skin]: mịn, mụn, nám, tàn nhang, sẹo, quầng thâm) ngay trên điện thoại, mọi mặt dò được (tối đa
     * [Settings.maxFaces]). [amounts] khoá theo [Skin.SLIDERS], 0..1. Trả (ảnh mới hoặc chính [img], số mặt đã làm).
     * Không dò được mặt thì trả [img] và ghi vào [notes].
     */
    fun localSkin(img: Mat, amounts: Map<String, Double>, maxFaces: Int, notes: MutableList<String>, check: () -> Unit = {}): Pair<Mat, Int> {
        if (Skin.SLIDERS.none { (amounts[it] ?: 0.0) > 1e-3 }) return img to 0
        val faces = runCatching { faceDetector?.detect(img) }.getOrNull().orEmpty()
        val sel = selectFaces(faces, maxFaces).filter { it.ok && it.width >= Thresholds.MIN_FACE_PX }
        if (sel.isEmpty()) { notes += "Không dò được khuôn mặt đủ lớn: chưa làm đẹp da"; return img to 0 }
        val out = img.clone()
        val n = try { Skin.applyToImage(out, sel.map { it.landmarks }, sel.map { it.width }, sel.map { amounts }, check) }
        catch (e: Throwable) { out.release(); throw e }
        if (n == 0) { out.release(); return img to 0 }
        notes += "Làm đẹp da $n khuôn mặt (trên điện thoại)"
        return out to n
    }

    /**
     * Sửa phơi sáng ([Exposure]: ảnh quá tối, quá sáng, ngược sáng), rồi bộ lọc theo hãng ([Phone]): cân bằng trắng + sửa
     * tông da trong vùng mặt + bão hoà; độ nét nhân hệ số của hãng. Mặt (nếu có bộ dò) là mốc sáng cho sửa phơi sáng và
     * được bỏ khỏi ước lượng ám màu vì da vốn ấm. Trả (ảnh, thông số đã chỉnh độ nét, khung mặt dò được).
     */
    private fun fixColor(img: Mat, s: Settings, notes: MutableList<String>, say: (String) -> Unit):
        Triple<Mat, Settings, List<Face>> {
        val prof = Phone.profile(s.phone)
        val w = if (s.wb < 0) prof.wb else s.wb
        val sk = if (s.skinTone < 0) prof.skin else s.skinTone
        val expo = if (s.lowLight) 0.0 else s.exposure // Retinex đã làm sáng: không làm hai lần
        fun detect(x: Mat) = runCatching { faceDetector?.detect(x) }.getOrNull().orEmpty()
        var faces = if (w > 1e-3 || sk > 1e-3 || expo > 0 || s.subject != "off") detect(img) else emptyList()
        var lit = img
        if (expo > 0) {
            val p = Exposure.plan(img, faces.map { it.box }, expo)
            if (p.kind.isNotEmpty()) {
                say("Đang sửa sáng…")
                lit = Exposure.apply(img, p)
                notes += p.note
                // mặt quá tối có thể chưa dò ra: dò lại trên ảnh đã làm sáng (cho phần sửa da)
                if (p.kind == "tối" && p.gain >= 1.5 && faces.isEmpty() && faceDetector != null) faces = detect(lit)
            }
        }
        if (w > 1e-3 || sk > 1e-3 || abs(prof.sat) > 1e-3) say("Đang cân bằng màu…")
        val (out, n) = try { Wb.correct(lit, w, sk, if (s.wb != 0.0) prof.sat else 0.0, faces.map { it.box }) }
        catch (e: Throwable) { if (lit !== img) lit.release(); throw e }
        if (out !== lit && lit !== img) lit.release()
        notes += n
        val s2 = if (abs(prof.sharpen - 1.0) > 1e-3) s.copy(sharpness = (s.sharpness * prof.sharpen).coerceIn(0.0, 1.0)) else s
        return Triple(out, s2, faces)
    }

    /** Phóng to AI như chế độ upscale bản PC: sáng/Retinex → Real-ESRGAN → làm nét nhẹ (0,4 lần mức cổ điển). */
    private fun aiUpscale(img: Mat, s: Settings, scale: Double, sr: SuperResNet, cancel: CancelToken, say: (String) -> Unit,
                          notes: MutableList<String>, portrait: Boolean = false,
                          styled: List<Pair<Face, FaceStyle?>> = emptyList()): Mat {
        // ảnh đã chỉnh sáng, cỡ gốc: nền cho mạng phóng to và cho phần giữ mặt (giữ mặt từ ảnh chưa làm sáng thì mặt
        // tối hơn cả ảnh khi bật Retinex)
        var lit = img
        if (s.lowLight) lit = Classic.retinexL(lit)
        val b = Classic.brightness(lit, s.brightness)
        if (b !== lit && lit !== img) lit.release()
        lit = b
        try {
            cancel.check()
            // khử mờ: ảnh mờ d lần chỉ có chi tiết của ảnh nhỏ hơn d lần → thu nhỏ trước, để mạng 4× vẽ lại chi tiết
            var d = if (s.deblur < 0) Classic.blurFactor(lit) else max(1.0, s.deblur)
            // Chân dung AI trên điện thoại: ảnh vào mạng tối đa PORTRAIT_SR_SIDE px để chạy trong khoảng nửa phút
            val side = max(lit.cols(), lit.rows())
            if (portrait && side / d > PORTRAIT_SR_SIDE) d = side.toDouble() / PORTRAIT_SR_SIDE
            var pre = lit
            if (d > 1.0) {
                pre = Classic.resize(lit, 1.0 / d, Imgproc.INTER_AREA)
                if (!portrait || Classic.blurFactor(lit) > 1.0) notes += "Ảnh mờ khoảng ${"%.1f".format(d)} lần: khử mờ bằng AI"
            }
            say("Đang phóng to bằng ${sr.name}…")
            val bg = try { SuperRes.upscale(pre, sr, scale * d, check = cancel::check, say = say,
                outSize = Size((img.cols() * scale).roundToInt().toDouble(), (img.rows() * scale).roundToInt().toDouble())) }
            finally { if (pre !== lit) pre.release() }
            val sh = Classic.unsharp(bg, 0.4 * s.unsharpAmount, 1.0)
            val out = Classic.limitOvershoot(sh, bg)
            if (sh !== bg && sh !== out) sh.release()
            if (out !== bg) bg.release()
            val faces = if (d > 1.0 || portrait) runCatching { faceDetector?.detect(lit) }.getOrNull().orEmpty()
                .filter { it.width >= Thresholds.MIN_FACE_PX } else emptyList()
            if (faces.isNotEmpty()) {
                notes += "Giữ nét mặt của ${faces.size} khuôn mặt"
                // chân dung: AI phần lớn hơn trên mặt (như Rõ nét tối đa), nhưng vẫn giữ nét người từ ảnh gốc
                val wAi = if (portrait) max(s.faceAi, 0.5) else s.faceAi
                val wDet = s.detailAi ?: wAi
                // kiểu mặt của mặt gần nhất trong danh sách đã đoán đối tượng (cùng ảnh, toạ độ lệch nhỏ sau sửa sáng)
                val st = faces.map { f -> styled.minByOrNull { (g, _) -> dist2(g.box, f.box) }?.takeIf { (g, _) ->
                    dist2(g.box, f.box) < (0.5 * f.width).let { it * it } }?.second }
                if (styled.any { it.second?.let { x -> x.keep > 1e-3 || kotlin.math.abs(x.detail) > 1e-3 } == true }) {
                    notes += "Preset đối tượng: chỉnh phần giữ nét thật, ngũ quan theo từng mặt"
                }
                protectFaces(out, lit, faces, wAi, wDet, st, keepLips = portrait && s.keepLips)
            }
            return out
        } finally {
            if (lit !== img) lit.release()
        }
    }

    /**
     * Vùng mặt (hình tròn bán kính 0,75 cạnh khung, viền mờ) trộn lại với ảnh gốc phóng bicubic: mạng phóng to chung
     * vẽ lại mặt theo kiểu "trung bình" làm lệch nét người. Đo trên tools/blur_bench.py: w_ai 0,5 cho IDS 0,786
     * (gốc 0,792, không bảo vệ 0,748) mà SSIM vẫn cao nhất. Sửa [out] tại chỗ.
     */
    internal fun protectFaces(out: Mat, src: Mat, faces: List<Face>, wAi: Double, wDet: Double = wAi,
                              styles: List<FaceStyle?> = emptyList(), keepLips: Boolean = false) {
        val k = out.cols().toDouble() / src.cols()
        val mask = Mat.zeros(out.size(), CvType.CV_32F)
        val custom = keepLips || abs(wDet - wAi) > 1e-6 || styles.any { it != null && !it.isNeutral }
        if (!custom) { // như các bản trước: một mặt nạ chung, trộn đều phần AI
            var area = 0.0
            for (f in faces) {
                val cx = (f.box[0] + f.box[2]) / 2 * k; val cy = (f.box[1] + f.box[3]) / 2 * k
                val r = 0.75 * max(f.box[2] - f.box[0], f.box[3] - f.box[1]) * k
                Imgproc.circle(mask, Point(cx, cy), r.roundToInt(), Scalar(1.0), -1)
                area += Math.PI * r * r
            }
            Imgproc.GaussianBlur(mask, mask, Size(0.0, 0.0), max(3.0, 0.15 * sqrt(area)))
            Core.multiply(mask, Scalar(1 - wAi), mask)
        } else {
            // từng mặt: phần giữ ảnh gốc = (1 − AI da) trên da, (1 − AI ngũ quan) ở mắt, lông mày; lấy lớn nhất giữa các mặt
            faces.forEachIndexed { i, f ->
                val (ws, wd) = FaceStyles.faceWeights(wAi, wDet, styles.getOrNull(i))
                val cx = (f.box[0] + f.box[2]) / 2 * k; val cy = (f.box[1] + f.box[3]) / 2 * k
                val r = 0.75 * max(f.box[2] - f.box[0], f.box[3] - f.box[1]) * k
                val sig = max(3.0, 0.15 * sqrt(Math.PI * r * r))
                val roi = clipRect(cx - r - 3 * sig, cy - r - 3 * sig, cx + r + 3 * sig, cy + r + 3 * sig, out.cols(), out.rows())
                    ?: return@forEachIndexed
                val c = Mat.zeros(roi.height, roi.width, CvType.CV_32F)
                Imgproc.circle(c, Point(cx - roi.x, cy - roi.y), r.roundToInt(), Scalar(1.0), -1)
                Imgproc.GaussianBlur(c, c, Size(0.0, 0.0), sig)
                val feat = Mat.zeros(roi.height, roi.width, CvType.CV_32F)
                val lm = f.landmarks
                val eye = hypot(lm[1][0] - lm[0][0], lm[1][1] - lm[0][1]) * k
                for (j in 0..1) { // mắt + lông mày
                    Imgproc.ellipse(feat, Point(lm[j][0] * k - roi.x, lm[j][1] * k - roi.y - 0.15 * eye),
                        Size(0.42 * eye, 0.36 * eye), 0.0, 0.0, 360.0, Scalar(1.0), -1)
                }
                Imgproc.GaussianBlur(feat, feat, Size(0.0, 0.0), max(1.5, 0.08 * eye))
                // keep = c·((1 − feat)·(1 − ws) + feat·(1 − wd))
                val keepM = Mat(); Core.multiply(feat, Scalar(ws - wd), keepM); Core.add(keepM, Scalar(1 - ws), keepM)
                Core.multiply(keepM, c, keepM)
                val sub = mask.submat(roi); Core.max(sub, keepM, sub)
                listOf(c, feat, keepM).forEach { it.release() }
            }
        }
        val base = Mat(); Imgproc.resize(src, base, out.size(), 0.0, 0.0, Imgproc.INTER_CUBIC)
        val m3 = Mat(); Core.merge(listOf(mask, mask, mask), m3); mask.release()
        val o = Mat(); out.convertTo(o, CvType.CV_32FC3)
        val b = Mat(); base.convertTo(b, CvType.CV_32FC3); base.release()
        val ai = if (keepLips) o.clone() else null
        val bf = if (keepLips) b.clone() else null
        Core.subtract(b, o, b); Core.multiply(b, m3, b); Core.add(o, b, o)
        if (ai != null && bf != null) {
            for (f in faces) keepLipsAt(o, ai, bf, f, k)
            ai.release(); bf.release()
        }
        o.convertTo(out, CvType.CV_8UC3)
        listOf(m3, o, b).forEach { it.release() }
    }

    /**
     * Giữ dáng và màu môi của ảnh gốc (như keep_lips bản PC 0.8.1): vùng môi (elip quanh hai khoé miệng) lấy từ ảnh gốc
     * phóng bicubic làm nét bằng unsharp, chỉ cộng vân rất mịn (σ 1,5 px) của bản AI; viền vùng môi làm mềm. Sửa [o].
     */
    private companion object {
        // Vùng "giữ môi gốc": nửa cao 0,42 → 0,26 độ rộng miệng (0.11.1). Vùng cao quá phủ cả da giữa mũi và môi; unsharp trên
        // đó làm bóng mờ, lông tơ nhạt ở môi trên thành "ria" đậm dù ảnh gốc không có (ảnh thẻ 4981, mức 4).
        const val LIPS_HALF_W = 0.62
        const val LIPS_HALF_H = 0.26
        const val LIPS_SHARP = 1.5 // unsharp trên môi gốc: 1,8 → 1,5 (cộng 0,5 vân mịn từ AI như trước)
    }

    private fun keepLipsAt(o: Mat, ai: Mat, base: Mat, f: Face, k: Double) {
        val lm = f.landmarks
        val mw = hypot(lm[4][0] - lm[3][0], lm[4][1] - lm[3][1]) * k
        if (mw < 8) return
        val eye = hypot(lm[1][0] - lm[0][0], lm[1][1] - lm[0][1]) * k
        val px = eye / 126.0 // 1 px của mặt căn 512 (FFHQ: hai mắt cách 126 px) ở cỡ ảnh ra
        val cx = (lm[3][0] + lm[4][0]) / 2 * k; val cy = (lm[3][1] + lm[4][1]) / 2 * k
        val sig = max(1.5, 4.0 * px)
        val roi = clipRect(cx - mw - 3 * sig, cy - mw - 3 * sig, cx + mw + 3 * sig, cy + mw + 3 * sig, o.cols(), o.rows()) ?: return
        val m = Mat.zeros(roi.height, roi.width, CvType.CV_32F)
        val ang = Math.toDegrees(kotlin.math.atan2(lm[4][1] - lm[3][1], lm[4][0] - lm[3][0]))
        Imgproc.ellipse(m, Point(cx - roi.x, cy - roi.y), Size(LIPS_HALF_W * mw, LIPS_HALF_H * mw), ang, 0.0, 360.0, Scalar(1.0), -1)
        Imgproc.GaussianBlur(m, m, Size(0.0, 0.0), sig)
        val fo = base.submat(roi)
        val g = Mat(); Imgproc.GaussianBlur(fo, g, Size(0.0, 0.0), max(0.8, 2.0 * px))
        val sharp = Mat(); Core.addWeighted(fo, LIPS_SHARP, g, 1.0 - LIPS_SHARP, 0.0, sharp); g.release()
        val aiSub = ai.submat(roi)
        val ga = Mat(); Imgproc.GaussianBlur(aiSub, ga, Size(0.0, 0.0), max(0.8, 1.5 * px))
        val fine = Mat(); Core.subtract(aiSub, ga, fine); ga.release()
        Core.scaleAdd(fine, 0.5, sharp, sharp); fine.release()
        val m3 = Mat(); Core.merge(listOf(m, m, m), m3); m.release()
        val oSub = o.submat(roi)
        Core.subtract(sharp, oSub, sharp); Core.multiply(sharp, m3, sharp); Core.add(oSub, sharp, oSub)
        listOf(sharp, m3).forEach { it.release() }
    }

    private fun clipRect(x0: Double, y0: Double, x1: Double, y1: Double, w: Int, h: Int): org.opencv.core.Rect? {
        val a = x0.toInt().coerceIn(0, w); val b = y0.toInt().coerceIn(0, h)
        val c = kotlin.math.ceil(x1).toInt().coerceIn(0, w); val d = kotlin.math.ceil(y1).toInt().coerceIn(0, h)
        return if (c - a < 2 || d - b < 2) null else org.opencv.core.Rect(a, b, c - a, d - b)
    }

    private fun dist2(a: DoubleArray, b: DoubleArray): Double {
        val dx = (a[0] + a[2] - b[0] - b[2]) / 2; val dy = (a[1] + a[3] - b[1] - b[3]) / 2
        return dx * dx + dy * dy
    }

    /**
     * Mặt nào áp kiểu nào ([Settings.subject], [Settings.faceStyles]): mặt hợp lệ (đủ lớn, không nghiêng quá), tối đa
     * [Settings.maxFaces] mặt lớn nhất; "auto" thì đoán tuổi, giới tính. Trả rỗng nếu tắt hoặc không có mặt.
     */
    private fun faceStylesFor(img: Mat, s: Settings, faces: List<Face>, notes: MutableList<String>): List<Pair<Face, FaceStyle?>> {
        if (s.subject == "off" || faces.isEmpty()) return emptyList()
        val sel = selectFaces(faces.map { it.copy() }, s.maxFaces).filter { it.ok }
        if (sel.isEmpty()) return emptyList()
        val set = s.faceStyles ?: FaceStyles.DEFAULT_SET.styles
        fun styleOf(subj: String) = set[subj] ?: set["adult"] ?: FaceStyle()
        val subjects: List<String>
        if (s.subject != "auto") {
            subjects = List(sel.size) { s.subject }
            notes += "Preset đối tượng: ${FaceStyles.SUBJECTS[s.subject] ?: s.subject} (chọn tay) cho ${sel.size} mặt"
        } else {
            val ag = ageGender
            val attrs = if (ag == null) null else try { ag.classify(img, sel.map { it.landmarks }) } catch (e: Exception) { null }
            if (attrs == null) {
                subjects = List(sel.size) { "adult" }
                notes += "Không đoán được tuổi, giới tính: dùng preset Người lớn"
            } else {
                subjects = attrs.map { it.subject }
                notes += "Preset đối tượng: " + attrs.joinToString(", ") { it.label }
            }
        }
        return sel.zip(subjects.map { styleOf(it) })
    }
}
