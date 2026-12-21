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
import com.karoopoc.dji.DjiCameraController

/** Shared by setup and Settings. A withdrawal request never changes a choice here. */
class ConsentActivity : DetailActivity() {
    override val transitionEdge = Gravity.BOTTOM

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val notice = Notice.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_NOTICE) }
            ?: return finish()
        val accepted = AeroCamConsent.accepted(this, notice)
        body.addView(ui.article("# " + getString(notice.title)))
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
        } else body.addView(ui.article(getString(notice.body)))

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
        if (accepted) {
            if (notice != Notice.GPS) {
                action(if (notice == Notice.PRIVACY) R.string.consent_withdraw_policy else R.string.consent_withdraw_safety) {
                    done(RESULT_WITHDRAW_REQUESTED)
                }
            } else action(R.string.consent_off) { AeroCamConsent.revokeGps(this); done(RESULT_OK) }
            return
        }
        if (notice == Notice.GPS) {
            if (!AeroCamConsent.requiredAccepted(this)) {
                body.addView(ui.article(getString(R.string.consent_required)))
                return
            }
            if (DjiCameraController.state().confirmedRecording()) {
                body.addView(ui.article("> " + getString(R.string.consent_next)))
            }
        }
        fun decide(allow: Boolean) {
            if (AeroCamConsent.decide(this, notice, allow)) done(if (allow) RESULT_OK else RESULT_DECLINED)
            else Toast.makeText(this, R.string.consent_failed, Toast.LENGTH_LONG).show()
        }
        action(notice.accept) { decide(true) }
        action(if (notice == Notice.GPS) R.string.consent_keep_off else R.string.consent_decline) { decide(false) }
    }

    companion object {
        const val RESULT_WITHDRAW_REQUESTED = Activity.RESULT_FIRST_USER
        const val RESULT_DECLINED = Activity.RESULT_FIRST_USER + 1
        private const val EXTRA_NOTICE = "notice"
        fun intent(context: Context, notice: Notice): Intent =
            Intent(context, ConsentActivity::class.java).putExtra(EXTRA_NOTICE, notice.name)
    }
}
