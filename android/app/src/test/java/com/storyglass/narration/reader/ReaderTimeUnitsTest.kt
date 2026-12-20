package com.storyglass.narration.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderTimeUnitsTest {
    private fun visible(text: String) = ReaderTimeUnits.display(text).replace("\u2060", "")

    @Test fun secondsThresholdIsStrictlyAboveNinety() {
        assertEquals("90 seconds", visible("90 seconds"))
        assertEquals("ninety seconds", visible("ninety seconds"))
        assertEquals("~1.5 min", visible("91 seconds"))
        assertEquals("~1.6 min", visible("ninety-seven seconds"))
    }

    @Test fun allPrefixFamiliesAndFractionsConvertWithoutInventingPrecision() {
        val cases = mapOf("a kilosecond" to "~16.7 min", "half a megasecond" to "~5.8 days",
            "two and a half kiloseconds" to "~41.7 min", "a third of a kilosec" to "~5.6 min",
            "a tenth of a gigasec" to "~3.2 years", "one gigasecond" to "~31.7 years",
            "one terasecond" to "~31.7k years", "one petasecond" to "~31.7M years",
            "a few kiloseconds" to "tens of minutes", "few megasecs" to "weeks")
        cases.forEach { (source, expected) -> assertEquals(source, expected, visible(source)) }
        for (unit in listOf("kilosecond", "kiloseconds", "kilosec", "kilosecs", "megasecond", "megaseconds",
            "megasec", "megasecs", "gigasecond", "gigaseconds", "gigasec", "gigasecs", "terasecond",
            "teraseconds", "terasec", "petasecond", "petaseconds", "petasec")) {
            assertNotEquals(unit, unit, visible(unit))
            assertEquals(unit.length, ReaderTimeUnits.display(unit).length)
        }
    }

    @Test fun actualBookDurationExpressionsAreCovered() {
        val cases = listOf("one hundred kiloseconds", "ten more kilosecs", "nearly two kilosecs", "a megasec",
            "thirty megaseconds", "thirty to a hundred megaseconds", "hundreds of megasecs",
            "four gigasecs", "two gigasecs", "several tens of teraseconds", "a thousand seconds",
            "1294 seconds", "five thousand seconds", "a hundred seconds", "three hundred and fifty seconds",
            "three hundred and twenty seconds", "forty-eight hundred seconds", "two thousand seconds",
            "four thousand four hundred seconds", "a couple of thousand seconds", "three hundred and nineteen seconds",
            "eighty thousand seconds", "one hundred and fifty seconds", "sixteen thousand seconds",
            "three hundred seconds", "five hundred and twelve seconds", "3627 seconds", "3456 seconds",
            "two hundred and four seconds", "ninety-seven seconds")
        cases.forEach { phrase ->
            val rendered = ReaderTimeUnits.display(phrase)
            assertNotEquals(phrase, phrase, rendered)
            assertEquals(phrase, phrase.length, rendered.length)
            assertFalse(phrase, visible(phrase).contains("second"))
        }
    }

    @Test fun ratesDistancesOrdinalsTimestampsAndUnrelatedProseStayUntouched() {
        listOf("light kiloseconds", "two light-kiloseconds", "kiloseconds per second", "meters per second",
            "100 kilometers per second", "the second person", "eight hundred and forty-two second subsection",
            "Three thousand second-hands later", "01:30:00", "90 seconds", "thirty seconds").forEach {
            assertEquals(it, it, ReaderTimeUnits.display(it))
        }
    }

    @Test fun surroundingOffsetsAndEmojiUtf16StayIdenticalAndInputIsNotMutated() {
        val canonical = "🌌 It took two and a half kiloseconds. 🔭 END"
        val display = ReaderTimeUnits.display(canonical)
        assertEquals(canonical.length, display.length)
        assertEquals(canonical.indexOf("END"), display.indexOf("END"))
        assertEquals(canonical.indexOf("🔭"), display.indexOf("🔭"))
        assertTrue(display.startsWith("🌌 It took ~41.7 min"))
        assertTrue(canonical.contains("two and a half kiloseconds"))
        assertFalse(display.contains("  "))
    }

    @Test fun definitionChartRetainsOriginalGlossAndConvertedCount() {
        val canonical = "one kilosecond Archaic: 16 minutes. one gigasecond Archaic: approximately 31 Earth years."
        val result = visible(canonical)
        assertTrue(result.contains("~16.7 min Archaic: 16 minutes"))
        assertTrue(result.contains("~31.7 years Archaic: approximately 31 Earth years"))
    }
}
