package com.barelyhuman.mobileollama.data

import android.content.Context
import com.barelyhuman.mobileollama.agent.AgentJson
import com.barelyhuman.mobileollama.agent.AppSettings

interface SettingsStore {
    fun load(): AppSettings
    fun save(settings: AppSettings)
}

class InMemorySettingsStore(private var settings: AppSettings = AppSettings()) : SettingsStore {
    override fun load() = settings
    override fun save(settings: AppSettings) { this.settings = settings }
}

/** Non-secret settings as one JSON string. An unreadable value falls back to the defaults. */
class PrefsSettingsStore(context: Context) : SettingsStore {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    override fun load(): AppSettings =
        prefs.getString("app", null)?.let { runCatching { AgentJson.decodeFromString<AppSettings>(it) }.getOrNull() }
            ?.coerced() ?: AppSettings()

    override fun save(settings: AppSettings) {
        prefs.edit().putString("app", AgentJson.encodeToString(AppSettings.serializer(), settings)).apply()
    }
}
