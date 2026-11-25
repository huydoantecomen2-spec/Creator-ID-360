package vn.netanh.app.data

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.InetAddress

/** Máy chủ đã ghép nối (địa chỉ, token, tên) và lựa chọn "Chất lượng cao nhất". Lưu trong SharedPreferences riêng của app. */
class RemotePrefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("remote", Context.MODE_PRIVATE)

    var address: String
        get() = p.getString("address", "").orEmpty()
        set(v) = p.edit().putString("address", v).apply()
    var token: String?
        get() = p.getString("token", null)
        set(v) = p.edit().putString("token", v).apply()
    var serverName: String
        get() = p.getString("name", "").orEmpty()
        set(v) = p.edit().putString("name", v).apply()
    /** Bật "Chất lượng cao nhất": gửi ảnh lên máy chủ, lỗi thì tự xử lý trên điện thoại. */
    var enabled: Boolean
        get() = p.getBoolean("enabled", false)
        set(v) = p.edit().putBoolean("enabled", v).apply()
    /** Mức nét gửi lên máy chủ: "6" Cao nhất (mặc định), "5" Tối đa, "auto". */
    var level: String
        get() = p.getString("level", "6") ?: "6"
        set(v) = p.edit().putString("level", v).apply()

    val paired: Boolean get() = address.isNotBlank() && !token.isNullOrBlank()

    fun unpair() = p.edit().remove("token").remove("name").putBoolean("enabled", false).apply()

    companion object {
        /** Địa chỉ broadcast của mạng đang dùng (wifi), để tìm máy chủ trong mạng nhà. */
        fun broadcastAddresses(ctx: Context): List<InetAddress> {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return emptyList()
            return lp.linkAddresses.mapNotNull { la ->
                val a = la.address as? Inet4Address ?: return@mapNotNull null
                val prefix = la.prefixLength
                if (prefix !in 8..30) return@mapNotNull null
                val ip = a.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
                val bc = ip or ((1 shl (32 - prefix)) - 1)
                InetAddress.getByAddress(byteArrayOf((bc ushr 24).toByte(), (bc ushr 16).toByte(), (bc ushr 8).toByte(), bc.toByte()))
            }
        }
    }
}
