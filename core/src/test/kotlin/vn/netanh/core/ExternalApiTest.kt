package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import vn.netanh.core.remote.ExternalApi
import vn.netanh.core.remote.ExternalApi.ApiError
import vn.netanh.core.remote.ExternalApi.Resp
import vn.netanh.core.remote.MiniJson

/** Bộ nối API ngoài với dịch vụ giả: kiểm yêu cầu gửi đi (khoá, địa chỉ, nội dung), thăm dò, huỷ, lỗi. */
class ExternalApiTest {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
    private val calls = mutableListOf<Triple<String, String, Map<String, String>>>()
    private val bodies = mutableListOf<String>()

    private fun json(code: Int, s: String) = Resp(code, mapOf("Content-Type" to "application/json"), s.toByteArray())
    private fun http(f: (String, String) -> Resp) = ExternalApi.Http { m, u, h, b, _ ->
        calls += Triple(m, u, h); bodies += b?.toString(Charsets.ISO_8859_1).orEmpty(); f(m, u)
    }

    private fun cfg() = ExternalApi.Config(mapOf("fal" to "FK", "stability" to "SK", "replicate" to "RK"), "owner/model")
    private fun engine(id: String) = ExternalApi.engines(cfg()).first { it.id == id }

    @Test fun enginesFollowKeys() {
        assertEquals(emptyList<String>(), ExternalApi.engines(ExternalApi.Config()).map { it.id })
        assertEquals(listOf("stability-conservative", "stability-fast"), ExternalApi.engines(ExternalApi.Config(mapOf("stability" to "k"))).map { it.id })
        assertEquals(listOf("fal-clarity", "stability-conservative", "stability-fast", "replicate"), ExternalApi.engines(cfg()).map { it.id })
        // Replicate cần model
        assertEquals(emptyList<String>(), ExternalApi.engines(ExternalApi.Config(mapOf("replicate" to "k"))).map { it.id })
    }

    @Test fun planLimits() {
        val a = ExternalApi.plan("stability-conservative", 6000, 4000)
        assertTrue(a.width.toLong() * a.height <= 9_437_184 && Math.abs(a.width.toDouble() / a.height - 1.5) < 0.01)
        val f = ExternalApi.plan("stability-fast", 4000, 3000)
        assertTrue(f.width.toLong() * f.height <= 1_048_576 && f.width <= 1536)
        val small = ExternalApi.plan("stability-conservative", 300, 200); assertEquals(300 to 200, small.width to small.height)
        val fal = ExternalApi.plan("fal-clarity", 6000, 6000, 4)
        assertTrue(fal.width.toLong() * fal.height <= 1_000_000)
        try { ExternalApi.plan("stability-fast", 3000, 1000); fail() } catch (e: ApiError) { assertEquals("bad_aspect", e.code) }
        try { ExternalApi.plan("stability-conservative", 40, 40); fail() } catch (e: ApiError) { assertEquals("too_small", e.code) }
    }

    @Test fun stabilitySendsKeyAndMultipart() {
        val out = ExternalApi.run(engine("stability-fast"), cfg(), byteArrayOf(1, 2, 3), "image/png", http = http { _, _ ->
            Resp(200, mapOf("finish-reason" to "SUCCESS"), png)
        })
        assertEquals(png.toList(), out.toList())
        assertEquals("https://api.stability.ai/v2beta/stable-image/upscale/fast", calls[0].second)
        assertEquals("Bearer SK", calls[0].third["Authorization"])
        assertTrue(bodies[0].contains("name=\"image\"") && bodies[0].contains("output_format"))
    }

    @Test fun stabilityFilteredAndErrors() {
        try {
            ExternalApi.run(engine("stability-fast"), cfg(), byteArrayOf(1), "image/png", http = http { _, _ -> Resp(200, mapOf("Finish-Reason" to "CONTENT_FILTERED"), png) })
            fail()
        } catch (e: ApiError) { assertEquals("rejected", e.code) }
        try {
            ExternalApi.run(engine("stability-fast"), cfg(), byteArrayOf(1), "image/png", http = http { _, _ -> json(402, """{"errors":["hết credit"]}""") })
            fail()
        } catch (e: ApiError) { assertEquals("no_credit", e.code); assertTrue(e.message!!.contains("hết credit")) }
        try {
            ExternalApi.run(engine("fal-clarity"), ExternalApi.Config(), byteArrayOf(1), "image/png"); fail()
        } catch (e: ApiError) { assertEquals("bad_key", e.code) }
    }

    @Test fun falQueuePollsThenDownloads() {
        var polls = 0
        val say = mutableListOf<String>()
        val out = ExternalApi.run(engine("fal-clarity"), cfg(), byteArrayOf(9), "image/png", upscale = 4, pollMs = 1, say = { say += it }, http = http { m, u ->
            when {
                m == "POST" -> json(200, """{"status_url":"https://q/s","response_url":"https://q/r","cancel_url":"https://q/c"}""")
                u == "https://q/s" -> json(200, if (++polls < 3) """{"status":"IN_QUEUE","queue_position":2}""" else """{"status":"COMPLETED"}""")
                u == "https://q/r" -> json(200, """{"image":{"url":"https://cdn/out.png"}}""")
                else -> Resp(200, emptyMap(), png)
            }
        })
        assertEquals(png.toList(), out.toList())
        assertEquals("Key FK", calls[0].third["Authorization"])
        val sent = MiniJson.obj(bodies[0])
        assertEquals(4L, sent["upscale_factor"]); assertTrue((sent["image_url"] as String).startsWith("data:image/png;base64,"))
        assertTrue(say.any { it.contains("vị trí 2") })
    }

