package vn.netanh.core

/** Chế độ xử lý (đặc tả mục 6). Mọi chế độ chạy offline; Chân dung AI chưa có trên Android. */
enum class Mode(val label: String, val hint: String, val needsAi: Boolean) {
    QUICK("Cải thiện nhanh", "Ảnh hơi mờ, nhiễu, tối. Nhanh, không tạo chi tiết giả.", false),
    PORTRAIT("Chân dung AI", "Làm rõ khuôn mặt bằng AI ngay trên máy (vài chục giây). Muốn đẹp như bản PC: bật Chất lượng cao nhất (gửi tới máy tính).", true),
    OLD("Ảnh cũ", "Ảnh scan cũ: giảm nhiễu mạnh, tăng tương phản, phóng to. Không tô màu.", false),
    UPSCALE("Phóng to AI", "Phóng to 2× hoặc 4× bằng AI (Real-ESRGAN compact), chạy trên máy. Hợp ảnh phong cảnh, đồ vật, chữ.", true),
    MANUAL("Tự chỉnh", "Tự chỉnh từng thông số.", false),
}

/**
 * Thông số xử lý, giống hệt bản PC (net_anh/settings.py) để kết quả hai bên so được với nhau.
 * Mọi thanh trượt 0..1 trừ [denoise] (−1 = tự động, 0..10) và [brightness] (−1..1).
 */
data class Settings(
    val mode: Mode = Mode.QUICK,
    /** Hệ số phóng: 0 = tự động theo cỡ ảnh ([autoUpscale]: ảnh nhỏ 4×, còn lại 2×), 1, 2, 4. */
    val upscale: Int = 0,
    val strength: Double = 1.0,
    val sharpness: Double = 0.6,
    val denoise: Double = -1.0,
    val contrast: Double = 0.0,
    val brightness: Double = 0.0,
    val lowLight: Boolean = false,
    /**
     * Tự sửa phơi sáng ([Exposure]): ảnh quá tối, quá sáng, ngược sáng; 0 = tắt, 1 = sửa đủ mức đo được. Giữ màu, chạy
     * trước mọi bước khác. Bỏ qua khi bật Retinex ([lowLight]) để không làm sáng hai lần.
     */
    val exposure: Double = 1.0,
    /**
     * Tông tươi sáng, trong trẻo ([Tone]): nâng tông giữa, bỏ lớp sương vùng tối, tăng độ rực, da sáng hơn; 0 = giữ tông
     * ảnh gốc. Bật sẵn từ bản 0.6 vì huy thấy ảnh sau sửa u ám.
     */
    val tone: Double = 0.6,
    /** Độ trung thực mặt khi có model mặt; 0,7 theo đo 83 mặt 0–88 tuổi (tools/param_sweep.py bản PC). */
    val fidelity: Double = 0.7,
    val maxFaces: Int = 5,
    /** Khử mờ khi phóng AI: −1 = tự ước lượng, 1 = tắt, 1,5–4 = mức tay. */
    val deblur: Double = -1.0,
    /** Phần AI trên vùng mặt khi chưa có model mặt (khử mờ AI chung): 0,25 tốt nhất ở cả 6 nhóm tuổi (param_sweep). */
    val faceAi: Double = 0.25,
    /** 0..1 tăng màu: cân bằng trắng, độ rực, rõ khối ([Color]). */
    val color: Double = 0.0,
    /** 0..1 độ bóng da: mịn tầng thấp, giữ vân da, ánh bóng nhẹ. */
    val gloss: Double = 0.0,
    /** Bộ lọc theo hãng ([Phone.PROFILES]): cân bằng trắng, sửa da, bão hoà, độ nét. "off" = tắt sửa màu. */
    val phone: String = "generic",
    /** Phần ám màu được gỡ 0..1; −1 = theo bộ của hãng. */
    val wb: Double = -1.0,
    /** Mức sửa da đỏ/vàng 0..1; −1 = theo bộ của hãng. */
    val skinTone: Double = -1.0,
    /**
     * Preset theo đối tượng ([FaceStyles]): "auto" = đoán tuổi, giới tính từng mặt; "child" | "man" | "woman" | "elder" |
     * "adult" = ép một nhóm cho mọi mặt; "off" = tắt. [faceStyles]: kiểu mặt của bộ preset đang dùng (null = bộ mặc định).
     */
    val subject: String = "auto",
    val faceStyles: Map<String, FaceStyle>? = null,
    /** Phần AI riêng cho mắt, lông mày khi giữ nét mặt; null = như phần AI của da. */
    val detailAi: Double? = null,
    /** Giữ dáng, màu môi gốc khi Chân dung AI (AI chỉ thêm vân rất mịn), như keep_lips bản PC. */
    val keepLips: Boolean = true,
    /** Đổi màu nền đồng màu ([Backdrop]): null = giữ nền; [B, G, R] = màu mới. */
    val bgColor: List<Int>? = null,
    /**
     * Khôi phục ảnh cũ ([Restore], chạy trước mọi bước khác; 0 = tắt): [repair] vá bụi, vết ố; [fade] phục hồi màu phai;
     * [autoRotate] xoay thẳng ảnh nằm ngang/ngược theo hướng mặt.
     */
    val repair: Double = 0.0,
    val fade: Double = 0.0,
    val autoRotate: Boolean = false,
    /**
     * Khử bóng loáng da 0..1 ([Deshine], như bản PC 0.13): giảm vệt sáng chói do da dầu ở trán, mũi, má, giữ vân da và
     * khối mặt. 0 = tắt (mặc định). Cộng thêm nút "Khử bóng" (matte) của kiểu mặt theo đối tượng.
     */
    val deshine: Double = 0.0,
    /** Tông mẫu ([LookTone], như bản PC 0.14): Trong sáng, Da đẹp ảnh thẻ, hoặc tông của bộ preset; null = tắt. */
    val look: Look? = null,
    val lookAmount: Double = 1.0,
    /**
     * Ảnh cũ chụp cảnh (không phải ảnh thẻ nền đồng màu, không phải đen trắng): 0..1 nâng tông sặc sỡ ([Scene], bản PC
     * 0.14.1 patch cảnh). Chạy cùng bước khôi phục ảnh cũ, thay bước hồi màu phai. 0 = tắt.
     */
    val sceneVivid: Double = 0.0,
) {
    val restoring: Boolean get() = repair > 0 || fade > 0 || autoRotate || sceneVivid > 0
    val unsharpAmount: Double get() = 1.5 * sharpness
    val nlmH: Double? get() = if (denoise < 0) null else 1.2 * denoise
    val claheClip: Double get() = 3.0 * contrast
}

