package vn.netanh.core.remote

import vn.netanh.core.CancelToken
import vn.netanh.core.CancelledException
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Base64
import java.util.UUID

/**
 * Gọi thẳng API xử lý ảnh ngoài từ điện thoại bằng khoá người dùng tự nhập (cách của bản PC 0.16.0:
 * net_anh/providers.py + sources.py). Cùng ba dịch vụ, cùng giới hạn ảnh, cùng nội dung yêu cầu:
 * Gemini, OpenAI (gpt-image), Grok (xAI): model sửa ảnh theo lời nhắc (0.11.1, đúng lộ trình);
 * fal.ai Clarity Upscaler, Stability AI (Conservative, Fast), Replicate (model tự chọn).
 *
 * Không dính Android: app đưa ảnh đã chuẩn bị (bỏ EXIF, thu nhỏ theo [plan], nén lại) vào [run] và nhận byte ảnh kết quả.
 * Chỉ dùng java.net, kiểm thử được bằng máy chủ giả. Gọi trên luồng nền.
 */
object ExternalApi {
    const val CLOUDFLARE = "cloudflare"
    const val CF_DEFAULT_MODEL = "@cf/runwayml/stable-diffusion-v1-5-img2img"
    const val GEMINI = "gemini"
    const val OPENAI = "openai"
    const val GROK = "grok"
    const val FAL = "fal"
    const val STABILITY = "stability"
    const val REPLICATE = "replicate"

    /** Dịch vụ để người dùng nhập khoá: (khoá, tên hiện, trang tạo khoá). */
    val PROVIDERS = listOf(
        Triple(CLOUDFLARE, "Cloudflare Workers AI (cần Account ID)", "https://dash.cloudflare.com/profile/api-tokens"),
        Triple(GEMINI, "Google Gemini (sửa ảnh)", "https://aistudio.google.com/apikey"),
        Triple(OPENAI, "OpenAI gpt-image (sửa ảnh)", "https://platform.openai.com/api-keys"),
        Triple(GROK, "Grok xAI (sửa ảnh)", "https://console.x.ai"),
        Triple(FAL, "fal.ai (Clarity Upscaler)", "https://fal.ai/dashboard/keys"),
        Triple(STABILITY, "Stability AI (Upscale)", "https://platform.stability.ai/account/keys"),
        Triple(REPLICATE, "Replicate (model tự chọn)", "https://replicate.com/account/api-tokens"),
    )

    /** Một nguồn xử lý (giá và ghi chú hiện trong hộp đồng ý, giống bản PC). */
    data class Engine(val id: String, val label: String, val provider: String, val price: String, val note: String)

    class Config(
        val keys: Map<String, String> = emptyMap(),
        /** Replicate: "owner/name[:version]". */
        val replicateModel: String = "",
        val replicateImageField: String = "image",
        /** Cloudflare Workers AI: Account ID và model (rỗng = [CF_DEFAULT_MODEL]). */
        val cloudflareAccount: String = "",
        val cloudflareModel: String = "",
    ) {
        fun hasKey(provider: String) = !keys[provider].isNullOrBlank()
    }

