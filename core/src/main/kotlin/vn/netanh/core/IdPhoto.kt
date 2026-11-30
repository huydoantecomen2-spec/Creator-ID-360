package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Cắt ảnh thẻ theo cỡ chuẩn và xếp tờ in (cổng của net_anh/idphoto.py PC 0.17+): xoay thẳng hai mắt, đặt mặt cân giữa,
 * đường mắt và tỉ lệ đầu đúng cỡ rồi cắt, 300 dpi. Tỉ lệ theo quy định thường gặp, làm tròn; KHÔNG thay cho quy định mới nhất của cơ quan cấp.
 * Chưa có phần kiểm tra đạt chuẩn và đo vai/đỉnh tóc của PC (chỉ ước chiều cao đầu từ khung mặt).
 */
object IdPhoto {
    const val DPI = 300
    /** Khung mặt RetinaFace (chân mày → cằm) nhân hệ số này ≈ chiều cao đầu (đỉnh tóc → cằm). */
    const val HEAD_FROM_BOX = 1.38

    data class Size(val key: String, val label: String, val wCm: Double, val hCm: Double, val head: Double = 0.70, val eye: Double = 0.42) {
        val px: Pair<Int, Int> get() = Pair((wCm / 2.54 * DPI).roundToInt(), (hCm / 2.54 * DPI).roundToInt())
    }

    val SIZES: List<Size> = listOf(
        Size("2x3", "2×3 cm", 2.0, 3.0, 0.68, 0.42),
        Size("3x4", "3×4 cm (CCCD, hồ sơ)", 3.0, 4.0, 0.70, 0.42),
        Size("3.5x4.5", "3,5×4,5 cm (visa Schengen, hộ chiếu châu Âu)", 3.5, 4.5, 0.75, 0.43),
        Size("4x6", "4×6 cm (hộ chiếu Việt Nam)", 4.0, 6.0, 0.68, 0.42),
        Size("5x5", "5×5 cm = 2×2 inch (visa Mỹ)", 5.0, 5.0, 0.60, 0.44),
        Size("3.3x4.8", "3,3×4,8 cm (visa Trung Quốc)", 3.3, 4.8, 0.64, 0.37),
    )

    /** khoá → (tên, rộng cm, cao cm) */
    val SHEETS: Map<String, Triple<String, Double, Double>> = linkedMapOf(
        "10x15" to Triple("10×15 cm (4×6 inch)", 10.0, 15.0),
        "13x18" to Triple("13×18 cm (5×7 inch)", 13.0, 18.0),
        "a4" to Triple("A4 (21×29,7 cm)", 21.0, 29.7),
    )

    /** Góc nghiêng đường nối hai mắt so với ngang, độ (mắt phải thấp hơn → dương). */
    fun eyeAngle(lm: Array<DoubleArray>): Double {
        var (x1, y1) = lm[0][0] to lm[0][1]; var (x2, y2) = lm[1][0] to lm[1][1]
        if (x1 > x2) { val tx = x1; val ty = y1; x1 = x2; y1 = y2; x2 = tx; y2 = ty }
        return Math.toDegrees(atan2(y2 - y1, x2 - x1))
    }

    fun pickFace(faces: List<Face>): Face? = faces.maxByOrNull { (it.box[2] - it.box[0]) * (it.box[3] - it.box[1]) }

    class Cropped(val img: Mat, val angle: Double, val scale: Double,
                  /** ma trận 2×3 ảnh gốc → ảnh cắt */ val m: DoubleArray)

