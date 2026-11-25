package vn.netanh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import vn.netanh.core.remote.MiniJson
import vn.netanh.core.remote.RemoteClient
import java.io.File
import java.net.ServerSocket

class RemoteTest {
    @Test fun jsonRoundTrip() {
        val m = MiniJson.obj("""{"a": 1, "b": [true, null, 2.5, "x\"yé"], "c": {"d": "Đã xong\n"}, "e": -3e2}""")
        assertEquals(1L, m["a"])
        assertEquals(listOf(true, null, 2.5, "x\"yé"), m["b"])
        assertEquals(mapOf("d" to "Đã xong\n"), m["c"])
        assertEquals(-300.0, m["e"])
        assertEquals(m, MiniJson.obj(MiniJson.write(m)))
    }

    @Test fun normalizeAddress() {
        assertEquals("http://192.168.1.5:8765", RemoteClient.normalize(" 192.168.1.5 "))
        assertEquals("http://192.168.1.5:9000", RemoteClient.normalize("192.168.1.5:9000/"))
        assertEquals("http://100.64.1.2:8765", RemoteClient.normalize("100.64.1.2"))
        assertEquals("https://anh.trycloudflare.com", RemoteClient.normalize("https://anh.trycloudflare.com/"))
        assertEquals("http://may-tinh.local:8765", RemoteClient.normalize("may-tinh.local"))
    }

    @Test fun unreachableServerAsksForFallback() {
        val port = ServerSocket(0).use { it.localPort } // cổng vừa đóng: chắc chắn không có gì nghe
        try {
            RemoteClient("127.0.0.1:$port", connectTimeoutMs = 1000).info()
            fail("phải lỗi")
        } catch (e: RemoteClient.RemoteError) {
            assertEquals(RemoteClient.Kind.UNREACHABLE, e.kind)
            assertTrue(e.fallbackLocal)
        }
    }

    /**
     * Chạy với máy chủ thật (python -m net_anh.server):
     * NETANH_SERVER=127.0.0.1 NETANH_CODE=123456 NETANH_IMAGE=anh.jpg NETANH_LEVEL=6 ./gradlew -PcoreOnly :core:test --tests '*RemoteTest*'
     */
    @Test fun realServer() {
        val addr = System.getenv("NETANH_SERVER")
        assumeTrue(addr != null)
        val c = RemoteClient(addr!!, System.getenv("NETANH_TOKEN"))
        val info = c.info()
        println("Máy chủ: ${info.label} (bản ${info.version})")
        if (c.token == null) {
            try {
                c.pair("000000x", "test")
            } catch (e: RemoteClient.RemoteError) {
                assertTrue(e.kind == RemoteClient.Kind.WRONG_CODE || e.kind == RemoteClient.Kind.SERVER)
            }
            c.pair(System.getenv("NETANH_CODE")!!, "JVM test")
        }
        c.ping()
        // không có token → UNAUTHORIZED, vẫn nên tự xử lý trên máy
        try {
            RemoteClient(addr, "sai").ping(); fail("phải lỗi")
        } catch (e: RemoteClient.RemoteError) {
            assertEquals(RemoteClient.Kind.UNAUTHORIZED, e.kind)
        }
        val img = File(System.getenv("NETANH_IMAGE")!!).readBytes()
        val steps = mutableListOf<String>()
        val r = c.enhance(img, level = System.getenv("NETANH_LEVEL") ?: "6", maxSide = 4096) { msg ->
            if (steps.lastOrNull() != msg) { steps += msg; println("  $msg") }
        }
        println("Xong: ${r.width}×${r.height}, ${r.seconds} s, ${r.mode} trên ${r.device}; ${r.notes}")
        println("Báo cáo: ${r.report}")
        assertTrue(r.jpeg.size > 1000 && r.jpeg[0] == 0xFF.toByte())
        System.getenv("NETANH_OUT")?.let { File(it).writeBytes(r.jpeg) }
    }
}
