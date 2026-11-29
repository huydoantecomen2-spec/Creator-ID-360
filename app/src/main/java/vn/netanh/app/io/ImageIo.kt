package vn.netanh.app.io

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class ImageError(message: String) : Exception(message)

enum class OutFormat(val label: String, val ext: String, val mime: String) {
    JPG("JPG", "jpg", "image/jpeg"),
    PNG("PNG", "png", "image/png"),
    WEBP("WebP", "webp", "image/webp"),
}

/** Ảnh đã đọc; [make]/[model] là EXIF Make/Model (rỗng nếu ảnh mất EXIF, vd. gửi qua Zalo/Facebook). */
data class LoadedImage(val bitmap: Bitmap, val name: String, val make: String = "", val model: String = "")

/** Đọc, kiểm tra và ghi ảnh (đặc tả mục 5, 11). Ảnh gốc không bao giờ bị ghi đè: luôn tạo file mới. */
object ImageIo {
    const val MAX_FILE_MB = 80
    const val MAX_REMOTE_SIDE = 4096 // cạnh dài tối đa ảnh máy chủ trả về (giới hạn RAM điện thoại, như Enhancer.maxOutputSide)
    private const val MAX_UPLOAD_MB = 30 // máy chủ nhận tối đa 40 MB

    /**
     * Ảnh gửi lên máy chủ: nguyên file gốc nếu là JPG/PNG/WebP vừa cỡ (giữ EXIF và chất lượng gốc, máy chủ tự xoay theo
     * EXIF); còn lại (HEIC, file quá lớn) nén JPEG 95 từ ảnh đã đọc [decoded].
     */
    fun uploadBytes(ctx: Context, uri: Uri, decoded: Bitmap): ByteArray {
        val cr = ctx.contentResolver
        var size = -1L
        cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) size = c.getLong(0) }
        if (cr.getType(uri) in setOf("image/jpeg", "image/png", "image/webp") && size in 1..MAX_UPLOAD_MB * 1024L * 1024L) {
            runCatching { cr.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()?.let { return it }
        }
        return java.io.ByteArrayOutputStream().also { decoded.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    /**
     * Ảnh gửi tới API ngoài: thu về cỡ [w]×[h] (không phóng to) rồi nén lại từ điểm ảnh nên mất toàn bộ EXIF (GPS, tên máy,
     * thời gian), giống encode_clean của bản PC: PNG nếu nhỏ (≤ 1/3 giới hạn), không thì JPEG chất lượng giảm dần cho vừa
     * [maxBytes]. Trả (byte, mime).
     */
    fun cleanForApi(src: Bitmap, w: Int, h: Int, maxBytes: Int): Pair<ByteArray, String> {
        val b = if (w < src.width || h < src.height) Bitmap.createScaledBitmap(src, w, h, true) else src
        try {
            val png = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            if (png.size <= maxBytes / 3) return png to "image/png"
            for (q in intArrayOf(95, 90, 85, 80, 70)) {
                val jpg = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
                if (jpg.size <= maxBytes) return jpg to "image/jpeg"
            }
            throw ImageError("Ảnh vẫn quá lớn sau khi nén cho API.")
        } finally { if (b !== src) b.recycle() }
    }

    /** Giải mã ảnh API trả về, thu nhỏ nếu cạnh dài hơn [MAX_REMOTE_SIDE] (fal.ai có thể ra tới 16 MP). */
    fun decodeApiResult(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_REMOTE_SIDE) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val side = max(bmp.width, bmp.height)
        if (side <= MAX_REMOTE_SIDE) return bmp
        val k = MAX_REMOTE_SIDE.toFloat() / side
        return Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
            .also { if (it !== bmp) bmp.recycle() }
    }

    private const val MAX_DECODE_SIDE = 8192
    private val SUPPORTED = setOf("image/jpeg", "image/png", "image/webp", "image/bmp", "image/x-ms-bmp", "image/heic", "image/heif")

    fun load(ctx: Context, uri: Uri): LoadedImage {
        val cr = ctx.contentResolver
        var name = "anh"
        var size = -1L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it.substringBeforeLast('.') }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val mime = cr.getType(uri)
        if (mime != null && mime !in SUPPORTED) throw ImageError("Định dạng không hỗ trợ ($mime). Hãy chọn JPG, PNG hoặc WebP.")
        if (size > MAX_FILE_MB * 1024L * 1024L) throw ImageError("Ảnh lớn hơn $MAX_FILE_MB MB.")

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw ImageError("Không đọc được ảnh: file hỏng hoặc không phải ảnh.")
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_DECODE_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val raw = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw ImageError("Không đọc được ảnh: file hỏng.")

        var orientation = ExifInterface.ORIENTATION_NORMAL
        var make = ""
        var model = ""
        cr.openInputStream(uri)?.use {
            runCatching {
                val ex = ExifInterface(it)
                orientation = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                make = ex.getAttribute(ExifInterface.TAG_MAKE).orEmpty()
                model = ex.getAttribute(ExifInterface.TAG_MODEL).orEmpty()
            }
        }
        return LoadedImage(applyExif(raw, orientation), name, make, model)
    }

    private fun applyExif(b: Bitmap, o: Int): Bitmap {
        val m = Matrix()
        when (o) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
    }

    fun toMat(b: Bitmap): Mat {
        val rgba = Mat()
        Utils.bitmapToMat(b, rgba)
        val bgr = Mat()
        Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
        rgba.release()
        return bgr
    }

    fun toBitmap(bgr: Mat): Bitmap {
        val rgba = Mat()
        Imgproc.cvtColor(bgr, rgba, Imgproc.COLOR_BGR2RGBA)
        val b = Bitmap.createBitmap(bgr.cols(), bgr.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(rgba, b)
        rgba.release()
        return b
    }

    /** Lưu vào Pictures/NetAnh qua MediaStore. Tên mới mỗi lần, MediaStore tự thêm số nếu vẫn trùng. */
    fun save(ctx: Context, bmp: Bitmap, baseName: String, format: OutFormat, quality: Int = 94): Uri {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${baseName}_net_$stamp.${format.ext}")
            put(MediaStore.Images.Media.MIME_TYPE, format.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NetAnh")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw ImageError("Không tạo được file trong Thư viện ảnh.")
        try {
            cr.openOutputStream(uri)?.use { os ->
                val cf = when (format) {
                    OutFormat.JPG -> Bitmap.CompressFormat.JPEG
                    OutFormat.PNG -> Bitmap.CompressFormat.PNG
                    OutFormat.WEBP -> Bitmap.CompressFormat.WEBP_LOSSY
                }
                if (!bmp.compress(cf, quality, os)) throw ImageError("Ghi ảnh thất bại.")
            } ?: throw ImageError("Không mở được file để ghi.")
            cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            cr.delete(uri, null, null) // không để lại file dở dang
            throw e
        }
    }

    /** Ảnh nhỏ cho Lịch sử, lưu trong bộ nhớ riêng của app. */
    fun saveThumb(ctx: Context, bmp: Bitmap, id: String): String {
        val k = 256f / max(bmp.width, bmp.height)
        val t = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
        val dir = File(ctx.filesDir, "thumbs").apply { mkdirs() }
        val f = File(dir, "$id.jpg")
        f.outputStream().use { t.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        if (t !== bmp) t.recycle()
        return f.path
    }
}
