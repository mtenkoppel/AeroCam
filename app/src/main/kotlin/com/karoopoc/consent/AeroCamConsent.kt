package com.karoopoc.consent

import android.content.Context
import android.os.Looper
import android.util.AtomicFile
import com.karoopoc.R
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/** Bump revision when the scope or meaning of a notice changes, in every language. */
enum class Notice(val revision: Int, val title: Int, val body: Int, val accept: Int) {
    PRIVACY(1, R.string.consent_privacy, R.string.consent_policy, R.string.consent_accept),
    SAFETY(1, R.string.consent_safety, R.string.consent_ride, R.string.consent_understand),
    GPS(1, R.string.consent_gps, R.string.consent_sharing, R.string.consent_allow),
}

/** All writers, the camera status parser and the BLE write queue run on the main looper.
 * Only the latest decision per purpose is retained. No coordinates or camera identifiers.
 */
object AeroCamConsent {
    private val current = mutableMapOf<Notice, Boolean>()
    private val listeners = mutableSetOf<() -> Unit>()

    private fun file(context: Context, notice: Notice) =
        AtomicFile(File(context.noBackupFilesDir, "decision-${notice.name}"))

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(Locale.ROOT, it) }

    @Synchronized
    fun accepted(context: Context, notice: Notice): Boolean {
        if (notice == Notice.GPS && !requiredAccepted(context)) return false
        return current.getOrPut(notice) {
            runCatching {
                val record = file(context, notice).readFully().decodeToString()
                val fields = record.split('|')
                val validFormat = (fields.size == 9 && fields[0] == "1") ||
                    (fields.size == 10 && fields[0] == "2")
                validFormat && fields[1] == notice.name &&
                    fields[2] == notice.revision.toString() && fields[3] == "ACCEPTED" &&
                    fields.last() == digest(record.substringBeforeLast('|'))
            }.getOrDefault(false)
        }
    }

    fun requiredAccepted(context: Context) = accepted(context, Notice.PRIVACY) && accepted(context, Notice.SAFETY)

    internal fun observe(listener: () -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    @Suppress("DEPRECATION") // Locale and versionCode are available on API 23.
    @Synchronized
    private fun write(
        context: Context, notice: Notice, choice: String,
        source: String = "settings", presented: String? = null,
    ): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        current[notice] = false
        val target = file(context, notice)
        // Never allow an older grant to reappear after interrupted revocation.
        if (choice != "ACCEPTED") target.delete()
        val success = runCatching {
            val text = presented ?: listOf(notice.title, notice.body, notice.accept).joinToString("\n") { context.getString(it) }
            val record = listOf(2, notice.name, notice.revision, choice, System.currentTimeMillis(),
                context.packageManager.getPackageInfo(context.packageName, 0).versionCode, context.resources.configuration.locale.toLanguageTag(), source, digest(text)).joinToString("|")
            val bytes = "$record|${digest(record)}".toByteArray()
            val out = target.startWrite()
            try {
                out.write(bytes)
                target.finishWrite(out)
            } catch (e: Exception) {
                target.failWrite(out)
                throw e
            }
            check(target.readFully().contentEquals(bytes))
        }.isSuccess
        if (!success) target.delete()
        current[notice] = success && choice == "ACCEPTED"
        return success
    }

    internal fun decide(
        context: Context, notice: Notice, allow: Boolean,
        source: String = "settings", presented: String? = null,
    ): Boolean {
        if (notice == Notice.GPS && allow && !requiredAccepted(context)) return false
        // A missing, corrupt or superseded required decision must not revive an old GPS grant.
        if (notice != Notice.GPS && (!allow || !accepted(context, notice))) {
            file(context, Notice.GPS).delete()
            current[Notice.GPS] = false
        }
        val saved = write(context, notice, if (allow) "ACCEPTED" else "DECLINED", source, presented)
        listeners.toList().forEach { it() }
        return saved
    }

    fun revokeGps(context: Context) {
        write(context, Notice.GPS, "WITHDRAWN")
        listeners.toList().forEach { it() }
    }

    fun revokeAll(context: Context) = clearChoices(context, "settings")

    internal fun forgetPairing(context: Context) = clearChoices(context, "forget")

    private fun clearChoices(context: Context, source: String) {
        // Preserve an explicit decline, and never manufacture a withdrawal for
        // a choice the rider was not shown. Invalidate GPS before either prerequisite.
        for (notice in listOf(Notice.GPS, Notice.PRIVACY, Notice.SAFETY)) {
            if (accepted(context, notice)) write(context, notice, "WITHDRAWN", source)
        }
        listeners.toList().forEach { it() }
    }
}
