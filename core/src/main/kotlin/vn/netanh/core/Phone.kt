package vn.netanh.core

/**
 * Bộ lọc theo hãng điện thoại (cổng của net_anh/phone.py): nhận hãng từ EXIF Make/Model, mỗi hãng một bộ thông số sửa màu.
 * Mỗi hãng xử lý ảnh theo "gu" riêng, ví dụ iPhone giữ ánh vàng ấm của đèn trong nhà, Oppo/Vivo/Xiaomi làm da hồng đỏ khi
 * bật làm đẹp, Samsung màu rực và làm nét mạnh. Đây là điểm xuất phát theo đặc điểm chung của từng hãng, chưa hiệu chỉnh
 * trên ảnh thật của từng đời máy. Ảnh gửi qua Zalo, Messenger, Facebook thường mất EXIF nên dùng bộ "Khác".
 *
 * @property wb phần ám màu được gỡ (0 = giữ nguyên, 1 = gỡ hết về trung tính)
 * @property skin mức kéo màu da đỏ/vàng về tông da tự nhiên (chỉ trong vùng mặt dò được)
 * @property sat chỉnh độ bão hoà toàn ảnh (−0,1 = giảm 10 %), cho máy vốn đã rực màu
 * @property sharpen hệ số nhân độ nét (máy đã làm nét mạnh thì giảm để tránh viền trắng)
 */
data class PhoneProfile(
    val key: String,
    val label: String,
    val wb: Double = 0.6,
    val skin: Double = 0.5,
    val sat: Double = 0.0,
    val sharpen: Double = 1.0,
)

object Phone {
    val PROFILES: Map<String, PhoneProfile> = listOf(
        PhoneProfile("generic", "Khác / không rõ", wb = 0.6, skin = 0.5),
        PhoneProfile("apple", "iPhone", wb = 0.7, skin = 0.5, sharpen = 0.9),
        PhoneProfile("samsung", "Samsung", wb = 0.5, skin = 0.4, sat = -0.08, sharpen = 0.75),
        PhoneProfile("xiaomi", "Xiaomi / Redmi / POCO", wb = 0.7, skin = 0.6, sat = -0.05),
        PhoneProfile("oppo", "Oppo / realme / OnePlus", wb = 0.7, skin = 0.8, sat = -0.05, sharpen = 1.1),
        PhoneProfile("vivo", "Vivo / iQOO", wb = 0.7, skin = 0.8, sat = -0.05, sharpen = 1.1),
        PhoneProfile("huawei", "Huawei / Honor", wb = 0.6, skin = 0.5),
        PhoneProfile("google", "Google Pixel", wb = 0.4, skin = 0.3, sharpen = 0.9),
        PhoneProfile("camera", "Máy ảnh (Canon, Nikon, Sony, Fujifilm…)", wb = 0.4, skin = 0.3),
        PhoneProfile("off", "Tắt sửa màu", wb = 0.0, skin = 0.0),
    ).associateBy { it.key }

    /** Chuỗi con trong EXIF Make (viết thường) → hãng. */
    private val MAKES = listOf(
        "apple" to "apple", "samsung" to "samsung",
        "xiaomi" to "xiaomi", "redmi" to "xiaomi", "poco" to "xiaomi",
        "oppo" to "oppo", "realme" to "oppo", "oneplus" to "oppo",
        "vivo" to "vivo", "iqoo" to "vivo",
        "huawei" to "huawei", "honor" to "huawei",
        "google" to "google",
        "canon" to "camera", "nikon" to "camera", "fujifilm" to "camera", "olympus" to "camera", "om digital" to "camera",
        "panasonic" to "camera", "leica" to "camera", "pentax" to "camera", "ricoh" to "camera",
    )
    private val SONY_PHONE = listOf("xperia", "xq-", "so-", "sov", "g8", "j9", "h8")

    fun brandOf(make: String?, model: String? = ""): String {
        val m = make.orEmpty().trim().lowercase()
        val mo = model.orEmpty().trim().lowercase()
        if (m.isEmpty() && mo.startsWith("iphone")) return "apple"
        if (m == "sony") return if (SONY_PHONE.any { mo.startsWith(it) }) "generic" else "camera"
        MAKES.firstOrNull { it.first in m }?.let { return it.second }
        // một số máy ghi hãng con trong Model (vd. Make "Xiaomi", Model "Redmi Note 12"; hoặc Make rỗng)
        MAKES.firstOrNull { it.first in mo }?.let { return it.second }
        return "generic"
    }

    /** (khoá hãng, mô tả máy) từ EXIF Make/Model, như phone.detect bản PC. */
    fun detect(make: String?, model: String?): Pair<String, String> {
        val mk = make.orEmpty().trim('\u0000', ' ')
        val mo = model.orEmpty().trim('\u0000', ' ')
        if (mk.isEmpty() && mo.isEmpty()) return "generic" to "không có EXIF (ảnh qua Zalo/Facebook hoặc ảnh chụp màn hình)"
        val desc = if (mk.isNotEmpty() && mo.lowercase().startsWith(mk.lowercase())) mo else "$mk $mo".trim()
        return brandOf(mk, mo) to desc
    }

    fun profile(key: String): PhoneProfile = PROFILES[key] ?: PROFILES.getValue("generic")
}
