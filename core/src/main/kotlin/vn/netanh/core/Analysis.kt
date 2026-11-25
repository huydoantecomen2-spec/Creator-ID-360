package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Ngưỡng giống bản PC (net_anh/analysis.py), hiệu chỉnh trên bộ ảnh thử ở cạnh dài 1000 px. */
object Thresholds {
    const val MAX_SIDE = 4096
    const val MIN_FACE_PX = 20.0
    const val MAX_YAW_RATIO = 0.45
    const val BLUR_HEAVY = 100.0
    const val BLUR_MILD = 250.0
    const val NOISE_HIGH = 6.0
    const val DARK_L = 80.0
    /**
     * Ảnh tối thật thì cả vùng sáng nhất cũng tối: phân vị 99 của L dưới mức này. Áo vest tối + tường sáng, hay ảnh
     * chạng vạng có đèn (~3 % điểm sáng), thì không: làm sáng sẽ thành vải xám, trời tím nhạt.
     */
    const val DARK_HI = 150.0
    const val BRIGHT_L = 190.0
    const val LOW_CONTRAST = 45.0
    const val GRAY_SAT = 18.0
    const val SMALL_FACE = 192.0
    /** Mờ từ mức này (mức cao nhất [Classic.blurFactor] đo được) là mờ rất nặng: khử mờ mạnh hơn không giúp, chỉ báo trước. */
    const val VERY_BLURRY = 3.5
    /** Cạnh dài dưới mức này: báo trước AI chỉ làm rõ được một phần (ảnh 100–300 px phóng 4× còn nét 0,4–0,7 lần ảnh gốc). */
    const val TINY_IMAGE = 400
}

/** Một khuôn mặt: khung (x1, y1, x2, y2) và 5 điểm mốc (mắt trái, mắt phải, mũi, khoé miệng trái, phải). */
data class Face(val box: DoubleArray, val landmarks: Array<DoubleArray>, var ok: Boolean = true, var reason: String = "") {
    val width: Double get() = box[2] - box[0]
}

/** Luật mặt hợp lệ: rộng ≥ 20 px và quay trái/phải không quá ~45°. */
fun checkFace(box: DoubleArray, lm: Array<DoubleArray>): Pair<Boolean, String> {
    val width = box[2] - box[0]
    if (width < Thresholds.MIN_FACE_PX) return false to "mặt quá nhỏ (${width.roundToInt()} px)"
    val (le, re, nose) = Triple(lm[0], lm[1], lm[2])
    val eye = hypot(re[0] - le[0], re[1] - le[1])
    if (eye < 1) return false to "không xác định được mắt"
    val ax = (re[0] - le[0]) / eye
    val ay = (re[1] - le[1]) / eye
    val mx = (le[0] + re[0]) / 2
    val my = (le[1] + re[1]) / 2
    val yaw = abs((nose[0] - mx) * ax + (nose[1] - my) * ay) / eye
    if (yaw > Thresholds.MAX_YAW_RATIO) return false to "mặt nghiêng quá 45°"
    return true to ""
}

fun selectFaces(faces: List<Face>, maxFaces: Int): List<Face> {
    var kept = 0
    for (f in faces.sortedByDescending { it.width }) {
        val (ok, why) = checkFace(f.box, f.landmarks)
        f.ok = ok; f.reason = why
        if (ok) {
            if (kept >= maxFaces) { f.ok = false; f.reason = "vượt giới hạn $maxFaces mặt" } else kept++
        }
    }
    return faces
}

data class Analysis(
    val width: Int,
    val height: Int,
    val blur: Double,
    val noise: Double,
    val brightness: Double,
    val contrast: Double,
    val saturation: Double,
    /** Độ mờ ước lượng (Classic.blurFactor): 1 = nét, 1,5–4 = ảnh chỉ có chi tiết của ảnh nhỏ hơn d lần. */
    val blurD: Double = 1.0,
    /** Phân vị 99 của L (0..255). */
    val highlight: Double = 255.0,
    /** Độ ám màu ước lượng (độ, [Wb.castDegrees]) và tên ám (vàng, đỏ, cam…). */
    val cast: Double = 0.0,
    val castName: String = "",
    val faces: List<Face> = emptyList(),
    val facesChecked: Boolean = false,
    val warnings: List<String> = emptyList(),
    /** Sửa sáng [Exposure.plan] sẽ làm: "" | "tối" | "sáng" | "ngược sáng", và ghi chú cho người dùng. */
    val expo: String = "",
    val expoNote: String = "",
) {
    val blurLabel get() = if (blur < Thresholds.BLUR_HEAVY) "mờ nặng" else if (blur < Thresholds.BLUR_MILD) "hơi mờ" else "nét"
    val noiseLabel get() = if (noise >= Thresholds.NOISE_HIGH) "nhiều nhiễu" else "ít nhiễu"
    /** Thiếu sáng thật: L trung bình thấp và cả vùng sáng nhất cũng tối (ảnh áo tối, nền tối nhưng có vùng sáng thì không). */
    val dark get() = brightness < Thresholds.DARK_L && highlight < Thresholds.DARK_HI
    val lightLabel get() = when {
        expo == "sáng" -> "quá sáng"
        expo.isNotEmpty() -> expo
        dark -> "tối"
        brightness > Thresholds.BRIGHT_L -> "sáng gắt"
        else -> "bình thường"
    }
    val goodFaces get() = faces.filter { it.ok }

    fun summary(): String {
        val mo = if (blurD > 1) " (mờ ~${"%.1f".format(blurD)}×)" else ""
        var s = "$width×$height · $blurLabel$mo · $noiseLabel (σ≈${"%.1f".format(noise)}) · sáng $lightLabel"
        if (cast >= 2.0) s += " · ám $castName ~${cast.roundToInt()}°"
        if (facesChecked) s += " · ${faces.size} mặt" + if (faces.isNotEmpty()) " (${goodFaces.size} xử lý được)" else ""
        return s
    }
}

