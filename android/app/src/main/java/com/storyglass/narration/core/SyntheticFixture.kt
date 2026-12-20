package com.storyglass.narration.core

object SyntheticFixture {
    const val BOOK_ID = "synthetic-observatory-v1"
    const val TITLE = "Synthetic Observatory"
    const val VERSION = "2"
    const val CONTENT_IDENTITY = "synthetic-observatory-content-v2"
    private val originalParagraphs = listOf(
        "Morning light crossed the empty observatory. A brass pendulum marked each quiet second.",
        "Mara opened a blank field journal and drew the horizon. Beyond it, three weather balloons rose.",
        "The radio clicked once, then settled into a patient hum. Nothing in the room belonged to a book.",
        "By noon, the instruments agreed: a small summer storm would arrive before supper."
    )
    val originalPrefix: String = originalParagraphs.joinToString("\n\n")
    private val appendedParagraphs = List(8) { paragraphIndex ->
        buildString {
            repeat(12) { observationIndex ->
                if (isNotEmpty()) append(' ')
                append("Generated observation ${paragraphIndex + 5}.${observationIndex + 1} recorded neutral calibration lights, empty shelves, measured wind, and a steady instrument tone without quoting any book or protected source.")
            }
        }
    }
    val paragraphs: List<String> = originalParagraphs + appendedParagraphs
    val text = paragraphs.joinToString("\n\n")
    val segments: List<Segment> = buildList {
        var cursor = 0
        paragraphs.forEach { paragraph ->
            add(Segment(paragraph, cursor))
            cursor += paragraph.length + 2
        }
    }
    val pages = listOf(
        SyntheticPage(0, segments[2].canonicalStart),
        SyntheticPage(segments[2].canonicalStart, text.length + 1)
    )
}
