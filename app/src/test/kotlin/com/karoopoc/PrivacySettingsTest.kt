package com.karoopoc

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.Switch
import android.widget.TextView
import com.karoopoc.consent.AeroCamConsent
import com.karoopoc.consent.ConsentActivity
import com.karoopoc.consent.Notice
import com.karoopoc.dji.CameraConnectionState
import com.karoopoc.dji.DjiCameraController
import com.karoopoc.dji.DjiCameraService
import com.karoopoc.dji.DjiCameraState
import com.karoopoc.dji.DjiSettings
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w256dp-h427dp-port-300dpi")
class PrivacySettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var activity: MainActivity
    private fun walk(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { walk(view.getChildAt(it)) } else emptyList()
    private fun views() = walk(activity.findViewById(android.R.id.content))
    private fun gps() = views().filterIsInstance<Switch>().single { it.text == activity.getString(R.string.gps_enable) }

    @Before fun init() {
        AeroCamConsent.revokeAll(app)
        DjiSettings.resetAll(app)
        DjiSettings.setBoolean(app, DjiSettings.KEY_HARDWARE_START_STOP, true)
        Notice.entries.forEach { assertTrue(AeroCamConsent.decide(app, it, true)) }
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        // Discard the dashboard’s initial Android BLE permission request.
        while (shadowOf(activity).nextStartedActivity != null) Unit
    }

    @After fun reset() {
        AeroCamConsent.revokeAll(app)
        DjiCameraController.publish(DjiCameraState())
        DjiSettings.resetAll(app)
    }

    @Test fun switchOffOnlyRevokesGpsAndEnableWaitsForExplicitConsent() {
        val toggle = gps()
        assertTrue(toggle.isChecked)
        toggle.performClick()
        assertFalse(AeroCamConsent.accepted(app, Notice.GPS))
        assertTrue(AeroCamConsent.requiredAccepted(app))
        assertTrue(DjiSettings.hardwareStartStopEnabled(app))
        assertNull(shadowOf(activity).nextStartedActivity)
        toggle.performClick()
        assertFalse(toggle.isChecked)
        val intent = shadowOf(activity).nextStartedActivityForResult.intent
        assertEquals(ConsentActivity::class.java.name, intent.component!!.className)
        shadowOf(activity).receiveResult(intent, Activity.RESULT_CANCELED, Intent())
        assertFalse(toggle.isChecked)
        toggle.performClick()
        val second = shadowOf(activity).nextStartedActivityForResult.intent
        assertTrue(AeroCamConsent.decide(app, Notice.GPS, true))
        shadowOf(activity).receiveResult(second, Activity.RESULT_OK, Intent())
        assertTrue(toggle.isChecked)
        walk(toggle.parent as View).filterIsInstance<ImageButton>().single().performClick()
        val help = shadowOf(activity).nextStartedActivity
        assertEquals("gps-telemetry.md", help.getStringExtra("help_file"))
        val page = Robolectric.buildActivity(HelpActivity::class.java, help).setup().get()
        assertEquals(Gravity.BOTTOM, (page.window.enterTransition as android.transition.Slide).slideEdge)
    }

    private fun requestWithdrawal(policy: Boolean): AlertDialog {
        val title = activity.getString(if (policy) R.string.consent_privacy else R.string.safety_ack)
        views().filterIsInstance<Button>().single { it.text.startsWith(title + "\n") }.performClick()
        val intent = shadowOf(activity).nextStartedActivityForResult.intent
        shadowOf(activity).receiveResult(intent, ConsentActivity.RESULT_WITHDRAW_REQUESTED, Intent())
        return ShadowAlertDialog.getLatestAlertDialog()
    }

    private fun status(recording: Boolean, connected: Boolean = true) {
        DjiCameraController.publish(DjiCameraState(configured = true, recording = recording,
            connection = if (connected) CameraConnectionState.CONNECTED else CameraConnectionState.DISCONNECTED,
            recordingStatusAt = SystemClock.elapsedRealtime()))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(260))
    }

    @Test fun warningRequiresLiveRecordingAndCancelHasNoSideEffects() {
        status(false)
        val dialog = requestWithdrawal(true)
        fun warning() = dialog.findViewById<TextView>(android.R.id.message).text.contains(activity.getString(R.string.withdraw_recording))
        assertFalse(warning())
        status(true)
        assertTrue(warning())
        status(false)
        assertFalse(warning())
        status(true, connected = false)
        assertFalse(warning())
        status(true)
        assertTrue(warning())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3500))
        assertFalse(warning())
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        assertTrue(AeroCamConsent.accepted(app, Notice.GPS))
        assertTrue(DjiSettings.hardwareStartStopEnabled(app))
    }

    @Test fun privacyWithdrawalResetsAndNeverSendsStop() = withdraw(true)
    @Test fun safetyWithdrawalResetsAndNeverSendsStop() = withdraw(false)

    private fun withdraw(policy: Boolean) {
        status(true)
        val dialog = requestWithdrawal(policy)
        val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        assertEquals(activity.getColor(R.color.dji_surface_danger_pressed), ok.currentTextColor)
        while (shadowOf(app).nextStartedService != null) Unit
        ok.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        Notice.entries.forEach { assertFalse(AeroCamConsent.accepted(app, it)) }
        assertFalse(DjiSettings.hardwareStartStopEnabled(app))
        val actions = generateSequence { shadowOf(app).nextStartedService }.map { it.action }.toList()
        assertTrue(actions.contains(DjiCameraService.ACTION_FORGET))
        assertFalse(actions.contains(DjiCameraService.ACTION_RECORD_TOGGLE))
        assertFalse(actions.contains(DjiCameraService.ACTION_AUTO_STOP))
        assertEquals(SetupActivity::class.java.name, shadowOf(activity).nextStartedActivity.component!!.className)
    }
}
