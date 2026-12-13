package com.barelyhuman.kamal.data

import android.content.Context
import com.barelyhuman.kamal.assistant.AgentJson
import com.barelyhuman.kamal.assistant.AppSettings

interface SettingsStore {
    fun load(): AppSettings
    fun save(settings: AppSettings)
}

class InMemorySettingsStore(private var settings: AppSettings = AppSettings()) : SettingsStore {
    override fun load() = settings
    override fun save(settings: AppSettings) { this.settings = settings }
}

/**
 * Non-secret settings as one JSON string. An unreadable value falls back to the defaults.
 *
 * The old (cloud) app stored its settings under the same key. Its context size and temperature meant something else
 * (a 16k context made the phone load for a long time), so from that JSON nothing is kept: the new defaults apply and
 * are saved over it.
 */
class PrefsSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    override fun load(): AppSettings {
        val json = prefs.getString("app", null) ?: return AppSettings()
        if (json.contains("\"baseUrl\"")) {
            val fresh = AppSettings()
            save(fresh)
            return fresh
        }
        return runCatching { AgentJson.decodeFromString<AppSettings>(json) }.getOrNull()?.coerced() ?: AppSettings()
    }

    override fun save(settings: AppSettings) {
        prefs.edit().putString("app", AgentJson.encodeToString(AppSettings.serializer(), settings)).apply()
    }
}
