package vn.netanh.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import vn.netanh.core.remote.MiniJson
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Preset theo đối tượng (trẻ em, nam, nữ, người lớn tuổi), cổng của net_anh/facestyle.py bản PC 0.9.
 *
 * Một bộ preset gồm một kiểu mặt cho mỗi đối tượng. Mỗi khuôn mặt được đoán tuổi, giới tính ([AgeGender]) rồi chỉnh
 * theo kiểu của nhóm mình. Kiểu mặt cộng thêm vào mức nét chứ không thay mức nét:
 *   keep    0..1   giữ nét thật: thêm phần mặt gốc vào phần AI
 *   detail  −1..1  ngũ quan (mắt, lông mày): + thêm AI, − bớt AI
 *   smooth  0..1   mịn da; glow 0..1 bóng da; bright 0..1 sáng da; warm −1..1 hồng hào (+) / mát hơn (−)
 * File chia sẻ .netanh.json dùng chung với bản PC: chỉ có số và chữ; khi nạp, giá trị ngoài khoảng được kẹp, khoá lạ bỏ qua
 * và báo lại.
 */
data class FaceStyle(
    val keep: Double = 0.0,
    val detail: Double = 0.0,
    val smooth: Double = 0.0,
    val glow: Double = 0.0,
    val bright: Double = 0.0,
    val warm: Double = 0.0,
    /** Khử bóng da −1..1: cộng vào thanh Khử bóng chung, chỉ có tác dụng khi bật Khử bóng da (định dạng file 2). */
    val matte: Double = 0.0,
) {
    fun get(k: String): Double = when (k) {
        "keep" -> keep; "detail" -> detail; "smooth" -> smooth; "glow" -> glow; "bright" -> bright; "warm" -> warm; "matte" -> matte
        else -> 0.0
    }

    fun with(k: String, v: Double): FaceStyle {
        val r = FaceStyles.RANGES[k] ?: return this
        val x = v.coerceIn(r.first, r.second)
        return when (k) {
            "keep" -> copy(keep = x); "detail" -> copy(detail = x); "smooth" -> copy(smooth = x)
            "glow" -> copy(glow = x); "bright" -> copy(bright = x); "matte" -> copy(matte = x); else -> copy(warm = x)
        }
    }

    val isNeutral: Boolean get() = FaceStyles.KNOBS.all { kotlin.math.abs(get(it)) < 1e-3 }
    val touchesSkin: Boolean get() = listOf(smooth, glow, bright, warm).any { kotlin.math.abs(it) >= 1e-3 }

    fun toMap(): Map<String, Any?> = LinkedHashMap<String, Any?>().also { m ->
        FaceStyles.KNOBS.forEach { k -> m[k] = BigDecimal(get(k)).setScale(3, RoundingMode.HALF_EVEN).toDouble() }
    }

    /** Phần AI cho da và cho ngũ quan sau khi áp kiểu này lên phần AI của mức nét. */
    fun weights(wAi: Double, wDet: Double): Pair<Double, Double> {
        val a = wAi * (1 - keep)
        var d = wDet * (1 - keep)
        d = if (detail >= 0) d + detail * (1 - d) else d * (1 + detail)
        return a.coerceIn(0.0, 1.0) to d.coerceIn(0.0, 1.0)
    }
}

data class PresetSet(
    val name: String,
    val styles: Map<String, FaceStyle>,
    val author: String = "",
    val note: String = "",
    val id: String = "",
    val created: String = "",
    val builtin: Boolean = false,
    /** Tông mẫu kèm bộ ([LookTone]); null = bộ không có tông mẫu. */
    val look: Look? = null,
) {
    fun style(subject: String): FaceStyle = styles[subject] ?: styles["adult"] ?: FaceStyle()

    fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id, "name" to name, "author" to author, "note" to note, "created" to created,
        "styles" to LinkedHashMap<String, Any?>().also { m ->
            FaceStyles.SUBJECT_KEYS.forEach { k -> styles[k]?.let { m[k] = it.toMap() } }
        },
    ).also { m -> look?.let { m["look"] = it.toMap() } }

    fun copyAs(name: String): PresetSet = PresetSet(name.take(FaceStyles.MAX_NAME), styles, author, note,
        FaceStyles.newId(), FaceStyles.today(), false, look)
}