    /** Các nguồn dùng được với [cfg] (đã có khoá; Replicate cần thêm model). */
    fun engines(cfg: Config): List<Engine> = buildList {
        val gen = "Model tạo ảnh: có thể vẽ lại chi tiết, chưa kiểm giữ khuôn mặt trên điện thoại"
        if (cfg.hasKey(CLOUDFLARE) && cfg.cloudflareAccount.isNotBlank()) add(Engine("cloudflare-flux", "Cloudflare SD 1.5 img2img (sửa ảnh)", CLOUDFLARE,
            "theo bảng giá Cloudflare Workers AI", "Vẽ lại ảnh cỡ ≤ 512 px: mất chi tiết, dễ đổi mặt, chưa kiểm giữ khuôn mặt trên điện thoại"))
        if (cfg.hasKey(GEMINI)) add(Engine("gemini-image", "Gemini (sửa ảnh)", GEMINI, "theo bảng giá Google, ~0,04 USD mỗi ảnh", gen))
        if (cfg.hasKey(OPENAI)) add(Engine("openai-image", "OpenAI gpt-image (sửa ảnh)", OPENAI, "theo bảng giá OpenAI, ~0,05–0,2 USD mỗi ảnh", gen))
        if (cfg.hasKey(GROK)) add(Engine("grok-image", "Grok (xAI, sửa ảnh)", GROK, "theo bảng giá xAI", gen))
        if (cfg.hasKey(FAL)) add(Engine("fal-clarity", "fal.ai Clarity (khuếch tán)", FAL, "~0,03 USD mỗi MP ảnh ra",
            "Ảnh rất mờ; có thể thêm chi tiết không có trong ảnh gốc"))
        if (cfg.hasKey(STABILITY)) {
            add(Engine("stability-conservative", "Stability Conservative", STABILITY, "40 credit mỗi ảnh", "Ảnh ra ~4 MP, ít bịa chi tiết"))
            add(Engine("stability-fast", "Stability Fast 4×", STABILITY, "2 credit mỗi ảnh", "Ảnh vào tối đa 1 MP, phóng 4×"))
        }
        if (cfg.hasKey(REPLICATE) && cfg.replicateModel.isNotBlank())
            add(Engine("replicate", "Replicate ${cfg.replicateModel.substringBefore(':')}", REPLICATE, "theo giây GPU", "Model tự chọn trên Replicate"))
    }

    class ApiError(val code: String, message: String, val status: Int = 0) : Exception(message)

    /** Việc phải làm với ảnh trước khi gửi: thu về cỡ này (không phóng to), nén tối đa [maxBytes] byte. */
    class Plan(val width: Int, val height: Int, val maxBytes: Int)

    private const val MAX_WAIT_MS = 600_000L
    private const val POLL_MS = 1500L

    /**
     * Cỡ gửi đi theo giới hạn từng API (bảng giống providers.py). Ném [ApiError] nếu ảnh không hợp: quá nhỏ, tỉ lệ cạnh
     * quá lệch với Stability.
     */
    fun plan(engineId: String, w: Int, h: Int, upscale: Int = 0): Plan {
        fun fit(maxPixels: Long, maxSide: Int = 0, minSide: Int = 0): Pair<Int, Int> {
            var f = 1.0
            if (maxPixels > 0 && w.toLong() * h > maxPixels) f = minOf(f, Math.sqrt(maxPixels.toDouble() / (w.toDouble() * h)))
            if (maxSide > 0 && maxOf(w, h) > maxSide) f = minOf(f, maxSide.toDouble() / maxOf(w, h))
            val nw = if (f < 1.0) maxOf(1, (w * f).toInt()) else w
            val nh = if (f < 1.0) maxOf(1, (h * f).toInt()) else h
            if (minSide > 0 && minOf(nw, nh) < minSide) throw ApiError("too_small", "Ảnh quá nhỏ cho API này (cạnh ngắn tối thiểu $minSide px)")
            return nw to nh
        }
        fun aspect() {
            if (maxOf(w, h).toDouble() / minOf(w, h) > 2.5) throw ApiError("bad_aspect", "Stability AI chỉ nhận ảnh có tỉ lệ cạnh trong khoảng 1:2,5 đến 2,5:1")
        }
        return when (engineId) {
            "fal-clarity" -> { val f = if (upscale == 4) 4 else 2; fit(16_000_000L / (f * f)).let { Plan(it.first, it.second, 8 shl 20) } }
            "stability-conservative" -> { aspect(); fit(9_437_184L, minSide = 64).let { Plan(it.first, it.second, 9 shl 20) } }
            "stability-fast" -> { aspect(); fit(1_048_576L, maxSide = 1536, minSide = 32).let { Plan(it.first, it.second, 9 shl 20) } }
            "gemini-image", "openai-image", "grok-image" -> fit(4_000_000L).let { Plan(it.first, it.second, 7 shl 20) }
            "cloudflare-flux" -> fit(512L * 512L, maxSide = 512).let { Plan(it.first, it.second, 4 shl 20) }
            "replicate" -> fit(4_000_000L).let { Plan(it.first, it.second, 8 shl 20) }
            else -> throw ApiError("bad_engine", "Nguồn xử lý không có: $engineId")
        }
    }

    // ---------------------------------------------------------------- HTTP (thay được trong test)

