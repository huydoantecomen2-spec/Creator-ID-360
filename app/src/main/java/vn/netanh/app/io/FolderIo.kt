package vn.netanh.app.io

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import vn.netanh.core.remote.RemoteBatch

/** Thư mục ảnh người dùng chọn (Storage Access Framework, không cần quyền bộ nhớ). Kết quả ghi vào thư mục con [OUT_DIR]. */
class FolderIo(ctx: Context, private val tree: Uri) {
    private val cr: ContentResolver = ctx.contentResolver
    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private val rootDoc = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)

    class Entry(val name: String, val uri: Uri, val isDir: Boolean)

    private fun children(parentDoc: Uri): List<Entry> {
        val id = DocumentsContract.getDocumentId(parentDoc)
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val out = ArrayList<Entry>()
        cr.query(kids, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Entry(c.getString(1) ?: continue, DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)),
                    c.getString(2) == Document.MIME_TYPE_DIR)
            }
        }
        return out
    }

    /** Ảnh trực tiếp trong thư mục (không đi vào thư mục con), theo tên; bỏ file kết quả cũ (_net) và file ẩn. */
    fun images(): List<Entry> = children(rootDoc).filter { !it.isDir && RemoteBatch.isImageName(it.name) }
        .sortedBy { it.name.lowercase() }

    private var outDoc: Uri? = null
    private fun outDir(): Uri = outDoc ?: (children(rootDoc).firstOrNull { it.isDir && it.name == OUT_DIR }?.uri
        ?: DocumentsContract.createDocument(cr, rootDoc, Document.MIME_TYPE_DIR, OUT_DIR)
        ?: throw ImageError("Không tạo được thư mục $OUT_DIR trong thư mục đã chọn.")).also { outDoc = it }

    /** Tên các file đã có trong thư mục kết quả (để làm lại thì bỏ qua ảnh đã xong). */
    fun existingOutputs(): Set<String> =
        children(rootDoc).firstOrNull { it.isDir && it.name == OUT_DIR }?.let { d -> children(d.uri).map { it.name }.toSet() } ?: emptySet()

    fun read(e: Entry): ByteArray {
        val size = cr.query(e.uri, arrayOf(Document.COLUMN_SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
        if (size > MAX_FILE_BYTES) throw ImageError("File quá lớn (${size / 1_048_576} MB, máy chủ nhận tối đa 40 MB)")
        return cr.openInputStream(e.uri)?.use { it.readBytes() } ?: throw ImageError("Không đọc được file")
    }

    fun write(name: String, jpeg: ByteArray) {
        val doc = DocumentsContract.createDocument(cr, outDir(), "image/jpeg", name) ?: throw ImageError("Không tạo được file $name")
        try {
            cr.openOutputStream(doc, "w")?.use { it.write(jpeg) } ?: throw ImageError("Không ghi được file $name")
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(cr, doc) } // không để lại file dở dang
            throw e
        }
    }

    companion object {
        const val OUT_DIR = "BeautyHDR"
        const val MAX_FILE_BYTES = 40L * 1024 * 1024 // máy chủ nhận tối đa 40 MB một ảnh
    }
}