class PresetError(msg: String) : IllegalArgumentException(msg)

object FaceStyles {
    const val FORMAT = "net-anh-preset-set"
    /** 2: thêm nút matte (khử bóng da); 3: bộ có thể kèm tông mẫu "look". Đọc được file 1, 2 (như bản PC 0.14). */
    const val VERSION = 3
    const val EXT = ".netanh.json"
    const val MAX_FILE_BYTES = 512 * 1024
    const val MAX_SETS = 50
    const val MAX_NAME = 60

    val SUBJECT_KEYS = listOf("child", "man", "woman", "elder", "adult")
    val SUBJECTS = linkedMapOf("child" to "Trẻ em", "man" to "Nam", "woman" to "Nữ", "elder" to "Người lớn tuổi",
        "adult" to "Người lớn")
    val KNOBS = listOf("keep", "detail", "smooth", "glow", "bright", "warm", "matte")
    val RANGES = mapOf("keep" to (0.0 to 1.0), "detail" to (-1.0 to 1.0), "smooth" to (0.0 to 1.0),
        "glow" to (0.0 to 1.0), "bright" to (0.0 to 1.0), "warm" to (-1.0 to 1.0), "matte" to (-1.0 to 1.0))
    val KNOB_NAMES = mapOf("keep" to "Giữ nét thật", "detail" to "Ngũ quan", "smooth" to "Mịn da", "glow" to "Bóng da",
        "bright" to "Sáng da", "warm" to "Hồng hào", "matte" to "Khử bóng")

    /** Bộ mặc định, giống hệt bản PC (facestyle.DEFAULT_SET). */
    val DEFAULT_SET = PresetSet(
        "Mặc định (Nét Ảnh)",
        linkedMapOf(
            "child" to FaceStyle(keep = 0.3, detail = 0.0, smooth = 0.35, glow = 0.1, bright = 0.2, warm = 0.2, matte = -0.2),
            "man" to FaceStyle(keep = 0.0, detail = 0.2, smooth = 0.1, glow = 0.0, bright = 0.1, warm = 0.0, matte = 0.1),
            "woman" to FaceStyle(keep = 0.0, detail = 0.3, smooth = 0.45, glow = 0.3, bright = 0.25, warm = 0.2),
            "elder" to FaceStyle(keep = 0.35, detail = 0.3, smooth = 0.0, glow = 0.0, bright = 0.15, warm = 0.1),
            "adult" to FaceStyle(keep = 0.0, detail = 0.2, smooth = 0.25, glow = 0.1, bright = 0.15, warm = 0.1),
        ),
        author = "Nét Ảnh", note = "Bộ preset có sẵn, đo trên ảnh mặt theo nhóm tuổi và giới tính.", id = "default",
        created = "2026-11-25", builtin = true,
    )

    /** Bộ "Trong sáng (ảnh thẻ)" bản PC 0.14: kiểu mặt như bộ mặc định, kèm tông mẫu Trong sáng. */
    val TRONG_SANG_SET = PresetSet(
        "Trong sáng (ảnh thẻ)",
        LinkedHashMap(DEFAULT_SET.styles).also {
            it["woman"] = FaceStyle(keep = 0.0, detail = 0.3, smooth = 0.55, glow = 0.3, bright = 0.3, warm = 0.0, matte = 0.2)
            it["child"] = FaceStyle(keep = 0.3, detail = 0.0, smooth = 0.4, glow = 0.1, bright = 0.25, warm = 0.1, matte = -0.1)
            it["adult"] = FaceStyle(keep = 0.0, detail = 0.2, smooth = 0.3, glow = 0.1, bright = 0.2, warm = 0.0, matte = 0.1)
        },
        author = "Beauty HDR", note = "Da sáng, trong, ít vàng đỏ; môi tươi; tóc đen; nền phẳng sạch. Kèm tông mẫu Trong sáng.",
        id = "trong-sang", created = "2026-11-25", builtin = true, look = LookTone.LOOKS.getValue("trong_sang"),
    )

