package com.karoopoc.consent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import com.karoopoc.DetailActivity
import com.karoopoc.R
import com.karoopoc.HelpActivity
import com.karoopoc.dji.DjiCameraController

/** Shared by setup and Settings. A withdrawal request never changes a choice here. */
class ConsentActivity : DetailActivity() {
    override val transitionEdge = Gravity.BOTTOM

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val notice = Notice.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_NOTICE) }
            ?: return finish()
        val accepted = AeroCamConsent.accepted(this, notice)
        val setup = intent.getBooleanExtra(EXTRA_SETUP, false)
        val details = intent.action == ACTION_DETAILS
        val title = if (setup && notice == Notice.PRIVACY) R.string.setup_privacy else notice.title
        val positive = when {
            !setup -> notice.accept
            notice == Notice.GPS -> R.string.setup_enable
            else -> R.string.setup_accept
        }
        val negative = when {
            notice != Notice.GPS -> R.string.consent_decline
            setup -> R.string.setup_disable
            else -> R.string.consent_keep_off
        }
        val copy = when {
            setup && notice == Notice.PRIVACY -> listOf(R.string.setup_summary, R.string.setup_sharing)
            setup && notice == Notice.GPS -> listOf(R.string.setup_gps, R.string.setup_overlays, R.string.setup_off)
            else -> listOf(notice.body)
        }
        if (setup && notice == Notice.GPS) {
            ui.group(body, getString(title), R.drawable.ic_satellite_alt) {
                HelpActivity.open(this, "gps-telemetry.md", contextual = true)
            }.background = null
        } else body.addView(ui.article("# " + getString(title)))
        if (notice == Notice.SAFETY) {
            val lines = getString(notice.body).split("\n")
            body.addView(ui.article(lines.first()))
            lines.drop(1).forEach { line ->
                val row = LinearLayout(this).apply {
                    gravity = Gravity.TOP
                    addView(ui.text("✓", 21f, true).apply {
                        setTextColor(getColor(R.color.dji_confirm))
                    }, LinearLayout.LayoutParams(ui.dp(27), -2))
                    addView(ui.article(line), LinearLayout.LayoutParams(0, -2, 1f))
                }
                body.addView(row, ui.fullWidthParams(topMargin = ui.dp(8)))
            }
        } else copy.forEach { body.addView(ui.article(getString(it))) }
        if (details) return
        if (setup && notice == Notice.PRIVACY) {
            body.addView(ui.action(getString(R.string.setup_details)) {
                startActivity(intent(this, Notice.PRIVACY).setAction(ACTION_DETAILS))
            }, ui.fullWidthParams())
        }

        fun action(label: Int, click: () -> Unit) {
            body.addView(Button(this).apply {
                setText(label)
                isAllCaps = false
                minHeight = ui.dp(48)
                setOnClickListener { click() }
            }, ui.fullWidthParams())
        }
        fun done(code: Int) {
            setResult(code)
            finishAfterTransition()
        }
        if (accepted && !setup) {
            if (notice != Notice.GPS) {
                action(if (notice == Notice.PRIVACY) R.string.consent_withdraw_policy else R.string.consent_withdraw_safety) {
                    done(RESULT_WITHDRAW_REQUESTED)
                }
            } else action(R.string.consent_off) { AeroCamConsent.revokeGps(this); done(RESULT_OK) }
            return
        }
        val presented = mutableListOf(title).apply { addAll(copy) }
        if (setup && notice == Notice.PRIVACY) presented.add(R.string.setup_details)
        if (notice == Notice.GPS) {
            if (!AeroCamConsent.requiredAccepted(this)) {
                body.addView(ui.article(getString(R.string.consent_required)))
                return
            }
            if (DjiCameraController.state().confirmedRecording()) {
                presented.add(R.string.consent_next)
                body.addView(ui.article("> " + getString(R.string.consent_next)))
            }
        }
        fun decide(allow: Boolean) {
            val text = (presented + listOf(positive, negative)).joinToString("\n") { getString(it) }
            val source = if (setup) "setup" else "settings"
            if (AeroCamConsent.decide(this, notice, allow, source, text)) {
                done(if (allow) RESULT_OK else RESULT_DECLINED)
            } else Toast.makeText(this, R.string.consent_failed, Toast.LENGTH_LONG).show()
        }
        action(positive) { decide(true) }
        action(negative) { decide(false) }
    }

    companion object {
        const val RESULT_WITHDRAW_REQUESTED = Activity.RESULT_FIRST_USER
        const val RESULT_DECLINED = Activity.RESULT_FIRST_USER + 1
        private const val EXTRA_SETUP = "setup"
        private const val ACTION_DETAILS = "com.karoopoc.consent.DETAILS"
        internal fun setupIntent(context: Context, notice: Notice): Intent =
            intent(context, notice).putExtra(EXTRA_SETUP, true)

        private const val EXTRA_NOTICE = "notice"
        fun intent(context: Context, notice: Notice): Intent =
            Intent(context, ConsentActivity::class.java).putExtra(EXTRA_NOTICE, notice.name)
    }
}