/** Phân tích ảnh BGR: độ mờ, nhiễu, sáng, tương phản, bão hoà; [faces] do bộ dò mặt bên ngoài cung cấp (nếu có). */
fun analyze(img: Mat, faces: List<Face>? = null, maxFaces: Int = 5): Analysis {
    val w = img.cols()
    val h = img.rows()
    val k = min(1.0, 1000.0 / max(w, h))
    val small = Mat()
    Imgproc.resize(img, small, Size(max(1, (w * k).roundToInt()).toDouble(), max(1, (h * k).roundToInt()).toDouble()),
        0.0, 0.0, Imgproc.INTER_AREA)
    val gray = Mat().also { Imgproc.cvtColor(small, it, Imgproc.COLOR_BGR2GRAY) }
    val lap = Mat().also { Imgproc.Laplacian(gray, it, CvType.CV_64F) }
    val mean = MatOfDouble()
    val std = MatOfDouble()
    Core.meanStdDev(lap, mean, std)
    val blur = std.toArray()[0].let { it * it }
    val lab = Mat().also { Imgproc.cvtColor(small, it, Imgproc.COLOR_BGR2Lab) }
    val l = Mat().also { Core.extractChannel(lab, it, 0) }
    Core.meanStdDev(l, mean, std)
    val bright = mean.toArray()[0]
    val contrast = std.toArray()[0]
    val highlight = percentileU8(l, 99.0)
    val est = Wb.estimateIlluminant(small)
    val hsv = Mat().also { Imgproc.cvtColor(small, it, Imgproc.COLOR_BGR2HSV) }
    val sat = Core.mean(hsv).`val`[1]
    val noise = Classic.estimateNoise(small)
    listOf(small, gray, lap, lab, l, hsv, mean, std).forEach { it.release() }

    val warnings = mutableListOf<String>()
    if (max(w, h) > Thresholds.MAX_SIDE) warnings += "Ảnh lớn hơn ${Thresholds.MAX_SIDE} px: sẽ thu nhỏ trước khi xử lý"
    val blurD = Classic.blurFactor(img)
    if (blurD >= Thresholds.VERY_BLURRY) {
        warnings += "Ảnh mờ rất nặng: AI làm rõ được một phần, chi tiết nhỏ và nét mặt có thể không giống thật hoàn toàn"
    }
    if (max(w, h) < Thresholds.TINY_IMAGE) {
        warnings += "Ảnh rất nhỏ (${w}×${h} px): AI phóng 4× làm rõ được một phần, chi tiết nhỏ (chữ, mặt ở xa) không rõ hẳn được"
    }
    if (faces != null) {
        selectFaces(faces, maxFaces)
        faces.filter { !it.ok }.forEach { warnings += "Một khuôn mặt sẽ không được làm nét bằng AI: ${it.reason}" }
    }
    val expo = Exposure.plan(img, faces.orEmpty().map { it.box })
    return Analysis(w, h, blur, noise, bright, contrast, sat, blurD, highlight, Wb.castDegrees(est),
        Wb.castName(est), faces ?: emptyList(), faces != null, warnings, expo.kind, expo.note)
}

/** Phân vị kiểu numpy (nội suy tuyến tính) của ảnh 8 bit một kênh, qua biểu đồ tần suất. */
internal fun percentileU8(m: Mat, p: Double): Double {
    val n = m.rows() * m.cols()
    if (n == 0) return 0.0
    val px = ByteArray(n); m.get(0, 0, px)
    val hist = IntArray(256)
    for (b in px) hist[b.toInt() and 0xff]++
    fun at(rank: Int): Int { var c = 0; for (v in 0 until 256) { c += hist[v]; if (c > rank) return v }; return 255 }
    val pos = p / 100.0 * (n - 1)
    val lo = pos.toInt(); val hi = min(lo + 1, n - 1)
    return at(lo) + (pos - lo) * (at(hi) - at(lo))
}

