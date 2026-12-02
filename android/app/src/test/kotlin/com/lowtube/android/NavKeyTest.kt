package com.lowtube.android

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.modules.EmptySerializersModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class NavKeyTest {
    @Test
    fun channelKeyEquality() {
        val a = Channel("https://www.youtube.com/@lowtube")
        val b = Channel("https://www.youtube.com/@lowtube")
        val c = Channel("https://www.youtube.com/channel/UC1234567890123456789012")
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    @Test
    fun channelKeyRoundTrip() {
        val original = Channel("https://www.youtube.com/@lowtube/shorts")
        var captured = ""
        val encoder = object : AbstractEncoder() {
            override val serializersModule = EmptySerializersModule()
            override fun encodeString(value: String) {
                captured = value
            }
        }
        Channel.serializer().serialize(encoder, original)
        assertEquals(original.url, captured)

        val decoder = object : AbstractDecoder() {
            private var index = 0
            override val serializersModule = EmptySerializersModule()
            override fun decodeElementIndex(descriptor: SerialDescriptor): Int =
                if (index == 0) index++ else CompositeDecoder.DECODE_DONE
            override fun decodeString(): String = captured
        }
        val decoded = Channel.serializer().deserialize(decoder)
        assertEquals(original, decoded)
    }

    @Test
    fun channelKeyDescriptor() {
        val desc = Channel.serializer().descriptor
        assertEquals(1, desc.elementsCount)
        assertEquals("url", desc.getElementName(0))
        assertFalse(desc.isNullable)
    }

    @Test
    fun pushPlayerDeduplicatesStack() {
        val channel = Channel("https://www.youtube.com/@lowtube")
        val stack = mutableListOf<NavKey>(Main, Player, channel)
        pushPlayerRoute(stack)
        assertEquals(listOf<NavKey>(Main, channel, Player), stack)

        pushPlayerRoute(stack)
        assertEquals(listOf<NavKey>(Main, channel, Player), stack)
    }

    @Test
    fun pushChannelDeduplicatesStack() {
        val urlA = "https://www.youtube.com/@alpha"
        val urlB = "https://www.youtube.com/@beta"
        val stack = mutableListOf<NavKey>(Main, Channel(urlA), Channel(urlB))
        pushChannelRoute(stack, urlA)
        assertEquals(listOf<NavKey>(Main, Channel(urlB), Channel(urlA)), stack)

        pushChannelRoute(stack, urlA)
        assertEquals(listOf<NavKey>(Main, Channel(urlB), Channel(urlA)), stack)
    }
}