    class Resp(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    fun interface Http { fun call(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): Resp }

    val URL_HTTP = Http { method, url, headers, body, timeoutMs ->
        val c = try { URL(url).openConnection() as HttpURLConnection } catch (e: Exception) {
            throw ApiError("network", "Địa chỉ API không hợp lệ")
        }
        try {
            c.requestMethod = method; c.connectTimeout = 15_000; c.readTimeout = timeoutMs; c.useCaches = false
            c.setRequestProperty("User-Agent", "BeautyHDR-Android")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true; c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { o -> var off = 0; while (off < body.size) { val n = minOf(256 * 1024, body.size - off); o.write(body, off, n); off += n } }
            }
            val code = c.responseCode
            val bytes = (if (code >= 400) c.errorStream else c.inputStream)?.use { s ->
                val o = ByteArrayOutputStream(); val b = ByteArray(64 * 1024)
                while (true) { val n = s.read(b); if (n < 0) break; o.write(b, 0, n) }
                o.toByteArray()
            } ?: ByteArray(0)
            Resp(code, c.headerFields.filterKeys { it != null }.mapValues { it.value.lastOrNull().orEmpty() }, bytes)
        } catch (e: SocketTimeoutException) {
            throw ApiError("network", "API không trả lời kịp")
        } catch (e: java.io.IOException) {
            throw ApiError("network", "Không kết nối được API (${e.javaClass.simpleName}). Kiểm tra mạng.")
        } finally { c.disconnect() }
    }

    private fun statusCode(s: Int) = when (s) {
        401 -> "bad_key"; 403 -> "forbidden"; 402 -> "no_credit"; 413 -> "too_large"; 422 -> "rejected"; 429 -> "rate_limited"; else -> "api_error"
    }

    private fun jsonOrError(r: Resp, who: String): Map<String, Any?> {
        val obj = runCatching { MiniJson.obj(r.body.toString(Charsets.UTF_8)) }.getOrElse { emptyMap() }
        if (r.status >= 400) {
            var t = r.body.toString(Charsets.UTF_8).take(200)
            for (k in listOf("detail", "error", "errors", "message", "name")) {
                val v = obj[k] ?: continue
                if (v == "" || v == false) continue
                t = (if (v is List<*>) v.joinToString(", ") else v.toString()).take(300); break
            }
            throw ApiError(statusCode(r.status), "$who trả lỗi ${r.status}: $t", r.status)
        }
        return obj
    }

    private fun dataUri(data: ByteArray, mime: String) = "data:$mime;base64," + Base64.getEncoder().encodeToString(data)

    private fun multipart(fields: Map<String, String>, name: String, fileName: String, data: ByteArray, mime: String): Pair<ByteArray, String> {
        val b = "----netanh" + UUID.randomUUID().toString().replace("-", "")
        val o = ByteArrayOutputStream()
        fun w(s: String) = o.write(s.toByteArray())
        fields.forEach { (k, v) -> w("--$b\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n") }
        w("--$b\r\nContent-Disposition: form-data; name=\"$name\"; filename=\"$fileName\"\r\nContent-Type: $mime\r\n\r\n")
        o.write(data); w("\r\n--$b--\r\n")
        return o.toByteArray() to "multipart/form-data; boundary=$b"
    }

    private fun check(cancel: CancelToken?, t0: Long, onCancel: () -> Unit) {
        if (cancel?.cancelled == true) { runCatching(onCancel); throw CancelledException() }
        if (System.currentTimeMillis() - t0 > MAX_WAIT_MS) throw ApiError("timeout", "API xử lý quá ${MAX_WAIT_MS / 60_000} phút")
    }

