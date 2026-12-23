package com.vecolam.dngcamera.data

import android.content.Context
import com.vecolam.dngcamera.camera.CameraDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean

/** A release on GitHub that is newer than the installed app. */
data class AppUpdate(val version: String, val apkUrl: String, val notes: String)

data class UpdateState(
    val isEnabled: Boolean = true,
    val update: AppUpdate? = null,
    /** False after "Later" for this version; the strip in Settings stays. */
    val showDot: Boolean = false
)

/**
 * Asks GitHub for a newer release when the app is first opened on a calendar day. It only reads the public release list and sends nothing about
 * the phone. The app downloads nothing itself: the browser does.
 */
object UpdateChecker {
    private const val RELEASES_URL = "https://api.github.com/repos/vecolam/dng-camera/releases?per_page=10"
    private const val DOWNLOAD_PREFIX = AppInfo.PROJECT_URL + "/releases/download/"
    // The longest calendar day: 25 hours when summer time ends
    private const val MAX_WAIT_MS = 25 * 60 * 60 * 1000L
    private const val RETRY_MS = 60 * 60 * 1000L

    // Own file: the result of the last check doesn't belong in a settings backup
    private const val PREFS = "update_check"
    private const val KEY_NEXT_CHECK = "next_check_ms"
    private const val KEY_FOUND = "found"
    private const val KEY_DISMISSED = "dismissed_version"
    private const val KEY_ENABLED = "update_check_enabled"

    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state
    // Own scope: closing Settings or the app screen must not leave a started check hanging
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isRunning = AtomicBoolean(false)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun settings(context: Context) = context.getSharedPreferences(SettingsBackup.PREFS_SETTINGS, Context.MODE_PRIVATE)

    fun setEnabled(context: Context, enabled: Boolean) {
        settings(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) prefs(context).edit().remove(KEY_NEXT_CHECK).apply()
        checkIfDue(context)
    }

    fun dismiss(context: Context) {
        val version = _state.value.update?.version ?: return
        prefs(context).edit().putString(KEY_DISMISSED, version).apply()
        refreshState(context)
    }

    fun checkIfDue(context: Context) {
        refreshState(context)
        if (!_state.value.isEnabled) return
        val now = System.currentTimeMillis()
        val next = prefs(context).getLong(KEY_NEXT_CHECK, 0L)
        // A next check too far ahead means the clock was moved back
        if (now < next && next - now <= MAX_WAIT_MS) return
        if (!isRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                val found = newestRelease(download())
                prefs(context).edit()
                    .putString(KEY_FOUND, found?.let { toJson(it) })
                    .putLong(KEY_NEXT_CHECK, startOfNextDay(System.currentTimeMillis()))
                    .apply()
                CameraDiagnostics.log("UPDATE", "Newest release: ${found?.version ?: "none"}")
            } catch (e: Exception) {
                // No connection is normal for a camera: no notice, just a later try
                prefs(context).edit().putLong(KEY_NEXT_CHECK, System.currentTimeMillis() + RETRY_MS).apply()
                CameraDiagnostics.log("UPDATE", "Check failed: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
            } finally {
                isRunning.set(false)
            }
            refreshState(context)
        }
    }

    /** Local midnight after [nowMs]. A fixed 24 h wait would skip a day whenever the app is opened a bit earlier. */
    internal fun startOfNextDay(nowMs: Long): Long = Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun refreshState(context: Context) {
        val isEnabled = settings(context).getBoolean(KEY_ENABLED, true)
        val installed = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        } catch (_: Exception) {
            ""
        }
        val update = if (isEnabled) {
            prefs(context).getString(KEY_FOUND, null)?.let { fromJson(it) }?.takeIf { isNewer(it.version, installed) }
        } else {
            null
        }
        val showDot = update != null && update.version != prefs(context).getString(KEY_DISMISSED, null)
        _state.value = UpdateState(isEnabled, update, showDot)
    }

    private fun download(): String {
        val connection = URL(RELEASES_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            // The default value would tell GitHub the phone model and Android version
            connection.setRequestProperty("User-Agent", "dng-camera-update-check")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw java.io.IOException("HTTP $code")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** Highest version with an APK. Betas count too: all 0.x releases are marked as pre-release. */
    internal fun newestRelease(json: String): AppUpdate? {
        val releases = JSONArray(json)
        var best: AppUpdate? = null
        for (i in 0 until releases.length()) {
            val release = releases.getJSONObject(i)
            if (release.optBoolean("draft")) continue
            val version = release.optString("tag_name").removePrefix("v")
            if (parse(version) == null) continue
            val assets = release.optJSONArray("assets") ?: continue
            val apkUrl = (0 until assets.length())
                .map { assets.getJSONObject(it).optString("browser_download_url") }
                .find { it.startsWith(DOWNLOAD_PREFIX) && it.endsWith(".apk") } ?: continue
            if (best == null || isNewer(version, best.version)) {
                best = AppUpdate(version, apkUrl, release.optString("body").replace("\r\n", "\n").trim())
            }
        }
        return best
    }

    internal fun isNewer(candidate: String, installed: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(installed) ?: return false
        for (i in 0..2) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    private fun parse(version: String): List<Int>? =
        Regex("""(\d{1,6})\.(\d{1,6})\.(\d{1,6})""").matchEntire(version)?.groupValues?.drop(1)?.map { it.toInt() }

    private fun toJson(update: AppUpdate): String =
        JSONObject().put("version", update.version).put("apk", update.apkUrl).put("notes", update.notes).toString()

    private fun fromJson(json: String): AppUpdate? = try {
        JSONObject(json).let { AppUpdate(it.getString("version"), it.getString("apk"), it.getString("notes")) }
    } catch (_: Exception) {
        null
    }
}
