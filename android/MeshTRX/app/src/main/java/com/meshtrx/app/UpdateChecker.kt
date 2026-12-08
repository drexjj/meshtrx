package com.meshtrx.app

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** What's on the site right now. */
data class LatestVersions(
    val appVersion: String,
    val appCode: Int,
    val appUrl: String,
    val firmwareVersion: String,
)

/**
 * Update check.
 *
 * From the group: "add an update function to the app so I don't have to go to the site
 * every time". Releases come out several times a week, and a person learned about
 * them only if they visited the site themselves.
 *
 * Android asks the person to confirm an APK install anyway — that's a system
 * rule, it can't be bypassed. So the app does what it can: it finds out
 * by itself that something new is out, and opens the link.
 */
object UpdateChecker {
    private const val TAG = "UpdateChecker"
    // Written by the website build (tools/release/make_site.py) after each release
    private const val URL_LATEST = "https://drexjj.github.io/meshtrx/latest.json"
    private const val TIMEOUT_MS = 8000

    /** Once a day: more often is pointless, and without a network the check silently does nothing. */
    const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    suspend fun fetch(): LatestVersions? = withContext(Dispatchers.IO) {
        try {
            val conn = (URL(URL_LATEST).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            val app = json.getJSONObject("app")
            LatestVersions(
                appVersion = app.getString("version"),
                appCode = app.getInt("code"),
                appUrl = app.getString("url"),
                firmwareVersion = json.getJSONObject("firmware").getString("version"),
            )
        } catch (e: Exception) {
            // No network is normal for a radio: we stay silent rather than scare with an error.
            Log.d(TAG, "update check failed: ${e.message}")
            null
        }
    }

    /** The firmware version comes as a string like "4.4.21"; we compare by numbers,
     *  otherwise "4.4.9" would turn out greater than "4.4.13". */
    fun firmwareOlder(installed: String?, latest: String): Boolean {
        if (installed.isNullOrBlank()) return false
        val a = installed.trim().removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }
        val b = latest.trim().removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }
        if (a.isEmpty() || b.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x < y
        }
        return false
    }
}