    /**
     * Gửi [data] (đã bỏ EXIF, đúng cỡ [plan]) tới [engine] bằng khoá trong [cfg]; trả byte ảnh kết quả (PNG/JPEG/WebP).
     * Huỷ → [CancelledException] (và huỷ việc bên fal.ai / Replicate). Lỗi dịch vụ → [ApiError] để app tự xử lý trên máy.
     */
    fun run(
        engine: Engine, cfg: Config, data: ByteArray, mime: String, upscale: Int = 0, cancel: CancelToken? = null,
        say: (String) -> Unit = {}, http: Http = URL_HTTP, pollMs: Long = POLL_MS,
    ): ByteArray {
        val key = cfg.keys[engine.provider]?.takeIf { it.isNotBlank() } ?: throw ApiError("bad_key", "Chưa nhập khoá ${engine.label}")
        return when (engine.id) {
            "cloudflare-flux" -> cloudflare(key, cfg, data, mime, say, http)
            "gemini-image" -> gemini(key, data, mime, say, http)
            "openai-image" -> openai(key, data, mime, say, http)
            "grok-image" -> grok(key, data, mime, say, http)
            "fal-clarity" -> fal(key, data, mime, upscale, cancel, say, http, pollMs)
            "stability-conservative" -> stability(key, "conservative", mapOf("prompt" to "high quality portrait photo, natural skin texture, sharp details",
                "creativity" to "0.25"), data, mime, say, http)
            "stability-fast" -> stability(key, "fast", emptyMap(), data, mime, say, http)
            "replicate" -> replicate(key, cfg, data, mime, cancel, say, http, pollMs)
            else -> throw ApiError("bad_engine", "Nguồn xử lý không có: ${engine.id}")
        }
    }

    private fun fetchImage(url: String, http: Http, headers: Map<String, String> = emptyMap()): ByteArray {
        if (url.startsWith("data:")) return Base64.getDecoder().decode(url.substringAfter(','))
        val r = http.call("GET", url, headers, null, 120_000)
        if (r.status >= 400) throw ApiError("bad_output", "Không tải được ảnh kết quả (${r.status})", r.status)
        return r.body
    }

    /** Lời nhắc giống bản PC (providers.DEFAULT_PROMPT): giữ nguyên người, không làm đẹp. */
    private const val PROMPT = "Restore and enhance this photo: make it sharper and clearer, reduce noise and blur, keep natural skin " +
        "texture and fine details. Do not change the person's identity, face shape, expression, age, clothing, " +
        "pose, background or composition. Do not beautify, retouch or add anything. Return the same photo, " +
        "just higher quality."

    private fun b64(s: String): ByteArray = try { Base64.getDecoder().decode(s) } catch (e: IllegalArgumentException) {
        throw ApiError("bad_output", "API trả ảnh không đọc được")
    }

