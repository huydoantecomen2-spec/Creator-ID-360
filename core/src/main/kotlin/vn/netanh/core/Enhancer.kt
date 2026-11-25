package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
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
        // hình đồ hoạ xét trên ảnh vào: ảnh sau phóng to AI có thêm màu trung gian nên logo không còn bị nhận ra
        val graphic = if (settings.tone > 0) Tone.isGraphic(img) else null
        // sửa phơi sáng + bộ lọc theo hãng (ám màu, tông da) trước mọi bước khác (làm nét, AI thấy sáng, màu đã đúng)
        val (fixed, s, faces) = try { fixColor(img, settings, notes, say) } catch (e: Throwable) { if (img !== input) img.release(); throw e }
        if (fixed !== img && img !== input) img.release()
        img = fixed
        val baseCols = img.cols() // mặt dò ở cỡ này, trước khi phóng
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
                mode == Mode.UPSCALE && sr != null -> aiUpscale(img, s, scale, sr, cancel, say, notes)
                mode == Mode.PORTRAIT && sr != null -> aiUpscale(img, s, scale, sr, cancel, say, notes, portrait = true)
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
            val boxes = faces.map { b -> doubleArrayOf(b[0] * k, b[1] * k, b[2] * k, b[3] * k) }
            val (t, note) = Tone.brightClear(res, s.tone, boxes, graphic)
            if (t !== res) res.release()
            res = t
            if (note.isNotEmpty()) notes += note
        }
        return res to Report(mode, scale, res.cols(), res.rows(), System.currentTimeMillis() - t0, notes)
    }

    /**
     * Sửa phơi sáng ([Exposure]: ảnh quá tối, quá sáng, ngược sáng), rồi bộ lọc theo hãng ([Phone]): cân bằng trắng + sửa
     * tông da trong vùng mặt + bão hoà; độ nét nhân hệ số của hãng. Mặt (nếu có bộ dò) là mốc sáng cho sửa phơi sáng và
     * được bỏ khỏi ước lượng ám màu vì da vốn ấm. Trả (ảnh, thông số đã chỉnh độ nét, khung mặt dò được).
     */
    private fun fixColor(img: Mat, s: Settings, notes: MutableList<String>, say: (String) -> Unit):
        Triple<Mat, Settings, List<DoubleArray>> {
        val prof = Phone.profile(s.phone)
        val w = if (s.wb < 0) prof.wb else s.wb
        val sk = if (s.skinTone < 0) prof.skin else s.skinTone
        val expo = if (s.lowLight) 0.0 else s.exposure // Retinex đã làm sáng: không làm hai lần
        fun detect(x: Mat) = runCatching { faceDetector?.detect(x) }.getOrNull().orEmpty().map { it.box }
        var faces = if (w > 1e-3 || sk > 1e-3 || expo > 0) detect(img) else emptyList()
        var lit = img
        if (expo > 0) {
            val p = Exposure.plan(img, faces, expo)
            if (p.kind.isNotEmpty()) {
                say("Đang sửa sáng…")
                lit = Exposure.apply(img, p)
                notes += p.note
                // mặt quá tối có thể chưa dò ra: dò lại trên ảnh đã làm sáng (cho phần sửa da)
                if (p.kind == "tối" && p.gain >= 1.5 && faces.isEmpty() && faceDetector != null) faces = detect(lit)
            }
        }
        if (w > 1e-3 || sk > 1e-3 || abs(prof.sat) > 1e-3) say("Đang cân bằng màu…")
        val (out, n) = try { Wb.correct(lit, w, sk, if (s.wb != 0.0) prof.sat else 0.0, faces) }
        catch (e: Throwable) { if (lit !== img) lit.release(); throw e }
        if (out !== lit && lit !== img) lit.release()
        notes += n
        val s2 = if (abs(prof.sharpen - 1.0) > 1e-3) s.copy(sharpness = (s.sharpness * prof.sharpen).coerceIn(0.0, 1.0)) else s
        return Triple(out, s2, faces)
    }

    /** Phóng to AI như chế độ upscale bản PC: sáng/Retinex → Real-ESRGAN → làm nét nhẹ (0,4 lần mức cổ điển). */
    private fun aiUpscale(img: Mat, s: Settings, scale: Double, sr: SuperResNet, cancel: CancelToken, say: (String) -> Unit,
                          notes: MutableList<String>, portrait: Boolean = false): Mat {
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
                protectFaces(out, lit, faces, if (portrait) max(s.faceAi, 0.5) else s.faceAi)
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
    internal fun protectFaces(out: Mat, src: Mat, faces: List<Face>, wAi: Double) {
        val k = out.cols().toDouble() / src.cols()
        val mask = Mat.zeros(out.size(), CvType.CV_32F)
        var area = 0.0
        for (f in faces) {
            val cx = (f.box[0] + f.box[2]) / 2 * k; val cy = (f.box[1] + f.box[3]) / 2 * k
            val r = 0.75 * max(f.box[2] - f.box[0], f.box[3] - f.box[1]) * k
            Imgproc.circle(mask, Point(cx, cy), r.roundToInt(), Scalar(1.0), -1)
            area += Math.PI * r * r
        }
        Imgproc.GaussianBlur(mask, mask, Size(0.0, 0.0), max(3.0, 0.15 * sqrt(area)))
        Core.multiply(mask, Scalar(1 - wAi), mask)
        val base = Mat(); Imgproc.resize(src, base, out.size(), 0.0, 0.0, Imgproc.INTER_CUBIC)
        val m3 = Mat(); Core.merge(listOf(mask, mask, mask), m3); mask.release()
        val o = Mat(); out.convertTo(o, CvType.CV_32FC3)
        val b = Mat(); base.convertTo(b, CvType.CV_32FC3); base.release()
        Core.subtract(b, o, b); Core.multiply(b, m3, b); Core.add(o, b, o)
        o.convertTo(out, CvType.CV_8UC3)
        listOf(m3, o, b).forEach { it.release() }
    }
}
