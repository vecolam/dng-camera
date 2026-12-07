package com.vecolam.dngcamera.data

import android.content.Context
import android.os.Build

/**
 * Names of saved photos: "<start>-dngcam-<date_time>[_series].dng", e.g. "SM-S911B-dngcam-20261207_143012.dng".
 * The start is editable in Settings > General; empty means the phone model (Android gives apps the model code,
 * not the marketing name). Stored with the other settings, so a backup restored on another phone keeps a custom
 * start but an empty one follows that phone's model.
 */
object PhotoFileName {
    private const val KEY = "file_name_start"
    const val APP_TAG = "dngcam"
    const val MAX_START_LENGTH = 40
    private const val FALLBACK_START = "Phone"
    private val INVALID_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    /** The start typed by the user, or "" when the phone model is used. */
    fun customStart(context: Context): String =
        prefs(context).getString(KEY, "").orEmpty()

    fun setCustomStart(context: Context, value: String) {
        prefs(context).edit().putString(KEY, sanitize(value)).apply()
    }

    fun defaultStart(): String = sanitize(Build.MODEL.orEmpty()).ifEmpty { FALLBACK_START }

    fun start(context: Context): String = customStart(context).ifEmpty { defaultStart() }

    /** File name for a photo; [rest] is the date and time with an optional series suffix, without ".dng". */
    fun build(context: Context, rest: String): String = build(start(context), rest)

    fun build(start: String, rest: String): String = "$start-$APP_TAG-$rest.dng"

    /** Characters that file systems refuse become "_"; surrounding spaces, dots and dashes are dropped. */
    fun sanitize(value: String): String =
        value.replace(INVALID_CHARS, "_").trim().trim('.', '-', ' ').take(MAX_START_LENGTH).trim()

    private fun prefs(context: Context) =
        context.getSharedPreferences(SettingsBackup.PREFS_SETTINGS, Context.MODE_PRIVATE)
}