    /** Bộ "Da đẹp ảnh thẻ" bản PC 0.14: như Trong sáng, kèm tông Da đẹp ảnh thẻ (sạch mụn, đốm, đều màu). */
    val DA_DEP_THE_SET = PresetSet(
        "Da đẹp ảnh thẻ",
        LinkedHashMap(TRONG_SANG_SET.styles).also {
            it["woman"] = FaceStyle(keep = 0.0, detail = 0.3, smooth = 0.65, glow = 0.2, bright = 0.3, warm = 0.0, matte = 0.3)
            it["man"] = FaceStyle(keep = 0.0, detail = 0.25, smooth = 0.35, glow = 0.0, bright = 0.15, warm = 0.0, matte = 0.2)
            it["adult"] = FaceStyle(keep = 0.0, detail = 0.2, smooth = 0.45, glow = 0.1, bright = 0.2, warm = 0.0, matte = 0.2)
        },
        author = "Beauty HDR", note = "Da sạch như ảnh thẻ mẫu: bớt mụn, đốm sạm, vết đỏ; đều màu, giữ vân da. Kèm tông mẫu Da đẹp ảnh thẻ.",
        id = "da-dep-the", created = "2026-11-25", builtin = true, look = LookTone.LOOKS.getValue("da_dep_the"),
    )

    val BUILTIN_SETS = listOf(DEFAULT_SET, TRONG_SANG_SET, DA_DEP_THE_SET)
    val BUILTIN_IDS = BUILTIN_SETS.map { it.id }.toSet()

    fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)
    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())

    // ------------------------------------------------------------- file chia sẻ

    private val CTRL = Regex("[\\x00-\\x1f\\x7f\\u202a-\\u202e\\u2066-\\u2069]") // ký tự điều khiển, đảo chiều chữ
    private val ID_RE = Regex("[A-Za-z0-9_-]{1,40}")
    private val DATE_RE = Regex("\\d{4}-\\d{2}-\\d{2}")

    private fun cleanText(v: Any?, limit: Int): String {
        if (v !is String) return ""
        return v.replace(CTRL, " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(limit)
    }

    private fun num(v: Any?): Double? = when (v) {
        is Boolean -> null
        is Long -> v.toDouble()
        is Int -> v.toDouble()
        is Double -> if (v.isFinite()) v else null
        else -> null
    }

    /** Số kiểu "%g" của Python cho lời cảnh báo (2 → "2", 1.5 → "1.5"). */
    private fun g(x: Double): String = BigDecimal(x).round(java.math.MathContext(6)).stripTrailingZeros().toPlainString()

    fun parseSet(d: Any?, warn: MutableList<String>): PresetSet {
        if (d !is Map<*, *>) throw PresetError("bộ preset không đúng dạng")
        val name = cleanText(d["name"], MAX_NAME).ifEmpty { "Bộ không tên" }
        val raw = d["styles"] as? Map<*, *> ?: throw PresetError("bộ \"$name\" không có kiểu mặt nào")
        val styles = LinkedHashMap<String, FaceStyle>()
        for ((subjAny, knobs) in raw) {
            val subj = subjAny.toString()
            if (subj !in SUBJECT_KEYS) { warn += "$name: bỏ qua đối tượng lạ \"${cleanText(subj, 20)}\""; continue }
            if (knobs !is Map<*, *>) { warn += "$name: kiểu mặt \"$subj\" không đúng dạng, bỏ qua"; continue }
            var st = FaceStyle()
            for ((kAny, v) in knobs) {
                val k = kAny.toString()
                val r = RANGES[k]
                if (r == null) { warn += "$name/$subj: bỏ qua thông số lạ \"${cleanText(k, 20)}\""; continue }
                val x = num(v)
                if (x == null) { warn += "$name/$subj: \"$k\" không phải số, dùng 0"; continue }
                if (x < r.first || x > r.second) warn += "$name/$subj: \"$k\" = ${g(x)} ngoài khoảng ${g(r.first)}..${g(r.second)}, đã kẹp lại"
                st = st.with(k, x)
            }
            styles[subj] = st
        }
        if (styles.isEmpty()) throw PresetError("bộ \"$name\" không có kiểu mặt hợp lệ")
        val sid = (d["id"] as? String)?.takeIf { ID_RE.matches(it) } ?: newId()
        val created = (d["created"] as? String)?.takeIf { DATE_RE.matches(it) } ?: today()
        var look: Look? = null
        val lv = d["look"]
        if (lv != null) {
            if (lv is Map<*, *>) look = LookTone.fromMap(lv, warn) else warn += "$name: tông mẫu không đúng dạng, bỏ qua"
        }
        return PresetSet(name, styles, cleanText(d["author"], MAX_NAME), cleanText(d["note"], 300), sid, created, false, look)
    }

    /** Đọc nội dung file chia sẻ → (các bộ preset, cảnh báo). Sai định dạng thì [PresetError]. */
    fun loads(bytes: ByteArray): Pair<List<PresetSet>, List<String>> {
        if (bytes.size > MAX_FILE_BYTES) throw PresetError("file quá lớn để là file preset")
        val text = try {
            java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw PresetError("file không phải văn bản UTF-8")
        }
        return loads(text.removePrefix("﻿"))
    }

    fun loads(text: String): Pair<List<PresetSet>, List<String>> {
        if (text.length > MAX_FILE_BYTES) throw PresetError("file quá lớn để là file preset")
        val d = try { MiniJson.parse(text) } catch (e: Exception) {
            throw PresetError("không đọc được JSON (${e.javaClass.simpleName})")
        } catch (e: StackOverflowError) {
            throw PresetError("không đọc được JSON (RecursionError)")
        }
        if (d !is Map<*, *> || d["format"] != FORMAT) throw PresetError("không phải file preset của Nét Ảnh")
        val warn = mutableListOf<String>()
        val ver = d["version"] as? Long ?: throw PresetError("file preset thiếu số phiên bản")
        if (ver > VERSION) warn += "file tạo bằng bản Nét Ảnh mới hơn (định dạng $ver), phần mới sẽ bị bỏ qua"
        val sets = d["sets"] as? List<*>
        if (sets == null || sets.isEmpty()) throw PresetError("file không có bộ preset nào")
        if (sets.size > MAX_SETS) warn += "file có ${sets.size} bộ, chỉ nạp $MAX_SETS bộ đầu"
        val out = mutableListOf<PresetSet>()
        for (s in sets.take(MAX_SETS)) {
            try { out += parseSet(s, warn) } catch (e: PresetError) { warn += e.message.orEmpty() }
        }
        if (out.isEmpty()) throw PresetError("không có bộ preset hợp lệ trong file")
        return out to warn
    }

    fun dumps(sets: List<PresetSet>, app: String = ""): String {
        val d = linkedMapOf<String, Any?>("format" to FORMAT, "version" to VERSION, "app" to app,
            "sets" to sets.map { it.toMap() })
        return pretty(d, "") + "\n"
    }

    /** JSON thụt lề 2 như json.dumps(indent=2, ensure_ascii=False) của bản PC. */
    private fun pretty(v: Any?, ind: String): String = when (v) {
        is Map<*, *> -> if (v.isEmpty()) "{}" else v.entries.joinToString(",\n", "{\n", "\n$ind}") { e ->
            "$ind  " + MiniJson.write(e.key.toString()) + ": " + pretty(e.value, "$ind  ")
        }
        is List<*> -> if (v.isEmpty()) "[]" else v.joinToString(",\n", "[\n", "\n$ind]") { "$ind  " + pretty(it, "$ind  ") }
        else -> MiniJson.write(v)
    }

    fun safeFilename(name: String): String {
        val s = name.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1f]"), "").trim().trim('.')
        return s.ifEmpty { "bo-preset" }.take(60) + EXT
    }

    /** Kiểu mặt gọn để gửi máy chủ (tham số styles) hoặc lưu kèm Settings. */
    fun stylesJson(s: PresetSet): String = MiniJson.write(LinkedHashMap<String, Any?>().also { m ->
        s.styles.forEach { (k, v) -> m[k] = v.toMap() }
    })

    // ------------------------------------------------------------- áp kiểu lên mặt đã căn 512×512

    /** Cửa sổ elip mềm trên mặt căn kiểu FFHQ: 1 ở giữa mặt, nhạt dần về 0 ở mép mặt (cằm, chân tóc, tai). */
    fun faceWindow(size: Int = 512): Mat {
        val k = size / 512.0
        val v = FloatArray(size * size)
        for (y in 0 until size) for (x in 0 until size) {
            val xx = x / k; val yy = y / k
            val r = sqrt(((xx - 256) / 150.0).let { it * it } + ((yy - 300) / 175.0).let { it * it })
            v[y * size + x] = ((1.25 - r) / 0.45).coerceIn(0.0, 1.0).toFloat()
        }
        return Mat(size, size, CvType.CV_32F).also { it.put(0, 0, v) }
    }

    /**
     * Mặt nạ da 0..1 trên mặt căn 512: bản PC lấy từ ParseNet (da, mũi, tai); điện thoại chưa có model tách vùng nên dùng
     * mặt nạ màu da YCrCb, bỏ mắt, lông mày, miệng theo vị trí chuẩn của mặt căn FFHQ, rồi nhạt dần về mép mặt.
     */
    fun skinMask(face: Mat): Mat {
        val size = face.rows()
        val k = size / 512.0
        val ycc = Mat(); Imgproc.cvtColor(face, ycc, Imgproc.COLOR_BGR2YCrCb)
        val m8 = Mat(); Core.inRange(ycc, Scalar(50.0, 135.0, 85.0), Scalar(255.0, 180.0, 135.0), m8); ycc.release()
        // mắt + lông mày, miệng (toạ độ 5 điểm của mặt căn FFHQ 512: mắt (193, 240), (319, 240), miệng y ≈ 371)
        for (cx in doubleArrayOf(193.0, 319.0)) {
            Imgproc.ellipse(m8, Point(cx * k, 222 * k), Size(48 * k, 40 * k), 0.0, 0.0, 360.0, Scalar(0.0), -1)
        }
        Imgproc.ellipse(m8, Point(257 * k, 372 * k), Size(66 * k, 30 * k), 0.0, 0.0, 360.0, Scalar(0.0), -1)
        val m = Mat(); m8.convertTo(m, CvType.CV_32F, 1.0 / 255.0); m8.release()
        val ker = Mat.ones(5, 5, CvType.CV_8U)
        Imgproc.erode(m, m, ker); ker.release()
        Imgproc.GaussianBlur(m, m, Size(0.0, 0.0), 4.0)
        val w = faceWindow(size); Core.multiply(m, w, m); w.release()
        return m
    }

    /** Áp phần màu và da của kiểu (smooth, glow, bright, warm) lên mặt căn, như facestyle.apply bản PC. */
    fun apply(face: Mat, st: FaceStyle, skin: Mat): Mat {
        if (!st.touchesSkin) return face
        val k = face.rows() / 512.0
        val f = Mat(); face.convertTo(f, CvType.CV_32FC3, 1.0 / 255.0)
        val lab = Mat(); Imgproc.cvtColor(f, lab, Imgproc.COLOR_BGR2Lab); f.release()
        val ch = ArrayList<Mat>(3); Core.split(lab, ch); lab.release()
        var L = ch[0]; val a = ch[1]; val b = ch[2]
        val tmp = Mat(); val tmp2 = Mat()
        fun blend(dst: Mat, target: Mat, weight: Mat) { // dst += weight·(target − dst)
            Core.subtract(target, dst, tmp); Core.multiply(tmp, weight, tmp); Core.add(dst, tmp, dst)
        }
        if (st.smooth > 1e-3) {
            val s = st.smooth
            val base = Mat(); Imgproc.bilateralFilter(L, base, 0, 4.0 + 6.0 * s, (4.0 + 8.0 * s) * k)
            val g = Mat(); Imgproc.GaussianBlur(L, g, Size(0.0, 0.0), 1.2 * k)
            val fine = Mat(); Core.subtract(L, g, fine); g.release() // lỗ chân lông, vân da mịn
            val mid = Mat(); Core.subtract(L, base, mid); Core.subtract(mid, fine, mid) // vết sạm, mụn
            val L2 = Mat(); Core.scaleAdd(fine, 1.0 - 0.45 * s, base, L2); Core.scaleAdd(mid, 1.0 - 0.85 * s, L2, L2)
            blend(L, L2, skin); listOf(base, fine, mid, L2).forEach { it.release() }
            val abS = (3.0 + 5.0 * s) * k // đốm đỏ, vùng da loang màu
            val w = Mat(); Core.multiply(skin, Scalar(0.7 * s), w)
            for (c in listOf(a, b)) { Imgproc.GaussianBlur(c, tmp2, Size(0.0, 0.0), abS); blend(c, tmp2, w) }
            w.release()
        }
        if (st.glow > 1e-3) {
            val hl = Mat(); Core.subtract(L, Scalar(55.0), hl); Core.multiply(hl, Scalar(1 / 40.0), hl)
            Core.min(hl, Scalar(1.0), hl); Core.max(hl, Scalar(0.0), hl); Core.multiply(hl, skin, hl)
            Imgproc.GaussianBlur(hl, hl, Size(0.0, 0.0), 10.0 * k)
            Core.multiply(hl, Scalar(-0.35 * st.glow), hl); Core.add(hl, Scalar(1.0), hl) // 1 − 0,35·glow·bloom
            Core.multiply(L, Scalar(-1.0), tmp); Core.add(tmp, Scalar(100.0), tmp); Core.multiply(tmp, hl, tmp)
            Core.multiply(tmp, Scalar(-1.0), L); Core.add(L, Scalar(100.0), L); hl.release()
        }
        if (st.bright > 1e-3) {
            Core.multiply(L, Scalar(-1 / 100.0), tmp); Core.add(tmp, Scalar(1.0), tmp)
            Core.min(tmp, Scalar(1.0), tmp); Core.max(tmp, Scalar(0.0), tmp); Core.sqrt(tmp, tmp)
            Core.multiply(tmp, skin, tmp); Core.scaleAdd(tmp, st.bright * 9.0, L, L)
        }
        if (kotlin.math.abs(st.warm) > 1e-3) {
            Core.scaleAdd(skin, st.warm * 3.0, a, a)
            Core.scaleAdd(skin, st.warm * 2.0, b, b)
        }
        tmp.release(); tmp2.release()
        Core.min(L, Scalar(100.0), L); Core.max(L, Scalar(0.0), L)
        val merged = Mat(); Core.merge(listOf(L, a, b), merged); ch.forEach { it.release() }
        val bgr = Mat(); Imgproc.cvtColor(merged, bgr, Imgproc.COLOR_Lab2BGR); merged.release()
        val out = Mat(); bgr.convertTo(out, CvType.CV_8UC3, 255.0); bgr.release()
        return out
    }

    /** Toạ độ 5 điểm của mặt đã căn 512×512 kiểu FFHQ (facexlib face_template). */
    val FFHQ_512 = arrayOf(doubleArrayOf(192.98138, 239.94708), doubleArrayOf(318.90277, 240.1936),
        doubleArrayOf(256.63416, 314.01935), doubleArrayOf(201.26117, 371.41043), doubleArrayOf(313.08905, 371.15118))

    /**
     * Áp kiểu mặt cho từng mặt của [img] (sửa tại chỗ, CV_8UC3), như _style_only bản PC: căn mặt về 512, áp kiểu, rồi chỉ
     * cộng phần thay đổi về ảnh (không lấy lại cả mặt đã căn: căn rồi ghép ngược làm mặt mềm đi). [faces]: 5 điểm mốc
     * theo toạ độ [img]. Trả số mặt đã chỉnh.
     */
    fun applyToImage(img: Mat, faces: List<Array<DoubleArray>>, styles: List<FaceStyle?>, check: () -> Unit = {}): Int {
        var n = 0
        var acc: Mat? = null
        val size = 512
        for ((lm, st) in faces.zip(styles)) {
            if (st == null || !st.touchesSkin) continue
            check()
            val m = Align.similarity(lm, FFHQ_512) // ảnh → mặt căn
            val face = Mat(); Imgproc.warpAffine(img, face, m, Size(size.toDouble(), size.toDouble()), Imgproc.INTER_LINEAR,
                org.opencv.core.Core.BORDER_REFLECT_101)
            val skin = skinMask(face)
            val styled = apply(face, st, skin); skin.release()
            if (styled === face) { face.release(); m.release(); continue }
            val d = Mat(); styled.convertTo(d, CvType.CV_32FC3); styled.release()
            val f32 = Mat(); face.convertTo(f32, CvType.CV_32FC3); face.release()
            Core.subtract(d, f32, d); f32.release()
            val inv = Mat(); Imgproc.invertAffineTransform(m, inv); m.release()
            val back = Mat(); Imgproc.warpAffine(d, back, inv, img.size(), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT,
                Scalar(0.0, 0.0, 0.0)); d.release(); inv.release()
            if (acc == null) { acc = Mat(); img.convertTo(acc, CvType.CV_32FC3) }
            Core.add(acc, back, acc); back.release()
            n++
        }
        acc?.let { it.convertTo(img, CvType.CV_8UC3); it.release() } // convertTo làm tròn và kẹp 0..255
        return n
    }

    /** Trọng số AI (da, ngũ quan) cho từng mặt theo kiểu của nó. */
    fun faceWeights(wAi: Double, wDet: Double, st: FaceStyle?): Pair<Double, Double> =
        st?.weights(wAi, wDet) ?: (wAi to wDet)
}

