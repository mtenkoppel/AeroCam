package com.karoopoc

import android.app.ActivityOptions
import android.app.AlertDialog
import android.content.DialogInterface
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.karoopoc.consent.AeroCamConsent
import com.karoopoc.consent.ConsentActivity
import com.karoopoc.consent.Notice
import com.karoopoc.dji.DjiCameraController
import com.karoopoc.dji.DjiCameraState
import com.karoopoc.dji.DjiSettings
import com.karoopoc.widget.DjiWidgetController

/** The switch reflects the shared decision. It never writes a settings preference. */
internal class PrivacySettings(private val ui: SettingsViews) {
    private val activity = ui.activity
    private val reviews = mutableMapOf<Notice, Button>()
    private lateinit var toggle: Switch
    private lateinit var summary: TextView
    private var dialog: AlertDialog? = null
    private val handler = Handler(Looper.getMainLooper())

    fun gps(parent: LinearLayout) {
        val card = ui.group(parent, activity.getString(R.string.consent_gps), R.drawable.ic_satellite_alt) {
            HelpActivity.open(activity, "gps-telemetry.md", contextual = true)
        }
        toggle = Switch(activity).apply {
            setText(R.string.gps_enable)
            textSize = 16f
            minHeight = ui.dp(44)
            switchPadding = ui.dp(10)
            setTextColor(ui.palette.textPrimary)
            isSaveEnabled = false
            setOnCheckedChangeListener { button, checked ->
                val allowed = AeroCamConsent.accepted(activity, Notice.GPS)
                if (checked == allowed) return@setOnCheckedChangeListener
                if (checked) {
                    button.isChecked = false
                    open(Notice.GPS)
                } else {
                    AeroCamConsent.revokeGps(activity)
                    refresh(DjiCameraController.state())
                }
            }
        }
        card.addView(toggle, ui.fullWidthParams())
        summary = ui.secondaryText(activity.getString(R.string.gps_summary))
        card.addView(summary, ui.fullWidthParams(bottomMargin = ui.dp(8)))
    }

    fun review(parent: LinearLayout) {
        val card = ui.group(parent, activity.getString(R.string.privacy_safety))
        for (notice in listOf(Notice.PRIVACY, Notice.SAFETY)) {
            val row = ui.action("") { open(notice) }
            reviews[notice] = row
            card.addView(row, ui.fullWidthParams())
        }
        refresh(DjiCameraController.state())
    }

    fun refresh(state: DjiCameraState) {
        if (!::toggle.isInitialized) return
        toggle.isChecked = AeroCamConsent.accepted(activity, Notice.GPS)
        val next = toggle.isChecked && state.confirmedRecording() && !state.gpsForClip
        val text = activity.getString(R.string.gps_summary) +
            if (next) "\n" + activity.getString(R.string.consent_next) else ""
        if (summary.text != text) summary.text = text
        for ((notice, button) in reviews) {
            val privacy = notice == Notice.PRIVACY
            val title = activity.getString(if (privacy) R.string.consent_privacy else R.string.safety_ack)
            val status = when {
                !AeroCamConsent.accepted(activity, notice) -> R.string.review_needed
                privacy -> R.string.policy_accepted
                else -> R.string.safety_acknowledged
            }
            val label = title + "\n" + activity.getString(status)
            if (button.text.toString() != label) button.text = SpannableStringBuilder(label).apply {
                setSpan(AbsoluteSizeSpan(13, true), title.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(ui.palette.textSecondary), title.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun open(notice: Notice) {
        activity.startActivityForResult(ConsentActivity.intent(activity, notice), REQUEST + notice.ordinal,
            ActivityOptions.makeSceneTransitionAnimation(activity).toBundle())
    }

    fun result(requestCode: Int, resultCode: Int) {
        val notice = Notice.entries.getOrNull(requestCode - REQUEST) ?: return
        refresh(DjiCameraController.state())
        if (notice != Notice.GPS && resultCode == ConsentActivity.RESULT_WITHDRAW_REQUESTED &&
            AeroCamConsent.accepted(activity, notice)) confirmWithdrawal()
    }

    private fun confirmWithdrawal() {
        dialog?.dismiss()
        val alert = AlertDialog.Builder(activity)
            .setTitle(R.string.withdraw_title)
            .setMessage(activity.getString(R.string.withdraw_reset))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.withdraw_action) { _, _ -> reset() }
            .create()
        dialog = alert
        // Status may change or expire while the confirmation remains open.
        val update = object : Runnable {
            private var last: Boolean? = null
            override fun run() {
                if (!alert.isShowing) return
                val recording = DjiCameraController.state().confirmedRecording()
                if (last != recording) {
                    val warning = if (recording) "\n\n" + activity.getString(R.string.withdraw_recording) else ""
                    alert.setMessage(activity.getString(R.string.withdraw_reset) + warning +
                        "\n\n" + activity.getString(R.string.withdraw_sure))
                    last = recording
                }
                handler.postDelayed(this, 250L)
            }
        }
        alert.setOnDismissListener { handler.removeCallbacks(update) }
        alert.show()
        alert.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(activity.getColor(R.color.dji_surface_danger_pressed))
        update.run()
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        dialog?.dismiss()
    }

    fun reset() {
        AeroCamConsent.revokeAll(activity)
        DjiSettings.resetAll(activity)
        DjiCameraController.forget(activity)
        DjiWidgetController.refresh()
        SetupActivity.open(activity, afterForget = true)
        activity.finish()
    }

    private companion object { const val REQUEST = 3200 }
}
