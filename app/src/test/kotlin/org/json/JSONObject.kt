package org.json

open class JSONObject {
    private val nameValuePairs = LinkedHashMap<String, Any>()

    constructor()

    constructor(copyFrom: Map<*, *>?) {
        if (copyFrom == null) return
        for ((k, v) in copyFrom) {
            if (k == null) throw NullPointerException("key == null")
            nameValuePairs[k.toString()] = wrap(v)
        }
    }

    @Throws(JSONException::class)
    constructor(json: String) : this(JSONTokener(json))

    @Throws(JSONException::class)
    constructor(readFrom: JSONTokener) {
        val c = readFrom.nextClean()
        if (c != '{') throw readFrom.syntaxError("A JSONObject text must begin with '{'")
        if (readFrom.nextClean() == '}') return
        readFrom.back()
        while (true) {
            val nameObj = readFrom.nextValue()
            if (nameObj !is String) throw readFrom.syntaxError("JSONObject key must be a string")
            val separator = readFrom.nextClean()
            if (separator != ':') throw readFrom.syntaxError("Expected ':' after key $nameObj")
            val value = readFrom.nextValue()
            nameValuePairs[nameObj] = value
            when (readFrom.nextClean()) {
                ',' -> {
                    if (readFrom.nextClean() == '}') throw readFrom.syntaxError("Trailing comma in JSONObject")
                    readFrom.back()
                }
                '}' -> return
                else -> throw readFrom.syntaxError("Expected ',' or '}' in JSONObject")
            }
        }
    }

    open fun length(): Int = nameValuePairs.size

    open fun has(name: String): Boolean = nameValuePairs.containsKey(name)

    open fun isNull(name: String): Boolean {
        val value = nameValuePairs[name]
        return value == null || value === NULL
    }

    open fun remove(name: String): Any? = nameValuePairs.remove(name)

    open fun keys(): Iterator<String> = nameValuePairs.keys.iterator()

    open fun names(): JSONArray? = if (nameValuePairs.isEmpty()) null else JSONArray(nameValuePairs.keys)

    @Throws(JSONException::class)
    open fun put(name: String, value: Boolean): JSONObject = put(name, value as Any?)

    @Throws(JSONException::class)
    open fun put(name: String, value: Double): JSONObject {
        if (value.isNaN() || value.isInfinite()) throw JSONException("Forbidden numeric value: $value")
        return put(name, value as Any?)
    }

    @Throws(JSONException::class)
    open fun put(name: String, value: Int): JSONObject = put(name, value as Any?)

    @Throws(JSONException::class)
    open fun put(name: String, value: Long): JSONObject = put(name, value as Any?)

    @Throws(JSONException::class)
    open fun put(name: String?, value: Any?): JSONObject {
        if (name == null) throw JSONException("Names must be non-null")
        if (value == null) {
            nameValuePairs.remove(name)
            return this
        }
        nameValuePairs[name] = wrap(value)
        return this
    }

    @Throws(JSONException::class)
    open fun putOpt(name: String?, value: Any?): JSONObject {
        if (name == null || value == null) return this
        return put(name, value)
    }

    @Throws(JSONException::class)
    open fun get(name: String): Any = nameValuePairs[name] ?: throw JSONException("No value for $name")

    open fun opt(name: String?): Any? = if (name == null) null else nameValuePairs[name]

    @Throws(JSONException::class)
    open fun getBoolean(name: String): Boolean {
        val obj = get(name)
        return toBoolean(obj) ?: throw typeMismatch(name, obj, "boolean")
    }

    open fun optBoolean(name: String): Boolean = optBoolean(name, false)

    open fun optBoolean(name: String, fallback: Boolean): Boolean = toBoolean(opt(name)) ?: fallback

    @Throws(JSONException::class)
    open fun getDouble(name: String): Double {
        val obj = get(name)
        return toDouble(obj) ?: throw typeMismatch(name, obj, "double")
    }

    open fun optDouble(name: String): Double = optDouble(name, Double.NaN)

    open fun optDouble(name: String, fallback: Double): Double = toDouble(opt(name)) ?: fallback

    @Throws(JSONException::class)
    open fun getInt(name: String): Int {
        val obj = get(name)
        return toInteger(obj) ?: throw typeMismatch(name, obj, "int")
    }

    open fun optInt(name: String): Int = optInt(name, 0)

    open fun optInt(name: String, fallback: Int): Int = toInteger(opt(name)) ?: fallback

    @Throws(JSONException::class)
    open fun getLong(name: String): Long {
        val obj = get(name)
        return toLong(obj) ?: throw typeMismatch(name, obj, "long")
    }

    open fun optLong(name: String): Long = optLong(name, 0L)

    open fun optLong(name: String, fallback: Long): Long = toLong(opt(name)) ?: fallback

