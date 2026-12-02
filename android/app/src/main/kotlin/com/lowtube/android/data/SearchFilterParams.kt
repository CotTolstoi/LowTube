package com.lowtube.android.data

import java.io.ByteArrayOutputStream
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Encodes YouTube search filter selections into the InnerTube `sp` protobuf parameter. */
internal object SearchFilterParams {
    val SEARCH_FILTERS = setOf("all", "video", "shorts", "live", "playlist", "channel")
    val UPLOAD_DATES = setOf("any", "hour", "today", "week", "month", "year")
    val DURATIONS = setOf("any", "short", "medium", "long")
    val SORT_OPTIONS = setOf("relevance", "upload_date", "view_count", "rating")

    @OptIn(ExperimentalEncodingApi::class)
    fun encode(
        searchFilter: String = "all",
        uploadDate: String = "any",
        duration: String = "any",
        sortBy: String = "relevance",
    ): String? {
        val cleanFilter = searchFilter.takeIf { it in SEARCH_FILTERS } ?: "all"
        val cleanUploadDate = uploadDate.takeIf { it in UPLOAD_DATES } ?: "any"
        val cleanDuration = if (cleanFilter == "channel" || cleanFilter == "playlist" || cleanFilter == "shorts") {
            "any"
        } else {
            duration.takeIf { it in DURATIONS } ?: "any"
        }
        val cleanSort = sortBy.takeIf { it in SORT_OPTIONS } ?: "relevance"

        val filtersSubmessage = ByteArrayOutputStream()
        when (cleanUploadDate) {
            "hour" -> writeVarintField(filtersSubmessage, 1, 1)
            "today" -> writeVarintField(filtersSubmessage, 1, 2)
            "week" -> writeVarintField(filtersSubmessage, 1, 3)
            "month" -> writeVarintField(filtersSubmessage, 1, 4)
            "year" -> writeVarintField(filtersSubmessage, 1, 5)
        }
        when (cleanFilter) {
            "video" -> writeVarintField(filtersSubmessage, 2, 1)
            "channel" -> writeVarintField(filtersSubmessage, 2, 2)
            "playlist" -> writeVarintField(filtersSubmessage, 2, 3)
        }
        val effectiveDuration = if (cleanFilter == "shorts" && cleanDuration == "any") "short" else cleanDuration
        when (effectiveDuration) {
            "short" -> writeVarintField(filtersSubmessage, 3, 1)
            "long" -> writeVarintField(filtersSubmessage, 3, 2)
            "medium" -> writeVarintField(filtersSubmessage, 3, 3)
        }
        if (cleanFilter == "live") {
            writeVarintField(filtersSubmessage, 8, 1)
        }

        val outer = ByteArrayOutputStream()
        when (cleanSort) {
            "rating" -> writeVarintField(outer, 1, 1)
            "upload_date" -> writeVarintField(outer, 1, 2)
            "view_count" -> writeVarintField(outer, 1, 3)
        }
        val filterBytes = filtersSubmessage.toByteArray()
        if (filterBytes.isNotEmpty()) {
            writeLengthDelimitedField(outer, 2, filterBytes)
        }
        val payload = outer.toByteArray()
        return if (payload.isEmpty()) null else Base64.Default.encode(payload)
    }

    private fun writeVarintField(out: ByteArrayOutputStream, fieldNumber: Int, value: Int) {
        writeVarint(out, (fieldNumber shl 3) or 0)
        writeVarint(out, value)
    }

    private fun writeLengthDelimitedField(out: ByteArrayOutputStream, fieldNumber: Int, bytes: ByteArray) {
        writeVarint(out, (fieldNumber shl 3) or 2)
        writeVarint(out, bytes.size)
        out.write(bytes)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while (true) {
            if ((v and 0x7F.inv()) == 0) {
                out.write(v)
                return
            }
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
    }
}
