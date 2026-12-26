package com.voxyn.utils

/**
 * Lightweight, zero-dependency pure-Kotlin JSON parser and serializer.
 *
 * Ensures repository persistence works identically in Android runtime
 * and plain JVM unit tests where `org.json.*` stubs return default values.
 */
object SimpleJson {

    fun parse(raw: String): Any? {
        val parser = Parser(raw)
        parser.skipWs()
        if (parser.isEnd) return null
        val value = parser.parseValue()
        parser.skipWs()
        return if (parser.isEnd) value else null
    }

    @Suppress("UNCHECKED_CAST")
    fun parseArray(raw: String): List<Map<String, Any?>>? {
        val parsed = parse(raw) as? List<*> ?: return null
        return parsed.filterIsInstance<Map<String, Any?>>()
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(raw: String): Map<String, Any?>? = parse(raw) as? Map<String, Any?>

    fun stringify(value: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, value)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean, is Int, is Long -> sb.append(value.toString())
            is Float -> sb.append(if (value.isFinite()) value.toString() else "0")
            is Double -> sb.append(if (value.isFinite()) value.toString() else "0")
            is FloatArray -> {
                sb.append('[')
                for (i in value.indices) {
                    if (i > 0) sb.append(',')
                    sb.append(if (value[i].isFinite()) value[i].toString() else "0")
                }
                sb.append(']')
            }
            is List<*> -> {
                sb.append('[')
                value.forEachIndexed { idx, elem ->
                    if (idx > 0) sb.append(',')
                    writeValue(sb, elem)
                }
                sb.append(']')
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k.toString())
                    sb.append(':')
                    writeValue(sb, v)
                }
                sb.append('}')
            }
            else -> writeString(sb, value.toString())
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        var idx = 0
        val isEnd: Boolean get() = idx >= src.length

        fun skipWs() {
            while (idx < src.length && src[idx].isWhitespace()) idx++
        }

        fun parseValue(): Any? {
            skipWs()
            if (isEnd) throw IllegalArgumentException("Unexpected end of JSON")
            return when (src[idx]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            idx++ // skip '{'
            val map = linkedMapOf<String, Any?>()
            skipWs()
            if (idx < src.length && src[idx] == '}') {
                idx++
                return map
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                if (isEnd || src[idx] != ':') throw IllegalArgumentException("Expected ':' at $idx")
                idx++
                val v = parseValue()
                map[key] = v
                skipWs()
                if (isEnd) throw IllegalArgumentException("Unterminated JSON object")
                when (src[idx]) {
                    ',' -> idx++
                    '}' -> {
                        idx++
                        return map
                    }
                    else -> throw IllegalArgumentException("Unexpected char '${src[idx]}' at $idx")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            idx++ // skip '['
            val list = ArrayList<Any?>()
            skipWs()
            if (idx < src.length && src[idx] == ']') {
                idx++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWs()
                if (isEnd) throw IllegalArgumentException("Unterminated JSON array")
                when (src[idx]) {
                    ',' -> idx++
                    ']' -> {
                        idx++
                        return list
                    }
                    else -> throw IllegalArgumentException("Unexpected char '${src[idx]}' at $idx")
                }
            }
        }

        private fun parseString(): String {
            if (isEnd || src[idx] != '"') throw IllegalArgumentException("Expected string at $idx")
            idx++
            val sb = StringBuilder()
            while (idx < src.length) {
                val c = src[idx++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (isEnd) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = src[idx++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (idx + 4 > src.length) throw IllegalArgumentException("Bad unicode escape")
                                sb.append(src.substring(idx, idx + 4).toInt(16).toChar())
                                idx += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseBoolean(): Boolean {
            return if (src.startsWith("true", idx)) {
                idx += 4; true
            } else if (src.startsWith("false", idx)) {
                idx += 5; false
            } else {
                throw IllegalArgumentException("Expected boolean at $idx")
            }
        }

        private fun parseNull(): Any? {
            if (src.startsWith("null", idx)) {
                idx += 4
                return null
            }
            throw IllegalArgumentException("Expected null at $idx")
        }

        private fun parseNumber(): Number {
            val start = idx
            while (idx < src.length && src[idx] in "0123456789+-.eE") idx++
            val token = src.substring(start, idx)
            return if (token.contains('.') || token.contains('e', true)) {
                token.toDouble()
            } else {
                val l = token.toLong()
                if (l in Int.MIN_VALUE..Int.MAX_VALUE) l.toInt() else l
            }
        }
    }
}