    /** Cắt căn mặt. Ảnh vào BGR 8 bit; kết quả đúng cỡ [size] ở 300 dpi. */
    fun crop(img: Mat, face: Face, size: Size): Cropped {
        val (ow, oh) = size.px
        val ang = eyeAngle(face.landmarks)
        val ex = (face.landmarks[0][0] + face.landmarks[1][0]) / 2
        val ey = (face.landmarks[0][1] + face.landmarks[1][1]) / 2
        val headPx = (face.box[3] - face.box[1]) * HEAD_FROM_BOX
        require(headPx >= 8) { "Khuôn mặt quá nhỏ" }
        val scale = size.head * oh / headPx
        val mm = Imgproc.getRotationMatrix2D(Point(ex, ey), ang, scale)
        mm.put(0, 2, mm.get(0, 2)[0] + ow / 2.0 - ex)
        mm.put(1, 2, mm.get(1, 2)[0] + size.eye * oh - ey)
        val out = Mat()
        Imgproc.warpAffine(img, out, mm, org.opencv.core.Size(ow.toDouble(), oh.toDouble()),
            if (scale < 1) Imgproc.INTER_LANCZOS4 else Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE)
        val arr = DoubleArray(6).also { mm.get(0, 0, it) }
        mm.release()
        return Cropped(out, ang, scale, arr)
    }

    /** Xếp ảnh lên tờ in, chọn hướng tờ xếp được nhiều nhất, có vạch cắt ở lề. Trả (tờ in 300 dpi, số ảnh). */
    fun makeSheet(photo: Mat, sheet: String, gapMm: Double = 2.0, marginMm: Double = 4.0, cutMarks: Boolean = true): Pair<Mat, Int> {
        val (_, swCm, shCm) = SHEETS[sheet] ?: throw IllegalArgumentException("Tờ in không có: $sheet")
        val ph = photo.rows(); val pw = photo.cols()
        val gap = (gapMm / 25.4 * DPI).roundToInt(); val mar = (marginMm / 25.4 * DPI).roundToInt()
        var best: IntArray? = null
        for (land in listOf(false, true)) {
            val sw = ((if (land) shCm else swCm) / 2.54 * DPI).roundToInt()
            val sh = ((if (land) swCm else shCm) / 2.54 * DPI).roundToInt()
            val nx = max(0, (sw - 2 * mar + gap) / (pw + gap)); val ny = max(0, (sh - 2 * mar + gap) / (ph + gap))
            if (best == null || nx * ny > best[0] * best[1]) best = intArrayOf(nx, ny, sw, sh)
        }
        val (nx, ny, sw, sh) = best!!.toList()
        require(nx * ny > 0) { "Ảnh lớn hơn tờ in" }
        val canvas = Mat(sh, sw, CvType.CV_8UC3, Scalar(255.0, 255.0, 255.0))
        val gw = nx * pw + (nx - 1) * gap; val gh = ny * ph + (ny - 1) * gap
        val x0 = (sw - gw) / 2; val y0 = (sh - gh) / 2
        for (j in 0 until ny) for (i in 0 until nx) {
            val roi = canvas.submat(y0 + j * (ph + gap), y0 + j * (ph + gap) + ph, x0 + i * (pw + gap), x0 + i * (pw + gap) + pw)
            photo.copyTo(roi); roi.release()
        }
        if (cutMarks) {
            val col = Scalar(150.0, 150.0, 150.0); val ln = max(8, mar / 2)
            val xs = sortedSetOf<Int>(); val ys = sortedSetOf<Int>()
            for (i in 0 until nx) for (o in listOf(0, pw)) xs += x0 + i * (pw + gap) + o
            for (j in 0 until ny) for (o in listOf(0, ph)) ys += y0 + j * (ph + gap) + o
            for (x in xs) {
                Imgproc.line(canvas, Point(x.toDouble(), max(0, y0 - ln).toDouble()), Point(x.toDouble(), max(0.0, y0 - 2.0)), col, 1)
                Imgproc.line(canvas, Point(x.toDouble(), (y0 + gh + 2.0)), Point(x.toDouble(), min(sh - 1, y0 + gh + ln).toDouble()), col, 1)
            }
            for (y in ys) {
                Imgproc.line(canvas, Point(max(0, x0 - ln).toDouble(), y.toDouble()), Point(max(0.0, x0 - 2.0), y.toDouble()), col, 1)
                Imgproc.line(canvas, Point(x0 + gw + 2.0, y.toDouble()), Point(min(sw - 1, x0 + gw + ln).toDouble(), y.toDouble()), col, 1)
            }
        }
        return canvas to nx * ny
    }
}
