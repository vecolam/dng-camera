package com.vecolam.dngcamera.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Content of the file chosen for import. */
sealed interface ImportedFile {
    data class LimitsProfileFile(val profile: LimitsProfile) : ImportedFile
    data class BackupFile(
        val settings: JSONObject,
        val limitsProfiles: List<LimitsProfile>,
        val created: Long,
        /** Phone the backup was made on (manufacturer and model); null for older backups. */
        val device: String? = null
    ) : ImportedFile
    /** readError = null: a readable file that is not ours; otherwise why it could not be read. The UI words the message. */
    data class Invalid(val readError: String?) : ImportedFile
}

/**
 * Settings snapshots, profile files and the full backup.
 * Settings live in two SharedPreferences files; all keys are saved except the profile lists.
 */
object SettingsBackup {
    const val PREFS_LIMITS = "dng_camera_prefs"
    /** Original file name (the app was called PureRAW Camera): moved at start, old backups still have it. */
    const val LEGACY_PREFS_LIMITS = "pure_raw_camera_prefs"
    const val PREFS_SETTINGS = "camera_settings_prefs"
    private val PREF_FILES = listOf(PREFS_LIMITS, PREFS_SETTINGS)

    const val KEY_LIMITS_PROFILES = "limits_profiles_json"
    // Keys of removed app profiles: they don't belong in a snapshot and are deleted at start
    const val KEY_APP_PROFILES = "app_profiles_json"
    const val KEY_ACTIVE_APP_PROFILE = "active_app_profile_name"

    /** Keys that are not a “setting” but the profile library – they don't belong in a snapshot. */
    private val EXCLUDED_KEYS = setOf(KEY_LIMITS_PROFILES, KEY_APP_PROFILES, KEY_ACTIVE_APP_PROFILE)

    private const val TYPE_LIMITS_PROFILE = "dngcamera.limitsProfile"
    private const val TYPE_BACKUP = "dngcamera.backup"
    // Files saved under the app's original name can still be loaded
    private const val LEGACY_TYPE_LIMITS_PROFILE = "pureraw.limitsProfile"
    private const val LEGACY_TYPE_BACKUP = "pureraw.backup"
    private const val FORMAT_VERSION = 1

    // ---------- Settings snapshot ----------

    fun snapshot(context: Context): JSONObject {
        val root = JSONObject()
        for (file in PREF_FILES) {
            val obj = JSONObject()
            val all = context.getSharedPreferences(file, Context.MODE_PRIVATE).all
            for ((key, value) in all) {
                if (key in EXCLUDED_KEYS || value == null) continue
                val typed = JSONObject()
                when (value) {
                    is Boolean -> typed.put("t", "b").put("v", value)
                    is Int -> typed.put("t", "i").put("v", value)
                    is Long -> typed.put("t", "l").put("v", value)
                    is Float -> typed.put("t", "f").put("v", value.toDouble())
                    is String -> typed.put("t", "s").put("v", value)
                    is Set<*> -> typed.put("t", "ss").put("v", JSONArray(value.map { it.toString() }))
                    else -> continue
                }
                obj.put(key, typed)
            }
            root.put(file, obj)
        }
        return root
    }

