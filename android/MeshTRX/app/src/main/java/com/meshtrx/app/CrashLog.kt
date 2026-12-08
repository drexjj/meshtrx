package com.meshtrx.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.appcompat.app.AlertDialog
import java.io.File

/**
 * Crash recording: when the app crashes, the error text is saved to a file, and on
 * the next launch the person is offered to copy or send it.
 *
 * Without this, all the person knew about a crash was "it closed again":
 * you can't get logs from someone else's phone, and the error location had to be guessed.
 */
object CrashLog {
    private const val FILE = "last_crash.txt"
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val text = buildString {
                    append("MeshTRX ").append(BuildConfig.VERSION_NAME)
                    append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
                    append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                    append(", Android ").append(Build.VERSION.RELEASE)
                    append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                    append("Radio firmware: ").append(ServiceState.firmwareVersion.value ?: "").append('\n')
                    append("Thread: ").append(thread.name).append("\n\n")
                    append(android.util.Log.getStackTraceString(e))
                }
                File(app.filesDir, FILE).writeText(text.take(16_000))
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, e)
        }
    }

    /** If the app crashed last time — show the error text once. */
    fun offerReport(activity: Activity) {
        val f = File(activity.filesDir, FILE)
        if (!f.exists()) return
        val text = try { f.readText() } catch (_: Throwable) { "" }
        f.delete()
        if (text.isBlank()) return
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.crash_title))
            .setMessage(activity.getString(R.string.crash_message))
            .setPositiveButton(activity.getString(R.string.crash_share)) { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                activity.startActivity(Intent.createChooser(send, activity.getString(R.string.crash_share)))
            }
            .setNeutralButton(activity.getString(R.string.crash_copy)) { _, _ ->
                (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("MeshTRX crash", text))
            }
            .setNegativeButton(activity.getString(R.string.cancel), null)
            .show()
    }
}
