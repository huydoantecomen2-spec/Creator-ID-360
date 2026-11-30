package vn.netanh.core

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import vn.netanh.core.remote.MiniJson
import vn.netanh.core.remote.RemoteClient
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

/** Tab làm tay qua máy chủ (API "tab", PC 0.30+): đọc info["tabs"] và gửi tab=…&params=…. Máy chủ giả. */
class RemoteTabTest {
    private lateinit var srv: HttpServer
    private val queries = CopyOnWriteArrayList<String>()
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(2000) { 1 }

    @Before fun start() {
        srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/api/v1/info") { x ->
            val b = """{"app":"netanh","api":1,"version":"0.30.0","name":"PC","device":"GPU","gpu":true,"features":["tab"],
              "tabs":[{"key":"da","label":"Da","sliders":[{"key":"app_smooth","label":"Làm mịn","min":0,"max":100,"default":0},
                                                          {"key":"hinh","label":"Hình","min":-100,"max":100,"default":0}],"options":[]},
                      {"key":"makeup","label":"Trang điểm","sliders":[],
                       "options":[{"key":"level","label":"Mức","values":["nhe","vua",{"value":"dam","label":"Đậm"}]},{"bad":1}]},
                      {"key":"nen","label":"Thay nền","sliders":[],"options":[{"key":"color","label":"Màu nền","type":"color"},
                        {"key":"style","label":"Kiểu","values":["phang","tam"],"value_labels":{"phang":"Phẳng","tam":"Gradient tâm"}}]},
                      {"label":"hỏng"}]}""".toByteArray()
            x.responseHeaders.add("Content-Type", "application/json"); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        srv.createContext("/api/v1/jobs") { x ->
            val path = x.requestURI.path
            val (code, body, type) = when {
                x.requestMethod == "POST" -> { x.requestBody.readBytes(); queries += x.requestURI.rawQuery.orEmpty()
                    Triple(202, """{"id":"j1","state":"queued","position":1}""".toByteArray(), "application/json") }
                path.endsWith("/result") -> Triple(200, jpeg, "image/jpeg")
                else -> Triple(200, """{"id":"j1","state":"done","report":{"mode":"tab","tab":"da","touched":true,"skipped":["không dò được mặt thứ 2"],"notes":["ok"]}}""".toByteArray(), "application/json")
            }
            x.responseHeaders.add("Content-Type", type); x.sendResponseHeaders(code, body.size.toLong()); x.responseBody.use { it.write(body) }
        }
        srv.start()
    }
    @After fun stop() { srv.stop(0) }

    private fun client() = RemoteClient("127.0.0.1:${srv.address.port}", "tok", connectTimeoutMs = 1000)

    @Test fun infoListsTabs() {
        val t = client().info().tabs
        assertEquals(listOf("da", "makeup", "nen"), t.map { it.key }) // mục không có khoá bị bỏ
        assertEquals(listOf("app_smooth", "hinh"), t[0].sliders.map { it.key })
        assertEquals(-100, t[0].sliders[1].min)
        assertEquals(listOf("nhe" to "nhe", "vua" to "vua", "dam" to "Đậm"), t[1].options[0].values)
        assertEquals(1, t[1].options.size)
        val nen = t[2].options
        assertTrue(nen[0].isText && nen[0].type == "color")
        assertEquals(listOf("phang" to "Phẳng", "tam" to "Gradient tâm"), nen[1].values)
        assertTrue(!nen[1].isText)
    }

    @Test fun runTabSendsTabAndParams() {
        val r = client().runTab(jpeg, "da", mapOf("app_smooth" to 40, "items" to mapOf("son" to 70)), pollMs = 10)
        val q = queries.single().split("&").associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8") }
        assertEquals("da", q["tab"])
        assertEquals(mapOf("app_smooth" to 40L, "items" to mapOf("son" to 70L)), MiniJson.obj(q["params"]!!))
        assertTrue(!q.containsKey("level"))
        assertEquals("tab", r.mode)
        assertEquals(true, r.report["touched"])
        assertEquals(listOf("ok"), r.notes)
        assertTrue(r.jpeg.size > 1000)
    }
}