    /** Replaces all settings with the snapshot. The profile library stays untouched. */
    fun apply(context: Context, snapshot: JSONObject) {
        for (file in PREF_FILES) {
            val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            prefs.all.keys.filter { it !in EXCLUDED_KEYS }.forEach { editor.remove(it) }
            val obj = snapshot.optJSONObject(file)
                ?: if (file == PREFS_LIMITS) snapshot.optJSONObject(LEGACY_PREFS_LIMITS) else null
            if (obj != null) {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key in EXCLUDED_KEYS) continue
                    val typed = obj.optJSONObject(key) ?: continue
                    when (typed.optString("t")) {
                        "b" -> editor.putBoolean(key, typed.optBoolean("v"))
                        "i" -> editor.putInt(key, typed.optInt("v"))
                        "l" -> editor.putLong(key, typed.optLong("v"))
                        "f" -> editor.putFloat(key, typed.optDouble("v").toFloat())
                        "s" -> editor.putString(key, typed.optString("v"))
                        "ss" -> {
                            val arr = typed.optJSONArray("v") ?: JSONArray()
                            editor.putStringSet(key, (0 until arr.length()).map { arr.getString(it) }.toSet())
                        }
                    }
                }
            }
            editor.commit()
        }
    }

    /** Settings under the original file name are moved under the new one at first start, nothing is lost. */
    fun migrateLegacyPrefs(context: Context) {
        val legacy = context.getSharedPreferences(LEGACY_PREFS_LIMITS, Context.MODE_PRIVATE)
        val values = legacy.all
        if (values.isEmpty()) return
        val target = context.getSharedPreferences(PREFS_LIMITS, Context.MODE_PRIVATE)
        if (target.all.isEmpty()) {
            val editor = target.edit()
            for ((key, value) in values) {
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> editor.putStringSet(key, value.map { it.toString() }.toSet())
                }
            }
            if (!editor.commit()) return
        }
        legacy.edit().clear().commit()
        context.deleteSharedPreferences(LEGACY_PREFS_LIMITS)
    }

    // ---------- Limit profiles ----------

    fun limitsProfileToJson(p: LimitsProfile): JSONObject {
        val obj = JSONObject()
        obj.put("name", p.name)
        obj.put("timestamp", p.timestamp)
        val limitsObj = JSONObject()
        for ((key, item) in p.limits) {
            limitsObj.put(
                key,
                JSONObject()
                    .put("maxAutoIso", item.maxAutoIso)
                    .put("antiBlurMinShutterNs", item.antiBlurMinShutterNs)
            )
        }
        obj.put("limits", limitsObj)
        return obj
    }

    fun limitsProfileFromJson(obj: JSONObject): LimitsProfile {
        val limitsMap = mutableMapOf<String, LensLimitItem>()
        obj.optJSONObject("limits")?.let { limitsObj ->
            val keys = limitsObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val itemObj = limitsObj.getJSONObject(key)
                limitsMap[key] = LensLimitItem(
                    lensKey = key,
                    maxAutoIso = itemObj.optInt("maxAutoIso", 0),
                    antiBlurMinShutterNs = itemObj.optLong("antiBlurMinShutterNs", 0L)
                )
            }
        }
        return LimitsProfile(obj.getString("name"), obj.optLong("timestamp", System.currentTimeMillis()), limitsMap)
    }

    // ---------- Files ----------

    private fun header(type: String) = JSONObject()
        .put("type", type)
        .put("version", FORMAT_VERSION)
        .put("app", "DNG Camera")

    fun limitsProfileFile(p: LimitsProfile): String =
        header(TYPE_LIMITS_PROFILE).put("profile", limitsProfileToJson(p)).toString(2)

    /** Phone manufacturer and model: lens calibrations are valid only for the same model, even when sensor IDs match. */
    val currentDevice: String get() = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim()

    fun backupFile(settings: JSONObject, limitsProfiles: List<LimitsProfile>): String =
        header(TYPE_BACKUP)
            .put("created", System.currentTimeMillis())
            .put("device", currentDevice)
            .put("settings", settings)
            .put("limitsProfiles", JSONArray(limitsProfiles.map { limitsProfileToJson(it) }))
            .toString(2)

    fun parseFile(text: String): ImportedFile {
        return try {
            val root = JSONObject(text)
            when (root.optString("type")) {
                TYPE_LIMITS_PROFILE, LEGACY_TYPE_LIMITS_PROFILE -> ImportedFile.LimitsProfileFile(limitsProfileFromJson(root.getJSONObject("profile")))
                TYPE_BACKUP, LEGACY_TYPE_BACKUP -> {
                    val lp = root.optJSONArray("limitsProfiles") ?: JSONArray()
                    ImportedFile.BackupFile(
                        settings = root.optJSONObject("settings") ?: JSONObject(),
                        limitsProfiles = (0 until lp.length()).map { limitsProfileFromJson(lp.getJSONObject(it)) },
                        created = root.optLong("created", 0L),
                        device = root.optString("device").takeIf { it.isNotBlank() }
                    )
                }
                else -> ImportedFile.Invalid(null)
            }
        } catch (e: Exception) {
            ImportedFile.Invalid(e.message ?: e.javaClass.simpleName)
        }
    }
}
