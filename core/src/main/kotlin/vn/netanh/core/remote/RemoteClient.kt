package vn.netanh.core.remote

import vn.netanh.core.CancelToken
import vn.netanh.core.CancelledException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/**
 * Máy khách của chế độ máy chủ (bản PC: net_anh/server.py, API v1 trong docs/API_MAY_CHU.md).
 * Chỉ dùng java.net nên chạy được cả trên Android lẫn JVM (test). Gọi trên luồng nền.
 *
 * Địa chỉ: "192.168.1.5" (cổng mặc định 8765), "192.168.1.5:8765", "100.101.102.103" (Tailscale),
 * hoặc đầy đủ "https://ten.trycloudflare.com" (Cloudflare Tunnel, GPU thuê): cùng một API.
 */
class RemoteClient(
    address: String,
    var token: String? = null,
    private val connectTimeoutMs: Int = 4000,
    private val readTimeoutMs: Int = 30_000,
) {
    val baseUrl: String = normalize(address)

    data class ServerInfo(
        val name: String, val device: String, val gpu: Boolean, val version: String, val api: Int,
        val busy: Boolean = false, val queue: Int = 0, val address: String = "",
        /** Tham số thêm máy chủ hiểu (PC 0.10.1): restore, bg, subject, styles. Bản cũ hơn: rỗng. */
        val features: Set<String> = emptySet(),
        /** Nguồn xử lý máy chủ có (PC 0.16.0, API_NGOAI.md): "local" và các API ngoài đã có khoá trên máy chủ. Bản cũ: rỗng. */
        val engines: List<Engine> = emptyList(),
        /** Tab làm tay máy chủ chạy được (PC 0.30+, info["tabs"]); app dựng màn hình từ danh sách này. Bản cũ: rỗng. */
        val tabs: List<TabSpec> = emptyList(),
    ) {
        val label: String get() = "$name · $device"
        /** API ngoài (fal.ai, Stability, Replicate) máy chủ đã cấu hình; khoá nằm trên máy chủ, không bao giờ gửi cho điện thoại. */
        val externalEngines: List<Engine> get() = engines.filter { it.external }
    }

    /** Một nguồn xử lý của máy chủ. [price] / [note] hiện trong hộp đồng ý gửi ảnh ra ngoài. */
    data class Engine(val id: String, val label: String, val provider: String, val external: Boolean,
                      val price: String = "", val note: String = "")

    /** Một thanh của tab: giá trị nguyên theo đúng số của thanh bên PC (phần lớn 0..100, thanh hình −100..100, công tắc 0/1). */
    data class TabSlider(val key: String, val label: String, val min: Int, val max: Int, val default: Int)

    /** Lựa chọn của tab (kiểu trang điểm, kiểu áo, màu): [values] là các giá trị máy chủ nhận. */
    data class TabOption(val key: String, val label: String, val values: List<Pair<String, String>>, val type: String = "select") {
        /** Ô nhập chữ: [type] "color" (chuỗi #RRGGBB) hoặc "text"; còn lại là ô chọn trong [values]. */
        val isText: Boolean get() = type == "color" || type == "text"
    }

    data class TabSpec(val key: String, val label: String, val sliders: List<TabSlider>, val options: List<TabOption>)

    enum class Kind { UNREACHABLE, UNAUTHORIZED, WRONG_CODE, REJECTED, BUSY, SERVER, TIMEOUT }

    /** Lỗi khi dùng máy chủ; [fallbackLocal] = nên tự xử lý trên điện thoại thay thế. */
    class RemoteError(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
        val fallbackLocal: Boolean get() = kind != Kind.WRONG_CODE
    }

    /** Ảnh JPEG kết quả và báo cáo của máy chủ (khoá như Python: mode, device, seconds, width, height, notes, level…). */
    class Result(val jpeg: ByteArray, val report: Map<String, Any?>) {
        val seconds: Double get() = (report["seconds"] as? Number)?.toDouble() ?: 0.0
        val width: Int get() = (report["width"] as? Number)?.toInt() ?: 0
        val height: Int get() = (report["height"] as? Number)?.toInt() ?: 0
        val mode: String get() = report["mode"] as? String ?: ""
        val device: String get() = report["device"] as? String ?: ""
        val server: String get() = report["server"] as? String ?: ""
        @Suppress("UNCHECKED_CAST")
        val notes: List<String> get() = (report["notes"] as? List<Any?>)?.mapNotNull { it as? String } ?: emptyList()
    }

    private class Response(val code: Int, val body: ByteArray, val type: String) {
        val text: String get() = body.toString(Charsets.UTF_8)
        fun json(): Map<String, Any?> = runCatching { MiniJson.obj(text) }.getOrElse { emptyMap() }
        fun error(): String = json()["error"] as? String ?: "Máy chủ trả lỗi $code"
        fun errorCode(): String = json()["code"] as? String ?: ""
    }

    private fun call(method: String, path: String, body: ByteArray? = null, type: String = "application/json",
                     readTimeout: Int = readTimeoutMs): Response {
        val c = try {
            URL(baseUrl + path).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw RemoteError(Kind.UNREACHABLE, "Địa chỉ máy chủ không hợp lệ: $baseUrl", e)
        }
        try {
            c.requestMethod = method
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = readTimeout
            c.useCaches = false
            c.setRequestProperty("Accept", "application/json, image/jpeg")
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { out ->
                    var off = 0
                    while (off < body.size) { val n = minOf(256 * 1024, body.size - off); out.write(body, off, n); off += n }
                }
            }
            val code = c.responseCode
            val stream: InputStream? = if (code >= 400) c.errorStream else c.inputStream
            val bytes = stream?.use { readAll(it) } ?: ByteArray(0)
            return Response(code, bytes, c.contentType ?: "")
        } catch (e: SocketTimeoutException) {
            throw RemoteError(Kind.TIMEOUT, "Máy chủ không trả lời kịp ($baseUrl)", e)
        } catch (e: IOException) {
            throw RemoteError(Kind.UNREACHABLE, "Không kết nối được máy chủ $baseUrl (${e.javaClass.simpleName}). " +
                "Kiểm tra máy tính đang bật cửa sổ Máy chủ và cùng wifi.", e)
        } finally {
            c.disconnect()
        }
    }

    private fun fail(r: Response): Nothing {
        val kind = when {
            r.code == 401 -> Kind.UNAUTHORIZED
            r.code == 403 && r.errorCode() == "wrong_code" -> Kind.WRONG_CODE
            r.code == 429 -> Kind.WRONG_CODE
            r.code == 503 -> Kind.BUSY
            r.code in setOf(400, 413, 415) -> Kind.REJECTED
            r.code == 404 && r.errorCode().isEmpty() -> Kind.UNREACHABLE // không phải máy chủ Beauty HDR
            else -> Kind.SERVER
        }
        throw RemoteError(kind, r.error())
    }

    private fun parseInfo(m: Map<String, Any?>, address: String = baseUrl): ServerInfo {
        if (m["app"] != "netanh") throw RemoteError(Kind.UNREACHABLE, "Địa chỉ này không phải máy chủ Beauty HDR")
        return ServerInfo(
            name = m["name"] as? String ?: "?", device = m["device"] as? String ?: "?", gpu = m["gpu"] == true,
            version = m["version"] as? String ?: "?", api = (m["api"] as? Number)?.toInt() ?: 0,
            busy = m["busy"] == true, queue = (m["queue"] as? Number)?.toInt() ?: 0, address = address,
            features = (m["features"] as? List<*>)?.mapNotNull { it as? String }?.toSet() ?: emptySet(),
            engines = (m["engines"] as? List<*>)?.mapNotNull { e ->
                val o = e as? Map<*, *> ?: return@mapNotNull null
                val id = o["id"] as? String ?: return@mapNotNull null
                Engine(id, o["label"] as? String ?: id, o["provider"] as? String ?: "", o["external"] == true,
                    o["price"] as? String ?: "", o["note"] as? String ?: "")
            } ?: emptyList(),
            tabs = parseTabs(m["tabs"]),
        )
    }

    /** Thông tin máy chủ, không cần ghép nối. Dùng để kiểm tra máy chủ có đang bật không. */
    fun info(): ServerInfo {
        val r = call("GET", "/api/v1/info")
        if (r.code != 200) fail(r)
        val info = runCatching { parseInfo(MiniJson.obj(r.text)) }.getOrElse {
            throw it as? RemoteError ?: RemoteError(Kind.UNREACHABLE, "Địa chỉ này không phải máy chủ Beauty HDR")
        }
        if (info.api != API) throw RemoteError(Kind.SERVER, "Máy chủ dùng API ${info.api}, app cần API $API: hãy cập nhật")
        return info
    }

    /** Ghép nối bằng mã 6 số hiện trên máy tính → token (lưu lại, đặt vào [token]). */
    fun pair(code: String, deviceName: String): String {
        val body = MiniJson.write(mapOf("code" to code.filter { it.isDigit() }, "device" to deviceName)).toByteArray()
        val r = call("POST", "/api/v1/pair", body)
        if (r.code != 200) fail(r)
        val t = r.json()["token"] as? String ?: throw RemoteError(Kind.SERVER, "Máy chủ không trả token")
        token = t
        return t
    }

    /** Token còn hợp lệ không (ném UNAUTHORIZED nếu đã bị huỷ ghép nối). */
    fun ping(): ServerInfo {
        val r = call("GET", "/api/v1/ping")
        if (r.code != 200) fail(r)
        return parseInfo(r.json())
    }

    /**
     * Gửi ảnh, chờ xử lý (hỏi trạng thái mỗi [pollMs]), tải kết quả. [level]: "auto" hoặc "1".."6".
     * [phone]: khoá hãng (Phone.PROFILES) hoặc "auto" (máy chủ đọc EXIF). [maxSide]: cạnh dài tối đa của ảnh trả về.
     * Mất mạng ngắn khi đang chờ (đổi wifi, máy tính bận) được thử lại tới [retryMs] trước khi báo lỗi.
     */
    fun enhance(
        image: ByteArray, level: String = "6", phone: String = "auto", upscale: Int = 0, maxSide: Int = 4096,
        /** Tham số thêm (khôi phục ảnh cũ, đổi nền, preset đối tượng): xem [extraParams]. Máy chủ cũ bỏ qua. */
        extra: Map<String, String> = emptyMap(),
        /** Nguồn xử lý: "local" (pipeline của máy chủ) hoặc id API ngoài trong [ServerInfo.engines]. */
        engine: String = "local",
        /** Người dùng đã đồng ý gửi ảnh tới dịch vụ ngoài. Máy chủ từ chối (consent_required) nếu thiếu khi [engine] là API ngoài. */
        consent: Boolean = false,
        cancel: CancelToken? = null, timeoutMs: Long = 20 * 60_000L, pollMs: Long = 800, retryMs: Long = 30_000,
        onProgress: (String) -> Unit = {},
    ): Result {
        fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
        val q = "level=${enc(level)}&phone=${enc(phone)}&upscale=$upscale&max_side=$maxSide&quality=94" +
            (if (engine != "local" && engine.isNotBlank()) "&engine=${enc(engine)}" + (if (consent) "&consent=1" else "") else "") +
            extra.entries.joinToString("") { "&${enc(it.key)}=${enc(it.value)}" }
        return runJob(image, q, cancel, timeoutMs, pollMs, retryMs, onProgress)
    }

    /**
     * Chạy một tab làm tay trên máy chủ (PC 0.30+, API_TAB.md): gửi ảnh HIỆN TẠI, nhận ảnh cùng kích thước. [tab] là khoá trong
     * [ServerInfo.tabs]; [params] là các thanh và lựa chọn theo đúng số của PC (xem [TabSpec]). Mọi thanh = 0 thì ảnh y nguyên
     * (report["touched"] = false). Lỗi tab_unknown, tab_params: [Kind.REJECTED]; no_face: [Kind.SERVER] kèm lý do.
     */
    fun runTab(
        image: ByteArray, tab: String, params: Map<String, Any?>,
        cancel: CancelToken? = null, timeoutMs: Long = 10 * 60_000L, pollMs: Long = 600, retryMs: Long = 30_000,
        onProgress: (String) -> Unit = {},
    ): Result {
        fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
        val q = "tab=${enc(tab)}&params=${enc(MiniJson.write(params))}&quality=94"
        return runJob(image, q, cancel, timeoutMs, pollMs, retryMs, onProgress)
    }

    private fun runJob(image: ByteArray, q: String, cancel: CancelToken?, timeoutMs: Long, pollMs: Long, retryMs: Long,
                       onProgress: (String) -> Unit): Result {
        onProgress("Đang gửi ảnh lên máy chủ (${image.size / 1024} KB)…")
        val r = call("POST", "/api/v1/jobs?$q", image, "application/octet-stream", readTimeout = 120_000)
        if (r.code != 202) fail(r)
        val id = r.json()["id"] as? String ?: throw RemoteError(Kind.SERVER, "Máy chủ không trả mã việc")
        val start = System.currentTimeMillis()
        var lastOk = start
        while (true) {
            if (cancel?.cancelled == true) {
                runCatching { call("DELETE", "/api/v1/jobs/$id") }
                throw CancelledException()
            }
            if (System.currentTimeMillis() - start > timeoutMs) {
                runCatching { call("DELETE", "/api/v1/jobs/$id") }
                throw RemoteError(Kind.TIMEOUT, "Máy chủ xử lý quá lâu (hơn ${timeoutMs / 60_000} phút)")
            }
            Thread.sleep(pollMs)
            val st = try {
                call("GET", "/api/v1/jobs/$id").also { lastOk = System.currentTimeMillis() }
            } catch (e: RemoteError) {
                if (e.kind in setOf(Kind.UNREACHABLE, Kind.TIMEOUT) && System.currentTimeMillis() - lastOk < retryMs) {
                    onProgress("Mất kết nối máy chủ, đang thử lại…"); continue
                }
                throw e
            }
            if (st.code != 200) fail(st)
            val m = st.json()
            val pos = (m["position"] as? Number)?.toInt() ?: 0
            when (m["state"]) {
                "queued" -> onProgress(if (pos > 1) "Máy chủ đang bận: chờ ${pos - 1} ảnh phía trước" else "Đang chờ máy chủ…")
                "running" -> onProgress("Máy chủ: " + (m["progress"] as? String ?: "đang xử lý…"))
                "done" -> {
                    onProgress("Đang tải ảnh kết quả…")
                    val img = call("GET", "/api/v1/jobs/$id/result", readTimeout = 120_000)
                    if (img.code != 200) fail(img)
                    @Suppress("UNCHECKED_CAST")
                    return Result(img.body, m["report"] as? Map<String, Any?> ?: emptyMap())
                }
                "cancelled" -> throw CancelledException()
                "error" -> throw RemoteError(Kind.SERVER, "Máy chủ báo lỗi: ${m["error"] ?: "không rõ"}")
            }
        }
    }

    companion object {
        /**
         * Tham số thêm cho POST /api/v1/jobs từ thông số trên điện thoại: restore=1 (khôi phục ảnh cũ bản đầy đủ: vá xước,
         * nếp gãy bằng LaMa), bg=RRGGBB, subject, styles (kiểu mặt của bộ preset đang dùng, JSON).
         */
        fun extraParams(s: vn.netanh.core.Settings, stylesJson: String?): Map<String, String> {
            val m = LinkedHashMap<String, String>()
            if (s.restoring) m["restore"] = "1"
            s.bgColor?.let { m["bg"] = vn.netanh.core.Backdrop.toHex(it.toIntArray()) }
            m["subject"] = s.subject
            if (stylesJson != null && s.subject != "off") m["styles"] = stylesJson
            if (s.deshine > 0) m["deshine"] = "%.2f".format(java.util.Locale.ROOT, s.deshine.coerceIn(0.0, 1.0)) // máy tính PC 0.13+
            return m
        }

        /** Đọc info["tabs"]; chấp nhận giá trị lựa chọn dạng chuỗi hoặc {"value","label"}. Mục hỏng bị bỏ qua. */
        internal fun parseTabs(raw: Any?): List<TabSpec> = (raw as? List<*>)?.mapNotNull { t ->
            val o = t as? Map<*, *> ?: return@mapNotNull null
            val key = o["key"] as? String ?: return@mapNotNull null
            fun int(v: Any?, d: Int) = (v as? Number)?.toInt() ?: d
            val sliders = (o["sliders"] as? List<*>)?.mapNotNull { x ->
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val k = m["key"] as? String ?: return@mapNotNull null
                TabSlider(k, m["label"] as? String ?: k, int(m["min"], 0), int(m["max"], 100), int(m["default"], 0))
            } ?: emptyList()
            val options = (o["options"] as? List<*>)?.mapNotNull { x ->
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val k = m["key"] as? String ?: return@mapNotNull null
                // nhãn từng giá trị: value_labels dạng {giá trị: nhãn} hoặc danh sách cùng thứ tự với values
                val labels = m["value_labels"]
                val rawVals = m["values"] as? List<*> ?: emptyList<Any?>()
                val vals = rawVals.mapIndexedNotNull { i, v ->
                    when (v) {
                        is String -> v to ((labels as? Map<*, *>)?.get(v) as? String ?: (labels as? List<*>)?.getOrNull(i) as? String ?: v)
                        is Map<*, *> -> (v["value"] as? String ?: v["key"] as? String)?.let { it to (v["label"] as? String ?: it) }
                        else -> null
                    }
                }
                TabOption(k, m["label"] as? String ?: k, vals, m["type"] as? String ?: "select")
            } ?: emptyList()
            TabSpec(key, o["label"] as? String ?: key, sliders, options)
        } ?: emptyList()

        const val API = 1
        const val PORT = 8765
        const val DISCOVERY_PORT = 8766
        private val MAGIC = "NETANH_DISCOVER_V1".toByteArray()

        /** "192.168.1.5" → "http://192.168.1.5:8765"; địa chỉ có http(s):// giữ nguyên (bỏ "/" cuối). */
        fun normalize(address: String): String {
            val a = address.trim().trimEnd('/')
            if (a.startsWith("http://", true) || a.startsWith("https://", true)) return a
            val hostPort = a.substringBefore('/')
            val hasPort = hostPort.substringAfterLast(']').contains(':')
            return "http://" + if (hasPort) hostPort else "$hostPort:$PORT"
        }

        private fun readAll(s: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n) }
            return out.toByteArray()
        }

        /**
         * Tìm máy chủ Beauty HDR trong cùng wifi: phát gói UDP tới [broadcast] (mặc định 255.255.255.255; trên Android
         * nên thêm địa chỉ broadcast của mạng wifi), gom các máy trả lời trong [timeoutMs].
         */
        fun discover(timeoutMs: Int = 1500, broadcast: List<InetAddress> = emptyList(), port: Int = DISCOVERY_PORT): List<ServerInfo> {
            val found = LinkedHashMap<String, ServerInfo>()
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 300
                val targets = (broadcast + InetAddress.getByName("255.255.255.255")).distinct()
                val end = System.currentTimeMillis() + timeoutMs
                var nextSend = 0L
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end) {
                    if (System.currentTimeMillis() >= nextSend) { // gửi lại vài lần: UDP có thể rơi gói trên wifi
                        targets.forEach { t -> runCatching { sock.send(DatagramPacket(MAGIC, MAGIC.size, t, port)) } }
                        nextSend = System.currentTimeMillis() + 500
                    }
                    val p = DatagramPacket(buf, buf.size)
                    try { sock.receive(p) } catch (e: SocketTimeoutException) { continue } catch (e: IOException) { break }
                    val m = runCatching { MiniJson.obj(String(p.data, 0, p.length, Charsets.UTF_8)) }.getOrNull() ?: continue
                    if (m["app"] != "netanh") continue
                    val host = p.address.hostAddress ?: continue
                    val addr = "$host:${(m["port"] as? Number)?.toInt() ?: PORT}"
                    found[addr] = ServerInfo(
                        name = m["name"] as? String ?: host, device = m["device"] as? String ?: "?", gpu = m["gpu"] == true,
                        version = m["version"] as? String ?: "?", api = (m["api"] as? Number)?.toInt() ?: 0, address = addr,
                    )
                }
            }
            return found.values.toList()
        }
    }
}
