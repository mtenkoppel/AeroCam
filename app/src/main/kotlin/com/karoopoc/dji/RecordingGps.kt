package com.karoopoc.dji

import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.OnLocationChanged
import io.hammerhead.karooext.models.OnStreamState
import io.hammerhead.karooext.models.StreamState
import kotlin.math.cos
import kotlin.math.sin

/** A new connection must observe idle before recording. Never join an existing clip. */
internal class RecordingGps {
    private var armed = false
    var active = false
        private set
    private var statusAt: Long? = null

    fun status(now: Long, video: Boolean, allowed: Boolean) {
        if (!fresh(now)) reset()
        statusAt = now
        active = allowed && video && (armed || active)
        armed = allowed && !video
    }

    fun fresh(now: Long) = statusAt?.let { now - it in 0..MAX_AGE_MS } == true

    fun reset() {
        armed = false
        active = false
        statusAt = null
    }

    companion object { const val MAX_AGE_MS = 3_000L }
}

/** Per-clip consumers. No location broadcast, intent extras or shared automation cache. */
internal class ClipTelemetry(private val system: KarooSystemService) {
    private val handler = Handler(Looper.getMainLooper())
    private val ids = mutableListOf<String>()
    @Volatile private var closed = false
    private var speed = 0.0
    private var speedAt = -1L
    private var elevation = 0.0
    private var elevationAt = -1L
    private var vertical = 0.0
    private var firstFix = true

    fun start(deliver: (DjiGpsTelemetry, Long) -> Unit) {
        fun stream(type: String, field: String, consume: (Double, Long) -> Unit) {
            ids += system.addConsumer<OnStreamState>(OnStreamState.StartStreaming(type)) { event ->
                if (closed) return@addConsumer
                val data = (event.state as? StreamState.Streaming)?.dataPoint ?: return@addConsumer
                val value = data.values[field] ?: data.singleValue ?: return@addConsumer
                val at = SystemClock.elapsedRealtime()
                handler.post { if (!closed && value.isFinite()) consume(value, at) }
            }
        }
        stream(DataType.Type.SPEED, DataType.Field.SPEED) { value, at -> speed = value; speedAt = at }
        stream(DataType.Type.PRESSURE_ELEVATION_CORRECTION, DataType.Field.PRESSURE_ELEVATION) { value, at ->
            val dt = at - elevationAt
            vertical = if (elevationAt >= 0 && dt in 1..RecordingGps.MAX_AGE_MS) (elevation - value) * 1000 / dt else 0.0
            elevation = value
            elevationAt = at
        }
        ids += system.addConsumer<OnLocationChanged> { location ->
            if (closed) return@addConsumer
            val at = SystemClock.elapsedRealtime()
            handler.post {
                if (closed || location.lat !in -90.0..90.0 || location.lng !in -180.0..180.0) return@post
                // The SDK supplies no fix timestamp. Discard a possible initial cached callback.
                if (firstFix) { firstFix = false; return@post }
                val heading = location.orientation?.takeIf { it.isFinite() }
                val radians = Math.toRadians(heading ?: 0.0)
                val velocity = if (heading != null && speedAt >= 0 && at - speedAt in 0..RecordingGps.MAX_AGE_MS) speed else 0.0
                val altitudeFresh = elevationAt >= 0 && at - elevationAt in 0..RecordingGps.MAX_AGE_MS
                deliver(DjiGpsTelemetry(location.lat, location.lng, if (altitudeFresh) elevation else 0.0,
                    velocity * cos(radians), velocity * sin(radians), if (altitudeFresh) vertical else 0.0,
                    10.0, 10.0, 1.0, 10), at)
            }
        }
    }

    fun close() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        // A dead Karoo binder must not interrupt withdrawal or cleanup of other consumers.
        ids.forEach { id ->
            try {
                system.removeConsumer(id)
            } catch (_: RemoteException) {
                // removeConsumer already removed the local listener before its binder call.
            }
        }
        ids.clear()
    }
}
