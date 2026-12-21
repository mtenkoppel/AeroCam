package com.karoopoc.dji

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.os.Bundle
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import com.karoopoc.consent.AeroCamConsent
import com.karoopoc.consent.Notice
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.aidl.IHandler
import io.hammerhead.karooext.aidl.IKarooSystem
import io.hammerhead.karooext.internal.bundleWithSerializable
import io.hammerhead.karooext.internal.serializableFromBundle
import io.hammerhead.karooext.models.KarooEventParams
import io.hammerhead.karooext.models.OnLocationChanged
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.UUID

/** Exercise the service, SDK consumer, status parser, serializer and BLE boundary together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class GpsTransmissionTest {
    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Test fun rideConsumersFollowBothNoticesIndependentlyOfGps() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).apply {
            declareActionUnbindable("KarooSystem")
            setUnbindServiceCallsOnServiceDisconnected(false)
            setUnbindServiceShouldThrowIllegalArgument(false)
        }
        AeroCamConsent.revokeAll(app)
        val extension = Robolectric.buildService(com.karoopoc.KarooPocExtension::class.java).create()
        val instance = extension.get()
        val getter = instance.javaClass.getDeclaredMethod("getKarooSystem").apply { isAccessible = true }
        val system = getter.invoke(instance) as KarooSystemService
        val ids = mutableSetOf<String>()
        field(system, "controller").set(system, object : IKarooSystem.Stub() {
            override fun libVersion() = "1.1.9"
            override fun info() = Bundle()
            override fun dispatchEffect(bundle: Bundle) {}
            override fun removeEventConsumer(id: String) { ids.remove(id) }
            override fun addEventConsumer(id: String, bundle: Bundle, handler: IHandler) {
                assertNotEquals(OnLocationChanged.Params, bundle.serializableFromBundle<KarooEventParams>())
                ids.add(id)
            }
        })
        try {
            AeroCamConsent.decide(app, Notice.SAFETY, true)
            assertTrue(ids.isEmpty())
            AeroCamConsent.decide(app, Notice.PRIVACY, true)
            val registered = ids.toSet()
            assertTrue(registered.isNotEmpty())
            AeroCamConsent.revokeGps(app)
            assertEquals(registered, ids)
            AeroCamConsent.revokeAll(app)
            assertTrue(ids.isEmpty())
        } finally {
            extension.destroy()
        }
    }

    @Suppress("DEPRECATION")
    @Test fun onlyAnAuthorizedClipWritesGpsAndRevocationDropsCallbacksImmediately() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).apply {
            declareActionUnbindable("KarooSystem")
            setUnbindServiceCallsOnServiceDisconnected(false)
            setUnbindServiceShouldThrowIllegalArgument(false)
        }
        AeroCamConsent.revokeAll(app)
        val service = Robolectric.buildService(DjiCameraService::class.java).create()
        val client = field(service.get(), "client").get(service.get()) as DjiOsmoBleClient
        val system = field(service.get(), "karooSystem").get(service.get()) as KarooSystemService
        var binderLost = false
        val subscriptions = mutableMapOf<String, Pair<KarooEventParams, IHandler>>()
        field(system, "controller").set(system, object : IKarooSystem.Stub() {
            override fun libVersion() = "1.1.9"
            override fun info() = Bundle()
            override fun dispatchEffect(bundle: Bundle) {}
            override fun removeEventConsumer(id: String) {
                subscriptions.remove(id)
                if (binderLost) throw RemoteException("synthetic disconnect")
            }
            override fun addEventConsumer(id: String, bundle: Bundle, handler: IHandler) {
                subscriptions[id] = bundle.serializableFromBundle<KarooEventParams>()!! to handler
            }
        })
        val gatt = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("02:11:22:33:44:55")
            .connectGatt(app, false, object : BluetoothGattCallback() {})
        val characteristic = BluetoothGattCharacteristic(UUID.randomUUID(),
            BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE)
        field(client, "gatt").set(client, gatt)
        field(client, "writeCharacteristic").set(client, characteristic)
        field(client, "protocolConnected").setBoolean(client, true)
        val main = shadowOf(Looper.getMainLooper())
        fun tick() = main.idleFor(Duration.ofMillis(120))
        fun status(video: Boolean) {
            field(client, "lastCameraRxAtMs").setLong(client, SystemClock.elapsedRealtime())
            val payload = ByteArray(38).apply { this[0] = 1; this[1] = if (video) 3 else 0 }
            client.javaClass.getDeclaredMethod("handleCameraStatus", DjiProtocol.Frame::class.java)
                .apply { isAccessible = true }.invoke(client, DjiProtocol.Frame(byteArrayOf(), 0, 1, 0x1d, 2, payload))
            tick()
        }
        val fix = OnLocationChanged(1.0, 2.0, null).bundleWithSerializable("synthetic")
        try {
            status(false); status(true)
            assertTrue(subscriptions.isEmpty())
            assertNull(characteristic.value)
            Notice.entries.forEach { assertTrue(AeroCamConsent.decide(app, it, true)) }
            status(true)
            assertTrue(subscriptions.isEmpty())
            status(false); status(true)
            val consumer = subscriptions.values.single { it.first == OnLocationChanged.Params }.second
            consumer.onNext(fix); tick()
            assertNull(characteristic.value)
            consumer.onNext(fix); tick()
            val frame = DjiProtocol.parseFrame(requireNotNull(characteristic.value))!!
            assertEquals(DjiProtocol.CMD_SET_COMMON, frame.cmdSet)
            assertEquals(DjiProtocol.CMD_ID_GPS_DATA_PUSH, frame.cmdId)
            val sent = characteristic.value
            consumer.onNext(fix)
            AeroCamConsent.revokeGps(app)
            assertTrue(subscriptions.isEmpty())
            consumer.onNext(fix); tick(); tick()
            assertSame(sent, characteristic.value)
            assertTrue(client.state().recording)
            assertTrue(AeroCamConsent.decide(app, Notice.GPS, true))
            status(true)
            assertTrue(subscriptions.isEmpty())
            status(false); status(true)
            consumer.onNext(fix); tick()
            assertSame(sent, characteristic.value)
            binderLost = true
            AeroCamConsent.revokeAll(app)
            assertTrue(subscriptions.isEmpty())
            binderLost = false
            client.forgetKnownDevice()
            tick()
            assertSame(sent, characteristic.value)
        } finally {
            AeroCamConsent.revokeAll(app)
            service.destroy()
        }
    }
}