data class Recommendation(val preset: Preset, val settings: Settings, val reasons: List<String>)

/** Tự động gặp ảnh chân dung: [Preset.MAX] (kiểu Remini, huy chọn 2026-11-24) hoặc [Preset.PORTRAIT] (giữ đúng người). */
val AUTO_PORTRAIT_PRESET = Preset.MAX

/**
 * Router của preset Tự động, giống bản PC. [aiModes] là các chế độ AI máy đang chạy được (Enhancer.available);
 * chế độ AI không có thì chuyển về Cải thiện nhanh. Ảnh quá tối, quá sáng, ngược sáng: sửa phơi sáng ([Exposure],
 * [Settings.exposure]) chạy đầu tiên trong Enhancer, không bật Retinex nữa (đo bản PC: Retinex làm ảnh tối −2 EV sáng
 * quá tay, ΔL +40; sửa phơi sáng ΔL ±6).
 */
fun recommend(a: Analysis, base: Settings = Settings(), aiModes: Set<Mode> = emptySet()): Recommendation {
    val why = mutableListOf<String>()
    val dark = a.dark
    val grayish = a.saturation < Thresholds.GRAY_SAT
    val sharp = a.blur >= Thresholds.BLUR_MILD && a.noise < Thresholds.NOISE_HIGH && a.blurD <= 1
    val good = a.goodFaces

    val preset = when {
        grayish && (a.blur < Thresholds.BLUR_MILD || a.noise >= Thresholds.NOISE_HIGH) -> {
            why += "ảnh gần như đơn sắc và bị mờ/nhiễu: giống ảnh cũ"; Preset.OLD_PHOTO
        }
        good.isNotEmpty() && (!sharp || good.maxOf { it.width } < Thresholds.SMALL_FACE) -> {
            why += "có ${good.size} khuôn mặt " +
                if (!sharp) "và ảnh ${a.blurLabel}" else "nhỏ (dưới ${Thresholds.SMALL_FACE.toInt()} px), AI giúp rõ hơn"
            AUTO_PORTRAIT_PRESET
        }
        sharp -> { why += "ảnh đã khá nét: chỉ xử lý nhẹ"; Preset.NATURAL }
        else -> {
            why += "ảnh ${a.blurLabel}" + if (a.facesChecked) ", không có mặt cần AI" else ""
            if (a.blur >= Thresholds.BLUR_HEAVY) Preset.NATURAL else Preset.SHARP
        }
    }

    var s = preset.applyTo(base)
    if ((preset == Preset.NATURAL || preset == Preset.SHARP) && a.facesChecked && a.faces.isEmpty() &&
        (max(a.width, a.height) < 1200 || a.blurD > 1) && Mode.UPSCALE in aiModes
    ) {
        s = s.copy(mode = Mode.UPSCALE)
        why += if (a.blurD > 1) "ảnh mờ ~${"%.1f".format(a.blurD)} lần: AI khử mờ" else "ảnh nhỏ: dùng AI phóng to"
    }
    if (a.expo.isNotEmpty() && s.exposure > 0 && !s.lowLight) why += a.expoNote.replaceFirstChar { it.lowercase() }
    if (s.upscale == 0 && autoUpscale(a.width, a.height) == 4) why += "ảnh nhỏ (${a.width}×${a.height} px): phóng 4×"
    // ảnh tối được làm sáng: thêm CLAHE làm ảnh gắt, vỡ mảng (đo: −2.6 dB); ngược sáng vốn đã tương phản cao
    if (a.contrast < Thresholds.LOW_CONTRAST && s.contrast == 0.0 && !(dark || s.lowLight) && a.expo != "ngược sáng") {
        s = s.copy(contrast = 0.67); why += "tương phản thấp: bật CLAHE 2.0"
    }
    // ảnh đã nét: trộn 40 % ảnh (đã sửa sáng) gốc, chỉ xử lý nhẹ
    if (sharp && !s.lowLight) s = s.copy(strength = min(s.strength, 0.6))
    if (s.mode == Mode.PORTRAIT && Mode.PORTRAIT !in aiModes && a.facesChecked && a.blurD > 1 && Mode.UPSCALE in aiModes) {
        // chưa có GFPGAN: khử mờ AI toàn ảnh, vùng mặt trộn 50 % với ảnh gốc để giữ đúng người (đo: IDS 0,786 so với 0,748)
        s = s.copy(mode = Mode.UPSCALE); why += "chưa có Chân dung AI: khử mờ AI, giữ nguyên nét mặt"
    }
    if (s.mode.needsAi && (s.mode !in aiModes || (s.mode == Mode.PORTRAIT && !a.facesChecked))) s = s.copy(mode = Mode.QUICK)
    return Recommendation(preset, s, why)
}
