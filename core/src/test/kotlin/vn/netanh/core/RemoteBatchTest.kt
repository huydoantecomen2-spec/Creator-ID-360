package vn.netanh.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.netanh.core.remote.RemoteBatch
import vn.netanh.core.remote.RemoteClient
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Máy chủ giả (JDK HttpServer) theo API v1: kiểm Nguồn xử lý (engine/consent) và xử lý cả thư mục. */
class RemoteBatchTest {
    private lateinit var srv: HttpServer
    private val queries = CopyOnWriteArrayList<String>()
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(2000) { 1 }
    @Volatile private var failBody: String? = null // thân ảnh chứa chuỗi này → 415 bad_image
    @Volatile private var killAfter = Int.MAX_VALUE // sau chừng này việc: đóng máy chủ

    private fun reply(x: HttpExchange, code: Int, body: ByteArray, type: String = "application/json") {
        x.responseHeaders.add("Content-Type", type); x.sendResponseHeaders(code, body.size.toLong())
        x.responseBody.use { it.write(body) }
    }
    private fun json(x: HttpExchange, code: Int, s: String) = reply(x, code, s.toByteArray())

    @Before fun start() {
        srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/api/v1/info") { x ->
            json(x, 200, """{"app":"netanh","api":1,"version":"0.16.0","name":"PC","device":"GPU","gpu":true,
                "features":["restore","engine","settings"],
                "engines":[{"id":"local","label":"Máy chủ này","provider":"local","external":false,"price":"miễn phí","note":""},
                           {"id":"fal-clarity","label":"fal.ai Clarity","provider":"fal","external":true,"price":"0,03 USD/MP","note":"khuếch tán"}]}""")
        }
        srv.createContext("/api/v1/jobs") { x ->
            val path = x.requestURI.path
            when {
                x.requestMethod == "POST" -> {
                    val body = x.requestBody.readBytes()
                    queries += x.requestURI.rawQuery.orEmpty()
                    if (failBody != null && String(body, Charsets.ISO_8859_1).contains(failBody!!)) json(x, 415, """{"error":"ảnh hỏng","code":"bad_image"}""")
                    else if (queries.size > killAfter) json(x, 503, """{"error":"đầy","code":"queue_full"}""")
                    else json(x, 202, """{"id":"j${queries.size}","state":"queued","position":1}""")
                }
                path.endsWith("/result") -> reply(x, 200, jpeg, "image/jpeg")
                else -> json(x, 200, """{"id":"x","state":"done","report":{"mode":"portrait","device":"GPU","seconds":1.5,"width":10,"height":10,"engine":"local"}}""")
            }
        }
        srv.start()
    }
    @After fun stop() { srv.stop(0) }

    private fun client() = RemoteClient("127.0.0.1:${srv.address.port}", "tok", connectTimeoutMs = 1000)

    @Test fun infoListsEngines() {
        val i = client().info()
        assertEquals(listOf("local", "fal-clarity"), i.engines.map { it.id })
        assertEquals(listOf("fal-clarity"), i.externalEngines.map { it.id })
        assertEquals("0,03 USD/MP", i.externalEngines[0].price)
    }

    @Test fun engineAndConsentGoInQuery() {
        client().enhance(jpeg, engine = "fal-clarity", consent = true, pollMs = 10)
        client().enhance(jpeg, pollMs = 10)
        client().enhance(jpeg, engine = "local", consent = true, pollMs = 10)
        assertTrue(queries[0].contains("engine=fal-clarity") && queries[0].contains("consent=1"))
        assertFalse(queries[1].contains("engine") || queries[1].contains("consent"))
        assertFalse(queries[2].contains("engine") || queries[2].contains("consent")) // local: không gửi consent
    }

    @Test fun outNames() {
        assertEquals("IMG 01_net.jpg", RemoteBatch.outName("IMG 01.heic"))
        assertEquals("a_b_net.jpg", RemoteBatch.outName("a/b.png".substringAfterLast('/').let { "a:b.png" }))
        assertTrue(RemoteBatch.isImageName("x.JPG") && RemoteBatch.isImageName("a.heic"))
        assertFalse(RemoteBatch.isImageName("x_net.jpg") || RemoteBatch.isImageName(".hidden.jpg") || RemoteBatch.isImageName("note.txt"))
    }

    private fun items(vararg n: String) = n.map { name -> RemoteBatch.Item(name) { name.toByteArray() } }

    @Test fun folderSkipsExistingAndContinuesAfterBadImage() {
        failBody = "bad"
        val written = LinkedHashMap<String, ByteArray>()
        val progress = mutableListOf<String>()
        val s = RemoteBatch.run(client(), items("a.jpg", "bad.jpg", "c.jpg", "d.jpg"),
            exists = { it == "c_net.jpg" }, write = { n, b -> written[n] = b }, onProgress = { _, _, m -> progress += m })
        assertEquals(listOf("a.jpg", "d.jpg"), s.done)
        assertEquals(listOf("c.jpg"), s.skipped)
        assertEquals(listOf("bad.jpg"), s.failed.map { it.name })
        assertEquals(setOf("a_net.jpg", "d_net.jpg"), written.keys)
        assertTrue(written.values.all { it.contentEquals(jpeg) })
        assertEquals(0, s.remaining); assertNull(s.aborted)
        assertTrue(progress.any { it.startsWith("[3/4] c.jpg: đã có") })
    }

    @Test fun cancelStopsBetweenImages() {
        val t = CancelToken()
        val s = RemoteBatch.run(client(), items("a.jpg", "b.jpg", "c.jpg"), cancel = t, write = { _, _ -> },
            onProgress = { i, _, m -> if (i == 1 && m.endsWith("xong")) t.cancel() })
        assertEquals(listOf("a.jpg"), s.done)
        assertTrue(s.cancelled); assertEquals(2, s.remaining)
    }

    @Test fun serverGoneAbortsWithoutBlamingEveryImage() {
        val items = items("a.jpg", "b.jpg", "c.jpg")
        val c = client()
        val s = RemoteBatch.run(c, items, write = { n, _ -> if (n == "a_net.jpg") srv.stop(0) })
        assertEquals(listOf("a.jpg"), s.done)
        assertNotNull(s.aborted); assertTrue(s.failed.isEmpty()); assertEquals(2, s.remaining)
        assertTrue(s.text().contains("Dừng giữa chừng"))
    }

    @Test fun fullQueueRetriesThenAborts() {
        killAfter = 0
        val s = RemoteBatch.run(client(), items("a.jpg", "b.jpg"), write = { _, _ -> }, busyRetries = 2, busyWaitMs = 1)
        assertEquals(3, queries.size) // 1 lần + 2 lần thử lại
        assertEquals("máy chủ đầy hàng đợi", s.aborted)
    }

    @Test fun writeFailureIsPerImage() {
        val s = RemoteBatch.run(client(), items("a.jpg", "b.jpg"), write = { n, _ -> if (n == "a_net.jpg") error("hết chỗ trống") })
        assertEquals(listOf("b.jpg"), s.done); assertEquals("hết chỗ trống", s.failed.single().reason)
    }
}
