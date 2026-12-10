package org.json

import java.math.BigDecimal

open class JSONTokener(input: String?) {
    private val source: String? = if (input != null && input.startsWith("\ufeff")) input.substring(1) else input
    private var pos: Int = 0

    open fun more(): Boolean = source != null && pos < source.length

    open operator fun next(): Char = if (more()) source!![pos++] else '\u0000'

    @Throws(JSONException::class)
    open fun next(c: Char): Char {
        val result = next()
        if (result != c) {
            throw syntaxError("Expected '$c' and instead saw '$result'")
        }
        return result
    }

    open fun back() {
        if (pos > 0) pos--
    }

    @Throws(JSONException::class)
    open fun nextClean(): Char {
        while (more()) {
            val c = source!![pos++]
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') continue
            return c
        }
        return '\u0000'
    }

    @Throws(JSONException::class)
    open fun nextValue(): Any {
        return when (val c = nextClean()) {
            '\u0000' -> throw syntaxError("End of input")
            '{' -> {
                back()
                JSONObject(this)
            }
            '[' -> {
                back()
                JSONArray(this)
            }
            '"', '\'' -> nextString(c)
            else -> {
                back()
                readLiteral()
            }
        }
    }

    @Throws(JSONException::class)
    open fun nextString(quote: Char): String {
        val builder = StringBuilder()
        while (more()) {
            val c = source!![pos++]
            if (c == quote) return builder.toString()
            if (c == '\\') {
                if (!more()) throw syntaxError("Unterminated escape sequence")
                when (val escaped = source[pos++]) {
                    'u' -> {
                        if (pos + 4 > source.length) throw syntaxError("Unterminated \\u escape")
                        val hex = source.substring(pos, pos + 4)
                        pos += 4
                        val code = hex.toIntOrNull(16) ?: throw syntaxError("Invalid \\u escape: $hex")
                        builder.append(code.toChar())
                    }
                    't' -> builder.append('\t')
                    'b' -> builder.append('\b')
                    'n' -> builder.append('\n')
                    'r' -> builder.append('\r')
                    'f' -> builder.append('\u000c')
                    '\'', '"', '\\', '/' -> builder.append(escaped)
                    else -> throw syntaxError("Illegal escape: \\$escaped")
                }
            } else {
                if (c.code < 0x20) throw syntaxError("Unescaped control character in JSON string")
                builder.append(c)
            }
        }
        throw syntaxError("Unterminated string")
    }

    @Throws(JSONException::class)
    private fun readLiteral(): Any {
        val start = pos
        while (more()) {
            val c = source!![pos]
            if ("{}[]/\\:,=;# \t\n\r\u000c".indexOf(c) >= 0) break
            pos++
        }
        val literal = source.orEmpty().substring(start, pos)
        if (literal.isEmpty()) throw syntaxError("Expected literal value")
        return when (literal) {
            "null" -> JSONObject.NULL
            "true" -> true
            "false" -> false
            else -> parseNumber(literal)
        }
    }

    @Throws(JSONException::class)
    private fun parseNumber(literal: String): Number {
        if (!NUMBER_PATTERN.matches(literal)) throw syntaxError("Invalid JSON literal: $literal")
        val isInteger = !literal.contains('.') && !literal.contains('e') && !literal.contains('E')
        if (isInteger) {
            val longVal = literal.toLongOrNull()
            if (longVal != null) {
                return if (longVal in Int.MIN_VALUE..Int.MAX_VALUE) longVal.toInt() else longVal
            }
            return BigDecimal(literal).toDouble()
        }
        val d = literal.toDoubleOrNull() ?: throw syntaxError("Invalid number: $literal")
        if (d.isNaN() || d.isInfinite()) throw syntaxError("Non-finite number: $literal")
        return d
    }

    open fun syntaxError(message: String): JSONException = JSONException("$message at index $pos")

    companion object {
        private val NUMBER_PATTERN = Regex("-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?")
    }
}