/**
 * Thư viện bộ preset trên máy: bộ mặc định có sẵn (không sửa, không xoá) + bộ người dùng tạo hoặc nạp, mỗi bộ một file
 * trong [root] (trên điện thoại: filesDir/presets). Bộ đang dùng ghi ở active.txt. Như facestyle.Library bản PC.
 */
class PresetLibrary(val root: File) {
    init { root.mkdirs() }

    private fun path(id: String) = File(root, id + FaceStyles.EXT)
    private val idRe = Regex("[A-Za-z0-9_-]{1,40}")

    fun sets(): List<PresetSet> {
        val out = FaceStyles.BUILTIN_SETS.toMutableList()
        root.listFiles { f -> f.name.endsWith(FaceStyles.EXT) }?.sortedBy { it.name }?.forEach { f ->
            try {
                if (f.length() > FaceStyles.MAX_FILE_BYTES) return@forEach
                val s = FaceStyles.loads(f.readBytes()).first[0]
                out += s.copy(id = f.name.removeSuffix(FaceStyles.EXT))
            } catch (_: Exception) {
            }
        }
        return out
    }

    fun get(id: String?): PresetSet = sets().firstOrNull { it.id == id } ?: FaceStyles.DEFAULT_SET

    fun save(s: PresetSet): PresetSet {
        if (s.builtin) throw PresetError("bộ mặc định không sửa được: hãy tạo bản sao")
        val x = if (idRe.matches(s.id)) s else s.copy(id = FaceStyles.newId())
        val tmp = File(root, x.id + FaceStyles.EXT + ".tmp")
        tmp.writeText(FaceStyles.dumps(listOf(x), "Nét Ảnh Android"), Charsets.UTF_8)
        if (!tmp.renameTo(path(x.id))) { path(x.id).delete(); tmp.renameTo(path(x.id)) }
        return x
    }

