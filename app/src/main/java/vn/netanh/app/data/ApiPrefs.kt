package vn.netanh.app.data

import android.content.Context
import vn.netanh.core.remote.ExternalApi

/**
 * Khoá API ngoài do người dùng tự nhập (như bản PC: ~/.net_anh/providers.json) và Nguồn xử lý đang chọn.
 * Lưu trong SharedPreferences riêng của app (không sao lưu: allowBackup=false), không bao giờ gửi đi đâu ngoài chính dịch vụ đó.
 */
class ApiPrefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("api", Context.MODE_PRIVATE)

    fun key(provider: String): String = p.getString("key_$provider", "").orEmpty()
    /** Khoá rỗng = xoá khoá. */
    fun setKey(provider: String, key: String) = p.edit().apply {
        if (key.isBlank()) remove("key_$provider") else putString("key_$provider", key.trim())
    }.apply()

    /** Replicate: "owner/name[:version]". */
    var replicateModel: String
        get() = p.getString("replicate_model", "").orEmpty()
        set(v) = p.edit().putString("replicate_model", v.trim()).apply()

    /** Đang chọn Nguồn xử lý: API ngoài. (Máy chủ GPU là mức 6, lưu ở [RemotePrefs].) */
    var apiOn: Boolean
        get() = p.getBoolean("on", false)
        set(v) = p.edit().putBoolean("on", v).apply()
    /** Id nguồn API đang chọn (fal-clarity, stability-conservative, stability-fast, replicate). */
    var engine: String
        get() = p.getString("engine", "").orEmpty()
        set(v) = p.edit().putString("engine", v).apply()

    fun config() = ExternalApi.Config(
        ExternalApi.PROVIDERS.map { it.first }.associateWith { key(it) }.filterValues { it.isNotBlank() }, replicateModel)

    companion object {
        /** •••••1234 */
        fun mask(key: String) = if (key.isEmpty()) "" else if (key.length > 8) "••••••" + key.takeLast(4) else "•".repeat(key.length)
    }
}