enum class Preset(val label: String, private val apply: (Settings) -> Settings) {
    AUTO("Tự động", { it }),
    NATURAL("Tự nhiên", { it.copy(sharpness = 0.4, contrast = 0.0, fidelity = 0.8, strength = 0.85, tone = 0.3) }),
    SHARP("Rõ nét", { it.copy(sharpness = 0.8, contrast = 0.5, fidelity = 0.35) }),
    PORTRAIT("Chân dung", { it.copy(mode = Mode.PORTRAIT, sharpness = 0.5, fidelity = 0.7) }),
    /**
     * Kiểu Remini: chân dung, phóng ít nhất 2× (tự động: ảnh nhỏ 4×), ngũ quan sắc, thêm màu và độ bóng da. Chưa có Chân
     * dung AI thì router đổi sang khử mờ AI.
     */
    MAX("Rõ nét tối đa", { it.copy(mode = Mode.PORTRAIT, upscale = 0, sharpness = 0.8, fidelity = 0.3, faceAi = 0.5,
        color = 0.6, gloss = 0.5) }),
    /**
     * Ảnh in cũ chụp lại bằng điện thoại: xoay thẳng, vá bụi/vết ố, phục hồi màu phai, rồi làm nét kiểu chân dung, như
     * preset "restore" bản PC. Vết xước, nếp gãy chỉ vá được khi gửi lên máy tính (Chất lượng cao nhất).
     */
    RESTORE("Khôi phục ảnh cũ", { it.copy(mode = Mode.PORTRAIT, upscale = 0, repair = 1.0, fade = 1.0, autoRotate = true,
        sharpness = 0.7, fidelity = 0.4, faceAi = 0.6, color = 0.4, gloss = 0.2, wb = 0.0, tone = 0.5) }),
    OLD_PHOTO("Ảnh cũ", { it.copy(mode = Mode.OLD, contrast = 0.67, fidelity = 0.7) }),
    LOW_LIGHT("Ảnh tối", { it.copy(lowLight = true, brightness = 0.2, contrast = 0.0, sharpness = 0.4) }),
    CUSTOM("Tuỳ chỉnh", { it });

    fun applyTo(base: Settings): Settings = apply(base)
}

/** Cạnh dài dưới mức này thì "Tự động" phóng 4× (ảnh 500–1000 px ra 2000–4000 px), còn lại 2×, như bản PC. */
const val SMALL_UPSCALE = 1000

/** Hệ số phóng khi chọn "Tự động" ([Settings.upscale] = 0), như levels.auto_upscale bản PC. */
fun autoUpscale(w: Int, h: Int): Int = if (maxOf(w, h) < SMALL_UPSCALE) 4 else 2
