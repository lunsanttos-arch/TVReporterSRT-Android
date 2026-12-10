package br.tvreporter.srt

import android.content.SharedPreferences
import org.json.JSONObject

/** Perfis salvos: guarda uma cópia das configurações com um nome. */
object ProfileStore {
    private const val KEY = "profiles"
    private val excluded = setOf(KEY, "activeProfile", "returnPanelX", "returnPanelY")

    fun names(prefs: SharedPreferences): List<String> =
        all(prefs).keys().asSequence().toList().sortedBy { it.lowercase() }

    fun save(prefs: SharedPreferences, name: String) {
        val snapshot = JSONObject()
        prefs.all.filterKeys { it !in excluded }.forEach { (key, value) ->
            val entry = JSONObject()
            when (value) {
                is String -> entry.put("t", "s").put("v", value)
                is Int -> entry.put("t", "i").put("v", value)
                is Boolean -> entry.put("t", "b").put("v", value)
                is Float -> entry.put("t", "f").put("v", value.toDouble())
                is Long -> entry.put("t", "l").put("v", value)
                else -> return@forEach
            }
            snapshot.put(key, entry)
        }
        val profiles = all(prefs).put(name, snapshot)
        prefs.edit().putString(KEY, profiles.toString()).apply()
    }

    /** Copia o perfil para as configurações atuais. */
    fun load(prefs: SharedPreferences, name: String): Boolean {
        val snapshot = all(prefs).optJSONObject(name) ?: return false
        val editor = prefs.edit()
        prefs.all.keys.filter { it !in excluded }.forEach { editor.remove(it) }
        snapshot.keys().forEach { key ->
            val entry = snapshot.getJSONObject(key)
            when (entry.optString("t")) {
                "s" -> editor.putString(key, entry.getString("v"))
                "i" -> editor.putInt(key, entry.getInt("v"))
                "b" -> editor.putBoolean(key, entry.getBoolean("v"))
                "f" -> editor.putFloat(key, entry.getDouble("v").toFloat())
                "l" -> editor.putLong(key, entry.getLong("v"))
            }
        }
        editor.apply()
        return true
    }

    fun delete(prefs: SharedPreferences, name: String) {
        val profiles = all(prefs)
        profiles.remove(name)
        prefs.edit().putString(KEY, profiles.toString()).apply()
    }

    private fun all(prefs: SharedPreferences): JSONObject =
        runCatching { JSONObject(prefs.getString(KEY, "{}") ?: "{}") }.getOrDefault(JSONObject())
}
