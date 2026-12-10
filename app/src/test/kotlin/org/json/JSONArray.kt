package org.json

open class JSONArray {
    private val values = ArrayList<Any>()

    constructor()

    constructor(copyFrom: Collection<*>?) {
        if (copyFrom == null) return
        for (item in copyFrom) {
            values.add(JSONObject.wrap(item))
        }
    }

    @Throws(JSONException::class)
    constructor(json: String) : this(JSONTokener(json))

    @Throws(JSONException::class)
    constructor(readFrom: JSONTokener) {
        val c = readFrom.nextClean()
        if (c != '[') throw readFrom.syntaxError("A JSONArray text must start with '['")
        if (readFrom.nextClean() == ']') return
        readFrom.back()
        while (true) {
            values.add(readFrom.nextValue())
            when (readFrom.nextClean()) {
                ',' -> {
                    if (readFrom.nextClean() == ']') throw readFrom.syntaxError("Trailing comma in JSONArray")
                    readFrom.back()
                }
                ']' -> return
                else -> throw readFrom.syntaxError("Expected ',' or ']' in JSONArray")
            }
        }
    }

    open fun length(): Int = values.size

    open fun isNull(index: Int): Boolean {
        val value = opt(index)
        return value == null || value === JSONObject.NULL
    }

    open fun remove(index: Int): Any? =
        if (index < 0 || index >= values.size) null else values.removeAt(index)

    open fun put(value: Boolean): JSONArray = put(value as Any?)

    @Throws(JSONException::class)
    open fun put(value: Double): JSONArray {
        if (value.isNaN() || value.isInfinite()) throw JSONException("Forbidden numeric value: $value")
        return put(value as Any?)
    }

    open fun put(value: Int): JSONArray = put(value as Any?)

    open fun put(value: Long): JSONArray = put(value as Any?)

    open fun put(value: Any?): JSONArray {
        values.add(JSONObject.wrap(value))
        return this
    }

    @Throws(JSONException::class)
    open fun put(index: Int, value: Boolean): JSONArray = put(index, value as Any?)

    @Throws(JSONException::class)
    open fun put(index: Int, value: Double): JSONArray {
        if (value.isNaN() || value.isInfinite()) throw JSONException("Forbidden numeric value: $value")
        return put(index, value as Any?)
    }

    @Throws(JSONException::class)
    open fun put(index: Int, value: Int): JSONArray = put(index, value as Any?)

    @Throws(JSONException::class)
    open fun put(index: Int, value: Long): JSONArray = put(index, value as Any?)

    @Throws(JSONException::class)
    open fun put(index: Int, value: Any?): JSONArray {
        if (index < 0) throw JSONException("JSONArray[$index] not found")
        while (values.size <= index) values.add(JSONObject.NULL)
        values[index] = JSONObject.wrap(value)
        return this
    }

    @Throws(JSONException::class)
    open fun get(index: Int): Any {
        if (index < 0 || index >= values.size) throw JSONException("JSONArray[$index] not found")
        return values[index]
    }

    open fun opt(index: Int): Any? = if (index < 0 || index >= values.size) null else values[index]

    @Throws(JSONException::class)
    open fun getBoolean(index: Int): Boolean {
        val obj = get(index)
        return JSONObject.toBoolean(obj) ?: throw JSONObject.typeMismatch(index, obj, "boolean")
    }

    open fun optBoolean(index: Int): Boolean = optBoolean(index, false)

    open fun optBoolean(index: Int, fallback: Boolean): Boolean = JSONObject.toBoolean(opt(index)) ?: fallback

    @Throws(JSONException::class)
    open fun getDouble(index: Int): Double {
        val obj = get(index)
        return JSONObject.toDouble(obj) ?: throw JSONObject.typeMismatch(index, obj, "double")
    }

    open fun optDouble(index: Int): Double = optDouble(index, Double.NaN)

    open fun optDouble(index: Int, fallback: Double): Double = JSONObject.toDouble(opt(index)) ?: fallback

    @Throws(JSONException::class)
    open fun getInt(index: Int): Int {
        val obj = get(index)
        return JSONObject.toInteger(obj) ?: throw JSONObject.typeMismatch(index, obj, "int")
    }

    open fun optInt(index: Int): Int = optInt(index, 0)

    open fun optInt(index: Int, fallback: Int): Int = JSONObject.toInteger(opt(index)) ?: fallback

    @Throws(JSONException::class)
    open fun getLong(index: Int): Long {
        val obj = get(index)
        return JSONObject.toLong(obj) ?: throw JSONObject.typeMismatch(index, obj, "long")
    }

    open fun optLong(index: Int): Long = optLong(index, 0L)

    open fun optLong(index: Int, fallback: Long): Long = JSONObject.toLong(opt(index)) ?: fallback

    @Throws(JSONException::class)
    open fun getString(index: Int): String {
        val obj = get(index)
        return JSONObject.toStringValue(obj) ?: throw JSONObject.typeMismatch(index, obj, "String")
    }

    open fun optString(index: Int): String = optString(index, "")

    open fun optString(index: Int, fallback: String): String = JSONObject.toStringValue(opt(index)) ?: fallback

    @Throws(JSONException::class)
    open fun getJSONArray(index: Int): JSONArray {
        val obj = get(index)
        return obj as? JSONArray ?: throw JSONObject.typeMismatch(index, obj, "JSONArray")
    }

    open fun optJSONArray(index: Int): JSONArray? = opt(index) as? JSONArray

    @Throws(JSONException::class)
    open fun getJSONObject(index: Int): JSONObject {
        val obj = get(index)
        return obj as? JSONObject ?: throw JSONObject.typeMismatch(index, obj, "JSONObject")
    }

    open fun optJSONObject(index: Int): JSONObject? = opt(index) as? JSONObject

    override fun toString(): String = buildString { writeTo(this, 0, 0) }

    @Throws(JSONException::class)
    open fun toString(indentSpaces: Int): String = buildString { writeTo(this, indentSpaces, 0) }

    internal fun writeTo(sb: StringBuilder, indentSpaces: Int, depth: Int) {
        sb.append('[')
        if (values.isNotEmpty()) {
            for (i in values.indices) {
                if (i > 0) sb.append(',')
                if (indentSpaces > 0) {
                    sb.append('\n')
                    JSONObject.appendIndent(sb, indentSpaces * (depth + 1))
                }
                JSONObject.writeValue(sb, values[i], indentSpaces, depth + 1)
            }
            if (indentSpaces > 0) {
                sb.append('\n')
                JSONObject.appendIndent(sb, indentSpaces * depth)
            }
        }
        sb.append(']')
    }
}