    @Throws(JSONException::class)
    open fun getString(name: String): String {
        val obj = get(name)
        return toStringValue(obj) ?: throw typeMismatch(name, obj, "String")
    }

    open fun optString(name: String): String = optString(name, "")

    open fun optString(name: String, fallback: String): String = toStringValue(opt(name)) ?: fallback

    @Throws(JSONException::class)
    open fun getJSONArray(name: String): JSONArray {
        val obj = get(name)
        return obj as? JSONArray ?: throw typeMismatch(name, obj, "JSONArray")
    }

    open fun optJSONArray(name: String): JSONArray? = opt(name) as? JSONArray

    @Throws(JSONException::class)
    open fun getJSONObject(name: String): JSONObject {
        val obj = get(name)
        return obj as? JSONObject ?: throw typeMismatch(name, obj, "JSONObject")
    }

    open fun optJSONObject(name: String): JSONObject? = opt(name) as? JSONObject

    override fun toString(): String = buildString { writeTo(this, 0, 0) }

    @Throws(JSONException::class)
    open fun toString(indentSpaces: Int): String = buildString { writeTo(this, indentSpaces, 0) }

    internal fun writeTo(sb: StringBuilder, indentSpaces: Int, depth: Int) {
        sb.append('{')
        if (nameValuePairs.isNotEmpty()) {
            var first = true
            for ((k, v) in nameValuePairs) {
                if (!first) sb.append(',')
                first = false
                if (indentSpaces > 0) {
                    sb.append('\n')
                    appendIndent(sb, indentSpaces * (depth + 1))
                }
                sb.append(quote(k))
                sb.append(if (indentSpaces > 0) ": " else ":")
                writeValue(sb, v, indentSpaces, depth + 1)
            }
            if (indentSpaces > 0) {
                sb.append('\n')
                appendIndent(sb, indentSpaces * depth)
            }
        }
        sb.append('}')
    }

    companion object {
        @JvmField
        val NULL: Any = object : Any() {
            override fun equals(other: Any?): Boolean = other === this || other == null
            override fun hashCode(): Int = 0
            override fun toString(): String = "null"
        }

        internal fun writeValue(sb: StringBuilder, value: Any?, indentSpaces: Int, depth: Int) {
            when {
                value == null || value === NULL -> sb.append("null")
                value is JSONObject -> value.writeTo(sb, indentSpaces, depth)
                value is JSONArray -> value.writeTo(sb, indentSpaces, depth)
                value is Boolean || value is Number -> sb.append(value)
                else -> sb.append(quote(value.toString()))
            }
        }

        internal fun appendIndent(sb: StringBuilder, count: Int) {
            repeat(count) { sb.append(' ') }
        }

        @JvmStatic
        fun quote(data: String?): String {
            if (data == null) return "\"\""
            return buildString(data.length + 2) {
                append('"')
                for (c in data) {
                    when (c) {
                        '"' -> append("\\\"")
                        '\\' -> append("\\\\")
                        '\t' -> append("\\t")
                        '\b' -> append("\\b")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\u000c' -> append("\\f")
                        else -> if (c.code <= 0x1F) append("\\u%04x".format(c.code)) else append(c)
                    }
                }
                append('"')
            }
        }

        @JvmStatic
        fun wrap(o: Any?): Any {
            if (o == null || o === NULL) return NULL
            if (o is JSONArray || o is JSONObject) return o
            if (o is Collection<*>) return JSONArray(o)
            if (o is Map<*, *>) return JSONObject(o)
            if (o is Boolean || o is Byte || o is Char || o is Double || o is Float ||
                o is Int || o is Long || o is Short || o is String
            ) return o
            return o.toString()
        }

        internal fun toBoolean(value: Any?): Boolean? = when (value) {
            is Boolean -> value
            is String -> when {
                value.equals("true", ignoreCase = true) -> true
                value.equals("false", ignoreCase = true) -> false
                else -> null
            }
            else -> null
        }

        internal fun toDouble(value: Any?): Double? = when (value) {
            is Double -> value
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        }

        internal fun toInteger(value: Any?): Int? = when (value) {
            is Int -> value
            is Number -> value.toInt()
            is String -> value.toDoubleOrNull()?.toInt()
            else -> null
        }

        internal fun toLong(value: Any?): Long? = when (value) {
            is Long -> value
            is Number -> value.toLong()
            is String -> value.toDoubleOrNull()?.toLong()
            else -> null
        }

        internal fun toStringValue(value: Any?): String? = when {
            value is String -> value
            value != null && value !== NULL -> value.toString()
            else -> null
        }

        internal fun typeMismatch(indexOrName: Any, actual: Any?, requiredType: String): JSONException =
            if (actual == null) JSONException("Value at $indexOrName is null")
            else JSONException("Value $actual at $indexOrName of type ${actual::class.java.name} cannot be converted to $requiredType")
    }
}