    /** Cloudflare Workers AI: SD 1.5 img2img (JSON, trả PNG nhị phân) hoặc FLUX (multipart) nếu model có "flux". */
    private fun cloudflare(key: String, cfg: Config, data: ByteArray, mime: String, say: (String) -> Unit, http: Http): ByteArray {
        val acct = cfg.cloudflareAccount.trim()
        if (acct.isEmpty() || !acct.all { it.isLetterOrDigit() }) throw ApiError("bad_key", "Cloudflare: thiếu hoặc sai Account ID")
        val model = cfg.cloudflareModel.ifBlank { CF_DEFAULT_MODEL }
        val url = "https://api.cloudflare.com/client/v4/accounts/$acct/ai/run/$model"
        say("Đang gửi ảnh lên Cloudflare Workers AI…")
        val r = if ("flux" in model) {
            val (body, ctype) = multipart(mapOf("prompt" to PROMPT, "width" to "1024", "height" to "1024"), "input_image_0",
                if ("png" in mime) "anh.png" else "anh.jpg", data, mime)
            http.call("POST", url, mapOf("Authorization" to "Bearer $key", "Content-Type" to ctype), body, 300_000)
        } else {
            val body = MiniJson.write(mapOf("prompt" to "HDR beauty retouch, natural skin tones, high detail, same person, same face, same pose",
                "image_b64" to Base64.getEncoder().encodeToString(data), "strength" to 0.4, "num_steps" to 20)).toByteArray()
            http.call("POST", url, mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"), body, 300_000)
        }
        if (r.status < 400 && r.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value?.startsWith("image/") == true) return r.body
        val out = jsonOrError(r, "Cloudflare")
        val res = (out["result"] as? Map<*, *>) ?: out
        (res["image"] as? String)?.takeIf { it.isNotBlank() }?.let { return b64(it.substringAfter(',')) }
        throw ApiError("bad_output", "Cloudflare không trả ảnh")
    }

    private fun gemini(key: String, data: ByteArray, mime: String, say: (String) -> Unit, http: Http): ByteArray {
        val body = MiniJson.write(mapOf(
            "contents" to listOf(mapOf("parts" to listOf(mapOf("text" to PROMPT),
                mapOf("inline_data" to mapOf("mime_type" to mime, "data" to Base64.getEncoder().encodeToString(data)))))),
            "generationConfig" to mapOf("responseModalities" to listOf("IMAGE")))).toByteArray()
        say("Đang gửi ảnh lên Gemini…")
        val out = jsonOrError(http.call("POST", "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent",
            mapOf("x-goog-api-key" to key, "Content-Type" to "application/json"), body, 300_000), "Gemini")
        (out["promptFeedback"] as? Map<*, *>)?.get("blockReason")?.let { throw ApiError("rejected", "Gemini chặn ảnh này ($it)") }
        for (cand in out["candidates"] as? List<*> ?: emptyList<Any?>()) {
            val parts = ((cand as? Map<*, *>)?.get("content") as? Map<*, *>)?.get("parts") as? List<*> ?: continue
            for (part in parts) {
                val blob = ((part as? Map<*, *>)?.get("inlineData") ?: (part as? Map<*, *>)?.get("inline_data")) as? Map<*, *> ?: continue
                (blob["data"] as? String)?.let { return b64(it) }
            }
        }
        throw ApiError("bad_output", "Gemini không trả ảnh (có thể bị bộ lọc nội dung chặn)")
    }

    private fun firstImage(out: Map<String, Any?>, who: String, http: Http): ByteArray {
        val item = (out["data"] as? List<*>)?.firstOrNull() as? Map<*, *>
        (item?.get("b64_json") as? String)?.let { return b64(it) }
        (item?.get("url") as? String)?.let { return fetchImage(it, http) }
        throw ApiError("bad_output", "$who không trả ảnh")
    }

    private fun openai(key: String, data: ByteArray, mime: String, say: (String) -> Unit, http: Http): ByteArray {
        val (body, ctype) = multipart(mapOf("model" to "gpt-image-1", "prompt" to PROMPT, "size" to "auto", "n" to "1",
            "input_fidelity" to "high"), "image", if ("png" in mime) "anh.png" else "anh.jpg", data, mime)
        say("Đang gửi ảnh lên OpenAI…")
        val out = jsonOrError(http.call("POST", "https://api.openai.com/v1/images/edits",
            mapOf("Authorization" to "Bearer $key", "Content-Type" to ctype), body, 300_000), "OpenAI")
        return firstImage(out, "OpenAI", http)
    }

    private fun grok(key: String, data: ByteArray, mime: String, say: (String) -> Unit, http: Http): ByteArray {
        val body = MiniJson.write(mapOf("model" to "grok-imagine-image-2.0", "prompt" to PROMPT,
            "image" to mapOf("url" to dataUri(data, mime)), "response_format" to "b64_json", "n" to 1)).toByteArray()
        say("Đang gửi ảnh lên Grok (xAI)…")
        val out = jsonOrError(http.call("POST", "https://api.x.ai/v1/images/edits",
            mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"), body, 300_000), "Grok")
        return firstImage(out, "Grok", http)
    }

    private fun fal(key: String, data: ByteArray, mime: String, upscale: Int, cancel: CancelToken?, say: (String) -> Unit, http: Http, pollMs: Long): ByteArray {
        val body = MiniJson.write(mapOf("image_url" to dataUri(data, mime), "upscale_factor" to (if (upscale == 4) 4 else 2),
            "creativity" to 0.25, "resemblance" to 0.75, "prompt" to "high quality photo, natural skin texture, sharp eyes",
            "enable_safety_checker" to true)).toByteArray()
        say("Đang gửi ảnh lên fal.ai…")
        val sub = jsonOrError(http.call("POST", "https://queue.fal.run/fal-ai/clarity-upscaler",
            mapOf("Authorization" to "Key $key", "Content-Type" to "application/json"), body, 120_000), "fal.ai")
        val statusUrl = sub["status_url"] as? String; val responseUrl = sub["response_url"] as? String
        val cancelUrl = sub["cancel_url"] as? String
        if (statusUrl == null || responseUrl == null) throw ApiError("api_error", "fal.ai không trả địa chỉ theo dõi việc")
        val auth = mapOf("Authorization" to "Key $key")
        val t0 = System.currentTimeMillis()
        while (true) {
            val s = jsonOrError(http.call("GET", statusUrl, auth, null, 120_000), "fal.ai")
            when (val st = s["status"]) {
                "COMPLETED" -> { if (s["error"] != null) throw ApiError("api_error", "fal.ai lỗi: ${s["error"]}"); break }
                "IN_QUEUE" -> say("fal.ai: đang chờ (vị trí ${s["queue_position"] ?: "?"})")
                "IN_PROGRESS" -> say("fal.ai: đang xử lý…")
                else -> throw ApiError("api_error", "fal.ai trả trạng thái lạ: $st")
            }
            check(cancel, t0) { cancelUrl?.let { http.call("PUT", it, auth, null, 20_000) } }
            Thread.sleep(pollMs)
        }
        val out = jsonOrError(http.call("GET", responseUrl, auth, null, 120_000), "fal.ai")
        val url = (out["image"] as? Map<*, *>)?.get("url") as? String ?: throw ApiError("bad_output", "fal.ai không trả ảnh")
        say("Đang tải ảnh kết quả từ fal.ai…")
        return fetchImage(url, http)
    }

    private fun stability(key: String, path: String, fields: Map<String, String>, data: ByteArray, mime: String, say: (String) -> Unit, http: Http): ByteArray {
        val (body, ctype) = multipart(mapOf("output_format" to "png") + fields, "image", if ("png" in mime) "anh.png" else "anh.jpg", data, mime)
        say("Đang gửi ảnh lên Stability AI…")
        val r = http.call("POST", "https://api.stability.ai/v2beta/stable-image/upscale/$path",
            mapOf("Authorization" to "Bearer $key", "Accept" to "image/*", "Content-Type" to ctype), body, 300_000)
        if (r.status >= 400) jsonOrError(r, "Stability AI")
        if (r.headers.entries.firstOrNull { it.key.equals("finish-reason", true) }?.value == "CONTENT_FILTERED")
            throw ApiError("rejected", "Stability AI chặn ảnh này theo bộ lọc nội dung")
        return r.body
    }

    private fun replicate(key: String, cfg: Config, data: ByteArray, mime: String, cancel: CancelToken?, say: (String) -> Unit, http: Http, pollMs: Long): ByteArray {
        val model = cfg.replicateModel
        val input = mapOf(cfg.replicateImageField to dataUri(data, mime))
        val (url, body) = if (':' in model || '/' !in model)
            "https://api.replicate.com/v1/predictions" to mapOf("version" to model, "input" to input)
        else "https://api.replicate.com/v1/models/$model/predictions" to mapOf("input" to input)
        say("Đang gửi ảnh lên Replicate…")
        var p = jsonOrError(http.call("POST", url, mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json", "Prefer" to "wait=55"),
            MiniJson.write(body).toByteArray(), 90_000), "Replicate")
        val auth = mapOf("Authorization" to "Bearer $key")
        val t0 = System.currentTimeMillis()
        while (p["status"] !in listOf("succeeded", "failed", "canceled")) {
            say("Replicate: ${p["status"] ?: "đang chờ"}…")
            @Suppress("UNCHECKED_CAST") val urls = p["urls"] as? Map<String, Any?>
            check(cancel, t0) { (urls?.get("cancel") as? String)?.let { http.call("POST", it, auth, null, 20_000) } }
            Thread.sleep(pollMs)
            val get = urls?.get("get") as? String ?: "https://api.replicate.com/v1/predictions/${p["id"]}"
            p = jsonOrError(http.call("GET", get, auth, null, 120_000), "Replicate")
        }
        if (p["status"] != "succeeded") throw ApiError("api_error", "Replicate: ${p["error"] ?: p["status"]}")
        var out = p["output"]
        if (out is List<*>) out = out.lastOrNull()
        if (out is Map<*, *>) out = out["image"] ?: out["url"]
        if (out !is String) throw ApiError("bad_output", "Replicate không trả ảnh (kiểm tra model)")
        say("Đang tải ảnh kết quả từ Replicate…")
        return fetchImage(out, http, auth)
    }
}
