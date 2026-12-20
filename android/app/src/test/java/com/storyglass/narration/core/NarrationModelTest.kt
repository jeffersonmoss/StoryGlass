package com.storyglass.narration.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NarrationModelTest {
    @Test fun speedDefaultNormalizationStepsAndBounds() {
        assertEquals(20, SpeedSetting.normalize(null))
        assertEquals(10, SpeedSetting.normalize(-9))
        assertEquals(60, SpeedSetting.normalize(99))
        assertEquals(21, SpeedSetting.step(20, 1))
        assertEquals(19, SpeedSetting.step(20, -1))
        assertEquals(10, SpeedSetting.step(10, -1))
        assertEquals(60, SpeedSetting.step(60, 1))
        assertEquals(0.85f, SpeedSetting.multiplier(SpeedSetting.step(18, -1)), 0.0001f)
        assertEquals(0.95f, SpeedSetting.multiplier(SpeedSetting.step(18, 1)), 0.0001f)
    }

    @Test fun legacyTenthsRetainTheSameMultiplier() {
        for (legacy in 5..30) {
            assertEquals(legacy / 10f, SpeedSetting.multiplier(SpeedSetting.fromLegacyTenths(legacy)), 0.0001f)
        }
        assertEquals(SpeedSetting.MIN, SpeedSetting.fromLegacyTenths(Int.MIN_VALUE))
        assertEquals(SpeedSetting.MAX, SpeedSetting.fromLegacyTenths(Int.MAX_VALUE))
    }

    @Test fun offsetsCrossPunctuationAndSegmentBoundaries() {
        val first = Segment("Hello, don't stop!", 0)
        assertEquals(listOf(WordRange(0, 5), WordRange(7, 12), WordRange(13, 17)), OffsetMapper.words(first))
        val second = Segment("Next segment.", 19)
        assertEquals(WordRange(19, 23), OffsetMapper.estimatedWord(second, 0, 1000))
        assertEquals(WordRange(24, 31), OffsetMapper.estimatedWord(second, 999, 1000))
        assertNull(OffsetMapper.estimatedWord(Segment("...", 50), 0, 0))
    }

    @Test fun rewindClampsAtBeginning() {
        assertEquals(0, PlaybackMath.rewind(9_999))
        assertEquals(5_000, PlaybackMath.rewind(15_000))
    }

    @Test fun syntheticPageAdvancesWithoutChangingCanonicalOffset() {
        val pages = listOf(SyntheticPage(0, 10), SyntheticPage(10, 20))
        val canonical = 10
        assertEquals(1, PageMapper.pageFor(canonical, pages))
        assertEquals(10, canonical)
    }

    @Test fun canonicalMediaMappingIsDerivedAndClamped() {
        val segment = Segment("abcdefghij", 20)
        assertEquals(25, OffsetMapper.canonicalOffset(segment, 500, 1000))
        assertEquals(20, OffsetMapper.canonicalOffset(segment, -1, 1000))
        assertEquals(30, OffsetMapper.canonicalOffset(segment, 2_000, 1_000))
        assertEquals(500, OffsetMapper.positionForCanonical(25, segment, 1_000))
        assertEquals(1, OffsetMapper.segmentForCanonical(11, listOf(Segment("a", 0), Segment("b", 10))))
    }

    @Test fun syntheticOriginalSegmentOffsetsRemainStableAfterV2Expansion() {
        assertEquals(listOf(0, 89, 186, 284), SyntheticFixture.segments.take(4).map { it.canonicalStart })
    }
}
