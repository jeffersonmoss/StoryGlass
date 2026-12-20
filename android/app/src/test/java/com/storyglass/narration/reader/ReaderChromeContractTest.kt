package com.storyglass.narration.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderChromeContractTest {
    @Test fun `reader chrome keeps exact compact dimensions`() {
        assertEquals(6, ReaderChromeDimensions.TOP_CLEARANCE_DP)
        assertEquals(48, ReaderChromeDimensions.TOP_ROW_DP)
        assertEquals(56, ReaderChromeDimensions.BOTTOM_ROW_DP)
    }

    @Test fun `reader controls use explicit semantic theme roles`() {
        assertEquals("onBackground", ReaderControlContrastContract.STANDARD_ICON_ROLE)
        assertEquals("primary", ReaderControlContrastContract.ACTIVE_ICON_ROLE)
        assertEquals("onSecondaryContainer", ReaderControlContrastContract.PRIMARY_VOICE_CONTENT_ROLE)
        assertEquals("onSurfaceVariant", ReaderControlContrastContract.BACKUP_VOICE_CONTENT_ROLE)
    }
}
