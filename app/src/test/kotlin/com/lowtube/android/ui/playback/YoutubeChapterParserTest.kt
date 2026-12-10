package com.lowtube.android.ui.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeChapterParserTest {
    @Test
    fun parsesValidChaptersWithBracketsHoursAndSeparators() {
        val description = """
            Intro text without timestamp
            0:00 Intro
            [01:15] - First topic
            1:02:03 – Deep dive
            02:00:00 : Wrap up
        """.trimIndent()

        val chapters = YoutubeChapterParser.parse(description)

        assertEquals(
            listOf(
                YoutubeChapter(0L, "Intro"),
                YoutubeChapter(75_000L, "First topic"),
                YoutubeChapter(3_723_000L, "Deep dive"),
                YoutubeChapter(7_200_000L, "Wrap up"),
            ),
            chapters,
        )
        assertEquals(listOf("0:00", "1:15", "1:02:03", "2:00:00"), chapters.map { it.timestamp })
    }

    @Test
    fun rejectsFewerThanThreeChaptersOrNonZeroStart() {
        val twoChapters = """
            0:00 Intro
            0:20 End
        """.trimIndent()
        val nonZeroStart = """
            0:15 Intro
            0:30 Middle
            0:45 End
        """.trimIndent()

        assertTrue(YoutubeChapterParser.parse(twoChapters).isEmpty())
        assertTrue(YoutubeChapterParser.parse(nonZeroStart).isEmpty())
    }

    @Test
    fun rejectsChaptersShorterThanTenSeconds() {
        val description = """
            0:00 Intro
            0:09 Too soon
            0:30 End
        """.trimIndent()

        assertTrue(YoutubeChapterParser.parse(description).isEmpty())
    }

    @Test
    fun rejectsInvalidSecondsOrMinutesWhenHoursPresent() {
        val description = """
            0:00 Intro
            0:60 Bad seconds
            1:60:00 Bad minutes
            1:00 Good middle
            2:00 Good end
        """.trimIndent()

        val chapters = YoutubeChapterParser.parse(description)

        assertEquals(
            listOf(
                YoutubeChapter(0L, "Intro"),
                YoutubeChapter(60_000L, "Good middle"),
                YoutubeChapter(120_000L, "Good end"),
            ),
            chapters,
        )
    }

    @Test
    fun deduplicatesSortsAndCapsAtOneHundredChapters() {
        val lines = (0..104).reversed().map { index ->
            val totalSeconds = index * 15
            val minutes = totalSeconds / 60
            val seconds = totalSeconds % 60
            "%d:%02d Chapter %d".format(minutes, seconds, index)
        } + "0:00 Duplicate start"

        val chapters = YoutubeChapterParser.parse(lines.joinToString("\n"))

        assertEquals(100, chapters.size)
        assertEquals(0L, chapters.first().positionMs)
        assertEquals(99 * 15_000L, chapters.last().positionMs)
    }
}