    fun delete(id: String) {
        if (id in FaceStyles.BUILTIN_IDS) throw PresetError("không xoá được bộ có sẵn")
        path(id).delete()
        if (activeId() == id) setActive(FaceStyles.DEFAULT_SET.id)
    }

    /** Nạp file chia sẻ. Trùng mã với bộ đã có thì tạo mã mới; trùng tên thì thêm "(2)". */
    fun import(bytes: ByteArray): Pair<List<PresetSet>, List<String>> {
        val (got, warn) = FaceStyles.loads(bytes)
        val have = sets()
        val ids = have.map { it.id }.toMutableSet()
        val names = have.map { it.name }.toMutableSet()
        val saved = got.map { s0 ->
            var s = s0
            if (s.id in ids || s.id in FaceStyles.BUILTIN_IDS) s = s.copy(id = FaceStyles.newId())
            var n = 2
            val base = s.name
            while (s.name in names) { s = s.copy(name = "$base ($n)".take(FaceStyles.MAX_NAME)); n++ }
            s = save(s)
            ids += s.id; names += s.name
            s
        }
        return saved to warn
    }

    fun export(ids: List<String>, app: String = "Nét Ảnh Android"): String {
        val sets = sets().filter { it.id in ids }.map { it.copy(builtin = false) }
        if (sets.isEmpty()) throw PresetError("chưa chọn bộ preset nào")
        return FaceStyles.dumps(sets, app)
    }

    fun activeId(): String {
        val id = runCatching { File(root, "active.txt").readText().trim() }.getOrDefault(FaceStyles.DEFAULT_SET.id)
        return if (id in FaceStyles.BUILTIN_IDS || path(id).exists()) id else FaceStyles.DEFAULT_SET.id
    }

    fun setActive(id: String) = File(root, "active.txt").writeText(id)

    fun active(): PresetSet = get(activeId())

    /** Các bộ có tông mẫu (để chọn ở ô Tông màu). */
    fun looks(): List<PresetSet> = sets().filter { it.look != null }
}
