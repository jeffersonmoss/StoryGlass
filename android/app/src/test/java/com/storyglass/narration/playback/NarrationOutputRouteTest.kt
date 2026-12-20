package com.storyglass.narration.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NarrationOutputRouteTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(AudioManager::class.java)
    private val speaker = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build()
    private val headphones = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
    private val applied = mutableListOf<AudioDeviceInfo?>()
    private val routes = mutableListOf<NarrationOutputRoute>()

    @Before fun setup() {
        context.getSharedPreferences(NarrationOutputRoute.PREFERENCES, 0).edit().clear().commit()
        shadowOf(manager).setOutputDevices(listOf(headphones, speaker))
    }

    @After fun teardown() {
        routes.forEach { it.close() }
        context.getSharedPreferences(NarrationOutputRoute.PREFERENCES, 0).edit().clear().commit()
    }

    private fun route(apply: (AudioDeviceInfo?) -> Unit = { applied += it }) =
        NarrationOutputRoute(context, manager, Handler(Looper.getMainLooper()), apply).also { routes += it; it.start() }

    @Test fun defaultLeavesSystemRouteAloneAndToggleChoosesBuiltInSpeakerOnly() {
        val route = route()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(route.state().speaker)
        assertTrue(applied.isEmpty())
        assertTrue(route.select(true))
        assertSame(speaker, applied.last())
        assertTrue(route.state().speaker)
        assertTrue(route.select(false))
        assertNull(applied.last())
        assertFalse(route.state().speaker)
        assertEquals(listOf(headphones, speaker), manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList())
        assertEquals(AudioManager.MODE_NORMAL, manager.mode)
    }

    @Test fun rememberedChoiceRestoresInFreshServiceAndDisablingClearsIt() {
        val first = route()
        first.select(true)
        first.close()
        applied.clear()
        val restored = route()
        assertTrue(restored.state().speaker)
        assertSame(speaker, applied.last())
        restored.select(false)
        restored.close()
        applied.clear()
        assertFalse(route().state().speaker)
        assertTrue(applied.isEmpty())
    }

    @Test fun bluetoothReconnectReappliesSpeakerAndClosedRouteIgnoresLateCallbacks() {
        val route = route()
        route.select(true)
        applied.clear()
        shadowOf(manager).removeOutputDevice(headphones, true)
        shadowOf(manager).addOutputDevice(headphones, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(applied.isNotEmpty())
        assertTrue(applied.all { it === speaker })
        route.close()
        applied.clear()
        shadowOf(manager).removeOutputDevice(headphones, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(applied.isEmpty())
        assertFalse(route.select(true))
    }

    @Test fun missingSpeakerAndRejectedRoutingDoNotChangeStoredChoice() {
        shadowOf(manager).setOutputDevices(listOf(headphones))
        val missing = route()
        assertFalse(missing.select(true))
        assertFalse(missing.state().speaker)
        assertFalse(missing.state().available)
        assertNotNull(missing.state().message)
        assertTrue(applied.isEmpty())
        shadowOf(manager).setOutputDevices(listOf(speaker))
        val rejected = route { throw SecurityException("synthetic routing denial") }
        assertFalse(rejected.select(true))
        assertFalse(rejected.state().speaker)
        assertNotNull(rejected.state().message)
        assertFalse(route().state().speaker)
    }

    @Test fun routeOnlyChangesOutputAndNeverTouchesPlayerTransportOrPosition() {
        // The production callback has one capability: ExoPlayer.setPreferredAudioDevice.
        // Exercise that exact adapter with a fake player which rejects any other method.
        var position = 42_000L
        var playing = false
        val player = java.lang.reflect.Proxy.newProxyInstance(
            androidx.media3.exoplayer.ExoPlayer::class.java.classLoader,
            arrayOf(androidx.media3.exoplayer.ExoPlayer::class.java)
        ) { _, method, args ->
            when (method.name) {
                "setPreferredAudioDevice" -> { applied += args?.get(0) as AudioDeviceInfo?; null }
                "getCurrentPosition" -> position
                "getPlayWhenReady" -> playing
                else -> error("Unexpected transport mutation: ${method.name}")
            }
        } as androidx.media3.exoplayer.ExoPlayer
        val route = route(player::setPreferredAudioDevice)
        for (isPlaying in listOf(false, true)) {
            playing = isPlaying
            position += 1_000
            val before = player.currentPosition
            route.select(true)
            route.select(false)
            assertEquals(before, player.currentPosition)
            assertEquals(isPlaying, player.playWhenReady)
        }
    }

    @Test fun controllerStateRoundTripsWithoutClaimingVerifiedPhysicalRouting() {
        val state = NarrationOutputState(true, true, "Phone speaker unavailable")
        assertEquals(state, NarrationOutputState.fromBundle(state.toBundle()))
    }
}
