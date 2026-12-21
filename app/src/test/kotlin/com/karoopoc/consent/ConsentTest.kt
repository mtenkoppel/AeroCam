package com.karoopoc.consent

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import com.karoopoc.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class ConsentTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun record(n: Notice) = File(context.noBackupFilesDir, "decision-${n.name}")
    private fun restart() {
        val field = AeroCamConsent::class.java.getDeclaredField("current").apply { isAccessible = true }
        (field.get(AeroCamConsent) as MutableMap<*, *>).clear()
    }

    @Test fun missingCorruptChangedOrWithdrawnDecisionsFailClosedAcrossRestarts() {
        AeroCamConsent.revokeAll(context)
        Notice.entries.forEach { record(it).delete() }
        restart()
        assertFalse(AeroCamConsent.requiredAccepted(context))
        assertFalse(AeroCamConsent.decide(context, Notice.GPS, true))
        Notice.entries.forEach { assertTrue(AeroCamConsent.decide(context, it, true)) }
        restart()
        assertTrue(AeroCamConsent.accepted(context, Notice.GPS))
        assertTrue(record(Notice.GPS).readText().split('|')[4].toLong() > 0)
        record(Notice.PRIVACY).writeText("broken")
        restart()
        assertFalse(AeroCamConsent.accepted(context, Notice.GPS))
        assertTrue(AeroCamConsent.decide(context, Notice.PRIVACY, true))
        restart()
        assertFalse(AeroCamConsent.accepted(context, Notice.GPS))
        assertTrue(AeroCamConsent.decide(context, Notice.GPS, true))
        val gps = record(Notice.GPS)
        gps.writeText(gps.readText().replace("|GPS|1|", "|GPS|0|"))
        restart()
        assertFalse(AeroCamConsent.accepted(context, Notice.GPS))
        AeroCamConsent.revokeAll(context)
        restart()
        Notice.entries.forEach { assertFalse(AeroCamConsent.accepted(context, it)) }
    }

    private fun buttons(v: View): List<Button> = when (v) {
        is Button -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { buttons(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun acceptanceIsExplicitAndWithdrawalOnlyReturnsRequest() {
        AeroCamConsent.revokeAll(context)
        fun review(notice: Notice): Activity = Robolectric.buildActivity(ConsentActivity::class.java,
            ConsentActivity.intent(context, notice)).setup().get()
        fun tap(a: Activity, text: Int) = buttons(a.findViewById(android.R.id.content))
            .single { it.text == a.getString(text) }.performClick()
        review(Notice.PRIVACY).onBackPressed()
        assertFalse(AeroCamConsent.requiredAccepted(context))
        Notice.entries.forEach {
            val a = review(it)
            tap(a, it.accept)
            assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode)
        }
        for (n in listOf(Notice.PRIVACY, Notice.SAFETY)) {
            val a = review(n)
            tap(a, if (n == Notice.PRIVACY) R.string.consent_withdraw_policy else R.string.consent_withdraw_safety)
            assertEquals(ConsentActivity.RESULT_WITHDRAW_REQUESTED, shadowOf(a).resultCode)
            assertTrue(AeroCamConsent.accepted(context, Notice.GPS))
        }
        AeroCamConsent.revokeAll(context)
    }
}
