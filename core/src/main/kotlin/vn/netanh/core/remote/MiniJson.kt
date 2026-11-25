package vn.netanh.core.remote

/**
 * Bộ đọc/ghi JSON tối giản cho API máy chủ (core chạy cả trên JVM thuần nên không dùng org.json của Android).
 * Đối tượng → Map<String, Any?>, mảng → List<Any?>, số → Double hoặc Long, true/false, null, chuỗi.
 */
object MiniJson {
    fun parse(text: String): Any? = Parser(text).run { val v = value(); ws(); require(i == s.length) { "JSON thừa ký tự" }; v }

    @Suppress("UNCHECKED_CAST")
    fun obj(text: String): Map<String, Any?> = parse(text) as? Map<String, Any?> ?: throw IllegalArgumentException("Không phải đối tượng JSON")

    fun write(v: Any?): String = buildString { put(this, v) }

    private fun put(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> {
                sb.append('"')
                v.forEach { c ->
                    when {
                        c == '"' -> sb.append("\\\"")
                        c == '\\' -> sb.append("\\\\")
                        c == '\n' -> sb.append("\\n")
                        c == '\r' -> sb.append("\\r")
                        c == '\t' -> sb.append("\\t")
                        c < ' ' -> sb.append("\\u%04x".format(c.code))
                        else -> sb.append(c)
                    }
                }
                sb.append('"')
            }
            is Number, is Boolean -> sb.append(v.toString())
            is Map<*, *> -> {
                sb.append('{')
                v.entries.forEachIndexed { k, e -> if (k > 0) sb.append(','); put(sb, e.key.toString()); sb.append(':'); put(sb, e.value) }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                v.forEachIndexed { k, e -> if (k > 0) sb.append(','); put(sb, e) }
                sb.append(']')
            }
            else -> put(sb, v.toString())
        }
    }

    private class Parser(val s: String) {
        var i = 0

        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun value(): Any? {
            ws()
            require(i < s.length) { "JSON bị cụt" }
            return when (s[i]) {
                '{' -> {
                    i++
                    val m = LinkedHashMap<String, Any?>()
                    ws()
                    if (s[i] == '}') { i++; return m }
                    while (true) {
                        ws()
                        val k = string()
                        ws(); expect(':')
                        m[k] = value()
                        ws()
                        if (s[i] == ',') { i++; continue }
                        expect('}'); return m
                    }
                    @Suppress("UNREACHABLE_CODE") m
                }
                '[' -> {
                    i++
                    val l = ArrayList<Any?>()
                    ws()
                    if (s[i] == ']') { i++; return l }
                    while (true) {
                        l += value()
                        ws()
                        if (s[i] == ',') { i++; continue }
                        expect(']'); return l
                    }
                    @Suppress("UNREACHABLE_CODE") l
                }
                '"' -> string()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> number()
            }
        }

        fun expect(c: Char) { require(i < s.length && s[i] == c) { "JSON: cần '$c' ở vị trí $i" }; i++ }

        fun lit(word: String, v: Any?): Any? { require(s.startsWith(word, i)) { "JSON hỏng ở vị trí $i" }; i += word.length; return v }

        fun number(): Any {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val t = s.substring(st, i)
            require(t.isNotEmpty()) { "JSON hỏng ở vị trí $st" }
            return t.toLongOrNull() ?: t.toDouble()
        }

        fun string(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                require(i < s.length) { "JSON: chuỗi chưa đóng" }
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        val e = s[i++]
                        when (e) {
                            'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                            'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }
    }
}