    @Test fun cancelCallsProviderCancel() {
        val t = CancelToken()
        try {
            ExternalApi.run(engine("fal-clarity"), cfg(), byteArrayOf(9), "image/png", cancel = t, pollMs = 1, http = http { m, u ->
                when {
                    m == "POST" -> json(200, """{"status_url":"https://q/s","response_url":"https://q/r","cancel_url":"https://q/c"}""")
                    m == "PUT" -> json(200, "{}")
                    else -> { t.cancel(); json(200, """{"status":"IN_PROGRESS"}""") }
                }
            })
            fail()
        } catch (e: CancelledException) { assertTrue(calls.any { it.first == "PUT" && it.second == "https://q/c" }) }
    }

    @Test fun replicateVersionedPollsAndReadsOutput() {
        var n = 0
        val c = ExternalApi.Config(mapOf("replicate" to "RK"), "owner/model:abc123")
        val e = ExternalApi.engines(c).single()
        val out = ExternalApi.run(e, c, byteArrayOf(1), "image/jpeg", pollMs = 1, http = http { m, u ->
            when {
                m == "POST" -> json(201, """{"id":"p1","status":"starting","urls":{"get":"https://r/get"}}""")
                u == "https://r/get" -> json(200, if (++n < 2) """{"status":"processing","urls":{"get":"https://r/get"}}""" else """{"status":"succeeded","output":["https://r/o.png"]}""")
                else -> Resp(200, emptyMap(), png)
            }
        })
        assertEquals(png.toList(), out.toList())
        assertEquals("https://api.replicate.com/v1/predictions", calls[0].second)
        assertEquals("owner/model:abc123", MiniJson.obj(bodies[0])["version"])
    }

    @Test fun replicateFailedReports() {
        val c = ExternalApi.Config(mapOf("replicate" to "RK"), "owner/model")
        try {
            ExternalApi.run(ExternalApi.engines(c).single(), c, byteArrayOf(1), "image/jpeg", http = http { _, _ -> json(201, """{"status":"failed","error":"NSFW"}""") })
            fail()
        } catch (e: ApiError) { assertTrue(e.message!!.contains("NSFW")) }
        assertEquals("https://api.replicate.com/v1/models/owner/model/predictions", calls[0].second)
    }

    @Test fun geminiOpenaiGrokCallRightEndpoints() {
        val cfg = ExternalApi.Config(mapOf("gemini" to "GK", "openai" to "OK", "grok" to "XK"))
        assertEquals(listOf("gemini-image", "openai-image", "grok-image"), ExternalApi.engines(cfg).map { it.id })
        val png = java.util.Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))
        val seen = mutableListOf<Triple<String, Map<String, String>, String>>()
        val h = http { m, u ->
            seen += Triple(u, emptyMap(), "")
            when {
                u.startsWith("https://generativelanguage.googleapis.com/") -> json(200, """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"$png"}}]}}]}""")
                else -> json(200, """{"data":[{"b64_json":"$png"}]}""")
            }
        }
        for (id in listOf("gemini-image", "openai-image", "grok-image")) {
            val e = ExternalApi.engines(cfg).first { it.id == id }
            assertEquals(listOf<Byte>(1, 2, 3), ExternalApi.run(e, cfg, byteArrayOf(9), "image/png", http = h).toList())
        }
        assertEquals(listOf("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent",
            "https://api.openai.com/v1/images/edits", "https://api.x.ai/v1/images/edits"), seen.map { it.first })
    }

    @Test fun cloudflareImg2imgJson() {
        val cfg = ExternalApi.Config(mapOf("cloudflare" to "CK"), cloudflareAccount = "abc123")
        val e = ExternalApi.engines(cfg).first { it.id == "cloudflare-flux" }
        assertEquals(listOf("cloudflare-flux"), ExternalApi.engines(ExternalApi.Config(mapOf("cloudflare" to "CK"), cloudflareAccount = "abc123")).map { it.id })
        assertTrue(ExternalApi.engines(ExternalApi.Config(mapOf("cloudflare" to "CK"))).isEmpty())
        var sent = ""
        val out = ExternalApi.run(e, cfg, byteArrayOf(9), "image/png", http = ExternalApi.Http { m, u, h, b, _ ->
            sent = u + "|" + h["Authorization"] + "|" + b!!.toString(Charsets.UTF_8)
            Resp(200, mapOf("Content-Type" to "image/png"), byteArrayOf(5, 6))
        })
        assertEquals(listOf<Byte>(5, 6), out.toList())
        assertTrue(sent.startsWith("https://api.cloudflare.com/client/v4/accounts/abc123/ai/run/@cf/runwayml/stable-diffusion-v1-5-img2img|Bearer CK|"))
        assertTrue("\"strength\"" in sent && "image_b64" in sent && "num_steps" in sent)
        val p = ExternalApi.plan("cloudflare-flux", 4000, 3000)
        assertTrue(maxOf(p.width, p.height) <= 512)
    }
}
