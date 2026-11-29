package vn.netanh.core.remote

import vn.netanh.core.CancelToken
import vn.netanh.core.CancelledException

/**
 * Xử lý cả thư mục ảnh qua máy chủ GPU (bản PC: net_anh/batch.py; ở điện thoại máy chủ làm từng ảnh một).
 * Không dính Android: đọc/ghi file do app đưa vào qua [Item.read] và [write]. Không tự xử lý trên điện thoại khi máy chủ
 * hỏng (cả thư mục trên điện thoại quá chậm và quá nóng): lỗi hiện rõ trong [Summary] để người dùng làm lại, ảnh đã xong
 * được bỏ qua ([exists]) nên làm lại không mất công.
 */
object RemoteBatch {
    class Item(val name: String, val read: () -> ByteArray)

    data class Failure(val name: String, val reason: String)

    /** [aborted] != null: dừng giữa chừng (máy chủ mất kết nối, mất ghép nối, hàng đợi đầy); các ảnh còn lại chưa làm. */
    data class Summary(
        val total: Int, val done: List<String>, val skipped: List<String>, val failed: List<Failure>,
        val cancelled: Boolean = false, val aborted: String? = null, val seconds: Double = 0.0,
        val abortedKind: RemoteClient.Kind? = null,
    ) {
        val remaining: Int get() = total - done.size - skipped.size - failed.size
        fun text(): String = buildString {
            append("Xong ${done.size}/$total ảnh")
            if (skipped.isNotEmpty()) append(", bỏ qua ${skipped.size} ảnh đã có kết quả")
            if (failed.isNotEmpty()) append(", lỗi ${failed.size} ảnh (${failed.take(2).joinToString("; ") { "${it.name}: ${it.reason}" }}${if (failed.size > 2) "…" else ""})")
            if (cancelled) append(". Đã huỷ, $remaining ảnh chưa làm")
            else if (aborted != null) append(". Dừng giữa chừng: $aborted ($remaining ảnh chưa làm)")
        }
    }

    /** "IMG 01.heic" → "IMG 01_net.jpg": không đụng ảnh gốc, bỏ ký tự không hợp lệ trong tên file. */
    fun outName(src: String, ext: String = "jpg"): String {
        val stem = src.substringAfterLast('/').substringBeforeLast('.', src.substringAfterLast('/'))
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "anh" }.take(100)
        return "${stem}_net.$ext"
    }

    /** Ảnh trong thư mục: lấy đuôi file ảnh máy chủ nhận được, bỏ file đã là kết quả (_net.) và file ẩn. */
    fun isImageName(name: String): Boolean {
        val n = name.lowercase()
        if (n.startsWith(".")) return false
        val stem = n.substringBeforeLast('.', n)
        return n.substringAfterLast('.', "") in IMAGE_EXT && !stem.endsWith("_net")
    }

    val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp", "tif", "tiff", "heic", "heif")

    /**
     * Làm lần lượt từng ảnh. [exists] cho biết kết quả của ảnh đã có chưa (bỏ qua). [write] lưu JPEG kết quả; ném lỗi thì ảnh
     * đó tính là lỗi. [onProgress] nhận (số ảnh đã xử lý, tổng, thông báo).
     */
    fun run(
        client: RemoteClient, items: List<Item>, level: String = "6", engine: String = "local", consent: Boolean = false,
        phone: String = "auto", upscale: Int = 0, maxSide: Int = 4096, extra: Map<String, String> = emptyMap(),
        exists: (outName: String) -> Boolean = { false }, write: (outName: String, jpeg: ByteArray) -> Unit,
        cancel: CancelToken? = null, busyRetries: Int = 3, busyWaitMs: Long = 5000,
        onProgress: (index: Int, total: Int, message: String) -> Unit = { _, _, _ -> },
    ): Summary {
        val done = ArrayList<String>(); val skipped = ArrayList<String>(); val failed = ArrayList<Failure>()
        val t0 = System.currentTimeMillis()
        var aborted: String? = null; var abortedKind: RemoteClient.Kind? = null; var cancelled = false
        fun summary() = Summary(items.size, done, skipped, failed, cancelled, aborted, (System.currentTimeMillis() - t0) / 1000.0, abortedKind.takeIf { aborted != null })
        for ((i, it) in items.withIndex()) {
            if (cancel?.cancelled == true) { cancelled = true; break }
            val out = outName(it.name)
            val tag = "[${i + 1}/${items.size}] ${it.name}"
            if (exists(out)) { skipped += it.name; onProgress(i, items.size, "$tag: đã có kết quả, bỏ qua"); continue }
            var tries = 0
            while (true) {
                try {
                    val bytes = it.read()
                    val r = client.enhance(bytes, level = level, phone = phone, upscale = upscale, maxSide = maxSide, extra = extra,
                        engine = engine, consent = consent, cancel = cancel) { m -> onProgress(i, items.size, "$tag: $m") }
                    write(out, r.jpeg)
                    done += it.name
                } catch (e: CancelledException) {
                    cancelled = true
                } catch (e: RemoteClient.RemoteError) {
                    abortedKind = e.kind
                    when (e.kind) {
                        RemoteClient.Kind.BUSY -> if (++tries <= busyRetries) {
                            onProgress(i, items.size, "$tag: máy chủ đầy hàng đợi, chờ rồi thử lại…")
                            Thread.sleep(busyWaitMs); continue
                        } else aborted = "máy chủ đầy hàng đợi"
                        RemoteClient.Kind.UNREACHABLE, RemoteClient.Kind.TIMEOUT, RemoteClient.Kind.UNAUTHORIZED, RemoteClient.Kind.WRONG_CODE ->
                            aborted = e.message ?: "mất kết nối máy chủ"
                        RemoteClient.Kind.REJECTED, RemoteClient.Kind.SERVER -> failed += Failure(it.name, e.message ?: "máy chủ báo lỗi")
                    }
                } catch (e: Exception) { // không đọc được file nguồn, không ghi được file kết quả
                    failed += Failure(it.name, e.message ?: e.javaClass.simpleName)
                }
                break
            }
            if (cancelled || aborted != null) break
            onProgress(i + 1, items.size, "$tag: xong")
        }
        return summary()
    }
}
