package com.storyglass.narration.settings

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpeedStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    @Before fun clear() { context.getSharedPreferences("narration_settings", 0).edit().clear().commit() }
    @Test fun freshDefaultAndSavedRestoration() {
        assertEquals(20, SpeedStore(context).load())
        assertEquals(1.0f, SpeedStore(context).loadMultiplier(), 0.001f)
        SpeedStore(context).save(17)
        assertEquals(17, SpeedStore(context).load())
    }

    @Test fun aSavedSpeedOverridesLegacyTenths() {
        context.getSharedPreferences("narration_settings", 0).edit().putInt("speed_tenths", 17).commit()
        assertEquals(34, SpeedStore(context).load())
        SpeedStore(context).save(35)
        assertEquals(1.75f, SpeedStore(context).loadMultiplier(), 0.001f)
    }
}
