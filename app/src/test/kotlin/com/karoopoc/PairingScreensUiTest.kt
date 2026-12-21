package com.karoopoc

import android.Manifest
import com.karoopoc.consent.AeroCamConsent
import com.karoopoc.consent.ConsentActivity
import com.karoopoc.consent.Notice
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import com.karoopoc.dji.CameraConnectionState
import com.karoopoc.dji.DjiCameraController
import com.karoopoc.dji.DjiCameraService
import com.karoopoc.dji.DjiCameraState
import com.karoopoc.dji.DjiSettings
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w256dp-h427dp-port-300dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PairingScreensUiTest {
    private val context get() = RuntimeEnvironment.getApplication()
    @Before fun reset() {
        DjiSettings.preferences(context).edit().clear().commit()
        AeroCamConsent.revokeAll(context)
        DjiCameraController.publish(DjiCameraState())
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun descendants(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList()
    private fun views(a: Activity) = descendants(a.findViewById(android.R.id.content))
    private fun button(a: Activity, id: Int) = views(a).filterIsInstance<Button>().first { it.text.toString() == a.getString(id) }
    private fun save(a: Activity, name: String) {
        val root = a.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        root.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(755, View.MeasureSpec.EXACTLY))
        root.layout(0,0,480,755)
        val bitmap=Bitmap.createBitmap(480,755,Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val folder=File("build/reports/settings-ui/pairing").apply { mkdirs() }
        File(folder,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        bitmap.recycle()
    }
    private fun review(host: Activity, title: Int, action: Int) {
        val intent = shadowOf(host).nextStartedActivity
        assertEquals(ConsentActivity::class.java.name, intent.component?.className)
        val controller = Robolectric.buildActivity(ConsentActivity::class.java, intent).setup()
        val screen = controller.get()
        assertTrue(views(screen).filterIsInstance<TextView>().any { it.text.contains(screen.getString(title)) })
        save(screen, screen.resources.getResourceEntryName(title))
        if (title == R.string.setup_privacy) {
            button(screen, R.string.setup_details).performClick()
            val details = Robolectric.buildActivity(ConsentActivity::class.java, shadowOf(screen).nextStartedActivity).setup()
            val policy = details.get()
            assertTrue(views(policy).none { it is Button })
            policy.findViewById<View>(R.id.karoo_back).performClick()
            assertTrue(policy.isFinishing)
            details.pause().stop().destroy()
        }
        button(screen, action).performClick()
        assertEquals(if (action == R.string.consent_decline || action == R.string.setup_disable)
            ConsentActivity.RESULT_DECLINED else Activity.RESULT_OK, shadowOf(screen).resultCode)
        shadowOf(host).receiveResult(intent, shadowOf(screen).resultCode, Intent())
        controller.pause().stop().destroy()
    }

    private fun seedPairing() {
        shadowOf(context).grantPermissions(*ble)
        DjiSettings.preferences(context).edit()
            .putString(DjiSettings.KEY_CAMERA_ADDRESS, "saved")
            .putBoolean(DjiSettings.KEY_PROTOCOL_CONNECTED_ONCE, true)
            .putString("controller_id", "test")
            .putInt(DjiSettings.KEY_PEAK_POWER_WATTS, 420).commit()
    }

    @Test fun backOnUpgradeDoesNotCountAsDeclineOrAcceptance() {
        seedPairing()
        val host = launch().get()
        val prompt = shadowOf(host).nextStartedActivity
        shadowOf(host).receiveResult(prompt, Activity.RESULT_CANCELED, Intent())
        assertTrue(host.isFinishing)
        assertTrue(DjiSettings.hasPairedCamera(DjiSettings.preferences(context)))
        assertFalse(AeroCamConsent.requiredAccepted(context))
    }

    @Test fun interruptedFirstSetupResumesAfterNoticesWithoutStaleConnectedScreen() {
        seedPairing()
        OnboardingActivity.prepare(context)
        val host = launch().get()
        review(host, R.string.consent_safety, R.string.setup_accept)
        review(host, R.string.setup_privacy, R.string.setup_accept)
        val next = shadowOf(host).nextStartedActivity
        assertEquals(OnboardingActivity::class.java.name, next.component?.className)
        val guide = Robolectric.buildActivity(OnboardingActivity::class.java, next).setup().get()
        button(guide, R.string.ob_skip).performClick()
        assertTrue(guide.isFinishing)
        assertFalse(AeroCamConsent.accepted(context, Notice.GPS))
        assertTrue(DjiSettings.preferences(context).getBoolean(OnboardingActivity.DONE, false))
    }

    @Test fun upgradeAsksOnlyForMissingChoicesAndKeepsSettings() {
        seedPairing()
        AeroCamConsent.decide(context, Notice.SAFETY, true)
        val main = launch().get()
        review(main, R.string.setup_privacy, R.string.setup_accept)
        assertTrue(AeroCamConsent.requiredAccepted(context))
        assertFalse(AeroCamConsent.accepted(context, Notice.GPS))
        assertNull(shadowOf(main).nextStartedActivity)
        assertEquals(420, DjiSettings.preferences(context).getInt(DjiSettings.KEY_PEAK_POWER_WATTS, 0))
        assertTrue(File(context.noBackupFilesDir, "decision-PRIVACY").readText().contains("|setup|"))
        main.findViewById<View>(R.id.karoo_back).performClick()
        assertTrue(main.isFinishing)
    }

    @Test fun declineEitherNoticeForgetsKeysAndReturnsToSearch() {
        for (declineSafety in listOf(true, false)) {
            seedPairing()
            val host = Robolectric.buildActivity(OnboardingActivity::class.java).setup().get()
            button(host, R.string.ob_continue).performClick()
            review(host, R.string.consent_safety, if (declineSafety) R.string.consent_decline else R.string.setup_accept)
            if (!declineSafety) review(host, R.string.setup_privacy, R.string.consent_decline)
            val prefs = DjiSettings.preferences(context)
            assertFalse(DjiSettings.hasPairedCamera(prefs))
            assertFalse(prefs.contains("controller_id"))
            val declined = if (declineSafety) Notice.SAFETY else Notice.PRIVACY
            val record = File(context.noBackupFilesDir, "decision-${declined.name}").readText()
            assertTrue(record.contains("|DECLINED|"))
            assertTrue(record.contains("|setup|"))
            assertFalse(prefs.contains(OnboardingActivity.DRAFT))
            assertFalse(AeroCamConsent.requiredAccepted(context))
            assertEquals(420, prefs.getInt(DjiSettings.KEY_PEAK_POWER_WATTS, 0))
            assertTrue(host.isFinishing)
            assertEquals(SetupActivity::class.java.name, shadowOf(host).nextStartedActivity.component?.className)
        }
    }

    @Test fun gpsIsOptionalBeforeAutomationAndDoneRemovesDraft() {
        for (enable in listOf(true, false)) {
            seedPairing()
            AeroCamConsent.decide(context, Notice.SAFETY, true)
            AeroCamConsent.decide(context, Notice.PRIVACY, true)
            val host = Robolectric.buildActivity(OnboardingActivity::class.java,
                Intent(context, OnboardingActivity::class.java).putExtra("replay", true)).setup().get()
            button(host, R.string.ob_start).performClick()
            button(host, R.string.ob_skip).performClick()
            button(host, R.string.ob_next).performClick()
            review(host, R.string.consent_gps, if (enable) R.string.setup_enable else R.string.setup_disable)
            assertEquals(enable, AeroCamConsent.accepted(context, Notice.GPS))
            assertTrue(AeroCamConsent.requiredAccepted(context))
            button(host, R.string.ob_automation_off).performClick()
            button(host, R.string.ob_next).performClick()
            button(host, R.string.ob_done).performClick()
            assertTrue(host.isFinishing)
            assertFalse(DjiSettings.preferences(context).contains(OnboardingActivity.DRAFT))
            assertTrue(DjiSettings.hasPairedCamera(DjiSettings.preferences(context)))
        }
    }

    private val ble = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    private fun launch() = Robolectric.buildActivity(
        MainActivity::class.java,
        Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
    ).setup()

    @Test fun freshLaunchOpensSearchAndOnlyRequestsPermissionOnTap() {
        shadowOf(context).denyPermissions(*ble)
        val main = launch()
        val host = shadowOf(main.get())
        assertNull(host.lastRequestedPermission)
        val intent = host.nextStartedActivity
        assertEquals(SetupActivity::class.java.name, intent.component?.className)
        assertNull(host.nextStartedActivity)
        val setup = Robolectric.buildActivity(SetupActivity::class.java, intent).setup()
        val activity = setup.get()
        assertNull(shadowOf(activity).lastRequestedPermission)
        val search = button(activity, R.string.pairing_search)
        assertTrue(search.isEnabled)
        search.performClick()
        val request = shadowOf(activity).lastRequestedPermission
        assertArrayEquals(ble, request.requestedPermissions)
        // Android opens its own permission controller. Only the subsequent navigation matters.
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", shadowOf(activity).nextStartedActivity.action)
        activity.onRequestPermissionsResult(request.requestCode, ble, intArrayOf(0, PackageManager.PERMISSION_DENIED))
        assertTrue(search.isEnabled)
        assertFalse(DjiSettings.preferences(context).contains(OnboardingActivity.DRAFT))
        assertNull(shadowOf(activity).nextStartedActivity)
        shadowOf(context).grantPermissions(*ble)
        search.performClick()
        assertEquals(activity.getString(R.string.pairing_searching), search.text.toString())
        assertTrue(DjiSettings.preferences(context).contains(OnboardingActivity.DRAFT))
        setup.pause().stop().destroy()
        main.pause().stop().destroy()
    }

    @Test fun grantingPermissionsContinuesThePendingSearchAfterRecreation() {
        shadowOf(context).denyPermissions(*ble)
        val setup = Robolectric.buildActivity(SetupActivity::class.java).setup()
        button(setup.get(), R.string.pairing_search).performClick()
        val request = shadowOf(setup.get()).lastRequestedPermission
        setup.recreate()
        val activity = setup.get()
        shadowOf(context).grantPermissions(*ble)
        activity.onRequestPermissionsResult(request.requestCode, ble, intArrayOf(0, 0))
        assertFalse(button(activity, R.string.pairing_searching).isEnabled)
        assertTrue(DjiSettings.preferences(context).contains(OnboardingActivity.DRAFT))
        setup.pause().stop().destroy()
    }

    @Test fun anAdvertisementAloneIsNotAPairingAndRecreationDoesNotStackSetup() {
        shadowOf(context).grantPermissions(*ble)
        DjiSettings.preferences(context).edit().putString(DjiSettings.KEY_CAMERA_ADDRESS, "candidate").commit()
        val main = launch()
        assertEquals(SetupActivity::class.java.name, shadowOf(main.get()).nextStartedActivity.component?.className)
        main.recreate()
        assertNull(shadowOf(main.get()).nextStartedActivity)
        main.pause().stop().destroy()
    }

    @Test fun confirmedPairingSurvivesColdStartAndForgetReturnsToFreshSearch() {
        shadowOf(context).grantPermissions(*ble)
        val prefs = DjiSettings.preferences(context)
        prefs.edit().putString(DjiSettings.KEY_CAMERA_ADDRESS, "saved").putBoolean(DjiSettings.KEY_PROTOCOL_CONNECTED_ONCE, true)
            .putString(OnboardingActivity.DRAFT, "{}").putBoolean(OnboardingActivity.DONE, true)
            .putInt(DjiSettings.KEY_PEAK_POWER_WATTS, 420).commit()
        Notice.entries.forEach { assertTrue(AeroCamConsent.decide(context, it, true)) }
        // The controller has not published the persisted pairing at cold start yet.
        val main = launch()
        val activity = main.get()
        assertNull(shadowOf(activity).nextStartedActivity)
        DjiCameraController.publish(DjiCameraState(configured = true, connection = CameraConnectionState.CONNECTED))
        shadowOf(Looper.getMainLooper()).idle()
        button(activity, R.string.forget_dji_device).performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(prefs.contains(OnboardingActivity.DRAFT))
        assertNull(shadowOf(activity).nextStartedActivity)
        button(activity, R.string.forget_dji_device).performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(SetupActivity::class.java.name, intent.component?.className)
        assertFalse(prefs.contains(OnboardingActivity.DRAFT))
        assertFalse(prefs.contains(OnboardingActivity.DONE))
        assertEquals(420, prefs.getInt(DjiSettings.KEY_PEAK_POWER_WATTS, 0))
        val setup = Robolectric.buildActivity(SetupActivity::class.java, intent).setup()
        val search = button(setup.get(), R.string.pairing_search)
        assertFalse(search.isEnabled)
        prefs.edit().remove(DjiSettings.KEY_CAMERA_ADDRESS).remove(DjiSettings.KEY_PROTOCOL_CONNECTED_ONCE).commit()
        AeroCamConsent.revokeAll(context)
        DjiCameraController.publish(DjiCameraState())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(search.isEnabled)
        assertNull(shadowOf(setup.get()).nextStartedActivity)
        setup.pause().stop().destroy()
        main.pause().stop().destroy()
    }

    @Test fun lostForgetCanBeRetriedWithoutConnectingToThePreviousCamera() {
        val main = shadowOf(Looper.getMainLooper())
        fun actions() = generateSequence { shadowOf(context).nextStartedService }.map { it.action }.toList()
        for (settingsReset in listOf(false, true)) {
            seedPairing()
            val old = DjiCameraState(configured = true, connection = CameraConnectionState.CONNECTED)
            DjiCameraController.publish(old)
            val host = Robolectric.buildActivity(Activity::class.java).setup().get()
            if (settingsReset) PrivacySettings(SettingsViews(host)).reset()
            else OnboardingActivity.forgetAndPair(host)
            val intent = shadowOf(host).nextStartedActivity
            val controller = Robolectric.buildActivity(SetupActivity::class.java, intent).setup()
            val activity = controller.get()
            val search = button(activity, R.string.pairing_search)
            main.idle()
            assertFalse(search.isEnabled)
            assertTrue(actions().contains(DjiCameraService.ACTION_FORGET))

            // Simulate a dropped service start. No service callback or polling loop.
            main.idleFor(java.time.Duration.ofSeconds(5))
            assertTrue(search.isEnabled)
            assertTrue(actions().isEmpty())
            search.performClick()
            assertEquals(listOf(DjiCameraService.ACTION_FORGET), actions())
            DjiCameraController.publish(old)
            main.idle()
            assertFalse(search.isEnabled)
            assertNull(shadowOf(activity).nextStartedActivity)
            assertTrue(actions().isEmpty())

            // Only a cleared controller and cleared preferences let this tap discover.
            DjiCameraController.publish(DjiCameraState())
            main.idle()
            assertEquals(listOf(DjiCameraService.ACTION_DISCOVER), actions())
            assertEquals(activity.getString(R.string.pairing_searching), search.text)
            assertFalse(activity.isFinishing)
            // A stale connected state even after discovery cannot complete the new pairing.
            DjiCameraController.publish(old)
            main.idle()
            assertTrue(button(activity, R.string.pairing_search).isEnabled)
            assertFalse(activity.isFinishing)
            assertTrue(actions().isEmpty())
            if (!settingsReset) assertEquals(420,
                DjiSettings.preferences(context).getInt(DjiSettings.KEY_PEAK_POWER_WATTS, 0))
            controller.pause().stop().destroy()
        }
    }

    @Test fun pairingStartHasBrandSearchBeforeInstructionsAndBackInBothThemes() {
        for (theme in listOf("light","dark")) {
            DjiSettings.preferences(context).edit().putString(DjiSettings.KEY_THEME_MODE,theme).commit()
            val controller=Robolectric.buildActivity(SetupActivity::class.java).setup()
            val a=controller.get()
            val text=views(a).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(text.contains(a.getString(R.string.app_name)))
            assertTrue(text.contains(a.getString(R.string.pairing_subtitle)))
            assertTrue(text.indexOf(a.getString(R.string.pairing_search)) < text.indexOf(a.getString(R.string.pairing_connect_camera)))
            assertTrue(text.contains(a.getString(R.string.pairing_step_4)))
            assertFalse(text.contains(a.getString(R.string.ble_permissions_denied)))
            assertNotNull(a.findViewById<android.widget.ImageButton>(R.id.karoo_back))
            save(a,"pairing-start-$theme")
            a.findViewById<android.widget.ImageButton>(R.id.karoo_back).performClick();assertTrue(a.isFinishing)
            controller.pause().stop().destroy()
        }
    }
    @Test fun existingConnectedSnapshotDoesNotSkipRePairStartingScreen() {
        DjiCameraController.publish(DjiCameraState(configured=true,connection=CameraConnectionState.CONNECTED))
        val controller=Robolectric.buildActivity(SetupActivity::class.java).setup()
        val a=controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(a.isFinishing)
        assertNull(shadowOf(a).nextStartedActivity)
        assertTrue(views(a).filterIsInstance<TextView>().any { it.text.toString()==a.getString(R.string.pairing_connect_camera) })
        controller.pause().stop().destroy()
        DjiCameraController.publish(DjiCameraState())
    }
    @Test fun searchedConnectionShowsPairedConfirmationBeforeWelcomeAndPreservesChoices() {
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT)
        DjiSettings.preferences(context).edit().putString(DjiSettings.KEY_THEME_MODE,"dark").putBoolean(OnboardingActivity.DONE,true)
            .putBoolean(DjiSettings.KEY_PEAK_POWER_HIGHLIGHTS,true).putInt(DjiSettings.KEY_PEAK_POWER_WATTS,420).commit()
        val before=DjiSettings.read(context)
        val controller=Robolectric.buildActivity(SetupActivity::class.java).setup()
        val a=controller.get();button(a,R.string.pairing_search).performClick()
        seedPairing()
        DjiCameraController.publish(DjiCameraState(configured=true,connection=CameraConnectionState.CONNECTED))
        shadowOf(Looper.getMainLooper()).idle()
        val next=shadowOf(a).nextStartedActivity
        assertEquals(OnboardingActivity::class.java.name,next.component!!.className)
        assertTrue(next.getBooleanExtra("paired",false))
        assertTrue(a.isFinishing)
        val onboarding=Robolectric.buildActivity(OnboardingActivity::class.java,next).setup()
        val page=onboarding.get()
        assertTrue(views(page).filterIsInstance<TextView>().any { it.text.toString()==page.getString(R.string.pairing_connected) })
        assertTrue(views(page).filterIsInstance<TextView>().any { it.text.toString()==page.getString(R.string.ob_paired) })
        assertEquals(before,DjiSettings.read(page))
        save(page,"pairing-connected")
        button(page,R.string.ob_continue).performClick()
        review(page, R.string.consent_safety, R.string.setup_accept)
        assertFalse(AeroCamConsent.requiredAccepted(context))
        review(page, R.string.setup_privacy, R.string.setup_accept)
        assertTrue(AeroCamConsent.requiredAccepted(context))
        assertFalse(AeroCamConsent.accepted(context, Notice.GPS))
        assertTrue(views(page).filterIsInstance<TextView>().any { it.text.toString()==page.getString(R.string.ob_welcome) })
        assertEquals(before,DjiSettings.read(page))
        onboarding.pause().stop().destroy();controller.pause().stop().destroy()
        DjiCameraController.publish(DjiCameraState())
    }
}
