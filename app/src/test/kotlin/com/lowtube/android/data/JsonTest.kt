package com.lowtube.android.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {
    @Test
    fun parsesNestedObjectsArraysAndEscapes() {
        val raw = "\ufeff" + """
            {
              "title": "Line1\nLine2\t\"Q\"\\/\u0041",
              "count": 42,
              "big": 9000000000,
              "ratio": 1.5,
              "ok": true,
              "empty": null,
              "items": [1, "two", {"nested": false}]
            }
        """.trimIndent()
        val obj = JSONObject(raw)
        assertEquals("Line1\nLine2\t\"Q\"\\/A", obj.getString("title"))
        assertEquals(42, obj.getInt("count"))
        assertEquals(9000000000L, obj.getLong("big"))
        assertEquals(1.5, obj.getDouble("ratio"), 0.0001)
        assertTrue(obj.getBoolean("ok"))
        assertTrue(obj.isNull("empty"))
        assertEquals("", obj.optString("empty"))
        assertEquals("fallback", obj.optString("empty", "fallback"))

        val arr = obj.getJSONArray("items")
        assertEquals(3, arr.length())
        assertEquals(1, arr.getInt(0))
        assertEquals("two", arr.getString(1))
        assertFalse(arr.getJSONObject(2).getBoolean("nested"))
    }

    @Test
    fun serializesAndHandlesNullRemoval() {
        val obj = JSONObject()
            .put("a", "hello\nworld")
            .put("b", 7)
            .put("c", JSONArray().put(true).put(JSONObject.NULL))
        assertTrue(obj.has("b"))
        obj.put("b", null as Any?)
        assertFalse(obj.has("b"))
        assertNull(obj.opt("b"))

        val reparsed = JSONObject(obj.toString())
        assertEquals("hello\nworld", reparsed.getString("a"))
        assertTrue(reparsed.getJSONArray("c").isNull(1))
    }

    @Test(expected = JSONException::class)
    fun rejectsMalformedJson() {
        JSONObject("""{"a": 1,}""")
    }
}
