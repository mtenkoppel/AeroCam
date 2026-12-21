package com.karoopoc.dji

import android.os.Looper
import android.os.SystemClock
import com.karoopoc.consent.AeroCamConsent
import com.karoopoc.consent.Notice
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class RecordingGpsTest {
    @Test fun requiresFreshIdleThenVideoAndNeverJoinsExistingRecording() {
        val gate = RecordingGps()
        gate.status(1, false, false)
        gate.status(2, true, true)
        assertFalse(gate.active)
        gate.status(3, false, true)
        gate.status(4, true, true)
        assertTrue(gate.active)
        gate.status(5000, true, true)
        assertFalse(gate.active)
        gate.status(5001, false, true)
        gate.reset()
        gate.status(5002, true, true)
        assertFalse(gate.active)
    }

    @Test fun noLocationBeforeOptInAndNoStaleSampleAfterRevokeOrReconnect() {
        val context = RuntimeEnvironment.getApplication()
        val client = DjiOsmoBleClient(context, {})
        fun field(name: String) = client.javaClass.getDeclaredField(name).apply { isAccessible = true }
        val main = shadowOf(Looper.getMainLooper())
        val callbacks = mutableListOf<(DjiGpsTelemetry, Long) -> Unit>()
        var closed = 0
        client.gpsSource = { deliver ->
            callbacks.add(deliver)
            val close: () -> Unit = { closed++ }
            close
        }
        fun status(video: Boolean) {
            field("protocolConnected").setBoolean(client, true)
            field("lastCameraRxAtMs").setLong(client, SystemClock.elapsedRealtime())
            val payload = ByteArray(38).apply { this[0] = 1; this[1] = if (video) 3 else 0 }
            client.javaClass.getDeclaredMethod("handleCameraStatus", DjiProtocol.Frame::class.java)
                .apply { isAccessible = true }
                .invoke(client, DjiProtocol.Frame(byteArrayOf(), 0, 1, 0x1d, 2, payload))
            main.idle()
        }
        val sample = DjiGpsTelemetry(1.0, 2.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 10)
        fun send(i: Int) = callbacks[i](sample, SystemClock.elapsedRealtime())
        fun cached() = field("latestGpsTelemetry").get(client)
        AeroCamConsent.revokeAll(context)
        val cancel = AeroCamConsent.observe { client.invalidateGps() }
        try {
            status(false); status(true)
            assertFalse(AeroCamConsent.decide(context, Notice.GPS, true))
            assertTrue(callbacks.isEmpty())
            for (notice in Notice.entries) assertTrue(AeroCamConsent.decide(context, notice, true))
            status(true)
            assertTrue(callbacks.isEmpty())
            status(false); status(true); send(0)
            assertEquals(sample, cached())
            AeroCamConsent.revokeGps(context)
            assertTrue(AeroCamConsent.requiredAccepted(context))
            assertNull(cached())
            assertEquals(1, closed)
            assertTrue(client.state().recording)
            send(0)
            assertNull(cached())
            assertTrue(AeroCamConsent.decide(context, Notice.GPS, true))
            status(true)
            assertEquals(1, callbacks.size)
            status(false); status(true); send(0)
            assertNull(cached())
            send(1)
            assertEquals(sample, cached())
            main.idleFor(Duration.ofMillis(3200))
            assertNull(cached())
            status(true)
            assertEquals(2, callbacks.size)
            status(false); status(true); send(2); status(false)
            assertNull(cached())
            status(true); send(3)
            client.disconnect()
            assertNull(cached())
            status(true)
            assertEquals(4, callbacks.size)
        } finally {
            cancel()
            client.invalidateGps()
            AeroCamConsent.revokeAll(context)
        }
    }
}
